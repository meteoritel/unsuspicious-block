"""Recover committed scenarios for vanilla chest entries after one world restart."""
from math import isclose

from loot_injection.observation import cache_logs, commit_scenario, install_observers, open_table, read_selected, selected_entry
from loot_injection.observation_relics import sync_actor
from loot_injection.run import SOURCE, expression


BURIAL = 'minecraft:chests/buried_treasure'
CITY = 'minecraft:chests/ancient_city'
SCENARIOS = ((BURIAL, 'SPECIFIC', 0.25), (CITY, 'NATURAL', 0.75))
TABLES = tuple(table for table, _, _ in SCENARIOS)


def same_probability(left, right):
    return left['kind'] == right['kind'] and all(
        isclose(before, after, rel_tol=0, abs_tol=1e-12)
        for before, after in zip(left['range'], right['range'], strict=True))


def same_items(left, right):
    return left.keys() == right.keys() and all(same_probability(value, right[item]) for item, value in left.items())


def call_probabilities(calls):
    return {tuple(tuple(sorted(site.items())) for site in call['path']): call['probability'] for call in calls}


def same_children(left, right):
    if left.keys() != right.keys():
        return False
    for table, before in left.items():
        after = right[table]
        if not same_probability(before['probability'], after['probability']):
            return False
        if not same_items(call_probabilities(before['calls']), call_probabilities(after['calls'])):
            return False
    return True


def observe_restoration(case, record, *, relics):
    before = record['before'] = {}
    restored = record['restored'] = {}
    for table, environment, luck in SCENARIOS:
        name = table.rsplit('/', 1)[1]
        open_table(case, table, search=name)
        selected_entry(case, 1)
        read_selected(case, table, 'FULL')
        if environment == 'SPECIFIC':
            sync_actor(case, table)
        page = commit_scenario(case, luck, table=table, capture=name + '-saved')
        selection = case.client.evaluate(expression('observationScenario', table))
        before[table] = {'selection': selection, 'page': page}
        case.equal(f'{table} 保存实际提交的环境', selection['environment'], environment)

    cache_logs(case, 'vanilla-before-restart', tables=TABLES)
    case.restart_server()
    install_observers(case)
    case.client.install((SOURCE / 'observation-relics-client.js').read_text(encoding='utf-8'))
    if relics:
        case.server.install((SOURCE / 'observation-relics.js').read_text(encoding='utf-8'))
    for table, environment, luck in SCENARIOS:
        name = table.rsplit('/', 1)[1]
        open_table(case, table, search=name)
        selected_entry(case, 1)
        page = read_selected(case, table, 'FULL', luck=luck)
        selection = case.client.evaluate(expression('observationScenario', table))
        restored[table] = {'selection': selection, 'page': page}
        case.equal(f'{table} 自动恢复已提交环境', selection['environment'], environment)
        for key in ('input', 'luck'):
            case.equal(f'{table} 重启前后 {key} 一致', page[key], before[table]['page'][key])
        case.equal(f'{table} 重启前后物品概率一致', same_items(page['items'], before[table]['page']['items']), True)
        case.equal(f'{table} 重启前后子调用概率一致', same_children(page['children'], before[table]['page']['children']), True)
        case.screenshot(name + '-restored')
    cache_logs(case, 'vanilla-after-restart', tables=TABLES)
