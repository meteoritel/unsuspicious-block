"""通过真实模组的容器、账本及考古笔记验证联动显示。"""
from collections import Counter

from loot_injection.blackbox_fixture import (
    MOD_BUTTON, assert_grid_reveal, check_search, configure, find_grid_cell, full_page, install_client_observers,
    journal_command, receive_command_message, toggle_source, verify_discovery_toast, verify_intro, wait_reveal,
)
from loot_injection.observation import install_observers, open_chest, open_table
from loot_injection.observation_relics import RING
from loot_injection.run import SOURCE, expression
from probelib.scenes import build_scene
from probelib.verdicts import wait_for


BASELINE_HINT = 'screen.unsuspiciousblock.archaeology_journal.simulation.modifiers.baseline_hint'
PENDING = 'screen.unsuspiciousblock.archaeology_journal.pending_analysis'
FISHING = 'minecraft:gameplay/fishing'


def grid(case):
    return wait_for(lambda: case.client.evaluate('Probe.lootVisibleGrid()'), lambda view: view and view['slots'])


def journal(case, table):
    return case.server.evaluate(expression('journal', table))['items']


def collected(case, table, previous, stacks, source):
    expected = Counter()
    for stack in stacks:
        if stack['item'].startswith(source + ':'):
            expected[stack['item']] += stack['count']
    for item, count in expected.items():
        match = lambda entry: entry['itemId'] == item and entry['type'] == 'SIMILAR_INJECTION' and entry['data'] == source
        before = sum(entry['count'] for entry in previous.values() if match(entry))
        progress = case.expect(f'真实取物更新 {item} 的来源签名', lambda: journal(case, table),
                               lambda values: sum(entry['count'] for entry in values.values()
                                                  if match(entry) and entry['unlocked']) == before + count,
                               expected={'item': item, 'source': source, 'unlocked': True})
        matching = [entry for entry in progress.values() if match(entry)]
        case.equal(f'{item} 的来源签名唯一且累计数符合实际容器份额',
                   (len(matching), matching[0]['count'] - before), (1, count))
    return expected


def equip_ring(case):
    case.server.install((SOURCE / 'observation-relics.js').read_text(encoding='utf-8'))
    case.defer('server', 'Probe.observationClearRing()')
    case.action('client', 'Probe.client().player.getInventory().selected = 0')
    wait_for(lambda: case.server.evaluate('Number(Probe.player().getInventory().selected)'), lambda index: index == 0)
    build_scene(case, f'item replace entity UsbProbe weapon.mainhand with {RING}',
                'execute as UsbProbe run relics relic maximize')
    current = case.action('server', 'Probe.observationEquipHeldRing()')
    case.equal('用于浏览隔离断言的真实戒指已启用 Greed', current['usable'] and current['chance'] > 0, True)
    build_scene(case, 'item replace entity UsbProbe weapon.mainhand with minecraft:air')
    return case.server.evaluate('Probe.observationGreed()')


def cards(case, table, page, wanted):
    visible = grid(case)
    variants = {f'item:{row["signature"]}': row for row in page['variants']}
    slots = {slot['key']: slot for slot in visible['slots']}
    advice = case.client.evaluate(expression('label', BASELINE_HINT))
    result = {}
    for item, card in wanted.items():
        signature = next(key for key, row in variants.items() if row['item'] == item and key in slots)
        slot = slots[signature]
        case.equal(f'{table} 首屏 {item} 的实际卡片', slot['renderedProbability'], card)
        tooltip = case.client.evaluate(expression('lootCellTooltip', signature))
        case.equal(f'{item} 的提示不重复表级说明', tooltip['hasTooltip'] and advice not in tooltip['textLines'], True)
        result[item] = {'slot': slot, 'tooltip': tooltip, 'evidence': variants[signature]['probability']}
    return result


def artifacts_group(case, page, *, estimated_baseline):
    rate = page['groups']['artifacts']
    case.equal('Artifacts 联合概率约为 25%', all(0.15 <= endpoint <= 0.35 for endpoint in rate['range']), True)
    case.equal('Artifacts 使用条件估算的来源分组概率',
               (rate['kind'], rate.get('estimated', False)),
               ('Baseline', True) if estimated_baseline else ('Estimated', False))
    mod = case.client.evaluate(expression('lootSourceName', 'artifacts'))
    source_slot = case.client.evaluate(expression('lootGridSlot', mod))
    source = next(row for row in grid(case)['slots'] if row['index'] == source_slot)
    card = source['renderedProbability']
    case.equal('Artifacts 分组卡片呈现对应估算格式',
               bool(card and card.startswith('≈') and card.endswith('%*' if estimated_baseline else '%')), True)
    case.click({'name': mod})
    members = grid(case)
    case.equal('实际点击进入 Artifacts 来源分组', 'value=artifacts' in members['activeGroup'], True)
    member = next(row for row in members['slots'] if row['unlocked'] and row['key'].startswith('item:'))
    tooltip = case.client.evaluate(expression('lootCellTooltip', member['key']))
    variant = next(row for row in page['variants'] if 'item:' + row['signature'] == member['key'])
    chips = [chip['text'] for row in tooltip['renderedRows'] for chip in row.get('chips', [])]
    case.equal('已收取的 Artifacts 成员 Tooltip 仅有名称、ID、来源、概率和获得数',
               (tooltip['textLines'], len(chips), any(text.isdecimal() and int(text) > 0 for text in chips),
                any('%' in text for text in chips)),
               ([variant['name'], variant['item'], f'类似物品 · {mod}'], 2, True, True))
    case.screenshot('artifacts-source-tooltip')
    back = case.client.evaluate(expression('label', 'screen.unsuspiciousblock.archaeology_journal.tag_group_back_tooltip'))
    case.click({'name': back})
    return {'evidence': rate, 'slot': source, 'member': member, 'tooltip': tooltip}


def relics_mask(case, page, wanted):
    relics = {row['signature']: row for row in page['variants'] if row['item'] in wanted}
    case.equal('具名遗物是按需试抽发现的独立类似物品',
               sorted({row['item'] for row in relics.values()
                if row['probability']['kind'] == 'Sampled' and row['probability']['draws'] >= 128
                and row['signature'].startswith('usb_sig|SIMILAR_INJECTION|')}), sorted(wanted))
    case.equal('查阅前没有实际取得被遮罩的遗物',
               sorted(set(relics).intersection(journal(case, page['id']))), [])
    source = case.client.evaluate(expression('lootSourceName', 'relics'))
    grouped = case.client.evaluate(expression('lootGridSlot', source)) >= 0
    if grouped:
        case.click({'name': source})
    masked = []
    pending = case.client.evaluate(expression('label', PENDING))
    for _ in range(grid(case)['pageCount']):
        for cell in grid(case)['slots']:
            if cell['key'].removeprefix('item:') in relics:
                tooltip = case.client.evaluate(expression('lootCellTooltip', cell['key']))
                case.equal('遗物卡片锁定且提示没有真实名称、ID 或概率',
                           (cell['unlocked'], cell['renderedProbability'],
                            all('relics:' not in line and '%' not in line for line in tooltip['textLines'])),
                           (False, None, True))
                masked.append(cell)
        if not case.action('client', 'Probe.lootUiTurnGridPage(-1)'):
            break
    case.equal(f'活动网格中可检查指定遗物的 {pending} 遮罩',
               sorted(cell['key'].removeprefix('item:') for cell in masked), sorted(relics))
    return masked


def prepare_chests(case, table, expected, record):
    # 在平原收集实际原版和 Artifacts 产物，保留自然场景才可能命中的遗物。
    history = record['discoveryChests'] = []
    for seed in expected['initialSeeds']:
        build_scene(case, 'clear UsbProbe',
                    'item replace entity UsbProbe hotbar.1 with unsuspiciousblock:archaeology_journal')
        before = journal(case, table)
        chest = open_chest(case, table, seed=seed, capture=None)
        history.append(chest)
        collected(case, table, before, chest['opened']['stacks'], 'artifacts')
        seen = {entry['itemId'] for entry in journal(case, table).values() if entry['unlocked']}
        if set(expected['cards']) <= seen and any(item.startswith('artifacts:') for item in seen):
            return
    raise AssertionError('平原实际开箱未收集齐预期的首屏条目和 Artifact')


def verify_relics(case, table, wanted, page, record, ring):
    button = case.client.evaluate(expression('label', MOD_BUTTON))
    advice = case.client.evaluate(expression('label', BASELINE_HINT))
    selector = {'name': button}
    tooltip = case.client.evaluate(expression('lootUiReadControlTooltip', selector))
    case.equal('联动按钮提示只列出未计入来源及表级说明',
               (tooltip['hasTooltip'], tooltip['textLines'].count(advice),
                any('Relics' in line for line in tooltip['textLines'])), (True, 1, True))
    case.screenshot('relics-linkage-tooltip')
    record['linkage'] = tooltip
    record['relicsMasked'] = relics_mask(case, page, wanted)
    by_item = {row['item']: row for row in page['variants'] if row['item'] in wanted}
    locked = by_item[wanted[0]]
    check_search(case, table, locked['item'], locked['name'], expected=False)
    case.equal('装备戒指查阅及试抽前后经验和 nullified_tables 一致',
               case.server.evaluate('Probe.observationGreed()'), ring)
    # 离开查阅后，再用真实箱子获得遗物。
    case.action('server', 'Probe.observationClearRing()')
    build_scene(case, 'fillbiome -8 92 -8 7 108 7 minecraft:beach')
    history = record['relicsChests'] = []
    case.action('client', 'Probe.dismissNotifications()')
    for seed in range(100, 164):
        build_scene(case, 'clear UsbProbe',
                    'item replace entity UsbProbe hotbar.1 with unsuspiciousblock:archaeology_journal')
        before = journal(case, table)
        chest = open_chest(case, table, seed=seed, capture=None)
        history.append(chest)
        loot = [stack for stack in chest['opened']['stacks'] if stack['item'] in by_item]
        if loot:
            discovery = by_item[loot[0]['item']]
            record['relicToast'] = verify_discovery_toast(case, discovery['item'], discovery['name'])
            counts = collected(case, table, before, chest['opened']['stacks'], 'relics')
            open_table(case, table, search=record['search'])
            case.screenshot('relics-after-real-take')
            return discovery, counts[discovery['item']]
    raise AssertionError('沙滩真实开箱未获得 Relics 物品')


def verify_admin_reveal(case, table, wanted, search):
    journal_command(case, 'reset ' + table)
    wait_reveal(case, table, unlocked=False, all_items=False, empty=True)
    journal_command(case, 'unlock tables ' + table)
    wait_reveal(case, table, unlocked=True, all_items=False, empty=True)
    page = full_page(case, table, search=search)
    relic = next(row for row in page['variants'] if row['item'] in wanted)
    relic_key = 'item:' + relic['signature']
    assert_grid_reveal(case, relic_key, False)
    group = find_grid_cell(case, lambda cell: cell['key'].startswith('group:') and 'artifacts' in cell['key'])
    assert_grid_reveal(case, group['key'], False)
    case.action('client', 'Probe.dismissNotifications()')
    journal_command(case, 'unlock items ' + table)
    wait_reveal(case, table, unlocked=True, all_items=True, empty=True)
    receive_command_message(case, 'unlock.items.success', table)
    assert_grid_reveal(case, relic_key, True)
    assert_grid_reveal(case, group['key'], True)
    verify_intro(case, relic['signature'], relic['name'], 0)
    case.equal('真实模组场景管理揭示不触发逐物 Toast', case.client.evaluate('Probe.lootItemUnlockToasts()'), [])
    case.screenshot('linked-mod-admin-reveal')


def run(case, table, expected, record):
    install_observers(case)
    install_client_observers(case)
    case.own_scene()
    build_scene(case, 'gamerule doMobSpawning false', 'weather clear',
                'item replace entity UsbProbe hotbar.1 with unsuspiciousblock:archaeology_journal')
    prepare_chests(case, table, expected, record)
    relics = expected.get('relics', [])
    ring = equip_ring(case) if relics else None
    page = full_page(case, table, search=expected['search'])
    record.update(page=page, ringBefore=ring, progress=journal(case, table), search=expected['search'])
    record['cards'] = cards(case, table, page, expected['cards'])
    record['artifactsGroup'] = artifacts_group(case, page, estimated_baseline=bool(relics))
    case.screenshot('linked-mod-table')
    if relics:
        discovery, count = verify_relics(case, table, relics, page, record, ring)
        build_scene(case, 'op UsbProbe')
        wait_for(lambda: case.client.evaluate('Probe.client().player.hasPermissions(2)'), bool)
        journal_command(case, 'unlock tables ' + FISHING)
        wait_reveal(case, FISHING, unlocked=True, all_items=False)
        open_table(case, FISHING, search='gameplay/fishing')
        check_search(case, table, discovery['item'], discovery['name'], expected=True)
        relics_scripts = (SOURCE / 'observation-relics.js',)
        previous = configure(case, extra_server_scripts=relics_scripts, blackbox_probing_enabled=False)
        restored = full_page(case, table, search=expected['search'], after=previous)
        button = case.client.evaluate(expression('label', MOD_BUTTON))
        case.click({'name': button})
        off = toggle_source(case, 'relics', table, lambda row: row['input'] != restored['input'])
        case.equal('实际停用 Relics 后熟鳕鱼与 Artifacts 分组恢复普通读数',
                   (off['items']['minecraft:cooked_cod'], off['groups']['artifacts']['kind']),
                   ({'kind': 'Exact', 'range': [0.75, 0.75]}, 'Estimated'))
        record['relicsOff'] = off
        case.equal('关闭试抽并排除 Relics 后场景没有该来源候选',
                   any(row['signature'] == discovery['signature'] for row in off['variants']), False)
        verify_intro(case, discovery['signature'], discovery['name'], count)
        case.screenshot('linked-mod-collected-without-probe')
        case.action('client', expression('observationResetControls', table))
        configure(case, extra_server_scripts=relics_scripts, blackbox_probing_enabled=True)
        build_scene(case, 'fillbiome -8 92 -8 7 108 7 minecraft:plains')
        verify_admin_reveal(case, table, relics, expected['search'])
