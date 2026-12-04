"""Collect journal UI, actual game draws, and restart evidence from one loot graph."""
import argparse
from collections import Counter
from itertools import batched
import json
from math import sqrt
from pathlib import Path
from random import Random

from loot_injection.observation_fixture import (
    BRUSH, CHILD, INSTRUMENT_ITEM, MARKER_ITEM, PARENT, VARIANT_ITEM, install, put_instrument_tag, table_file,
)
from loot_injection.run import ROOT, SOURCE, add_session_arguments, expression, session
from probelib.cases import Case
from probelib.runtime import LaunchNeeds, WITH_CLIENT, gradle, read_artifact, write_json
from probelib.verdicts import wait_for


TABLES = (PARENT, CHILD, BRUSH)
GAME_DRAWS = 1024
DRAW_BATCH = 128
SEED = 43766


def install_observers(case):
    case.server.install((SOURCE / 'observation-game.js').read_text(encoding='utf-8'))
    case.client.install((SOURCE / 'observation-client.js').read_text(encoding='utf-8'))


def catalog_input(case):
    case.commands('op UsbProbe', 'item replace entity UsbProbe hotbar.1 with unsuspiciousblock:archaeology_journal')
    for table in TABLES:
        case.commands(f'execute as UsbProbe run usb journal unlock tables {table}',
                      f'execute as UsbProbe run usb journal unlock items {table}')
    wait_for(lambda: case.client.evaluate('String(Probe.client().player.getInventory().getItem(1).getItem())'),
             lambda item: 'archaeology_journal' in item, timeout=60)


def open_table(case, table):
    case.action('client', 'Probe.openJournal()')
    wait_for(lambda: case.client.evaluate('Probe.ready()'),
             lambda value: (value['screen'] or '').endswith('ArchaeologyJournalScreen'))
    layout = case.stable_layout()
    if not any(node['key'] == 'journal/search' and node['visible'] for node in layout['nodes']):
        case.click('journal/search-toggle')
    case.click('journal/search')
    case.action('client', expression('replaceText', table.split('/')[-1]))
    case.click(f'table/{table}')
    case.click('journal/tab/archaeology')


def selected_entry(case, ordinal):
    case.click('invocation:select')
    case.click(f'invocation:entry:{ordinal}')


def read_selected(case):
    return case.expect('当前调用收到实际测量',
                       lambda: case.client.evaluate('Probe.observationPage()'),
                       lambda current: current and current['status'] == 'COMPLETE',
                       expected='当前页面有完成的服务端测量', timeout=75)


def capture_pages(case, record):
    open_table(case, PARENT)
    selected_entry(case, 1)
    record['parent'] = read_selected(case)
    case.screenshot('parent')
    case.click(f'table:{CHILD}')
    case.click('invocation:child:1')
    record['nested'] = read_selected(case)
    case.screenshot('nested')

    open_table(case, CHILD)
    record['preview'] = read_selected(case)
    selected_entry(case, 1)
    record['standalone'] = read_selected(case)
    case.screenshot('standalone')

    open_table(case, BRUSH)
    selected_entry(case, 1)
    case.click(f'table:{CHILD}')
    record['brush'] = read_selected(case)


def draw_counts(case, table, raw):
    random = Random(SEED)
    total = Counter()
    outputs = Counter()
    for seeds in batched((random.randrange(1, 2**48) for _ in range(GAME_DRAWS)), DRAW_BATCH):
        batch = case.server.evaluate(expression('observationDraws', table, seeds, raw))
        if len(batch) != len(seeds):
            raise AssertionError(f'{table}: Java 原生抽取数量错误 {len(batch)}/{len(seeds)}')
        for stacks in batch:
            total.update({stack['item'] for stack in stacks})
            outputs.update({(stack['item'], stack['name'], stack['instrument'] or '', stack['enchanted']) for stack in stacks})
            if stacks:
                total['nonempty'] += 1
    return {'hits': dict(total), 'variants': [{'item': item, 'name': name, 'instrument': instrument,
                                              'enchanted': enchanted, 'hits': count}
                                             for (item, name, instrument, enchanted), count in sorted(outputs.items())]}


def compare_draws(case, label, evidence, hits):
    measured = hits / GAME_DRAWS
    # Wilson interval remains meaningful for zero or all hits.
    z = 3.29
    normalization = 1 + z * z / GAME_DRAWS
    center = (measured + z * z / (2 * GAME_DRAWS)) / normalization
    radius = z * sqrt(measured * (1 - measured) / GAME_DRAWS + z * z / (4 * GAME_DRAWS**2)) / normalization
    low, high = evidence
    case.equal(label, low <= center + radius and high >= center - radius, True)
    return {'evidence': evidence, 'nativeHits': hits, 'draws': GAME_DRAWS,
            'nativeInterval': [max(0, center - radius), min(1, center + radius)]}


def compare_pages(case, pack, pages, draws):
    compared = {}
    for name, native, targets in (
            ('parent', 'parent', (VARIANT_ITEM, INSTRUMENT_ITEM, MARKER_ITEM)),
            ('nested', 'nativeChild', (VARIANT_ITEM, INSTRUMENT_ITEM)),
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
    count = horn['entries'][0]['functions'][-1]['count']
    zero_horn = 1 / (count['max'] - count['min'] + 1)
    context_chance = context['conditions'][-1]['chance']
    local_nonempty = 1 - (non_sword / sum(weights)) * zero_horn * (1 - context_chance)
    gate_a, gate_b = [pool['conditions'][0]['chance'] * local_nonempty for pool in parent['pools']]
    entry_expected = 1 - (1 - gate_a) * (1 - gate_b)
    entry = pages['parent']['children'][CHILD]
    compared['entry'] = {'displayed': entry, 'fromFixture': entry_expected}
    case.equal('父卡是同次抽取两个调用的非空并集', all(abs(value - entry_expected) <= 1e-6 for value in entry), True)
    case.equal('直接抽取与内部调用的标记分离',
               pages['standalone']['items'][MARKER_ITEM][0] > pages['nested']['items'].get(MARKER_ITEM, [0])[0], True)
    case.equal('刷扫引用与宝箱引用使用同一子表的原生数据',
               pages['brush']['items'][VARIANT_ITEM], pages['nested']['items'][VARIANT_ITEM])
    return compared


def reload_fixture(case, pack, before):
    put_instrument_tag(pack, ['minecraft:seek_goat_horn'])
    case.commands('reload')
    query = ('Number(Java.loadClass("com.meteorite.unsuspiciousblock.core.journal.catalog.'
             'ArchaeologyJournalServerCatalog").currentGenerationId())')
    wait_for(lambda: case.server.evaluate(query), lambda value: value > before, timeout=120)
    for side in ('server', 'client'):
        case.runtime.install(side)
    install_observers(case)


def run(case, pack, record):
    install_observers(case)
    catalog_input(case)
    pages = record['pages'] = {}
    capture_pages(case, pages)
    draws = record['draws'] = {'parent': draw_counts(case, PARENT, False),
                              'nativeChild': draw_counts(case, CHILD, True),
                              'standalone': draw_counts(case, CHILD, False)}
    record['comparisons'] = compare_pages(case, pack, pages, draws)
    reload_fixture(case, pack, pages['parent']['generation'])
    open_table(case, CHILD)
    selected_entry(case, 1)
    record['reloaded'] = read_selected(case)
    record['afterTagChangeDraws'] = draw_counts(case, CHILD, True)
    case.screenshot('reloaded')

    case.restart_server()
    install_observers(case)
    open_table(case, CHILD)
    selected_entry(case, 1)
    record['restarted'] = read_selected(case)
    for key in ('items', 'children'):
        case.equal(f'同世界重启后保留 {key} 的读值', record['restarted'][key], record['reloaded'][key])
    case.screenshot('restarted')


def main(argv=None):
    parser = argparse.ArgumentParser(prog='run.py loot-injection observation', description=__doc__)
    add_session_arguments(parser)
    parser.add_argument('--installed-server', type=Path)
    parser.add_argument('--mod', type=Path, action='append', default=[])
    parser.add_argument('--language', default='zh_cn')
    args = parser.parse_args(argv)
    artifact = read_artifact(args.artifact)
    runtime = session(args, LaunchNeeds(WITH_CLIENT, own_world=True, language=args.language), 'loot-observation',
                      loot_profile='true')
    record = dict(name='loot-observation', phase='prepare', actions=[], assertions=[], screenshots=[])
    case = Case(runtime, record)
    try:
        fixture = SOURCE / 'fixture'
        version = args.neoforge or artifact['neoforge']
        gradle(ROOT, ['-p', str(fixture), f'-Pprobe_neoforge_version={version}', 'jar',
                      *(['--offline'] if args.offline else [])], runtime.directory / 'fixture-build.log')
        mods = (*args.mod, fixture / 'build/libs/loot-injection-fixture.jar')
        runtime.prepare(args.artifact, installed_server=args.installed_server, extra_mods=mods, offline=args.offline)
        pack = install(runtime.directory / 'server/world')
        runtime.start('server', wait_for_tick=True)
        run(case, pack, record)
        record['passed'] = True
    finally:
        case.cleanup()
        record['runtimeCleanupErrors'] = runtime.close()
        write_json(runtime.directory / 'result.json', record)
    return 2 if record['runtimeCleanupErrors'] or record.get('cleanupErrors') else 0
