"""通过真实玩家开箱取物与真实考古笔记界面验证 NeoForge Lootr 宿主记账与双端同步。"""
import argparse
from pathlib import Path

from loot_injection.catalog_readback import expression
from loot_injection.run import add_session_arguments, session
from probelib.cases import Case
from probelib.definition import LaunchNeeds, ScriptModule, WITH_CLIENT
from probelib.execution import PASSED, ExecutionResult, write_json
from probelib.scenes import ARENA_POSITION, ARENA_ROTATION, build_scene, load_area, move_player
from probelib.verdicts import Check, wait_for


CHEST_TABLE = 'minecraft:chests/ancient_city'
CHEST_POS = (0, 100, 1)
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
    opened = Check('lootr-real-open', '右键开箱，取出一枚金锭后复用同一空库存', '签名余量、库存身份与服务端背包')
    synced = Check('lootr-journal-sync', 'Lootr 开箱解锁目标表与金锭签名并同步至真实笔记界面', '双端笔记状态与活动界面')
    record = dict(name='loot-hosts', phase='prepare', requiredChecks=[opened.id, synced.id],
                  actions=[], assertions=[], screenshots=[])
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
        with case.step(opened, label='放置并对准 Lootr 箱子', purpose='setup') as setup:
            setup['after'] = case.action('server', expression('placeLootrChest', *CHEST_POS, CHEST_TABLE, 125))
            case.equal('实际放置的 Lootr 箱子', setup['after']['block'], 'lootr:lootr_chest')
            move_player(case, ARENA_POSITION, ARENA_ROTATION)
            case.action('client', 'Probe.closeScreen()')
            wait_for(lambda: client.evaluate(expression('lootClientBlockTarget', *CHEST_POS)), bool)

        with case.step(opened, label='右键打开 Lootr 箱子', frames=('lootr-container',)):
            case.action('client', 'Probe.use()', path='client-key')
            wait_for(lambda: client.evaluate('Probe.ready()'),
                     lambda state: bool(state['screen'] and 'ContainerScreen' in state['screen']))
            case.screenshot('lootr-container')

        inventory = expression('lootrInventory', *CHEST_POS)
        with case.step(opened, synced, label='快捷取物并重新读取个人库存') as take:
            before = take['before'] = server.evaluate(inventory)
            clicks = case.action('client', 'Probe.lootClientQuickTakeChest()')
            case.action('client', '(Probe.client().player.closeContainer(), Probe.closeScreen())')
            gold_count = case.expect(
                '等待服务端背包收到金锭', lambda: server.evaluate(expression('inventoryCount', EXPECTED_ITEM)),
                lambda count: count > 0, expected='> 0',
            )
            after = take['after'] = server.evaluate(inventory)
            case.check(
                opened, dict(quickMoves=clicks, goldCount=gold_count, contents=before['items'],
                             remaining=before['remaining'], inventoryId=after['inventoryId'], emptied=after['items']),
                dict(quickMoves=1, goldCount=1, contents={EXPECTED_ITEM: 1}, remaining={EXPECTED_SIG: 1},
                     inventoryId=before['inventoryId'], emptied={}),
                observation=dict(before=before, after=after),
            )

        with case.step(synced, label='核对库存来源日志和客户端解锁', frames=('lootr-journal',)):
            case.action('client', 'Probe.openJournal()', path='client-key')
            wait_for(lambda: client.evaluate('Probe.ready()'),
                     lambda state: (state['screen'] or '').endswith('ArchaeologyJournalScreen'))
            journal = expression('journal', CHEST_TABLE)
            server_journal = server.evaluate(journal)
            client_journal = case.expect(
                '客户端同步 Lootr 战利品表解锁与金锭记录', lambda: client.evaluate(journal),
                lambda state: state['unlocked'] and state['items'].get(EXPECTED_SIG, {}).get('unlocked') is True,
                expected={'unlocked': True, 'item': EXPECTED_SIG},
            )
            case.screenshot('lootr-journal')
            case.check(
                synced,
                dict(
                    serverUnlocked=server_journal['unlocked'],
                    serverGoldCount=server_journal['items'].get(EXPECTED_SIG, {}).get('count'),
                    acquisitions=[(log['id'], log['actual']) for log in server_journal['logs']],
                    clientUnlocked=client_journal['unlocked'],
                    clientGoldUnlocked=client_journal['items'][EXPECTED_SIG]['unlocked'],
                ),
                dict(serverUnlocked=True, serverGoldCount=1, clientUnlocked=True, clientGoldUnlocked=True,
                     acquisitions=[(before['generation'], {EXPECTED_SIG: 1})]),
                observation=dict(server=server_journal, client=client_journal),
            )
        case.verdict.complete()
        record['status'] = PASSED
    except Exception as error:
        failure = error
        record['failure'] = str(error)
        case.diagnostic_screenshot()
    finally:
        case.close_session()
    record['artifactDir'] = str(runtime.directory)
    record['checks'] = list(case.verdict.results.values())
    return ExecutionResult(record, 'gui').finish(failure)
