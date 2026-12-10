"""Use the equipped Relics ring and its nullification metric to observe Greed."""
from math import ceil, log, log1p
from random import Random

from loot_injection.observation import DRAW_BATCH, SEED, open_table, read_selected, selected_entry
from loot_injection.run import SOURCE, expression
from probelib.scenes import build_scene
from probelib.verdicts import wait_for


RING = 'relics:ring_of_the_seven_deadly_sins'
LABEL = 'screen.unsuspiciousblock.archaeology_journal.simulation.'


def sync_actor(case, table, *, environment=None):
    query = lambda: case.client.evaluate(expression('observationScenario', table))
    case.click('journal/tab/scenario')
    label = case.client.evaluate(expression('label', LABEL + 'probe.button'))
    case.click({'name': label})
    current = wait_for(query, lambda value: value and not value['pending']
                       and (value['notes'] if environment is None else value['environment'] == environment)
                       and value['status'] in ('UNCOMPUTED', 'PENDING', 'CACHED'), timeout=45)
    if current['status'] == 'UNCOMPUTED':
        label = case.client.evaluate(expression('label', LABEL + 'calculate'))
        case.click({'text': label})
    return current, read_selected(case, table, 'FULL')


def observe_greed(case, record, table, swords):
    case.server.install((SOURCE / 'observation-relics.js').read_text(encoding='utf-8'))
    case.defer('server', 'Probe.observationClearRing()')
    open_table(case, table, search=table.split(':', 1)[1])
    selected_entry(case, 1)
    absent = read_selected(case, table, 'FULL')
    case.action('client', expression('observationResetControls', table))
    case.commands(f'curios replace ring 0 UsbProbe with {RING}')
    locked = wait_for(lambda: case.server.evaluate('Probe.observationGreed()'), bool)
    case.equal('Curios 装备已进入实际栏位', locked['slot'], 'ring')
    case.equal('初始戒指的 Greed 未解锁', locked['usable'], False)
    # Use a new scenario before syncing equipment so there is no prior Greed assumption.
    current, equipped_page = sync_actor(case, table)
    case.equal('服务端回报实际装备和剩余触发条件',
               LABEL + 'probe_equipped_needed' in current['noteKeys'], True)
    case.equal('提示文案实际完成本地化且无占位符泄漏',
               all(note and 'screen.' not in note and '%s' not in note for note in current['notes']), True)
    case.equal('装备读取未替代 Greed 触发判定',
               any('|assumption|greed|' in condition for condition in current['conditions']), False)
    case.equal('装备读取保留父表的剑子表入口', equipped_page['children'], absent['children'])
    case.screenshot('relics-equipped')

    random = Random(SEED)
    seeds = tuple(random.randrange(1, 2**48) for _ in range(DRAW_BATCH))
    swords = list(swords)
    locked_draws = case.server.evaluate(expression('observationGreedDraws', table, seeds, swords))

    case.action('client', 'Probe.closeScreen()')
    case.action('client', 'Probe.client().player.getInventory().selected = 0')
    wait_for(lambda: case.server.evaluate('Number(Probe.player().getInventory().selected)'), lambda index: index == 0)
    build_scene(case, f'item replace entity UsbProbe weapon.mainhand with {RING}',
                'execute as UsbProbe run relics relic maximize')
    unlocked = case.action('server', 'Probe.observationEquipHeldRing()')
    case.equal('Relics 命令解锁实际装备的 Greed', unlocked['usable'] and unlocked['chance'] > 0, True)
    case.commands('item replace entity UsbProbe weapon.mainhand with minecraft:air')
    observed_rate = locked_draws['observedSword'] / locked_draws['draws']
    case.equal('原生宝箱样本包含剑子表产物', observed_rate > 0, True)
    chance_of_clearing_swords = unlocked['chance'] * observed_rate
    max_batches = max(1, ceil(log(0.001) / log1p(-chance_of_clearing_swords) / DRAW_BATCH))
    active_draws = []
    for index in range(max_batches):
        batch = seeds if index == 0 else tuple(random.randrange(1, 2**48) for _ in range(DRAW_BATCH))
        observed = case.server.evaluate(expression('observationGreedDraws', table, batch, swords))
        active_draws.append(observed)
        if observed['clearedSword']:
            break
    record.update(locked=locked, unlocked=unlocked, actor=current, equippedPage=equipped_page,
                  lockedDraws=locked_draws, activeDraws=active_draws)
    case.equal('已装备而未解锁的戒指没有清空实际掉落', locked_draws['cleared'], [])
    cleared = sum(len(batch['cleared']) for batch in active_draws)
    sword_clear = sum(len(batch['clearedSword']) for batch in active_draws)
    case.equal('Greed 的实际 nullified_tables 增量对应最终列表清空数',
               active_draws[-1]['after']['nullified'] - active_draws[0]['before']['nullified'], cleared)
    case.equal('实际清空覆盖先生成剑子表输出的抽取', sword_clear > 0, True)

    open_table(case, table, search=table.split(':', 1)[1])
    selected_entry(case, 1)
    record['activePage'] = read_selected(case, table, 'FULL')
    case.equal('实际 Greed 触发后笔记仍保留同一原生入口', record['activePage']['children'], absent['children'])
    case.screenshot('relics-trigger')
