"""从正交复合 Debug 战利品表采集真实开箱/刷扫、服务端目录、GLM 开关契约与客户端界面渲染校验。"""
import json
import re

from .autojs import ProbeError
from .cases import catalog_generation
from .definition import ProbeSpec, ScriptModule
from .fixtures import LOOT_UI, fixture_files
from .runtime import LaunchNeeds, WITH_CLIENT
from .scenes import ARENA_POSITION, build_scene, move_player, require_blocks, stage_loot_ui_arena
from .spark import save_profile_evidence, start_profile
from .verdicts import Check, wait_for


UI_MATRIX = 'usb_probe:archaeology/debug/ui_matrix'
UI_GLM_MATRIX = 'usb_probe:archaeology/debug/ui_glm_matrix'
UI_GLM_SAMPLED = 'usb_probe:archaeology/debug/ui_glm_sampled'
UI_GLM_WORLD = 'usb_probe:archaeology/debug/ui_glm_world'
UI_TOOL_MATRIX = 'usb_probe:archaeology/debug/ui_tool_matrix'
CYCLE_A = 'usb_probe:archaeology/debug/matrix_cycle_a'
NATURAL_PARENT = 'usb_probe:archaeology/natural_parent'
DESERT_PYRAMID = 'minecraft:chests/desert_pyramid'
IGLOO_CHEST = 'minecraft:chests/igloo_chest'
RUINED_PORTAL = 'minecraft:chests/ruined_portal'
NATURAL_CHESTS = {
    3: DESERT_PYRAMID, 4: NATURAL_PARENT, 5: 'minecraft:chests/nether_bridge',
    7: 'minecraft:chests/end_city_treasure', 8: 'minecraft:chests/simple_dungeon',
    9: RUINED_PORTAL, 10: IGLOO_CHEST,
}
ALL_TABLES = (UI_MATRIX, UI_GLM_MATRIX, UI_GLM_SAMPLED, UI_GLM_WORLD, UI_TOOL_MATRIX)
SCENARIO_IN_FLIGHT = ('pending', 'querying', 'retrieving')
GLM_BONUS_ITEM = 'minecraft:apple'
EXPECTED_GLM_MOD_KEYS = ('usb_probe', 'usb_loot_probe')

RAW_KEY_PATTERN = re.compile(
    r'(?:^|\s)(?:screen|command|item|block|biome|enchantment|effect|entity|structure|subtitles|tooltip)\.[a-z0-9_.]+'
)
FORMAT_SPEC_PATTERN = re.compile(r'%(?:\d+\$)?[sd]|%s')
TECH_ID_PATTERN = re.compile(r'(?:minecraft|usb_probe|unsuspiciousblock|neoforge|usb_loot_probe):[a-z0-9_./]+')
INTERNAL_ENUM_TOKENS = ('FIDELITY_', 'WORLD_FACT', 'COMPONENT_EXACT', 'NOT_SIMULATED')


def _audit_rendered_tooltip(measured, *, allow_tech_ids=False, context_label='', expect_tooltip=True):
    """审计单格富提示，明确区分「完成观测无命中」与「目标缺失/无 Tooltip」。"""
    issues = []
    missing = []
    if not measured or not measured.get('hasTooltip'):
        if expect_tooltip:
            reason = measured.get('reason', 'hasTooltip=false') if isinstance(measured, dict) else 'null_measurement'
            missing.append(f'{context_label}: 未读到 Tooltip ({reason})')
        return issues, missing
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
    return issues, missing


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


def _read_page_batch(case):
    return wait_for(
        lambda: case.client.evaluate('Probe.lootUiReadGridPageBatch()'),
        lambda v: v is not None and len(v.get('slots', ())) > 0,
        timeout=20,
    )


def _collect_all_grid_pages(
    case,
    ux_issues,
    missing_tooltips,
    observations,
    *,
    allow_tech_ids=False,
    label_prefix='zh',
    capture_targets=None,
):
    """每页单次批量读回真实格位与富提示度量，并在正向翻页途中就地截取指定代表卡。"""
    pages = []
    seen_page_sigs = set()
    captured = set()
    targets = dict(capture_targets or {})

    while True:
        batch = _read_page_batch(case)
        sig = (batch['page'], tuple(s['key'] for s in batch['slots']))
        if sig in seen_page_sigs:
            break
        seen_page_sigs.add(sig)
        page_entries = []
        for slot in batch['slots']:
            tip = slot.get('tooltip')
            expect_tip = bool(slot.get('hasLayoutNode'))
            slot_issues, slot_missing = _audit_rendered_tooltip(
                tip,
                allow_tech_ids=allow_tech_ids,
                context_label=f'{label_prefix}:p{batch["page"]}:{slot["key"]}',
                expect_tooltip=expect_tip,
            )
            ux_issues.extend(slot_issues)
            missing_tooltips.extend(slot_missing)
            page_entries.append({'slot': slot, 'tooltip': tip})

            if slot.get('hasLayoutNode'):
                for item_prefix, shot_name in targets.items():
                    if shot_name not in captured and item_prefix in slot['key']:
                        case.action('client', f'Probe.movePointer({slot["x"]},{slot["y"]})')
                        observations[shot_name] = {'slot': slot, 'tooltip': tip}
                        case.screenshot(shot_name)
                        captured.add(shot_name)

        pages.append({'page': batch['page'], 'pageCount': batch['pageCount'], 'entries': page_entries})
        if batch['page'] + 1 >= batch['pageCount']:
            break
        if not case.action('client', 'Probe.lootUiTurnGridPage(-1)'):
            raise ProbeError(f'网格翻页失败: 当前页 {batch["page"]}/{batch["pageCount"]}')
        wait_for(
            lambda: case.client.evaluate('Probe.lootUiReadGridPageBatch()'),
            lambda v: v is not None and v['page'] > batch['page'],
            timeout=15,
        )

    for item_prefix, shot_name in targets.items():
        if shot_name not in captured:
            observations[shot_name] = {'missingCard': item_prefix}
            observations.setdefault('missingCards', []).append(f'{shot_name}:{item_prefix}')
    return pages


def _hover_key_across_pages(case, key_prefix):
    """在网格分页中定位目标 key（或前缀）并悬停到该格中心，返回 slot。"""
    cur = _read_page_batch(case)
    while cur['page'] > 0:
        if not case.action('client', 'Probe.lootUiTurnGridPage(1)'):
            break
        prev_page = cur['page']
        cur = wait_for(
            lambda: case.client.evaluate('Probe.lootUiReadGridPageBatch()'),
            lambda v: v is not None and v['page'] < prev_page,
            timeout=15,
        )
    while True:
        for slot in cur['slots']:
            if key_prefix in slot['key'] and slot.get('hasLayoutNode'):
                case.action('client', f'Probe.movePointer({slot["x"]},{slot["y"]})')
                return slot
        if cur['page'] + 1 >= cur['pageCount']:
            return None
        prev_page = cur['page']
        if not case.action('client', 'Probe.lootUiTurnGridPage(-1)'):
            return None
        cur = wait_for(
            lambda: case.client.evaluate('Probe.lootUiReadGridPageBatch()'),
            lambda v: v is not None and v['page'] > prev_page,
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
    observations['targets'] = targets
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
    case.click(child['key'])
    case.click('journal/tab/scenario')
    observations['nested'] = _invocation(case, DESERT_PYRAMID, kind='ENTRY', root=NATURAL_PARENT)
    case.screenshot('15-natural-nested')


def _detail(case, item, filename, observations):
    match = _hover_key_across_pages(case, item)
    if match is None:
        observations[filename] = {'missingCard': item}
        observations.setdefault('missingCards', []).append(f'{filename}:{item}')
        return
    case.click(match['key'])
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
    except AssertionError as error:
        case.runtime.require_live_processes()
        case.record.setdefault('sectionErrors', {})[name] = {'kind': 'fail', 'message': str(error)}
        try:
            if case.client.evaluate('Probe.ready()')['screen'] is not None:
                case.screenshot(f'{name}-interrupted')
        except Exception as capture_error:
            case.record.setdefault('sectionCaptureErrors', {})[name] = str(capture_error)
    except (ProbeError, StopIteration) as error:
        case.runtime.require_live_processes()
        case.record.setdefault('sectionErrors', {})[name] = {'kind': 'error', 'message': str(error)}
        try:
            if case.client.evaluate('Probe.ready()')['screen'] is not None:
                case.screenshot(f'{name}-interrupted')
        except Exception as capture_error:
            case.record.setdefault('sectionCaptureErrors', {})[name] = str(capture_error)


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
    match = next((node for node in layout['nodes'] if node['visible'] and node['enabled']
                  and node['kind'] == 'CONTROL' and node['name'] in names), None)
    if match is None:
        raise AssertionError(f'活动布局缺少预期按钮控件: {sorted(names)}')
    return match


def _record_findings(case, observations):
    """把采集到的 UI 事实投影为通用发现项，供报告与摘要消费。"""
    for message in observations.get('textAndLayoutIssues', ()):
        case.finding('ui.text-layout', 'warn', message)
    for message in observations.get('reloadedTextIssues', ()):
        case.finding('ui.text-layout-reloaded', 'warn', message)
    for entry in observations.get('missingCards', ()):
        case.finding('ui.missing-card', 'warn', str(entry))
    for entry in (*observations.get('missingTooltips', ()), *observations.get('reloadedMissingTooltips', ())):
        case.finding('ui.missing-tooltip', 'warn', str(entry))
    before = observations.get('glmBefore')
    if isinstance(before, dict) and 'controllableMods' in before and not before['controllableMods']:
        case.finding('ui.empty-controllable-mods', 'warn', 'GLM 对照场景未读到可控模组')
    contract = observations.get('glmContract')
    if isinstance(contract, dict):
        case.finding('ui.glm-contract', 'info', 'GLM 计入、排除与恢复契约', contract)


def _item_probability_range(snapshot, item_id):
    for item in snapshot.get('items', {}).values():
        if item.get('id') == item_id:
            prob = item.get('probability') or {}
            return prob.get('kind'), prob.get('range')
    return None, None


def _inspect_glm(case, observations):
    """基于 ui_glm_matrix（底表无苹果）+ debug_ui_direct->glm_bonus（产苹果）校验「计入 → 排除 → 恢复」。"""
    case.action('client', 'Probe.closeScreen()')
    _open_journal_screen(case)
    _select_table_via_ui(case, UI_GLM_MATRIX)
    before = observations['glmBefore'] = _settle(case, UI_GLM_MATRIX)
    case.screenshot('11-glm-before')

    mods = before.get('controllableMods') or {}
    target_mod = next((mod_id for mod_id in EXPECTED_GLM_MOD_KEYS if mod_id in mods), None)
    if target_mod is None:
        raise AssertionError(
            f'ui_glm_matrix 按契约应存在可控 GLM 模组 {EXPECTED_GLM_MOD_KEYS}，实际 controllableMods={mods}'
        )
    mod_label = mods[target_mod]
    before_kind, before_range = _item_probability_range(before, GLM_BONUS_ITEM)
    apple_included_before = bool(before_range and before_range[1] > 0 and before_kind != 'Excluded')

    apply_labels = {_label(case, 'params.apply_calculate'), _label(case, 'params.apply')}

    # 排除目标 GLM 模组
    case.click({'kind': 'CONTROL', 'name': _label(case, 'default_setup')})
    observations['glmExcludeClick'] = case.click({'kind': 'CONTROL', 'name': mod_label})
    apply = _active_control(case.stable_layout(), apply_labels)
    case.click({'kind': 'CONTROL', 'name': apply['name']})
    after = observations['glmAfter'] = wait_for(
        lambda: _snapshot(case, UI_GLM_MATRIX),
        lambda snap: snap and target_mod in snap['disabledMods'] and snap['status'] == 'cached',
        timeout=45,
    )
    case.click('journal/tab/archaeology')
    case.stable_layout()
    case.screenshot('12-glm-after')
    after_kind, after_range = _item_probability_range(after, GLM_BONUS_ITEM)
    apple_excluded_after = (after_range is None) or (after_kind == 'Excluded') or (after_range[1] == 0)

    # 恢复目标 GLM 模组
    case.click({'kind': 'CONTROL', 'name': _label(case, 'default_setup')})
    observations['glmRestoreClick'] = case.click({'kind': 'CONTROL', 'name': mod_label})
    apply_restore = _active_control(case.stable_layout(), apply_labels)
    case.click({'kind': 'CONTROL', 'name': apply_restore['name']})
    restored = observations['glmRestored'] = wait_for(
        lambda: _snapshot(case, UI_GLM_MATRIX),
        lambda snap: snap and target_mod not in snap['disabledMods'] and snap['status'] == 'cached',
        timeout=45,
    )
    case.click('journal/tab/archaeology')
    case.stable_layout()
    case.screenshot('12b-glm-restored')
    restored_kind, restored_range = _item_probability_range(restored, GLM_BONUS_ITEM)
    apple_restored_after = bool(restored_range and restored_range[1] > 0 and restored_kind != 'Excluded')

    observations['glmContract'] = dict(
        targetMod=target_mod,
        modLabel=mod_label,
        before=dict(kind=before_kind, range=before_range),
        after=dict(kind=after_kind, range=after_range),
        restored=dict(kind=restored_kind, range=restored_range),
        appleIncludedBefore=apple_included_before,
        appleExcludedAfter=apple_excluded_after,
        appleRestoredAfter=apple_restored_after,
    )


def loot_parsing_ui(case):
    stage_loot_ui_arena(case)
    observations = case.record['observations'] = {}
    observations['coldCatalog'] = _catalog(case, (*ALL_TABLES, CYCLE_A))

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
        missing_tips = observations['missingTooltips'] = []
        pages = observations['gridPages'] = _collect_all_grid_pages(
            case,
            issues,
            missing_tips,
            observations,
            capture_targets={
                'minecraft:redstone': '03-redstone-tooltip-default',
                'minecraft:potion': '04-potion-tooltip',
            },
        )
        unlocked_keys = [
            entry['slot']['key']
            for page in pages for entry in page['entries']
            if entry['slot']['unlocked'] and entry['slot']['key'].startswith('item:')
        ]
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
        spark = start_profile(case.runtime)
        log_offset = case.runtime.console.log.stat().st_size
        try:
            case.reload_resources(timeout=90)
            observations['reloadedCatalog'] = wait_for(
                lambda: _catalog(case, (UI_MATRIX,)), lambda snap: not snap['busy'], timeout=90,
            )
            nature['iglooAfterReload'] = _natural_presets(case, [IGLOO_CHEST])[IGLOO_CHEST]
            nature['reloadWarnings'] = _natural_warnings(case.runtime.console.log, log_offset)
            observations['reloadedJournal'] = case.server.evaluate(f'Probe.journal({json.dumps(UI_MATRIX)})')
        finally:
            observations['spark'] = save_profile_evidence(case.runtime, spark)
        move_player(case, ARENA_POSITION, (0, -25))
        _open_journal_screen(case)
        _select_table_via_ui(case, UI_MATRIX)
        issues = observations['reloadedTextIssues'] = []
        reloaded_missing = observations['reloadedMissingTooltips'] = []
        observations['reloadedGridPages'] = _collect_all_grid_pages(
            case,
            issues,
            reloaded_missing,
            observations,
            label_prefix='zh-reloaded',
            capture_targets={
                'minecraft:redstone': '13-reloaded-redstone',
                'minecraft:potion': '14-reloaded-potion',
            },
        )

    _observe_section(case, 'reload', inspect_reload)
    _record_findings(case, observations)
    if errors := case.record.get('sectionErrors'):
        if any(entry.get('kind') == 'error' for entry in errors.values()):
            raise ProbeError(f'有区段发生工具或采集错误：{errors}')
        raise AssertionError(f'有区段断言未通过：{errors}')

    case.check(
        'ui-text-and-layout-clean',
        dict(initial=observations.get('textAndLayoutIssues', []), reloaded=observations.get('reloadedTextIssues', [])),
        dict(initial=[], reloaded=[]),
    )
    case.check(
        'ui-target-cards-present',
        dict(
            missingCards=observations.get('missingCards', []),
            missingTooltips=observations.get('missingTooltips', []) + observations.get('reloadedMissingTooltips', []),
        ),
        dict(missingCards=[], missingTooltips=[]),
    )
    glm_contract = observations.get('glmContract') or {}
    case.check(
        'ui-glm-contract',
        dict(
            includedBefore=glm_contract.get('appleIncludedBefore'),
            excludedAfter=glm_contract.get('appleExcludedAfter'),
            restoredAfter=glm_contract.get('appleRestoredAfter'),
        ),
        dict(includedBefore=True, excludedAfter=True, restoredAfter=True),
        observation=glm_contract,
    )

    startup_presets = nature['startupPresets']
    expected_presets = {table: (table != RUINED_PORTAL) for table in nature['targets']}
    actual_presets = {table: bool(preset and preset['naturalEnvironment']) for table, preset in startup_presets.items()}
    case.check('natural-startup-presets', actual_presets, expected_presets, observation=startup_presets)
    case.check('natural-preset-warnings', nature['startupWarnings'] + nature['reloadWarnings'], [])
    case.check('natural-preset-binding',
               [nature[key]['naturalEnvironment'] for key in ('entry', 'preview', 'nested')], [True, False, False])
    case.check('natural-preset-null-override',
               [nature[key]['naturalEnvironment'] for key in ('iglooBeforeReload', 'iglooAfterReload')], [True, False])


PROBES = {
    'loot-parsing-ui': ProbeSpec(
        loot_parsing_ui, 'gui', '采集复合 Debug 表的原生掉落、笔记与重载前后状态',
        (Check('ui-text-and-layout-clean', '普通玩家界面无未翻译键、未替换占位符、内部枚举与技术 ID 泄漏', '网格富提示渲染度量'),
         Check('ui-target-cards-present', '代表目标卡片存在且活动格位均读到 Tooltip', '活动网格批量快照'),
         Check('ui-glm-contract', 'ui_glm_matrix 经真实箱与 GLM 开关完成计入、排除、恢复闭环', '客户端场景快照与苹果概率'),
         Check('natural-startup-presets', '启动后声明的原版自然环境预设键集与 ruined_portal 负例', '服务端自然环境预设快照'),
         Check('natural-preset-warnings', '启动与重载期间零自然预设告警', '服务端日志增量'),
         Check('natural-preset-binding', '自然预设仅绑定自身入口而非预览或嵌套表', '服务端自然环境预设快照'),
         Check('natural-preset-null-override', '显式 null 配置在重载后取消原版自然预设', '重载前后自然环境预设对比')),
        LaunchNeeds(WITH_CLIENT, fixture_files(LOOT_UI), language='zh_cn', loot_debug=True, loot_fixture=True,
                    own_world=True, own_world_reason='启用调试与夹具模组、改写普通世界与动态注入变体声明',
                    normal_world=True, tracked_tables=tuple(NATURAL_CHESTS.values())),
        modules=(ScriptModule('both', 'scripts/loot_ui_inspect.js'),),
    ),
}
