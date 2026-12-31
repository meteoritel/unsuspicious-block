"""从正交复合 Debug 战利品表采集真实开箱/刷扫、服务端目录、GLM 开关契约与客户端界面渲染校验。"""
from dataclasses import replace
import json
import re

from .autojs import ProbeError
from .definition import LaunchNeeds, ScriptModule, WITH_CLIENT, probe
from .fixtures import LOOT_UI, fixture_files
from .loot_ui_scenes import (
    SCENARIO_IN_FLIGHT, active_control, invocation, open_and_take_chest, open_journal_screen,
    scenario_label, scenario_snapshot, select_table_via_ui, settle,
)
from .scenes import ARENA_POSITION, build_scene, move_player, stage_loot_ui_arena
from .spark import save_profile_evidence, start_profile
from .verdicts import Check, wait_for


UI_MATRIX = 'usb_probe:archaeology/debug/ui_matrix'
UI_GLM_MATRIX = 'usb_probe:archaeology/debug/ui_glm_matrix'
UI_GLM_SAMPLED = 'usb_probe:archaeology/debug/ui_glm_sampled'
UI_GLM_WORLD = 'usb_probe:archaeology/debug/ui_glm_world'
UI_TOOL_MATRIX = 'usb_probe:archaeology/debug/ui_tool_matrix'
NATURAL_PARENT = 'usb_probe:archaeology/natural_parent'
DESERT_PYRAMID = 'minecraft:chests/desert_pyramid'
IGLOO_CHEST = 'minecraft:chests/igloo_chest'
RUINED_PORTAL = 'minecraft:chests/ruined_portal'
NATURAL_CHESTS = {
    3: DESERT_PYRAMID, 4: NATURAL_PARENT, 5: 'minecraft:chests/nether_bridge',
    7: 'minecraft:chests/end_city_treasure', 8: 'minecraft:chests/simple_dungeon',
    9: RUINED_PORTAL, 10: IGLOO_CHEST,
}
GLM_BONUS_ITEM = 'minecraft:apple'
EXPECTED_GLM_MOD_KEYS = ('usb_probe', 'usb_loot_probe')

RAW_KEY_PATTERN = re.compile(
    r'(?:^|\s)(?:screen|command|item|block|biome|enchantment|effect|entity|structure|subtitles|tooltip)\.[a-z0-9_.]+'
)
FORMAT_SPEC_PATTERN = re.compile(r'%(?:\d+\$)?[sd]|%s')
TECH_ID_PATTERN = re.compile(r'(?:minecraft|usb_probe|unsuspiciousblock|neoforge|usb_loot_probe):[a-z0-9_./]+')
INTERNAL_ENUM_TOKENS = ('FIDELITY_', 'WORLD_FACT', 'COMPONENT_EXACT', 'NOT_SIMULATED')


def _audit_rendered_tooltip(measured, *, context_label, expect_tooltip):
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
            if TECH_ID_PATTERN.search(text):
                issues.append(f'{context_label} row#{idx}: 普通模式下技术 ID 泄漏 "{text}"')
    return issues, missing


def _grid_page(case, page=None):
    return wait_for(lambda: case.client.evaluate('Probe.lootUiReadGridPageBatch(false)'),
                    lambda view: view and (page is None or view['page'] == page), timeout=20)


def _collect_all_grid_pages(case, capture_targets):
    issues, missing_tooltips, missing_cards = [], [], []
    unlocked = []
    captured = set()
    while True:
        batch = wait_for(lambda: case.client.evaluate('Probe.lootUiReadGridPageBatch(true)'), bool, timeout=20)
        for slot in batch['slots']:
            tip = slot.get('tooltip')
            expect_tip = bool(slot.get('hasLayoutNode'))
            slot_issues, slot_missing = _audit_rendered_tooltip(
                tip,
                context_label=f'p{batch["page"]}:{slot["key"]}',
                expect_tooltip=expect_tip,
            )
            issues.extend(slot_issues)
            missing_tooltips.extend(slot_missing)
            if slot['unlocked'] and slot['key'].startswith('item:'):
                unlocked.append(slot['key'])
            if slot['hasLayoutNode']:
                for item_prefix, shot_name in capture_targets.items():
                    if shot_name not in captured and item_prefix in slot['key']:
                        case.action('client', f'Probe.movePointer({slot["x"]},{slot["y"]})')
                        case.screenshot(shot_name)
                        captured.add(shot_name)

        if batch['page'] + 1 >= batch['pageCount']:
            break
        if not case.action('client', 'Probe.lootUiTurnGridPage(-1)'):
            raise ProbeError(f'网格翻页失败: 当前页 {batch["page"]}/{batch["pageCount"]}')
        _grid_page(case, batch['page'] + 1)

    for item_prefix, shot_name in capture_targets.items():
        if shot_name not in captured:
            missing_cards.append(f'{shot_name}:{item_prefix}')
    return unlocked, issues, missing_tooltips, missing_cards


def _open_grid_entry(case, key):
    page = _grid_page(case)
    while page['page'] > 0:
        if not case.action('client', 'Probe.lootUiTurnGridPage(1)'):
            return False
        page = _grid_page(case, page['page'] - 1)
    while True:
        for slot in page['slots']:
            if key in slot['key']:
                x, y = slot['x'], slot['y']
                case.action('client', f'Probe.movePointer({x}, {y})', path='screen-event')
                case.action('client', f'Probe.uiClickAt({x}, {y})', path='screen-event')
                return True
        if page['page'] + 1 >= page['pageCount']:
            return False
        if not case.action('client', 'Probe.lootUiTurnGridPage(-1)'):
            return False
        page = _grid_page(case, page['page'] + 1)


def _server_preset(case, table, *, preview=False):
    return case.server.evaluate(f'Probe.lootUiNaturalPreset({json.dumps(table)}, {json.dumps(preview)})')


def _check_presets(case, check, expected, **presets):
    actual, bindings = {}, {}
    for name, preset in presets.items():
        if preset is None:
            actual[name] = None
            continue
        actual[name] = preset['naturalEnvironment']
        bindings[name] = {key: value for key, value in preset.items() if key != 'naturalEnvironment'}
    case.check(check, actual, expected, observation=bindings)


def _natural_warnings(path, offset=0):
    with path.open('rb') as log:
        log.seek(offset)
        return [
            line for line in log.read().decode('utf-8', errors='replace').splitlines()
            if re.search(r'(?:\[|/)(?:WARN|ERROR)\]', line) and any(marker in line.casefold() for marker in
                                                                    ('natural environment preset', 'conflicting declarations'))
        ]


LOOT_UI_NEEDS = LaunchNeeds(
    WITH_CLIENT, fixture_files(LOOT_UI),
    language='zh_cn', loot_debug=True, loot_fixture=True, normal_world=True,
    tracked_tables=tuple(NATURAL_CHESTS.values()),
    modules=(ScriptModule('both', 'scripts/loot_ui_inspect.js'),),
)
LOOT_RELOAD = replace(LOOT_UI_NEEDS, own_world=True, own_world_reason='向世界数据包写入声明并重载目录',
                      modules=(*LOOT_UI_NEEDS.modules, ScriptModule('server', 'scripts/catalog_loading.js')))


def _stage_loot(case):
    with case.step(label='布置 Debug 表场地', purpose='setup'):
        case.client
        stage_loot_ui_arena(case)


def _open_chest(case, x, table, *, screenshot_name=None, prepare_only=False):
    query = ("Probe.player().serverLevel().getBlockEntity(new (Probe.type('net.minecraft.core.BlockPos'))"
             f'({x},100,1)).getLootTable()')
    case.equal('开箱前实际绑定的战利品表', case.server.evaluate(f'String({query}.location())'), table)
    return open_and_take_chest(case, (x, 100, 1), (x + .5, 100, -1.5),
                               screenshot_name=screenshot_name, prepare_only=prepare_only)


def _locked_entry(case, table):
    with case.step(label='建立未解锁基线', purpose='setup'):
        case.reset_table(table, reset_after=False)
        query = f'Probe.journal({json.dumps(table)}).unlocked'
        case.equal('服务端未解锁', case.server.evaluate(query), False)
    return query


def _prepare_entries(case, *entries):
    with case.step(label='准备笔记中的目标入口', purpose='setup'):
        opened = False
        for x, table in entries:
            query = f'Probe.journal({json.dumps(table)}).unlocked'
            if not case.server.evaluate(query):
                if opened:
                    build_scene(case, 'clear UsbProbe')
                _open_chest(case, x, table, prepare_only=True)
                opened = True
            wait_for(lambda: case.client.evaluate(query), bool, timeout=20)
        if not opened:
            case.action('server', 'Probe.lootUiGiveJournal()')
        wait_for(lambda: case.client.evaluate('Probe.journalInput()'),
                 lambda view: not view['loading'] and view['item'] == 'unsuspiciousblock:archaeology_journal')
        move_player(case, ARENA_POSITION, (0, -25))


def _open_table(case, table):
    open_journal_screen(case)
    select_table_via_ui(case, table)


def _detail(case, item, filename, missing_cards):
    if not _open_grid_entry(case, item):
        missing_cards.append(f'{filename}:{item}')
        return
    layout = case.stable_layout()
    case.screenshot(filename)
    if any(n['kind'] == 'MODAL' for n in layout['nodes']):
        case.action('client', 'Probe.key(256,0)')
        case.stable_layout()


def _brush_suspicious_block(case, block_pos, player_pos, rotation=(0, 22)):
    bx, by, bz = block_pos
    move_player(case, player_pos, rotation)
    case.action('server', 'Probe.lootUiGiveBrushAndJournal()')
    case.action('client', 'Probe.closeScreen()')
    target = f'Probe.lootUiBlockTarget({bx},{by},{bz})'
    case.expect('主手刷子命中目标', lambda: case.client.evaluate(f'{target} && Probe.entityInput().item'),
                lambda item: item == 'minecraft:brush', expected='minecraft:brush', timeout=20)
    state = f'Probe.lootUiBrushState({bx},{by},{bz})'
    initial = case.server.evaluate(state)
    case.equal('刷拭前的方块与表', (initial['block'], initial['brushable'], initial['lootTable'], initial['pending']),
               ('minecraft:suspicious_sand', True, UI_TOOL_MATRIX, False))
    try:
        case.action('client', 'Probe.holdUse()', path='client-key')
        brushed = wait_for(lambda: case.server.evaluate(state), lambda s: not s['brushable'], timeout=25)
    finally:
        case.action('client', 'Probe.releaseInput()')
    move_player(case, (bx + 0.5, by, bz - 0.5), rotation)
    wait_for(
        lambda: case.server.evaluate(f'Probe.lootUiDroppedItems({bx},{by},{bz})'),
        lambda items: len(items) == 0,
        timeout=15,
    )
    return brushed


def _apply_luck(case, luck, *, capture=False):
    case.click({'name': scenario_label(case, 'params.title')})
    if capture:
        case.screenshot('08-scenario-parameters')
    layout = case.stable_layout()
    luck_name = scenario_label(case, 'params.luck')
    apply_labels = {scenario_label(case, 'params.apply_calculate'), scenario_label(case, 'params.apply')}
    value = str(luck)
    if any(n['visible'] and n['kind'] == 'TEXT_INPUT' and n['name'] == luck_name for n in layout['nodes']):
        case.click({'kind': 'TEXT_INPUT', 'name': luck_name})
        case.action('client', f'Probe.replaceText({json.dumps(value)})', path='screen-event')
        layout = case.stable_layout()
        entered = next(n['value'] for n in layout['nodes']
                       if n['visible'] and n['kind'] == 'TEXT_INPUT' and n['name'] == luck_name)
    else:
        anchor = active_control(layout, apply_labels)['name']
        entered = case.action('client', f'Probe.editNumber({json.dumps(luck_name)}, {json.dumps(value)}, '
                              f'{json.dumps(anchor)})', path='screen-event')
        layout = case.stable_layout()
    case.equal('幸运值编辑框读回', float(entered), luck)
    case.click({'name': active_control(layout, apply_labels)['name']})


def _active_luck(case):
    snapshot = scenario_snapshot(case, UI_MATRIX)
    if snapshot and snapshot['status'] not in SCENARIO_IN_FLIGHT:
        return snapshot['luck']
    return None


def _item_probability_range(snapshot, item_id):
    for item in snapshot.get('items', {}).values():
        if item.get('id') == item_id:
            prob = item.get('probability') or {}
            return prob.get('kind'), prob.get('range')
    return None, None


def _inspect_glm(case):
    """基于 ui_glm_matrix（底表无苹果）+ debug_ui_direct->glm_bonus（产苹果）校验「计入 → 排除 → 恢复」。"""
    before = settle(case, UI_GLM_MATRIX)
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

    apply_labels = {scenario_label(case, 'params.apply_calculate'), scenario_label(case, 'params.apply')}

    def toggle(disabled, frame):
        case.click({'kind': 'CONTROL', 'name': scenario_label(case, 'default_setup')})
        case.click({'kind': 'CONTROL', 'name': mod_label})
        apply = active_control(case.stable_layout(), apply_labels)
        case.click({'kind': 'CONTROL', 'name': apply['name']})
        snapshot = wait_for(
            lambda: scenario_snapshot(case, UI_GLM_MATRIX),
            lambda snap: snap and (target_mod in snap['disabledMods']) == disabled and snap['status'] == 'cached',
            timeout=45,
        )
        case.click('journal/tab/archaeology')
        case.stable_layout()
        case.screenshot(frame)
        return snapshot

    case.equal('GLM 初始开关', before['disabledMods'], [])
    try:
        after = toggle(True, '12-glm-after')
        restored = toggle(False, '12b-glm-restored')
        case.equal('恢复 GLM 场景输入', restored['input'], before['input'])
    except BaseException:
        with case.restore('恢复 GLM 开关'):
            table = json.dumps(UI_GLM_MATRIX)
            case.action('client', f'(Probe.catalogClientBridge().resetControls(Probe.id({table})), true)')
            case.expect('复位后场景输入', lambda: case.client.evaluate(f'Probe.lootUiScenarioSnapshot({table}).input'),
                        lambda actual: actual == before['input'], expected=before['input'])
        raise

    after_kind, after_range = _item_probability_range(after, GLM_BONUS_ITEM)
    restored_kind, restored_range = _item_probability_range(restored, GLM_BONUS_ITEM)
    excluded = after_range is None or after_kind == 'Excluded' or after_range[1] == 0
    included_again = bool(restored_range and restored_range[1] > 0 and restored_kind != 'Excluded')
    contract = dict(targetMod=target_mod, before=dict(kind=before_kind, range=before_range),
                    after=dict(kind=after_kind, range=after_range), restored=dict(kind=restored_kind, range=restored_range))
    case.check(UI_GLM_CONTRACT, [apple_included_before, excluded, included_again], [True, True, True],
               observation=contract)


REAL_CHEST = Check('matrix-chest', '固定红石池在两端解锁笔记并交付至少六份红石', '开箱槽位、背包与双端笔记')
GLM_SAMPLED = Check('glm-sampled', '抽样箱产出一份铜锭或紫水晶碎片', '实际开箱槽位')
GLM_WORLD = Check('glm-world', '晴天替换箱产出一颗钻石', '实际开箱槽位')
TOOL_BRUSH = Check('tool-brush', '刷拭后可疑沙子变为沙子且无待定结算', '服务端方块与方块实体')
UI_SCENARIO_LUCK = Check('scenario-luck', '幸运参数提交后活动场景采用幸运值 2', '客户端场景快照')
UI_TEXT_AND_LAYOUT_CLEAN = Check('ui-text-and-layout-clean', '普通玩家界面无未翻译键、未替换占位符、内部枚举与技术 ID 泄漏', '网格富提示渲染度量')
UI_TARGET_CARDS_PRESENT = Check('ui-target-cards-present', '代表目标卡片存在且活动格位均读到 Tooltip', '活动网格批量快照')
UI_GLM_CONTRACT = Check('ui-glm-contract', 'ui_glm_matrix 经真实箱与 GLM 开关完成计入、排除、恢复闭环', '客户端场景快照与苹果概率')
NATURAL_OPEN = Check('natural-open', '原版箱与父表开箱后双端均解锁对应表', '服务端日志与客户端笔记镜像')
NATURAL_STARTUP_PRESETS = Check('natural-startup-presets', '原版自然环境预设及 ruined_portal 负例', '服务端自然环境预设快照')
NATURAL_PRESET_WARNINGS = Check('natural-preset-warnings', '启动与重载期间零自然预设告警', '服务端日志增量')
NATURAL_PRESET_BINDING = Check('natural-preset-binding', '自然预设仅绑定自身入口而非预览或嵌套表', '客户端调用地址与服务端预览入口')
NATURAL_PRESET_NULL_OVERRIDE = Check('natural-preset-null-override', '显式 null 配置在重载后取消原版自然预设', '重载前后自然环境预设对比')


@probe('loot-ui-chest', purpose='复合表实箱交付与双端解锁', order=20,
       surface='gui', required=(REAL_CHEST,), needs=LOOT_UI_NEEDS)
def loot_ui_chest(case):
    _stage_loot(case)
    query = _locked_entry(case, UI_MATRIX)
    count = 'Probe.inventoryCount("minecraft:redstone")'
    with case.step(REAL_CHEST, frames=('01-real-chest',)) as step:
        before = case.server.evaluate(count)
        stacks = _open_chest(case, 0, UI_MATRIX, screenshot_name='01-real-chest')
        redstone = [stack for stack in stacks if stack['id'] == 'minecraft:redstone']
        total = sum(stack['count'] for stack in redstone)
        step['before'] = dict(inventoryRedstone=before, chestRedstone=redstone)
        case.equal('实箱至少含六份红石', total >= 6, True)
        case.expect('背包红石增量与箱内数量一致', lambda: case.server.evaluate(count),
                    lambda actual: actual == before + total, expected=before + total)
        case.await_check(REAL_CHEST, lambda: (case.server.evaluate(query), case.client.evaluate(query)), (True, True))


def _open_glm_chest(case, x, table, seed):
    with case.step(label='放置指定 GLM 箱', purpose='setup'):
        build_scene(case, f'setblock {x} 100 1 minecraft:chest[facing=north]{{LootTable:"{table}",LootTableSeed:{seed}L}}')
    return _open_chest(case, x, table)


@probe('loot-ui-glm-sampled', purpose='抽样表真实开箱', order=20, required=(GLM_SAMPLED,), needs=LOOT_UI_NEEDS)
def loot_ui_glm_sampled(case):
    _stage_loot(case)
    with case.step(GLM_SAMPLED):
        stacks = _open_glm_chest(case, -2, UI_GLM_SAMPLED, 4)
        allowed = ('minecraft:copper_ingot', 'minecraft:amethyst_shard')
        case.check(GLM_SAMPLED, [(s['id'] in allowed, s['count']) for s in stacks], [(True, 1)], observation=stacks)


@probe('loot-ui-glm-world', purpose='晴天世界替换表真实开箱', order=20, required=(GLM_WORLD,), needs=LOOT_UI_NEEDS)
def loot_ui_glm_world(case):
    _stage_loot(case)
    with case.step(GLM_WORLD):
        case.equal('替换箱开箱时为晴天', case.server.evaluate('Probe.player().serverLevel().isRaining()'), False)
        stacks = _open_glm_chest(case, -3, UI_GLM_WORLD, 5)
        case.check(GLM_WORLD, [(s['id'], s['count']) for s in stacks], [('minecraft:diamond', 1)])


@probe('loot-ui-brush', purpose='工具条件表真实刷拭与结算', order=20, required=(TOOL_BRUSH,), needs=LOOT_UI_NEEDS)
def loot_ui_brush(case):
    _stage_loot(case)
    with case.step(TOOL_BRUSH):
        brushed = _brush_suspicious_block(case, (1, 100, 1), (1.5, 100, -1.5))
        case.check(TOOL_BRUSH, (brushed['block'], brushed['pending']), ('minecraft:sand', False))


def _check_grid(case, issues, missing_tooltips, missing_cards):
    case.check(UI_TEXT_AND_LAYOUT_CLEAN, issues, [])
    case.check(UI_TARGET_CARDS_PRESENT, dict(missingCards=missing_cards, missingTooltips=missing_tooltips),
               dict(missingCards=[], missingTooltips=[]))


@probe('loot-ui-matrix-grid', purpose='复合表网格、富提示与获取路径', order=20, surface='gui',
       required=(UI_TEXT_AND_LAYOUT_CLEAN, UI_TARGET_CARDS_PRESENT), needs=LOOT_UI_NEEDS)
def loot_ui_matrix_grid(case):
    _stage_loot(case)
    _prepare_entries(case, (0, UI_MATRIX))
    frames = ('02-matrix-grid', '03-redstone-tooltip-default', '04-potion-tooltip',
              '05-redstone-paths', '06-pool-item-paths')
    with case.step(UI_TEXT_AND_LAYOUT_CLEAN, UI_TARGET_CARDS_PRESENT, frames=frames):
        _open_table(case, UI_MATRIX)
        case.screenshot('02-matrix-grid')
        unlocked_keys, issues, missing_tips, missing_cards = _collect_all_grid_pages(case, {
            'minecraft:redstone': '03-redstone-tooltip-default',
            'minecraft:potion': '04-potion-tooltip',
        })
        _detail(case, 'minecraft:redstone', '05-redstone-paths', missing_cards)
        detail_target = 'minecraft:lapis_lazuli' if any('minecraft:lapis_lazuli' in k for k in unlocked_keys) else (
            next((k for k in unlocked_keys if 'minecraft:redstone' not in k and 'minecraft:potion' not in k), 'minecraft:potion')
        )
        _detail(case, detail_target, '06-pool-item-paths', missing_cards)
        _check_grid(case, issues, missing_tips, missing_cards)


@probe('loot-ui-scenario', purpose='复合表场景参数、幸运值与大图', order=20,
       surface='gui', required=(UI_SCENARIO_LUCK,), needs=LOOT_UI_NEEDS)
def loot_ui_scenario(case):
    _stage_loot(case)
    _prepare_entries(case, (0, UI_MATRIX))
    with case.step(UI_SCENARIO_LUCK, frames=('07-scenario-initial',)):
        _open_table(case, UI_MATRIX)
        case.click('journal/tab/scenario')
        initial = settle(case, UI_MATRIX)['luck']
        case.screenshot('07-scenario-initial')
    try:
        frames = ('08-scenario-parameters', '09-scenario-luck2', '10-scenario-lightbox')
        with case.step(UI_SCENARIO_LUCK, frames=frames):
            _apply_luck(case, 2, capture=True)
            case.await_check(UI_SCENARIO_LUCK, lambda: _active_luck(case), 2)
            case.screenshot('09-scenario-luck2')
            case.click({'name': scenario_label(case, 'frame.expand')})
            case.screenshot('10-scenario-lightbox')
            case.action('client', 'Probe.key(256,0)')
    finally:
        # resetControls 保留幸运值，须经原编辑器提交进入场景时的值。
        with case.restore('恢复幸运值'):
            if 'failedStep' in case.record:
                case.action('client', 'Probe.closeScreen()')
                _open_table(case, UI_MATRIX)
                case.click('journal/tab/scenario')
            _apply_luck(case, initial)
            case.expect('场景幸运值已恢复', lambda: _active_luck(case),
                        lambda actual: actual == initial, expected=initial)


@probe('loot-ui-glm', purpose='实箱 GLM 计入、排除与恢复', order=20,
       surface='gui', required=(UI_GLM_CONTRACT,), needs=LOOT_UI_NEEDS)
def loot_ui_glm(case):
    _stage_loot(case)
    _prepare_entries(case, (-1, UI_GLM_MATRIX))
    with case.step(UI_GLM_CONTRACT, frames=('11-glm-before', '12-glm-after', '12b-glm-restored')):
        _open_table(case, UI_GLM_MATRIX)
        _inspect_glm(case)


def _natural_open(case, x, check):
    _stage_loot(case)
    table = NATURAL_CHESTS[x]
    query = _locked_entry(case, table)
    with case.step(check) as step:
        step['before'] = dict(stacks=_open_chest(case, x, table))
        case.await_check(check, lambda: (case.server.evaluate(query), case.client.evaluate(query)),
                         (True, True), timeout=20)
    return table


def _natural_preset(case, x, opening, check):
    table = _natural_open(case, x, opening)
    with case.step(check, purpose='observation'):
        _check_presets(case, check, {'entry': table != RUINED_PORTAL}, entry=_server_preset(case, table))


@probe('loot-ui-natural-parent', purpose='自然预设父表真实开箱与解锁', order=20,
       required=(NATURAL_OPEN,), needs=LOOT_UI_NEEDS)
def loot_ui_natural_parent(case):
    _natural_open(case, 4, NATURAL_OPEN)


@probe('loot-ui-natural-desert-pyramid', purpose='沙漠神殿开箱与自然预设', order=20,
       required=(NATURAL_OPEN, NATURAL_STARTUP_PRESETS), needs=LOOT_UI_NEEDS)
def loot_ui_natural_desert_pyramid(case):
    _natural_preset(case, 3, NATURAL_OPEN, NATURAL_STARTUP_PRESETS)


@probe('loot-ui-natural-nether-bridge', purpose='下界要塞开箱与自然预设', order=20,
       required=(NATURAL_OPEN, NATURAL_STARTUP_PRESETS), needs=LOOT_UI_NEEDS)
def loot_ui_natural_nether_bridge(case):
    _natural_preset(case, 5, NATURAL_OPEN, NATURAL_STARTUP_PRESETS)


@probe('loot-ui-natural-end-city-treasure', purpose='末地城开箱与自然预设', order=20,
       required=(NATURAL_OPEN, NATURAL_STARTUP_PRESETS), needs=LOOT_UI_NEEDS)
def loot_ui_natural_end_city_treasure(case):
    _natural_preset(case, 7, NATURAL_OPEN, NATURAL_STARTUP_PRESETS)


@probe('loot-ui-natural-simple-dungeon', purpose='地牢开箱与自然预设', order=20,
       required=(NATURAL_OPEN, NATURAL_STARTUP_PRESETS), needs=LOOT_UI_NEEDS)
def loot_ui_natural_simple_dungeon(case):
    _natural_preset(case, 8, NATURAL_OPEN, NATURAL_STARTUP_PRESETS)


@probe('loot-ui-natural-ruined-portal', purpose='废弃传送门开箱与自然预设', order=20,
       required=(NATURAL_OPEN, NATURAL_STARTUP_PRESETS), needs=LOOT_UI_NEEDS)
def loot_ui_natural_ruined_portal(case):
    _natural_preset(case, 9, NATURAL_OPEN, NATURAL_STARTUP_PRESETS)


@probe('loot-ui-natural-igloo-chest', purpose='雪屋开箱与自然预设', order=20,
       required=(NATURAL_OPEN, NATURAL_STARTUP_PRESETS), needs=LOOT_UI_NEEDS)
def loot_ui_natural_igloo_chest(case):
    _natural_preset(case, 10, NATURAL_OPEN, NATURAL_STARTUP_PRESETS)


@probe('loot-ui-natural-contexts', purpose='自然预设在入口、预览与嵌套调用中的绑定', order=21,
       surface='gui', required=(NATURAL_PRESET_BINDING,), needs=LOOT_UI_NEEDS)
def loot_ui_natural_contexts(case):
    _stage_loot(case)
    _prepare_entries(case, (3, DESERT_PYRAMID), (4, NATURAL_PARENT))
    with case.step(NATURAL_PRESET_BINDING, frames=('16-natural-entry', '15-natural-nested')):
        preview = _server_preset(case, DESERT_PYRAMID, preview=True)
        _open_table(case, DESERT_PYRAMID)
        case.click('journal/tab/scenario')
        entry = invocation(case, DESERT_PYRAMID, kind='ENTRY', root=DESERT_PYRAMID)
        case.screenshot('16-natural-entry')

        select_table_via_ui(case, NATURAL_PARENT)
        if not _open_grid_entry(case, f'table:{DESERT_PYRAMID}'):
            raise AssertionError('父表考古网格缺少沙漠神殿子表')
        case.click('journal/tab/scenario')
        nested = invocation(case, DESERT_PYRAMID, kind='ENTRY', root=NATURAL_PARENT)
        case.screenshot('15-natural-nested')
        _check_presets(case, NATURAL_PRESET_BINDING, dict(entry=True, preview=False, nested=False),
                       entry=entry, preview=preview, nested=nested)


@probe('loot-ui-natural-reload', purpose='雪屋显式空覆盖与启动、重载预设告警', order=20,
       required=(NATURAL_PRESET_WARNINGS, NATURAL_PRESET_NULL_OVERRIDE), needs=LOOT_RELOAD)
def loot_ui_natural_reload(case):
    _stage_loot(case)
    _prepare_entries(case, (10, IGLOO_CHEST))
    with case.step(NATURAL_PRESET_WARNINGS, NATURAL_PRESET_NULL_OVERRIDE) as step:
        log = case.runtime.console.log
        startup = _natural_warnings(log)
        before = _server_preset(case, IGLOO_CHEST)
        root = case.runtime.directory / 'server/world/datapacks/usb_probe/data'
        target = root / 'unsuspiciousblock/unsuspiciousblock/loot_table_context_priors/igloo.json'
        target.parent.mkdir(parents=True, exist_ok=True)
        override = {'schema_version': 1, 'tables': {'ids': [IGLOO_CHEST]}, 'default_context': None}
        target.write_text(json.dumps(override), encoding='utf-8')
        step['override'] = {'path': str(target), 'resource': override}
        log_offset = log.stat().st_size
        case.reload_resources(timeout=90)
        after = _server_preset(case, IGLOO_CHEST)
        warnings = dict(startup=startup, reload=_natural_warnings(log, log_offset))
        case.check(NATURAL_PRESET_WARNINGS, warnings, dict(startup=[], reload=[]))
        _check_presets(case, NATURAL_PRESET_NULL_OVERRIDE, dict(before=True, after=False), before=before, after=after)


@probe('loot-ui-reload', purpose='物品变体重载后的网格和富提示', order=20, surface='gui',
       required=(UI_TEXT_AND_LAYOUT_CLEAN, UI_TARGET_CARDS_PRESENT), needs=LOOT_RELOAD)
def loot_ui_reload(case):
    _stage_loot(case)
    _prepare_entries(case, (0, UI_MATRIX))
    with case.step(UI_TEXT_AND_LAYOUT_CLEAN, UI_TARGET_CARDS_PRESENT, label='重载物品变体声明', purpose='setup') as step:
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
        step['reloadDeclarations'] = declarations
        spark = start_profile(case.runtime)
        try:
            case.reload_resources(timeout=90)
            query = f'Probe.catalogProgress({json.dumps(UI_MATRIX)}).busy'
            wait_for(lambda: case.server.evaluate(query), lambda busy: not busy, timeout=90)
        finally:
            step['spark'] = save_profile_evidence(case.runtime, spark)
    with case.step(UI_TEXT_AND_LAYOUT_CLEAN, UI_TARGET_CARDS_PRESENT,
                   frames=('13-reloaded-redstone', '14-reloaded-potion')):
        _open_table(case, UI_MATRIX)
        _, issues, missing_tips, missing_cards = _collect_all_grid_pages(case, {
            'minecraft:redstone': '13-reloaded-redstone',
            'minecraft:potion': '14-reloaded-potion',
        })
        _check_grid(case, issues, missing_tips, missing_cards)
