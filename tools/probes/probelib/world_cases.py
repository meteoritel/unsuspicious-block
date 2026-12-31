"""淘洗的真实交互场景。"""
from .definition import LaunchNeeds, ScriptModule, WITH_CLIENT, probe
from .fixtures import PANNING_GENERATION, PANNING_SETTLEMENT, fixture_files
from .journal_scenes import new_log
from .scenes import ARENA_POSITION, ARENA_ROTATION, build_scene, load_area, move_player, require_blocks, stage_arena
from .verdicts import Check, wait_for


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
    entry = new_log(case, before, settled)
    case.check(PANNING_LOOT, entry['actual'], {'usb_sig|PLAIN|minecraft:gold_nugget|': 2}, observation=entry)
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
