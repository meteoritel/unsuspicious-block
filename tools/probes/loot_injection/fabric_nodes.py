"""在隔离 Loom 专服上用实际 Artifacts 和双端同源节点核对掉落与解释。"""
import argparse
import json
import shutil
import sys
from pathlib import Path

from loot_injection.packages import install_pack, invocation_files, pack_files, write_files
from loot_injection.scenarios import SCENARIOS, read_scenario
from probelib.autojs import ProbeError
from probelib.environment import DEFAULT_CONFIG_PATH, load_environment
from probelib.execution import ExecutionResult
from probelib.preparation import digest, gradle
from probelib.runtime import write_json
from probelib.workspace import RUN_DIR_HELP, resolve_run_directory


SOURCE = Path(__file__).resolve().parent
ROOT = SOURCE.parents[2]
PREFIX = 'usb_loot_probe:archaeology/evolution_'


def main(argv):
    parser = argparse.ArgumentParser(prog='run.py loot-injection fabric-nodes', description=__doc__)
    parser.add_argument('--config', type=Path, default=ROOT / DEFAULT_CONFIG_PATH, help='本地依赖配置，默认 .local/probes.json')
    parser.add_argument('--run-dir', '--output', dest='output', type=Path, help=RUN_DIR_HELP)
    parser.add_argument('--offline', action='store_true', help='使用 Gradle 离线缓存')
    parser.add_argument('--mod', action='append', required=True, type=Path)
    args = parser.parse_args(argv)

    try:
        load_environment(args.config, (), check_ports=False, bind_ports=False)
        run = resolve_run_directory(ROOT, args.output, prefix='fabric-nodes-')
    except (ProbeError, OSError, ValueError) as error:
        print(f'Fabric 探针预检失败: {error}', file=sys.stderr)
        return 2

    run.mkdir(parents=True)
    print(f'证据目录 {run}', flush=True)
    record = dict(name='fabric-loot-nodes', artifactDir=str(run), actions=[], assertions=[], checks=[], screenshots=[])
    failure = None
    try:
        (run / 'mods').mkdir()
        for jar in args.mod:
            resolved = jar.resolve(strict=True)
            shutil.copyfile(resolved, run / 'mods' / resolved.name)
        write_json(run / 'mods.json', {jar.name: digest(jar) for jar in args.mod})
        (run / 'eula.txt').write_text('eula=true\n', encoding='utf-8')
        (run / 'server.properties').write_text(
            'server-ip=127.0.0.1\nserver-port=0\nlevel-type=minecraft:flat\n'
            'online-mode=false\nspawn-protection=0\nview-distance=3\n',
            encoding='utf-8',
        )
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
        gradle_args = ['--no-parallel', '-I', str(SOURCE / 'fabric/probe.gradle'), f'-PlootProbeDirectory={run}',
                       ':fabric:runServer']
        if args.offline:
            gradle_args.insert(1, '--offline')
        gradle(ROOT, gradle_args, run / 'server.log')
        verify(run, record)
        record['passed'] = True
    except Exception as error:
        failure = error
        record['failure'] = str(error)

    execution = ExecutionResult(
        name='fabric-loot-nodes',
        surface='server',
        primary_file='result.json',
        record=record,
    )
    return execution.finish(failure, [])


def verify(run, record):
    draws_path = run / 'draws.json'
    if not draws_path.is_file():
        raise ProbeError(f'Fabric 专服未生成抽取产物: {draws_path}')
    draws = json.loads(draws_path.read_text(encoding='utf-8'))
    reports = {}
    for path in sorted((run / 'config/unsuspiciousblock/explain').glob('draft-*.json')):
        report = json.loads(path.read_text(encoding='utf-8'))
        key = report['table'].removeprefix(PREFIX)
        if key in reports:
            raise ProbeError(f'重复导出同一表的解释草稿: {key}')
        reports[key] = report

    shared_expectation = read_scenario(SCENARIOS['evolution']).expected
    wanted = dict(
        nodes=shared_expectation['draws'][PREFIX + 'nodes'],
        artifacts=['minecraft:emerald:1'],
        unknown_completion=shared_expectation['tables'][PREFIX + 'unknown']['completionItems'],
    )
    record.update(actual=draws, expected=wanted, reports=reports)

    checks = record['checks']
    failures = []

    def assert_item(check_id, basis, actual, expected):
        passed = actual == expected
        checks.append(dict(
            id=check_id,
            basis=basis,
            source='result.json',
            actual=actual,
            expected=expected,
            passed=passed,
            evidence=['result.json', 'draws.json'],
        ))
        if not passed:
            failures.append(f'{check_id}: expected={expected!r}, actual={actual!r}')

    for key, expected_value in wanted.items():
        assert_item(f'draw/{key}', 'Fabric 原生抽取与完成度分母', draws.get(key), expected_value)
    assert_item('explain/tables', '导出解释表集合完整', sorted(reports), ['artifacts', 'nodes', 'unknown'])
    if set(reports) == {'nodes', 'unknown', 'artifacts'}:
        assert_item(
            'explain/meta',
            'Fabric Loader 元数据与 post_generation 状态',
            all(row['loader'].lower() == 'fabric' and row['post_generation'] == 'not_observed'
                and isinstance(row['ordered_modifier'], list) for row in reports.values()),
            True,
        )
        assert_item(
            'explain/artifacts-invoke',
            'Artifacts replace_with_loot_table 解析为 invoke_table',
            any(row['type'] == 'artifacts:replace_with_loot_table' and row['status'] == 'invoke_table'
                for row in reports['artifacts']['effective_table']['nodes']),
            True,
        )
        assert_item('completion/artifacts', 'Artifacts 目标物品进入完成分母',
                    'minecraft:emerald' in draws.get('artifacts_completion', ()), True)
        assert_item(
            'explain/unknown-drafts',
            '未知节点草稿类型集合',
            sorted(row['type'] for row in reports['unknown']['drafts']),
            shared_expectation['explain'][PREFIX + 'unknown']['drafts'],
        )
    if failures:
        raise AssertionError('Fabric 节点校验失败: ' + '; '.join(failures))
