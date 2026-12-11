"""Compare Better Archeology and Artifacts journal pages to native loot draws."""
import argparse
from collections import Counter
import json
from math import isclose
from pathlib import Path
from zipfile import ZipFile

from loot_injection.observation import (
    catalog_input, compare_draws, compare_variants, draw_counts, install_observers, open_chest, open_table, read_selected,
    selected_entry,
)
from loot_injection.observation_relics import observe_greed, sync_actor
from loot_injection.observation_restore import TABLES as RESTORE_TABLES, observe_restoration
from loot_injection.run import SOURCE, add_session_arguments, session
from probelib.cases import Case
from probelib.report import render_subcommand
from probelib.runtime import LaunchNeeds, WITH_CLIENT, write_json


PROTOTYPE = 'betterarcheology:archeology/chest_loot_prototype'
SWORDS = 'betterarcheology:archeology/sword_loot'
PILLAGER = 'betterarcheology:archeology/chest_light_temple_pillager'
TAIGA = 'betterarcheology:archeology/taiga_dirt'
RARE = 'minecraft:archaeology/trail_ruins_rare'
TABLES = (PROTOTYPE, SWORDS, PILLAGER, TAIGA, RARE)


def archive_table(archive, id_):
    namespace, path = id_.split(':', 1)
    return json.loads(archive.read(f'data/{namespace}/loot_table/{path}.json'))


def resource_math(jar):
    with ZipFile(jar) as archive:
        prototype, swords, pillager = (archive_table(archive, table) for table in (PROTOTYPE, SWORDS, PILLAGER))
    weights = Counter()
    weighted, = swords['pools']
    for entry in weighted['entries']:
        weights[entry['name']] += entry.get('weight', 1)
    swords_by_item = {item: weight / weights.total() for item, weight in weights.items()}
    pool, = (pool for pool in prototype['pools'] if any(entry.get('value') == SWORDS for entry in pool['entries']))
    source, = (entry for entry in pool['entries'] if entry.get('value') == SWORDS)
    gate, = pool['conditions']
    entry_probability = gate['chance'] * source.get('weight', 1) / sum(
        entry.get('weight', 1) for entry in pool['entries'])
    horn, = (entry for pool in pillager['pools'] for entry in pool['entries'] if entry['name'] == 'minecraft:goat_horn')
    count, = (fn['count'] for fn in horn['functions'] if fn['function'] == 'minecraft:set_count')
    nonempty = max(0, count['max'] - max(1, count['min']) + 1)
    return {
        'entry': entry_probability,
        'swords': swords_by_item,
        'prototype': {item: probability * entry_probability for item, probability in swords_by_item.items()},
        'pillager': {horn['name']: nonempty / (count['max'] - count['min'] + 1)},
    }


def declare_chests(world):
    # Declare chest hosts for mod tables with unchanged loot definitions.
    pack = world / 'datapacks' / 'loot-observation-mods'
    write_json(pack / 'pack.mcmeta', {'pack': {'pack_format': 48, 'description': 'Probe chest entries'}})
    entries = pack / 'data/usb_loot_probe/unsuspiciousblock/loot_invocation_entries'
    entries.mkdir(parents=True)
    for name, table in (('prototype', PROTOTYPE), ('pillager', PILLAGER)):
        write_json(entries / f'{name}.json', {'schema_version': 1, 'table': table, 'host': 'minecraft:chest'})


def observe_entry(case, table, name, *, sync=False):
    open_table(case, table, search=table.split(':', 1)[1])
    selected_entry(case, 1)
    observed = sync_actor(case, table)[1] if sync else read_selected(case, table, 'FULL')
    if sync:
        case.click('journal/tab/archaeology')
    case.screenshot(name)
    return observed


def compare_exact(case, label, bounds, probability):
    case.equal(label, bounds['kind'] == 'Exact' and
               all(isclose(value, probability, abs_tol=1e-6) for value in bounds['range']), True)


def observe(case, record, expected, *, relics=False, restore=False):
    install_observers(case)
    if relics or restore:
        case.client.install((SOURCE / 'observation-relics-client.js').read_text(encoding='utf-8'))
    record['chest'] = open_chest(case, PROTOTYPE)
    catalog_input(case, TABLES + RESTORE_TABLES if restore else TABLES)
    pages = record['pages'] = {}
    pages['prototype'] = observe_entry(case, PROTOTYPE, 'prototype', sync=relics)
    case.click(f'table:{SWORDS}')
    pages['swords'] = read_selected(case, SWORDS, 'NATIVE_RAW')
    case.equal('剑表保留当前宝箱调用来源', pages['swords']['path'][-1]['source'], PROTOTYPE)
    case.screenshot('swords')
    miner = next(row for row in pages['swords']['variants'] if row['name'] == "Miner's Revenge")
    case.hover(f"item:{miner['signature']}")
    case.screenshot('miners-revenge-tooltip')
    pages['pillager'] = observe_entry(case, PILLAGER, 'pillager', sync=relics)
    horn = next(row for row in pages['pillager']['variants'] if row['item'] == 'minecraft:goat_horn')
    case.hover(f"item:{horn['signature']}")
    case.screenshot('goat-horn-tooltip')
    pages['taiga'] = observe_entry(case, TAIGA, 'taiga')
    case.click(f'table:{RARE}')
    pages['rareNested'] = read_selected(case, RARE, 'NATIVE_RAW')
    case.equal('废墟子表保留 Better Archeology 刷扫来源', pages['rareNested']['path'][-1]['source'], TAIGA)
    case.screenshot('rare-nested')
    pages['rareDirect'] = observe_entry(case, RARE, 'rare-direct', sync=relics)

    draws = record['draws'] = draw_counts(case, prototype=(PROTOTYPE, True), swords=(SWORDS, True),
                                          pillager=(PILLAGER, False), rareNested=(RARE, True), rareDirect=(RARE, False))
    comparisons = record['comparisons'] = {}
    entry = pages['prototype']['children'][SWORDS]['probability']
    compare_exact(case, '剑表在实际宝箱入口的非空概率符合 JAR 条件和权重', entry, expected['entry'])
    sword_hits = sum(draws['prototype']['hits'].get(item, 0) for item in expected['swords'])
    comparisons['entry'] = compare_draws(case, '剑表入口与宝箱原生原始抽取相容', entry, sword_hits)
    for name in ('prototype', 'swords', 'pillager'):
        comparisons[name] = {}
        for item, probability in expected[name].items():
            shown = pages[name]['items'][item]
            compare_exact(case, f'{name} 的 {item} 符合 JAR 数据', shown, probability)
            comparisons[name][item] = compare_draws(case, f'{name} 的 {item} 与实际抽取相容',
                                                     shown, draws[name]['hits'].get(item, 0))
    comparisons['swordVariants'] = compare_variants(case, pages['swords'], draws['swords'])
    comparisons['hornVariants'] = compare_variants(case, pages['pillager'], draws['pillager'])

    nested, direct = draws['rareNested']['hits'], draws['rareDirect']['hits']
    injected = sorted(item for item in direct.keys() - nested.keys() if item.startswith('artifacts:'))
    case.equal('原版直接抽取命中真实 Artifacts 物品', bool(injected), True)
    case.equal('内部抽取页没有直接入口的 Artifacts 掉落', set(injected).isdisjoint(pages['rareNested']['items']), True)
    comparisons['artifacts'] = {}
    for item in injected:
        shown = pages['rareDirect']['items'][item]
        case.equal(f'独立废墟刷扫的 {item} 有确定掉落机会', shown['kind'] == 'Exact' and shown['range'][0] > 0, True)
        comparisons['artifacts'][item] = compare_draws(case, f'独立废墟刷扫的 {item} 与实际抽取相容',
                                                      shown, direct[item])
    if relics:
        record['relics'] = {}
        observe_greed(case, record['relics'], PROTOTYPE, expected['swords'])
    if restore:
        if relics:
            case.action('server', 'Probe.observationClearRing()')
        record['vanillaRestore'] = {}
        observe_restoration(case, record['vanillaRestore'], relics=relics)


def main(argv=None):
    parser = argparse.ArgumentParser(prog='run.py loot-injection observation-mods', description=__doc__)
    add_session_arguments(parser)
    parser.add_argument('--installed-server', type=Path)
    parser.add_argument('--better-archeology', type=Path, required=True)
    parser.add_argument('--relics', type=Path, help='追加 Relics 实装及 Greed 清空对照')
    parser.add_argument('--restore-scenes', action='store_true', help='同世界重启恢复两个原版场景')
    parser.add_argument('--mod', type=Path, action='append', default=[])
    parser.add_argument('--language', default='zh_cn')
    args = parser.parse_args(argv)
    runtime = session(args, LaunchNeeds(WITH_CLIENT, own_world=True, language=args.language),
                      'loot-observation-mods', loot_profile='true')
    record = dict(name='loot-observation-mods', phase='prepare', actions=[], assertions=[], screenshots=[])
    case = Case(runtime, record)
    try:
        expected = record['derivedFromModResources'] = resource_math(args.better_archeology)
        mods = (args.better_archeology, *args.mod)
        if args.relics:
            mods += (args.relics,)
        runtime.prepare(args.artifact, installed_server=args.installed_server, extra_mods=mods, offline=args.offline)
        declare_chests(runtime.directory / 'server/world')
        runtime.start('server', wait_for_tick=True)
        observe(case, record, expected, relics=bool(args.relics), restore=args.restore_scenes)
        record['passed'] = True
    except Exception as error:
        record['failure'] = str(error)
        case.diagnostic_screenshot()
        raise
    finally:
        case.cleanup()
        record['runtimeCleanupErrors'] = runtime.close()
        write_json(runtime.directory / 'result.json', record)
        exit_code = 2 if record['runtimeCleanupErrors'] or record.get('cleanupErrors') else (0 if record.get('passed') else 1)
        render_subcommand(
            runtime.directory,
            title='neoforge-loot-observation-mods',
            exit_code=exit_code,
            primary_file='result.json',
            cases=[dict(
                name='loot-observation-mods',
                surface='gui',
                status='error' if exit_code == 2 else ('pass' if record.get('passed') else 'fail'),
                message=record.get('failure') or '; '.join(record['runtimeCleanupErrors'] + record.get('cleanupErrors', [])),
                assertions=record.get('assertions', []),
                actions=record.get('actions', []),
                screenshots=record.get('screenshots', []),
                checks=[dict(id='loot-observation-mods', basis='第三方模组兼容与原生抽取对照',
                             source='result.json', passed=bool(record.get('passed')))],
            )],
        )
    return 2 if record['runtimeCleanupErrors'] or record.get('cleanupErrors') else 0
