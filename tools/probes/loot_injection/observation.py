"""Collect journal UI, actual game draws, and restart evidence from one loot graph."""
from dataclasses import replace
import argparse
from collections import Counter
from itertools import batched
import json
from math import sqrt
from pathlib import Path
from random import Random
import xml.etree.ElementTree as ET

from diagnostics.loot_simulation_profile import CACHE_SUMMARY, COMPLETION, MEASUREMENT_CACHE
from loot_injection.observation_fixture import (
    BRUSH, CHILD, ENCHANTED_BOOK, INSTRUMENT_ITEM, MARKER_ITEM, MODIFIER_ORDER, NAMESPACE, PARENT, STEW_ITEM, VARIANT_ITEM,
    install, put_instrument_tag, swap_parent_modifiers, table_file,
)
from loot_injection.run import add_session_arguments, expression, session
from probelib.cases import Case, catalog_generation
from probelib.definition import LaunchNeeds, ScriptModule, WITH_CLIENT
from probelib.execution import PASSED, ExecutionResult, write_json
from probelib.runtime import read_artifact
from probelib.scenes import ARENA_POSITION, ARENA_ROTATION, build_scene, load_area, move_player
from probelib.screenshots import capture_frame
from probelib.verdicts import wait_for


TABLES = (PARENT, CHILD, BRUSH)
GAME_DRAWS = 1024
DRAW_BATCH = 128
SEED = 43766
NEEDS = LaunchNeeds(
    WITH_CLIENT,
    own_world=True, own_world_reason='在新世界验证开箱与刷扫后的观测记账', loot_fixture=True,
    modules=(
        ScriptModule('server', 'loot_injection/observation-game.js'),
        ScriptModule('client', 'loot_injection/observation-client.js'),
    ),
)


def discover_via_gameplay(case):
    """通过真实开箱取物与真实刷扫可疑方块解锁观测目标表与物品变体。"""
    case.own_scene()
    load_area(case, -2, -3, 2, 2)
    case.action('server', 'Probe.observationEquipTools()')
    wait_for(lambda: case.client.evaluate('String(Probe.client().player.getInventory().getItem(1).getItem())'),
             lambda item: 'archaeology_journal' in item, timeout=60)
    # 先拾取已打开过的 PARENT 宝箱或再开一轮 CHILD 宝箱以真实解锁各变体
    candidate_seeds = list(range(1, 80))
    chest_seeds = case.server.evaluate(expression('observationChestSeedMatch', CHILD, candidate_seeds))
    for seed in chest_seeds:
        build_scene(case, 'setblock 0 100 1 minecraft:air',
                    f'setblock 0 100 1 minecraft:chest{{LootTable:"{CHILD}",LootTableSeed:{int(seed)}L}}')
        move_player(case, ARENA_POSITION, ARENA_ROTATION)
        case.action('client', 'Probe.closeScreen()')
        wait_for(lambda: case.client.evaluate('Probe.observationChestTarget(0, 100, 1)'), bool)
        case.action('client', 'Probe.use()')
        wait_for(lambda: case.client.evaluate('Probe.ready()'),
                 lambda state: (state['screen'] or '').endswith('ContainerScreen'))
        case.action('client', 'Probe.observationQuickTakeChest()')
        case.action('client', '(Probe.client().player.closeContainer(), Probe.closeScreen())')
    # 放置并真实刷扫可疑沙子（BRUSH 表）
    build_scene(case, 'setblock 0 100 1 minecraft:air',
                f'setblock 0 100 1 minecraft:suspicious_sand{{LootTable:"{BRUSH}",LootTableSeed:{SEED}L}}')
    move_player(case, ARENA_POSITION, ARENA_ROTATION)
    case.action('server', 'Probe.observationEquipTools()')
    case.action('client', 'Probe.closeScreen()')
    wait_for(lambda: case.client.evaluate('Probe.observationBlockTarget(0, 100, 1)'), bool)
    case.action('client', 'Probe.holdUse()')
    try:
        wait_for(lambda: case.server.evaluate('Probe.observationBrushState(0, 100, 1)'), lambda b: not b, timeout=25)
    finally:
        case.action('client', 'Probe.releaseInput()')
    move_player(case, (0.5, 100, 0.2), ARENA_ROTATION)
    wait_for(lambda: case.server.evaluate('Probe.observationDropsNear(0, 100, 1)'), lambda n: n == 0, timeout=15)
    move_player(case, ARENA_POSITION, (180, 0))
    for table in TABLES:
        wait_for(lambda t=table: case.client.evaluate(f'Probe.journal({json.dumps(t)})'),
                 lambda value: value['unlocked'], timeout=30)


def catalog_input(case, tables=TABLES):
    """为指定表写入档案输入，避免依赖夹具专属的真实发现流程。"""
    case.commands('op UsbProbe', 'item replace entity UsbProbe hotbar.1 with unsuspiciousblock:archaeology_journal')
    for table in tables:
        case.commands(f'execute as UsbProbe run usb journal unlock tables {table}',
                      f'execute as UsbProbe run usb journal unlock items {table}')
    wait_for(lambda: case.client.evaluate('String(Probe.client().player.getInventory().getItem(1).getItem())'),
             lambda item: 'archaeology_journal' in item, timeout=60)


def open_table(case, table, *, search='@' + NAMESPACE):
    def journal_open(state):
        return (state['screen'] or '').endswith('ArchaeologyJournalScreen')

    if not journal_open(case.client.evaluate('Probe.ready()')):
        case.action('client', 'Probe.openJournal()')
        wait_for(lambda: case.client.evaluate('Probe.ready()'), journal_open)
    layout = case.stable_layout()
    if not any(node['key'] == 'journal/search' and node['visible'] for node in layout['nodes']):
        case.click('journal/search-toggle')
    case.click('journal/search')
    case.action('client', expression('replaceText', search))
    wait_for(lambda: case.client.evaluate('Probe.layout()'),
             lambda result: any(node['key'] == f'table/{table}' and node['visible'] for node in result['nodes']))
    case.click(f'table/{table}')
    case.click('journal/tab/archaeology')


def selected_entry(case, ordinal):
    case.click('invocation:select')
    case.click(f'invocation:entry:{ordinal}')


def read_selected(case, table, mode, *, position=None, luck=None, after=None):
    return case.expect('当前调用收到实际测量',
                       lambda: case.client.evaluate('Probe.observationPage()'),
                       lambda current: current and current['status'] == 'COMPLETE'
                       and (current['id'], current['mode']) == (table, mode)
                       and (position is None or current['path'][-1]['position'] == position)
                       and (luck is None or abs(current['luck'] - luck) < 1e-6)
                       and (after is None or current['generation'] > after),
                       expected={'table': table, 'mode': mode, 'position': position, 'luck': luck, 'after': after},
                       timeout=75)


def open_chest(case, table=PARENT, *, seed=SEED, capture='actual-chest', take=True):
    case.own_scene()
    load_area(case, -2, -3, 2, 2)
    build_scene(case, 'fill -2 99 -3 2 99 2 minecraft:stone',
                'fill -2 100 -3 2 102 2 minecraft:air',
                f'setblock 0 100 1 minecraft:chest{{LootTable:"{table}",LootTableSeed:{seed}L}}')
    move_player(case, ARENA_POSITION, ARENA_ROTATION)
    case.action('client', 'Probe.closeScreen()')
    chest = lambda: case.server.evaluate('Probe.observationChest(0, 100, 1)')
    before = chest()
    case.equal('原版宝箱待首次开奖', before['pending'], table)
    wait_for(lambda: case.client.evaluate('Probe.observationChestTarget(0, 100, 1)'), bool)
    case.action('client', 'Probe.use()')
    wait_for(lambda: case.client.evaluate('Probe.ready()'),
             lambda state: (state['screen'] or '').endswith('ContainerScreen'))
    opened = case.expect('右键开箱消耗原生战利品表', chest,
                         lambda value: value is not None and value['pending'] is None, expected='LootTable cleared')
    if capture:
        path = case.runtime.directory / f'loot-observation-{capture}.png'
        frame = capture_frame(case, path)
        case.record['screenshots'].append(frame | dict(relative=path.name, purpose='acceptance', actionId=case.last_action))
        case.equal('截图显示原版容器', frame['screen'].endswith('ContainerScreen'), True)
    if take:
        case.action('client', 'Probe.observationQuickTakeChest()')
        case.action('client', '(Probe.client().player.closeContainer(), Probe.closeScreen())')
        move_player(case, ARENA_POSITION, (180, 0))
    return {'before': before, 'opened': opened}


def capture_pages(case, record):
    open_table(case, PARENT)
    selected_entry(case, 1)
    record['parent'] = read_selected(case, PARENT, 'FULL')
    case.screenshot('parent')
    calls = record['parent']['children'][CHILD]['calls']
    for ordinal, call in enumerate(sorted(calls, key=lambda entry: entry['path'][-1]['position']), 1):
        if ordinal > 1:
            open_table(case, PARENT)
            selected_entry(case, 1)
        case.click(f'table:{CHILD}')
        case.click(f'invocation:child:{ordinal}')
        record[f'nested{ordinal}'] = read_selected(case, CHILD, 'NATIVE_RAW', position=call['path'][-1]['position'])
        case.screenshot(f'nested-{ordinal}')

    open_table(case, CHILD)
    record['preview'] = read_selected(case, CHILD, 'PREVIEW_RAW')
    selected_entry(case, 1)
    record['standalone'] = read_selected(case, CHILD, 'FULL')

    open_table(case, BRUSH)
    selected_entry(case, 1)
    case.click(f'table:{CHILD}')
    record['brush'] = read_selected(case, CHILD, 'NATIVE_RAW')
    unlocked_sigs = set(case.client.evaluate(f'Object.keys(Probe.journal({json.dumps(CHILD)}).items)'))
    for item, name in ((INSTRUMENT_ITEM, 'goat-horn'), (STEW_ITEM, 'stew')):
        row = next((r for r in record['brush']['variants']
                    if r['item'] == item and r['signature'] in unlocked_sigs), None)
        if row is None:
            row = next((r for r in record['brush']['variants'] if r['item'] == item), None)
        if row is None:
            raise AssertionError(f'刷扫目标页缺少物品变体: {item}')
        case.hover(f"item:{row['signature']}")
        case.screenshot(f'{name}-tooltip')
    book = next((r for r in record['brush']['variants']
                 if r['item'] == ENCHANTED_BOOK and r['signature'] in unlocked_sigs), None)
    if book is None:
        book = next((r for r in record['brush']['variants'] if r['item'] == ENCHANTED_BOOK), None)
    if book is None:
        raise AssertionError(f'刷扫目标页缺少物品变体: {ENCHANTED_BOOK}')
    case.click(f"item:{book['signature']}")
    case.screenshot('enchantment-detail')
    case.action('client', 'Probe.key(256)')


def draw_counts(case, **routes):
    random = Random(SEED)
    totals = {name: (Counter(), Counter(), Counter()) for name in routes}
    for seeds in batched((random.randrange(1, 2**48) for _ in range(GAME_DRAWS)), DRAW_BATCH):
        batch = case.server.evaluate(expression('observationHistograms', routes, seeds))
        for name, (hits, identities, variants) in totals.items():
            row = batch[name]
            if row['draws'] != len(seeds):
                raise AssertionError(f'{name}: Java 原生抽取数量错误 {row["draws"]}/{len(seeds)}')
            hits.update(row['hits'])
            identities.update(row['identities'])
            variants.update(row['variants'])
    result = {}
    for name, (hits, identities, variants) in totals.items():
        observed = []
        for key, count in sorted(variants.items()):
            item, label, instrument, levels, stew = json.loads(key)
            observed.append(dict(item=item, name=label, instrument=instrument, enchantments=dict(levels),
                                 stew=stew, hits=count))
        result[name] = {'hits': dict(hits), 'identities': dict(identities), 'variants': observed}
    return result


def compare_variants(case, page, draws):
    variant_items = {row['item'] for row in draws['variants']
                     if row['instrument'] or row['enchantments'] or row['stew']}
    hits = {tuple(json.loads(key)): count for key, count in draws['identities'].items()}
    expected = {key for key in hits if key[0] in variant_items}
    displayed = {}
    for row in page['variants']:
        if row['item'] not in variant_items:
            continue
        components = json.loads(row['components']) if '|COMPONENT_EXACT|' in row['signature'] else {}
        named = 'minecraft:custom_name' in components or 'minecraft:item_name' in components
        key = (row['item'], row['name'] if named else '')
        displayed.setdefault(key, []).append(row)
    case.equal('目录逐项覆盖真实抽取的命名物品与变体归并结果', sorted(displayed), sorted(expected))
    comparisons = {}
    for key in sorted(expected & displayed.keys()):
        rows = displayed[key]
        case.equal(f'{key} 只发布一个归并条目', len(rows), 1)
        if len(rows) == 1:
            row, = rows
            case.equal(f'{key} 的归并概率已精确求值', row['probability']['kind'], 'Exact')
            comparisons[row['signature']] = compare_draws(case, f'{key} 的归并概率', row['probability'], hits[key])
    return comparisons


def compare_draws(case, label, evidence, hits):
    measured = hits / GAME_DRAWS
    # Wilson interval remains meaningful for zero or all hits.
    z = 3.29
    normalization = 1 + z * z / GAME_DRAWS
    center = (measured + z * z / (2 * GAME_DRAWS)) / normalization
    radius = z * sqrt(measured * (1 - measured) / GAME_DRAWS + z * z / (4 * GAME_DRAWS**2)) / normalization
    low, high = evidence['range']
    native_low, native_high = max(0, center - radius), min(1, center + radius)
    case.equal(label, low <= native_high + 1e-12 and high >= native_low - 1e-12, True)
    return {'evidence': evidence, 'nativeHits': hits, 'draws': GAME_DRAWS,
            'nativeInterval': [native_low, native_high]}


def compare_pages(case, pack, pages, draws):
    compared = {}
    for name, native, targets in (
            ('parent', 'parent', (VARIANT_ITEM, INSTRUMENT_ITEM, MARKER_ITEM)),
            ('nested1', 'nativeChild', (VARIANT_ITEM, INSTRUMENT_ITEM)),
            ('nested2', 'nativeChild', (VARIANT_ITEM, INSTRUMENT_ITEM)),
            ('brush', 'nativeChild', (VARIANT_ITEM, INSTRUMENT_ITEM)),
            ('standalone', 'standalone', (VARIANT_ITEM, INSTRUMENT_ITEM, MARKER_ITEM))):
        for item in targets:
            evidence = pages[name]['items'][item]
            compared[f'{name}:{item}'] = compare_draws(
                case, f'{name} 的 {item} 与 Minecraft 原生抽取相容', evidence, draws[native]['hits'].get(item, 0))
    child = json.loads(table_file(pack, CHILD).read_text(encoding='utf-8'))
    parent = json.loads(table_file(pack, PARENT).read_text(encoding='utf-8'))
    weighted, horn, context = child['pools']
    weights = [entry.get('weight', 1) for entry in weighted['entries']]
    non_sword = sum(weight for weight, entry in zip(weights, weighted['entries']) if entry['type'] == 'minecraft:empty')
    horn_weights = [entry.get('weight', 1) for entry in horn['entries']]
    zero_chance = []
    for entry in horn['entries']:
        count_function = next((function for function in entry.get('functions', [])
                               if function['function'] == 'minecraft:set_count'), None)
        count = count_function['count'] if count_function else None
        if isinstance(count, (int, float)):
            zero_chance.append(float(count == 0))
        elif count and count['type'] == 'minecraft:uniform' and count['min'] <= 0 <= count['max']:
            zero_chance.append(1 / (count['max'] - count['min'] + 1))
        else:
            zero_chance.append(0)
    horn_empty_mass = sum(weight * chance for weight, chance in zip(horn_weights, zero_chance)) / sum(horn_weights)
    context_chance = context['conditions'][0]['chance']
    empty_mass = (non_sword / sum(weights)) * horn_empty_mass
    gates = [pool['conditions'][0]['chance'] for pool in parent['pools']]
    local_nonempty = 1 - empty_mass * (1 - context_chance)
    entry_expected = 1 - (1 - gates[0] * local_nonempty) * (1 - gates[1] * local_nonempty)
    entry = pages['parent']['children'][CHILD]
    compared['entry'] = {'displayed': entry, 'fromFixture': entry_expected}
    lower, upper = entry['probability']['range']
    case.equal('父卡采用两个原生调用的条件并集',
               abs(lower - entry_expected) <= 1e-6 and abs(upper - entry_expected) <= 1e-6, True)
    case.equal('重复引用保留两条独立的签发路径', len(entry['calls']), len(gates))
    for ordinal, call in enumerate(sorted(entry['calls'], key=lambda row: row['path'][-1]['position'])):
        lower, upper = call['probability']['range']
        case.equal(f'调用位点覆盖原生非空机会 {ordinal + 1}',
                   abs(lower - gates[ordinal] * local_nonempty) <= 1e-6
                   and abs(upper - gates[ordinal] * local_nonempty) <= 1e-6, True)
    case.equal('直接抽取与内部调用的标记分离',
               pages['standalone']['items'][MARKER_ITEM]['range'][0] >
               pages['nested1']['items'].get(MARKER_ITEM, {'range': [0]})['range'][0], True)
    return compared


def reload_fixture(case, pack, before):
    put_instrument_tag(pack, ['minecraft:seek_goat_horn'])
    swap_parent_modifiers(pack)
    case.commands('reload')
    wait_for(lambda: catalog_generation(case.server), lambda value: value > before, timeout=120)
    case.runtime.reinstall()


def sync_actor(case, table, *, environment=None):
    label = 'screen.unsuspiciousblock.archaeology_journal.simulation.'
    query = lambda: case.client.evaluate(expression('observationScenario', table))
    case.click('journal/tab/scenario')
    button = case.client.evaluate(expression('label', label + 'probe.button'))
    case.click({'name': button})
    current = wait_for(query, lambda value: value and not value['pending']
                       and (value['hasNotes'] if environment is None else value['environment'] == environment)
                       and value['status'] in ('UNCOMPUTED', 'PENDING', 'CACHED'), timeout=45)
    if current['status'] == 'UNCOMPUTED':
        button = case.client.evaluate(expression('label', label + 'calculate'))
        case.click({'text': button})
    return read_selected(case, table, 'FULL')


def commit_scenario(case, luck, *, table=CHILD, capture='committed-scenario'):
    def label(key):
        return case.client.evaluate(expression('label', f'screen.unsuspiciousblock.archaeology_journal.simulation.{key}'))

    case.click('journal/tab/scenario')
    case.click({'name': label('params.title')})
    apply_label = label('params.apply_calculate')
    case.stable_layout()
    case.equal('实际幸运输入框接收键盘文本',
               case.action('client', expression('observationEditNumber', label('params.luck'), str(luck), apply_label)),
               str(luck))
    case.click({'name': apply_label})
    result = read_selected(case, table, 'FULL', luck=luck)
    case.screenshot(capture)
    return result


def cache_logs(case, phase, *, tables=(), after=None):
    directory = case.runtime.directory / 'server' / 'logs'
    names = ('latest.log', 'debug.log')
    matches = ['Loot simulation details: table=', 'Loot simulation completed: table=',
               'Loot simulation result discarded: table=', 'Loot measurement cache: table=']
    watched = tuple(f'table={table}{separator}' for table in tables for separator in (' ', ',')) if tables else (NAMESPACE + ':',)
    rows = {}
    for name in names:
        path = directory / name
        if path.is_file():
            related = [line for line in path.read_text(encoding='utf-8', errors='replace').splitlines()
                       if CACHE_SUMMARY.search(line)
                       or (any(table in line for table in watched) and any(match in line for match in matches))]
            previous_count = len(after.get(name, ())) if after is not None else 0
            rows[name] = related[previous_count:]
    path = case.runtime.directory / f'observation-{phase}-server.json'
    write_json(path, rows)
    return rows


def enable_observation_diagnostics(runtime):
    launch_dir = runtime.directory / 'launch'
    path = launch_dir / 'serverLog4j2.xml'
    source = path if path.is_file() else launch_dir / 'clientLog4j2.xml'
    configuration = ET.parse(source)
    loggers = configuration.find('Loggers')
    if loggers is None:
        raise RuntimeError(f'未找到 Log4j Loggers 节点：{source}')
    logger = loggers.find("Logger[@name='unsuspiciousblock']")
    if logger is None:
        logger = ET.SubElement(loggers, 'Logger', name='unsuspiciousblock')
    logger.set('level', 'DEBUG')
    configuration.write(path, encoding='utf-8', xml_declaration=True)
    if source != path:
        runtime.launch['server'].insert(0, f'-Dlog4j2.configurationFile={path.resolve()}')


def restored_scenario_logs(path, generation, input_key):
    return [line for line in path.read_text(encoding='utf-8', errors='replace').splitlines()
            if (hit := MEASUREMENT_CACHE.search(line)) and hit['table'] == CHILD
            and hit['status'] == 'hit' and hit['baseline'] == 'false'
            and int(hit['generation']) == generation and hit['input'] == input_key]


def run(case, pack, record):
    record['chest'] = open_chest(case)
    discover_via_gameplay(case)
    pages = record['pages'] = {}
    capture_pages(case, pages)
    draws = record['draws'] = draw_counts(case, parent=(PARENT, False), nativeChild=(CHILD, True), standalone=(CHILD, False))
    record['comparisons'] = compare_pages(case, pack, pages, draws)
    record['variants'] = compare_variants(case, pages['brush'], draws['nativeChild'])
    record['initialLogs'] = cache_logs(case, 'initial')
    order_query = expression('observationActiveOrder', [f'{NAMESPACE}:{name}' for name in MODIFIER_ORDER[1:]])
    initial_order = record['initialModifierOrder'] = case.server.evaluate(order_query)
    reload_fixture(case, pack, pages['parent']['generation'])
    reloaded_order = record['reloadedModifierOrder'] = case.server.evaluate(order_query)
    case.equal('实际生效的列表操作顺序反转', [row['operation'] for row in reloaded_order],
               list(reversed([row['operation'] for row in initial_order])))
    open_table(case, PARENT)
    selected_entry(case, 1)
    record['reloadedParent'] = read_selected(case, PARENT, 'FULL', after=pages['parent']['generation'])
    draws.update(draw_counts(case, reloadedParent=(PARENT, False), reloadedChild=(CHILD, True),
                             scenario=(CHILD, False, 0.75)))
    record['orderComparison'] = compare_draws(case, 'GLM 顺序改变后最终铁剑与原生开奖一致',
                                              record['reloadedParent']['items'][VARIANT_ITEM],
                                              draws['reloadedParent']['hits'].get(VARIANT_ITEM, 0))
    before = draws['parent']['hits'][VARIANT_ITEM]
    after = draws['reloadedParent']['hits'][VARIANT_ITEM]
    case.equal('原版保留铁剑的变化方向符合实际列表顺序',
               after > before if initial_order[0]['operation'] == 'append' else after < before, True)
    open_table(case, CHILD)
    selected_entry(case, 1)
    record['reloaded'] = read_selected(case, CHILD, 'FULL')
    case.screenshot('reloaded')
    record['reloadVariants'] = compare_variants(case, record['reloaded'], draws['reloadedChild'])
    record['committedScenario'] = commit_scenario(case, 0.75)
    record['scenarioComparison'] = compare_draws(case, '已提交幸运值下的铁剑与原生抽取相容',
                                                 record['committedScenario']['items'][VARIANT_ITEM],
                                                 draws['scenario']['hits'][VARIANT_ITEM])
    record['reloadLogs'] = cache_logs(case, 'reload', after=record['initialLogs'])

    case.restart_server()
    open_table(case, CHILD)
    selected_entry(case, 1)
    record['restarted'] = read_selected(case, CHILD, 'FULL', luck=0.75)
    for key in ('items', 'children', 'input'):
        case.equal(f'同世界重启恢复已提交场景的 {key}', record['restarted'][key], record['committedScenario'][key])
    case.screenshot('restarted')
    log_path = case.runtime.directory / 'server' / 'logs' / 'latest.log'
    input_key = record['restarted']['input']
    measurement_hits = case.expect(
        '同世界重启命中测量磁盘缓存日志',
        lambda: restored_scenario_logs(log_path, record['restarted']['generation'], input_key),
        bool,
        expected='measurement cache hit',
    )
    record['restartLogs'] = cache_logs(case, 'restart')
    restarted_logs = record['restartLogs']['latest.log']
    worker_completions = [line for line in restarted_logs if f'Loot simulation completed: table={CHILD} ' in line
                          and f' input={input_key} ' in line]
    record['cache'] = {
        'initialEvaluations': sum(bool(COMPLETION.search(line)) for line in record['initialLogs']['latest.log']),
        'reloadMeasurementMisses': [
            line for line in record['reloadLogs']['latest.log']
            if (miss := MEASUREMENT_CACHE.search(line)) and miss['status'] == 'miss'
            and miss['table'] == CHILD and int(miss['generation']) == record['reloaded']['generation']
        ],
        'restartScenarioMeasurementHits': measurement_hits,
        'restartScenarioWorkerCompletions': worker_completions,
    }
    case.equal('首次打开完成场景求值', record['cache']['initialEvaluations'] > 0, True)
    case.equal('音色标签变更后原场景测量失配', bool(record['cache']['reloadMeasurementMisses']), True)
    case.equal('同世界重启从磁盘恢复已提交场景', bool(measurement_hits), True)
    case.equal('同输入恢复跳过后台模拟作业', worker_completions, [])


def main(argv=None):
    parser = argparse.ArgumentParser(prog='run.py loot-injection observation', description=__doc__)
    add_session_arguments(parser)
    parser.add_argument('--installed-server', type=Path)
    parser.add_argument('--mod', type=Path, action='append', default=[])
    parser.add_argument('--language', default='zh_cn')
    args = parser.parse_args(argv)
    runtime = session(args, replace(NEEDS, language=args.language), 'loot-observation', loot_profile='true')
    record = dict(name='loot-observation', phase='prepare', actions=[], assertions=[], screenshots=[])
    case = Case(runtime, record)
    failure = None
    try:
        read_artifact(args.artifact)
        runtime.prepare(args.artifact, installed_server=args.installed_server, extra_mods=tuple(args.mod),
                        offline=args.offline)
        enable_observation_diagnostics(runtime)
        pack = install(runtime.directory / 'server/world')
        tracking = runtime.directory / 'server/world/serverconfig/unsuspiciousblock-loot-tracking.json'
        settings = json.loads(tracking.read_text(encoding='utf-8')) if tracking.exists() else {'schema_version': 1}
        settings['additional_tracking_rules'] = list(dict.fromkeys([*settings.get('additional_tracking_rules', []), PARENT]))
        write_json(tracking, settings)
        runtime.start('server', wait_for_tick=True)
        run(case, pack, record)
        record['status'] = PASSED
    except BaseException as error:
        failure = error
    return ExecutionResult(record, 'gui').finish_session(failure, case=case)
