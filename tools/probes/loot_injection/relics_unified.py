"""在同一真实双端会话采集 Relics 箱子、场景交互、拒收回包和性能。"""

import argparse
from collections import Counter
from pathlib import Path
from random import Random
import shutil
import traceback

from loot_injection.run import SOURCE, add_session_arguments, expression, session
from probelib.autojs import ProbeError
from probelib.cases import Case, catalog_generation
from probelib.loot_ui_cases import (
    _active_control, _invocation, _label, _natural_presets, _open_and_take_chest, _open_journal_screen,
    _select_table_via_ui, _settle, _snapshot,
)
from probelib.report import render_subcommand
from probelib.runtime import LaunchNeeds, WITH_CLIENT, write_json
from probelib.scenes import build_scene, load_area, move_player, require_blocks
from probelib.spark import save_profile_evidence, start_profile
from probelib.verdicts import wait_for


CARTOGRAPHER = 'minecraft:chests/village/village_cartographer'
STRUCTURES = tuple('minecraft:chests/' + name for name in (
    'ancient_city', 'buried_treasure', 'end_city_treasure', 'nether_bridge',
    'bastion_treasure', 'simple_dungeon', 'ruined_portal',
))
TABLES = (CARTOGRAPHER, *STRUCTURES)
REPRESENTATIVE_SCREENSHOTS = {'buried_treasure', 'end_city_treasure', 'nether_bridge', 'simple_dungeon'}
PLAYER_GATE = 'screen.unsuspiciousblock.archaeology_journal.condition.mod_requires_player'
SAMPLE_SIZE = 256


def _open_table(case, table):
    _select_table_via_ui(case, table)
    case.click('journal/tab/scenario')
    return _invocation(case, table, kind='ENTRY', root=table)


def _named_control(case, names):
    return _active_control(case.stable_layout(), names)


def _row(case, label, action, *, mod=None):
    point = case.action('client', expression('relicsRevealRow', label, mod))
    if action == 'click':
        point['pointer'] = case.action('client', expression('relicsPointClick', point))
    else:
        point['tooltip'] = case.action('client', expression('lootUiMeasureTooltipAt', point['x'], point['y']))
    return point


def _measure(case, table=CARTOGRAPHER):
    state = _settle(case, table)
    if state['status'] == 'uncomputed':
        case.click({'name': _label(case, 'calculate'), 'kind': 'CONTROL'})
        state = wait_for(lambda: _snapshot(case, table), lambda snap: snap['measurementStatus'] is not None, timeout=90)
    return {'scenario': state, 'measurement': case.client.evaluate('Probe.relicsObserveScenario()')}


def _group(snapshot, axis):
    return next(group for group in snapshot['activeGroups'] if group['axis'] == axis)


def _option(group, member):
    return next(option for option in group['options'] if member == option['representative'] or member in option['members'])


def _selected(snapshot, axis):
    return next(option for option in _group(snapshot, axis)['options'] if option['selected'])


def _has_conflict(state):
    return 'NO_REACHABLE_ENVIRONMENT' in str(state)


def _open_chests(case, result):
    _ = case.client
    case.own_scene()
    load_area(case, -5, -5, 15, 5)
    build_scene(case, 'function usb_loot_probe:relics_unified/setup')
    positions = [(2 * index, 100, 1) for index in range(len(TABLES))]
    require_blocks(case, *((pos, 'minecraft:chest') for pos in (*positions, (0, 100, 4))))
    opened = result['chests'] = {}
    for table, pos in zip(TABLES, positions):
        build_scene(case, 'clear UsbProbe')
        stacks, taken = _open_and_take_chest(
            case, pos, (pos[0] + .5, 100, -1.5),
            screenshot_name='cartographer-real-chest' if table == CARTOGRAPHER else None,
        )
        observation = opened[table] = {'position': pos, 'stacks': stacks, 'takenSlots': taken}
        for side, control in (('server', case.server), ('client', case.client)):
            observation[side] = wait_for(lambda: control.evaluate(expression('journal', table)),
                                         lambda row: row['unlocked'], timeout=25)


def _sample_chests(case, result):
    move_player(case, (.5, 100, 2.5))
    random = Random(20261208)
    seeds = [random.randrange(1, 2**48) for _ in range(SAMPLE_SIZE)]
    samples = result['nativeChestSamples'] = {}
    for table in (CARTOGRAPHER, *STRUCTURES[:2]):
        record = samples[table] = {'seeds': seeds, 'chest': [0, 100, 4], 'draws': []}
        for index in range(0, len(seeds), 16):
            record['draws'].extend(case.action('server', expression('relicsNativeChestBatch', table, seeds[index:index + 16])))
        record['hits'] = dict(Counter(item for draw in record['draws'] for item in {slot['id'] for slot in draw}))
        record['relicDraws'] = sum(any(slot['id'].startswith('relics:') for slot in draw) for draw in record['draws'])


def _spark_rebuild(case, result):
    runtime = case.runtime
    before = catalog_generation(case.server)
    profile = start_profile(runtime)
    try:
        command = case.commands('usb journal catalog rebuild')
        queue = wait_for(lambda: case.server.evaluate(expression('relicsQueueProgress', CARTOGRAPHER)),
                         lambda state: state['generation'] > before and not state['busy'], timeout=120)
        result['rebuild'] = {'before': before, 'after': queue['generation'], 'action': command, 'queue': queue}
    finally:
        runtime.require_live_processes()
        result['spark'] = save_profile_evidence(runtime, profile)


def _cartographer_start(case, result):
    move_player(case, (.5, 100, -1.5), (0, -25))
    _open_journal_screen(case)
    state = result['natural'] = _open_table(case, CARTOGRAPHER)
    result['naturalMeasurement'] = _measure(case)
    case.click('journal/tab/archaeology')
    natural_button = {'name': _label(case, 'environment.natural'), 'kind': 'CONTROL'}
    case.hover(natural_button)
    result['naturalTooltip'] = case.client.evaluate(expression('lootUiReadControlTooltip', natural_button))
    case.screenshot('cartographer-natural-tooltip')
    case.equal('制图师默认自然地点', state['environment'], 'NATURAL')

    case.click(natural_button)
    case.hover(natural_button)
    result['naturalOptionTooltip'] = case.client.evaluate(expression('lootUiReadControlTooltip', natural_button))
    case.screenshot('cartographer-natural-option-tooltip')
    hint = _label(case, 'environment.natural_hint')
    tooltip_text = ''.join(result['naturalOptionTooltip']['textLines'])
    case.equal('自然生成地选项显示适用范围',
               ''.join(hint.split()) in ''.join(tooltip_text.split()), True)
    case.click({'name': _label(case, 'environment.concrete'), 'kind': 'CONTROL'})
    result['overlay'] = case.stable_layout()
    case.screenshot('cartographer-concrete-overlay')
    plains = case.client.evaluate('Probe.label("biome.minecraft.plains")')
    expected = _label(case, 'groups.other_biomes').replace('%s', plains)
    result['overlayDefaultBiome'] = case.action('client', expression('relicsOverlayOptionTooltip', expected))
    apply = _named_control(case, {_label(case, 'params.apply'), _label(case, 'params.apply_calculate')})
    case.click({'name': apply['name'], 'kind': 'CONTROL'})
    case.click('journal/tab/scenario')
    result['concrete'] = _measure(case)
    case.click({'name': _label(case, 'frame.expand'), 'kind': 'CONTROL'})
    result['wideSidebar'] = case.stable_layout()
    case.screenshot('cartographer-concrete-sidebar')
    case.action('client', 'Probe.key(256,0)')


def _biome_interactions(case, result):
    state = _snapshot(case, CARTOGRAPHER)
    if state['environment'] != 'CONCRETE':
        _row(case, _label(case, 'environment.concrete'), 'click')
        state = _settle(case, CARTOGRAPHER)
    biomes = _group(state, 'BIOME')
    mountains = _option(biomes, 'minecraft:jagged_peaks')
    caves = _option(biomes, 'minecraft:dripstone_caves')
    water = _option(biomes, 'minecraft:ocean')
    other_label = _label(case, 'groups.other_biomes_short')
    other = next(option for option in biomes['options'] if option['label'].startswith(other_label))
    tooltips = result['biomeTooltips'] = {}
    for name, option in (('mountains', mountains), ('water', water), ('other', other)):
        tooltips[name] = _row(case, option['label'], 'hover')
        case.screenshot('cartographer-tooltip-' + name)

    for name, option in (('mountains', mountains), ('caves', caves)):
        result[name] = {'click': _row(case, option['label'], 'click')}
        result[name].update(_measure(case))
        case.screenshot('cartographer-' + name)
    actual = [_selected(result[name]['scenario'], 'BIOME')['id'] for name in ('mountains', 'caves')]
    case.equal('两次真实点击提交各自的互斥群系', actual, [mountains['id'], caves['id']])
    case.equal('群系切换无地点冲突', any(_has_conflict(result[key]) for key in ('mountains', 'caves')), False)


def _invalid_requests(case, result):
    state = _snapshot(case, CARTOGRAPHER)
    if state['environment'] != 'CONCRETE':
        _row(case, _label(case, 'environment.concrete'), 'click')
        state = _settle(case, CARTOGRAPHER)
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
        row = rows[name] = {'ticket': ticket, 'conditionsSent': conditions, 'before': _snapshot(case, CARTOGRAPHER)}
        case.action('client', expression('relicsSendConditions', CARTOGRAPHER, ticket, conditions))
        row['reply'] = wait_for(lambda: case.client.evaluate('Probe.relicsWire(false)'),
                                lambda reply: reply and reply['ticket'] == ticket, timeout=30)
        row['after'] = _snapshot(case, CARTOGRAPHER)
    case.equal('真实服务端拒绝非法选项组合', [row['reply']['reason'] for row in rows.values()], ['REJECTED_INPUT'] * 2)
    case.equal('拒绝后保留客户端选择', all(row['before']['input'] == row['after']['input'] for row in rows.values()), True)


def _dimensions(case, result):
    state = _snapshot(case, CARTOGRAPHER)
    if state['environment'] != 'CONCRETE':
        _row(case, _label(case, 'environment.concrete'), 'click')
        state = _settle(case, CARTOGRAPHER)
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
        row['afterBlockedClick'] = _snapshot(case, CARTOGRAPHER)
    case.equal('维度切换后选中可达群系并拦截禁用项', all(
        row['disabledBiome']['disabled'] and not row['selectedBiome']['disabled']
        and not row['blockedClick']['pointer']['release'] and row['tooltip']['tooltip']['hasTooltip']
        and row['scenario']['input'] == row['afterBlockedClick']['input'] and not _has_conflict(row)
        for row in changes.values()), True)


def _gates(case, result):
    state = _snapshot(case, CARTOGRAPHER)
    mod_name = state['controllableMods']['relics']
    result['modOff'] = {'click': _row(case, mod_name, 'click')}
    result['modOff'].update(_measure(case))
    case.screenshot('cartographer-relics-off')
    _row(case, mod_name, 'click')
    enabled = _settle(case, CARTOGRAPHER)

    gate_label = case.client.evaluate(expression('label', PLAYER_GATE))
    gate = result['playerOff'] = {'before': enabled, 'control': _row(case, gate_label, 'hover', mod=mod_name)}
    hint = case.client.evaluate(expression('label', PLAYER_GATE + '_hint'))
    tooltip_text = ''.join(gate['control']['tooltip']['textLines'])
    case.equal('玩家触发开关具有独立前提提示',
               ''.join(hint.split()) in ''.join(tooltip_text.split()), True)
    gate['click'] = case.action('client', expression('relicsPointClick', gate['control']))
    gate.update(_measure(case))
    gate['offControl'] = _row(case, gate_label, 'hover', mod=mod_name)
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
    _settle(case, CARTOGRAPHER)


def _structures(case, result):
    server_script = (SOURCE / 'observe.js').read_text(encoding='utf-8')
    case.server.install(server_script)
    result['serverNaturalPresets'] = _natural_presets(case, TABLES)
    rows = result['structures'] = {}
    for table in STRUCTURES:
        case.runtime.require_live_processes()
        name = table.rsplit('/', 1)[-1]
        row = rows[table] = {}
        try:
            row['initial'] = _open_table(case, table)
            row.update(_measure(case, table))
            row['server'] = case.server.evaluate(expression('lootInjection', table))
            if name in REPRESENTATIVE_SCREENSHOTS:
                case.screenshot(name + '-natural')
        except (AssertionError, ProbeError, StopIteration):
            case.runtime.require_live_processes()
            row['error'] = traceback.format_exc()
    case.equal('结构箱已采集', [table for table, row in rows.items() if 'error' in row], [])
    dungeon = rows['minecraft:chests/simple_dungeon']['scenario']
    case.equal('地牢仅展示主世界维度', dungeon['naturalLocation'],
               case.client.evaluate(expression('label', 'dimension.minecraft.overworld')))
    case.equal('结构箱场景无地点冲突', any(_has_conflict(row) for row in rows.values()), False)
    case.equal('结构箱双端默认环境一致', all(
        row['scenario']['environment'] == result['serverNaturalPresets'][table]['environment']
        for table, row in rows.items()), True)


def _sync_player(case, result):
    _open_table(case, CARTOGRAPHER)
    move_player(case, (.5, 100, -1.5))
    sync = {'name': _label(case, 'probe.button'), 'kind': 'CONTROL'}
    rows = result['playerProbe'] = {}
    for biome in ('plains', 'nether_wastes'):
        build_scene(case, f'fillbiome -3 96 -5 4 108 3 minecraft:{biome}')
        row = rows[biome] = {'position': case.server.evaluate('Probe.lootFrequencyPosition()')}
        before = case.client.evaluate('Probe.relicsWire(true)')
        case.click(sync)
        row['reply'] = wait_for(lambda: case.client.evaluate('Probe.relicsWire(true)'),
                                lambda reply: reply and (before is None or reply['ticket'] != before['ticket']))
        row['scenario'] = wait_for(lambda: _snapshot(case, CARTOGRAPHER),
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
    runtime = session(args, LaunchNeeds(WITH_CLIENT, language=args.language, normal_world=True, tracked_tables=TABLES),
                      'relics-unified', loot_profile='true')
    result = {'name': 'relics-unified', 'actions': [], 'assertions': [], 'screenshots': []}
    case = Case(runtime, result)
    exit_code = 0
    try:
        runtime.prepare(args.artifact, extra_mods=tuple(args.mod), offline=args.offline)
        shutil.copytree(SOURCE / 'relics-unified', runtime.directory / 'server/world/datapacks/relics-unified')
        runtime.start('server', wait_for_tick=True)
        script = (runtime.root / 'tools/probes/scripts/loot_ui_inspect.js').read_text(encoding='utf-8')
        script += (SOURCE / 'relics-unified.js').read_text(encoding='utf-8')
        case.client.install(script)
        case.server.install(script + (SOURCE / 'frequency.js').read_text(encoding='utf-8'))
        _open_chests(case, result)
        for name, section in (
            ('spark-rebuild', _spark_rebuild), ('native-chest-samples', _sample_chests),
            ('cartographer', _cartographer_start), ('biomes', _biome_interactions),
            ('rejections', _invalid_requests), ('dimensions', _dimensions), ('gates', _gates),
            ('structures', _structures), ('sync-player', _sync_player),
        ):
            runtime.require_live_processes()
            print(f'Relics {name}', flush=True)
            try:
                section(case, result)
            except (AssertionError, ProbeError, StopIteration) as error:
                runtime.require_live_processes()
                result.setdefault('sectionErrors', {})[name] = traceback.format_exc()
                print(f'Relics {name} 采集异常 {error}', flush=True)
                exit_code = 1
            write_json(runtime.directory / 'result.json', result)
    except (ProbeError, OSError, AssertionError, ValueError) as error:
        result['error'] = traceback.format_exc()
        print(f'Relics 会话失败 {error}', flush=True)
        exit_code = 2
    finally:
        if all(process.poll() is None for process in runtime.processes.values()):
            if case.cleanup():
                exit_code = 2
        result['runtimeCleanupErrors'] = runtime.close()
        if result['runtimeCleanupErrors']:
            exit_code = 2
        result['passed'] = exit_code == 0
        result['exitCode'] = exit_code
        write_json(runtime.directory / 'result.json', result)
        render_subcommand(
            runtime.directory,
            title='neoforge-relics-unified',
            exit_code=exit_code,
            primary_file='result.json',
            cases=[dict(
                name='relics-unified',
                surface='gui',
                status={0: 'pass', 1: 'fail'}.get(exit_code, 'error'),
                message=result.get('error') or '; '.join(result['runtimeCleanupErrors']),
                assertions=result.get('assertions', []),
                actions=result.get('actions', []),
                screenshots=result.get('screenshots', []),
                checks=[dict(id='relics-unified', basis='Relics 联合规则与场景交互验收',
                             source='result.json', passed=exit_code == 0)],
            )],
        )
    return exit_code
