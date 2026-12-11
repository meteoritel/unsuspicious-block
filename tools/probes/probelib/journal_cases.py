"""考古笔记的进度、恢复、目录与客户端场景。"""
import base64
import hashlib
import json
import math
import re

from .cases import catalog_generation, wait_for
from .runtime import digest, write_json
from .scenes import ARENA_POSITION, ARENA_ROTATION, build_scene, move_player, require_blocks, stage_arena


SCAN_TABLE = 'usb_probe:archaeology/scan'
LUCK_SIM_TABLE = 'usb_probe:archaeology/luck_sim'
COMPLETE_TABLE = 'usb_probe:archaeology/complete'
FORM_TABLE = 'usb_probe:archaeology/ui_forms'
CATALOG_PARENT = 'usb_probe:archaeology/loading_parent'
CATALOG_CHILD = 'usb_probe:loading_child'
CATALOG_FIXTURE = {
    'members': {SCAN_TABLE: [], CATALOG_PARENT: [CATALOG_CHILD], CATALOG_CHILD: []},
    'roots': {SCAN_TABLE: 'unsuspiciousblock:brushing', CATALOG_PARENT: 'unsuspiciousblock:brushing'},
}


def journal_snapshot(value):
    history = value['history']
    return dict(unlocked=value['unlocked'], claimed=value['claimed'], items=value['items'], logs=value['logs'],
                history={key: history[key] for key in ('retentionLimit', 'firstUnlock')} if history is not None else None)


def new_logs(case, before, after):
    previous = {entry['id'] for entry in before['logs']}
    added = [entry for entry in after['logs'] if entry['id'] not in previous]
    case.equal('本次新增日志身份', len(added), 1)
    baseline = int(before['history']['lifetimeEntryCount']) if before['history'] is not None else 0
    case.equal('终身累计增加一次', int(after['history']['lifetimeEntryCount']), baseline + 1)
    return added


def scan_and_take(case, table=SCAN_TABLE, item='minecraft:iron_ingot', *, reset_after=True):
    client = case.client
    signature = f'usb_sig|PLAIN|{item}|'
    if reset_after:
        case.own_table(table)
    else:
        case.own_scene()
        reset_expr = f'Probe.command({json.dumps("execute as UsbProbe run usb journal reset " + table)})'
        case.action('server', reset_expr)
        case.expect('清空本场景表并自然同步', lambda: client.evaluate(f'Probe.journal({json.dumps(table)})'),
                    lambda value: not value['unlocked'] and value['history'] is None,
                    expected='未解锁且无历史')
    case.action('client', 'Probe.closeScreen()')
    wait_for(lambda: case.server.evaluate(f'Probe.catalogReady({json.dumps(table)})'),
             lambda value: value['exists'] and value['tracked'])
    stage_arena(case)
    build_scene(case, f'function usb_probe:arena/scan {{table:{json.dumps(table)}}}')
    require_blocks(case, ((0, 100, 1), 'minecraft:suspicious_sand'))
    move_player(case, ARENA_POSITION, ARENA_ROTATION)
    case.action('server', 'Probe.command("gamemode survival UsbProbe")')
    before = case.action('server', f'Probe.equipScan({json.dumps(table)})')
    wait_for(lambda: client.evaluate('Probe.ready()'), lambda value: value['screen'] is None)
    # 等待正常网络同步、加载层退出与实际准星命中，再向原版输入队列投递右键。
    wait_for(lambda: client.evaluate('Probe.scanInputReady()'), bool)
    dispatched = case.action('client', 'Probe.use()')
    scanned = case.expect('扫描完成', lambda: case.server.evaluate(f'Probe.scanState({json.dumps(table)})'), lambda value: value['scanned'], expected='scanned=true')
    case.equal('扫描解锁表', scanned['unlocked'], True)
    case.equal('扫描解锁物品', scanned['items'][signature]['unlocked'], True)
    case.equal('扫描不累计实得', scanned['items'][signature]['count'], before['items'].get(signature, {}).get('count', 0))
    case.equal('扫描暂存待定日志', scanned['pending'], True)
    for key in ('iron', 'emerald'):
        case.equal('扫描保持背包 ' + key, scanned[key], before[key])
    # 原版 startUseItem 的右键间隔为四个客户端 tick；观察 tick 后再投递下一次独立点击。
    wait_for(lambda: client.evaluate('Probe.ready()'), lambda value: value['tick'] >= dispatched['tick'] + 4)
    case.action('client', 'Probe.use()')
    take_action = case.last_action
    taken = case.expect('取物完成', lambda: case.server.evaluate(f'Probe.scanState({json.dumps(table)})'), lambda value: value['loot'] == 0 and not value['pending'], expected='loot=0, pending=false')
    case.equal('取物只累计一次', taken['items'][signature]['count'], scanned['items'][signature]['count'] + 1)
    entries = new_logs(case, before, taken)
    physical = {'minecraft:iron_ingot': 'iron', 'minecraft:emerald': 'emerald'}[item]
    case.equal('取物实物进入背包', taken[physical], before[physical] + 1)
    expected_key = f'usb_sig|PLAIN|{item}|'
    case.equal('日志实得', entries[0]['actual'], {expected_key: 1})
    case.equal('日志预期', entries[0]['expected'], {expected_key: 1})
    tick = case.server.evaluate('Probe.ready().tick')
    dispatched = case.action('client', 'Probe.use()')
    wait_for(lambda: client.evaluate('Probe.ready()'), lambda value: value['tick'] >= dispatched['tick'] + 2)
    wait_for(lambda: case.server.evaluate('Probe.ready()'), lambda value: value['tick'] >= tick + 4)
    repeated = case.server.evaluate(f'Probe.scanState({json.dumps(table)})')
    for key in ('unlocked', 'claimed', 'items', 'logs', 'history', 'pending', 'loot', 'iron', 'emerald', 'coins'):
        case.equal('重复右键保持 ' + key, repeated[key], taken[key])
    open_journal_history(case, table)
    snapshot = journal_snapshot(taken)
    case.expect('客户端按需同步', lambda: client.evaluate(f'Probe.journal({json.dumps(table)})'),
                lambda value: value == snapshot, expected=snapshot)
    case.click('journal/tab/archaeology')
    return taken, take_action


def ensure_scanned_table(case, table=SCAN_TABLE, item='minecraft:iron_ingot'):
    """同会话共享已就绪的刷扫与取物状态，避免机械重复前置流程。"""
    _ = case.client
    case.own_scene()
    existing = case.server.evaluate(f'Probe.scanState({json.dumps(table)})')
    if existing['unlocked'] and existing['logs'] and not existing['claimed']:
        case.action('server', f'Probe.equipScan({json.dumps(table)})')
        wait_for(lambda: case.client.evaluate('!Probe.client().player.getInventory().getItem(1).isEmpty()'), bool)
        open_journal_history(case, table)
        case.click('journal/tab/archaeology')
        return existing, None
    return scan_and_take(case, table, item, reset_after=False)


def ensure_discovered_table(case, table):
    """通过真实刷扫与取物解锁指定表，供需要多张解锁表的UI用例前置准备。"""
    client = case.client
    case.own_scene()
    existing = case.server.evaluate(f'Probe.scanState({json.dumps(table)})')
    if not existing['unlocked']:
        case.action('client', 'Probe.closeScreen()')
        wait_for(lambda: case.server.evaluate(f'Probe.catalogReady({json.dumps(table)})'),
                 lambda value: value['exists'] and value['tracked'])
        stage_arena(case)
        build_scene(case, f'function usb_probe:arena/scan {{table:{json.dumps(table)}}}')
        require_blocks(case, ((0, 100, 1), 'minecraft:suspicious_sand'))
        move_player(case, ARENA_POSITION, ARENA_ROTATION)
        case.action('server', 'Probe.command("gamemode survival UsbProbe")')
        case.action('server', f'Probe.equipScan({json.dumps(table)})')
        wait_for(lambda: client.evaluate('Probe.ready()'), lambda value: value['screen'] is None)
        wait_for(lambda: client.evaluate('Probe.scanInputReady()'), bool)
        dispatched = case.action('client', 'Probe.use()')
        case.expect('扫描解锁表', lambda: case.server.evaluate(f'Probe.scanState({json.dumps(table)})'),
                    lambda value: value['scanned'] and value['unlocked'],
                    expected={'scanned': True, 'unlocked': True})
        wait_for(lambda: client.evaluate('Probe.ready()'), lambda value: value['tick'] >= dispatched['tick'] + 4)
        case.action('client', 'Probe.use()')
        case.expect('取物完成', lambda: case.server.evaluate(f'Probe.scanState({json.dumps(table)})'),
                    lambda value: value['loot'] == 0 and not value['pending'], expected='loot=0, pending=false')
        wait_for(lambda: client.evaluate(f'Probe.journal({json.dumps(table)})'), lambda value: value['unlocked'])
        case.action('client', 'Probe.openJournal()')
        wait_for(lambda: client.evaluate('Probe.ready()'),
                 lambda value: (value['screen'] or '').endswith('ArchaeologyJournalScreen'))
    return existing


def prepare_table_selection(case, table=SCAN_TABLE):
    layout = case.stable_layout()
    if not any(node['key'] == 'journal/search' and node['visible'] for node in layout['nodes']):
        case.click('journal/search-toggle')
    case.click('journal/search')
    case.action('client', 'Probe.replaceText("@usb_probe")')
    wait_for(lambda: case.client.evaluate('Probe.layout()'),
             lambda value: any(node['key'] == f'table/{table}' for node in value['nodes']))


def select_probe_table(case, table=SCAN_TABLE):
    prepare_table_selection(case, table)
    case.click(f'table/{table}')


def open_log_list(case):
    case.click('journal/tab/log')
    if any(node['key'] == 'journal/log-back' and node['visible'] for node in case.stable_layout()['nodes']):
        case.click('journal/log-back')


def open_journal_history(case, table):
    case.action('client', 'Probe.openJournal()')
    wait_for(lambda: case.client.evaluate('Probe.ready()'),
             lambda value: (value['screen'] or '').endswith('ArchaeologyJournalScreen'))
    select_probe_table(case, table)
    open_log_list(case)


def active_log_detail(case):
    nodes = case.stable_layout()['nodes']
    keys = [node['key'] for node in nodes if node['visible'] and node['key'].startswith('log/coordinates/')]
    return keys[0] if len(keys) == 1 else keys


def scan_take_journal(case):
    taken, take_action = scan_and_take(case, reset_after=False)
    case.check('scan-loot', taken['logs'][-1]['actual'], {'usb_sig|PLAIN|minecraft:iron_ingot|': 1},
               actions=(take_action,), observation=taken['logs'][-1])
    case.equal('保留未发现项不发完成奖励', taken['claimed'], False)
    select_probe_table(case)
    open_log_list(case)
    case.click('log/' + taken['logs'][-1]['id'])
    detail_key = 'log/coordinates/' + taken['logs'][-1]['id']
    case.check('scan-active-detail', active_log_detail(case), detail_key, actions=(case.last_action,))
    case.screenshot('log-detail')
    case.resize(853, 481)
    layout = case.stable_layout()
    case.equal('奇数窗口保留本次日志详情', any(node['key'] == detail_key for node in layout['nodes']), True)
    search = next(node for node in layout['nodes'] if node['key'] == 'journal/search')
    case.equal('奇数窗口保留搜索', search['text'], '@usb_probe')
    case.click('journal/log-back')
    case.click('log/' + taken['logs'][-1]['id'])
    case.equal('resize 后正常点击命中本次日志', any(node['key'] == detail_key for node in case.stable_layout()['nodes']), True)
    case.screenshot('odd-log-detail')
    case.click('journal/log-back')
    case.click('journal/log-clear-table')
    case.equal('清空确认接管输入', any(node['key'] == 'journal/tab/log' for node in case.stable_layout()['nodes']), False)
    case.action('client', 'Probe.key(256,0)')
    case.equal('取消清空恢复页面', any(node['key'] == 'journal/tab/log' for node in case.stable_layout()['nodes']), True)
    case.equal('取消清空保持权威日志', case.server.evaluate(f'Probe.journal({json.dumps(SCAN_TABLE)}).logs'), taken['logs'])


def journal_viewport(case):
    taken, _ = ensure_scanned_table(case)
    select_probe_table(case)
    open_log_list(case)
    entry_key = 'log/' + taken['logs'][-1]['id']
    detail_key = 'log/coordinates/' + taken['logs'][-1]['id']
    case.click(entry_key)
    case.screenshot('natural')
    case.action('client', 'Probe.guiScale(2)')
    for name, size in [('default', [854, 480]), ('odd', [853, 481]),
                       ('small', [640, 480]), ('restored', [1100, 720]), ('gui-scale', None)]:
        if size is None:
            case.action('client', 'Probe.guiScale(3)')
        else:
            case.resize(*size)
        layout = case.stable_layout()
        width, height = layout['framebuffer']
        gui_scale = layout['guiScale']
        case.equal('原版 GUI 倍率', gui_scale, 3 if name == 'gui-scale' else 2)
        pixels = math.floor(min(gui_scale, width / 412, height / 256))
        case.equal('物理窗口容纳整数倍率', pixels >= 1, True)
        case.equal('视口整数物理倍率', layout['scale'], pixels / gui_scale)
        logical = ([layout['width'], layout['height']] if pixels == gui_scale
                   else [width // pixels, height // pixels])
        case.equal('逻辑画布按实际像素取整', layout['logical'], logical)
        case.equal('resize 保留所选日志详情', any(node['key'] == detail_key for node in layout['nodes']), True)
        search = next(node for node in layout['nodes'] if node['key'] == 'journal/search')
        case.equal('resize 保留搜索草稿', search['text'], '@usb_probe')
        for node in layout['nodes']:
            clip = node['clip']
            if node['visible'] and clip['width'] > 0 and clip['height'] > 0:
                case.equal('可见节点位于视口 ' + (node['key'] or node['kind']),
                           0 <= clip['x'] and 0 <= clip['y'] and clip['x'] + clip['width'] <= layout['width']
                           and clip['y'] + clip['height'] <= layout['height'], True)
        case.click('journal/log-back')
        case.click('journal/tab/archaeology')
        case.click('journal/tab/log')
        case.click(entry_key)
        case.screenshot(name)
        if name in ('default', 'odd', 'gui-scale'):
            case.hover(detail_key)
            case.screenshot(name + '-text-tooltip')
            loot = next(node['key'] for node in case.stable_layout()['nodes'] if node['key'].startswith('log/loot/'))
            case.hover(loot)
            case.screenshot(name + '-item-tooltip')
    case.action('client', 'Probe.guiScale(2)')
    case.click('journal/log-back')
    case.click('journal/tab/log')
    case.click('journal/tab/archaeology')
    case.click('journal/tab/log')
    case.click('journal/log-clear-table')
    opened = case.last_action
    modal = case.stable_layout()
    case.equal('确认框接管布局输入树', any(node['key'] == 'journal/tab/log' for node in modal['nodes']), False)
    case.resize(1000, 700)
    restored = case.stable_layout()
    case.check('viewport-modal-resize',
               dict(modal=any(node['kind'] == 'MODAL' for node in restored['nodes']),
                    root=any(node['key'] == 'journal/tab/log' for node in restored['nodes'])),
               dict(modal=True, root=False), actions=(opened, case.last_action))
    case.action('client', 'Probe.key(256,0)')
    case.equal('取消确认后恢复根输入树', any(node['key'] == 'journal/tab/log' for node in case.stable_layout()['nodes']), True)
    case.equal('关闭确认框不删除日志', case.server.evaluate(f'Probe.journal({json.dumps(SCAN_TABLE)}).logs'), taken['logs'])
    case.click(entry_key)
    case.check('viewport-active-detail', active_log_detail(case), detail_key, actions=(case.last_action,))
    case.screenshot('modal-dismissed')


def journal_restart(case):
    taken, _ = scan_and_take(case, COMPLETE_TABLE, 'minecraft:emerald')
    case.equal('完整表领取奖励', taken['claimed'], True)
    case.equal('完成奖励一枚', taken['coins'], 1)
    expected = case.action('server', f'Probe.prepareRestartMetadata({json.dumps(COMPLETE_TABLE)},{json.dumps(taken["logs"][-1]["id"])})')
    entry = expected['logs'][-1]
    case.equal('恢复基线维度', entry['context']['dimension'], 'minecraft:overworld')
    case.equal('恢复基线坐标', entry['context']['pos'], [0, 100, 1])
    case.equal('恢复基线备注', entry['note'], 'Probe recovery note')
    case.equal('恢复基线保留设置', expected['history']['retentionLimit'], 7)
    case.equal('记录实际游戏时间', int(entry['created']['gameTime']) > 0, True)
    table = json.dumps(COMPLETE_TABLE)
    open_log_list(case)
    mirror = journal_snapshot(expected)
    case.expect('重启前元数据同步', lambda: case.client.evaluate(f'Probe.journal({table})'),
                lambda value: value == mirror, expected=mirror)
    case.record['savedBeforeRestart'] = expected
    restarted = case.restart_server(fresh_client=True)
    client = case.client
    rejoined = case.last_action
    restored = case.server.evaluate(f'Probe.journal({json.dumps(COMPLETE_TABLE)})')
    case.check('restored-server', restored, expected, actions=(restarted, rejoined))
    open_journal_history(case, COMPLETE_TABLE)
    case.await_check('restored-client', lambda: client.evaluate(f'Probe.journal({table})'), mirror,
                     actions=(restarted, rejoined, case.last_action))
    case.equal('重启登录不重复奖励', case.server.evaluate('Probe.inventoryCount("unsuspiciousblock:ancient_coin")'), 1)
    case.runtime.stop('client')
    client = case.client
    case.equal('再次登录不重复奖励', case.server.evaluate('Probe.inventoryCount("unsuspiciousblock:ancient_coin")'), 1)
    open_journal_history(case, COMPLETE_TABLE)
    case.click('log/' + expected['logs'][-1]['id'])
    case.screenshot('restored-log')


def calculate_scenario(case, luck, table=SCAN_TABLE):
    def label(key):
        return case.client.evaluate(f'Probe.label("screen.unsuspiciousblock.archaeology_journal.simulation.{key}")')

    case.click({'name': label('params.title')})
    luck_name = label('params.luck')
    apply_calc = label('params.apply_calculate')
    apply_cached = label('params.apply')
    nodes = case.stable_layout()['nodes']
    inputs = [node for node in nodes if node['kind'] == 'TEXT_INPUT' and node['visible']]
    if any(node['name'] == luck_name for node in inputs):
        case.click({'kind': 'TEXT_INPUT', 'name': luck_name})
        case.action('client', f'Probe.replaceText({json.dumps(luck)})')
    else:
        anchor = apply_calc if any(node['name'] == apply_calc and node['visible'] for node in nodes) else apply_cached
        case.action('client', f'Probe.editNumber({json.dumps(luck_name)}, {json.dumps(luck)}, {json.dumps(anchor)})')
    after_nodes = case.stable_layout()['nodes']
    confirm_label = apply_calc if any(node['name'] == apply_calc and node['visible'] for node in after_nodes) else apply_cached
    case.click({'name': confirm_label})
    result = case.expect('场景页输入模拟完成', lambda: case.client.evaluate(f'Probe.simulationState({json.dumps(table)})'),
                         lambda value: value and math.isclose(value['luck'], float(luck), abs_tol=1e-6)
                         and value['status'] == 'cached', expected={'luck': float(luck), 'status': 'cached'})
    case.equal('场景页输入求值完成', result['evaluation'], 'COMPLETE')
    return result


def simulation_reload(case):
    ensure_scanned_table(case)
    ensure_discovered_table(case, LUCK_SIM_TABLE)
    script = (case.runtime.root / 'tools/probes/scripts/simulation.js').read_text(encoding='utf-8')
    case.client.install(script)
    luck_json = json.dumps(LUCK_SIM_TABLE)
    select_probe_table(case, LUCK_SIM_TABLE)
    case.click('journal/tab/scenario')
    wait_for(lambda: case.client.evaluate(f'Probe.simulationState({luck_json})'), bool)
    base_sim = calculate_scenario(case, '0', LUCK_SIM_TABLE)
    case.equal('luck=0 时 diamond 为 0.25、coal 为 0.75',
               (round(base_sim['items']['minecraft:diamond']['lower'], 4),
                round(base_sim['items']['minecraft:coal']['lower'], 4)),
               (0.25, 0.75))
    luck2_sim = calculate_scenario(case, '2', LUCK_SIM_TABLE)
    case.equal('luck=2 时 diamond 升为 5/6、echo_shard 激活至 1.0',
               (abs(luck2_sim['items']['minecraft:diamond']['lower'] - (5.0 / 6.0)) < 1e-5,
                luck2_sim['items']['minecraft:echo_shard']['lower']),
               (True, 1.0))

    case.action('server', 'Probe.command("reload")')
    wait_for(lambda: catalog_generation(case.server), lambda value: value > luck2_sim['generation'], timeout=90)
    for side in ('server', 'client'):
        case.runtime.install(side)
    case.client.install(script)
    current = case.expect('重载目录同步', lambda: case.client.evaluate(f'Probe.simulationState({luck_json})'),
                          lambda value: value is not None and value['generation'] > luck2_sim['generation'],
                          expected={'generationGreaterThan': luck2_sim['generation']})
    select_probe_table(case, LUCK_SIM_TABLE)
    case.click('journal/tab/scenario')
    result = calculate_scenario(case, '1', LUCK_SIM_TABLE)
    case.check('simulation-after-reload',
               {'generationGreater': result['generation'] > luck2_sim['generation'],
                'generationMatch': result['generation'] == current['generation'],
                'diamondLowerOk': abs(result['items']['minecraft:diamond']['lower'] - 0.6) < 1e-5},
               {'generationGreater': True, 'generationMatch': True, 'diamondLowerOk': True},
               actions=(case.last_action,), observation=result)
    case.screenshot('after-reload')


def journal_catalog_loading(case):
    taken, _ = ensure_scanned_table(case)
    detail_key = 'log/coordinates/' + taken['logs'][-1]['id']
    script = (case.runtime.root / 'tools/probes/scripts/catalog_loading.js').read_text(encoding='utf-8')
    case.server.install(script)
    case.client.install(script)
    table = json.dumps(SCAN_TABLE)
    initial = case.client.evaluate(f'Probe.catalogView({table})')
    case.defer('server', 'Probe.command("tick rate 20")')
    case.action('server', 'Probe.command("tick rate 2")')
    cold = case.action('server', f'(Probe.rebuildColdCatalog(),Probe.catalogSnapshot({table}))')
    rebuilt = case.last_action
    generation = cold['generation']
    case.record['coldSnapshot'] = cold
    case.check('static-server', cold['fixtures'], CATALOG_FIXTURE, actions=(rebuilt,))
    case.equal('重建完成后基准尚未模拟', (cold['generation'], cold['busy'], cold['measured']), (generation, True, 'PENDING'))

    query = lambda: case.client.evaluate(f'Probe.catalogView({table})')
    pending = case.expect('客户端自然收到新代目录索引', query,
                          lambda value: value and value['generation'] == generation and value['ready'],
                          expected={'generation': generation, 'ready': True})
    case.check('static-client', pending['fixtures'], CATALOG_FIXTURE, actions=(rebuilt,))
    case.equal('历史日志独立保留', pending['logs'], initial['logs'])
    locked = case.client.evaluate(f'Probe.catalogView({json.dumps(CATALOG_CHILD)})')
    case.equal('未解锁子表的候选可从索引读取',
               (locked['generation'], locked['indexItems'], locked['canReadDetail'], locked['hasDetail'], locked['measured']),
               (generation, ['minecraft:book', 'minecraft:paper'], False, False, None))
    welcome = case.stable_layout()
    if any(node['key'] == 'journal/search' and node['visible'] for node in welcome['nodes']):
        case.click('journal/search-toggle')
        welcome = case.stable_layout()
    if any(node['key'] == 'journal/directory-back' and node['visible'] for node in welcome['nodes']):
        case.click('journal/directory-back')
        welcome = case.stable_layout()
    case.equal('欢迎页和分类同时可浏览',
               any(node['key'] == 'journal/welcome' for node in welcome['nodes'])
               and any(node['key'].startswith('category/') for node in welcome['nodes']), True)
    case.screenshot('catalog-before-measurement')
    select_probe_table(case)
    open_log_list(case)
    log_key = 'log/' + taken['logs'][-1]['id']
    wait_for(lambda: case.client.evaluate('Probe.layout()'),
             lambda layout: any(node['key'] == log_key and node['visible'] for node in layout['nodes']))
    case.click(log_key)
    selected = case.last_action

    ready = case.expect('求值后当前表概率单独回填', query,
                        lambda value: value and value['hasDetail'] and value['measured'] == 'COMPLETE',
                        expected='evaluation=COMPLETE')
    progress = case.server.evaluate(f'Probe.catalogProgress({table})')
    case.check('measured-current', (ready['generation'], progress['generation'], progress['measured']),
               (generation, generation, True), actions=(rebuilt, selected))
    case.equal('下一次更新保留目录成员', ready['fixtures'], CATALOG_FIXTURE)
    case.equal('冷缓存重新求值所得物品概率',
               {item['id']: item['state'] for item in ready['items']}.get('minecraft:iron_ingot'), 'EXACT')
    case.check('individual-reading', active_log_detail(case), detail_key, actions=(rebuilt, selected))
    case.screenshot('catalog-after-measurement')

    case.action('server', 'Probe.command("tick rate 20")')
    case.expect('当代服务端预热与基准队列排空', lambda: case.server.evaluate(f'Probe.catalogProgress({table})'),
                lambda value: value['generation'] == generation and not value['busy'],
                expected={'generation': generation, 'busy': False})
    committed = query()
    case.equal('目录保留静态状态及当前调用概率', (committed['shared'], committed['items']),
               ('PENDING', ready['items']))
    case.check('shared-reading', active_log_detail(case), detail_key, actions=(rebuilt, selected, case.last_action))
    case.record['readySnapshot'] = case.server.evaluate(f'Probe.catalogSnapshot({table})')


def ui_member_tree(case):
    from .ui_cases import member_tree
    taken, _ = ensure_scanned_table(case)
    select_probe_table(case)
    member_tree(case, taken, SCAN_TABLE)


def ui_form_bodies(case):
    from .ui_cases import form_bodies
    scan_and_take(case, FORM_TABLE)
    select_probe_table(case, FORM_TABLE)
    form_bodies(case, FORM_TABLE)


WIRE_STRESS_TABLE = 'usb_probe:archaeology/wire_stress'
_WIRE_LINE = re.compile(r'\[usb-journal-wire\] (request|fragment|cancel|measurement) (.+)')
_WIRE_KV = re.compile(r'(\w+)=(\S+)')


def _wire_transfers(log_path, kind, table=None):
    rows = []
    for line in log_path.read_text(encoding='utf-8', errors='replace').splitlines():
        if (match := _WIRE_LINE.search(line)) is None:
            continue
        row = dict(_WIRE_KV.findall(match[2]))
        row['event'] = match[1]
        rows.append(row)
    requests = [row for row in rows if row['event'] == 'request' and row.get('kind') == kind
                and (table is None or row.get('table') == table)]
    return [dict(request, fragments=[row for row in rows if row['event'] == 'fragment'
                                    and row.get('kind') == kind and row.get('ticket') == request['ticket']])
            for request in requests]


def _fragments_complete(fragments):
    if not fragments:
        return False
    offset = 0
    totals = {int(row['total']) for row in fragments}
    for row in fragments:
        if int(row['offset']) != offset:
            return False
        offset += int(row['bytes'])
    return totals == {offset}


def _stage_wire_stress_pack(case):
    pack = case.runtime.directory / 'server/world/datapacks/usb_probe/data/usb_probe'
    pools = []
    for index in range(300):
        team = base64.b64encode(hashlib.shake_256(f'usb-wire-team-{index}'.encode()).digest(180)).decode('ascii')
        lore = base64.b64encode(hashlib.shake_256(f'usb-wire-lore-{index}'.encode()).digest(120)).decode('ascii')
        pools.append({
            'rolls': 1,
            'entries': [{
                'type': 'minecraft:item',
                'name': 'minecraft:paper',
                'conditions': [{'condition': 'minecraft:entity_properties', 'entity': 'this', 'predicate': {'team': team}}],
                'functions': [{'function': 'minecraft:set_name', 'name': {'text': lore}, 'target': 'item_name'}],
            }],
        })
    write_json(pack / 'loot_table/archaeology/wire_stress.json', {'type': 'minecraft:archaeology', 'pools': pools})
    write_json(pack / 'unsuspiciousblock/loot_invocation_entries/wire_stress.json',
               {'schema_version': 1, 'table': WIRE_STRESS_TABLE, 'host': 'minecraft:chest'})
    config = case.runtime.directory / 'server/world/serverconfig/unsuspiciousblock-loot-tracking.json'
    settings = json.loads(config.read_text(encoding='utf-8')) if config.exists() else {'schema_version': 1}
    rules = settings.get('additional_tracking_rules', [])
    if WIRE_STRESS_TABLE not in rules:
        settings['additional_tracking_rules'] = [*rules, WIRE_STRESS_TABLE]
    write_json(config, settings)


def journal_wire_cache(case):
    scripts = case.runtime.root / 'tools/probes/scripts'
    diagnostics_js = (scripts / 'journal_diagnostics.js').read_text(encoding='utf-8')
    catalog_js = (scripts / 'catalog_loading.js').read_text(encoding='utf-8')
    _stage_wire_stress_pack(case)
    before_gen = catalog_generation(case.server)
    case.action('server', 'Probe.command("reload")')
    case.expect('压力夹具目录重载生效', lambda: catalog_generation(case.server),
                lambda value: value > before_gen, expected={'generationGreaterThan': before_gen}, timeout=90)
    case.runtime.install('server')
    ensure_discovered_table(case, WIRE_STRESS_TABLE)
    for side in ('server', 'client'):
        case.runtime.controls[side].install(diagnostics_js + '\n' + catalog_js)

    server_summary = case.server.evaluate('Probe.catalogIndexSummary()')
    client_diag = wait_for(
        lambda: case.client.evaluate('Probe.indexDiagnostics()'),
        lambda value: value['ready'] and value['generation'] == server_summary['generation'],
        timeout=90,
    )
    client_log = case.runtime.directory / 'client/logs/latest.log'
    catalog_transfers = _wire_transfers(client_log, 'CATALOG')
    case.check('wire-catalog-index',
               dict(hashMatch=client_diag['hash'] == server_summary['hash'],
                    hasTransfer=any(_fragments_complete(row['fragments']) for row in catalog_transfers)),
               dict(hashMatch=True, hasTransfer=True), observation=dict(server=server_summary, client=client_diag))

    select_probe_table(case, WIRE_STRESS_TABLE)
    stress_json = json.dumps(WIRE_STRESS_TABLE)
    wait_for(lambda: case.client.evaluate(f'Probe.tableDetailState({stress_json})'),
             lambda value: value and value['hasDetail'] and value['measured'] == 'COMPLETE', timeout=150)
    detail_transfers = _wire_transfers(client_log, 'TABLE_DETAIL', WIRE_STRESS_TABLE)
    invocation_transfers = _wire_transfers(client_log, 'LOOT_INVOCATION', WIRE_STRESS_TABLE)
    case.check('wire-fragment-integrity',
               dict(detailMultipart=any(len(row['fragments']) >= 2 and _fragments_complete(row['fragments'])
                                        and row['fragments'][0].get('encoding') == '1' for row in detail_transfers),
                    invocationComplete=any(_fragments_complete(row['fragments'])
                                           and row['fragments'][0].get('encoding') == '1' for row in invocation_transfers)),
               dict(detailMultipart=True, invocationComplete=True))

    detail_hash = client_diag['detailHashes'][WIRE_STRESS_TABLE]
    block_path = case.runtime.directory / 'client/unsuspiciousblock_cache/catalog' / f'v1-table-{detail_hash}.bin'
    original_digest = wait_for(lambda: digest(block_path) if block_path.is_file() else None, bool, timeout=20)
    case.runtime.stop('client')
    raw_bytes = block_path.read_bytes()
    block_path.write_bytes(bytes([raw_bytes[0] ^ 255]) + raw_bytes[1:])
    client = case.client
    restarted_action = case.last_action
    client.install(diagnostics_js + '\n' + catalog_js)
    open_journal_history(case, WIRE_STRESS_TABLE)
    wait_for(lambda: client.evaluate(f'Probe.tableDetailState({stress_json})'),
             lambda value: value and value['hasDetail'], timeout=90)
    case.screenshot('wire-cache-recovered')
    restored_digest = wait_for(lambda: digest(block_path) if block_path.is_file() else None,
                               lambda value: value == original_digest, timeout=30)
    debug_evidence = any(
        block_path.name in line and 'Discarding invalid' in line
        for name in ('latest.log', 'debug.log')
        for line in (case.runtime.directory / 'client/logs' / name).read_text(encoding='utf-8', errors='replace').splitlines()
        if (case.runtime.directory / 'client/logs' / name).is_file()
    )
    recovered_transfers = [row for row in _wire_transfers(client_log, 'TABLE_DETAIL', WIRE_STRESS_TABLE)
                           if row.get('hash') == detail_hash and _fragments_complete(row['fragments'])]
    case.check('disk-cache-corruption-recovery',
               dict(restored=restored_digest == original_digest, logged=debug_evidence, retransfer=bool(recovered_transfers)),
               dict(restored=True, logged=True, retransfer=True), actions=(restarted_action,))
