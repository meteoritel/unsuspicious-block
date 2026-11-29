"""检查 NeoForge 原生钓鱼与 Lootr 开箱，并与笔记场景证据对照。"""
import argparse
from pathlib import Path

from run import ROOT, SOURCE, expression, observe
from probelib.runtime import LaunchNeeds, Runtime, WITH_CLIENT, read_config, write_json
from probelib.verdicts import Check, Verdict, wait_for

FISHING = 'minecraft:gameplay/fishing'
MUD = 'unsuspiciousblock:gameplay/fishing/mud_dredging'
CHEST = 'minecraft:chests/ancient_city'
MARKER = 'minecraft:diamond'


def fixture(server):
    data = server / 'world/datapacks/loot-hosts'
    write_json(data / 'pack.mcmeta', {'pack': {'pack_format': 48, 'description': 'Loot host fixtures'}})
    mud = {'type': 'minecraft:item', 'name': MARKER,
           'conditions': [{'condition': 'neoforge:loot_table_id', 'loot_table_id': 'neoforge:unknown_loot_table'}]}
    chest = {'type': 'minecraft:item', 'name': 'minecraft:gold_ingot'}
    for table, kind, entry in ((MUD, 'minecraft:fishing', mud), (CHEST, 'minecraft:chest', chest)):
        namespace, path = table.split(':', 1)
        write_json(data / 'data' / namespace / 'loot_table' / f'{path}.json',
                   {'type': kind, 'pools': [{'rolls': 1, 'entries': [entry]}]})


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    for name in ('artifact', 'config', 'output', 'lootr'):
        parser.add_argument('--' + name, type=Path, required=True)
    parser.add_argument('--neoforge')
    parser.add_argument('--offline', action='store_true')
    args = parser.parse_args()
    needs = LaunchNeeds(WITH_CLIENT)
    config = read_config(args.config, needs.script_sides)
    args.output.mkdir(parents=True, exist_ok=False)
    runtime = Runtime(ROOT, args.output.resolve(), config, needs, neoforge_version=args.neoforge)
    verdict = Verdict([Check('default', '未附魔钓竿', '服务端生效概率与真实抽取'),
                       Check('enchantment', 'I 级附魔的原生与场景门槛', '客户端回包和固定种子抽取'),
                       Check('lootr', '首次生成并复用同一个 Lootr 箱子', '操作状态和玩家笔记')])
    result = {}
    try:
        runtime.prepare(args.artifact, extra_mods=(args.lootr,), offline=args.offline)
        fixture(runtime.directory / 'server')
        server = runtime.start('server', wait_for_tick=True)
        server.install((SOURCE / 'observe.js').read_text(encoding='utf-8') + (SOURCE / 'hosts-server.js').read_text(encoding='utf-8'))
        client = runtime.start('client')
        client.install((ROOT / 'tools/probes/scripts/simulation.js').read_text(encoding='utf-8')
                       + (SOURCE / 'hosts-client.js').read_text(encoding='utf-8'))
        wait_for(lambda: client.evaluate('Probe.ready()'), lambda state: state['player'], timeout=90)
        result['fishingDefault'] = observe(server, (FISHING,))[FISHING]
        result['fishingNativeDefault'] = server.evaluate(expression('nativeFishing', FISHING, 8, 0))
        verdict.check('default', (result['fishingDefault']['children'][MUD], MARKER in result['fishingNativeDefault']), ([0, 0], False))

        wait_for(lambda: client.evaluate(expression('simulationState', FISHING)), bool)
        client.evaluate(expression('requestMudProbability', FISHING))
        result['fishingScene'] = wait_for(lambda: client.evaluate(expression('mudProbability', FISHING, MUD)),
                                          lambda row: row.get('evaluation') == 'COMPLETE' and 'items' in row)
        result['fishingNativeEnchanted'] = server.evaluate(expression('nativeFishing', FISHING, 256, 1))
        bounds = (result['fishingScene']['child'], result['fishingScene']['items'][MARKER])
        verdict.check('enchantment', (tuple(tuple(round(value, 6) for value in pair) for pair in bounds),
                                     25 <= result['fishingNativeEnchanted'].get(MARKER, 0) <= 80),
                      (((0.2, 0.2), (0.2, 0.2)), True))

        lootr = result['lootr'] = server.evaluate(expression('nativeLootr', CHEST))
        verdict.check('lootr', (lootr['items'], lootr['same'], lootr['tracking'],
                               any(item['unlocked'] for item in lootr['journal']['items'].values())),
                      (['minecraft:gold_ingot'], True, True, True))
        verdict.complete()
        result['passed'] = True
    finally:
        result['assertions'] = list(verdict.results.values())
        result['cleanupErrors'] = runtime.close()
        write_json(runtime.directory / 'result.json', result)
    return 2 if result['cleanupErrors'] else 0


if __name__ == '__main__':
    raise SystemExit(main())
