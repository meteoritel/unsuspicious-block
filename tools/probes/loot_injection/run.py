"""核对 NeoForge 战利品规则、真实抽取和考古笔记概率。"""
import argparse
from importlib import import_module
import json
from pathlib import Path
import re
import shutil
import sys

from loot_injection.catalog_readback import BaselineLog, collect_pages, expression
from diagnostics.read_loot_probability_save import iter_buckets
from probelib.autojs import ProbeError
from probelib.cases import Case, catalog_generation
from probelib.environment import DEFAULT_CONFIG_PATH, add_session_arguments as register_session_arguments, open_session
from probelib.evidence import batch_item
from probelib.execution import ERROR, PASSED, SKIPPED, ExecutionResult, finalize_run, write_json
from probelib.processes import Cleanup
from probelib.scenes import ARENA_POSITION, ARENA_ROTATION, build_scene, load_area, move_player, require_blocks
from probelib.verdicts import wait_for
from probelib.workspace import resolve_run_directory
from loot_injection.scenarios import SCENARIOS, FixtureError, plan_worlds, render_plan


SOURCE = Path(__file__).resolve().parent
ROOT = SOURCE.parents[2]


def diff_contains(actual, expected, path='$'):
    """返回首个不匹配字段路径与预期/实测值，保持 contains 既有顺序与浮点容差语义。"""
    if isinstance(expected, dict):
        if not isinstance(actual, dict):
            return f'{path}: expected dict, actual={actual!r}'
        for key, value in expected.items():
            child_path = f'{path}.{key}'
            if key not in actual:
                return f'{child_path}: 缺少预期字段，expected={value!r}'
            mismatch = diff_contains(actual[key], value, child_path)
            if mismatch is not None:
                return mismatch
        return None
    if isinstance(expected, list):
        if not isinstance(actual, list):
            return f'{path}: expected list, actual={actual!r}'
        if len(actual) != len(expected):
            return f'{path}: 列表长度不符 expected={len(expected)} actual={len(actual)}'
        for index, (left, right) in enumerate(zip(actual, expected, strict=True)):
            mismatch = diff_contains(left, right, f'{path}[{index}]')
            if mismatch is not None:
                return mismatch
        return None
    if type(expected) is float:
        if isinstance(actual, (int, float)) and abs(actual - expected) < 1e-10:
            return None
        return f'{path}: expected={expected!r}, actual={actual!r}'
    if actual != expected:
        return f'{path}: expected={expected!r}, actual={actual!r}'
    return None


def contains(actual, expected):
    return diff_contains(actual, expected) is None


def validate_scenario_names(names):
    """统一校验重复具名场景，同时服务 --plan 与真实执行。"""
    if not names:
        return
    seen = set()
    duplicates = []
    for name in names:
        if name in seen and name not in duplicates:
            duplicates.append(name)
        seen.add(name)
    if duplicates:
        raise ProbeError(f'重复的场景名: {", ".join(duplicates)}')


def bind_order_expectations(control, expected):
    variants = expected.pop('orderedTables', {})
    ordered_draws = expected.pop('loaderOrderedDraws', {})
    ordered_rules = expected.pop('loaderOrderedRules', False)
    active = control.evaluate('Probe.lootInjectionActiveOrder()')
    positions = {rule: index for index, rule in enumerate(active)}

    def by_active_order(ids):
        missing = ids - positions.keys()
        if missing:
            raise AssertionError(f'Loader 未加载预期修改器: {sorted(missing)}')
        return sorted(ids, key=positions.__getitem__)

    if ordered_rules:
        for wanted in expected['tables'].values():
            if 'rules' not in wanted:
                continue
            rules = {rule['id']: rule for rule in wanted['rules']}
            wanted['rules'] = [rules[rule] for rule in by_active_order(rules.keys())]
    for table, contributions in ordered_draws.items():
        draws = expected['draws'][table]
        expected['draws'][table] = [*draws, *(item for rule in by_active_order(contributions.keys())
                                            for item in contributions[rule])]
    for table, orders in variants.items():
        ids = {rule['id'] for rule in orders[0]['rules']}
        ordered = by_active_order(ids)
        for outcome in orders:
            if ordered == [rule['id'] for rule in outcome['rules']]:
                expected['tables'][table].update(rules=outcome['rules'], items=outcome['items'])
                expected.setdefault('worldDraws', {})[table] = outcome['worldDraw']
                break
        else:
            raise FixtureError(f'{table} 的 Loader 顺序缺少夹具对照: {ordered}')
    return active


def observe(control, tables, stage=None, generation=None):
    observations = collect_pages(control, tables, stage if stage is not None else {}, generation=generation)
    for table, row in observations.items():
        sites = row['calls']
        identities = [(site['source'], site['position']) for site in sites]
        if len(identities) != len(set(identities)):
            raise AssertionError(f'{table} 的生效调用位点身份重复: {identities}')
        if any(not site['position'] or not site['target'] for site in sites):
            raise AssertionError(f'{table} 存在不完整的生效调用位点: {sites}')
    return observations


def draw_samples(control, specs, output):
    for table, spec in specs.items():
        counts = {}
        output[table] = counts
        for start in range(0, spec['draws'], 64):
            end = min(start + 64, spec['draws'])
            batch = control.evaluate(expression('lootInjectionDrawSamples', table, start, end, spec.get('tool')))
            for drops, count in batch.items():
                counts[drops] = counts.get(drops, 0) + count
        intervals = spec['counts']
        if counts.keys() != intervals.keys() or sum(counts.values()) != spec['draws'] or any(
                not low <= counts[drops] <= high for drops, (low, high) in intervals.items()):
            raise AssertionError(f'{table} 的原生抽取频数超出范围: {counts}')


def update_configuration(runtime, control, changes, baseline):
    root = (runtime.directory / 'server/config').resolve()
    results = []
    previous = max(row['generation'] for row in baseline.values())
    for change in changes:
        if 'fixtureTables' in change:
            control.evaluate(expression('lootInjectionSelectFixtureTables', change['modifier'], change['fixtureTables']))
        else:
            path = (root / change['file']).resolve(strict=True)
            if not path.is_relative_to(root):
                raise ProbeError(f'配置夹具须位于隔离目录: {path}')
            content = path.read_text(encoding='utf-8')
            updated = content.replace(change['find'], change['replace'])
            if updated == content:
                raise ProbeError(f'配置夹具未找到待替换文本: {path}')
            path.write_text(updated, encoding='utf-8')
        tables = change['expect']['tables']
        generation = wait_for(lambda: catalog_generation(control), lambda value: value > previous, timeout=75)
        control.evaluate(expression('lootInjectionUnlock', list(tables)))
        current = observe(control, tables, generation=generation)
        observed = {'tables': current}
        results.append(observed)
        if 'drawSamples' in change:
            observed['drawSamples'] = {}
            draw_samples(control, change['drawSamples'], observed['drawSamples'])
        previous = max(row['generation'] for row in current.values())
    return results


def rebuild_tables(runtime, control, command, tables, previous):
    with runtime.metrics.measure('catalog.' + ('reload' if command == 'reload' else 'rebuild')):
        runtime.console.command(command)
        generation = wait_for(lambda: catalog_generation(control), lambda value: value > previous, timeout=150)
        if command == 'reload':
            runtime.reinstall(('server',))
        control.evaluate(expression('lootInjectionUnlock', list(tables)))
        return observe(control, tables, generation=generation)


def discover_client_tables(case, expected):
    """通过真实放置宝箱、交互开箱与快捷取物触发客户端发现解锁，替代后台 unlock 命令。"""
    client = case.client
    case.own_scene()
    load_area(case, -2, -2, 2, 2)
    build_scene(case, 'fill -2 99 -2 2 102 2 minecraft:air',
                'setblock 0 99 -2 minecraft:stone',
                'gamemode survival UsbProbe')
    for table in expected:
        case.commands('clear UsbProbe',
                      'item replace entity UsbProbe hotbar.1 with unsuspiciousblock:archaeology_journal')
        wait_for(lambda: client.evaluate('String(Probe.client().player.getInventory().getItem(1).getItem())'),
                 lambda name: 'archaeology_journal' in name)
        seeds = case.server.evaluate(expression('lootInjectionChestSeeds', table, list(range(1, 65))))
        for seed in seeds:
            build_scene(case, 'setblock 0 100 1 minecraft:air',
                        f'setblock 0 100 1 minecraft:chest{{LootTable:"{table}",LootTableSeed:{int(seed)}L}}')
            require_blocks(case, ((0, 100, 1), 'minecraft:chest'))
            move_player(case, ARENA_POSITION, ARENA_ROTATION)
            case.action('client', 'Probe.closeScreen()')
            wait_for(lambda: client.evaluate('Probe.lootClientBlockTarget(0, 100, 1)'), bool)
            case.action('client', 'Probe.use()')
            wait_for(lambda: client.evaluate('Probe.ready()'),
                     lambda state: (state['screen'] or '').endswith('ContainerScreen'))
            case.action('client', 'Probe.lootClientQuickTakeChest()')
            case.action('client', '(Probe.client().player.closeContainer(), Probe.closeScreen())')
        build_scene(case, 'setblock 0 100 1 minecraft:air')
        wait_for(lambda target=table: client.evaluate(expression('journal', target) + '.unlocked'), bool)
    case.server.evaluate(f'Probe.restorePlayerState({json.dumps(case.player_baseline)})')
    build_scene(case, 'fill -2 99 -2 2 102 2 minecraft:air')


def observe_client(case, scenario):
    expected = scenario.expected['client']
    result = case.record
    with case.step(label='布置真实宝箱并解锁观察表', purpose='setup'):
        client = case.client
        case.commands(
            'gamerule doDaylightCycle false',
            'gamerule doWeatherCycle false',
            'gamerule doMobSpawning false',
            'weather clear',
            'time set 6000',
        )
        if len(result['worldMembers']) > 1:
            case.defer('server', 'Probe.command("clear UsbProbe")')
            before = result['clientBefore'] = {}
            for table in expected:
                before[table] = client.evaluate(expression('journal', table) + '.unlocked')
                if before[table]:
                    raise ProbeError(f'同档场景已提前解锁玩家表 {table}')
        discover_client_tables(case, expected)
    with case.step(label='核对笔记与实测掉落') as step:
        observe_client_tables(case, expected, result, scenario.frequency)
        wanted = {table: {key: value for key, value in fields.items() if key not in ('search', 'revealRemoval')}
                  for table, fields in expected.items()}
        _check_section(result, step, scenario.options.expect, 'client', wanted)


def reveal_removal(case, table, item):
    from loot_injection.blackbox_fixture import (
        assert_grid_reveal, capture_toast_baseline, find_grid_cell, journal_command, wait_reveal,
    )

    def badges():
        return [row['key'] for row in case.stable_layout()['nodes']
                if row['visible'] and row['key'].startswith('removal:')]

    key = find_grid_cell(case, lambda slot: f'|{item}|' in slot['key'])['key']
    assert_grid_reveal(case, key, False)
    case.equal('隐藏条目不暴露移除来源', badges(), [])
    capture_toast_baseline(case, 'removal-hidden')
    case.commands('op UsbProbe')
    journal_command(case, 'unlock items ' + table)
    wait_reveal(case, table, unlocked=True, all_items=True)
    case.stable_layout()
    slot = assert_grid_reveal(case, key, True)
    case.equal('确认移除显示精确零', slot['renderedProbability'], '0%')
    badge = 'removal:' + key.removeprefix('item:')
    case.equal('已解锁时显示唯一可操作移除标记', badges(), [badge])
    case.hover(badge)
    capture_toast_baseline(case, 'removal-source')
    case.click(badge)
    case.equal('来源定位后退出物品网格', badges(), [])
    case.screenshot('removal-panel')
    case.click('journal/tab/archaeology')
    case.stable_layout()


def observe_client_tables(case, expected, result, frequency_specs):
    from loot_injection.frequency import observe as observe_frequency, verify_reload

    client = case.client
    case.action('client', 'Probe.openJournal()')
    wait_for(lambda: client.evaluate('Probe.ready()'),
             lambda state: (state['screen'] or '').endswith('ArchaeologyJournalScreen'))
    observations = result['client'] = {}
    for table, wanted in expected.items():
        if 'search' in wanted:
            layout = case.stable_layout()
            if not any(node['key'] == 'journal/search' and node['visible'] for node in layout['nodes']):
                case.click('journal/search-toggle')
            case.click('journal/search')
            case.action('client', expression('replaceText', wanted['search']))
            case.click(f'table/{table}')
            case.click('journal/tab/archaeology')
        else:
            # 优先尝试真实 UI 目录检索打开表；仅非根节点才允许通过调用视图切换。
            query_text = table.split(':', 1)[1].split('/')[-1]
            layout = case.stable_layout()
            if not any(node['key'] == 'journal/search' and node['visible'] for node in layout['nodes']):
                case.click('journal/search-toggle')
            case.click('journal/search')
            case.action('client', expression('replaceText', query_text))
            search_layout = case.stable_layout()
            if any(node['key'] == f'table/{table}' and node['visible'] for node in search_layout['nodes']):
                case.click(f'table/{table}')
                case.click('journal/tab/archaeology')
                wanted = dict(wanted, search=query_text)
        query = lambda: client.evaluate(expression('catalogView', table))
        view = wait_for(query, lambda row: row and ('search' not in wanted or row['described'] and row['hasDetail']))
        select_default = 'search' in wanted and view['entryIndex'] > 0
        view = wait_for(query, lambda row: row and (
            'search' not in wanted or row['measured'] == 'COMPLETE' and (not select_default or row['preferred'])))
        if 'search' not in wanted:
            case.action('client', expression('viewProbeInvocation', table))
            view = wait_for(query, lambda row: row and row['measured'] == 'COMPLETE')
        view['items'] = {item['id']: item for item in view['items']}
        observations[table] = view
        if table in frequency_specs:
            frequency = result.setdefault('frequency', {})
            frequency[table] = {}
            scenario_input = observe_frequency(case, table, frequency_specs[table], frequency[table])
            case.click('journal/tab/scenario')
            case.stable_layout()
            case.action('client', expression('lootSelectScenario', table, scenario_input))
            case.click('journal/tab/archaeology')
            view['scenario'] = wait_for(
                lambda: client.evaluate(expression('lootScenarioCards', table, scenario_input['key'])), bool, timeout=100)
            if view['scenario']['excludedEntries'] != frequency[table]['measured']['excludedEntries']:
                raise AssertionError(f'{table} 客户端与服务端的未知项排除状态不同')
            for item, kind in frequency_specs[table].get('cards', {}).items():
                card = view['scenario']['items'][item]
                if card['kind'] != kind or card['signatures'] != 1:
                    raise AssertionError(f'客户端 {item} 应有一张 {kind} 卡片，实际 {card}')
        if 'revealRemoval' in wanted:
            reveal_removal(case, table, wanted['revealRemoval'])
        if 'gridSources' in wanted:
            back = client.evaluate(expression('label', 'screen.unsuspiciousblock.archaeology_journal.tag_group_back_tooltip'))
            view['gridSources'] = {}
            for source in wanted['gridSources']:
                name = client.evaluate(expression('lootSourceName', source))
                slot = client.evaluate(expression('lootGridSlot', name))
                opens = False
                if slot >= 0:
                    case.click({'name': name})
                    case.stable_layout()
                    opens = client.evaluate(expression('lootGridSlot', back)) == 0
                    if opens:
                        case.click({'name': back})
                view['gridSources'][source] = dict(slot=slot, opens=opens)
        if 'search' in wanted:
            case.stable_layout()
            case.screenshot('loot-' + table.replace(':', '-').replace('/', '-'))
        if table in frequency_specs and frequency_specs[table].get('reload'):
            verify_reload(case, table, frequency_specs[table], result['frequency'][table])
    for table in frequency_specs.keys() - expected.keys():
        frequency = result.setdefault('frequency', {})
        frequency[table] = {}
        observe_frequency(case, table, frequency_specs[table], frequency[table])


def profile(runtime, control, tables, seconds):
    runtime.console.command('forceload add 0 0',
                            'summon minecraft:armor_stand 0 100 0 {NoGravity:1b,UUID:[I;1,2,3,4]}')
    before = wait_for(lambda: control.evaluate(expression('lootInjectionTicks')),
                      lambda state: state['entity'] is not None)
    directory = runtime.directory / 'server/config/spark'
    existing = set(directory.glob('*.sparkprofile'))
    runtime.console.command(f'spark profiler start --timeout {seconds} --save-to-file')
    runtime.console.wait(lambda line, _: 'profiler is now running' in line.lower() or None,
                         timeout=20, description='启动 spark profiler')
    old = max(row['generation'] for row in tables.values())
    rebuild_tables(runtime, control, 'usb journal catalog rebuild', tables, old)
    saved = wait_for(lambda: set(directory.glob('*.sparkprofile')) - existing, bool, timeout=seconds + 30)
    after = control.evaluate(expression('lootInjectionTicks'))
    runtime.console.command('spark tps')
    spark_log = []
    def summary(line, _):
        if '[spark-worker-pool-' in line and (spark_log or 'TPS from last' in line):
            spark_log.append(line.split(']: ', 1)[-1])
            if len(spark_log) == 5:
                return spark_log
        return None
    tps = runtime.console.wait(summary, timeout=20, description='取得 spark TPS 和 MSPT')
    if after['entity'] is None or after['entity'] <= before['entity'] or after['server'] <= before['server']:
        raise AssertionError(f'重建过程中服务端或探针实体停滞: {before} -> {after}')
    server_log = runtime.console.log.read_text(encoding='utf-8', errors='replace')
    behind = re.findall(r'Running (\d+)ms or (\d+) ticks behind', server_log)
    return dict(before=before, after=after, tps=tps,
                behind=[{'ms': int(ms), 'ticks': int(ticks)} for ms, ticks in behind],
                files=[path.relative_to(runtime.directory).as_posix() for path in sorted(saved)])


def save_cold_profile(runtime):
    existing = set((runtime.directory / 'server/config/spark').glob('*.sparkprofile'))
    runtime.console.command('spark profiler stop --save-to-file')
    runtime.console.wait(lambda line, _: line if 'Data has been written to:' in line else None,
                         timeout=35, description='保存 spark 的启动采样')
    saved = set((runtime.directory / 'server/config/spark').glob('*.sparkprofile')) - existing
    if len(saved) != 1:
        raise ProbeError(f'预期取得一个启动采样文件，实际取得 {len(saved)} 个')
    return saved.pop().relative_to(runtime.directory).as_posix()


def locate_structure(runtime, structure):
    runtime.console.command(f'execute positioned 0 64 0 run locate structure {structure}')
    location = runtime.console.wait(
        lambda line, _: re.search(rf'{re.escape(structure)}.*?\[(-?\d+),\s*(?:-?\d+|~),\s*(-?\d+)\]', line),
        timeout=55, description=f'定位结构 {structure}')
    return tuple(int(part) for part in location.groups())


def location_facts(runtime, control, structure):
    x, z = locate_structure(runtime, structure)
    runtime.console.command(f'forceload add {x - 32} {z - 32} {x + 32} {z + 32}')
    actual = wait_for(lambda: control.evaluate(expression('lootLocationFacts', structure, x, z)),
                      lambda observation: observation is not None, timeout=45)
    expected = {'present': True, 'absent': False, 'unavailable': None, 'loadedBefore': False, 'loadedAfter': False}
    if not contains(actual, expected):
        raise AssertionError(f'已加载地点事实不匹配: {actual}')
    return actual


def native_map(runtime, control, scenario):
    def save_maps():
        runtime.console.command('save-all flush')
        runtime.console.wait(lambda line, _: 'Saved the game' in line or None, timeout=25, description='保存世界')
        return sorted(path.name for path in (runtime.directory / 'server/world/data').glob('map_*.dat'))

    structure, table = scenario['structure'], scenario['table']
    if save_maps():
        raise AssertionError('概率求值期间产生了地图存档')
    x, z = locate_structure(runtime, structure)
    y = 100
    runtime.console.command(f'forceload add {x} {z}')
    for seed in scenario['seeds']:
        marker = f'usb-probe-chest-{seed}'
        runtime.console.command(f'setblock {x} {y} {z} air',
                                f'setblock {x} {y} {z} minecraft:chest{{LootTable:"{table}",LootTableSeed:{seed}L}}',
                                'say ' + marker)
        runtime.console.wait(lambda line, _: line.endswith('[Server] ' + marker) or None,
                             timeout=20, description='放置真实开箱夹具')
        maps = control.evaluate(expression('readGeneratedMaps', x, y, z))
        if not maps:
            continue
        files = save_maps()
        if not files or not all(entry['id'] and entry['saved'] for entry in maps):
            raise AssertionError(f'已生成的探索地图缺少存档: {maps}')
        return dict(seed=seed, maps=maps, files=files)
    raise AssertionError('固定种子的真实开箱均未产出已填充地图')


def add_session_arguments(parser, *, include_heap=False):
    register_session_arguments(
        parser,
        artifact_default=ROOT / 'build/probes/artifact.json',
        config_default=ROOT / DEFAULT_CONFIG_PATH,
        include_neoforge=True,
        include_offline=True,
        include_heap=include_heap,
    )


def session(args, needs, kind, **options):
    return open_session(ROOT, args, needs, f'{kind}-', **options)


def parse(argv):
    parser = argparse.ArgumentParser(prog='run.py loot-injection', description=__doc__,
                                     epilog='钓鱼与 Lootr 宿主专项：run.py loot-injection hosts --help')
    add_session_arguments(parser, include_heap=True)
    selection = parser.add_mutually_exclusive_group()
    selection.add_argument('--expect', type=Path)
    selection.add_argument('--scenario', action='append', choices=sorted(SCENARIOS),
                          help='按场景名装配夹具；可重复指定，相邻且兼容的场景同档串行')
    parser.add_argument('--plan', action='store_true', help='输出纯静态输入清单与预期摘要，不启动游戏')
    parser.add_argument('--fixture', action='store_true', help='构建并加载本模块的 GLM 夹具')
    parser.add_argument('--mod', action='append', type=Path, default=[])
    parser.add_argument('--mods-dir', type=Path)
    parser.add_argument('--datapack', action='append', type=Path, default=[])
    parser.add_argument('--server-config', type=Path)
    parser.add_argument('--include-table', action='append', default=[], help='将指定表加入隔离世界的笔记收录规则')
    parser.add_argument('--world', type=Path)
    parser.add_argument('--probability-cache', type=Path, help='将包含有效测量或黑箱试抽分桶的 loot_cache 目录复制到隔离世界')
    parser.add_argument('--record-draws', action='store_true', help='记录观察表的固定种子掉落')
    parser.add_argument('--rebuild-tables', action='store_true', help='观察数据包重载与手动重建后的目录')
    parser.add_argument('--installed-server', type=Path)
    parser.add_argument('--spark-seconds', type=int)
    parser.add_argument('--spark-cold', action='store_true')
    parser.add_argument('--native-map', type=Path)
    parser.add_argument('--structure-facts', help='对指定结构验证已加载地点事实')
    parser.add_argument('--language')
    args = parser.parse_args(argv)
    if args.spark_seconds is not None and args.spark_seconds <= 0:
        parser.error('--spark-seconds 须大于零')
    if args.heap_gib is not None and args.heap_gib <= 0:
        parser.error('--heap-gib 须大于零')
    if args.mods_dir is not None and not args.mods_dir.is_dir():
        parser.error('--mods-dir 须指向模组目录')
    if args.probability_cache is not None:
        try:
            if not sum(1 for _ in iter_buckets(args.probability_cache)):
                raise ValueError('目录中没有测量或黑箱试抽分桶')
        except ValueError as error:
            parser.error(f'--probability-cache: {error}')
    if not (args.expect or args.scenario):
        if not args.plan:
            parser.error('执行场景需要 --scenario 或 --expect')
        if argv != ['--plan']:
            parser.error('预览附加参数时请指定 --scenario 或 --expect')
    return args


SESSION_COMMANDS = {
    'observation': 'observation',
    'observation-mods': 'observation_mods',
    'hosts': 'hosts',
}


def session_command(name):
    return import_module(f'loot_injection.{SESSION_COMMANDS[name]}')


def main(argv):
    if argv and argv[0] in SESSION_COMMANDS:
        return session_command(argv[0]).main(argv[1:])
    args = parse(argv)
    try:
        validate_scenario_names(args.scenario)
        if args.plan:
            return render_plan(args)
        groups = plan_worlds(args)
    except FixtureError as error:
        print(f'探针夹具契约错误，未启动游戏: {error}', file=sys.stderr)
        return 2
    except (ProbeError, OSError, ValueError, KeyError, TypeError) as error:
        print(f'场景预检失败: {error}', file=sys.stderr)
        return 2
    entries = {}
    for group in groups:
        for scenario in group:
            plan = scenario.plan
            entries[plan['id']] = dict(name=plan['id'], status='pending', executed=False, exitCode=None,
                                       worldGroup=plan['worldGroup'], worldReason=plan['worldReason'])
    if len(entries) > 1:
        return run_batch(args, groups, entries)
    _execute_world(groups[0], entries)
    return entries[groups[0][0].plan['id']]['exitCode']


def run_batch(args, groups, entries):
    from probelib.preparation import PreparationBatch

    try:
        base = resolve_run_directory(ROOT, args.run_dir, prefix='loot-batch-')
    except (ProbeError, OSError, ValueError) as error:
        print(f'批次目录校验失败: {error}', file=sys.stderr)
        return 2

    base.mkdir(parents=True)
    print(f'批次证据目录 {base}', flush=True)
    batch = PreparationBatch(base / 'prepared')
    record = dict(scenarios=list(entries), status='running', exitCode=None, items=list(entries.values()))
    interruption = None
    stop_reason = ''
    try:
        for group in groups:
            owner = group[0].plan['worldGroup']
            write_json(base / 'batch.json', record)
            group[0].options.run_dir = base / owner
            _execute_world(group, entries, batch)
            for scenario in group:
                entry = entries[scenario.plan['id']]
                if entry['exitCode'] == 2:
                    stop_reason = f'同档组 {owner} 中止'
                    break
            if stop_reason:
                break
    except BaseException as error:
        stop_reason = record['error'] = f'{owner}: {type(error).__name__}: {error}'.rstrip(': ')
        if not isinstance(error, Exception):
            record['interrupted'] = True
            interruption = error
    for entry in entries.values():
        if entry['status'] == 'pending':
            entry.update(status=SKIPPED, reason=f'未执行：{stop_reason}')
    try:
        return finalize_run(base, record, primary_file='batch.json', title='neoforge-loot-batch',
                            summary=dict(scenarios=list(entries)))
    finally:
        if interruption is not None:
            raise interruption


def _observe_scenario(runtime, scenario, result, recovery):
    server = runtime.directory / 'server'
    expected = scenario.expected
    if 'phases' in expected:
        from loot_injection.compatibility import verify_compatibility
        verify_compatibility(runtime, server, expected, result, scenario.plan['phasePackages'][0]['enable'])
        return

    case = Case(runtime, result)
    try:
        if expected.get('blackboxFixture'):
            from loot_injection.blackbox_fixture import run
            from loot_injection.observation import enable_observation_diagnostics

            enable_observation_diagnostics(runtime)
            runtime.start('server', wait_for_tick=True)
            run(case, server / 'world/datapacks/loot-blackbox', result)
        else:
            verify_existing_expectations(case, scenario)
    except Exception:
        with recovery.step('失败现场采集'):
            case.diagnostic_screenshot()
        raise
    finally:
        with recovery.step('场景复位'):
            case.cleanup()


def _copy_session_evidence(runtime, scenario, directory):
    # 子记录可独立离线复核；相对日志路径和 RPC 字节区间必须保持原样。
    inputs = runtime.manifest['scenarioInputs']
    child_inputs = scenario.manifest_inputs(inputs['packagedFiles'], inputs['configFiles'])
    write_json(directory / 'manifest.json', dict(runtime.manifest, scenarioInputs=child_inputs))
    for pattern in ('*-process-*.log', '*-rpc-*.jsonl', 'server-shutdown-jstack*.txt',
                    'server/crash-reports/crash-*.txt', 'client/crash-reports/crash-*.txt'):
        for source in runtime.directory.glob(pattern):
            target = directory / source.relative_to(runtime.directory)
            target.parent.mkdir(parents=True, exist_ok=True)
            shutil.copy2(source, target)


def _execute_world(group, entries, batch=None):
    first = group[0]
    args = first.options
    owner = first.plan['worldGroup']
    surface = 'gui' if 'client' in first.needs.sides else 'server'
    try:
        runtime = session(args, first.needs, 'loot-injection', loot_profile='true', batch=batch)
    except BaseException as error:
        interrupted = not isinstance(error, Exception)
        message = str(error) or type(error).__name__
        print(f'会话准备失败: {message}', file=sys.stderr)
        entries[owner].update(exitCode=2, status=ERROR, failure=message, surface=surface,
                              failureClass='interrupted' if interrupted else 'config')
        if interrupted:
            entries[owner]['interrupted'] = True
            raise
        return

    results = []
    failure = None
    recovery = Cleanup()
    name = owner
    try:
        for scenario in group:
            name = scenario.plan['id']
            directory = runtime.directory if scenario is first else runtime.directory.parent / name
            result = dict(name=name, artifactDir=str(directory), worldGroup=owner,
                          worldReason=scenario.plan['worldReason'], worldMembers=scenario.plan['worldMembers'],
                          actions=[], assertions=[], screenshots=[], cleanupErrors=[])
            results.append(result)
            if excluded := scenario.plan['excludedPhases']:
                result['excludedPhases'] = excluded
            write_json(directory / 'plan.json', scenario.plan)
            if scenario is first:
                if 'phases' in scenario.expected:
                    runtime.config = {**runtime.config, 'sparkJar': ''}
                runtime.prepare(args.artifact, installed_server=args.installed_server, extra_mods=first.mods,
                                offline=args.offline, world=args.world)
                with runtime.metrics.measure('scenario.install'):
                    first.install(runtime)
            runtime.require_live_processes()
            with runtime.capture_logs(result, 'scenarioLogs'):
                _observe_scenario(runtime, scenario, result, recovery)
            if result['cleanupErrors'] or recovery.errors or runtime.cleanup_errors:
                break
            runtime.require_live_processes()
    except BaseException as error:
        failure = error
        print(f'{name} 中止: {type(error).__name__}: {error}', file=sys.stderr, flush=True)

    interruption = failure if failure is not None and not isinstance(failure, Exception) else recovery.interruption
    close_interrupted = False
    try:
        runtime.close()
    except BaseException as error:
        close_interrupted = not isinstance(error, Exception)
        if close_interrupted and interruption is None:
            interruption = error
        if not close_interrupted or not runtime.cleanup_errors:
            runtime.cleanup_errors.append(f'会话关闭: {type(error).__name__}: {error}'.rstrip(': '))

    for scenario, result in zip(group, results):
        last = result is results[-1]
        if last:
            result['cleanupErrors'].extend(recovery.errors)
        result['cleanupErrors'].extend(runtime.cleanup_errors)
        if close_interrupted or (last and recovery.interruption is not None):
            result['interrupted'] = True
        try:
            _publish_scenario(runtime, scenario, result, surface, failure if last else None)
        except BaseException as error:
            if not isinstance(error, Exception) and interruption is None:
                interruption = error
            result.update(status=ERROR, exitCode=2, failureClass='publication')
            result.setdefault('reportError', str(error) or type(error).__name__)
        directory = Path(result['artifactDir'])
        name = result['name']
        entries[name].update(
            **batch_item(result), executed=True,
            relativeResult=f'{name}/result.json' if (directory / 'result.json').is_file() else None,
            relativeReport=f'{name}/index.html' if (directory / 'index.html').is_file() else None,
        )
    for scenario in group[len(results):]:
        entries[scenario.plan['id']].update(status=SKIPPED, reason=f'未执行：同档场景 {name} 中止')
    if interruption is not None:
        raise interruption


def _publish_scenario(runtime, scenario, result, surface, failure):
    result['metrics'] = runtime.manifest.get('metrics') if runtime.manifest else runtime.metrics.summary()
    result.setdefault('status', PASSED)
    if isinstance(failure, FixtureError):
        result.update(status=ERROR, failureClass='fixture', failure=str(failure))
        failure = None
    interruption = None
    directory = Path(result['artifactDir'])
    if directory != runtime.directory:
        try:
            _copy_session_evidence(runtime, scenario, directory)
        except BaseException as error:
            result['reportError'] = f'复制同档证据失败: {type(error).__name__}: {error}'.rstrip(': ')
            if not isinstance(error, Exception):
                interruption = error
                result['interrupted'] = True
    try:
        ExecutionResult(result, surface).finish(failure)
    finally:
        if interruption is not None:
            raise interruption


def inspect_explanations(runtime, server, result, expectations):
    directory = server / 'config/unsuspiciousblock/explain'
    reports = result['explanations'] = {}
    for table in expectations:
        existing = set(directory.glob('draft-*.json'))
        runtime.console.command(f'usb journal catalog explain table {table} export-draft')
        runtime.console.wait(lambda line, _: line if f'explain {table} effective_table' in line else None,
                             timeout=20, description=f'导出 {table} 的生效表与绑定证据')
        path, = set(directory.glob('draft-*.json')) - existing
        reports[table] = json.loads(path.read_text(encoding='utf-8'))
    for table, wanted in expectations.items():
        report = reports[table]
        if not contains(report, dict(table=table, post_generation='not_observed',
                                     effective_table=dict(encoding='complete'))):
            raise AssertionError(f'{table} 缺失有效诊断阶段')
        if not report['effective_table']['packs_low_to_high'] or not report['effective_table']['nodes']:
            raise AssertionError(f'{table} 缺少生效包或结构')
        readings = [row for sample in report['measurements'] for row in sample['items']]
        removals = [(row['item'], row['removed_by'], row['evidence'], row['completion'])
                    for row in readings if 'removed_by' in row]
        expected = [('minecraft:apple', wanted['removed_by'], 'IMPOSSIBLE', False)] if 'removed_by' in wanted else []
        if not readings or removals != expected:
            raise AssertionError(f'{table} 移除归因异常 {removals!r}')
        for modifier, selected in wanted.get('bindings', {}).items():
            slot, = [row for row in report['ordered_modifier'] if row['id'] == modifier]
            decisions = {}
            for binding in slot['bindings']:
                decisions.setdefault(binding['kind'], []).append(binding['decision'])
            if decisions.keys() != selected.keys() or any(
                    expected_decision not in decisions[kind] for kind, expected_decision in selected.items()):
                raise AssertionError(f'{table} 绑定决策异常 {slot!r}')
        if sorted(row['type'] for row in report['drafts']) != wanted.get('drafts', []) or any(
                row.get('_review_required') is not True or not row['_observed_fields'] for row in report['drafts']):
            raise AssertionError(f'{table} 待确认草稿异常')
        if 'archaeology/evolution_target' in json.dumps(report['drafts']):
            raise AssertionError(f'{table} 草稿泄露 Codec 实值')


def _check_section(result, step, basis, section, expected, *, phase='initial', **details):
    mismatch = diff_contains(result[section], expected, path=f'$.{section}')
    identifier = f'expect/{section}'
    step['checks'].append(identifier)
    result.setdefault('checks', []).append(dict(
        id=identifier, phase=phase, basis=str(basis), source=f'result.json#{section}',
        expected=expected, actualSection=section, passed=mismatch is None, reason=mismatch or '',
        evidence=['result.json'], **details,
    ))
    if mismatch is not None:
        raise AssertionError(f'有效规则或概率不匹配 ({mismatch})，见 result.json')


def _observe_server(case, scenario, log):
    runtime, result = case.runtime, case.record
    server = runtime.directory / 'server'
    args, expected = scenario.options, scenario.expected
    tables = expected['tables']
    with case.step(label='核对生效表与原生抽取') as step:
        control = runtime.controls.get('server') or runtime.start('server', wait_for_tick=True)
        if len(result['worldMembers']) > 1:
            query = expression('compatibilityState', list(tables))
            before = wait_for(lambda: control.evaluate(query),
                              lambda row: row['ready'] and not row['busy'], timeout=150)
            result['worldBefore'] = before['unlocked']
            if any(before['unlocked'].values()):
                raise ProbeError(f'同档场景开始前已有解锁记录: {before["unlocked"]}')
        result['activeOrder'] = bind_order_expectations(control, expected)
        if args.spark_cold:
            result['sparkCold'] = save_cold_profile(runtime)
        with runtime.metrics.measure('catalog.beforeUnlock'):
            result['beforeUnlock'] = collect_pages(control, tables, {}, mode='beforeUnlock')
        if any(row['busy'] for row in result['beforeUnlock'].values()):
            raise AssertionError('已有未解锁表的基准求值任务，见 result.json')
        if 'scenarios' in expected:
            for table, wanted in expected['scenarios'].items():
                outcome = control.evaluate(expression('lootInjectionScenario', table, wanted['luck'], True))
                if outcome != 'UNKNOWN_TABLE':
                    raise AssertionError(f'未解锁表接受了场景请求 {table}: {outcome}')
        if 'worldDraws' in expected:
            load_area(case, -16, -16, 15, 15)
        case.action('server', expression('lootInjectionUnlock', list(tables)))
        with runtime.metrics.measure('catalog.collect'):
            result['tables'] = observe(control, tables, result)
        log.collect(tables, result['tables'], samples='sampleCounts' in expected)
        if 'sampleCounts' in expected:
            result['sampleCounts'] = log.samples.copy()
        if 'scenarios' in expected:
            result['scenarios'] = {}
            for table, wanted in expected['scenarios'].items():
                luck = wanted['luck']
                outcome = control.evaluate(expression('lootInjectionScenario', table, luck, True))
                accepted = ('QUEUED', 'CACHE_HIT') if args.probability_cache else ('QUEUED',)
                if outcome not in accepted:
                    raise AssertionError(f'已解锁表的场景请求异常 {table}: {outcome}')
                result['scenarios'][table] = wait_for(
                    lambda: control.evaluate(expression('lootInjectionScenario', table, luck, False)),
                    lambda row: row is not None)
        draw_tables = expected.get('draws', tables if args.record_draws else {})
        if 'draws' in expected or args.record_draws:
            result['draws'] = {table: case.action('server', expression('lootInjectionDraw', table)) for table in draw_tables}
        if 'drawSamples' in expected:
            result['drawSamples'] = {}
            with runtime.metrics.measure('catalog.drawSamples'):
                draw_samples(control, expected['drawSamples'], result['drawSamples'])
        if 'worldDraws' in expected:
            result['worldDraws'] = {}
            build_scene(case, 'function usb_loot_probe:loot_injection/setup')
            for table in expected['worldDraws']:
                build_scene(case,
                    'function usb_loot_probe:loot_injection/clear',
                    f'data modify storage usb_loot_probe:probe table set value "{table}"',
                    'function usb_loot_probe:loot_injection/draw with storage usb_loot_probe:probe')
                result['worldDraws'][table] = control.evaluate('Probe.lootInjectionDrops()')
        if 'explain' in expected:
            inspect_explanations(runtime, server, result, expected['explain'])
        for section, wanted in expected.items():
            if section not in ('client', 'configuration', 'drawSamples', 'explain'):
                _check_section(result, step, args.expect, section, wanted)


def verify_existing_expectations(case, scenario):
    runtime, result = case.runtime, case.record
    args, expected = scenario.options, scenario.expected
    log = BaselineLog(runtime.directory / 'server')
    try:
        _observe_server(case, scenario, log)
    finally:
        if 'worldDraws' in result and len(result['worldMembers']) > 1:
            with case.restore('清空同档抽取区域'):
                build_scene(case, 'function usb_loot_probe:loot_injection/clear',
                            'fill -1 99 -1 1 99 1 minecraft:air')
                case.expect('抽取区无遗留掉落物', lambda: case.server.evaluate('Probe.lootInjectionDrops()'),
                            lambda drops: drops == [], expected=[])
    if result['cleanupErrors']:
        return
    if 'client' in expected:
        with runtime.metrics.measure('client.observe'):
            observe_client(case, scenario)

    control = case.server
    tables = expected['tables']
    current = result['tables']
    if args.rebuild_tables:
        previous = max(row['generation'] for row in current.values())
        for key, command in (('afterReload', 'reload'), ('afterRebuild', 'usb journal catalog rebuild')):
            with case.step(label=f'核对 {command} 后的目录') as step:
                current = rebuild_tables(runtime, control, command, tables, previous)
                result[key] = current
                log.collect(tables, current)
                previous = max(row['generation'] for row in current.values())
                _check_section(result, step, args.expect, key, tables, phase=key, generation=previous)
    if 'configuration' in expected:
        with case.step(label='核对配置生效后的概率') as step:
            result['configuration'] = update_configuration(runtime, control, expected['configuration'], current)
            if result['configuration']:
                current = result['configuration'][-1]['tables']
            wanted = [change['expect'] for change in expected['configuration']]
            _check_section(result, step, args.expect, 'configuration', wanted, phase='configuration')
    if args.spark_seconds:
        with case.step(label='采样服务端性能'):
            result['spark'] = profile(runtime, control, current, args.spark_seconds)
    if args.native_map:
        with case.step(label='核对探索地图'):
            result['nativeMap'] = native_map(runtime, control, args.native_map_data)
    if args.structure_facts:
        with case.step(label='核对结构位置'):
            result['locationFacts'] = location_facts(runtime, control, args.structure_facts)
