"""笔记回归、界面和基准负载共享的扫描取物与选表流程。"""
import json

from .definition import LaunchNeeds, WITH_CLIENT
from .fixtures import JOURNAL_SCAN, fixture_files
from .scenes import ARENA_POSITION, ARENA_ROTATION, build_scene, move_player, require_blocks, stage_arena
from .verdicts import wait_for


JOURNAL_UI = LaunchNeeds(WITH_CLIENT, fixture_files(JOURNAL_SCAN))
SCAN_TABLE = 'usb_probe:archaeology/scan'
CATALOG_PARENT = 'usb_probe:archaeology/loading_parent'
CATALOG_CHILD = 'usb_probe:loading_child'
CATALOG_FIXTURE = {
    'members': {SCAN_TABLE: [], CATALOG_PARENT: [CATALOG_CHILD], CATALOG_CHILD: []},
    'roots': {SCAN_TABLE: 'unsuspiciousblock:brushing', CATALOG_PARENT: 'unsuspiciousblock:brushing'},
}


def journal_snapshot(value):
    history = value['history']
    return dict(unlocked=value['unlocked'], allItemsUnlocked=value.get('allItemsUnlocked', False),
                claimed=value['claimed'], items=value['items'], logs=value['logs'],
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
        return case.server.evaluate(f'Probe.scanState({json.dumps(table)})')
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
