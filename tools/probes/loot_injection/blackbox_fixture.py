"""核对受控条件、按需试抽和真实开箱观测的同一份夹具。"""
import json

from loot_injection.observation import install_observers, open_chest, open_table, read_selected, selected_entry
from loot_injection.observation_fixture import BURIAL, GUARDED, MARKER_ITEM, OPAQUE, OPAQUE_DRAWS, opaque_file
from loot_injection.observation_relics import sync_actor
from loot_injection.run import ROOT, SOURCE, expression
from probelib.cases import catalog_generation
from probelib.runtime import write_json
from probelib.scenes import ARENA_POSITION, ARENA_ROTATION, build_scene, move_player
from probelib.verdicts import wait_for


APPLE = 'minecraft:apple'
SETTINGS = 'server/world/serverconfig/unsuspiciousblock-loot-tracking.json'
MOD_BUTTON = 'screen.unsuspiciousblock.archaeology_journal.simulation.modifiers.affected_button'
EMERALD = 'minecraft:emerald'


def install_client_observers(case):
    for path in (ROOT / 'tools/probes/scripts/catalog_loading.js',
                 ROOT / 'tools/probes/scripts/loot_ui_inspect.js',
                 SOURCE / 'observe-client.js', SOURCE / 'observation-relics-client.js', SOURCE / 'relics-unified.js'):
        case.client.install(path.read_text(encoding='utf-8'))


def get_rows(page, item):
    return {row['signature']: row['probability'] for row in page['variants'] if row['item'] == item}


def full_page(case, table=BURIAL, *, search='Buried Treasure', after=None):
    open_table(case, table, search=search)
    view = wait_for(lambda: case.client.evaluate(expression('catalogView', table)),
                    lambda row: row and row['entryIndex'] > 0)
    if not view['preferred']:
        selected_entry(case, view['entryIndex'])
    return read_selected(case, table, 'FULL', after=after)


def toggle_source(case, source, table, predicate):
    name = case.client.evaluate(expression('lootSourceName', source))
    point = case.action('client', expression('relicsRevealRow', name, None))
    old = case.client.evaluate(expression('observationScenario', table))
    case.action('client', expression('relicsPointClick', point))
    state = wait_for(lambda: case.client.evaluate(expression('observationScenario', table)),
                     lambda row: row and row['input'] != old['input']
                     and row['status'] in ('UNCOMPUTED', 'CACHED', 'PENDING'))
    if state['status'] == 'UNCOMPUTED':
        calculate = case.client.evaluate(expression('label', 'screen.unsuspiciousblock.archaeology_journal.simulation.calculate'))
        case.click({'text': calculate})
    case.click('journal/tab/archaeology')
    return case.expect('切换模组后签发的场景读数',
                       lambda: case.client.evaluate('Probe.observationPage()'),
                       lambda page: page and page['id'] == table and page['status'] == 'COMPLETE' and predicate(page),
                       expected=source, timeout=90)


def reload_world(case):
    previous = catalog_generation(case.server)
    case.action('client', 'Probe.closeScreen()')
    case.commands('reload')
    wait_for(lambda: catalog_generation(case.server), lambda current: current > previous, timeout=150)
    case.server.install((SOURCE / 'observe.js').read_text(encoding='utf-8'))
    case.server.install((SOURCE / 'observation-game.js').read_text(encoding='utf-8'))
    return previous


def configure(case, **changes):
    path = case.runtime.directory / SETTINGS
    settings = json.loads(path.read_text(encoding='utf-8'))
    write_json(path, settings | changes)
    return reload_world(case)


def log_evidence(case, label, *parts):
    directory = case.runtime.directory / 'server/logs'
    path = directory / 'debug.log'
    path = path if path.is_file() else directory / 'latest.log'
    return case.expect(label, lambda: [line for line in path.read_text(encoding='utf-8').splitlines()
                        if all(part in line for part in parts)], bool, expected=list(parts), timeout=15)


def sync_concrete(case, table):
    sync_actor(case, table, environment='CONCRETE')
    return case.expect('实际位置同步发布 CONCRETE 场景',
                       lambda: case.client.evaluate('Probe.observationPage()'),
                       lambda row: row and row['id'] == table and row['status'] == 'COMPLETE'
                       and row['environment'] == 'CONCRETE', expected='CONCRETE')


def config_cycle(case, record):
    for slug, settings, expected_trials in (
        ('disabled', dict(blackbox_probing_enabled=False), (False, False)),
        ('idBlacklist', dict(blackbox_probing_enabled=True, blackbox_probing_blacklist=[f'{OPAQUE}:reward']),
         (False, True)),
        ('namespaceBlacklist', dict(blackbox_probing_blacklist=[OPAQUE]), (False, False)),
    ):
        previous = configure(case, **settings)
        page = full_page(case, after=previous)
        calls = case.server.evaluate(expression('lootOpaqueCalls', OPAQUE_DRAWS))
        record[slug] = {'page': page, 'calls': calls}
        case.equal(f'{slug} 阻止指定修改器执行', (calls['reward']['trials'] > 0, calls['empty']['trials'] > 0),
                   expected_trials)
        case.equal(f'{slug} 保留原表参考读数', page['items'][APPLE]['kind'], 'Baseline')
        case.equal(f'{slug} 没有试抽候选', len(get_rows(page, APPLE)), 1)


def verify_guarded_conditions(case, record):
    initial = full_page(case, GUARDED, search='guarded_trials')
    button = case.client.evaluate(expression('label', MOD_BUTTON))
    case.click({'name': button})
    reading = toggle_source(case, OPAQUE, GUARDED, lambda page: page['input'] != initial['input'])
    record['guarded'] = reading
    for item, value in (('minecraft:carrot', 1.0), ('minecraft:beetroot', 0.0)):
        case.equal(f'确定性第三方条件 {item}', reading['items'][item], {'kind': 'Estimated', 'range': [value, value]})
    random = reading['items']['minecraft:coal']
    case.equal('四分之一触发率在经验估算容差内',
               random['kind'] == 'Estimated' and all(0.15 <= endpoint <= 0.35 for endpoint in random['range']), True)
    for item in ('minecraft:iron_ingot', 'minecraft:gold_ingot'):
        case.equal(f'隐式上下文读取保持未知 {item}', reading['items'][item]['kind'], 'Unknown')
    for parameter in ('this_entity', 'origin'):
        log_evidence(case, '条件上下文读缺参', 'Loot condition trial unavailable:',
                     'type=usb_loot_probe:guarded_trial', 'reason=unbound_parameter:', parameter)
    case.action('client', 'Probe.closeScreen()')


def verify_probing(case, record):
    server = case.server
    counts = lambda: server.evaluate(expression('lootOpaqueCalls', OPAQUE_DRAWS))
    case.equal('开服、登录和首次开箱后的预热均未试抽', [row['trials'] for row in counts().values()], [0] * 4)
    case.action('server', 'Probe.lootWatchOpaqueChunks(true)')
    try:
        page = full_page(case)
        calls = counts()
    finally:
        record['loadedDuringProbe'] = case.action('server', 'Probe.lootWatchOpaqueChunks(false)')
    record.update(natural=page, naturalCalls=calls)
    case.equal('自然场景的群系定向未加载新区块', record['loadedDuringProbe'], [])
    case.equal('超平坦世界自然场景轮询沙滩和沙漠', calls['reward']['biomes'], ['minecraft:beach', 'minecraft:desert'])
    case.equal('原点恒定且每步持有隔离假人和未污染的输入', (len(calls['reward']['origins']), calls['reward']['unsafe']), (1, 0))
    case.equal('空操作早停、异常熔断、持续阻塞熔断',
               (0 < calls['empty']['trials'] < calls['reward']['trials'], calls['error']['trials'], calls['slow']['trials']),
               (True, 1, 4))
    case.equal('首次慢调用礼让后跨 tick 继续试抽',
               calls['reward']['trials'] > 128 and calls['reward']['ticks'] > 1, True)
    case.equal('浏览期间未以真实在线玩家调用修改器',
               [row['realDraws'] for row in calls.values()], [1] * 4)
    log_evidence(case, '空操作早停诊断', 'probe stopped after empty draws:', 'modifier=' + OPAQUE + ':empty')
    for mode, reason in (('error', 'exception'), ('slow', 'sustained_blocking')):
        log_evidence(case, '修改器熔断诊断', 'probe fused:', 'modifier=' + OPAQUE + ':' + mode, 'reason=' + reason)
    case.equal('定向退出后实地仍是平原', server.evaluate('Probe.lootUiWorldEnvironment()')['biome'], 'minecraft:plains')
    plain, similar = apple_signatures(page)
    case.equal('同名原表条目维持精确参考', get_rows(page, APPLE)[plain]['range'], [0.75, 0.75])
    case.equal('同名沙滩产物有独立抽样值', get_rows(page, APPLE)[similar]['range'], [0.5, 0.5])
    case.equal('六件黑箱产物按同次抽取的并集计算来源分组', page['groups'][OPAQUE]['range'], [1, 1])
    case.equal('参考读数与近似星标保留在实际网格',
               {row['renderedProbability'] for row in case.client.evaluate('Probe.lootVisibleGrid()')['slots']}
               >= {'75%*', '≈25%*'}, True)
    progress = server.evaluate(expression('journal', BURIAL))['items']
    case.equal('试抽后原表苹果已获得，独立的类似物品保持锁定',
               (progress[plain]['count'], similar in progress), (1, False))
    visible = case.client.evaluate('Probe.lootVisibleGrid()')['slots']
    group = next(row for row in visible if row['key'].startswith('group:') and OPAQUE in row['key'])
    case.equal('来源组内尚无真实获得时整组遮罩', (group['unlocked'], group['renderedProbability']), (False, None))
    case.screenshot('fixture-natural-sandbox')

    case.action('client', 'Probe.closeScreen()')
    x, y, z = ARENA_POSITION
    move_player(case, (x + 1, y, z), ARENA_ROTATION)
    case.action('server', 'Probe.lootWatchOpaqueChunks(true)')
    try:
        moved = full_page(case)
        moved_calls = counts()
    finally:
        record['loadedDuringReuse'] = case.action('server', 'Probe.lootWatchOpaqueChunks(false)')
    case.equal('同维度移动后复用原试抽证据与调用次数',
               (moved['environment'], get_rows(moved, APPLE), moved_calls),
               ('NATURAL', get_rows(page, APPLE), calls))
    case.equal('移动后再次查阅仍未触发区块加载', record['loadedDuringReuse'], [])

    build_scene(case, 'fillbiome -8 92 -8 7 108 7 minecraft:desert')
    synced = sync_concrete(case, BURIAL)
    diamond = next(iter(get_rows(synced, 'minecraft:diamond').values()))
    case.equal('同步场景保留 /fillbiome 所写群系，四件类似物品平铺',
               (synced['environment'], diamond['range'], OPAQUE in synced['groups'], similar in get_rows(synced, APPLE)),
               ('CONCRETE', [1, 1], False, False))
    record['syncedDesert'] = synced
    case.click('journal/tab/archaeology')
    button = case.client.evaluate(expression('label', MOD_BUTTON))
    case.click({'name': button})
    restored = toggle_source(case, OPAQUE, BURIAL, lambda result: result['items'][APPLE]['kind'] == 'Exact')
    case.equal('排除黑箱来源后恢复普通读数', restored['items'][APPLE], {'kind': 'Exact', 'range': [0.75, 0.75]})
    case.equal('估算注入保留普通估算值', restored['items'][MARKER_ITEM], {'kind': 'Estimated', 'range': [0.25, 0.25]})
    record['sourceOff'] = restored
    case.action('client', expression('observationResetControls', BURIAL))
    return plain, similar


def apple_signatures(page):
    rows = get_rows(page, APPLE)
    plain = next(key for key in rows if key.startswith('usb_sig|PLAIN|'))
    similar = next(key for key in rows if key.startswith('usb_sig|SIMILAR_INJECTION|'))
    return plain, similar


def verify_observation(case, pack, record, seed, plain, similar):
    # 已由黑名单排除试抽，后续只有实际开箱能扩充已发布证据。
    build_scene(case, 'fillbiome -8 92 -8 7 108 7 minecraft:beach')
    record['beachChest'] = open_chest(case, BURIAL, seed=seed, capture='fixture-real-beach')
    progress = case.expect('同名物品真实收取后分别累计',
                           lambda: case.server.evaluate(expression('journal', BURIAL)),
                           lambda value: value['items'].get(similar, {}).get('count') == 2,
                           expected={plain: 2, similar: 2})
    case.equal('真实开箱各增加一件原表苹果、两件黑箱苹果',
               [progress['items'][key]['count'] for key in (plain, similar)], [2, 2])
    natural = full_page(case)
    sample = get_rows(natural, APPLE)[similar]
    case.equal('自然场景两次开奖即可显示 1/2 的实机证据', (natural['environment'], sample),
               ('NATURAL', {'kind': 'Sampled', 'range': [0.5, 0.5], 'hits': 1, 'draws': 2}))
    concrete = sync_concrete(case, BURIAL)
    case.equal('同步具体位置复用相同实机样本', (concrete['environment'], get_rows(concrete, APPLE)[similar]),
               ('CONCRETE', sample))
    case.click('journal/tab/archaeology')
    tooltip = case.client.evaluate(expression('lootCellTooltip', 'item:' + similar))
    case.equal('实机类似物品 Tooltip 保留样本分母',
               any('1/2' in chip['text'] for row in tooltip['renderedRows'] for chip in row.get('chips', [])), True)
    case.screenshot('fixture-observed-same-item')
    record.update(observedNatural=natural, observedConcrete=concrete, observedTooltip=tooltip, progress=progress)

    case.action('client', expression('observationResetControls', BURIAL))
    case.restart_server()
    install_observers(case)
    install_client_observers(case)
    case.server.install((SOURCE / 'observe.js').read_text(encoding='utf-8'))
    restored = full_page(case)
    case.equal('同存档重启恢复两次开奖的实机读数', get_rows(restored, APPLE)[similar], sample)
    record['restored'] = restored
    log_evidence(case, '独立实机索引恢复日志', 'Runtime loot observations restored:')
    save = case.runtime.directory / 'server/world/data/unsuspiciousblock/loot_runtime_observations.dat'
    case.equal('实机证据写入独立存档文件', save.is_file(), True)
    path = opaque_file(pack, 'reward')
    write_json(path, json.loads(path.read_text(encoding='utf-8')) | {'amount': 3})
    previous = reload_world(case)
    invalidated = full_page(case, after=previous)
    log_evidence(case, '规则指纹失效日志', 'Runtime loot observation invalidated:', 'table=' + BURIAL)
    case.equal('规则参数变化按指纹清除旧实机读数',
               get_rows(invalidated, APPLE).get(similar, {}).get('kind') != 'Sampled', True)
    record['invalidated'] = invalidated


def player_progress(case, table):
    return case.client.evaluate(expression('journal', table))


def journal_command(case, subcommand):
    case.action('client', expression('lootJournalCommand', subcommand))


def wait_reveal(case, table, *, unlocked, all_items, empty=False):
    return case.expect(f'{table} 实际收到表进度',
                       lambda: player_progress(case, table),
                       lambda state: (state['unlocked'], state['allItemsUnlocked']) == (unlocked, all_items)
                       and (not empty or not state['items']),
                       expected={'unlocked': unlocked, 'allItemsUnlocked': all_items, 'empty': empty})


def receive_command_message(case, key, *args):
    expected = case.client.evaluate(expression('lootCommandMessage', 'command.unsuspiciousblock.usb.journal.' + key, list(args)))
    return case.expect('管理员收到实际命令回执', lambda: case.client.evaluate('Probe.lootChatMessages()'),
                       lambda messages: expected in messages, expected=expected)


def find_grid_cell(case, predicate):
    grid = lambda: case.client.evaluate('Probe.lootVisibleGrid()')
    state = wait_for(grid, lambda row: row and row['slots'])
    for direction, pages in ((1, state['page']), (-1, state['pageCount'])):
        for _ in range(int(pages)):
            if direction < 0:
                cell = next((slot for slot in state['slots'] if predicate(slot)), None)
                if cell is not None:
                    return cell
                if state['page'] + 1 == state['pageCount']:
                    break
            next_page = state['page'] - direction
            case.action('client', expression('lootUiTurnGridPage', direction))
            state = wait_for(grid, lambda row: row and row['page'] == next_page)
    raise AssertionError(f'活动网格中没有目标格位，最后一页为 {state}')


def assert_grid_reveal(case, key, unlocked):
    cell = find_grid_cell(case, lambda slot: slot['key'] == key)
    case.equal('实际格位的可见性和概率遮罩', (cell['unlocked'], cell['renderedProbability'] is not None),
               (unlocked, unlocked))
    return cell


def check_search(case, table, item, name, *, expected):
    case.equal('快捷反查按真实进度判定', case.client.evaluate(expression('lootHasItemSearchResult', item)), expected)
    for term in (item, name):
        case.click('journal/search')
        case.action('client', expression('replaceText', '$' + term))
        layout = case.stable_layout()
        case.equal(f'左页物品搜索 {term} 命中目标表',
                   any(node['key'] == f'table/{table}' and node['visible'] for node in layout['nodes']), expected)


def verify_discovery_toast(case, item, name):
    expected = {'name': name, 'icon': item}
    return case.expect('真实取得的黑箱物品进入客户端物品通知',
                       lambda: case.client.evaluate('Probe.lootItemUnlockToasts()'),
                       lambda entries: expected in entries, expected=expected, timeout=12)


def verify_intro(case, signature, name, count):
    case.click('journal/tab/intro')
    expected = {'signature': signature, 'name': name, 'count': count}
    case.expect('活动介绍页展示来源签名、名称与实际获得数',
                lambda: case.client.evaluate('Probe.lootIntroItems()'),
                lambda entries: entries is not None and expected in entries, expected=expected)


def verify_unlock_closure(case, record, seed):
    previous = configure(case, blackbox_probing_enabled=True, blackbox_probing_blacklist=[])
    build_scene(case, 'op UsbProbe', 'fillbiome -8 92 -8 7 108 7 minecraft:plains')
    wait_for(lambda: case.client.evaluate('Probe.client().player.hasPermissions(2)'), bool)
    journal_command(case, 'reset')
    for table in (BURIAL, GUARDED):
        wait_reveal(case, table, unlocked=False, all_items=False, empty=True)
    journal_command(case, 'unlock tables ' + GUARDED)
    wait_reveal(case, GUARDED, unlocked=True, all_items=False, empty=True)
    journal_command(case, 'unlock tables')
    for table in (BURIAL, GUARDED):
        wait_reveal(case, table, unlocked=True, all_items=False, empty=True)
    case.action('client', 'Probe.dismissNotifications()')
    journal_command(case, 'unlock items')
    for table in (BURIAL, GUARDED):
        wait_reveal(case, table, unlocked=True, all_items=True, empty=True)
    receive_command_message(case, 'unlock.items.all.success')
    counts = lambda: case.server.evaluate(expression('lootOpaqueCalls', OPAQUE_DRAWS))
    case.equal('管理命令与后台预热未触发试抽', [row['trials'] for row in counts().values()], [0] * 4)
    page = full_page(case, after=previous)
    group = find_grid_cell(case, lambda cell: cell['key'].startswith('group:') and OPAQUE in cell['key'])
    assert_grid_reveal(case, group['key'], True)
    source = case.client.evaluate(expression('lootSourceName', OPAQUE))
    case.click({'name': source})
    emerald = next(row for row in page['variants'] if row['item'] == EMERALD)
    emerald_key = 'item:' + emerald['signature']
    assert_grid_reveal(case, emerald_key, True)
    verify_intro(case, emerald['signature'], emerald['name'], 0)
    case.screenshot('fixture-admin-before-probe')
    case.equal('管理揭示没有逐物 Toast', case.client.evaluate('Probe.lootItemUnlockToasts()'), [])

    journal_command(case, 'reset ' + BURIAL)
    wait_reveal(case, BURIAL, unlocked=False, all_items=False, empty=True)
    wait_reveal(case, GUARDED, unlocked=True, all_items=True, empty=True)
    journal_command(case, 'unlock tables ' + BURIAL)
    wait_reveal(case, BURIAL, unlocked=True, all_items=False, empty=True)
    full_page(case)
    assert_grid_reveal(case, group['key'], False)

    build_scene(case, 'fillbiome -8 92 -8 7 108 7 minecraft:desert')
    flat = sync_concrete(case, BURIAL)
    case.click('journal/tab/archaeology')
    diamond = next(row for row in flat['variants'] if row['item'] == 'minecraft:diamond')
    diamond_key = 'item:' + diamond['signature']
    assert_grid_reveal(case, diamond_key, False)
    journal_command(case, 'unlock items ' + BURIAL)
    wait_reveal(case, BURIAL, unlocked=True, all_items=True, empty=True)
    receive_command_message(case, 'unlock.items.success', BURIAL)
    assert_grid_reveal(case, diamond_key, True)
    verify_intro(case, diamond['signature'], diamond['name'], 0)
    case.screenshot('fixture-admin-after-probe')
    case.equal('单表管理揭示不触发逐物 Toast', case.client.evaluate('Probe.lootItemUnlockToasts()'), [])
    case.action('client', expression('observationResetControls', BURIAL))

    journal_command(case, 'reset')
    for table in (BURIAL, GUARDED):
        wait_reveal(case, table, unlocked=False, all_items=False, empty=True)
    # 从平原普通开箱取得原表物品，海滩类似物品仍是未发现候选。
    build_scene(case, 'fillbiome -8 92 -8 7 108 7 minecraft:plains')
    open_chest(case, BURIAL, seed=seed, capture=None)
    full_page(case)
    assert_grid_reveal(case, group['key'], False)
    check_search(case, BURIAL, EMERALD, emerald['name'], expected=False)
    case.action('client', 'Probe.dismissNotifications()')
    build_scene(case, 'fillbiome -8 92 -8 7 108 7 minecraft:beach')
    record['closureChest'] = open_chest(case, BURIAL, seed=seed, capture=None)
    record['closureToast'] = verify_discovery_toast(case, EMERALD, emerald['name'])
    open_table(case, GUARDED, search='guarded_trials')
    check_search(case, BURIAL, EMERALD, emerald['name'], expected=True)

    previous = configure(case, blackbox_probing_enabled=False)
    full_page(case, after=previous)
    button = case.client.evaluate(expression('label', MOD_BUTTON))
    case.click({'name': button})
    toggle_source(case, OPAQUE, BURIAL, lambda result: all(row['signature'] != emerald['signature']
                                                         for row in result['variants']))
    verify_intro(case, emerald['signature'], emerald['name'], 1)
    case.screenshot('fixture-collected-without-probe')


def verify_nbt(case, record):
    legacy = ('{data_version:2,tables:{"' + BURIAL
              + '":{unlocked:1b,items:{"minecraft:apple":{unlocked:1b,count:2}}}}}')
    current = '{data_version:3,tables:{"' + BURIAL + '":{unlocked:1b,all_items_unlocked:1b,items:{}}}}'
    read = lambda tag: case.server.evaluate(expression('lootProgressNbt', tag, BURIAL))
    old, new, future = read(legacy), read(current), read(current.replace('data_version:3', 'data_version:4', 1))
    record['unlockNbt'] = {'v2': old, 'v3': new, 'v4': future}
    case.equal('v2 升到 v3 保留实际签名和计数',
               (old['version'], old['roundTrip'], old['progress']['allItemsUnlocked'],
                [item['count'] for item in old['progress']['items'].values()]), (3, True, False, [2]))
    case.equal('v3 无损往返且表级揭示没有零计数物品',
               (new['version'], new['roundTrip'], new['progress']['allItemsUnlocked'], new['progress']['items']),
               (3, True, True, {}))
    case.equal('未来版本拒绝并保留输入', (future['rejected'], future['inputUnchanged']), (True, True))


def run(case, pack, record):
    install_observers(case)
    install_client_observers(case)
    case.server.install((ROOT / 'tools/probes/scripts/loot_ui_inspect.js').read_text(encoding='utf-8'))
    case.own_scene()
    build_scene(case, 'gamerule doMobSpawning false', 'weather clear',
                'item replace entity UsbProbe hotbar.1 with unsuspiciousblock:archaeology_journal')
    def initial_contents(seed):
        return set(case.server.evaluate(expression('lootInjectionDraw', BURIAL, seed)))

    seed = next(seed for seed in range(1, 65) if {APPLE + ':1', MARKER_ITEM + ':1'} <= initial_contents(seed))
    record['plainChest'] = open_chest(case, BURIAL, seed=seed, capture=None)
    plain, similar = verify_probing(case, record)
    open_chest(case, GUARDED, capture=None)
    verify_guarded_conditions(case, record)
    config_cycle(case, record)
    verify_observation(case, pack, record, seed, plain, similar)
    verify_nbt(case, record)
    verify_unlock_closure(case, record, seed)
