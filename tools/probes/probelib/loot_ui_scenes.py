"""真实开箱、笔记选表与场景读取。"""
import json

from .scenes import move_player
from .verdicts import wait_for


SCENARIO_IN_FLIGHT = ('pending', 'querying', 'retrieving')


def select_table_via_ui(case, table_id):
    layout = case.stable_layout()
    if not any(n['key'] == 'journal/search' and n['visible'] for n in layout['nodes']):
        case.click('journal/search-toggle')
    case.click('journal/search')
    short_query = table_id.split('/')[-1]
    case.action('client', f'Probe.replaceText({json.dumps(short_query)})')
    wait_for(
        lambda: case.client.evaluate('Probe.layout()'),
        lambda value: any(n['key'] == f'table/{table_id}' and n['visible'] for n in value['nodes']),
        timeout=30,
    )
    case.click(f'table/{table_id}')
    case.click('journal/tab/archaeology')
    return wait_for(
        lambda: case.client.evaluate(f'Probe.lootUiScenarioSnapshot({json.dumps(table_id)})'),
        lambda snap: snap is not None and snap['status'] in ('cached', 'uncomputed', 'pending'),
        timeout=30,
    )


def open_journal_screen(case):
    case.action('client', 'Probe.openJournal()')
    wait_for(
        lambda: case.client.evaluate('Probe.ready()'),
        lambda value: (value['screen'] or '').endswith('ArchaeologyJournalScreen'),
        timeout=30,
    )


def scenario_snapshot(case, table_id):
    return case.client.evaluate(f'Probe.lootUiScenarioSnapshot({json.dumps(table_id)})')


def scenario_label(case, key):
    return case.client.evaluate(
        f'Probe.label("screen.unsuspiciousblock.archaeology_journal.simulation.{key}")'
    )


def settle(case, table_id):
    return wait_for(lambda: scenario_snapshot(case, table_id),
                    lambda snap: snap and snap['status'] not in SCENARIO_IN_FLIGHT, timeout=45)


def invocation(case, table, *, kind, root):
    def ready(snap):
        return (snap and 'naturalEnvironment' in snap and snap['status'] not in SCENARIO_IN_FLIGHT
                and snap['address']['kind'] == kind and snap['address']['root'] == root
                and snap['address']['table'] == table)
    snapshot = wait_for(lambda: scenario_snapshot(case, table), ready, timeout=45)
    return {field: snapshot[field] for field in ('address', 'environment', 'naturalEnvironment')}


def open_and_take_chest(case, block_pos, player_pos, rotation=(0, 22), screenshot_name=None, *, prepare_only=False):
    bx, by, bz = block_pos
    move_player(case, player_pos, rotation)
    case.action('server', 'Probe.lootUiGiveJournal()')
    case.action('client', 'Probe.closeScreen()')
    case.expect('客户端准星命中实箱', lambda: case.client.evaluate(f'Probe.lootUiBlockTarget({bx},{by},{bz})'),
                bool, expected=True, timeout=20)
    case.action('client', 'Probe.use()', path='client-key')
    wait_for(lambda: case.client.evaluate('Probe.screenName()'),
             lambda name: name and name.endswith('ContainerScreen'), timeout=20)
    stacks = None if prepare_only else case.client.evaluate('Probe.lootUiChestStacks()')
    if screenshot_name:
        case.screenshot(screenshot_name)
    case.action('client', 'Probe.lootUiQuickTakeOpenChest()')
    case.action('client', '(Probe.client().player.closeContainer(), Probe.closeScreen())')
    return stacks


def active_control(layout, names):
    match = next((node for node in layout['nodes'] if node['visible'] and node['enabled']
                  and node['kind'] == 'CONTROL' and node['name'] in names), None)
    if match is None:
        raise AssertionError(f'活动布局缺少预期按钮控件: {sorted(names)}')
    return match
