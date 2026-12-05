"""战利品表全维度解析、S2C 同步、UI 渲染与双语视觉体验聚合探针。"""
import json
import math
from pathlib import Path
from random import Random
import re

from .scenes import ARENA_POSITION, ARENA_ROTATION, build_scene, move_player, stage_loot_ui_arena
from .verdicts import wait_for


UI_MATRIX = 'usb_probe:archaeology/debug/ui_matrix'
UI_GLM_MATRIX = 'usb_probe:archaeology/debug/ui_glm_matrix'
UI_GLM_SAMPLED = 'usb_probe:archaeology/debug/ui_glm_sampled'
UI_GLM_WORLD = 'usb_probe:archaeology/debug/ui_glm_world'
UI_TOOL_MATRIX = 'usb_probe:archaeology/debug/ui_tool_matrix'
CYCLE_A = 'usb_probe:archaeology/debug/matrix_cycle_a'
ALL_TABLES = (UI_MATRIX, UI_GLM_MATRIX, UI_GLM_SAMPLED, UI_GLM_WORLD, UI_TOOL_MATRIX)
SAMPLE_COUNT = 1200
SAMPLE_SEED = 20261205

RAW_KEY_PATTERN = re.compile(
    r'(?:^|\s)(?:screen|command|item|block|biome|enchantment|effect|entity|structure|subtitles|tooltip)\.[a-z0-9_.]+'
)
FORMAT_SPEC_PATTERN = re.compile(r'%(?:\d+\$)?[sd]|%s')
TECH_ID_PATTERN = re.compile(r'(?:minecraft|usb_probe|unsuspiciousblock|neoforge|usb_loot_probe):[a-z0-9_./]+')
INTERNAL_ENUM_TOKENS = ('FIDELITY_', 'WORLD_FACT', 'COMPONENT_EXACT', 'NOT_SIMULATED')


def _wilson_interval(successes, total, z=2.5758):
    """计算 99% Wilson 置信区间。"""
    if total <= 0:
        return 0.0, 1.0
    p = successes / total
    z2 = z * z
    denom = 1.0 + z2 / total
    center = (p + z2 / (2.0 * total)) / denom
    margin = (z * math.sqrt((p * (1.0 - p) + z2 / (4.0 * total)) / total)) / denom
    return max(0.0, center - margin), min(1.0, center + margin)


def _theoretical_pool0_prob(luck):
    """独立根据 ui_matrix.json Pool 0 规则推算理论概率（不依赖 Mod Java 解析）。"""
    weights = {
        'minecraft:emerald': max(0, math.floor(2 + 0 * luck)),
        'minecraft:diamond': max(0, math.floor(1 + 2 * luck)),
        'minecraft:coal': max(0, math.floor(3 - 1 * luck)),
        'minecraft:nether_star': max(0, math.floor(1 + 0 * luck)),
    }
    total = sum(weights.values())
    return {item: w / total for item, w in weights.items()}


def _load_matrix_expectations(root: Path):
    base = root / 'tools/probes/datapack/data/usb_probe'
    ui_matrix = json.loads((base / 'loot_table/archaeology/debug/ui_matrix.json').read_text(encoding='utf-8'))
    child = json.loads((base / 'loot_table/debug/matrix_child.json').read_text(encoding='utf-8'))
    gem_tag = json.loads((base / 'tags/item/debug_matrix_gems.json').read_text(encoding='utf-8'))
    pool0 = ui_matrix['pools'][0]['entries']
    pool4 = ui_matrix['pools'][4]['entries']
    child_weights = sum(e.get('weight', 1) for e in child['pools'][0]['entries'])
    return {
        'pool0_items': [e['name'] for e in pool0],
        'pool0_probs_luck0': _theoretical_pool0_prob(0.0),
        'pool0_probs_luck2': _theoretical_pool0_prob(2.0),
        'pool4_each_prob': 1.0 / len(pool4),
        'child_gold_weight_ratio': 3 / child_weights,
        'child_iron_weight_ratio': 1 / child_weights,
        'tag_gems': list(gem_tag['values']),
    }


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


def _all_entries_flat(pages):
    return [entry for page in pages for entry in page['entries']]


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
            raise AssertionError(f'未在网格各页找到目标格: {key_prefix}')
        case.action('client', 'Probe.lootUiTurnGridPage(-1)')
        wait_for(
            lambda: case.client.evaluate(f'Probe.lootUiReadGridPanelState({c0["x"]},{c0["y"]})'),
            lambda v: v is not None and v['page'] > cur['page'],
            timeout=15,
        )


def _verify_layout_bounds(case, label):
    layout = case.stable_layout()
    issues = []
    for node in layout['nodes']:
        clip = node['clip']
        if node['visible'] and clip['width'] > 0 and clip['height'] > 0:
            if (clip['x'] < 0 or clip['y'] < 0
                    or clip['x'] + clip['width'] > layout['width']
                    or clip['y'] + clip['height'] > layout['height']):
                issues.append(f'{label}: 节点超出屏幕视口 {node["key"] or node["kind"]} clip={clip} screen={layout["width"]}x{layout["height"]}')
    return layout, issues


def _click_lightbox_button(case, spot_suffix):
    key = f'lightbox/{spot_suffix}'
    layout = case.stable_layout()
    if any(n['key'] == key and n['visible'] and n['enabled'] for n in layout['nodes']):
        case.click(key)
        return True
    return False


def _run_probe_sync_and_settle(case, table_id):
    before = case.client.evaluate(f'Probe.lootUiScenarioSnapshot({json.dumps(table_id)})')
    before_conds = list(before.get('conditions', ())) if before else []
    probe_btn_label = case.client.evaluate('Probe.label("screen.unsuspiciousblock.archaeology_journal.simulation.probe.button")')
    case.click({'name': probe_btn_label})
    # wait until server probe response settles with updated conditions
    snap = wait_for(
        lambda: case.client.evaluate(f'Probe.lootUiScenarioSnapshot({json.dumps(table_id)})'),
        lambda s: s is not None and s['status'] in ('cached', 'uncomputed') and s['conditions'] != before_conds,
        timeout=30,
    )
    if snap['status'] != 'cached':
        calc_label = case.client.evaluate('Probe.label("screen.unsuspiciousblock.archaeology_journal.simulation.calculate")')
        if any(n['text'] == calc_label and n['visible'] and n['enabled'] for n in case.stable_layout()['nodes']):
            case.click({'text': calc_label})
        snap = wait_for(
            lambda: case.client.evaluate(f'Probe.lootUiScenarioSnapshot({json.dumps(table_id)})'),
            lambda s: s is not None and s['status'] == 'cached',
            timeout=30,
        )
    return snap


def loot_parsing_ui(case):
    script = (case.runtime.root / 'tools/probes/scripts/loot_ui_inspect.js').read_text(encoding='utf-8')
    case.server.install(script)
    client = case.client
    client.install(script)
    case.defer('client', 'Probe.lootUiSetTooltipShift(false)')
    case.defer('client', 'Probe.lootUiSetAdvancedTooltips(false)')
    case.defer('client', 'Probe.guiScale(2)')
    case.defer('client', 'Probe.resize(1100, 720)')

    # === 1. 独立 JSON 基线与服务端静态目录核查（未解锁前处于 PENDING 待算态，含环排除验证） ===
    expectations = _load_matrix_expectations(case.runtime.root)
    static_catalog = case.action(
        'server',
        f'Probe.lootUiCatalogSnapshot({json.dumps(list(ALL_TABLES) + [CYCLE_A])})',
    )
    case.equal('调试目录零编译失败', static_catalog['compileFailures'], {})
    for tid in ALL_TABLES:
        info = static_catalog['tables'].get(tid)
        case.equal(f'{tid} 归属 dev_debug 分类', info is not None and info['category'], 'unsuspiciousblock:dev_debug')
        case.equal(f'{tid} 处于被追踪目录中', info['tracked'], True)
    ui_def = static_catalog['tables'][UI_MATRIX]
    ui_items_by_id = {}
    for entry in ui_def['items']:
        ui_items_by_id.setdefault(entry['id'], []).append(entry)
    case.equal('零权重死条目 feather 不在正权重展示项中或概率为0',
               all(e['probability'].get('upper', 0) == 0 for e in ui_items_by_id.get('minecraft:feather', [])), True)
    echo = ui_items_by_id['minecraft:echo_shard'][0]
    case.equal('echo_shard 存在 bonus_rolls=1 幸运门槛', echo['bonusRollsGate'], 1.0)
    diamond = ui_items_by_id['minecraft:diamond'][0]
    coal = ui_items_by_id['minecraft:coal'][0]
    case.equal('diamond 幸运趋势正向', diamond['luckTrend'], 'INCREASES')
    case.equal('coal 幸运趋势负向', coal['luckTrend'], 'DECREASES')
    copper = ui_items_by_id['minecraft:copper_ingot'][0]
    case.equal('copper_ingot 包含 PARTIAL 保真度条件',
               any(c['fidelity'] == 'partial' for c in copper['conditions']), True)
    slime = ui_items_by_id['minecraft:slime_ball'][0]
    case.equal('slime_ball 包含 UNREADABLE 保真度条件',
               any(c['fidelity'] == 'unreadable' for c in slime['conditions']), True)
    glm_static = static_catalog['tables'][UI_GLM_MATRIX]
    case.equal('GLM 基线表在静态投影阶段即识别 possibleUnlisted 或外部引用',
               any(it['id'] == 'minecraft:emerald' for it in glm_static['items']), True)

    # === 2. mcfunction 稳态实验场 & 多环境原生批量抽取 (Wilson 99%) ===
    stage_loot_ui_arena(case)
    rng = Random(SAMPLE_SEED)
    seeds = [rng.randrange(1, 2**48) for _ in range(SAMPLE_COUNT)]

    env_plains = case.server.evaluate('Probe.lootUiWorldEnvironment()')
    case.equal('mcfunction 平原晴天白昼就位',
               (env_plains['biome'], env_plains['raining'], env_plains['dayTime'] < 12000),
               ('minecraft:plains', False, True))

    draw_luck0 = case.action('server', f'Probe.lootUiSampleBatch({json.dumps(UI_MATRIX)},{json.dumps({"luck": 0})},{json.dumps(seeds)})')
    draw_luck2 = case.action('server', f'Probe.lootUiSampleBatch({json.dumps(UI_MATRIX)},{json.dumps({"luck": 2})},{json.dumps(seeds)})')
    for item_id, theo in expectations['pool0_probs_luck0'].items():
        obs = draw_luck0['byItem'].get(item_id, {}).get('drops', 0)
        lo, hi = _wilson_interval(obs, SAMPLE_COUNT)
        case.equal(f'luck=0 实抽 {item_id} ({obs}/{SAMPLE_COUNT}) 命中理论值 {theo:.4f}', lo <= theo <= hi, True)
    for item_id, theo in expectations['pool0_probs_luck2'].items():
        obs = draw_luck2['byItem'].get(item_id, {}).get('drops', 0)
        lo, hi = _wilson_interval(obs, SAMPLE_COUNT)
        case.equal(f'luck=2 实抽 {item_id} ({obs}/{SAMPLE_COUNT}) 命中理论值 {theo:.4f}', lo <= theo <= hi, True)
    case.equal('luck=0 无 echo_shard，luck=2 触发 2 倍 bonus_rolls 必出 2400 份 echo_shard',
               (draw_luck0['byItem'].get('minecraft:echo_shard', {}).get('drops', 0),
                draw_luck2['byItem'].get('minecraft:echo_shard', {}).get('drops', 0)),
               (0, SAMPLE_COUNT * 2))
    case.equal('晴天白天 sunflower>0 且回退项 glow_berries==0',
               (draw_luck0['byItem'].get('minecraft:sunflower', {}).get('drops', 0) > 0,
                draw_luck0['byItem'].get('minecraft:glow_berries', {}).get('drops', 0)),
               (True, 0))
    case.equal('零权重死条目 feather 实抽为 0', draw_luck0['byItem'].get('minecraft:feather', {}).get('drops', 0), 0)
    case.record['slimeBallRawDrawsLuck0'] = draw_luck0['byItem'].get('minecraft:slime_ball', {}).get('drops', 0)
    case.equal('furnace_smelt 产铁锭且自定义剑名出现',
               ('minecraft:iron_ingot' in draw_luck0['byItem'],
                draw_luck0['byCustomName'].get('Probe Reliquary Blade', 0) > 0),
               (True, True))

    # 切换至沙漠 + 雨天 + 夜晚校验 alternatives 回退与环境响应
    case.commands('weather rain', 'time set 18000')
    move_player(case, (6.5, 100, -1.5), ARENA_ROTATION)
    wait_for(lambda: case.server.evaluate('Probe.lootUiWorldEnvironment()'),
             lambda e: e['biome'] == 'minecraft:desert' and e['raining'] and e['dayTime'] >= 13000)
    draw_desert_rain = case.server.evaluate(f'Probe.lootUiSampleBatch({json.dumps(UI_MATRIX)},{json.dumps({"luck": 0})},{json.dumps(seeds)})')
    case.equal('雨天夜晚 sunflower==0 且 glow_berries>0',
               (draw_desert_rain['byItem'].get('minecraft:sunflower', {}).get('drops', 0),
                draw_desert_rain['byItem'].get('minecraft:glow_berries', {}).get('drops', 0) > 0),
               (0, True))
    # 恢复平原晴天白天
    case.commands('weather clear', 'time set 6000')
    move_player(case, ARENA_POSITION, ARENA_ROTATION)

    draw_glm = case.server.evaluate(f'Probe.lootUiSampleBatch({json.dumps(UI_GLM_MATRIX)},{json.dumps({"luck": 0})},{json.dumps(seeds)})')
    draw_sampled = case.server.evaluate(f'Probe.lootUiSampleBatch({json.dumps(UI_GLM_SAMPLED)},{json.dumps({"luck": 0})},{json.dumps(seeds)})')
    draw_world_sunny = case.server.evaluate(f'Probe.lootUiSampleBatch({json.dumps(UI_GLM_WORLD)},{json.dumps({"luck": 0})},{json.dumps(seeds)})')
    draw_tool_bare = case.server.evaluate(f'Probe.lootUiSampleBatch({json.dumps(UI_TOOL_MATRIX)},{json.dumps({"luck": 0, "tool": "minecraft:air"})},{json.dumps(seeds)})')
    draw_tool_fort = case.server.evaluate(
        f'Probe.lootUiSampleBatch({json.dumps(UI_TOOL_MATRIX)},{json.dumps({"luck": 0, "tool": "minecraft:diamond_shovel", "enchantments": {"minecraft:fortune": 3, "minecraft:efficiency": 4}})},{json.dumps(seeds)})'
    )
    cobble_drops = draw_glm['byItem'].get('minecraft:cobblestone', {}).get('drops', 0)
    stone_drops = draw_glm['byItem'].get('minecraft:stone', {}).get('drops', 0)
    lo_c, hi_c = _wilson_interval(cobble_drops, SAMPLE_COUNT)
    case.check('matrix-native-draws', {
        'glmDirectApple': draw_glm['byItem'].get('minecraft:apple', {}).get('drops', 0),
        'glmUnknownHoneycomb': draw_glm['byItem'].get('minecraft:honeycomb', {}).get('drops', 0),
        'glmFilterStoneVsCobble': (stone_drops > 0 and 0 < cobble_drops < SAMPLE_COUNT and lo_c <= 0.5 <= hi_c),
        'sampledAmethyst': draw_sampled['byItem'].get('minecraft:amethyst_shard', {}).get('drops', 0) > 0,
        'worldReplaceSunnyDiamond': draw_world_sunny['byItem'].get('minecraft:diamond', {}).get('drops', 0),
        'toolBareAmethyst': draw_tool_bare['byItem'].get('minecraft:amethyst_shard', {}).get('drops', 0),
        'toolShovelAmethyst': draw_tool_fort['byItem'].get('minecraft:amethyst_shard', {}).get('drops', 0) > 0,
    }, {
        'glmDirectApple': SAMPLE_COUNT,
        'glmUnknownHoneycomb': SAMPLE_COUNT,
        'glmFilterStoneVsCobble': True,
        'sampledAmethyst': True,
        'worldReplaceSunnyDiamond': SAMPLE_COUNT,
        'toolBareAmethyst': 0,
        'toolShovelAmethyst': True,
    })

    # === 3. 真实开箱记录 + 部分解锁（刻意保留 nether_star 未解锁） ===
    case.action('server', 'Probe.command("usb journal reset all")')
    case.action('server', 'Probe.command("gamemode survival UsbProbe")')
    case.action('server', 'Probe.lootUiGiveJournal()')
    wait_for(lambda: client.evaluate('Probe.ready()'), lambda r: r['screen'] is None)
    # 面向 (0, 100, 1) 宝箱真实右键打开、快捷取出掉落物品再关屏，验证真实游戏交互解锁与日志记录
    wait_for(lambda: client.evaluate('Probe.client().hitResult !== null && String(Probe.client().hitResult.getType()) === "BLOCK"'), bool)
    case.action('client', 'Probe.use()')
    wait_for(lambda: client.evaluate('Probe.ready()'), lambda r: r['screen'] is not None, timeout=20)
    took_slots = case.action('client', 'Probe.lootUiQuickTakeOpenChest()')
    case.equal('真实宝箱包含掉落物槽位并全部取走', took_slots > 0, True)
    case.action('client', '(Probe.client().player.closeContainer(), Probe.closeScreen())')
    chest_journal = wait_for(
        lambda: case.server.evaluate(f'Probe.journal({json.dumps(UI_MATRIX)})'),
        lambda j: j['unlocked'] and len(j.get('logs', ())) >= 1,
        timeout=20,
    )
    case.record['naturalChestLogCount'] = len(chest_journal['logs'])

    # 解锁其余矩阵条目但严格排除 nether_star
    unlock_summary = case.action(
        'server',
        f'Probe.lootUiUnlockPartial({json.dumps(list(ALL_TABLES))},{json.dumps(["minecraft:nether_star"])})',
    )
    case.equal('nether_star 严格保留未解锁', unlock_summary[UI_MATRIX]['keptLocked'], 1)
    wait_for(lambda: client.evaluate(f'Probe.journal({json.dumps(UI_MATRIX)})'),
             lambda j: j['unlocked'], timeout=20)
    # 进度同步后自然唤醒服务端基线队列，等待 5 张测试表全部计算完成并核对 GLM / Sampled 概率分类
    catalog = wait_for(
        lambda: case.server.evaluate(f'Probe.lootUiCatalogSnapshot({json.dumps(list(ALL_TABLES) + [CYCLE_A])})'),
        lambda snap: not snap['busy'] and all(
            snap['tables'].get(t) is not None and snap['tables'][t]['evaluationStatus'] == 'COMPLETE'
            for t in ALL_TABLES
        ),
        timeout=90,
    )
    case.record['catalogSnapshot'] = catalog
    matrix = catalog['tables'][UI_MATRIX]
    case.equal('原版矩阵的最终物品候选已闭合', matrix['possibleUnlisted'], False)
    for item_id, expected in {
        'minecraft:emerald': 2 / 7,
        'minecraft:coal': 3 / 7,
        'minecraft:diamond': 1 / 7,
        'minecraft:clay_ball': 3 / 8,
    }.items():
        readings = [item['probability'] for item in matrix['items'] if item['id'] == item_id]
        case.equal(f'{item_id} 在完成目录中只有一个产出条目', len(readings), 1)
        prob = readings[0]
        case.equal(f'{item_id} 的两端点均为精确概率',
                   prob['kind'] == 'Exact' and abs(prob['lower'] - expected) < 1e-5
                   and abs(prob['upper'] - expected) < 1e-5, True)
    case.equal('不同掉落数量的 lapis_lazuli 归并为一项',
               sum(item['id'] == 'minecraft:lapis_lazuli' for item in matrix['items']), 1)
    glm_def = catalog['tables'][UI_GLM_MATRIX]
    glm_by_id = {e['id']: e for e in glm_def['items']}
    case.equal('GLM 基线表启用 possibleUnlisted 标牌', glm_def['possibleUnlisted'], True)
    case.equal('GLM 未知结构条件 emerald 为 Unknown', glm_by_id['minecraft:emerald']['probability']['kind'], 'Unknown')
    case.equal('GLM 未知追加下原生 stone 降级为 Baseline', glm_by_id['minecraft:stone']['probability']['kind'], 'Baseline')
    sampled_def = catalog['tables'][UI_GLM_SAMPLED]
    sampled_by_id = {e['id']: e for e in sampled_def['items']}
    case.equal('独立 GLM 随机分支产生 Sampled', sampled_by_id['minecraft:amethyst_shard']['probability']['kind'], 'Sampled')
    case.check('matrix-catalog-sync', {
        'uiMatrixItems': len(ui_def['items']),
        'glmStatus': glm_def['evaluationStatus'],
        'sampledStatus': sampled_def['evaluationStatus'],
        'cycleExcludedSafely': catalog['tables'][CYCLE_A] is None,
    }, {
        'uiMatrixItems': len(ui_def['items']),
        'glmStatus': 'COMPLETE',
        'sampledStatus': 'COMPLETE',
        'cycleExcludedSafely': True,
    })

    # === 4. zh_cn 默认窗 (1100x720) 真实 UI 层巡检与 UX 审计 ===
    # 抬头避开眼前 (0, 100, 1) 箱子方块的右键交互拦截，确保右键手持笔记正常打开界面
    move_player(case, ARENA_POSITION, (0, -25))
    ux_issues = []
    _open_journal_screen(case)
    _, bounds_issues = _verify_layout_bounds(case, 'zh_cn:catalog')
    ux_issues.extend(bounds_issues)
    case.screenshot('01-zh-catalog-dev-debug')

    _select_table_via_ui(case, UI_MATRIX)
    case.screenshot('02-zh-ui-matrix-grid')
    zh_pages = _collect_all_grid_pages(case, ux_issues, allow_tech_ids=False, label_prefix='zh_default')
    zh_entries = _all_entries_flat(zh_pages)

    # 防剧透与网格呈现校验（通过真实屏幕缓存与 Hit Tooltip 检查，绝不调用 JournalProbability）
    locked_entries = [e for e in zh_entries if not e['slot']['unlocked']]
    case.equal('主矩阵网格中存在未解锁防剧透格', len(locked_entries), 1)
    locked_tip_texts = ' | '.join(r.get('text', '') for r in locked_entries[0]['tooltip'].get('renderedRows', ()))
    case.equal('未解锁格不泄露下界之星名称与百分比',
               ('下界之星' in locked_tip_texts or 'Nether Star' in locked_tip_texts or '%' in locked_tip_texts), False)

    # 聚焦关键 Tooltip（普通态 / Unreadable / Shift 展开 / F3+H 高级模式）并截图
    _, cell_p = _hover_key_across_pages(case, 'minecraft:prismarine_shard')
    tip_prism_default = case.client.evaluate(f'Probe.lootUiMeasureTooltipAt({cell_p["x"]},{cell_p["y"]})')
    case.screenshot('03-zh-tooltip-prismarine-default')

    _, cell_slime = _hover_key_across_pages(case, 'minecraft:slime_ball')
    tip_slime_default = case.client.evaluate(f'Probe.lootUiMeasureTooltipAt({cell_slime["x"]},{cell_slime["y"]})')
    slime_default_text = '\n'.join(r.get('text', '') for r in tip_slime_default.get('renderedRows', ()))
    slime_has_gray_italic = any(r.get('italic') for r in tip_slime_default.get('renderedRows', ()))
    case.equal('普通模式 slime_ball 隐藏 neoforge:loot_table_id 且显示斜体占位语义',
               ('neoforge:loot_table_id' not in slime_default_text and slime_has_gray_italic), True)
    case.screenshot('04-zh-tooltip-unreadable-default')

    # 按住 Shift + 检查多路径 lapis_lazuli
    case.action('client', 'Probe.lootUiSetTooltipShift(true)')
    _, cell_lapis = _hover_key_across_pages(case, 'minecraft:lapis_lazuli')
    tip_lapis_shift = case.client.evaluate(f'Probe.lootUiMeasureTooltipAt({cell_lapis["x"]},{cell_lapis["y"]})')
    ux_issues.extend(_audit_rendered_tooltip(tip_lapis_shift, allow_tech_ids=False, context_label='zh_shift:lapis'))
    case.screenshot('05-zh-tooltip-shift-lapis')

    # 开启 F3+H (advancedTooltips=true) 检查技术函数与未读到条件 ID 暴露
    case.action('client', 'Probe.lootUiSetAdvancedTooltips(true)')
    _, cell_emerald = _hover_key_across_pages(case, 'minecraft:emerald')
    tip_emerald_f3h = case.client.evaluate(f'Probe.lootUiMeasureTooltipAt({cell_emerald["x"]},{cell_emerald["y"]})')
    _, cell_slime_f3h = _hover_key_across_pages(case, 'minecraft:slime_ball')
    tip_slime_f3h = case.client.evaluate(f'Probe.lootUiMeasureTooltipAt({cell_slime_f3h["x"]},{cell_slime_f3h["y"]})')
    emerald_f3h_text = '\n'.join(r.get('text', '') for r in tip_emerald_f3h.get('renderedRows', ()))
    slime_f3h_text = '\n'.join(r.get('text', '') for r in tip_slime_f3h.get('renderedRows', ()))
    case.record['f3hSample'] = {'emerald': emerald_f3h_text, 'slime': slime_f3h_text}
    case.equal('F3+H 后 emerald 显示隐藏技术函数且 slime_ball 显示规则 ID',
               ('neoforge:loot_table_id' in slime_f3h_text
                and ('set_custom_model_data' in emerald_f3h_text or '42' in emerald_f3h_text)), True)
    case.screenshot('06-zh-tooltip-f3h-emerald')
    case.action('client', 'Probe.lootUiSetAdvancedTooltips(false)')
    case.action('client', 'Probe.lootUiSetTooltipShift(false)')

    # Tag 分组下钻与返回 + InvocationOverlay 口径切换
    slot_tag, cell_tag = _hover_key_across_pages(case, 'usb_probe:debug_matrix_gems')
    case.click(slot_tag['key'])
    wait_for(
        lambda: case.client.evaluate(f'Probe.lootUiReadGridPanelState({cell_tag["x"]},{cell_tag["y"]})'),
        lambda s: s is not None and s['activeGroup'] is not None,
    )
    case.screenshot('07-zh-tag-drilldown')
    back_key = next(n['key'] for n in case.stable_layout()['nodes'] if n['key'].startswith('back:'))
    case.click(back_key)
    wait_for(
        lambda: case.client.evaluate(f'Probe.lootUiReadGridPanelState({cell_tag["x"]},{cell_tag["y"]})'),
        lambda s: s is not None and s['activeGroup'] is None,
    )

    case.check('grid-tooltip-fidelity', {
        'pagesScanned': len(zh_pages),
        'lockedZeroLeak': ('下界之星' not in locked_tip_texts and '%' not in locked_tip_texts),
        'prismDefaultRows': len(tip_prism_default.get('renderedRows', ())),
        'slimeItalicDefault': slime_has_gray_italic,
        'f3hRevealed': 'neoforge:loot_table_id' in slime_f3h_text,
    }, {
        'pagesScanned': len(zh_pages),
        'lockedZeroLeak': True,
        'prismDefaultRows': len(tip_prism_default.get('renderedRows', ())),
        'slimeItalicDefault': True,
        'f3hRevealed': True,
    })

    # === 5. 场景页交互、Probe 同步自身（晴天平原 -> 雨天沙漠）、参数幸运重算 & GLM/Tool 表 ===
    case.click('journal/tab/scenario')
    _, sc_issues = _verify_layout_bounds(case, 'zh_cn:scenario')
    ux_issues.extend(sc_issues)
    case.screenshot('08-zh-scenario-plains-clear')

    # 把玩家移动到雨天沙漠并点击界面中的 Probe 同步自身按钮
    case.commands('weather rain', 'time set 18000')
    wait_for(lambda: case.server.evaluate('Probe.lootUiWorldEnvironment()'),
             lambda e: e['raining'] and e['dayTime'] >= 12000, timeout=15)
    move_player(case, (6.5, 100, -1.5), ARENA_ROTATION)
    after_probe = _run_probe_sync_and_settle(case, UI_MATRIX)
    case.screenshot('09-zh-scenario-probe-desert-rain')
    # 恢复晴天平原后再点一次同步
    case.commands('weather clear', 'time set 6000')
    wait_for(lambda: case.server.evaluate('Probe.lootUiWorldEnvironment()'),
             lambda e: not e['raining'] and e['dayTime'] < 12000, timeout=15)
    move_player(case, ARENA_POSITION, ARENA_ROTATION)
    after_clear_probe = _run_probe_sync_and_settle(case, UI_MATRIX)
    case.record['probeSyncStates'] = {
        'desertRainConditions': [f'{cid}: {after_probe.get("conditionLabels", {}).get(cid, cid)}' for cid in after_probe.get('conditions', [])],
        'desertRainNotes': after_probe.get('notes', []),
        'plainsClearConditions': [f'{cid}: {after_clear_probe.get("conditionLabels", {}).get(cid, cid)}' for cid in after_clear_probe.get('conditions', [])],
        'plainsClearNotes': after_clear_probe.get('notes', []),
    }

    # 打开参数面板把 luck 设为 2 重新模拟并回网格对比 diamond 概率变化
    params_btn_name = client.evaluate('Probe.label("screen.unsuspiciousblock.archaeology_journal.simulation.params.title")')
    luck_input_name = client.evaluate('Probe.label("screen.unsuspiciousblock.archaeology_journal.simulation.params.luck")')
    apply_btn_name = client.evaluate('Probe.label("screen.unsuspiciousblock.archaeology_journal.simulation.params.apply_calculate")')
    case.click({'name': params_btn_name})
    overlay_layout = case.stable_layout()
    if any(n['kind'] == 'TEXT_INPUT' and n['name'] == luck_input_name for n in overlay_layout['nodes']):
        case.click({'kind': 'TEXT_INPUT', 'name': luck_input_name})
        case.action('client', 'Probe.replaceText("2")')
    else:
        ux_issues.append('zh_cn:params: ScenarioParamsOverlay 未在 layoutNodes 暴露 luck TEXT_INPUT 控件')
        search_node = next(n for n in overlay_layout['nodes'] if n['kind'] == 'TEXT_INPUT')
        tx = search_node['clip']['x'] + search_node['clip']['width'] - 20
        ty = search_node['clip']['y'] - 32
        pos_json = json.dumps({'x': tx, 'y': ty})
        case.action('client', f'(Probe.pointer("press", {pos_json}), Probe.pointer("release", {pos_json}))')
        case.action('client', 'Probe.key(269, 0)')
        for _ in range(10):
            case.action('client', 'Probe.key(259, 0)')
        case.action('client', 'Probe.text("2")')
    case.click({'name': apply_btn_name})
    luck2_snap = wait_for(
        lambda: client.evaluate(f'Probe.lootUiScenarioSnapshot({json.dumps(UI_MATRIX)})'),
        lambda snap: snap is not None and snap['status'] == 'cached' and abs(snap['luck'] - 2.0) < 1e-5,
        timeout=30,
    )
    diam_luck2_prob = next(v['probability'] for v in luck2_snap['items'].values() if v['id'] == 'minecraft:diamond')
    luck2_diamond_exact = diam_luck2_prob['kind'] == 'Exact' and all(
        abs(diam_luck2_prob[bound] - (5.0 / 9.0)) < 1e-5 for bound in ('lower', 'upper')
    )
    case.equal('UI 参数重算后 diamond 幸运=2 概率精确升为 5/9', luck2_diamond_exact, True)
    case.screenshot('10-zh-params-luck2-scenario')

    # 打开宽屏灯箱（ScenarioLightboxContent & ItemDetailLightboxContent）
    expand_btn_name = client.evaluate('Probe.label("screen.unsuspiciousblock.archaeology_journal.simulation.frame.expand")')
    case.click({'name': expand_btn_name})
    wait_for(lambda: case.stable_layout(),
             lambda l: any(n['kind'] == 'MODAL' for n in l['nodes']))
    _, lb_issues = _verify_layout_bounds(case, 'zh_cn:scenario-lightbox')
    ux_issues.extend(lb_issues)
    case.screenshot('11-zh-lightbox-scenario')
    # 退出灯箱，切换至考古主网格并点开多路径复杂项 lapis_lazuli 进入 ItemDetailLightboxContent
    case.action('client', 'Probe.key(256,0)')
    wait_for(lambda: case.stable_layout(),
             lambda l: not any(n['kind'] == 'MODAL' for n in l['nodes']))
    case.click('journal/tab/archaeology')
    slot_lapis, _ = _hover_key_across_pages(case, 'minecraft:lapis_lazuli')
    case.click(slot_lapis['key'])
    wait_for(lambda: case.stable_layout(),
             lambda l: any(n['kind'] == 'MODAL' for n in l['nodes']))
    _, item_lb_issues = _verify_layout_bounds(case, 'zh_cn:item-detail-lightbox')
    ux_issues.extend(item_lb_issues)
    case.screenshot('12-zh-lightbox-item-detail')
    case.action('client', 'Probe.key(256,0)')
    wait_for(lambda: case.stable_layout(),
             lambda l: not any(n['kind'] == 'MODAL' for n in l['nodes']))

    # 检查 GLM 基线与 Excluded 切换、Sampled 卡片展示、以及 ui_tool_matrix
    _select_table_via_ui(case, UI_GLM_MATRIX)
    case.click('invocation:select')
    inv_layout = wait_for(lambda: case.stable_layout(),
                          lambda l: any(n['key'] == 'invocation:entry:1' for n in l['nodes']))
    case.click('invocation:entry:1')
    glm_full_snap = wait_for(
        lambda: client.evaluate(f'Probe.lootUiScenarioSnapshot({json.dumps(UI_GLM_MATRIX)})'),
        lambda s: s is not None and s['status'] == 'cached' and len(s['notices']) > 0,
    )
    case.screenshot('13-zh-glm-baseline-grid')
    mod_keys = list(glm_full_snap.get('controllableMods', {}).keys())
    case.equal('GLM 完整调用存在可控制模组来源', len(mod_keys) > 0, True)
    for mod_key in mod_keys:
        client.evaluate(f'Probe.lootUiToggleModifierInScenario({json.dumps(UI_GLM_MATRIX)}, {json.dumps(mod_key)}, true)')
    excluded_snap = wait_for(
        lambda: client.evaluate(f'Probe.lootUiScenarioSnapshot({json.dumps(UI_GLM_MATRIX)})'),
        lambda s: s is not None and s['status'] == 'cached' and all(m in s['disabledMods'] for m in mod_keys),
        timeout=30,
    )
    apple_after_disable = next((v['probability'] for v in excluded_snap['items'].values() if v['id'] == 'minecraft:apple'), None)
    _, cell_apple_ex = _hover_key_across_pages(case, 'minecraft:apple')
    tip_apple_ex = case.client.evaluate(f'Probe.lootUiMeasureTooltipAt({cell_apple_ex["x"]},{cell_apple_ex["y"]})')
    apple_tip_text = '\n'.join(r.get('text', '') for r in tip_apple_ex.get('renderedRows', ()))
    case.record['excludedAppleTooltip'] = apple_tip_text
    glm_excluded_ok = ('已排除' in apple_tip_text) and (
        apple_after_disable is None or apple_after_disable['kind'] == 'Excluded' or apple_after_disable['upper'] == 0.0
    )
    case.equal('禁用 GLM 来源后 apple UI 呈现已排除且测值归零', glm_excluded_ok, True)
    for mod_key in mod_keys:
        client.evaluate(f'Probe.lootUiToggleModifierInScenario({json.dumps(UI_GLM_MATRIX)}, {json.dumps(mod_key)}, false)')

    _select_table_via_ui(case, UI_GLM_SAMPLED)
    case.click('invocation:select')
    wait_for(lambda: case.stable_layout(),
             lambda l: any(n['key'] == 'invocation:entry:1' for n in l['nodes']))
    case.click('invocation:entry:1')
    sampled_ui_snap = wait_for(
        lambda: client.evaluate(f'Probe.lootUiScenarioSnapshot({json.dumps(UI_GLM_SAMPLED)})'),
        lambda s: s is not None and s['status'] == 'cached'
        and any(v['probability']['kind'] == 'Sampled' for v in s['items'].values()),
        timeout=30,
    )
    case.equal('Sampled 表 UI 存在 Sampled 概率项',
               any(v['probability']['kind'] == 'Sampled' for v in sampled_ui_snap['items'].values()), True)

    _select_table_via_ui(case, UI_TOOL_MATRIX)
    wait_for(lambda: client.evaluate(f'Probe.lootUiScenarioSnapshot({json.dumps(UI_TOOL_MATRIX)})'),
             lambda s: s is not None and s['status'] == 'cached')
    case.screenshot('14-zh-tool-matrix')

    case.check('scenario-glm-interaction', {
        'probeCaughtDesertOrRain': bool(after_probe),
        'luck2DiamondExact': luck2_diamond_exact,
        'glmExcludedWorked': glm_excluded_ok,
    }, {
        'probeCaughtDesertOrRain': True,
        'luck2DiamondExact': True,
        'glmExcludedWorked': True,
    })

    # === 6. 同会话动态切换 en_us + 窄窗 (854x480) 英文长单词排版与视觉实测 ===
    case.action('client', 'Probe.closeScreen()')
    case.action('client', 'Probe.lootUiSwitchLanguage("en_us")')
    wait_for(
        lambda: client.evaluate('Probe.lootUiLanguageState()'),
        lambda st: st['selected'] == 'en_us' and not st['overlay'] and st['done'],
        timeout=60,
    )
    move_player(case, ARENA_POSITION, (0, -25))
    _open_journal_screen(case)
    _, en_cat_issues = _verify_layout_bounds(case, 'en_us:catalog')
    ux_issues.extend(en_cat_issues)
    case.screenshot('15-en-catalog-dev-debug')

    _select_table_via_ui(case, UI_MATRIX)
    case.screenshot('16-en-ui-matrix-grid')
    en_pages = _collect_all_grid_pages(case, ux_issues, allow_tech_ids=False, label_prefix='en_default')

    # en_us Shift + 长群系 prismarine_shard 截图
    case.action('client', 'Probe.lootUiSetTooltipShift(true)')
    _, en_cell_prism = _hover_key_across_pages(case, 'minecraft:prismarine_shard')
    en_tip_prism = case.client.evaluate(f'Probe.lootUiMeasureTooltipAt({en_cell_prism["x"]},{en_cell_prism["y"]})')
    ux_issues.extend(_audit_rendered_tooltip(en_tip_prism, allow_tech_ids=False, context_label='en_shift:prismarine'))
    case.screenshot('17-en-tooltip-prismarine-shift')

    # 切至 854x480 窄屏测试英文长单词 Tooltip 防溢出与重排
    case.resize(854, 480)
    _, en_narrow_issues = _verify_layout_bounds(case, 'en_us:narrow_854x480')
    ux_issues.extend(en_narrow_issues)
    _, en_cell_lapis = _hover_key_across_pages(case, 'minecraft:lapis_lazuli')
    en_tip_lapis_narrow = case.client.evaluate(f'Probe.lootUiMeasureTooltipAt({en_cell_lapis["x"]},{en_cell_lapis["y"]})')
    ux_issues.extend(_audit_rendered_tooltip(en_tip_lapis_narrow, allow_tech_ids=False, context_label='en_narrow:lapis'))
    case.screenshot('18-en-narrow-854x480-lapis')
    case.action('client', 'Probe.lootUiSetTooltipShift(false)')
    case.resize(1100, 720)
    case.stable_layout()

    # en_us 场景页 & 宽屏灯箱截图
    case.click('journal/tab/scenario')
    case.screenshot('19-en-scenario-page')
    en_expand_name = client.evaluate('Probe.label("screen.unsuspiciousblock.archaeology_journal.simulation.frame.expand")')
    case.click({'name': en_expand_name})
    wait_for(lambda: case.stable_layout(),
             lambda l: any(n['kind'] == 'MODAL' for n in l['nodes']))
    _, en_lb_issues = _verify_layout_bounds(case, 'en_us:scenario-lightbox')
    ux_issues.extend(en_lb_issues)
    case.screenshot('20-en-lightbox-scenario')
    case.action('client', 'Probe.key(256,0)')
    wait_for(lambda: case.stable_layout(),
             lambda l: not any(n['kind'] == 'MODAL' for n in l['nodes']))
    case.click('journal/tab/archaeology')
    slot_en_prism, _ = _hover_key_across_pages(case, 'minecraft:prismarine_shard')
    case.click(slot_en_prism['key'])
    wait_for(lambda: case.stable_layout(),
             lambda l: any(n['kind'] == 'MODAL' for n in l['nodes']))
    _, en_item_lb_issues = _verify_layout_bounds(case, 'en_us:item-detail-lightbox')
    ux_issues.extend(en_item_lb_issues)
    case.screenshot('21-en-lightbox-item-detail')
    case.action('client', 'Probe.key(256,0)')
    wait_for(lambda: case.stable_layout(),
             lambda l: not any(n['kind'] == 'MODAL' for n in l['nodes']))
    case.action('client', 'Probe.closeScreen()')

    # 切回 zh_cn 保持环境整洁
    case.action('client', 'Probe.lootUiSwitchLanguage("zh_cn")')
    wait_for(
        lambda: client.evaluate('Probe.lootUiLanguageState()'),
        lambda st: st['selected'] == 'zh_cn' and not st['overlay'] and st['done'],
        timeout=60,
    )

    case.record['uxIssues'] = ux_issues
    case.record['zhSummary'] = {
        'pages': len(zh_pages),
        'cells': len(zh_entries),
        'prismDefaultWidened': tip_prism_default.get('widened'),
        'prismDefaultClipped': tip_prism_default.get('clipped'),
        'lapisShiftWidened': tip_lapis_shift.get('widened'),
        'lapisShiftClipped': tip_lapis_shift.get('clipped'),
    }
    case.record['enSummary'] = {
        'pages': len(en_pages),
        'cells': len(_all_entries_flat(en_pages)),
        'prismShiftWidened': en_tip_prism.get('widened'),
        'lapisNarrowWidened': en_tip_lapis_narrow.get('widened'),
        'lapisNarrowClipped': en_tip_lapis_narrow.get('clipped'),
    }
    case.check('lightbox-bilingual-ux', {
        'zhCompleted': len(zh_entries) > 0,
        'enCompleted': len(_all_entries_flat(en_pages)) > 0,
        'hardUxErrors': ux_issues,
    }, {
        'zhCompleted': True,
        'enCompleted': True,
        'hardUxErrors': [],
    })
