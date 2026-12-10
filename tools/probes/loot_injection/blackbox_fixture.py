"""核对受控条件、按需试抽和真实开箱观测的同一份夹具。"""
import json

from loot_injection.observation import install_observers, open_chest, open_table, read_selected, selected_entry
from loot_injection.observation_fixture import BURIAL, GUARDED, MARKER_ITEM, OPAQUE, OPAQUE_DRAWS, opaque_file
from loot_injection.observation_relics import sync_actor
from loot_injection.run import ROOT, SOURCE, expression
from probelib.cases import catalog_generation
from probelib.runtime import write_json
from probelib.scenes import build_scene
from probelib.verdicts import wait_for


APPLE = 'minecraft:apple'
SETTINGS = 'server/world/serverconfig/unsuspiciousblock-loot-tracking.json'
MOD_BUTTON = 'screen.unsuspiciousblock.archaeology_journal.simulation.modifiers.affected_button'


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
