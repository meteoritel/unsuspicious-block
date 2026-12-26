"""在隔离双端会话聚焦验收 Relics 独有的互斥群系单选、非法请求拒收、跨维度约束、退场开关与异常群系同步回退。"""

from dataclasses import replace
import argparse
from pathlib import Path
import shutil
import traceback

from loot_injection.packages import SOURCE
from loot_injection.run import add_session_arguments, expression, session
from probelib.cases import Case
from probelib.definition import LaunchNeeds, ScriptModule, WITH_CLIENT
from probelib.execution import scenario_result
from probelib.loot_ui_scenes import (
    active_control, invocation, scenario_label, open_and_take_chest, open_journal_screen,
    select_table_via_ui, settle, scenario_snapshot,
)
from probelib.runtime import write_json
from probelib.scenes import build_scene, load_area, move_player, require_blocks
from probelib.verdicts import wait_for


CARTOGRAPHER = 'minecraft:chests/village/village_cartographer'
TABLES = (CARTOGRAPHER,)
PLAYER_GATE = 'screen.unsuspiciousblock.archaeology_journal.condition.mod_requires_player'
NEEDS = LaunchNeeds(
    WITH_CLIENT,
    normal_world=True, tracked_tables=TABLES,
    modules=(
        ScriptModule('server', 'scripts/loot_ui_inspect.js'),
        ScriptModule('server', 'loot_injection/relics-unified.js'),
        ScriptModule('server', 'loot_injection/frequency.js'),
        ScriptModule('client', 'scripts/loot_ui_inspect.js'),
        ScriptModule('client', 'loot_injection/relics-unified.js'),
    ),
)


def _open_table(case, table):
    select_table_via_ui(case, table)
    case.click('journal/tab/scenario')
    return invocation(case, table, kind='ENTRY', root=table)


def _named_control(case, names):
    return active_control(case.stable_layout(), names)


def _row(case, label, action, *, mod=None):
    point = case.action('client', expression('relicsRevealRow', label, mod))
    if action == 'click':
        point['pointer'] = case.action('client', expression('relicsPointClick', point))
    else:
        point['tooltip'] = case.action('client', expression('lootUiMeasureTooltipAt', point['x'], point['y']))
    return point


def _measure(case, table=CARTOGRAPHER):
    state = settle(case, table)
    if state['status'] == 'uncomputed':
        case.click({'name': scenario_label(case, 'calculate'), 'kind': 'CONTROL'})
        state = wait_for(lambda: scenario_snapshot(case, table), lambda snap: snap['measurementStatus'] is not None, timeout=90)
    return {'scenario': state, 'measurement': case.client.evaluate('Probe.relicsObserveScenario()')}


def _group(snapshot, axis):
    match = next((group for group in snapshot['activeGroups'] if group['axis'] == axis), None)
    if match is None:
        raise AssertionError(f'活动场景缺少 {axis} 选项组')
    return match


def _option(group, member):
    match = next((option for option in group['options']
                  if member == option['representative'] or member in option['members']), None)
    if match is None:
        raise AssertionError(f'选项组 {group["axis"]} 缺少成员 {member}')
    return match


def _selected(snapshot, axis):
    match = next((option for option in _group(snapshot, axis)['options'] if option['selected']), None)
    if match is None:
        raise AssertionError(f'选项组 {axis} 没有已选中项')
    return match


def _has_conflict(row):
    """结构化检查场景快照或测量结果是否包含不可达环境冲突，避免粗暴整串匹配。"""
    scenario = row.get('scenario') if isinstance(row, dict) else None
    measurement = row.get('measurement') if isinstance(row, dict) else None
    if isinstance(scenario, dict):
        if scenario.get('measurementStatus') == 'NO_REACHABLE_ENVIRONMENT':
            return True
        if any(cause.get('code') == 'NO_REACHABLE_ENVIRONMENT' or cause.get('kind') == 'NO_REACHABLE_ENVIRONMENT'
               for cause in scenario.get('causes', ()) if isinstance(cause, dict)):
            return True
    if isinstance(measurement, dict) and measurement.get('status') == 'NO_REACHABLE_ENVIRONMENT':
        return True
    return False


def _open_cartographer_chest(case, result):
    _ = case.client
    case.own_scene()
    load_area(case, -5, -5, 5, 5)
    build_scene(case, 'function usb_loot_probe:relics_unified/setup')
    require_blocks(case, ((0, 100, 1), 'minecraft:chest'))
    build_scene(case, 'clear UsbProbe')
    stacks, taken = open_and_take_chest(
        case, (0, 100, 1), (.5, 100, -1.5), screenshot_name='cartographer-real-chest',
    )
    observation = result['cartographerChest'] = {'position': [0, 100, 1], 'stacks': stacks, 'takenSlots': taken}
    for side, control in (('server', case.server), ('client', case.client)):
        observation[side] = wait_for(lambda: control.evaluate(expression('journal', CARTOGRAPHER)),
                                     lambda row: row['unlocked'], timeout=25)


def _cartographer_start(case, result):
    move_player(case, (.5, 100, -1.5), (0, -25))
    open_journal_screen(case)
    state = result['natural'] = _open_table(case, CARTOGRAPHER)
    result['naturalMeasurement'] = _measure(case)
    case.click('journal/tab/archaeology')
    natural_button = {'name': scenario_label(case, 'environment.natural'), 'kind': 'CONTROL'}
    case.hover(natural_button)
    case.screenshot('cartographer-natural-tooltip')
    case.equal('制图师默认自然地点', state['environment'], 'NATURAL')

    case.click(natural_button)
    case.hover(natural_button)
    result['naturalOptionTooltip'] = case.client.evaluate(expression('lootUiReadControlTooltip', natural_button))
    case.screenshot('cartographer-natural-option-tooltip')
    hint = scenario_label(case, 'environment.natural_hint')
    tooltip_text = ''.join(result['naturalOptionTooltip'].get('textLines', ()))
    case.equal('自然生成地选项显示适用范围',
               ''.join(hint.split()) in ''.join(tooltip_text.split()), True)
    case.click({'name': scenario_label(case, 'environment.concrete'), 'kind': 'CONTROL'})
    case.screenshot('cartographer-concrete-overlay')
    apply = _named_control(case, {scenario_label(case, 'params.apply'), scenario_label(case, 'params.apply_calculate')})
    case.click({'name': apply['name'], 'kind': 'CONTROL'})
    case.click('journal/tab/scenario')
    result['concrete'] = _measure(case)
    case.equal('切换具体环境后状态进入 CONCRETE', result['concrete']['scenario']['environment'], 'CONCRETE')


def _biome_interactions(case, result):
    state = scenario_snapshot(case, CARTOGRAPHER)
    if state['environment'] != 'CONCRETE':
        _row(case, scenario_label(case, 'environment.concrete'), 'click')
        state = settle(case, CARTOGRAPHER)
    biomes = _group(state, 'BIOME')
    mountains = _option(biomes, 'minecraft:jagged_peaks')
    caves = _option(biomes, 'minecraft:dripstone_caves')
    for name, option in (('mountains', mountains), ('caves', caves)):
        result[name] = {'click': _row(case, option['label'], 'click')}
        result[name].update(_measure(case))
        case.screenshot('cartographer-' + name)
    actual = [_selected(result[name]['scenario'], 'BIOME')['id'] for name in ('mountains', 'caves')]
    case.equal('两次真实点击提交各自的互斥群系', actual, [mountains['id'], caves['id']])
    case.equal('群系切换无地点冲突', any(_has_conflict(result[key]) for key in ('mountains', 'caves')), False)


def _invalid_requests(case, result):
    state = scenario_snapshot(case, CARTOGRAPHER)
    if state['environment'] != 'CONCRETE':
        _row(case, scenario_label(case, 'environment.concrete'), 'click')
        state = settle(case, CARTOGRAPHER)
    biomes, dimensions = (_group(state, axis) for axis in ('BIOME', 'DIMENSION'))
    location_ids = {option['id'] for group in (biomes, dimensions) for option in group['options']}
    remaining = [condition for condition in state['canonicalConditions'] if condition not in location_ids]
    mountains = _option(biomes, 'minecraft:jagged_peaks')
    caves = _option(biomes, 'minecraft:dripstone_caves')
    ocean = _option(biomes, 'minecraft:ocean')
    overworld = _option(dimensions, 'minecraft:overworld')
    nether = _option(dimensions, 'minecraft:the_nether')
    rows = result['rejections'] = {}
    for index, (name, options) in enumerate((
        ('two-biomes', [overworld, mountains, caves]), ('nether-ocean', [nether, ocean]),
    )):
        ticket = str(9_000_000 + index)
        conditions = remaining + [option['id'] for option in options]
        row = rows[name] = {'ticket': ticket, 'conditionsSent': conditions, 'before': scenario_snapshot(case, CARTOGRAPHER)}
        case.action('client', expression('relicsSendConditions', CARTOGRAPHER, ticket, conditions))
        row['reply'] = wait_for(lambda: case.client.evaluate('Probe.relicsWire(false)'),
                                lambda reply: reply and reply['ticket'] == ticket, timeout=30)
        row['after'] = scenario_snapshot(case, CARTOGRAPHER)
    case.equal('真实服务端拒绝非法选项组合', [row['reply']['reason'] for row in rows.values()], ['REJECTED_INPUT'] * 2)
    case.equal('拒绝后保留客户端选择', all(row['before']['input'] == row['after']['input'] for row in rows.values()), True)


def _dimensions(case, result):
    state = scenario_snapshot(case, CARTOGRAPHER)
    if state['environment'] != 'CONCRETE':
        _row(case, scenario_label(case, 'environment.concrete'), 'click')
        state = settle(case, CARTOGRAPHER)
    dimensions = _group(state, 'DIMENSION')
    changes = result['dimensions'] = {}
    for name in ('the_nether', 'the_end'):
        option = _option(dimensions, 'minecraft:' + name)
        row = changes[name] = {'click': _row(case, option['label'], 'click')}
        row.update(_measure(case))
        snapshot = row['scenario']
        row['selectedBiome'] = _selected(snapshot, 'BIOME')
        disabled = _option(_group(snapshot, 'BIOME'), 'minecraft:ocean')
        row['disabledBiome'] = disabled
        row['tooltip'] = _row(case, disabled['label'], 'hover')
        case.screenshot(f'cartographer-{name}-disabled-tooltip')
        row['blockedClick'] = _row(case, disabled['label'], 'click')
        row['afterBlockedClick'] = scenario_snapshot(case, CARTOGRAPHER)
    case.equal('维度切换后选中可达群系并拦截禁用项', all(
        row['disabledBiome']['disabled'] and not row['selectedBiome']['disabled']
        and not row['blockedClick']['pointer']['release'] and row['tooltip']['tooltip']['hasTooltip']
        and row['scenario']['input'] == row['afterBlockedClick']['input'] and not _has_conflict(row)
        for row in changes.values()), True)


def _gates(case, result):
    state = scenario_snapshot(case, CARTOGRAPHER)
    mod_name = state['controllableMods']['relics']
    result['modOff'] = {'click': _row(case, mod_name, 'click')}
    result['modOff'].update(_measure(case))
    case.screenshot('cartographer-relics-off')
    _row(case, mod_name, 'click')
    enabled = settle(case, CARTOGRAPHER)

    gate_label = case.client.evaluate(expression('label', PLAYER_GATE))
    gate = result['playerOff'] = {'before': enabled, 'control': _row(case, gate_label, 'hover', mod=mod_name)}
    hint = case.client.evaluate(expression('label', PLAYER_GATE + '_hint'))
    tooltip_text = ''.join(gate['control']['tooltip'].get('textLines', ()))
    case.equal('玩家触发开关具有独立前提提示',
               ''.join(hint.split()) in ''.join(tooltip_text.split()), True)
    gate['click'] = case.action('client', expression('relicsPointClick', gate['control']))
    gate.update(_measure(case))
    case.screenshot('cartographer-player-gate-off')
    case.equal('关闭 Relics 或玩家触发后地点组退场',
               [result[key]['scenario']['activeGroups'] for key in ('modOff', 'playerOff')], [[], []])
    case.equal('关闭玩家触发时保留 Relics 并移除地点组选项',
               (gate['scenario']['disabledMods'], any(
                   condition.startswith(('axis/biome/', 'axis/dimension/'))
                   for condition in gate['scenario']['canonicalConditions'])), (enabled['disabledMods'], False))

    def vanilla_items(row):
        return {key: value for key, value in row['measurement']['items'].items() if key.startswith('minecraft:')}

    case.equal('关闭玩家触发后原表掉落继续输出',
               (gate['measurement']['status'], bool(vanilla_items(gate)), vanilla_items(gate)),
               ('COMPLETE', True, vanilla_items(result['modOff'])))
    _row(case, gate_label, 'click', mod=mod_name)
    settle(case, CARTOGRAPHER)


def _sync_player(case, result):
    _open_table(case, CARTOGRAPHER)
    move_player(case, (.5, 100, -1.5))
    sync = {'name': scenario_label(case, 'probe.button'), 'kind': 'CONTROL'}
    rows = result['playerProbe'] = {}
    for biome in ('plains', 'nether_wastes'):
        build_scene(case, f'fillbiome -3 96 -5 4 108 3 minecraft:{biome}')
        row = rows[biome] = {'position': case.server.evaluate('Probe.lootFrequencyPosition()')}
        before = case.client.evaluate('Probe.relicsWire(true)')
        case.click(sync)
        row['reply'] = wait_for(lambda: case.client.evaluate('Probe.relicsWire(true)'),
                                lambda reply: reply and (before is None or reply['ticket'] != before['ticket']))
        row['scenario'] = wait_for(lambda: scenario_snapshot(case, CARTOGRAPHER),
                                   lambda snap: snap and not snap['assistPending'])
        case.screenshot('cartographer-sync-' + biome)
    fallback = rows['nether_wastes']
    case.equal('服务端读取的反常群系', fallback['position']['floor'], 'minecraft:nether_wastes')
    case.equal('主世界用可达群系回退', _selected(fallback['scenario'], 'BIOME')['disabled'], False)
    keys, notes = fallback['reply']['noteKeys'], fallback['reply']['notes']
    case.equal('群系回退提示已本地化',
               any(key.endswith('.probe_biome_fallback') and key != note for key, note in zip(keys, notes)), True)
    build_scene(case, 'fillbiome -3 96 -5 4 108 3 minecraft:plains')


def main(argv):
    parser = argparse.ArgumentParser(prog='run.py loot-injection relics-unified', description=__doc__)
    add_session_arguments(parser)
    parser.add_argument('--language', default='zh_cn')
    parser.add_argument('--mod', action='append', required=True, type=Path)
    args = parser.parse_args(argv)
    runtime = session(args, replace(NEEDS, language=args.language), 'relics-unified', loot_profile='true')
    result = {'name': 'relics-unified', 'actions': [], 'assertions': [], 'screenshots': []}
    case = Case(runtime, result)
    failure = None
    try:
        runtime.prepare(args.artifact, extra_mods=tuple(args.mod), offline=args.offline)
        shutil.copytree(SOURCE / 'relics-unified', runtime.directory / 'server/world/datapacks/relics-unified')
        runtime.start('server', wait_for_tick=True)
        _open_cartographer_chest(case, result)
        for name, section in (
            ('cartographer', _cartographer_start),
            ('biomes', _biome_interactions),
            ('rejections', _invalid_requests),
            ('dimensions', _dimensions),
            ('gates', _gates),
            ('sync-player', _sync_player),
        ):
            runtime.require_live_processes()
            print(f'Relics {name}', flush=True)
            section(case, result)
            write_json(runtime.directory / 'result.json', result)
        result['passed'] = True
    except Exception as error:
        failure = error
        result['failure'] = str(error)
        result['error'] = traceback.format_exc()
        case.diagnostic_screenshot()
        print(f'Relics 会话失败 {error}', flush=True)
    finally:
        if all(process.poll() is None for process in runtime.processes.values()):
            case.cleanup()
        result['runtimeCleanupErrors'] = runtime.close()
    result['artifactDir'] = str(runtime.directory)
    cleanup_errors = result.get('runtimeCleanupErrors', []) + result.get('cleanupErrors', [])
    execution = scenario_result('relics-unified', 'gui', result, runtime)
    return execution.finish(failure, cleanup_errors)
