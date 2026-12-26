"""猫族关系与淘洗的真实交互场景。"""
from .definition import LaunchNeeds, ScriptModule, WITH_CLIENT, probe
from .fixtures import ARENA, PANNING_GENERATION, PANNING_SETTLEMENT, fixture_files
from .journal_scenes import new_logs
from .scenes import ARENA_POSITION, ARENA_ROTATION, build_scene, load_area, move_player, require_blocks, stage_arena
from .verdicts import Check, wait_for


BOUND_CARRIER_OWNER = Check('bound-carrier-owner', '已登录玩家的 UUID', '标本箱内信物绑定所有者')


@probe(
    'cat-carried-binding', purpose='携带扫描的绑定与写回', order=16,
    required=(BOUND_CARRIER_OWNER,),
    needs=LaunchNeeds(WITH_CLIENT, modules=(ScriptModule('server', 'scripts/cat.js'),)),
)
def cat_carried_binding(case):
    case.client
    case.own_scene()
    case.defer('server', 'Probe.resetCat()')
    case.action('server', 'Probe.resetCat()')
    case.action('client', 'Probe.closeScreen()')
    before = case.action('server', 'Probe.prepareForeignToken()')
    foreign = wait_for(lambda: case.server.evaluate('Probe.bindingState()'), lambda value: value['tick'] >= before['tick'] + 4)
    case.equal('他人信物不成为本人信物', foreign['owned'], False)
    case.equal('他人信物不建立关系', foreign['relationship'], False)
    case.equal('他人绑定不覆盖', foreign['boxedOwner'], '00000000-0000-0000-0000-000000000003')
    with case.step(BOUND_CARRIER_OWNER):
        case.action('server', 'Probe.prepareBlankTokens()')
    bound = case.expect('信物绑定并建立关系', lambda: case.server.evaluate('Probe.bindingState()'), lambda value: value['owned'] and value['relationship'], expected='owned=true, relationship=true')
    case.check(BOUND_CARRIER_OWNER, bound['boxedOwner'], case.server.evaluate('Probe.ready().uuid'), observation=bound)
    case.equal('已有本人信物时额外空白保持空白', bound['extraBound'], False)


def entity_input_ready(case, target, item):
    case.action('client', 'Probe.closeScreen()')
    return wait_for(lambda: case.client.evaluate('Probe.entityInput()'),
                    lambda value: value['ready'] and value['target'] == target and value['item'] == item)


FEED_COOLDOWN = Check('feed-cooldown', '冷却内只累计首次喂食', '真实交互后的服务端羁绊')


@probe(
    'cat-player-journey', purpose='真实喂食、羁绊及同步', order=19,
    required=(FEED_COOLDOWN,),
    needs=LaunchNeeds(
        WITH_CLIENT, fixture_files(ARENA),
        modules=(ScriptModule('server', 'scripts/cat.js'),),
    ),
    suites=('core',),
)
def cat_player_journey(case):
    case.client
    case.action('client', 'Probe.closeScreen()')
    stage_arena(case)
    case.defer('server', 'Probe.cleanCatJourney()')
    baseline = case.action('server', 'Probe.prepareCatJourney()')
    move_player(case, ARENA_POSITION, ARENA_ROTATION)
    case.action('server', 'Probe.command("gamemode survival UsbProbe")')
    query = lambda: case.server.evaluate('Probe.catJourneyState()')
    case.equal('无信物重置基线', [baseline['bond'], baseline['lives'], baseline['relationship'], baseline['owned']], [0, 0, False, False])
    case.equal('猫归属于测试玩家', baseline['owner'], case.server.evaluate('Probe.ready().uuid'))
    case.expect('客户端重置同步', lambda: case.client.evaluate('Probe.catMirror()'),
                lambda value: value == dict(bond=0, lives=0, relationship=False), expected=dict(bond=0, lives=0, relationship=False))
    case.action('server', 'Probe.carryCatToken()')
    bound = case.expect('真实 tick 绑定并建立关系', query, lambda value: value['owned'] and value['relationship'],
                        expected='owned=true, relationship=true')
    case.equal('猫之手绑定本人', bound['tokenOwner'], bound['owner'])
    case.equal('绑定不增加羁绊', bound['bond'], 0)
    case.expect('关系自然同步', lambda: case.client.evaluate('Probe.catMirror()'),
                lambda value: value == dict(bond=0, lives=0, relationship=True), expected=dict(bond=0, lives=0, relationship=True))
    # 首轮喂食：验证消耗食物、治疗受伤猫、累加 5 点羁绊并同步客户端镜像。
    before_first = case.action('server', 'Probe.injureFeedCat()')
    entity_input_ready(case, before_first['target'], 'minecraft:cod')
    with case.step(FEED_COOLDOWN):
        dispatched = case.action('client', 'Probe.use()')
    first_fed = case.expect(
        '首次喂食消耗食物并治疗',
        query,
        lambda value: value['food'] == before_first['food'] - 1 and value['health'] > before_first['health'],
        expected={'food': before_first['food'] - 1, 'healthAbove': before_first['health']},
    )
    first_settled = case.expect('首次喂食结算羁绊', query, lambda value: value['bond'] == 5, expected='bond=5')
    case.equal('首次喂食处于同一冷却周期', first_settled['tick'] - bound['tick'] < 12000, True)
    case.expect('首次喂食客户端镜像', lambda: case.client.evaluate('Probe.catMirror()'),
                lambda value: value == dict(bond=5, lives=0, relationship=True),
                expected=dict(bond=5, lives=0, relationship=True))
    wait_for(lambda: case.client.evaluate('Probe.ready().tick'), lambda tick: tick >= dispatched['tick'] + 4)

    # 第二轮冷却内喂食：以真实食物消耗、治疗与后续 tick 推进为等待依据，验证冷却内不再累加羁绊。
    before_second = case.action('server', 'Probe.injureFeedCat()')
    entity_input_ready(case, before_second['target'], 'minecraft:cod')
    with case.step(FEED_COOLDOWN):
        case.action('client', 'Probe.use()')
    second_fed = case.expect(
        '冷却内再次喂食消耗食物并治疗',
        query,
        lambda value: value['food'] == before_second['food'] - 1 and value['health'] > before_second['health'],
        expected={'food': before_second['food'] - 1, 'healthAbove': before_second['health']},
    )
    case.equal('冷却内喂食处于同一冷却周期', second_fed['tick'] - first_fed['tick'] < 12000, True)
    # 观察足够服务端 tick，覆盖延迟到 tick 末的结算与客户端同步。
    final = wait_for(query, lambda value: value['tick'] >= second_fed['tick'] + 4)
    case.check(FEED_COOLDOWN, final['bond'], 5, observation=final)
    case.equal('冷却内喂食客户端镜像保持 5', case.client.evaluate('Probe.catMirror()'),
               dict(bond=5, lives=0, relationship=True))


PANNING_LOOT = Check('panning-loot', '固定河流夹具掉落两个金粒', '服务端结算日志')
PANNING_CLOCK = Check('panning-clock', '服务端接受的手、介质和时钟', '客户端淘洗快照')
PANNING_TARGET_LOCK = Check('panning-target-lock', '切换命中目标并保持两点和工具状态', '服务端会话与结算')
PANNING_TAP = Check('panning-tap', '短促右键触发起手后结束，不扣次数或耐久', '服务端会话与结算')
PANNING_LOOK_AWAY = Check('panning-look-away', '移开视线中断长按，不扣次数或耐久', '服务端会话与结算')
PANNING_UNSUPPORTED_VARIANT = Check('panning-unsupported-variant', '铜盘无法淘洗熔岩变体，状态保持不变', '服务端会话与结算')


@probe(
    'panning-settlement', purpose='长按淘洗及中断结算', order=17,
    required=(
        PANNING_LOOT,
        PANNING_CLOCK,
        PANNING_TARGET_LOCK,
        PANNING_TAP,
        PANNING_LOOK_AWAY,
        PANNING_UNSUPPORTED_VARIANT,
    ),
    needs=LaunchNeeds(
        WITH_CLIENT, fixture_files(PANNING_SETTLEMENT),
        own_world=True,
        own_world_reason='覆盖模组内置河流战利品表并验证首次发现日志',
        modules=(ScriptModule('both', 'scripts/panning.js'),),
    ),
    suites=('core',),
)
def panning_settlement(case):
    case.client
    stage_arena(case)
    case.defer('server', 'Probe.cleanPanning()')
    query = lambda: case.server.evaluate('Probe.panningState()')

    def prepare(variant):
        medium = 'water' if variant == 'water' else 'lava'
        build_scene(case, f'function usb_probe:arena/panning {{medium:"{medium}"}}')
        require_blocks(case, ((0, 100, 1), f'minecraft:{medium}'))
        state = case.action('server', f'Probe.preparePanning("{variant}")')
        move_player(case, ARENA_POSITION, ARENA_ROTATION)
        return state

    before = prepare('water')
    entity_input_ready(case, before['target'], 'unsuspiciousblock:copper_pan')
    wait_for(query, lambda value: value['targeted'])
    with case.step(PANNING_CLOCK, PANNING_LOOT):
        case.action('client', 'Probe.holdUse()')
    started = case.expect('normal input starts panning', query, lambda value: value['using'], expected='using=true')
    case.await_check(PANNING_CLOCK, lambda: case.client.evaluate('Probe.panningClientState()'),
                     dict(medium='WATER', hand='MAIN_HAND', duration=started['session']['duration'],
                          startedAt=started['session']['startedAt']))
    case.expect('panning completes', query, lambda value: value['remaining'] == before['remaining'] - 1,
                expected={'remaining': before['remaining'] - 1})
    case.action('client', 'Probe.releaseInput()')
    settled = query()
    case.equal('one durability consumed', settled['damage'], before['damage'] + 1)
    case.equal('physical gold delivered', settled['produced'], before['produced'] + 2)
    entries = new_logs(case, before, settled)
    case.check(PANNING_LOOT, entries[0]['actual'], {'usb_sig|PLAIN|minecraft:gold_nugget|': 2},
               observation=entries[0])
    expected_progress = {key: settled[key] for key in ('unlocked', 'claimed', 'items')}
    case.expect('panning progress mirror', lambda: case.client.evaluate('Probe.panningClientProgress()'),
                lambda value: value == expected_progress, expected=expected_progress)
    case.expect('panning log summary mirror', lambda: case.client.evaluate('Probe.panningClientLogCount()'),
                lambda value: value == len(settled['logs']), expected=len(settled['logs']))
    case.expect('completed session clears client animation', lambda: case.client.evaluate('Probe.panningClientState()'),
                lambda value: value is None, expected=None)

    prepare('water')
    build_scene(case, 'setblock 1 100 1 minecraft:water')
    require_blocks(case, ((1, 100, 1), 'minecraft:water'))
    before = case.action('server', 'Probe.prepareSecondPanningTarget()')
    entity_input_ready(case, before['target'], 'unsuspiciousblock:copper_pan')
    with case.step(PANNING_TARGET_LOCK):
        case.action('client', 'Probe.holdUse()')
        case.expect('first point starts', query, lambda value: value['using'], expected='using=true')
        case.action('server', 'Probe.aimPanningAtSecond()')
    switched = case.expect('aiming at the second live target interrupts', query,
                           lambda value: not value['using'] and value['targetingSecond'],
                           expected='using=false, targetingSecond=true')
    case.action('client', 'Probe.releaseInput()')
    case.check(PANNING_TARGET_LOCK, {key: switched[key] for key in ('remaining', 'secondRemaining', 'damage', 'logs')},
               {key: before[key] for key in ('remaining', 'secondRemaining', 'damage', 'logs')})

    before = prepare('water')
    entity_input_ready(case, before['target'], 'unsuspiciousblock:copper_pan')
    wait_for(query, lambda value: value['targeted'])
    with case.step(PANNING_TAP):
        case.action('client', 'Probe.holdUse()')
        started = case.expect('短按右键启动目标会话', query,
                              lambda value: value['using'] and value['session'] is not None
                              and value['session']['target'] == before['target'], expected=before['target'])
        case.action('client', 'Probe.releaseInput()')
    stopped = case.expect('松开右键停止淘洗', query, lambda value: not value['using'] and value['session'] is None,
                          expected='using=false, session=null')
    case.equal('松开时仍在结算时限内',
               int(stopped['gameTime']) - int(started['session']['startedAt']) < started['session']['duration'], True)
    tapped = wait_for(query, lambda value: int(value['gameTime']) >=
                      int(started['session']['startedAt']) + started['session']['duration'])
    keys = ('remaining', 'damage', 'produced', 'logs', 'using', 'session')
    case.check(PANNING_TAP, {key: tapped[key] for key in keys}, {key: before[key] for key in keys})

    before = prepare('water')
    entity_input_ready(case, before['target'], 'unsuspiciousblock:copper_pan')
    wait_for(query, lambda value: value['targeted'])
    with case.step(PANNING_LOOK_AWAY):
        case.action('client', 'Probe.holdUse()')
        case.expect('interruption starts from actual use', query, lambda value: value['using'], expected='using=true')
        case.action('server', 'Probe.command("tp UsbProbe 0.5 100 -1.5 180 0")')
    interrupted = case.expect('look away interrupts', query, lambda value: not value['using'] and not value['targeted'],
                              expected='using=false, targeted=false')
    case.action('client', 'Probe.releaseInput()')
    preserved_keys = ('remaining', 'damage', 'produced', 'logs', 'history')
    case.check(PANNING_LOOK_AWAY,
               {key: interrupted[key] for key in preserved_keys},
               {key: before[key] for key in preserved_keys})

    before = prepare('glimmer')
    entity_input_ready(case, before['target'], 'unsuspiciousblock:copper_pan')
    with case.step(PANNING_UNSUPPORTED_VARIANT):
        case.action('client', 'Probe.holdUse()')
    rejected = wait_for(query, lambda value: value['tick'] >= before['tick'] + before['duration'] + 4)
    case.action('client', 'Probe.releaseInput()')
    variant_keys = ('remaining', 'damage', 'produced', 'logs', 'history', 'using')
    case.check(PANNING_UNSUPPORTED_VARIANT,
               {key: rejected[key] for key in variant_keys},
               {key: before[key] for key in variant_keys})


PANNING_CHUNK_SEAM = Check('panning-chunk-seam', '接缝夹具的有效河流水面 X=15', '真实落点采样')
PANNING_SPECIAL_REWARD = Check('panning-special-reward', '冷却中只在最近未占用水面生成一次特殊点', '真实生成与维度账本')
PANNING_LEDGER_EXPIRY = Check('panning-ledger-expiry', '卸载登记项到期释放锚点并保留标记', '维度账本')


@probe(
    'panning-generation', purpose='跨区块采样和特殊淘洗点奖励', order=18,
    required=(PANNING_CHUNK_SEAM, PANNING_SPECIAL_REWARD, PANNING_LEDGER_EXPIRY),
    needs=LaunchNeeds(
        fixtures=fixture_files(PANNING_GENERATION),
        own_world=True,
        own_world_reason='修改世界维度淘洗账本并写入区块接缝结构',
        modules=(ScriptModule('server', 'scripts/panning.js'),),
    ),
)
def panning_generation(case):
    load_area(case, 0, 0, 31, 15)
    build_scene(case, 'function usb_probe:arena/panning_generation')
    require_blocks(case, ((15, 100, 3), 'minecraft:water'), ((16, 100, 12), 'minecraft:water'))
    with case.step(PANNING_CHUNK_SEAM, PANNING_SPECIAL_REWARD, PANNING_LEDGER_EXPIRY):
        result = case.action('server', 'Probe.panningGeneration()')
    case.check(PANNING_CHUNK_SEAM, result['edge'], 15)
    reward = {key: value for key, value in result.items() if key != 'edge'}
    case.check(PANNING_SPECIAL_REWARD, reward, dict(regenerated=True, nearest=True,
               specialRegistered=True, naturalUnchanged=True, cooldownActive=True, chained=False, zeroChance=False))
    case.await_check(PANNING_LEDGER_EXPIRY, lambda: case.server.evaluate('Probe.panningLedgerExpiry()'),
                     dict(occupied=False, marked=True))
