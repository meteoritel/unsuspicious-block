"""笔记回归、界面和基准负载共享的扫描取物与选表流程。"""
from collections import Counter
import json

from .autojs import ProbeError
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
    return dict(unlocked=value['unlocked'], allItemsUnlocked=value['allItemsUnlocked'],
                claimed=value['claimed'], items=value['items'], logs=value['logs'],
                history={key: history[key] for key in ('retentionLimit', 'firstUnlock')} if history is not None else None)


def record_journal_sample(control, step, table):
    sample = control.evaluate(f'Probe.journalSample({json.dumps(table)})')
    step[f'{control.side}Tick'] = sample['tick']
    step.setdefault('after', {})[control.side] = sample['journal']
    return sample['journal']


def _lifetime(state):
    history = state['history']
    return 0 if history is None else int(history['lifetimeEntryCount'])


def new_log(case, before, after):
    previous = {entry['id'] for entry in before['logs']}
    added = [entry for entry in after['logs'] if entry['id'] not in previous]
    case.equal('本次新增日志身份', len(added), 1)
    case.equal('终身累计增加一次', _lifetime(after), _lifetime(before) + 1)
    return added[0]


SCAN_POS = [0, 100, 1]
SCAN_BLOCK = 'minecraft:suspicious_sand'


def scan_snapshot(case, table):
    return case.server.evaluate(f'Probe.scanSnapshot({json.dumps(table)}, {json.dumps(SCAN_POS)})')


def _inventory_delta(before, after):
    delta = Counter()
    for stack in after['inventory']:
        delta[stack['id']] += stack['count']
    for stack in before['inventory']:
        delta[stack['id']] -= stack['count']
    return {item: count for item, count in delta.items() if count}


def settlement(state):
    keys = ('unlocked', 'allItemsUnlocked', 'claimed', 'items', 'logs', 'history', 'pending', 'loot', 'inventory', 'drops')
    return {key: state[key] for key in keys}


def _on_sand(state, scanned):
    return state['target'] == SCAN_POS and state['block'] == SCAN_BLOCK and state['scanned'] is scanned


def scan_input(case, sample, *, scanned):
    def ready(view):
        sample['client'] = view
        return (_on_sand(view, scanned) and view['rightClickDelay'] == 0
                and view['screen'] is None and not view['loading']
                and view['mainHand'] == 'unsuspiciousblock:suspicious_reader'
                and view['offHand'] == 'unsuspiciousblock:archaeological_shovel')

    wait_for(lambda: case.client.evaluate('Probe.scanView()'), ready)


def prepare_scan(case, step, table):
    case.action('client', 'Probe.closeScreen()')
    wait_for(lambda: case.server.evaluate(f'Probe.catalogReady({json.dumps(table)})'),
             lambda value: value['exists'] and value['tracked'])
    stage_arena(case)
    build_scene(case, f'function usb_probe:arena/scan {{table:{json.dumps(table)}}}')
    require_blocks(case, (SCAN_POS, SCAN_BLOCK))
    move_player(case, ARENA_POSITION, ARENA_ROTATION)
    case.action('server', 'Probe.command("gamemode survival UsbProbe")')
    case.action('server', 'Probe.equipScan()')
    after = step['after'] = dict(server=scan_snapshot(case, table))
    if not _on_sand(after['server'], False):
        raise ProbeError(f'服务端未就绪或已有扫描授权: {after}')
    scan_input(case, after, scanned=False)
    return after['server']


def use_sand(case, step, table, previous, *, scanned):
    before = step['before'] = {}
    scan_input(case, before, scanned=scanned)
    server = before['server'] = scan_snapshot(case, table)
    if (not _on_sand(server, scanned) or server['uuid'] != previous['uuid']
            or server['generation'] != previous['generation']):
        raise ProbeError(f'服务端目标、玩家或目录代次与前一步不符: {before}')
    # 拍摄和等待同步期间的延迟结算不能归给下一次按键。
    case.equal('输入前结算未发生变化', settlement(server), settlement(previous))

    try:
        dispatch = step['dispatch'] = case.action('client', 'Probe.useTracked(actionId)', path='client-use-key')
    finally:
        action = step['inputAction'] = case.last_action
    lookup = f'Probe.scanInteraction({json.dumps(action)})'
    after = step['after'] = {}

    def receive():
        interaction = case.client.evaluate(lookup, action_id=action)
        step['receipt'] = interaction['receipt']
        after['client'] = interaction['client']
        after['server'] = scan_snapshot(case, table)
        return step['receipt']

    receipt = wait_for(receive, lambda value: value is not None, timeout=10)
    if (dispatch['actionId'] != action or receipt['actionId'] != action or receipt['key'] != 'key.use'
            or not receipt['binding'] or receipt['target'] != SCAN_POS
            or not before['client']['tick'] <= dispatch['tick'] <= receipt['tick'] <= after['client']['tick']):
        raise ProbeError(f'本次使用键未送达场景目标: {receipt}')
    hands = [(row['hand'], row['result'], row['target']) for row in receipt['hands']]
    expected = [('MAIN_HAND', 'PASS', SCAN_POS), ('OFF_HAND', 'SUCCESS', SCAN_POS)] if scanned else [
        ('MAIN_HAND', 'SUCCESS', SCAN_POS)]
    case.equal('客户端各手交互结果', hands, expected)

    def observe():
        after['server'] = scan_snapshot(case, table)
        after['client'] = case.client.evaluate('Probe.scanView()')
        return after['server']

    return case.expect('服务端目标授权变化', observe, lambda value: _on_sand(value, not scanned),
                       expected=dict(target=SCAN_POS, block=SCAN_BLOCK, scanned=not scanned))


def check_scan(case, before, scanned, signature, *, rewards=()):
    case.equal('扫描解锁表', scanned['unlocked'], True)
    case.equal('扫描记录目标物品', signature in scanned['items'], True)
    case.equal('扫描解锁物品', scanned['items'][signature]['unlocked'], True)
    baseline = before['items'][signature]['count'] if signature in before['items'] else 0
    case.equal('扫描不累计实得', scanned['items'][signature]['count'], baseline)
    # 发现即完成的表会在首扫时发奖，目标战利品则必须等到取物后才到账。
    case.equal('首扫背包增量仅含预期奖励', _inventory_delta(before, scanned), Counter(rewards))
    case.equal('首扫完成奖励标记', scanned['claimed'], bool(rewards))
    case.equal('扫描无额外掉落', scanned['drops'], before['drops'])
    case.equal('首扫不生成已结算日志', scanned['logs'], before['logs'])
    case.equal('首扫不增加终身日志累计', _lifetime(scanned), _lifetime(before))


def check_delivery(case, scanned, taken, item):
    signature = f'usb_sig|PLAIN|{item}|'
    case.equal('取物清空目标和待定日志', (taken['loot'], taken['pending']), (0, False))
    case.equal('取物保留目标物品记录', signature in taken['items'], True)
    case.equal('取物只累计一次', taken['items'][signature]['count'], scanned['items'][signature]['count'] + 1)
    case.equal('取物背包仅增加目标物品', _inventory_delta(scanned, taken), {item: 1})
    case.equal('取物无额外掉落', taken['drops'], scanned['drops'])
    entry = new_log(case, scanned, taken)
    case.equal('日志预期', entry['expected'], {signature: 1})
    case.equal('日志目标', entry['context']['pos'], SCAN_POS)
    return entry


def prepare_restart_log(case, table, item, *, rewards):
    signature = f'usb_sig|PLAIN|{item}|'
    with case.step(label='布置扫描场景', purpose='setup') as setup:
        case.reset_table(table, reset_after=True)
        before = prepare_scan(case, setup, table)
    with case.step(label='首次右键', purpose='setup') as first:
        scanned = use_sand(case, first, table, before, scanned=False)
        check_scan(case, before, scanned, signature, rewards=rewards)
        case.equal('首扫保留一份战利品和待定日志', (scanned['loot'], scanned['pending']), (1, True))
    with case.step(label='副手取物', purpose='setup') as take:
        taken = use_sand(case, take, table, scanned, scanned=True)
        entry = check_delivery(case, scanned, taken, item)
        case.equal('日志实得', entry['actual'], {signature: 1})
    with case.step(label='重复右键', purpose='setup') as repeat:
        repeated = use_sand(case, repeat, table, taken, scanned=False)
        case.equal('重复右键无额外收益', settlement(repeated), settlement(taken))
        scan_input(case, repeat['after'], scanned=True)
    with case.step(label='打开笔记并同步日志', purpose='setup') as journal:
        open_journal_history(case, table)
        snapshot = journal_snapshot(taken)
        case.expect('客户端按需同步', lambda: record_journal_sample(case.client, journal, table),
                    lambda value: value == snapshot, expected=snapshot)
        case.click('journal/tab/archaeology')
    return taken


def ensure_scanned_table(case):
    """同会话共享实际扫描、取物和日志，避免反复清空已就绪的表。"""
    case.client
    case.own_scene()
    with case.step(label='准备日志来源', purpose='setup') as setup:
        existing = case.server.evaluate(f'Probe.journal({json.dumps(SCAN_TABLE)})')
        reuse = existing['unlocked'] and bool(existing['logs']) and not existing['claimed']
        setup['before'] = dict(server=existing)
        if reuse:
            case.action('server', 'Probe.equipScan()')
        else:
            case.reset_table(SCAN_TABLE, reset_after=False)
            before = prepare_scan(case, setup, SCAN_TABLE)

    if not reuse:
        with case.step(label='扫描日志目标', purpose='setup') as first:
            scanned = use_sand(case, first, SCAN_TABLE, before, scanned=False)
        with case.step(label='取物生成日志', purpose='setup') as take:
            existing = use_sand(case, take, SCAN_TABLE, scanned, scanned=True)
            if not existing['logs']:
                raise ProbeError('取物后未生成布景所需的日志')

    snapshot = journal_snapshot(existing)
    with case.step(label='打开已同步的日志', purpose='setup') as journal:
        open_journal_history(case, SCAN_TABLE)
        wait_for(lambda: record_journal_sample(case.client, journal, SCAN_TABLE), lambda value: value == snapshot)
        case.click('journal/tab/archaeology')
    return snapshot


def ensure_discovered_table(case, table):
    """通过扫描与取物解锁指定表，不要求辅助夹具产出特定物品。"""
    client = case.client
    existing = case.server.evaluate(f'Probe.journal({json.dumps(table)})')
    if existing['unlocked']:
        return
    with case.step(label='布置解锁场景', purpose='setup') as setup:
        before = prepare_scan(case, setup, table)
    with case.step(label='扫描解锁表', purpose='setup') as first:
        scanned = use_sand(case, first, table, before, scanned=False)
        case.equal('扫描解锁表', scanned['unlocked'], True)
    # 条件表可能没有产物；空目标不发生交付，也不会清除本次扫描授权。
    if scanned['loot']:
        with case.step(label='副手取物', purpose='setup') as take:
            taken = use_sand(case, take, table, scanned, scanned=True)
            case.equal('取物完成', (taken['loot'], taken['pending']), (0, False))
    with case.step(label='打开已解锁笔记', purpose='setup') as journal:
        before = journal['before'] = {}
        scan_input(case, before, scanned=scanned['loot'] == 0)
        wait_for(lambda: record_journal_sample(client, journal, table), lambda value: value['unlocked'])
        open_journal(case)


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


def open_journal(case):
    # 重连后玩家对象创建早于背包同步与加载层退出。
    wait_for(lambda: case.client.evaluate('Probe.journalInput()'),
             lambda state: state['screen'] is None and not state['loading']
             and state['item'] == 'unsuspiciousblock:archaeology_journal')
    case.action('client', 'Probe.openJournal()', path='client-key')
    wait_for(lambda: case.client.evaluate('Probe.ready()'),
             lambda value: (value['screen'] or '').endswith('ArchaeologyJournalScreen'))


def open_journal_history(case, table):
    open_journal(case)
    select_probe_table(case, table)
    open_log_list(case)


def active_log_detail(case):
    nodes = case.stable_layout()['nodes']
    keys = [node['key'] for node in nodes if node['visible'] and node['key'].startswith('log/coordinates/')]
    return keys[0] if len(keys) == 1 else keys
