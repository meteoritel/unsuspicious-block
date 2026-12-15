"""核对 NeoForge 战利品规则、真实抽取和考古笔记概率。"""
import argparse
import json
from pathlib import Path
import re
import sys

from loot_injection.catalog_readback import BaselineLog, collect_pages, expression
from diagnostics.read_loot_probability_save import iter_buckets
from probelib.autojs import ProbeError
from probelib.cases import Case, catalog_generation
from probelib.environment import DEFAULT_CONFIG_PATH, add_session_arguments as register_session_arguments, open_session
from probelib.execution import ERROR, FAILED, NOT_COVERED, PASSED, SKIPPED, exit_code as resolve_exit_code, scenario_result
from probelib.report import render_subcommand
from probelib.runtime import write_json
from probelib.scenes import ARENA_POSITION, ARENA_ROTATION, build_scene, load_area, move_player, require_blocks
from probelib.verdicts import wait_for
from probelib.workspace import resolve_run_directory
from loot_injection.scenarios import SCENARIOS, assemble, render_plan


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
            if len(rules) != len(wanted['rules']):
                raise ProbeError('同一张表的预期修改器 ID 重复')
            wanted['rules'] = [rules[rule] for rule in by_active_order(rules.keys())]
    for table, contributions in ordered_draws.items():
        draws = expected['draws'][table]
        expected['draws'][table] = [*draws, *(item for rule in by_active_order(contributions.keys())
                                            for item in contributions[rule])]
    for table, orders in variants.items():
        ids = {rule['id'] for rule in orders[0]['rules']}
        ordered = [rule for rule in active if rule in ids]
        for outcome in orders:
            if ordered == [rule['id'] for rule in outcome['rules']]:
                expected['tables'][table].update(rules=outcome['rules'], items=outcome['items'])
                expected.setdefault('worldDraws', {})[table] = outcome['worldDraw']
                break
        else:
            raise AssertionError(f'{table} 的 Loader 顺序缺少对照: {ordered}')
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
            runtime.install('server')
            control.install((SOURCE / 'observe.js').read_text(encoding='utf-8'))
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
        wait_for(lambda target=table: client.evaluate(f'Probe.journal({json.dumps(target)})'),
                 lambda value: value['unlocked'])
    case.server.evaluate(f'Probe.restorePlayerState({json.dumps(case.player_baseline)})')
    build_scene(case, 'fill -2 99 -2 2 102 2 minecraft:air')


def observe_client(runtime, expected, result, frequency_specs):
    client = runtime.start('client')
    client.install((ROOT / 'tools/probes/scripts/catalog_loading.js').read_text(encoding='utf-8'))
    client.install((SOURCE / 'observe-client.js').read_text(encoding='utf-8'))
    if any('revealRemoval' in row for row in expected.values()):
        client.install((ROOT / 'tools/probes/scripts/loot_ui_inspect.js').read_text(encoding='utf-8'))
    if frequency_specs:
        client.install((ROOT / 'tools/probes/scripts/simulation.js').read_text(encoding='utf-8'))
        client.install((SOURCE / 'frequency.js').read_text(encoding='utf-8'))
    with runtime.metrics.measure('client.playerReady'):
        wait_for(lambda: client.evaluate('Probe.ready()'), lambda state: state['player'], timeout=90)
    runtime.console.command(
        'gamerule doDaylightCycle false',
        'gamerule doWeatherCycle false',
        'gamerule doMobSpawning false',
        'weather clear',
        'time set 6000',
    )
    result['screenshots'] = []
    record = dict(name='loot-injection-ui', phase='assert', actions=[], assertions=[], screenshots=result['screenshots'])
    case = Case(runtime, record)
    result['clientCase'] = record
    try:
        discover_client_tables(case, expected)
        observe_client_tables(case, expected, result, frequency_specs)
    finally:
        case.cleanup()
    if record['cleanupErrors']:
        raise ProbeError(f'客户端场景清理失败 {record["cleanupErrors"]}')


def reveal_removal(case, table, item):
    from loot_injection.blackbox_fixture import assert_grid_reveal, find_grid_cell, journal_command, wait_reveal

    def badges():
        return [row['key'] for row in case.stable_layout()['nodes']
                if row['visible'] and row['key'].startswith('removal:')]

    key = find_grid_cell(case, lambda slot: f'|{item}|' in slot['key'])['key']
    assert_grid_reveal(case, key, False)
    case.equal('隐藏条目不暴露移除来源', badges(), [])
    case.action('client', 'Probe.dismissNotifications()')
    case.screenshot('removal-hidden')
    case.commands('op UsbProbe')
    journal_command(case, 'unlock items ' + table)
    wait_reveal(case, table, unlocked=True, all_items=True)
    case.action('client', 'Probe.dismissNotifications()')
    case.stable_layout()
    slot = assert_grid_reveal(case, key, True)
    case.equal('确认移除显示精确零', slot['renderedProbability'], '0%')
    badge = 'removal:' + key.removeprefix('item:')
    case.equal('已解锁时显示唯一可操作移除标记', badges(), [badge])
    case.hover(badge)
    case.screenshot('removal-source')
    case.click(badge)
    case.equal('来源定位后退出物品网格', badges(), [])
    case.screenshot('removal-panel')
    case.click('journal/tab/archaeology')
    case.stable_layout()


def observe_client_tables(case, expected, result, frequency_specs):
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
            from loot_injection.frequency import observe as observe_frequency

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
            from loot_injection.frequency import verify_reload

            verify_reload(case, table, frequency_specs[table], result['frequency'][table])
    for table in frequency_specs.keys() - expected.keys():
        from loot_injection.frequency import observe as observe_frequency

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
        run_dir_aliases=('--run-dir', '--output'),
        run_dir_dest='output',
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
                          help='按仓内场景名装配常用夹具与专项参数；可重复以在同批次共享只读准备材料')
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


def verify_blackbox_client(runtime, server, expected, result, *, fixture):
    from loot_injection.observation import enable_observation_diagnostics

    enable_observation_diagnostics(runtime)
    if fixture:
        from loot_injection.blackbox_fixture import run
        pack = server / 'world/datapacks/loot-blackbox'
        execute = lambda case, record: run(case, pack, record)
    else:
        from loot_injection.linked_mod_ui import run

        table, = expected['tables']
        execute = lambda case, record: run(case, table, expected['linkedModUi'], record)
    record = dict(name='blackbox-fixture' if fixture else 'linked-mod-ui', actions=[], assertions=[], screenshots=[])
    # 先将 clientCase 挂入总记录，确保中途抛异常也能保留已采集动作、断言、PNG 与首发错误。
    result['clientCase'] = record
    case = Case(runtime, record)
    try:
        runtime.start('server', wait_for_tick=True)
        case.server.install((SOURCE / 'observe.js').read_text(encoding='utf-8'))
        execute(case, record)
    except Exception as error:
        record['failure'] = str(error)
        case.diagnostic_screenshot()
        raise
    finally:
        case.cleanup()
        write_json(runtime.directory / 'client-assertions.json', record)
    return record


def main(argv):
    if argv[:1] == ['fabric-nodes']:
        from loot_injection import fabric_nodes
        return fabric_nodes.main(argv[1:])
    if argv[:1] == ['relics-unified']:
        from loot_injection import relics_unified
        return relics_unified.main(argv[1:])
    if argv[:1] == ['observation']:
        from loot_injection import observation
        return observation.main(argv[1:])
    if argv[:1] == ['observation-mods']:
        from loot_injection import observation_mods
        return observation_mods.main(argv[1:])
    if argv[:1] == ['hosts']:
        from loot_injection import hosts
        return hosts.main(argv[1:])
    args = parse(argv)
    try:
        validate_scenario_names(args.scenario)
        if args.plan:
            return render_plan(args)
    except (ProbeError, OSError, ValueError, KeyError, TypeError) as error:
        print(f'场景预检失败: {error}', file=sys.stderr)
        return 2
    names = args.scenario or [None]
    if len(names) > 1:
        return run_batch(args, names)
    args.scenario = names[0]
    return run_single(args, None)


def _batch_case_view(entry):
    return dict(
        name=entry['name'],
        surface=entry.get('surface', 'server'),
        status=entry['status'],
        executed=entry['executed'],
        message=entry.get('failure') or entry.get('reason', ''),
        reason=entry.get('reason', ''),
        relativeResult=entry.get('relativeResult'),
        relativeReport=entry.get('relativeReport'),
        assertions=[],
        actions=[],
        checks=[],
        screenshots=[],
    )


def run_batch(args, names):
    from copy import deepcopy
    from probelib.preparation import PreparationBatch

    try:
        base = resolve_run_directory(ROOT, args.output, prefix='loot-batch-')
    except (ProbeError, OSError, ValueError) as error:
        print(f'批次目录校验失败: {error}', file=sys.stderr)
        return 2

    base.mkdir(parents=True)
    print(f'批次证据目录 {base}', flush=True)
    batch = PreparationBatch(base / 'prepared')
    entries = [
        dict(
            name=name,
            status='pending',
            executed=False,
            exitCode=None,
            failureClass=None,
            failure='',
            reason='',
            relativeResult=None,
            relativeReport=None,
        )
        for name in names
    ]
    batch_record = dict(scenarios=list(names), status='running', exitCode=None, items=entries)
    write_json(base / 'batch.json', batch_record)

    interrupted = False
    try:
        for index, name in enumerate(names):
            options = deepcopy(args)
            options.scenario = name
            options.output = base / name
            if hasattr(options, 'run_dir'):
                options.run_dir = None
            code, summary = _execute(options, batch)
            subdir = base / name
            entries[index].update(
                status=summary.get('status', ERROR),
                executed=summary.get('executed', subdir.is_dir()),
                exitCode=code,
                failureClass=summary.get('failureClass'),
                failure=summary.get('failure', ''),
                reason=summary.get('reason', ''),
                surface=summary.get('surface', 'server'),
                relativeResult=f'{name}/result.json' if (subdir / 'result.json').is_file() else None,
                relativeReport=f'{name}/index.html' if (subdir / 'index.html').is_file() else None,
            )
            if code == 2:
                reason = f'前序场景 {name} 发生工具错误，未执行'
                for tail in entries[index + 1:]:
                    tail.update(status=SKIPPED, executed=False, exitCode=None, reason=reason, failure='')
                write_json(base / 'batch.json', batch_record)
                break
            write_json(base / 'batch.json', batch_record)
    except KeyboardInterrupt:
        interrupted = True
        for entry in entries:
            if entry['status'] == 'pending':
                entry.update(status=SKIPPED, executed=False, reason='收到中断信号，未执行')
        batch_record['status'] = ERROR
        batch_record['failure'] = '批次被中断 (KeyboardInterrupt)'
        write_json(base / 'batch.json', batch_record)
        raise
    finally:
        if not interrupted:
            statuses = [entry['status'] for entry in entries]
            batch_code = resolve_exit_code(statuses)
            batch_record['exitCode'] = batch_code
            batch_record['status'] = (
                ERROR if batch_code == 2
                else FAILED if batch_code == 1
                else NOT_COVERED if any(status == NOT_COVERED for status in statuses)
                else PASSED
            )
            write_json(base / 'batch.json', batch_record)
            try:
                render_subcommand(
                    base,
                    title='neoforge-loot-batch',
                    exit_code=batch_code,
                    primary_file='batch.json',
                    cases=[_batch_case_view(entry) for entry in entries],
                    extra_dirs=[base / name for name in names if (base / name).is_dir()],
                    summary=dict(scenarios=list(names), exitCode=batch_code, status=batch_record['status']),
                )
            except Exception as report_error:
                batch_record['reportError'] = str(report_error)
                batch_record['exitCode'] = batch_code = 2
                write_json(base / 'batch.json', batch_record)
    return batch_record['exitCode']


def run_single(args, batch):
    code, _ = _execute(args, batch)
    return code


def _normalize_screenshots(result, client_case):
    if client_case.get('screenshots'):
        return list(client_case['screenshots'])
    normalized = []
    for shot in result.get('screenshots', ()):
        if isinstance(shot, dict):
            normalized.append(shot)
        elif isinstance(shot, str):
            normalized.append(dict(relative=shot))
    return normalized


def _execute(args, batch):
    try:
        scenario = assemble(args)
    except (ProbeError, OSError, ValueError, KeyError, TypeError) as error:
        print(f'场景装配失败: {error}', file=sys.stderr)
        return 2, dict(status=ERROR, failureClass='scene', failure=str(error), executed=False)
    expected = scenario.expected
    blackbox_fixture = expected.get('blackboxFixture', False)
    linked_ui = 'linkedModUi' in expected
    surface = 'gui' if 'client' in expected or blackbox_fixture or linked_ui or 'phases' in expected else 'server'
    try:
        runtime = session(args, scenario.needs, 'loot-injection', loot_profile='true', batch=batch)
    except (ProbeError, OSError, ValueError, KeyError, TypeError) as error:
        print(f'会话准备失败: {error}', file=sys.stderr)
        return 2, dict(status=ERROR, failureClass='config', failure=str(error), executed=False, surface=surface)
    if 'phases' in expected:
        runtime.config = {**runtime.config, 'sparkJar': ''}
    result = dict(name=args.scenario or 'loot-injection', expected=expected)
    if excluded := scenario.plan['excludedPhases']:
        result['excludedPhases'] = excluded
    failure = None
    try:
        write_json(runtime.directory / 'plan.json', scenario.plan)
        runtime.prepare(args.artifact, installed_server=args.installed_server, extra_mods=scenario.mods,
                        offline=args.offline, world=args.world)
        with runtime.metrics.measure('scenario.install'):
            scenario.install(args, runtime)
        server = runtime.directory / 'server'
        if 'phases' in expected:
            from loot_injection.compatibility import verify_compatibility
            verify_compatibility(runtime, server, expected, result, scenario.plan['phasePackages'][0]['enable'])
        elif blackbox_fixture or linked_ui:
            verify_blackbox_client(runtime, server, expected, result, fixture=blackbox_fixture)
            if result['clientCase']['cleanupErrors']:
                raise ProbeError('黑箱掉落场景清理失败，见 client-assertions.json')
            result['passed'] = True
        else:
            verify_existing_expectations(args, expected, scenario.frequency, runtime, server, expected['tables'], result)
    except Exception as error:
        failure = error
        result['failure'] = str(error)
    finally:
        result['cleanupErrors'] = runtime.close()
        result['metrics'] = runtime.manifest.get('metrics') if runtime.manifest else runtime.metrics.summary()
    result['artifactDir'] = str(runtime.directory)
    client_case = result.get('clientCase', {})
    # 仅在场景本身未写入 assertions/actions 时投影 clientCase，严禁覆盖条件兼容的原始阶段记录。
    if 'assertions' not in result and 'assertions' in client_case:
        result['assertions'] = client_case['assertions']
    if 'actions' not in result and 'actions' in client_case:
        result['actions'] = client_case['actions']
    result['screenshots'] = _normalize_screenshots(result, client_case)
    execution = scenario_result(result['name'], surface, result, runtime)
    code = execution.finish(failure, result['cleanupErrors'])
    summary = dict(
        status=result.get('status', ERROR),
        failureClass=result.get('failureClass'),
        failure=result.get('failure', ''),
        executed=True,
        surface=surface,
    )
    return code, summary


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
            if {row['kind']: row['decision'] for row in slot['bindings']} != selected:
                raise AssertionError(f'{table} 绑定决策异常 {slot!r}')
        if sorted(row['type'] for row in report['drafts']) != wanted.get('drafts', []) or any(
                row.get('_review_required') is not True or not row['_observed_fields'] for row in report['drafts']):
            raise AssertionError(f'{table} 待确认草稿异常')
        if 'archaeology/evolution_target' in json.dumps(report['drafts']):
            raise AssertionError(f'{table} 草稿泄露 Codec 实值')


def verify_existing_expectations(args, expected, frequency_specs, runtime, server, tables, result):
    control = runtime.start('server', wait_for_tick=True)
    control.install((SOURCE / 'observe.js').read_text(encoding='utf-8'))
    result['activeOrder'] = bind_order_expectations(control, expected)
    log = BaselineLog(server)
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
    control.evaluate(expression('lootInjectionUnlock', list(tables)))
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
    if draw_tables:
        result['draws'] = {table: control.evaluate(expression('lootInjectionDraw', table)) for table in draw_tables}
    if 'drawSamples' in expected:
        result['drawSamples'] = {}
        with runtime.metrics.measure('catalog.drawSamples'):
            draw_samples(control, expected['drawSamples'], result['drawSamples'])
    if 'worldDraws' in expected:
        runtime.console.command('forceload add -16 -16 15 15')
        wait_for(lambda: control.evaluate('Probe.lootInjectionDrawReady()'), bool, timeout=30)
        runtime.console.command('function usb_loot_probe:loot_injection/setup')
        result['worldDraws'] = {}
        for index, table in enumerate(expected['worldDraws']):
            runtime.console.command(
                'function usb_loot_probe:loot_injection/clear',
                f'data modify storage usb_loot_probe:probe table set value "{table}"',
                'function usb_loot_probe:loot_injection/draw with storage usb_loot_probe:probe',
                f'say USB_LOOT_PROBE_DRAW_DONE_{index}')
            marker = f'USB_LOOT_PROBE_DRAW_DONE_{index}'
            runtime.console.wait(lambda line, _: marker in line or None, timeout=15,
                                 description=f'真实抽取 {table}')
            result['worldDraws'][table] = control.evaluate('Probe.lootInjectionDrops()')
    if 'explain' in expected:
        inspect_explanations(runtime, server, result, expected['explain'])
    if 'client' in expected:
        with runtime.metrics.measure('client.observe'):
            observe_client(runtime, expected['client'], result, frequency_specs)
    verdict = {key: value for key, value in expected.items() if key not in ('configuration', 'drawSamples', 'explain')}
    if 'client' in verdict:
        verdict['client'] = {table: {key: value for key, value in wanted.items()
                                     if key not in ('search', 'revealRemoval')}
                             for table, wanted in verdict['client'].items()}
    checks = result.setdefault('checks', [])
    for section_key, section_expected in verdict.items():
        mismatch = diff_contains(result.get(section_key), section_expected, path=f'$.{section_key}')
        checks.append(dict(
            id=f'expect/{section_key}',
            phase='initial',
            basis=str(args.expect),
            source=f'result.json#{section_key}',
            passed=mismatch is None,
            status=PASSED if mismatch is None else FAILED,
            reason='' if mismatch is None else mismatch,
            evidence=['result.json'],
        ))
        if mismatch is not None:
            raise AssertionError(f'有效规则或概率不匹配 ({mismatch})，见 result.json')
    current = result['tables']
    if args.rebuild_tables:
        previous = max(row['generation'] for row in current.values())
        for key, command in (('afterReload', 'reload'), ('afterRebuild', 'usb journal catalog rebuild')):
            current = rebuild_tables(runtime, control, command, tables, previous)
            result[key] = current
            log.collect(tables, current)
            previous = max(row['generation'] for row in current.values())
            mismatch = diff_contains(current, tables, path=f'$.{key}')
            checks.append(dict(
                id=f'expect/{key}',
                phase=key,
                generation=previous,
                basis=str(args.expect),
                source=f'result.json#{key}',
                passed=mismatch is None,
                status=PASSED if mismatch is None else FAILED,
                reason='' if mismatch is None else mismatch,
                evidence=['result.json'],
            ))
            if mismatch is not None:
                raise AssertionError(f'{command} 后目录断言失败 ({mismatch})，见 result.json')
    if 'configuration' in expected:
        result['configuration'] = update_configuration(runtime, control, expected['configuration'], current)
        if result['configuration']:
            current = result['configuration'][-1]['tables']
        mismatch = diff_contains(
            result['configuration'],
            [change['expect'] for change in expected['configuration']],
            path='$.configuration',
        )
        checks.append(dict(
            id='expect/configuration',
            phase='configuration',
            basis=str(args.expect),
            source='result.json#configuration',
            passed=mismatch is None,
            status=PASSED if mismatch is None else FAILED,
            reason='' if mismatch is None else mismatch,
            evidence=['result.json'],
        ))
        if mismatch is not None:
            raise AssertionError(f'配置生效后的概率不匹配 ({mismatch})，见 result.json')
    if args.spark_seconds:
        result['spark'] = profile(runtime, control, current, args.spark_seconds)
    if args.native_map:
        result['nativeMap'] = native_map(runtime, control, args.native_map_data)
    if args.structure_facts:
        result['locationFacts'] = location_facts(runtime, control, args.structure_facts)
    result['passed'] = True
