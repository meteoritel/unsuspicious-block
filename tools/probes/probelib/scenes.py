"""加载布景区块，在移动玩家前验证落点，保留双端就绪证据。"""
import json
import math
from uuid import uuid4

from .autojs import ProbeError
from .verdicts import wait_for


OVERWORLD = 'minecraft:overworld'
ARENA_FIXTURES = (
    'data/usb_probe/function/arena/base.mcfunction',
    'data/usb_probe/function/arena/clear.mcfunction',
)
ARENA_POSITION = (0.5, 100, -1.5)
ARENA_ROTATION = (0, 22)


def load_area(case, x1, z1, x2, z2):
    chunks = [(x, z) for x in range(x1 // 16, x2 // 16 + 1)
              for z in range(z1 // 16, z2 // 16 + 1)]
    query = f'Probe.sceneChunks({json.dumps(chunks)})'
    added = [(int(row['x']), int(row['z'])) for row in case.server.evaluate(query) if not row['forced']]
    if added:
        case.defer('server', f'Probe.releaseSceneChunks({json.dumps(added)})')
        case.commands(*(f'execute in {OVERWORLD} run forceload add {x * 16} {z * 16}' for x, z in added))
    case.record['phase'] = 'scene-chunks'
    loaded = wait_for(lambda: case.server.evaluate(query),
                      lambda rows: all(row['forced'] and row['loaded'] for row in rows), timeout=90)
    case.record.setdefault('sceneChunks', []).append(loaded)


def build_scene(case, *commands):
    marker = 'USB_SCENE_' + uuid4().hex
    case.commands(*(f'execute in {OVERWORLD} run {command}' for command in commands), 'say ' + marker)
    case.record['phase'] = 'scene-build'
    case.runtime.console.wait(lambda line, _: line.endswith('[Server] ' + marker) or None,
                              timeout=60, description='完成场景命令队列')


def stage_arena(case):
    case.own_scene()
    load_area(case, -6, -6, 6, 6)
    case.defer('server', 'Probe.cleanArena()')
    build_scene(case, 'function usb_probe:arena/base')


def require_blocks(case, *blocks):
    case.record['phase'] = 'scene-blocks'
    positions = [pos for pos, _ in blocks]
    expected = [block for _, block in blocks]
    actual = case.server.evaluate(f'Probe.sceneBlocks({json.dumps(positions)})')
    case.record.setdefault('sceneBlocks', []).append(dict(positions=positions, actual=actual, expected=expected))
    if actual != expected:
        raise ProbeError(f'布景方块不符 {positions}，预期 {expected}，实际 {actual}')


def move_player(case, position, rotation=(0, 0)):
    case.own_scene()
    case.record['phase'] = 'scene-landing'
    landing = case.server.evaluate(f'Probe.sceneLanding({json.dumps(position)})')
    before = case.server.evaluate('Probe.scenePlayerState()')
    evidence = dict(target=position, rotation=rotation, landing=landing, before=before)
    case.record.setdefault('playerPositions', []).append(evidence)
    if not (landing['supported'] and landing['clear'] and before['alive']
            and before['health'] >= case.player_baseline['health']):
        raise ProbeError(f'落点或玩家未就绪 {evidence}')

    pose = ' '.join(f'{value:.6f}' for value in (*position, *rotation))
    case.action('server', f'Probe.command("execute in {OVERWORLD} run tp UsbProbe {pose}")')
    evidence['actionId'] = case.last_action
    case.record['phase'] = 'scene-player-server'
    first = None

    def at_target(state):
        return (state['dimension'] == OVERWORLD
                and all(abs(actual - expected) < .015 for actual, expected in zip(state['position'], position))
                and all(abs(math.remainder(actual - expected, 360)) < .1
                        for actual, expected in zip(state['rotation'], rotation)))

    def stable(state):
        nonlocal first
        evidence['server'] = state
        if not state['alive'] or state['health'] < before['health']:
            raise ProbeError(f'玩家在场景准备期间失去生命值 {evidence}')
        if not at_target(state) or not state['onGround']:
            first = None
            return False
        if first is None:
            first = state['tick']
        return state['tick'] > first

    server = wait_for(lambda: case.server.evaluate('Probe.scenePlayerState()'), stable, timeout=30)
    evidence['firstStableTick'] = first
    if 'client' in case.runtime.controls:
        case.record['phase'] = 'scene-player-client'

        def synced(state):
            evidence['client'] = state
            return (state is not None and not state['loading'] and at_target(state)
                    and abs(state['health'] - server['health']) < .01)

        wait_for(lambda: case.client.evaluate('Probe.clientSceneState()'), synced, timeout=30)
    return server


def stage_loot_ui_arena(case, position=ARENA_POSITION, rotation=ARENA_ROTATION):
    """Build the composite loot-UI debug arena via mcfunction and stabilize player pose."""
    case.own_scene()
    load_area(case, -8, -8, 11, 8)
    case.defer('server', 'Probe.command("fill -8 100 -8 11 106 8 minecraft:air")')
    case.defer('server', 'Probe.command("gamerule doDaylightCycle true")')
    case.defer('server', 'Probe.command("gamerule doWeatherCycle true")')
    case.defer('server', 'Probe.command("weather clear")')
    build_scene(case, 'function usb_probe:arena/loot_ui_matrix')
    require_blocks(
        case,
        ([0, 100, 1], 'minecraft:chest'),
        ([-1, 100, 1], 'minecraft:chest'),
        ([1, 100, 1], 'minecraft:suspicious_sand'),
        ([6, 100, 1], 'minecraft:sandstone'),
    )
    return move_player(case, position, rotation)

