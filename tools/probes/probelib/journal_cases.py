"""考古笔记的进度、恢复、目录与客户端场景。"""
import base64
import hashlib
import json
import math

from .definition import LaunchNeeds, ScriptModule, WITH_CLIENT, probe
from .fixtures import ARENA, JOURNAL_CATALOG, JOURNAL_RESTART, SIMULATION_RELOAD, fixture_files
from .journal_scenes import (
    CATALOG_CHILD, CATALOG_FIXTURE, JOURNAL_UI, SCAN_POS, SCAN_TABLE, active_log_detail, check_delivery,
    check_scan, ensure_discovered_table, ensure_scanned_table, journal_snapshot,
    open_journal_history, open_log_list, prepare_restart_log, prepare_scan, record_journal_sample,
    scan_input, scan_snapshot, select_probe_table, settlement, use_sand,
)
from .log_scanner import parse_wire_transfers
from .execution import write_json
from .runtime import digest
from .scenes import require_blocks, stage_arena
from .verdicts import Check, wait_for


LUCK_SIM_TABLE = 'usb_probe:archaeology/luck_sim'
COMPLETE_TABLE = 'usb_probe:archaeology/complete'
COMPLETION_REWARD = 'unsuspiciousblock:ancient_coin'


SCENE_COMMAND = Check('scene-command', '填充两个空位并替换一名玩家的主手', '原版命令回调和服务端现场')
SCENE_NOTICE = Check('scene-notice', '一次定向消息只入账一次', '客户端通知游标与步骤原文')
SCENE_RESET = Check('scene-reset', '清场移除临时玻璃和背包物品', '服务端方块、背包和客户端主手')


@probe(
    'journal-scene-reset', purpose='独立诊断平坦世界、布景命令、通知与清场',
    required=(SCENE_COMMAND, SCENE_NOTICE, SCENE_RESET),
    needs=LaunchNeeds(WITH_CLIENT, fixtures=fixture_files(ARENA)),
)
def journal_scene_reset(case):
    def scene():
        return case.server.evaluate('({blocks: Probe.sceneBlocks([[0,100,1],[1,100,1]]), '
                                    'count: Probe.inventoryCount("minecraft:glass")})')

    with case.step(SCENE_COMMAND, label='检查默认地层并放置玻璃', purpose='setup') as setup:
        client = case.client
        stage_arena(case)
        require_blocks(case, ([0, -64, 0], 'minecraft:bedrock'), ([0, -63, 0], 'minecraft:dirt'),
                       ([0, -62, 0], 'minecraft:dirt'), ([0, -61, 0], 'minecraft:grass_block'),
                       ([0, -60, 0], 'minecraft:air'))
        setup['before'] = scene()
        empty = dict(blocks=['minecraft:air'] * 2, count=0)
        case.equal('临时区域和玻璃库存为空', setup['before'], empty)
        filled = case.action('server', 'Probe.command("fill 0 100 1 1 100 1 minecraft:glass")')
        equipped = case.action('server', 'Probe.command("item replace entity UsbProbe weapon.mainhand with minecraft:glass 3")')
        setup['after'] = scene()
        case.check(SCENE_COMMAND, (filled, equipped, setup['after']),
                   (2, 1, dict(blocks=['minecraft:glass'] * 2, count=3)))
        case.expect('主手收到玻璃', lambda: client.evaluate('Probe.entityInput().item'),
                    lambda item: item == 'minecraft:glass', expected='minecraft:glass')

    with case.step(SCENE_NOTICE, label='核对定向消息和增量读取') as notice:
        marker = 'USB_M1_SCENE_RESET'
        command = 'tellraw UsbProbe ' + json.dumps(marker)
        case.action('server', f'Probe.command({json.dumps(command)})')

        def messages():
            case.runtime.collect_notifications()
            return [event['text'] for event in notice['notifications'] if event['type'] == 'system']

        wait_for(messages, lambda texts: marker in texts, timeout=10)
        case.check(SCENE_NOTICE, messages().count(marker), 1, observation=notice['notifications'])

    with case.step(SCENE_RESET, label='清场并等待背包同步') as reset:
        reset['before'] = setup['after']
        case.action('server', 'Probe.cleanArena()')
        reset['after'] = scene()
        case.await_check(SCENE_RESET, lambda: (reset['after'], client.evaluate('Probe.entityInput().item')),
                         (empty, 'minecraft:air'))


SCAN_FIRST = Check('scan-first', '固定种子首扫一枚铁锭，未交付', '服务端剩余物品和待定日志')
SCAN_FIRST_HUD = Check('scan-first-hud', '首扫可疑沙子显示一枚铁锭', '客户端新聚焦的 HUD 目标')
SCAN_LOOT = Check('scan-loot', '副手交付一枚铁锭', '服务端背包、实得累计与新增日志')
SCAN_REPEAT = Check('scan-repeat', '空方块再次扫描无收益', '使用键回执、服务端背包和日志')
SCAN_REPEAT_HUD = Check('scan-repeat-hud', '重新扫描空目标', '客户端新聚焦的 HUD 目标')
SCAN_MIRROR = Check('scan-mirror', '本次交付后的服务端状态', '按需同步的客户端笔记镜像')
SCAN_ACTIVE_DETAIL = Check('scan-active-detail', '本次取物新增日志身份', '客户端活动详情')


def _scan_hud(case, step):
    previous = step['before']['client']['hud']['born']

    def focused(view):
        step['after']['client'] = view
        hud = view['hud']
        return (view['screen'] is None and not view['loading'] and not view['hideGui'] and view['hudEnabled']
                and view['target'] == SCAN_POS and view['scanned'] is True
                and hud['born'] != previous and hud['focused'] == SCAN_POS and hud['alpha'] >= 0.9)

    view = wait_for(lambda: case.client.evaluate('Probe.scanView()'), focused, timeout=10)
    return view['hud']['targets']


@probe(
    'scan-take-journal', purpose='扫描、取物、日志与镜像', order=7,
    surface='gui',
    required=(SCAN_FIRST, SCAN_FIRST_HUD, SCAN_LOOT, SCAN_REPEAT, SCAN_REPEAT_HUD, SCAN_MIRROR, SCAN_ACTIVE_DETAIL),
    needs=JOURNAL_UI,
    suites=('core', 'journal-ui'),
)
def scan_take_journal(case):
    item = 'minecraft:iron_ingot'
    signature = f'usb_sig|PLAIN|{item}|'
    with case.step(label='对准可疑沙子', purpose='setup', frames=('before',)) as setup:
        case.reset_table(SCAN_TABLE, reset_after=False)
        before = prepare_scan(case, setup, SCAN_TABLE)
        case.screenshot('before')

    with case.step(SCAN_FIRST, SCAN_FIRST_HUD, label='首次右键', frames=('first-hud',)) as first:
        scanned = use_sand(case, first, SCAN_TABLE, before, scanned=False)
        check_scan(case, before, scanned, signature)
        case.check(SCAN_FIRST, (scanned['loot'], scanned['pending']), (1, True))
        targets = _scan_hud(case, first)
        case.screenshot('first-hud')
        case.check(SCAN_FIRST_HUD, targets, [dict(pos=SCAN_POS, id=item, count=1)])

    with case.step(SCAN_LOOT, label='再次右键：副手取物', frames=('delivered',)) as take:
        taken = use_sand(case, take, SCAN_TABLE, scanned, scanned=True)
        entry = check_delivery(case, scanned, taken, item)
        case.equal('保留未发现项不发完成奖励', taken['claimed'], False)
        case.check(SCAN_LOOT, entry['actual'], {signature: 1}, observation=entry)
        scan_input(case, take['after'], scanned=False)
        case.screenshot('delivered')

    with case.step(SCAN_REPEAT, SCAN_REPEAT_HUD, label='重复右键：空方块再扫描', frames=('repeat-hud',)) as repeat:
        repeated = use_sand(case, repeat, SCAN_TABLE, taken, scanned=False)
        case.check(SCAN_REPEAT, settlement(repeated), settlement(taken))
        targets = _scan_hud(case, repeat)
        case.screenshot('repeat-hud')
        settled = repeat['settled'] = scan_snapshot(case, SCAN_TABLE)
        case.equal('复扫拍摄后仍无额外收益', settlement(settled), settlement(taken))
        case.check(SCAN_REPEAT_HUD, targets, [dict(pos=SCAN_POS, id=None, count=0)])

    with case.step(SCAN_MIRROR, label='打开考古笔记') as journal:
        journal['before'] = dict(server=settled)
        scan_input(case, journal['before'], scanned=True)
        open_journal_history(case, SCAN_TABLE)
        case.await_check(SCAN_MIRROR, lambda: record_journal_sample(case.client, journal, SCAN_TABLE),
                         journal_snapshot(taken))

    with case.step(SCAN_ACTIVE_DETAIL, label='核对新增日志详情', frames=('log-detail',)) as detail:
        detail['before'] = journal['after']
        case.click('log/' + entry['id'])
        detail['after'] = dict(active=active_log_detail(case))
        record_journal_sample(case.client, detail, SCAN_TABLE)
        case.screenshot('log-detail')
        case.check(SCAN_ACTIVE_DETAIL, detail['after']['active'], 'log/coordinates/' + entry['id'])


VIEWPORT_MODAL_RESIZE = Check('viewport-modal-resize', '缩放重新摆放当前确认框', '客户端活动输入布局')
VIEWPORT_ACTIVE_DETAIL = Check('viewport-active-detail', '调整窗口前选定的日志身份', '客户端活动详情')


@probe(
    'journal-viewport', purpose='窗口倍率、详情保持与输入命中', order=8,
    surface='gui',
    required=(VIEWPORT_MODAL_RESIZE, VIEWPORT_ACTIVE_DETAIL),
    needs=JOURNAL_UI,
    suites=('journal-ui',),
)
def journal_viewport(case):
    taken = ensure_scanned_table(case)
    select_probe_table(case)
    open_log_list(case)
    entry_key = 'log/' + taken['logs'][-1]['id']
    detail_key = 'log/coordinates/' + taken['logs'][-1]['id']
    with case.step(VIEWPORT_ACTIVE_DETAIL, label='打开原始视口的日志详情', frames=('natural',)):
        case.click(entry_key)
        case.screenshot('natural')
    case.action('client', 'Probe.guiScale(2)')
    for name, size in [('default', [854, 480]), ('odd', [853, 481]),
                       ('small', [640, 480]), ('restored', [1100, 720]), ('gui-scale', None)]:
        show_tooltips = name in ('default', 'odd', 'gui-scale')
        frames = (name, name + '-text-tooltip', name + '-item-tooltip') if show_tooltips else (name,)
        with case.step(VIEWPORT_ACTIVE_DETAIL, label=f'日志详情视口：{name}', frames=frames):
            if size is None:
                case.action('client', 'Probe.guiScale(3)')
            else:
                case.resize(*size)
            layout = case.stable_layout()
            gui_scale = layout['guiScale']
            case.equal('原版 GUI 倍率', gui_scale, 3 if name == 'gui-scale' else 2)
            case.equal('视口缩放比例有效', layout['scale'] > 0 and layout['logical'][0] > 0 and layout['logical'][1] > 0, True)
            case.equal('resize 保留所选日志详情', any(node['key'] == detail_key for node in layout['nodes']), True)
            search = next((node for node in layout['nodes'] if node['key'] == 'journal/search'), None)
            case.equal('resize 保留搜索草稿', search is not None and search['text'] == '@usb_probe', True)
            case.click('journal/log-back')
            case.click('journal/tab/archaeology')
            case.click('journal/tab/log')
            case.click(entry_key)
            case.screenshot(name)
            if show_tooltips:
                case.hover(detail_key)
                case.screenshot(name + '-text-tooltip')
                loot = next((node['key'] for node in case.stable_layout()['nodes'] if node['key'].startswith('log/loot/')), None)
                case.equal('详情页存在可悬停物品节点', loot is not None, True)
                case.hover(loot)
                case.screenshot(name + '-item-tooltip')
    case.action('client', 'Probe.guiScale(2)')
    case.click('journal/log-back')
    with case.step(VIEWPORT_MODAL_RESIZE):
        case.click('journal/log-clear-table')
        modal = case.stable_layout()
        case.equal('确认框接管布局输入树', any(node['key'] == 'journal/tab/log' for node in modal['nodes']), False)
        case.resize(1000, 700)
    restored = case.stable_layout()
    case.check(VIEWPORT_MODAL_RESIZE,
               dict(modal=any(node['kind'] == 'MODAL' for node in restored['nodes']),
                    root=any(node['key'] == 'journal/tab/log' for node in restored['nodes'])),
               dict(modal=True, root=False))
    case.action('client', 'Probe.key(256,0)')
    case.equal('取消确认后恢复根输入树', any(node['key'] == 'journal/tab/log' for node in case.stable_layout()['nodes']), True)
    with case.step(VIEWPORT_ACTIVE_DETAIL, label='关闭确认框后重开日志详情', frames=('modal-dismissed',)):
        case.click(entry_key)
        case.screenshot('modal-dismissed')
    case.check(VIEWPORT_ACTIVE_DETAIL, active_log_detail(case), detail_key)


RESTORED_SERVER = Check('restored-server', '重启前核对过的权威快照', '重启后的服务端存档')
RESTORED_CLIENT = Check('restored-client', '重启前核对过的权威快照', '空缓存客户端的同步状态')
RESTORED_DETAIL = Check('restored-detail', '重启前取物日志身份', '重连后客户端活动详情')


@probe(
    'journal-restart', purpose='重启与空客户端缓存恢复', order=10,
    surface='gui',
    required=(RESTORED_SERVER, RESTORED_CLIENT, RESTORED_DETAIL),
    needs=LaunchNeeds(
        WITH_CLIENT, fixture_files(JOURNAL_RESTART),
        own_world=True,
        own_world_reason='验证服务端停服重启及空缓存客户端重连恢复',
    ),
    suites=('core',),
)
def journal_restart(case):
    taken = prepare_restart_log(case, COMPLETE_TABLE, 'minecraft:emerald', rewards=(COMPLETION_REWARD,))
    table = json.dumps(COMPLETE_TABLE)
    entry_id = taken['logs'][-1]['id']
    with case.step(label='重启前保存与镜像核对', purpose='setup') as saved:
        saved['before'] = dict(server=scan_snapshot(case, COMPLETE_TABLE))
        case.equal('重启前复扫无延迟收益', settlement(saved['before']['server']), settlement(taken))
        case.equal('完整表领取奖励', taken['claimed'], True)
        sample = case.action('server', f'Probe.prepareRestartMetadata({table}, {json.dumps(entry_id)})')
        saved['serverTick'] = sample['tick']
        expected = sample['journal']
        saved['after'] = dict(server=expected)
        entry = expected['logs'][-1]
        case.equal('恢复基线日志身份', entry['id'], entry_id)
        case.equal('恢复基线维度', entry['context']['dimension'], 'minecraft:overworld')
        case.equal('恢复基线坐标', entry['context']['pos'], SCAN_POS)
        case.equal('恢复基线备注', entry['note'], 'Probe recovery note')
        case.equal('恢复基线保留设置', expected['history']['retentionLimit'], 7)
        case.equal('记录实际游戏时间', int(entry['created']['gameTime']) > 0, True)
        open_log_list(case)
        mirror = journal_snapshot(expected)
        case.expect('重启前元数据同步', lambda: record_journal_sample(case.client, saved, COMPLETE_TABLE),
                    lambda value: value == mirror, expected=mirror)

    with case.step(RESTORED_SERVER, RESTORED_CLIENT, label='重启服务端并使用新客户端') as restart:
        restart['before'] = {side: control.pid for side, control in case.runtime.controls.items()}
        case.restart_server(fresh_client=True)
        client = case.client
        restart['after'] = {side: control.pid for side, control in case.runtime.controls.items()}

    with case.step(RESTORED_SERVER, label='重启后服务端读回', purpose='observation') as restored:
        actual = record_journal_sample(case.server, restored, COMPLETE_TABLE)
        case.check(RESTORED_SERVER, actual, expected)
        coins = case.server.evaluate(f'Probe.inventoryCount({json.dumps(COMPLETION_REWARD)})')
        restored['after']['coins'] = coins
        case.equal('重启登录不重复奖励', coins, 1)

    with case.step(RESTORED_CLIENT, label='空缓存客户端重新打开日志') as sync:
        sync['before'] = client.evaluate(f'Probe.journalSample({table})')
        open_journal_history(case, COMPLETE_TABLE)
        case.await_check(RESTORED_CLIENT, lambda: record_journal_sample(client, sync, COMPLETE_TABLE), mirror)

    with case.step(RESTORED_DETAIL, label='重连后核对日志详情', frames=('restored-log',)) as detail:
        detail['before'] = sync['after']
        case.click('log/' + entry_id)
        detail['after'] = dict(active=active_log_detail(case))
        record_journal_sample(client, detail, COMPLETE_TABLE)
        case.screenshot('restored-log')
        case.check(RESTORED_DETAIL, detail['after']['active'], 'log/coordinates/' + entry_id)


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


SIMULATION_AFTER_RELOAD = Check('simulation-after-reload', '重载前 luck=0/2 模拟与 reload 后新代次 luck=1 输入', '客户端重载后场景状态与概率结果')


@probe(
    'simulation-reload', purpose='场景提交与目录重载', order=12,
    surface='gui',
    required=(SIMULATION_AFTER_RELOAD,),
    needs=LaunchNeeds(
        WITH_CLIENT, fixture_files(SIMULATION_RELOAD),
        modules=(ScriptModule('client', 'scripts/simulation.js'),),
    ),
    suites=('journal-catalog',),
)
def simulation_reload(case):
    ensure_scanned_table(case)
    ensure_discovered_table(case, LUCK_SIM_TABLE)
    luck_json = json.dumps(LUCK_SIM_TABLE)
    select_probe_table(case, LUCK_SIM_TABLE)
    case.click('journal/tab/scenario')
    wait_for(lambda: case.client.evaluate(f'Probe.simulationState({luck_json})'), bool)
    with case.step(SIMULATION_AFTER_RELOAD):
        base_sim = calculate_scenario(case, '0', LUCK_SIM_TABLE)
    case.equal('luck=0 时 diamond 为 0.25、coal 为 0.75',
               (round(base_sim['items']['minecraft:diamond']['lower'], 4),
                round(base_sim['items']['minecraft:coal']['lower'], 4)),
               (0.25, 0.75))
    with case.step(SIMULATION_AFTER_RELOAD):
        luck2_sim = calculate_scenario(case, '2', LUCK_SIM_TABLE)
    case.equal('luck=2 时 diamond 升为 5/6、echo_shard 激活至 1.0',
               (abs(luck2_sim['items']['minecraft:diamond']['lower'] - (5.0 / 6.0)) < 1e-5,
                luck2_sim['items']['minecraft:echo_shard']['lower']),
               (True, 1.0))

    with case.step(SIMULATION_AFTER_RELOAD):
        case.reload_resources(timeout=90)
    current = case.expect('重载目录同步', lambda: case.client.evaluate(f'Probe.simulationState({luck_json})'),
                          lambda value: value is not None and value['generation'] > luck2_sim['generation'],
                          expected={'generationGreaterThan': luck2_sim['generation']})
    select_probe_table(case, LUCK_SIM_TABLE)
    case.click('journal/tab/scenario')
    with case.step(SIMULATION_AFTER_RELOAD):
        result = calculate_scenario(case, '1', LUCK_SIM_TABLE)
    case.check(SIMULATION_AFTER_RELOAD,
               {'generation': result['generation'],
                'diamondLower': round(result['items']['minecraft:diamond']['lower'], 6)},
               {'generation': current['generation'], 'diamondLower': 0.6},
               observation=result)
    case.screenshot('after-reload')


STATIC_SERVER = Check('static-server', '固定根表、子表及分类夹具', '服务端发布目录')
STATIC_CLIENT = Check('static-client', '固定根表、子表及分类夹具', '客户端同步目录')
MEASURED_CURRENT = Check('measured-current', '基准结果与重建代次匹配', '客户端结果与服务端展示状态')
INDIVIDUAL_READING = Check('individual-reading', '选中的具体日志详情', '单表回填后的客户端活动详情')
SHARED_READING = Check('shared-reading', '选中的具体日志详情', '基准队列排空后的客户端活动详情')


@probe(
    'journal-catalog-loading', purpose='静态目录、概率与阅读位置', order=11,
    surface='gui',
    required=(
        STATIC_SERVER,
        STATIC_CLIENT,
        MEASURED_CURRENT,
        INDIVIDUAL_READING,
        SHARED_READING,
    ),
    needs=LaunchNeeds(
        WITH_CLIENT, fixture_files(JOURNAL_CATALOG),
        modules=(ScriptModule('both', 'scripts/catalog_loading.js'),),
    ),
    suites=('journal-catalog',),
)
def journal_catalog_loading(case):
    taken = ensure_scanned_table(case)
    detail_key = 'log/coordinates/' + taken['logs'][-1]['id']
    table = json.dumps(SCAN_TABLE)
    initial = case.client.evaluate(f'Probe.catalogView({table})')
    case.defer('server', 'Probe.command("tick rate 20")')
    case.action('server', 'Probe.command("tick rate 2")')
    with case.step(STATIC_SERVER, STATIC_CLIENT, MEASURED_CURRENT, INDIVIDUAL_READING, SHARED_READING):
        cold = case.action('server', f'(Probe.rebuildColdCatalog(),Probe.catalogSnapshot({table}))')
    generation = cold['generation']
    case.record['coldSnapshot'] = cold
    case.check(STATIC_SERVER, cold['fixtures'], CATALOG_FIXTURE)
    case.equal('重建推进目录代次且基准尚未模拟',
               (generation > initial['generation'], cold['busy'], cold['measured']),
               (True, True, 'PENDING'))

    query = lambda: case.client.evaluate(f'Probe.catalogView({table})')
    pending = case.expect('客户端自然收到新代目录索引', query,
                          lambda value: value and value['generation'] == generation and value['ready'],
                          expected={'generation': generation, 'ready': True})
    case.check(STATIC_CLIENT, pending['fixtures'], CATALOG_FIXTURE)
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
    with case.step(MEASURED_CURRENT, INDIVIDUAL_READING, SHARED_READING):
        case.click(log_key)

    ready = case.expect('求值后当前表概率单独回填', query,
                        lambda value: value and value['hasDetail'] and value['measured'] == 'COMPLETE',
                        expected='evaluation=COMPLETE')
    progress = case.server.evaluate(f'Probe.catalogProgress({table})')
    case.check(MEASURED_CURRENT, (ready['generation'], progress['generation'], progress['measured']),
               (generation, generation, True))
    case.equal('下一次更新保留目录成员', ready['fixtures'], CATALOG_FIXTURE)
    case.equal('冷缓存重新求值所得物品概率',
               {item['id']: item['state'] for item in ready['items']}.get('minecraft:iron_ingot'), 'EXACT')
    case.check(INDIVIDUAL_READING, active_log_detail(case), detail_key)
    case.screenshot('catalog-after-measurement')

    with case.step(SHARED_READING):
        case.action('server', 'Probe.command("tick rate 20")')
    case.expect('当代服务端预热与基准队列排空', lambda: case.server.evaluate(f'Probe.catalogProgress({table})'),
                lambda value: value['generation'] == generation and not value['busy'],
                expected={'generation': generation, 'busy': False})
    committed = query()
    case.equal('目录保留静态状态及当前调用概率', (committed['shared'], committed['items']),
               ('PENDING', ready['items']))
    case.check(SHARED_READING, active_log_detail(case), detail_key)
    case.record['readySnapshot'] = case.server.evaluate(f'Probe.catalogSnapshot({table})')


WIRE_STRESS_TABLE = 'usb_probe:archaeology/wire_stress'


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


WIRE_CATALOG_INDEX = Check('wire-catalog-index', '服务端索引摘要与客户端目录公告及传输完整性匹配', '双端索引摘要与 [usb-journal-wire] 日志')
WIRE_FRAGMENT_INTEGRITY = Check('wire-fragment-integrity', '压力表详情与调用说明的多片连续偏移及压缩编码', '客户端 [usb-journal-wire] 日志')
DISK_CACHE_CORRUPTION_RECOVERY = Check('disk-cache-corruption-recovery', '损坏磁盘缓存分片后客户端丢弃并从网络恢复同摘要分片', '客户端磁盘缓存文件与网络重传日志')


@probe(
    'journal-wire-cache', purpose='目录传输分片、压缩编码与坏块重传恢复', order=13,
    surface='gui',
    required=(WIRE_CATALOG_INDEX, WIRE_FRAGMENT_INTEGRITY, DISK_CACHE_CORRUPTION_RECOVERY),
    needs=LaunchNeeds(
        WITH_CLIENT, fixture_files(JOURNAL_CATALOG),
        own_world=True,
        loot_profile=True,
        own_world_reason='写入大表压力夹具并破坏客户端磁盘分片以验证网络重传',
        modules=(
            ScriptModule('both', 'scripts/journal_diagnostics.js'),
            ScriptModule('both', 'scripts/catalog_loading.js'),
        ),
    ),
)
def journal_wire_cache(case):
    _stage_wire_stress_pack(case)
    with case.step(WIRE_CATALOG_INDEX):
        case.reload_resources(timeout=90, label='压力夹具目录重载生效')
    ensure_discovered_table(case, WIRE_STRESS_TABLE)

    server_summary = case.server.evaluate('Probe.catalogIndexSummary()')
    client_diag = wait_for(
        lambda: case.client.evaluate('Probe.indexDiagnostics()'),
        lambda value: value['ready'] and value['generation'] == server_summary['generation'],
        timeout=90,
    )
    client_log = case.runtime.directory / 'client/logs/latest.log'
    catalog_transfers = parse_wire_transfers(client_log, 'CATALOG')
    case.check(WIRE_CATALOG_INDEX,
               dict(hashMatch=client_diag['hash'] == server_summary['hash'],
                    hasTransfer=any(_fragments_complete(row['fragments']) for row in catalog_transfers)),
               dict(hashMatch=True, hasTransfer=True), observation=dict(server=server_summary, client=client_diag))

    with case.step(WIRE_FRAGMENT_INTEGRITY):
        select_probe_table(case, WIRE_STRESS_TABLE)
    stress_json = json.dumps(WIRE_STRESS_TABLE)
    wait_for(lambda: case.client.evaluate(f'Probe.tableDetailState({stress_json})'),
             lambda value: value and value['hasDetail'] and value['measured'] == 'COMPLETE', timeout=150)
    detail_transfers = parse_wire_transfers(client_log, 'TABLE_DETAIL', WIRE_STRESS_TABLE)
    invocation_transfers = parse_wire_transfers(client_log, 'LOOT_INVOCATION', WIRE_STRESS_TABLE)
    case.check(WIRE_FRAGMENT_INTEGRITY,
               dict(detailMultipart=any(len(row['fragments']) >= 2 and _fragments_complete(row['fragments'])
                                        and row['fragments'][0].get('encoding') == '1' for row in detail_transfers),
                    invocationComplete=any(_fragments_complete(row['fragments'])
                                           and row['fragments'][0].get('encoding') == '1' for row in invocation_transfers)),
               dict(detailMultipart=True, invocationComplete=True))

    detail_hash = client_diag['detailHashes'][WIRE_STRESS_TABLE]
    block_path = case.runtime.directory / 'client/usb_client_data/usb_cache/catalog' / f'v3-table-{detail_hash}.bin'
    original_digest = wait_for(lambda: digest(block_path) if block_path.is_file() else None, bool, timeout=20)
    case.runtime.stop('client')
    raw_bytes = block_path.read_bytes()
    corrupted_bytes = bytes([raw_bytes[0] ^ 255]) + raw_bytes[1:]
    block_path.write_bytes(corrupted_bytes)
    corrupted_digest = digest(block_path)
    with case.step(DISK_CACHE_CORRUPTION_RECOVERY):
        client = case.client
        open_journal_history(case, WIRE_STRESS_TABLE)
    wait_for(lambda: client.evaluate(f'Probe.tableDetailState({stress_json})'),
             lambda value: value and value['hasDetail'], timeout=90)
    case.screenshot('wire-cache-recovered')
    restored_digest = case.expect(
        '损坏磁盘分片被网络重传覆盖',
        lambda: digest(block_path) if block_path.is_file() else None,
        lambda value: value is not None and value != corrupted_digest,
        expected=original_digest,
        timeout=30,
    )
    debug_evidence = any(
        block_path.name in line and 'Discarding invalid' in line
        for name in ('latest.log', 'debug.log')
        if (case.runtime.directory / 'client/logs' / name).is_file()
        for line in (case.runtime.directory / 'client/logs' / name).read_text(encoding='utf-8', errors='replace').splitlines()
    )
    recovered_transfers = [row for row in parse_wire_transfers(client_log, 'TABLE_DETAIL', WIRE_STRESS_TABLE)
                           if row.get('hash') == detail_hash and _fragments_complete(row['fragments'])]
    case.check(DISK_CACHE_CORRUPTION_RECOVERY,
               dict(digest=restored_digest, logged=debug_evidence, retransfer=bool(recovered_transfers)),
               dict(digest=original_digest, logged=True, retransfer=True))
