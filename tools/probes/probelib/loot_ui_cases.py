"""从 debug 战利品表采集实际掉落、服务端目录、客户端界面与进度。"""
import json
from random import Random
import re

from .autojs import ProbeError
from .scenes import ARENA_POSITION, build_scene, move_player, require_blocks, stage_loot_ui_arena
from .verdicts import wait_for


UI_MATRIX = 'usb_probe:archaeology/debug/ui_matrix'
UI_GLM_MATRIX = 'usb_probe:archaeology/debug/ui_glm_matrix'
UI_GLM_SAMPLED = 'usb_probe:archaeology/debug/ui_glm_sampled'
UI_GLM_WORLD = 'usb_probe:archaeology/debug/ui_glm_world'
UI_TOOL_MATRIX = 'usb_probe:archaeology/debug/ui_tool_matrix'
CYCLE_A = 'usb_probe:archaeology/debug/matrix_cycle_a'
ALL_TABLES = (UI_MATRIX, UI_GLM_MATRIX, UI_GLM_SAMPLED, UI_GLM_WORLD, UI_TOOL_MATRIX)
SAMPLE_COUNT = 512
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
    try:
        action()
    except (ProbeError, AssertionError, StopIteration) as error:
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
    apply_label = _label(case, 'params.apply_calculate')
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
    case.click({'name': apply_label})
    observations['scenarioLuck2'] = wait_for(
        lambda: _snapshot(case),
        lambda snap: snap and snap['luck'] == 2 and snap['status'] not in SCENARIO_IN_FLIGHT,
        timeout=45,
    )
    case.screenshot('09-scenario-luck2')
    case.click({'name': _label(case, 'frame.expand')})
    case.screenshot('10-scenario-lightbox')
    case.action('client', 'Probe.key(256,0)')


def _inspect_glm(case, observations):
    case.action('client', 'Probe.closeScreen()')
    _open_journal_screen(case)
    _select_table_via_ui(case, UI_GLM_MATRIX)
    case.click('invocation:select')
    case.click('invocation:entry:1')
    full = observations['glmBefore'] = _settle(case, UI_GLM_MATRIX)
    case.screenshot('11-glm-before')
    layout = case.stable_layout()
    mod_btn_names = {
        _label(case, 'modifiers.baseline_button'),
        _label(case, 'modifiers.conditional_baseline_button'),
        _label(case, 'modifiers.affected_button'),
    }
    mod_btn = next(
        n for n in layout['nodes']
        if n['visible'] and n['enabled'] and n['kind'] == 'CONTROL' and n['name'] in mod_btn_names
    )
    case.click({'kind': 'CONTROL', 'name': mod_btn['name']})
    case.stable_layout()
    for mod_name in full['controllableMods'].values():
        case.click({'kind': 'CONTROL', 'name': mod_name})
    case.click({'name': _label(case, 'params.apply_calculate')})
    observations['glmAfter'] = wait_for(
        lambda: _snapshot(case, UI_GLM_MATRIX),
        lambda snap: snap and len(snap['disabledMods']) == len(full['controllableMods'])
        and snap['status'] not in SCENARIO_IN_FLIGHT,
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
    def draw(label, table, options):
        native[label] = case.server.evaluate(
            f'Probe.lootUiSampleBatch({json.dumps(table)},{json.dumps(options)},{json.dumps(seeds)})'
        )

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
        generation = _catalog(case, (UI_MATRIX,))['generation']
        case.action('server', 'Probe.command("reload")')
        generation_query = (
            'Number(Java.loadClass("com.meteorite.unsuspiciousblock.core.journal.catalog.'
            'ArchaeologyJournalServerCatalog").currentGenerationId())'
        )
        wait_for(lambda: case.server.evaluate(generation_query), lambda value: value > generation, timeout=90)
        for side in ('server', 'client'):
            case.runtime.install(side)
        case.server.install(script)
        case.client.install(script)
        observations['reloadedCatalog'] = wait_for(
            lambda: _catalog(case, (UI_MATRIX,)), lambda snap: not snap['busy'], timeout=90,
        )
        observations['reloadedJournal'] = case.server.evaluate(f'Probe.journal({json.dumps(UI_MATRIX)})')
        _open_journal_screen(case)
        _select_table_via_ui(case, UI_MATRIX)
        issues = []
        observations['reloadedGridPages'] = _collect_all_grid_pages(case, issues)
        observations['reloadedTextIssues'] = issues
        _capture_item(case, 'minecraft:redstone', '13-reloaded-redstone', observations)
        _capture_item(case, 'minecraft:potion', '14-reloaded-potion', observations)

    _observe_section(case, 'reload', inspect_reload)
