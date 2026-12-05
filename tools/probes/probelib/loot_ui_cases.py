"""从 debug 战利品表采集实际掉落、服务端目录、客户端界面与进度。"""
import json
from random import Random
import re

from .autojs import ProbeError
from .scenes import ARENA_POSITION, move_player, stage_loot_ui_arena
from .screenshots import capture_frame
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


def _inspect_scenario(case, observations):
    case.click('journal/tab/scenario')
    observations['scenarioInitial'] = _settle(case)
    case.screenshot('07-scenario-initial')
    case.click({'name': _label(case, 'params.title')})
    case.screenshot('08-scenario-parameters')
    layout = case.stable_layout()
    luck_name = _label(case, 'params.luck')
    inputs = [n for n in layout['nodes'] if n['kind'] == 'TEXT_INPUT' and n['visible']]
    if any(node['name'] == luck_name for node in inputs):
        case.click({'kind': 'TEXT_INPUT', 'name': luck_name})
        case.action('client', 'Probe.replaceText("2")')
    else:
        observations['parameterInputs'] = inputs
        search = next(node['clip'] for node in inputs)
        position = json.dumps({'x': search['x'] + search['width'] - 20, 'y': search['y'] - 32})
        case.action('client', f'(Probe.pointer("press", {position}), Probe.pointer("release", {position}))')
        case.action('client', '(Probe.key(269,0), Probe.key(259,0), Probe.key(259,0), Probe.key(259,0), Probe.text("2"))')
    case.click({'name': _label(case, 'params.apply_calculate')})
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
    for source in full['controllableMods']:
        case.action('client',
                    f'Probe.lootUiToggleModifierInScenario({json.dumps(UI_GLM_MATRIX)}, {json.dumps(source)}, true)')
    observations['glmAfter'] = _settle(case, UI_GLM_MATRIX)
    case.screenshot('12-glm-after')


def loot_parsing_ui(case):
    script = (case.runtime.root / 'tools/probes/scripts/loot_ui_inspect.js').read_text(encoding='utf-8')
    case.server.install(script)
    case.client.install(script)
    case.defer('client', 'Probe.lootUiSetTooltipShift(false)')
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

    case.action('server', 'Probe.lootUiGiveJournal()')
    case.action('client', 'Probe.use()')
    wait_for(lambda: case.client.evaluate('Probe.ready()'), lambda r: r['screen'] is not None, timeout=20)
    observations['chestBeforeTake'] = case.client.evaluate('Probe.lootUiChestStacks()')
    chest_path = case.runtime.directory / 'loot-parsing-ui-01-real-chest.png'
    chest_shot = capture_frame(case, chest_path)
    case.record['screenshots'].append(dict(chest_shot, relative=chest_path.name))
    observations['takenSlots'] = case.action('client', 'Probe.lootUiQuickTakeOpenChest()')
    case.action('client', '(Probe.client().player.closeContainer(), Probe.closeScreen())')
    observations['realChestJournal'] = case.server.evaluate(f'Probe.journal({json.dumps(UI_MATRIX)})')
    observations['inventoryRedstone'] = case.server.evaluate('Probe.inventoryCount("minecraft:redstone")')
    observations['realChestClient'] = case.client.evaluate(f'Probe.journal({json.dumps(UI_MATRIX)})')
    observations['unlockForInspection'] = case.action(
        'server', f'Probe.lootUiUnlockPartial({json.dumps(ALL_TABLES)},{json.dumps(["minecraft:nether_star"])})'
    )
    observations['warmCatalog'] = wait_for(
        lambda: _catalog(case), lambda snap: not snap['busy'], timeout=90,
    )
    move_player(case, ARENA_POSITION, (0, -25))
    _open_journal_screen(case)
    _select_table_via_ui(case, UI_MATRIX)

    def inspect_matrix():
        case.screenshot('02-matrix-grid')
        issues = observations['textAndLayoutIssues'] = []
        observations['gridPages'] = _collect_all_grid_pages(case, issues)
        case.action('client', 'Probe.lootUiSetTooltipShift(true)')
        _capture_item(case, 'minecraft:redstone', '03-redstone-tooltip', observations)
        _capture_item(case, 'minecraft:potion', '04-potion-tooltip', observations)
        case.action('client', 'Probe.lootUiSetTooltipShift(false)')
        _detail(case, 'minecraft:redstone', '05-redstone-paths', observations)
        _detail(case, 'minecraft:lapis_lazuli', '06-lapis-paths', observations)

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
