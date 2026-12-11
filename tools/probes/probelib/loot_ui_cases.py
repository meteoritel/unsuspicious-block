"""从 debug 战利品表采集实际掉落、服务端目录、客户端界面与进度。"""
import json
from collections import Counter
from itertools import batched
from random import Random
import re

from .autojs import ProbeError
from .cases import catalog_generation
from .scenes import ARENA_POSITION, build_scene, move_player, require_blocks, stage_loot_ui_arena
from .spark import save_profile_evidence, start_profile
from .verdicts import wait_for


UI_MATRIX = 'usb_probe:archaeology/debug/ui_matrix'
UI_GLM_MATRIX = 'usb_probe:archaeology/debug/ui_glm_matrix'
UI_GLM_SAMPLED = 'usb_probe:archaeology/debug/ui_glm_sampled'
UI_GLM_WORLD = 'usb_probe:archaeology/debug/ui_glm_world'
UI_TOOL_MATRIX = 'usb_probe:archaeology/debug/ui_tool_matrix'
CYCLE_A = 'usb_probe:archaeology/debug/matrix_cycle_a'
NATURAL_PARENT = 'usb_probe:archaeology/natural_parent'
DESERT_PYRAMID = 'minecraft:chests/desert_pyramid'
IGLOO_CHEST = 'minecraft:chests/igloo_chest'
NATURAL_CHESTS = {
    3: DESERT_PYRAMID, 4: NATURAL_PARENT, 5: 'minecraft:chests/nether_bridge',
    7: 'minecraft:chests/end_city_treasure', 8: 'minecraft:chests/simple_dungeon',
    9: 'minecraft:chests/ruined_portal', 10: IGLOO_CHEST,
}
ALL_TABLES = (UI_MATRIX, UI_GLM_MATRIX, UI_GLM_SAMPLED, UI_GLM_WORLD, UI_TOOL_MATRIX)
SAMPLE_COUNT = 512
SAMPLE_BATCH = 32
SAMPLE_SEED = 20261205
SCENARIO_IN_FLIGHT = ('pending', 'querying', 'retrieving')

RAW_KEY_PATTERN = re.compile(
    r'(?:^|\s)(?:screen|command|item|block|biome|enchantment|effect|entity|structure|subtitles|tooltip)\.[a-z0-9_.]+'
)
FORMAT_SPEC_PATTERN = re.compile(r'%(?:\d+\$)?[sd]|%s')
TECH_ID_PATTERN = re.compile(r'(?:minecraft|usb_probe|unsuspiciousblock|neoforge|usb_loot_probe):[a-z0-9_./]+')
INTERNAL_ENUM_TOKENS = ('FIDELITY_', 'WORLD_FACT', 'COMPONENT_EXACT', 'NOT_SIMULATED')


def _audit_rendered_tooltip(measured, *, allow_tech_ids=False, context_label=''):
    issues = []
    if not measured or not measured.get('hasTooltip'):
        return issues
    budget = measured['budget']
    gui_w, gui_h = measured['guiScreen']
    if measured['maxRowWidth'] > budget:
        issues.append(f'{context_label}: 行像素宽度 {measured["maxRowWidth"]} 超过预算 {budget}')
    if measured['totalHeight'] > gui_h:
        issues.append(f'{context_label}: Tooltip 总高度 {measured["totalHeight"]} 超过窗口高度 {gui_h}')
    for idx, row in enumerate(measured.get('renderedRows', ())):
        texts = []
        if 'text' in row:
            texts.append(row['text'])
        if 'subtitle' in row and row['subtitle']:
            texts.append(row['subtitle'])
        for chip in row.get('chips', ()):
            texts.append(chip['text'])
        for text in texts:
            if not text:
                continue
            if RAW_KEY_PATTERN.search(text):
                issues.append(f'{context_label} row#{idx}: 未翻译键泄漏 "{text}"')
            if FORMAT_SPEC_PATTERN.search(text):
                issues.append(f'{context_label} row#{idx}: 占位符未替换 "{text}"')
            for token in INTERNAL_ENUM_TOKENS:
                if token in text:
                    issues.append(f'{context_label} row#{idx}: 内部枚举字符串泄漏 "{text}"')
            if not allow_tech_ids and TECH_ID_PATTERN.search(text):
                issues.append(f'{context_label} row#{idx}: 普通模式下技术 ID 泄漏 "{text}"')
    return issues


def _select_table_via_ui(case, table_id):
    layout = case.stable_layout()
    if not any(n['key'] == 'journal/search' and n['visible'] for n in layout['nodes']):
        case.click('journal/search-toggle')
    case.click('journal/search')
    short_query = table_id.split('/')[-1]
    case.action('client', f'Probe.replaceText({json.dumps(short_query)})')
    wait_for(
        lambda: case.client.evaluate('Probe.layout()'),
        lambda value: any(n['key'] == f'table/{table_id}' and n['visible'] for n in value['nodes']),
        timeout=30,
    )
    case.click(f'table/{table_id}')
    case.click('journal/tab/archaeology')
    return wait_for(
        lambda: case.client.evaluate(f'Probe.lootUiScenarioSnapshot({json.dumps(table_id)})'),
        lambda snap: snap is not None and snap['status'] in ('cached', 'uncomputed', 'pending'),
        timeout=30,
    )


def _open_journal_screen(case):
    case.action('client', 'Probe.openJournal()')
    wait_for(
        lambda: case.client.evaluate('Probe.ready()'),
        lambda value: (value['screen'] or '').endswith('ArchaeologyJournalScreen'),
        timeout=30,
    )


def _collect_all_grid_pages(case, ux_issues, *, allow_tech_ids=False, label_prefix='zh'):
    """逐页遍历当前表右侧网格的所有格位，读取真实缓存文本并测量 Tooltip 像素渲染。"""
    pages = []
    seen_page_sigs = set()
    for page_idx in range(10):
        grid_geo = case.client.evaluate('Probe.lootUiFindGridCells()')
        first_cell = grid_geo['cells'][0]
        panel_state = wait_for(
            lambda: case.client.evaluate(f'Probe.lootUiReadGridPanelState({first_cell["x"]},{first_cell["y"]})'),
            lambda v: v is not None and len(v['slots']) > 0,
            timeout=20,
        )
        sig = (panel_state['page'], tuple(s['key'] for s in panel_state['slots']))
        if sig in seen_page_sigs:
            break
        seen_page_sigs.add(sig)
        page_entries = []
        for slot in panel_state['slots']:
            idx = int(slot['index'])
            if idx >= len(grid_geo['cells']):
                continue
            cell = grid_geo['cells'][idx]
            tip = case.client.evaluate(f'Probe.lootUiMeasureTooltipAt({cell["x"]},{cell["y"]})')
            ux_issues.extend(_audit_rendered_tooltip(
                tip, allow_tech_ids=allow_tech_ids, context_label=f'{label_prefix}:p{panel_state["page"]}:{slot["key"]}',
            ))
            page_entries.append({'slot': slot, 'cell': cell, 'tooltip': tip})
        pages.append({'page': panel_state['page'], 'pageCount': panel_state['pageCount'], 'entries': page_entries})
        if panel_state['page'] + 1 >= panel_state['pageCount']:
            break
        case.action('client', 'Probe.lootUiTurnGridPage(-1)')
        wait_for(
            lambda: case.client.evaluate(f'Probe.lootUiReadGridPanelState({first_cell["x"]},{first_cell["y"]})'),
            lambda v: v is not None and v['page'] > panel_state['page'],
            timeout=15,
        )
    # 翻回第 0 页，保持页面状态可预测
    while True:
        grid_geo = case.client.evaluate('Probe.lootUiFindGridCells()')
        c0 = grid_geo['cells'][0]
        cur = case.client.evaluate(f'Probe.lootUiReadGridPanelState({c0["x"]},{c0["y"]})')
        if cur is None or cur['page'] == 0:
            break
        case.action('client', 'Probe.lootUiTurnGridPage(1)')
        wait_for(
            lambda: case.client.evaluate(f'Probe.lootUiReadGridPanelState({c0["x"]},{c0["y"]})'),
            lambda v: v is not None and v['page'] < cur['page'],
            timeout=15,
        )
    return pages


def _hover_key_across_pages(case, key_prefix):
    """在网格分页中定位目标 key（或前缀）并悬停到该格中心，返回 (entry, cell)。"""
    grid_geo = case.client.evaluate('Probe.lootUiFindGridCells()')
    c0 = grid_geo['cells'][0]
    while True:
        cur = case.client.evaluate(f'Probe.lootUiReadGridPanelState({c0["x"]},{c0["y"]})')
        if cur['page'] == 0:
            break
        case.action('client', 'Probe.lootUiTurnGridPage(1)')
        wait_for(
            lambda: case.client.evaluate(f'Probe.lootUiReadGridPanelState({c0["x"]},{c0["y"]})'),
            lambda v: v is not None and v['page'] < cur['page'],
            timeout=15,
        )
    while True:
        grid_geo = case.client.evaluate('Probe.lootUiFindGridCells()')
        cur = case.client.evaluate(f'Probe.lootUiReadGridPanelState({c0["x"]},{c0["y"]})')
        for slot in cur['slots']:
            if key_prefix in slot['key']:
                cell = grid_geo['cells'][int(slot['index'])]
                case.action('client', f'Probe.movePointer({cell["x"]},{cell["y"]})')
                return slot, cell
        if cur['page'] + 1 >= cur['pageCount']:
            return None
        case.action('client', 'Probe.lootUiTurnGridPage(-1)')
        wait_for(
            lambda: case.client.evaluate(f'Probe.lootUiReadGridPanelState({c0["x"]},{c0["y"]})'),
            lambda v: v is not None and v['page'] > cur['page'],
            timeout=15,
        )


def _catalog(case, table_ids=ALL_TABLES, after=None):
    query = f'Probe.lootUiCatalogSnapshot({json.dumps(table_ids)})'
    if after is None:
        return case.server.evaluate(query)
    return wait_for(
        lambda: case.server.evaluate(query),
        lambda snap: snap['generation'] > after,
        timeout=90,
    )


def _snapshot(case, table_id=UI_MATRIX):
    return case.client.evaluate(f'Probe.lootUiScenarioSnapshot({json.dumps(table_id)})')


def _label(case, key):
    return case.client.evaluate(
        f'Probe.label("screen.unsuspiciousblock.archaeology_journal.simulation.{key}")'
    )


def _settle(case, table_id=UI_MATRIX):
    return wait_for(lambda: _snapshot(case, table_id),
                    lambda snap: snap and snap['status'] not in SCENARIO_IN_FLIGHT, timeout=45)


def _natural_presets(case, table_ids, *, preview=False):
    return case.server.evaluate(f'Probe.lootUiNaturalPresets({json.dumps(table_ids)},{json.dumps(preview)})')


def _natural_warnings(path, offset=0):
    with path.open('rb') as log:
        log.seek(offset)
        return [
            line for line in log.read().decode('utf-8', errors='replace').splitlines()
            if re.search(r'(?:\[|/)(?:WARN|ERROR)\]', line) and any(marker in line.casefold() for marker in
                                       ('natural environment preset', 'conflicting declarations'))
        ]


def _sample_draws(case, table, options, seeds, batches):
    for batch in batched(seeds, SAMPLE_BATCH):
        batches.append(case.server.evaluate(
            f'Probe.lootUiSampleBatch({json.dumps(table)},{json.dumps(options)},{json.dumps(batch)})'
        ))
    items = {}
    names = Counter()
    for batch in batches:
        names.update(batch['byCustomName'])
        for item, statistics in batch['byItem'].items():
            total = items.setdefault(item, dict(draws=0, drops=0, count=0, quantities=Counter(), variants=Counter()))
            for field in ('draws', 'drops', 'count'):
                total[field] += statistics[field]
            for field in ('quantities', 'variants'):
                total[field].update(statistics[field])
    return batches[0] | dict(draws=sum(batch['draws'] for batch in batches), byItem=items, byCustomName=names)


def _invocation(case, table, *, kind, root):
    def ready(snap):
        return (snap and 'naturalEnvironment' in snap and snap['status'] not in SCENARIO_IN_FLIGHT
                and snap['address']['kind'] == kind and snap['address']['root'] == root
                and snap['address']['table'] == table)
    return wait_for(lambda: _snapshot(case, table), ready, timeout=45)


def _inspect_natural_contexts(case, observations):
    case.action('client', 'Probe.closeScreen()')
    require_blocks(case, *(((x, 100, 1), 'minecraft:chest') for x in NATURAL_CHESTS))
    opened = observations['opened'] = {}
    for x, table in NATURAL_CHESTS.items():
        def open_table():
            build_scene(case, 'clear UsbProbe')
            stacks, taken = _open_and_take_chest(case, (x, 100, 1), (x + .5, 100, -1.5))
            row = opened[table] = {'stacks': stacks, 'takenSlots': taken}
            for side, control in (('server', case.server), ('client', case.client)):
                row[side] = wait_for(lambda: control.evaluate(f'Probe.journal({json.dumps(table)})'),
                                     lambda state: state['unlocked'], timeout=20)
        _observe_section(case, f'natural-open-{table.rsplit("/", 1)[-1]}', open_table)
    targets = [table for table in NATURAL_CHESTS.values() if table != NATURAL_PARENT]
    observations['startupPresets'] = _natural_presets(case, targets)
    observations['startupWarnings'] = _natural_warnings(case.runtime.console.log)
    observations['preview'] = _natural_presets(case, [DESERT_PYRAMID], preview=True)[DESERT_PYRAMID]
    move_player(case, ARENA_POSITION, (0, -25))
    _open_journal_screen(case)
    _select_table_via_ui(case, DESERT_PYRAMID)
    case.click('journal/tab/scenario')
    observations['entry'] = _invocation(case, DESERT_PYRAMID, kind='ENTRY', root=DESERT_PYRAMID)
    case.screenshot('16-natural-entry')

    _select_table_via_ui(case, NATURAL_PARENT)
    child = _hover_key_across_pages(case, f'table:{DESERT_PYRAMID}')
    if child is None:
        raise AssertionError('父表考古网格缺少沙漠神殿子表')
    case.click(child[0]['key'])
    case.click('journal/tab/scenario')
    observations['nested'] = _invocation(case, DESERT_PYRAMID, kind='ENTRY', root=NATURAL_PARENT)
    case.screenshot('15-natural-nested')


def _capture_item(case, item, filename, observations):
    match = _hover_key_across_pages(case, item)
    if match is None:
        observations[filename] = {'missingCard': item}
        return
    slot, cell = match
    observations[filename] = {
        'slot': slot,
        'tooltip': case.client.evaluate(f'Probe.lootUiMeasureTooltipAt({cell["x"]},{cell["y"]})'),
    }
    case.screenshot(filename)


def _detail(case, item, filename, observations):
    match = _hover_key_across_pages(case, item)
    if match is None:
        observations[filename] = {'missingCard': item}
        return
    case.click(match[0]['key'])
    layout = case.stable_layout()
    observations[filename] = layout
    case.screenshot(filename)
    if any(n['kind'] == 'MODAL' for n in layout['nodes']):
        case.action('client', 'Probe.key(256,0)')
        case.stable_layout()


def _observe_section(case, name, action):
    case.runtime.require_live_processes()
    try:
        action()
    except (ProbeError, AssertionError, StopIteration) as error:
        case.runtime.require_live_processes()
        case.record.setdefault('sectionErrors', {})[name] = str(error)
        if case.client.evaluate('Probe.ready()')['screen'] is not None:
            case.screenshot(f'{name}-interrupted')


def _open_and_take_chest(case, block_pos, player_pos, rotation=(0, 22), screenshot_name=None):
    bx, by, bz = block_pos
    move_player(case, player_pos, rotation)
    case.action('server', 'Probe.lootUiGiveJournal()')
    case.action('client', 'Probe.closeScreen()')
    wait_for(lambda: case.client.evaluate(f'Probe.lootUiBlockTarget({bx},{by},{bz})'), bool, timeout=20)
    case.action('client', 'Probe.use()')
    wait_for(lambda: case.client.evaluate('Probe.ready()'),
             lambda r: r['screen'] is not None and 'ContainerScreen' in r['screen'], timeout=20)
    stacks = case.client.evaluate('Probe.lootUiChestStacks()')
    if screenshot_name:
        case.screenshot(screenshot_name)
    taken = case.action('client', 'Probe.lootUiQuickTakeOpenChest()')
    case.action('client', '(Probe.client().player.closeContainer(), Probe.closeScreen())')
    return stacks, taken


def _brush_suspicious_block(case, block_pos, player_pos, rotation=(0, 22)):
    bx, by, bz = block_pos
    move_player(case, player_pos, rotation)
    case.action('server', 'Probe.lootUiGiveBrushAndJournal()')
    case.action('client', 'Probe.closeScreen()')
    wait_for(lambda: case.client.evaluate(f'Probe.lootUiBlockTarget({bx},{by},{bz})'), bool, timeout=20)
    case.action('client', 'Probe.holdUse()')
    try:
        wait_for(
            lambda: case.server.evaluate(f'Probe.lootUiBrushState({bx},{by},{bz})'),
            lambda s: not s['brushable'],
            timeout=25,
        )
    finally:
        case.action('client', 'Probe.releaseInput()')
    move_player(case, (bx + 0.5, by, bz - 0.5), rotation)
    wait_for(
        lambda: case.server.evaluate(f'Probe.lootUiDroppedItems({bx},{by},{bz})'),
        lambda items: len(items) == 0,
        timeout=15,
    )
    return case.server.evaluate(f'Probe.lootUiBrushState({bx},{by},{bz})')


def _inspect_scenario(case, observations):
    case.click('journal/tab/scenario')
    observations['scenarioInitial'] = _settle(case)
    case.screenshot('07-scenario-initial')
    case.click({'name': _label(case, 'params.title')})
    case.screenshot('08-scenario-parameters')
    layout = case.stable_layout()
    luck_name = _label(case, 'params.luck')
    apply_labels = {_label(case, 'params.apply_calculate'), _label(case, 'params.apply')}
    apply_label = _active_control(layout, apply_labels)['name']
    inputs = [n for n in layout['nodes'] if n['kind'] == 'TEXT_INPUT' and n['visible']]
    luck_in_layout = any(node['name'] == luck_name for node in inputs)
    observations['luckNodeInLayout'] = luck_in_layout
    observations['parameterInputs'] = inputs
    if luck_in_layout:
        case.click({'kind': 'TEXT_INPUT', 'name': luck_name})
        case.action('client', 'Probe.replaceText("2")')
    else:
        observations['luckInputValue'] = case.action(
            'client', f'Probe.lootUiEditNumber({json.dumps(luck_name)}, "2", {json.dumps(apply_label)})'
        )
    case.click({'name': _active_control(case.stable_layout(), apply_labels)['name']})
    observations['scenarioLuck2'] = wait_for(
        lambda: _snapshot(case),
        lambda snap: snap and snap['luck'] == 2 and snap['status'] not in SCENARIO_IN_FLIGHT,
        timeout=45,
    )
    case.screenshot('09-scenario-luck2')
    case.click({'name': _label(case, 'frame.expand')})
    case.screenshot('10-scenario-lightbox')
    case.action('client', 'Probe.key(256,0)')


def _active_control(layout, names):
    return next(node for node in layout['nodes'] if node['visible'] and node['enabled']
                and node['kind'] == 'CONTROL' and node['name'] in names)


def _inspect_glm(case, observations):
    case.action('client', 'Probe.closeScreen()')
    _open_journal_screen(case)
    _select_table_via_ui(case, UI_GLM_MATRIX)
    full = observations['glmBefore'] = _settle(case, UI_GLM_MATRIX)
    case.screenshot('11-glm-before')
    case.click({'kind': 'CONTROL', 'name': _label(case, 'default_setup')})
    observations['glmToggles'] = [
        case.click({'kind': 'CONTROL', 'name': mod_name}) for mod_name in full['controllableMods'].values()
    ]
    apply_labels = {_label(case, 'params.apply_calculate'), _label(case, 'params.apply')}
    apply = _active_control(case.stable_layout(), apply_labels)
    case.click({'kind': 'CONTROL', 'name': apply['name']})
    observations['glmAfter'] = wait_for(
        lambda: _snapshot(case, UI_GLM_MATRIX),
        lambda snap: snap and set(snap['disabledMods']) == set(full['controllableMods'])
        and snap['status'] == 'cached',
        timeout=45,
    )
    case.click('journal/tab/archaeology')
    case.stable_layout()
    case.screenshot('12-glm-after')


def loot_parsing_ui(case):
    script = (case.runtime.root / 'tools/probes/scripts/loot_ui_inspect.js').read_text(encoding='utf-8')
    case.server.install(script)
    case.client.install(script)
    stage_loot_ui_arena(case)
    observations = case.record['observations'] = {}
    observations['coldCatalog'] = _catalog(case, (*ALL_TABLES, CYCLE_A))

    rng = Random(SAMPLE_SEED)
    seeds = [rng.randrange(1, 2**48) for _ in range(SAMPLE_COUNT)]
    native = observations['nativeDraws'] = {}
    all_batches = observations['nativeDrawBatches'] = {}

    def draw(label, table, options):
        batches = all_batches[label] = []
        native[label] = _sample_draws(case, table, options, seeds, batches)

    for luck in (0, 2):
        draw(f'plainsLuck{luck}', UI_MATRIX, {'luck': luck})
    for table in (UI_GLM_MATRIX, UI_GLM_SAMPLED, UI_GLM_WORLD, UI_TOOL_MATRIX):
        draw(table, table, {'luck': 0})
    draw('enchantedShovel', UI_TOOL_MATRIX, {
        'luck': 0, 'tool': 'minecraft:diamond_shovel',
        'enchantments': {'minecraft:fortune': 3, 'minecraft:efficiency': 4},
    })

    build_scene(
        case,
        f'setblock -2 100 1 minecraft:chest[facing=north]{{LootTable:"{UI_GLM_SAMPLED}",LootTableSeed:4L}}',
        f'setblock -3 100 1 minecraft:chest[facing=north]{{LootTable:"{UI_GLM_WORLD}",LootTableSeed:5L}}',
    )
    require_blocks(case, ([-2, 100, 1], 'minecraft:chest'), ([-3, 100, 1], 'minecraft:chest'))

    observations['chestBeforeTake'], observations['takenSlots'] = _open_and_take_chest(
        case, (0, 100, 1), ARENA_POSITION, screenshot_name='01-real-chest',
    )
    observations['realChestJournal'] = case.server.evaluate(f'Probe.journal({json.dumps(UI_MATRIX)})')
    observations['inventoryRedstone'] = case.server.evaluate('Probe.inventoryCount("minecraft:redstone")')
    observations['realChestClient'] = case.client.evaluate(f'Probe.journal({json.dumps(UI_MATRIX)})')

    observations['glmMatrixChest'], _ = _open_and_take_chest(case, (-1, 100, 1), (-0.5, 100, -1.5))
    observations['glmSampledChest'], _ = _open_and_take_chest(case, (-2, 100, 1), (-1.5, 100, -1.5))
    observations['glmWorldChest'], _ = _open_and_take_chest(case, (-3, 100, 1), (-2.5, 100, -1.5))
    observations['toolMatrixBrush'] = _brush_suspicious_block(case, (1, 100, 1), (1.5, 100, -1.5))
    observations['warmCatalog'] = wait_for(
        lambda: _catalog(case), lambda snap: not snap['busy'], timeout=90,
    )
    move_player(case, ARENA_POSITION, (0, -25))
    _open_journal_screen(case)
    _select_table_via_ui(case, UI_MATRIX)

    def inspect_matrix():
        case.screenshot('02-matrix-grid')
        issues = observations['textAndLayoutIssues'] = []
        pages = observations['gridPages'] = _collect_all_grid_pages(case, issues)
        unlocked_keys = [
            entry['slot']['key']
            for page in pages for entry in page['entries']
            if entry['slot']['unlocked'] and entry['slot']['key'].startswith('item:')
        ]
        _capture_item(case, 'minecraft:redstone', '03-redstone-tooltip-default', observations)
        _capture_item(case, 'minecraft:potion', '04-potion-tooltip', observations)
        _detail(case, 'minecraft:redstone', '05-redstone-paths', observations)
        detail_target = 'minecraft:lapis_lazuli' if any('minecraft:lapis_lazuli' in k for k in unlocked_keys) else (
            next((k for k in unlocked_keys if 'minecraft:redstone' not in k and 'minecraft:potion' not in k), 'minecraft:potion')
        )
        _detail(case, detail_target, '06-pool-item-paths', observations)

    _observe_section(case, 'matrix-grid', inspect_matrix)

    _observe_section(case, 'scenario', lambda: _inspect_scenario(case, observations))
    _observe_section(case, 'glm', lambda: _inspect_glm(case, observations))

    nature = observations['naturalContexts'] = {}
    _observe_section(case, 'natural-contexts', lambda: _inspect_natural_contexts(case, nature))

    def inspect_reload():
        case.action('client', 'Probe.closeScreen()')
        root = case.runtime.directory / 'server/world/datapacks/usb_probe/data'
        path = 'unsuspiciousblock/journal_item_variants'
        declarations = (
            ('unsuspiciousblock', 'potion', 'minecraft:potion', []),
            ('usb_probe', 'redstone', 'minecraft:redstone', ['minecraft:custom_model_data']),
            ('usb_probe', 'invalid', 'minecraft:stick', ['usb_probe:missing_component']),
        )
        for namespace, filename, item, components in declarations:
            target = root / namespace / path / f'{filename}.json'
            target.parent.mkdir(parents=True, exist_ok=True)
            target.write_text(json.dumps({'schema_version': 1, 'item': item, 'components': components}), encoding='utf-8')
        observations['reloadDeclarations'] = declarations
        target = root / 'unsuspiciousblock/unsuspiciousblock/loot_table_context_priors/igloo.json'
        target.parent.mkdir(parents=True, exist_ok=True)
        override = {'schema_version': 1, 'tables': {'ids': [IGLOO_CHEST]}, 'default_context': None}
        target.write_text(json.dumps(override), encoding='utf-8')
        nature['override'] = {'path': str(target), 'resource': override}
        nature['iglooBeforeReload'] = _natural_presets(case, [IGLOO_CHEST])[IGLOO_CHEST]
        generation = _catalog(case, (UI_MATRIX,))['generation']
        spark = start_profile(case.runtime)
        log_offset = case.runtime.console.log.stat().st_size
        case.action('server', 'Probe.command("reload")')
        wait_for(lambda: catalog_generation(case.server), lambda value: value > generation, timeout=90)
        for side in ('server', 'client'):
            case.runtime.install(side)
        case.server.install(script)
        case.client.install(script)
        observations['reloadedCatalog'] = wait_for(
            lambda: _catalog(case, (UI_MATRIX,)), lambda snap: not snap['busy'], timeout=90,
        )
        nature['iglooAfterReload'] = _natural_presets(case, [IGLOO_CHEST])[IGLOO_CHEST]
        nature['reloadWarnings'] = _natural_warnings(case.runtime.console.log, log_offset)
        observations['reloadedJournal'] = case.server.evaluate(f'Probe.journal({json.dumps(UI_MATRIX)})')
        observations['spark'] = save_profile_evidence(case.runtime, spark)
        move_player(case, ARENA_POSITION, (0, -25))
        _open_journal_screen(case)
        _select_table_via_ui(case, UI_MATRIX)
        issues = []
        observations['reloadedGridPages'] = _collect_all_grid_pages(case, issues)
        observations['reloadedTextIssues'] = issues
        _capture_item(case, 'minecraft:redstone', '13-reloaded-redstone', observations)
        _capture_item(case, 'minecraft:potion', '14-reloaded-potion', observations)

    _observe_section(case, 'reload', inspect_reload)
    if errors := case.record.get('sectionErrors'):
        raise AssertionError(f'有未采集完整的区段：{errors}')
    startup_ok = all(preset and preset['naturalEnvironment']
                     for table, preset in nature['startupPresets'].items() if not table.endswith('/ruined_portal'))
    case.check('natural-startup-presets', startup_ok, True, observation=nature['startupPresets'])
    case.check('natural-preset-warnings', nature['startupWarnings'] + nature['reloadWarnings'], [])
    case.check('natural-preset-binding',
               [nature[key]['naturalEnvironment'] for key in ('entry', 'preview', 'nested')], [True, False, False])
    case.check('natural-preset-null-override',
               [nature[key]['naturalEnvironment'] for key in ('iglooBeforeReload', 'iglooAfterReload')], [True, False])
