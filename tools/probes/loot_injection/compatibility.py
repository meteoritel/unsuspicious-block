"""一次专服会话校验条件声明、准入、重载和独立确认。"""
import json
import re
import shutil
from time import monotonic

from loot_injection.packages import SOURCE, pack_files
from loot_injection.catalog_readback import BaselineLog, PAGE, collect_pages, expression
from loot_injection.run import bind_order_expectations, contains
from probelib.autojs import ProbeError
from probelib.cases import catalog_generation
from probelib.runtime import digest, write_json
from probelib.verdicts import wait_for


PREFIX = 'usb_loot_probe:archaeology/compat_'
TYPE = 'usb_loot_probe:compat_'
COMPONENT_PHASE = 'confirmation'
PHASES = ['initial', 'reports', 'overlay', 'restore', COMPONENT_PHASE]


def prepare_compatibility(args, expected):
    if not args.fixture or args.rebuild_tables or args.world or args.server_config or args.probability_cache:
        raise ProbeError('条件验收需要 --fixture 和全新世界，重载由阶段驱动')
    if (args.mod or args.mods_dir or args.datapack or args.include_table or args.native_map or args.structure_facts
            or args.spark_seconds or args.spark_cold or args.record_draws or expected['phases'] != PHASES
            or {'client', 'frequency', 'blackboxFixture', 'linkedModUi', 'configuration'} & expected.keys()):
        raise ProbeError('条件验收只使用期望清单列出的有序阶段和隔离资源')
    for name in [*expected['include'], expected['overlay']]:
        if not re.fullmatch(r'[a-z0-9-]+', name):
            raise ProbeError(f'无效夹具目录名 {name}')
    args.datapack.append(SOURCE / 'condition-compat')
    expected['fixtureDatapackGlms'] = True
    expected['loaderOrderedRules'] = True
    expected['loaderOrderedDraws'] = {}
    expected['draws'] = {}
    expected['drawSamples'] = {}
    for name in expected['include']:
        fixture = json.loads((SOURCE / f'{name}.json').read_text(encoding='utf-8'))
        for key in ('tables', 'draws', 'drawSamples', 'loaderOrderedDraws'):
            if key not in fixture:
                continue
            collisions = expected[key].keys() & fixture[key].keys()
            if collisions:
                raise ProbeError(f'夹具目标冲突 {collisions}')
            expected[key].update(fixture[key])
        args.datapack.append(SOURCE / name)
    resources = set()
    modifiers = []
    for pack in [*args.datapack, SOURCE / expected['overlay']]:
        for relative, path in pack_files(pack).items():
            if not relative.startswith('data/') or not relative.endswith('.json'):
                continue
            key = relative.removeprefix('data/')
            data = json.loads(path.read_text(encoding='utf-8'))
            if key == 'neoforge/loot_modifiers/global_loot_modifiers.json':
                if data['replace'] or set(modifiers).intersection(data['entries']):
                    raise ProbeError(f'全局修改器冲突 {pack.name}')
                modifiers.extend(data['entries'])
            elif key in resources:
                raise ProbeError(f'夹具资源冲突 {key}')
            resources.add(key)
    descriptions = 'data/usb_loot_probe/unsuspiciousblock/loot_condition_descriptions'
    overlay = SOURCE / expected['overlay'] / descriptions
    conflicts = [json.loads((overlay / f'conflict_{suffix}.json').read_bytes()) for suffix in ('a', 'b')]
    invalid = json.loads((overlay / 'bad_version.json').read_bytes())
    unknown = json.loads((SOURCE / 'condition-compat' / descriptions / 'unknown.json').read_bytes())
    if conflicts[0] != conflicts[1] or not contains(conflicts[0], dict(
            schema_version=3, condition_type=TYPE + 'invalid', residual=dict(kind='unknown'))):
        raise ProbeError('覆盖包需保留针对同一条件的重复声明冲突')
    if invalid != dict(schema_version=99, condition_type=TYPE + 'version'):
        raise ProbeError('覆盖包需保留不支持的版本 99 声明')
    if not contains(unknown, dict(schema_version=3, condition_type=TYPE + 'unknown', residual=dict(kind='unknown'))):
        raise ProbeError('基础包需保留未知残余条件')
    expected['modifiers'] = modifiers
    for table in expected['tables']:
        namespace, path = table.split(':', 1)
        key = f'{namespace}/loot_table/{path}.json'
        if key not in resources and not (SOURCE / 'fixture/src/main/resources/data' / key).is_file():
            raise ProbeError(f'缺少目标表 {table}')
        if table.startswith(PREFIX):
            entry = SOURCE / 'condition-compat/data' / namespace / 'unsuspiciousblock/loot_invocation_entries' / f'{path}.json'
            invocation = json.loads(entry.read_text(encoding='utf-8'))
            host = {PREFIX + name: name for name in ('fishing', 'brush')}.get(table, 'chest')
            if invocation['table'] != table or invocation['host'] != 'minecraft:' + host:
                raise ProbeError(f'宿主不匹配 {table}')


def install(control):
    for name in ('observe.js', 'compatibility.js'):
        control.install((SOURCE / name).read_text(encoding='utf-8'))


def counters(control):
    return control.evaluate('Probe.compatibilityCounters()')


def changes(before, after):
    if before.keys() != after.keys() or any(after[key] < before[key] for key in before):
        raise ProbeError('夹具计数项缺失或重置')
    return {key: after[key] - before[key] for key in after}


def state(control, tables=()):
    return control.evaluate(expression('compatibilityState', list(tables)))


def pack_snapshot(server):
    packs = server / 'world/datapacks'
    return {file.relative_to(packs).as_posix(): digest(file) for file in packs.rglob('*') if file.is_file()}


def report(runtime, server, command, generation, action):
    directory = server / 'config/unsuspiciousblock/conditions'
    previous = set(directory.glob('*.json'))
    action(f'export-{generation}-{command}', f'usb journal catalog conditions {command}', console=True)
    created = wait_for(lambda: set(directory.glob('*.json')) - previous, bool)
    if len(created) != 1:
        raise ProbeError('同一导出窗口收到多个结果')
    path = created.pop()
    data = json.loads(path.read_text(encoding='utf-8'))
    if data['generation'] != generation or data['truncated'] or data['mode'] != command.split()[0]:
        raise ProbeError(f'报告过期、截断或模式不匹配 {path.name}')
    shutil.copyfile(path, runtime.directory / path.name)
    return path.name, data


def compare_positions(before, after):
    def index(report_data):
        rows = {}
        for entry in report_data['entries']:
            if not entry['table'].startswith(PREFIX):
                continue
            key = entry['table'], entry['position'], entry['type']
            if key in rows:
                raise ProbeError(f'报告定位键重复 {key}')
            rows[key] = entry
        return rows

    old, new = index(before), index(after)
    differences = []
    for key in sorted(old.keys() | new.keys()):
        if key not in old:
            reason = 'added'
        elif key not in new:
            reason = 'removed'
        elif not old[key]['stable'] or not new[key]['stable']:
            reason = 'incomparable'
        elif old[key]['digest'] != new[key]['digest']:
            reason = 'instance'
        elif old[key] == new[key]:
            continue
        elif old[key]['origin'] != new[key]['origin']:
            reason = 'origin'
        else:
            reason = 'decision'
        differences.append(dict(position=list(key), change=reason))
    return differences


def verify_compatibility(runtime, server, expected, result, overlay_input):
    settings = server / 'config/unsuspiciousblock/condition-trust.json'
    log = BaselineLog(server)
    started = monotonic()
    control = runtime.start('server', wait_for_tick=True)
    install(control)
    client = runtime.start('client')
    with runtime.metrics.measure('client.playerReady'):
        wait_for(lambda: client.evaluate('Probe.ready()'), lambda row: row['player'], timeout=100)
    result['activeOrder'] = bind_order_expectations(control, expected)
    current = wait_for(lambda: catalog_generation(control), lambda value: value > 0, timeout=150)
    result['startupSeconds'] = monotonic() - started
    records = result['phases'] = {}
    assertions = result['assertions'] = []
    actions = result['actions'] = {}
    specs = expected['tables']
    reload_targets = {table: wanted for table, wanted in specs.items() if table.startswith(PREFIX)}
    reports = {}

    def action(key, code, *, console=False):
        if key in actions:
            raise ProbeError(f'重复动作 {key}')
        record = actions[key] = dict(phase=phase, generation=current, command=code)
        start = monotonic()
        try:
            return runtime.console.command(code) if console else control.action(key, code)
        finally:
            record['elapsed'] = monotonic() - start

    for phase in expected['phases']:
        started = monotonic()
        stage = records[phase] = dict(generation=current, files=[])

        def check(label, actual, wanted, table=None, position=None, *, blocked=None, critical=False):
            passed = blocked is None and contains(actual, wanted)
            status = 'pass' if passed else 'fail'
            reason = '' if passed else f'{label} 实测与预期不符'
            if blocked is not None:
                status, reason = 'blocked', blocked
            assertions.append(dict(id=label, phase=phase, generation=current, actual=actual,
                                   expected=wanted, passed=passed, table=table, position=position,
                                   evidence=['result.json', *stage['files']],
                                   status=status, reason=reason))
            if critical and not passed:
                raise ProbeError(f'{phase}: {label}，已停止后续动作')

        def export(name, command):
            filename, data = report(runtime, server, command, current, action)
            stage['files'].append(filename)
            stage[name] = filename
            return data

        def quiet(label, delta, allowed=()):
            restricted = {key: count for key, count in delta.items() if key not in allowed}
            check(label, restricted, dict.fromkeys(restricted, 0), critical=True)

        if phase == 'initial':
            stage['loaded'] = counters(control)
            targets = list(specs)
            stage['initial'] = wait_for(lambda: state(control, targets), lambda row: row['ready'], timeout=150)
            check('C1/locked', stage['initial']['unlocked'], dict.fromkeys(targets, False))
            previous = stage['loaded']
            windows = stage['unlockWindows'] = []
            for index in range(0, len(targets), PAGE):
                window = action(f'unlock-{index}', expression('compatibilityUnlock', targets[index:index + PAGE]))
                windows.append(window)
                quiet(f'C1/between/{index}', changes(previous, window['before']))
                previous = window['after']
            stage['unlocked'] = previous
            check('C1/unlocked', state(control, targets)['unlocked'], dict.fromkeys(targets, True), critical=True)
        elif phase == 'reports':
            check('R2/player', control.evaluate('Probe.compatibilityCanExport()'), False, critical=True)
            stage['draws'] = {}
            for table, drops in expected['draws'].items():
                actual = action('draw-' + table, expression('lootInjectionDraw', table))
                stage['draws'][table] = actual
                check('S2/draw/' + table, actual, drops, table)
            stage['samples'] = {}
            for table, spec in expected['drawSamples'].items():
                counts = action('sample-' + table, expression('lootInjectionDrawSamples', table, 0,
                                                              spec['draws'], spec.get('tool')))
                stage['samples'][table] = counts
                intervals = spec['counts']
                check('S2/samples/' + table, counts.keys() == intervals.keys() and sum(counts.values()) == spec['draws']
                      and all(low <= counts[key] <= high for key, (low, high) in intervals.items()), True, table)
            before = counters(control)
            observation = expression('compatibilityDraws', PREFIX + 'glm')
            stage['priorDraws'] = control.evaluate(observation)
            stage['real'] = action('real-glm', expression('lootInjectionDraw', PREFIX + 'glm'))
            stage['observed'] = control.evaluate(observation)
            check('C4/passive', sum(stage['observed'].values()) - sum(stage['priorDraws'].values()), 1, PREFIX + 'glm')
            stage['realWindow'] = changes(before, counters(control))
            check('C4/real', stage['realWindow'], {'apply': 1})
            check('C4/result', 'minecraft:amethyst_shard:1' in stage['real'], True)
            shared = action('shared-pool', expression('lootInjectionDrawSamples', PREFIX + 'model', 0, 64))
            stage['shared'] = shared
            stage['referenceDraws'] = action(
                'reference-draws', expression('lootInjectionDrawSamples', PREFIX + 'references', 0, 64))
            both = sum(count for drops, count in shared.items() if 'minecraft:feather:' in drops)
            check('D4/query', all('minecraft:diamond:' not in drops and 'minecraft:quartz:1' in drops
                                  for drops in shared), True, PREFIX + 'model')
            check('D4/joint', 0 < both < 64 and all(('minecraft:feather:' in drops) == ('minecraft:bone:' in drops)
                                                     for drops in shared), True, PREFIX + 'model')
            before = counters(control)
            stage['before'] = state(control, specs)
            stage['resources'] = pack_snapshot(server)
            for name, command in [('all', 'report'), ('preview', 'preview'), ('table', 'report table ' + PREFIX + 'model'),
                                  ('type', 'report type ' + TYPE + 'chance'), ('empty', 'report type ' + TYPE + 'absent')]:
                reports[name] = export(name, command)
                check('R1/digest/' + name, reports[name]['resource_digest'], stage['before']['hash'], critical=True)
            quiet('R2/read_only', changes(before, counters(control)))
            check('R3/state', state(control, specs), stage['before'], critical=True)
            check('R3/resources', pack_snapshot(server) == stage['resources'], True, critical=True)
            check('R3/observed', control.evaluate(observation) == stage['observed'], True, critical=True)
            check('R1/no_match', reports['empty'], dict(entries=[], measurements=[], declarations=[], trials=[]))
            check('R2/redaction', 'probe-secret-sentinel' in json.dumps(reports), False)
            entries = reports['all']['entries']
            for name, field, match in [('table', 'table', PREFIX + 'model'), ('type', 'type', TYPE + 'chance')]:
                filtered = [entry for entry in entries if entry[field] == match]
                check('R1/' + name, reports[name]['entries'], filtered)
                check('R1/nonempty/' + name, bool(filtered), True)
            check_initial(check, entries, reports['preview'], reports['all']['measurements'])
        elif phase in ('overlay', 'restore'):
            if phase == 'overlay':
                action('arm', expression('compatibilityFailure', True))
                write_json(settings, expected['trust'])
                overlay = expected['overlay']
                prepared = runtime.directory / overlay
                shutil.copytree(SOURCE / overlay, prepared)
                stage['overlayFiles'] = {file.relative_to(prepared).as_posix(): digest(file)
                                         for file in prepared.rglob('*') if file.is_file()}
                if stage['overlayFiles'] != overlay_input['files']:
                    raise ProbeError('覆盖包与启动计划不一致')
                prepared.rename(server / 'world/datapacks' / overlay)
                command = 'reload'
            else:
                action('disarm', expression('compatibilityFailure', False))
                write_json(settings, dict(schema_version=1, allow=[]))
                command = 'datapack disable "file/' + expected['overlay'] + '"'
            stage['beforeReload'] = counters(control)
            reload_start = monotonic()
            action('reload-' + phase, command, console=True)
            current = wait_for(lambda: catalog_generation(control), lambda value: value > current, timeout=150)
            stage['reloadSeconds'] = monotonic() - reload_start
            stage['generation'] = current
            runtime.install('server')
            install(control)
            stage['afterReload'] = counters(control)
            stage['loading'] = changes(stage['beforeReload'], stage['afterReload'])
            quiet('C3/load', stage['loading'], [key for key in stage['loading'] if key.startswith('params/')])
        elif phase == COMPONENT_PHASE:
            before = counters(control)
            captured = action('confirmation', 'Probe.compatibilityConfirmation()')
            stage['events'] = captured
            quiet('E3/isolated', changes(before, counters(control)))
            check_confirmation(check, captured)

        if phase in ('initial', 'overlay', 'restore'):
            targets = specs if phase == 'initial' else reload_targets
            baseline = stage['unlocked'] if phase == 'initial' else stage['afterReload']
            stage['beforeWarm'] = state(control, targets)
            if phase == 'restore':
                prior = str(records['overlay']['generation'])
                check('D2/stale', action('stale', expression('compatibilityStale', PREFIX + 'trial', prior)),
                      'STALE_HASH', PREFIX + 'trial', critical=True)
            packs = stage['beforeWarm']['packs']
            base, high = 'file/condition-compat', 'file/' + expected['overlay']
            check('D5/packs', all('file/' + pack in packs for pack in ['condition-compat', *expected['include']])
                  and ((high in packs and packs.index(high) > packs.index(base)) if phase == 'overlay' else high not in packs),
                  True, critical=True)
            stage['order'] = control.evaluate('Probe.lootInjectionActiveOrder()')
            check('S1/modifiers', sorted(rule for rule in stage['order'] if rule in expected['modifiers']),
                  sorted(expected['modifiers']), critical=True)
            action('warm-' + phase, expression('compatibilityWarm', list(targets)))
            collecting = monotonic()
            rows = stage['tables'] = collect_pages(control, targets, stage, mode='compatibility', generation=current)
            stage['collectionSeconds'] = monotonic() - collecting
            log.collect(targets, rows)
            stage['window'] = changes(baseline, counters(control))
            permitted = {'params/missing'} if phase == 'overlay' else set()
            if phase == 'overlay':
                permitted.update(f'{operation}/{mode}' for operation in ('params', 'test', 'success', 'failure')
                                 for mode in ('permit', 'exception', 'undeclared'))
            quiet('C1/prewarm', stage['window'], permitted)
            for table, wanted in targets.items():
                check('S2/' + table, rows[table], wanted, table)
                calls = rows[table]['calls']
                check('S1/calls/' + table, len({(site['source'], site['position']) for site in calls
                                                if site['position'] and site['target']}), len(calls), table)
            check_model(check, rows)
            before = counters(control)
            table = PREFIX + 'model'
            if control.evaluate('Probe.compatibilityHasOnlinePlayer()'):
                requested = monotonic()
                outcome = stage['request'] = action(
                    'request-' + phase, expression('compatibilityOnlineScenario', table, 2, True))
                accepted = outcome in ('QUEUED', 'CACHE_HIT')
                check('C1/request', accepted, True, table)
                if accepted:
                    stage['scenario'] = wait_for(
                        lambda: control.evaluate(expression('compatibilityOnlineScenario', table, 2, False)),
                        lambda reading: reading is not None, timeout=120)
                    stage['requestSeconds'] = monotonic() - requested
                check('C1/scene', stage.get('scenario'), dict(apple=1, luck=2, generation=str(current), table=table),
                      table, blocked=None if accepted else str(outcome))
            else:
                check('C1/scene', None, dict(apple=1, luck=2, generation=str(current), table=table),
                      table, blocked='需要服务端玩家列表中真实连接的 UsbProbe；FakePlayer 不具备发布资格')
            stage['requestWindow'] = changes(before, counters(control))
            quiet('C3/no_replay', stage['requestWindow'])
            after = state(control, targets)
            for key in ('hand', 'health', 'unlocked', 'generation'):
                check('C4/' + key, after[key], stage['beforeWarm'][key], critical=True)
            if phase != 'initial':
                reports[phase] = export('report', 'report')
                check('D5/digest', reports[phase]['resource_digest'], after['hash'], critical=True)
                stage['changes'] = compare_positions(reports['all'], reports[phase])
                check_reload(check, phase, reports[phase], stage, expected['estimatedTrial'])
            if phase == 'overlay':
                filtered = export('trial-table', 'report table ' + PREFIX + 'trial')
                hits = [row for row in reports[phase]['trials'] if row['status'] == 'estimated']
                check('C2/shared_digest', sorted({row['table'] for row in hits}),
                      [PREFIX + 'invalid', PREFIX + 'trial'])
                check('C2/distinct_sites', len({row['digest'] for row in hits}), 1)
                check('C2/filtered', sorted({row['table'] for row in filtered['trials']}), [PREFIX + 'trial'])
                check('C2/placeholder', all(row['querySource'] == 'placeholder' and
                                            row['query'] == 'neoforge:unknown_loot_table' for row in hits), True)
                delta = stage['window']
                check('C1/allowed', delta['success/permit'] > 0, True)
                check('C2/failures', delta['failure/exception'] > 0 and delta['test/undeclared'] > 0, True)
            check('C3/glm', stage['window']['apply'], 0)
        stage['generation'] = current
        stage['elapsed'] = monotonic() - started
        write_json(runtime.directory / 'result.json', result)

    failed = [entry['id'] for entry in assertions if entry['status'] == 'fail']
    blocked = [dict(id=entry['id'], phase=entry['phase'], reason=entry['reason'])
               for entry in assertions if entry['status'] == 'blocked']
    if blocked:
        result['incompleteCoverage'] = blocked
    if failed:
        raise AssertionError(f'条件兼容断言失败 {failed}')
    if blocked:
        raise ProbeError('条件兼容存在未覆盖项，见 result.json 的 incompleteCoverage')
    result['passed'] = True


def check_model(check, rows):
    model = rows[PREFIX + 'model']['items']
    check('D4/zero', 'minecraft:coal' not in model or model['minecraft:coal'] == [0, 0], True, PREFIX + 'model')
    check('D3/model', rows[PREFIX + 'model']['items'], {
        'minecraft:feather': [.25, .25], 'minecraft:bone': [.25, .25], 'minecraft:amethyst_shard': [.25, .25],
        'minecraft:book': [-1, -1], 'minecraft:paper': [-1, -1],
        'minecraft:emerald': [.25, .25], 'minecraft:lapis_lazuli': [.25, .25],
        'minecraft:diamond': [0, 0], 'minecraft:quartz': [1, 1], 'minecraft:copper_ingot': [1, 1], 'minecraft:gold_ingot': [1, 1]})
    check('S3/shared', rows[PREFIX + 'references']['items'], {
        'minecraft:diamond': [.25, .25], 'minecraft:emerald': [.25, .25]})


def check_initial(check, entries, preview, measurements):
    custom = [row for row in entries if row['table'].startswith(PREFIX)]
    chances = [row for row in custom if row['type'] == TYPE + 'chance']
    positions = [row['position'] for row in chances if row['table'] == PREFIX + 'model']
    check('S1/positions', [any(part in position for position in positions)
                           for part in ('/pools/', '/entries/', '/functions/')], [True, True, True])
    shared = [row for row in chances if '/reference/' in row['position']]
    check('S3/diamond', [len({row['position'] for row in shared}), len({row['digest'] for row in shared})], [2, 1])
    for reason in ('cycle', 'missing', 'depth_limit'):
        check('S3/' + reason, any(row['reason'] == reason and row['table'] == PREFIX + 'references'
                                  for row in custom), True, PREFIX + 'references')
    check('S3/spi', any(row['admission'] == 'CONFLICT' for row in custom), True)
    check('C1/untrusted', any(row['admission'] == 'UNTRUSTED' for row in custom), True)
    check('C3/closed', any(row['replay'] == 'no_isolation' for row in custom), True)
    check('D1/legacy', any(row['reason'] == 'legacy_scope_only' for row in custom), True)
    check('D4/bad_values', sum(row['reason'].startswith('binding_failed') for row in chances), 3)
    check('D4/array', any(row['reason'].endswith(':multiple') for row in custom), True)
    actions = {entry['migration']['action'] for entry in preview['entries']
               if entry['table'].startswith(PREFIX) and 'migration' in entry}
    for action in ('keep_description', 'keep_v2_config', 'confirm_pure_scope_or_unknown', 'confirm_independent_chance', 'repair_binding'):
        check('R3/' + action, action in actions, True)
    # 模型表先用真实箱体向探针玩家展开，已记录的宿主事实绑定了 THIS_ENTITY。
    for table, actor, tool, entity, attacker in [('model', 'PLAYER', 'ABSENT', 'PRESENT', 'ABSENT'),
                                                ('fishing', 'FISHING_HOOK', 'PRESENT', 'PRESENT', 'PRESENT'),
                                                ('brush', 'PLAYER', 'ABSENT', 'PRESENT', 'ABSENT')]:
        match = [row for row in measurements if row['table'] == PREFIX + table]
        facts = sorted({(row['actor'], row['tool'], row['this_entity'], row['attacking_entity']) for row in match})
        check('C2/host/' + table, [list(row) for row in facts], [[actor, tool, entity, attacker]], PREFIX + table)


def check_reload(check, phase, report_data, stage, estimated):
    entries = [row for row in report_data['entries'] if row['table'].startswith(PREFIX)]
    trusted = phase == 'overlay'
    origin = 'declaration:v3' if trusted else 'declaration:v2'
    check('D3/chance', sorted({row['origin'] for row in entries if row['type'] == TYPE + 'chance'}), [origin])
    admission = {row['admission'] for row in entries if row['type'] == TYPE + 'trial'}
    def site(row):
        return row['table'], row['position'], row['type'], row['digest']

    sites = {site(row) for row in entries if row['type'] == TYPE + 'trial'}
    trials = [row for row in report_data['trials'] if site(row) in sites]
    check('C2/address', all(row['generation'] == report_data['generation'] and row['address']
                            and row['querySource'] and 0 <= row['hits'] <= row['draws'] for row in trials), True)
    if trusted:
        check('C1/decisions', sorted(admission), sorted(['trusted:probe@1', 'DENIED', 'UNDECLARED', 'FAILED']))
        check('D4/conflict', any(row['reason'] == 'declaration_conflict' for row in entries), True)
        check('D4/version', any(row['reason'] == 'unsupported_version' for row in entries), True)
        check('S4/glm', any(row['position'].startswith('modifier:') and row['origin'] == origin
                            for row in entries), True)
        check('D5/changed', any(row['change'] == 'origin' for row in stage['changes']), True)
        check('C2/outcomes', sorted({row['status'] for row in trials}), ['estimated', 'execution_failed', 'missing_input'])
        for row in entries:
            if row['type'] != TYPE + 'trial' or not row['admission'].startswith('trusted:'):
                continue
            matching = [trial for trial in trials if site(trial) == site(row)]
            if row['table'] == PREFIX + 'references':
                check('C1/short', matching, [], row['table'], row['position'])
                continue
            if (row['table'] == estimated['table'] and row['position'].endswith(estimated['positionSuffix'])
                    or row['table'] == PREFIX + 'invalid'):
                valid = all(trial['status'] == 'estimated' and trial['draws'] > 0 for trial in matching)
            else:
                valid = all(trial['status'] in ('execution_failed', 'missing_input') and trial['draws'] == 0
                            for trial in matching)
            check('C2/samples/' + row['table'] + row['position'], bool(matching) and valid, True,
                  row['table'], row['position'])
    else:
        check('C2/decisions', sorted(admission), ['UNTRUSTED'])
        check('C2/revoked', trials, [])
        check('D5/restored', [row for row in stage['changes'] if row['change'] != 'incomparable'], [])
    check('D2/baseline', stage['tables'][PREFIX + 'model']['items'], {'minecraft:apple': [1, 1]})


def check_confirmation(check, events):
    check('E2/replacement', events['replacement']['removed'] and len(events['replacement']['added']) == 1, True)
    check('E2/copy', events['copied'], dict(added=[], removed=False))
    check('E2/delete', events['deleted'], dict(added=[], removed=True))
    check('E2/components', events['variants'][events['signatureA']], [dict(confirmed=1, quantity=2)])
    for status in ('MISSING_LAYER', 'INCOMPLETE_CHAIN', 'INCOMPLETE_CAPTURE'):
        check('E3/' + status, events[status], [False, False])
    for name in ('short', 'checkpoint', 'partialReadings'):
        check('E2/invariants/' + name, all(
            0 <= row['retained'] <= row['prefix'] <= row['draws'] and
            row['retained'] <= row['confirmed'] <= row['possible'] <= row['draws']
            for layers in events[name].values() for row in layers), True)
    check('E1/seeds', events['stream'], events['moreExploration'])
    check('E1/layer', events['stream'] != events['otherLayer'], True)
    check('E1/late', [events['lateRegistered'], events['lateOnly'], events['joint']], [False, True, True])
    check('E1/next', events['next'], [dict(draws=1, confirmed=1)])
    fields = ['draws', 'confirmed', 'possible', 'quantity', 'prefix', 'retained']
    for key, counts in [('identity:minecraft:stone', [4, 3, 3, 6, 2, 1]),
                        ('group:a', [4, 2, 3, 2, 2, 1]), ('group:b', [4, 1, 3, 2, 0, 0])]:
        layer = events['short'][key][0]
        check('E2/' + key, [layer[field] for field in fields], counts)
        if key.startswith('group:'):
            signature = events['signature' + key[-1].upper()]
            check('E2/' + signature, [events['short'][signature][0][field] for field in fields], counts)
        check('E2/short/' + key, 'confidence' in layer, False)
        checkpoint = events['checkpoint'][key][0]
        check('E2/checkpoint/' + key, checkpoint['draws'], 16)
        check('E2/interval/' + key, 'confidence' in checkpoint, True)
    zero = events['checkpoint']['identity:minecraft:diamond'][0]
    check('E2/zero', zero['confirmed'] == 0 and zero['confidence']['upper'] > 0, True)
    check('E3/coverage', events, dict(shortStatus='SHORT_BATCH', status='COMPLETE', empty='EMPTY_PLAN',
                                      duplicate='DUPLICATE_LAYER', limit='CELL_LIMIT', partial='MISSING_LAYER'))
    check('E3/partial', events['partialReadings']['group:a'], [dict(draws=1, confirmed=1)])
