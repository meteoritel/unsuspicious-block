"""在隔离 Loom 专服上用实际 Artifacts 和双端同源节点核对掉落与解释。"""
import argparse
import json
import shutil
from datetime import datetime
from pathlib import Path

from probelib.report import render_subcommand
from probelib.runtime import ProbeError, digest, gradle, write_json
from loot_injection.packages import install_pack, invocation_files, pack_files, write_files

SOURCE = Path(__file__).resolve().parent
ROOT = SOURCE.parents[2]
PREFIX = 'usb_loot_probe:archaeology/evolution_'


def main(argv):
    parser = argparse.ArgumentParser(prog='run.py loot-injection fabric-nodes')
    parser.add_argument('--mod', action='append', required=True, type=Path)
    args = parser.parse_args(argv)
    if json.loads((ROOT / '.local/probes.json').read_text(encoding='utf-8')).get('acceptEula') is not True:
        raise ProbeError('请先完成探针环境的 EULA 配置')
    run = ROOT / '.local/probes/runs' / datetime.now().strftime('fn-%m%d-%H%M%S')
    run.mkdir(parents=True)
    print('证据目录', run)
    (run / 'mods').mkdir()
    for jar in args.mod:
        shutil.copyfile(jar, run / 'mods' / jar.name)
    write_json(run / 'mods.json', {jar.name: digest(jar) for jar in args.mod})
    (run / 'eula.txt').write_text('eula=true\n', encoding='utf-8')
    (run / 'server.properties').write_text('server-ip=127.0.0.1\nserver-port=0\nlevel-type=minecraft:flat\n'
                                           'online-mode=false\nspawn-protection=0\nview-distance=3\n', encoding='utf-8')
    pack = run / 'world/datapacks/nodes'
    shared = SOURCE / 'evolution'
    install_pack(shared, pack, ignore=shutil.ignore_patterns('neoforge', 'loot_modifiers', 'loot_modifier_rules'))
    table = pack / 'data/usb_loot_probe/loot_table/archaeology'
    write_json(table / 'evolution_artifacts.json', {
        'type': 'minecraft:chest', 'pools': [
            {'rolls': 1, 'entries': [{'type': 'minecraft:item', 'name': 'minecraft:carrot'}],
             'functions': [{'function': 'artifacts:replace_with_loot_table', 'loot_table': PREFIX + 'target'}]}]})
    ids = ['nodes', 'artifacts', 'target', 'unknown']
    write_json(run / 'world/serverconfig/unsuspiciousblock-loot-tracking.json',
               dict(schema_version=1, additional_tracking_rules=[PREFIX + name for name in ids]))
    entries = invocation_files([PREFIX + name for name in ids], pack_files(pack))
    write_files(pack.parent / 'pli', entries)
    gradle(ROOT, ['--no-parallel', '-I', str(SOURCE / 'fabric/probe.gradle'), f'-PlootProbeDirectory={run}',
                  ':fabric:runServer'], run / 'server.log')
    return verify(run, shared)


def verify(run, shared):
    draws = json.loads((run / 'draws.json').read_text(encoding='utf-8'))
    reports = {}
    for path in (run / 'config/unsuspiciousblock/explain').glob('draft-*.json'):
        report = json.loads(path.read_text(encoding='utf-8'))
        reports[report['table'].removeprefix(PREFIX)] = report
    shared_expectation = json.loads((SOURCE / 'evolution.json').read_text(encoding='utf-8'))
    wanted = dict(nodes=shared_expectation['draws'][PREFIX + 'nodes'], artifacts=['minecraft:emerald:1'],
                  unknown_completion=shared_expectation['tables'][PREFIX + 'unknown']['completionItems'])
    result = dict(actual=draws, expected=wanted, reports=reports)
    result['passed'] = (all(draws.get(key) == value for key, value in wanted.items())
                        and set(reports) == {'nodes', 'unknown', 'artifacts'}
                        and all(row['loader'].lower() == 'fabric' and row['post_generation'] == 'not_observed'
                                and isinstance(row['ordered_modifier'], list) for row in reports.values())
                        and any(row['type'] == 'artifacts:replace_with_loot_table' and row['status'] == 'invoke_table'
                                for row in reports['artifacts']['effective_table']['nodes'])
                        and 'minecraft:emerald' in draws['artifacts_completion']
                        and sorted(row['type'] for row in reports['unknown']['drafts']) ==
                        shared_expectation['explain'][PREFIX + 'unknown']['drafts'])
    result['status'] = 'pass' if result['passed'] else 'fail'
    result['failureClass'] = None if result['passed'] else 'assertion'
    result['exitCode'] = 0 if result['passed'] else 1
    if not result['passed']:
        result['failure'] = 'Fabric 原生抽取、完成分母或生效表声明不匹配，见 result.json'
    write_json(run / 'result.json', result)
    render_subcommand(
        run,
        title='neoforge-loot-fabric-nodes',
        exit_code=result['exitCode'],
        primary_file='result.json',
        cases=[dict(
            name='loot-fabric-nodes',
            surface='server',
            status=result['status'],
            message=result.get('failure', ''),
            assertions=[],
            actions=[],
            screenshots=[],
            checks=[dict(id='fabric-nodes', basis='Fabric 原生抽取、完成分母与生效表声明',
                         source='result.json', passed=bool(result['passed']))],
        )],
    )
    return result['exitCode']
