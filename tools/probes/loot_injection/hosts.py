"""通过真实玩家开箱取物与真实考古笔记界面验证 NeoForge Lootr 宿主记账与双端同步。"""
import argparse
from json import dumps
from pathlib import Path

from loot_injection.run import add_session_arguments, expression, session
from probelib.cases import Case
from probelib.definition import LaunchNeeds, ScriptModule, WITH_CLIENT
from probelib.execution import scenario_result
from probelib.runtime import write_json
from probelib.scenes import ARENA_POSITION, ARENA_ROTATION, build_scene, load_area, move_player
from probelib.verdicts import Check, wait_for


CHEST_TABLE = 'minecraft:chests/ancient_city'
EXPECTED_ITEM = 'minecraft:gold_ingot'
EXPECTED_SIG = f'usb_sig|PLAIN|{EXPECTED_ITEM}|'
NEEDS = LaunchNeeds(
    WITH_CLIENT,
    own_world=True, own_world_reason='安装外部 Lootr 模组并覆写箱子夹具',
    modules=(
        ScriptModule('server', 'loot_injection/hosts-server.js'),
        ScriptModule('client', 'loot_injection/observe-client.js'),
        ScriptModule('client', 'scripts/catalog_loading.js'),
    ),
)


def write_lootr_fixture(server):
    data = server / 'world/datapacks/loot-hosts'
    write_json(data / 'pack.mcmeta', {'pack': {'pack_format': 48, 'description': 'Lootr real-host fixture'}})
    namespace, path = CHEST_TABLE.split(':', 1)
    write_json(
        data / 'data' / namespace / 'loot_table' / f'{path}.json',
        {'type': 'minecraft:chest', 'pools': [{'rolls': 1, 'entries': [{'type': 'minecraft:item', 'name': EXPECTED_ITEM}]}]},
    )


def main(argv):
    parser = argparse.ArgumentParser(prog='run.py loot-injection hosts', description=__doc__)
    add_session_arguments(parser)
    parser.add_argument('--lootr', type=Path, required=True)
    args = parser.parse_args(argv)
    runtime = session(args, NEEDS, 'loot-hosts')
    opened = Check('lootr-real-open', '玩家真实右键打开 Lootr 箱子并取出金锭', '服务端背包与 Lootr 容器')
    synced = Check('lootr-journal-sync', 'Lootr 开箱解锁目标表与金锭签名并同步至真实笔记界面', '双端笔记状态与活动界面')
    record = dict(name='loot-hosts', phase='prepare', actions=[], assertions=[], screenshots=[])
    case = Case(runtime, record, (opened, synced))
    failure = None
    try:
        runtime.prepare(args.artifact, extra_mods=(args.lootr,), offline=args.offline)
        write_lootr_fixture(runtime.directory / 'server')
        server = runtime.start('server', wait_for_tick=True)
        client = case.client

        case.own_scene()
        load_area(case, -2, -3, 2, 2)
        build_scene(
            case,
            'fill -2 99 -3 2 99 2 minecraft:stone',
            'fill -2 100 -3 2 102 2 minecraft:air',
            'gamemode survival UsbProbe',
            'clear UsbProbe',
            'item replace entity UsbProbe hotbar.1 with unsuspiciousblock:archaeology_journal',
        )
        with case.step(opened):
            record['placed'] = case.action('server', expression('placeLootrChest', 0, 100, 1, CHEST_TABLE, 125))
        move_player(case, ARENA_POSITION, ARENA_ROTATION)
        case.action('client', 'Probe.closeScreen()')
        wait_for(lambda: client.evaluate('Probe.lootClientBlockTarget(0, 100, 1)'), bool)

        # 真实右键打开 Lootr 容器并快捷取物
        with case.step(opened):
            case.action('client', 'Probe.use()')
        wait_for(lambda: client.evaluate('Probe.ready()'),
                 lambda state: bool(state['screen'] and 'ContainerScreen' in state['screen']))
        case.screenshot('lootr-container')
        with case.step(opened, synced):
            took = case.action('client', 'Probe.lootClientQuickTakeChest()')
        case.action('client', '(Probe.client().player.closeContainer(), Probe.closeScreen())')
        gold_count = case.expect(
            '真实取出 Lootr 箱内金锭',
            lambda: server.evaluate(f'Probe.inventoryCount({dumps(EXPECTED_ITEM)})'),
            lambda count: count >= 1,
            expected=1,
        )
        with case.step(opened):
            reopen = case.action('server', expression('inspectLootrReuse', 0, 100, 1))
        case.check(
            opened,
            dict(took=took > 0, goldCount=gold_count, reusedContainer=reopen['same'], tracking=reopen['tracking']),
            dict(took=True, goldCount=1, reusedContainer=True, tracking=True),
            observation=reopen,
        )

        # 打开真实考古笔记界面核对解锁与双端同步
        with case.step(synced):
            case.action('client', 'Probe.openJournal()')
        wait_for(lambda: client.evaluate('Probe.ready()'),
                 lambda state: (state['screen'] or '').endswith('ArchaeologyJournalScreen'))
        server_journal = server.evaluate(f'Probe.journal({dumps(CHEST_TABLE)})')
        client_journal = case.expect(
            '客户端同步 Lootr 战利品表解锁与金锭记录',
            lambda: client.evaluate(f'Probe.journal({dumps(CHEST_TABLE)})'),
            lambda state: state['unlocked'] and state['items'].get(EXPECTED_SIG, {}).get('unlocked') is True,
            expected={'unlocked': True, 'item': EXPECTED_SIG},
        )
        case.screenshot('lootr-journal')
        case.check(
            synced,
            dict(
                serverUnlocked=server_journal['unlocked'],
                serverGoldCount=server_journal['items'].get(EXPECTED_SIG, {}).get('count', 0),
                clientUnlocked=client_journal['unlocked'],
                clientGoldUnlocked=client_journal['items'].get(EXPECTED_SIG, {}).get('unlocked', False),
            ),
            dict(serverUnlocked=True, serverGoldCount=1, clientUnlocked=True, clientGoldUnlocked=True),
            observation=dict(server=server_journal, client=client_journal),
        )
        case.verdict.complete()
        record['passed'] = True
    except Exception as error:
        failure = error
        record['failure'] = str(error)
        case.diagnostic_screenshot()
    finally:
        case.cleanup()
        record['runtimeCleanupErrors'] = runtime.close()
    record['artifactDir'] = str(runtime.directory)
    record['checks'] = list(case.verdict.results.values())
    cleanup_errors = record.get('runtimeCleanupErrors', []) + record.get('cleanupErrors', [])
    execution = scenario_result('loot-hosts', 'gui', record, runtime)
    return execution.finish(failure, cleanup_errors)
