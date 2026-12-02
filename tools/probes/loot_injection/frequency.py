"""Compare journal probabilities with final stacks from the real loot host."""

from itertools import batched
from json import loads
from math import sqrt
from random import Random

from loot_injection.run import SOURCE, expression, rebuild_tables
from probelib.runtime import write_json
from probelib.verdicts import wait_for

GAME_DRAWS = 8192
MIN_SAMPLES = 2048
TOLERANCE = 0.06
CRITICAL_VALUE = 2.576


def draw_counts(control, table, origin, actor, targets, seed):
    random = Random(seed)
    hits = dict.fromkeys(targets, 0)
    for batch in batched((random.randrange(1, 2**48) for _ in range(GAME_DRAWS)), 256):
        draws = control.evaluate(expression('lootFrequencyBatch', table, origin, actor, batch))
        if len(draws) != len(batch):
            raise AssertionError(f'开奖数量不符 {table}: {len(draws)}/{len(batch)}')
        for draw in draws:
            for name, items in targets.items():
                hits[name] += any(item in items or item.partition(':')[0] + ':*' in items for item in draw)
    return hits


def compare(name, expected, actual_hits):
    actual = actual_hits / GAME_DRAWS
    predicted = expected['value']
    variance = actual * (1 - actual) / GAME_DRAWS
    if expected['kind'] == 'Sampled':
        draws = expected['draws']
        if draws < MIN_SAMPLES:
            raise AssertionError(f'{name} 完整样本不足 {draws}/{MIN_SAMPLES}')
        predicted = expected['hits'] / draws
        variance += predicted * (1 - predicted) / draws
    elif expected['kind'] != 'Exact':
        raise AssertionError(f'{name} 缺少数值证据 {expected}')
    margin = CRITICAL_VALUE * sqrt(variance)
    if abs(predicted - actual) + margin > TOLERANCE:
        raise AssertionError(f'{name} 的 99% 差值区间超出容差，发布 {predicted:.4f}，实测 {actual:.4f}，半宽 {margin:.4f}')


def measure(control, table, assumptions, record, excluded=()):
    record['request'] = control.evaluate(expression('lootFrequencyInput', table, assumptions, excluded, True))
    record['measured'] = wait_for(
        lambda: control.evaluate(expression('lootFrequencyInput', table, assumptions, excluded, False)), bool, timeout=100)
    return record['measured']


def observe(runtime, control, table, spec, record):
    control.install((SOURCE / 'frequency.js').read_text(encoding='utf-8'))
    x, y, z = spec['chest']
    commands = [
        'forceload add -16 -16 15 15',
        'gamemode creative UsbProbe',
        f'setblock {x} {y - 1} {z} minecraft:barrier',
        f'tp UsbProbe {x + 0.5} {y} {z + 0.5}',
    ]
    runtime.console.command(*commands)
    wait_for(lambda: control.evaluate('Probe.lootFrequencyPosition()'),
             lambda state: state['origin'] == [x + 0.5, y, z + 0.5], timeout=30)
    runtime.console.command(*spec['setup'])
    native = wait_for(lambda: control.evaluate(expression('lootFrequencyChest', x, y, z)),
                      lambda chest: chest is not None, timeout=15)
    record['chest'] = native
    if native['table'] != table or not native['generated'] or not native['items']:
        raise AssertionError(f'目标箱子未从实际宿主完成抽取 {native}')
    runtime.console.command(f'setblock {x} {y} {z} minecraft:air',
                            f'setblock {x} {y - 1} {z} minecraft:air')
    bx, by, bz = x, y, z
    if 'floorBiome' in spec:
        boundary = control.evaluate(expression('lootFrequencyBoundary', x, y, z, spec['floorBiome'], spec['biome']))
        if boundary is None:
            raise AssertionError('当前群系分界中找不到两个取整方式产生不同结果的已加载坐标')
        bx, by, bz = map(int, boundary)
    runtime.console.command(f'setblock {bx} {by - 1} {bz} minecraft:barrier',
                            f'tp UsbProbe {bx + 0.5} {by} {bz + 0.5}')
    position = wait_for(lambda: control.evaluate('Probe.lootFrequencyPosition()'),
                        lambda state: state['origin'] == [bx + 0.5, by, bz + 0.5] and state['truncate'] == spec['biome']
                        and ('floorBiome' not in spec or state['floor'] == spec['floorBiome']), timeout=30)
    record['position'] = position

    targets = spec['targets']
    hits = draw_counts(control, table, position['origin'], True, targets, spec['seed'])
    record['game'] = {'draws': GAME_DRAWS, 'seed': spec['seed'], 'hits': hits}
    if no_actor := spec.get('withoutActor'):
        absent = draw_counts(control, table, position['origin'], False,
                             {target: targets[target] for target in no_actor}, spec['seed'])
        record['withoutActor'] = absent
        if any(absent.values()) or any(hits[key] == 0 for key in no_actor):
            raise AssertionError(f'{table} 的角色阳性与缺席对照不成立，见 result.json')

    assumptions = spec.get('assumptions', {})
    measured = measure(control, table, assumptions, record)
    for section, expectation in (('items', 'itemKinds'), ('groups', 'groupKinds')):
        for name, kind in spec.get(expectation, {}).items():
            if measured[section][name]['kind'] != kind:
                raise AssertionError(f'{name} 应为 {kind}，实际 {measured[section][name]}')
    for target, count in hits.items():
        section = 'groups' if target.startswith('@') else 'items'
        name = target.removeprefix('@')
        compare(target, measured[section][name], count)
    if excluded := spec.get('excludedSources'):
        scope = record['excluded'] = {}
        filtered = measure(control, table, assumptions, scope, excluded)
        for source in excluded:
            group = filtered['groups'][source]
            if group['kind'] != 'Exact' or group['value'] != 0:
                raise AssertionError(f'停用 {source} 后该组应从计算中排除，实际 {group}')
        scope['actualHits'] = draw_counts(control, table, position['origin'], True, targets, spec['seed'])
        if scope['actualHits'] != hits:
            raise AssertionError(f'{table} 切换笔记计算口径后改变了实际掉落')
    return measured['input']


def verify_reload(runtime, control, table, spec, record):
    """Vary the live datapack with fixed game seeds and compare each new generation."""
    measurements = record['reload'] = []
    world = runtime.directory / 'server/world/datapacks'
    baseline = record['measured']
    targets = spec['targets']
    for variant in spec.get('reload', []):
        path = (world / variant['file']).resolve(strict=True)
        if not path.is_relative_to(world.resolve()):
            raise AssertionError(f'重载夹具不在隔离世界内 {path}')
        data = loads(path.read_text(encoding='utf-8'))
        write_json(path, data | variant['fields'])
        runtime.console.command(*variant.get('commands', []))
        generation = control.evaluate(expression('lootInjection', table))['generation']
        rebuild_tables(runtime, control, 'reload', {table: {}}, generation)
        assumptions = spec.get('assumptions', {})
        row = {'variant': variant['name']}
        measurements.append(row)
        measured = measure(control, table, assumptions, row)
        selected = {name: targets[name] for name in variant.get('compare', [])}
        hits = draw_counts(control, table, record['position']['origin'], True, selected, spec['seed'])
        row['actualHits'] = hits
        if measured['hash'] == baseline['hash']:
            raise AssertionError(f'{variant["name"]} 的表摘要未更新')
        for item, kind in variant.get('itemKinds', {}).items():
            if measured['items'][item]['kind'] != kind:
                raise AssertionError(f'{variant["name"]} 中 {item} 未给出 {kind}')
        for name, count in hits.items():
            section = 'groups' if name.startswith('@') else 'items'
            compare(name, measured[section][name.removeprefix('@')], count)
        baseline = measured
