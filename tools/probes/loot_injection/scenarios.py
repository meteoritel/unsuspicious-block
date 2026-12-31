"""将命名场景与显式参数装配成同一份计划。此阶段只读取输入文件。"""
from argparse import Namespace
from copy import deepcopy
from dataclasses import dataclass, replace
import hashlib
import json
from pathlib import Path
import re
import shutil

from loot_injection.observation_fixture import GUARDED, blackbox_files
from loot_injection.packages import FIXTURE, GLM, SOURCE, describe_pack, install_pack, invocation_files, pack_files, write_files
from probelib.autojs import ProbeError
from probelib.definition import PROBE_ID, LaunchNeeds, ScriptModule, WITH_CLIENT
from probelib.execution import write_json
from probelib.runtime import LOOT_CACHE_PATH, digest


@dataclass(frozen=True, slots=True)
class Preset:
    fixture: bool = False
    pack: str | None = None
    rebuild: bool = False
    track: str | None = None
    mods: tuple[str, ...] = ()
    language: str = 'en_us'
    warm: bool = False


SCENARIO_DIR = SOURCE / 'scenarios'
SCENARIOS = {path.stem: path for path in sorted(SCENARIO_DIR.glob('*.json'))}
SCHEMA = json.loads((SOURCE / 'scenario.schema.json').read_text(encoding='utf-8'))
FIELD_TYPES = {'object': dict, 'array': list, 'string': str, 'boolean': bool}


class FixtureError(ProbeError):
    """断言夹具自相矛盾或缺少必要输入。"""


def _validate_fields(fields, properties, location):
    if not isinstance(fields, dict):
        raise FixtureError(f'{location} 需要 JSON 对象')
    for key, value in fields.items():
        if key not in properties:
            raise FixtureError(f'{location}.{key} 未知字段')
        rule = properties[key]
        kind = rule['type']
        if not isinstance(value, FIELD_TYPES[kind]):
            raise FixtureError(f'{location}.{key} 需要 {kind}')
        if kind == 'array':
            item_type = rule['items']['type']
            for index, item in enumerate(value):
                if not isinstance(item, FIELD_TYPES[item_type]):
                    raise FixtureError(f'{location}.{key}[{index}] 需要 {item_type}')


@dataclass(frozen=True, slots=True)
class ScenarioInput:
    preset: Preset
    expected: dict
    sha256: str


def _rule_ids(rules, location):
    if not isinstance(rules, list):
        raise FixtureError(f'{location} 需要规则数组')
    ids = []
    for index, rule in enumerate(rules):
        if not isinstance(rule, dict) or not isinstance(rule.get('id'), str) or not rule['id'].strip():
            raise FixtureError(f'{location}[{index}].id 需要非空修改器 ID')
        ids.append(rule['id'])
    if len(ids) != len(set(ids)):
        raise FixtureError(f'{location} 修改器 ID 重复')
    return tuple(ids)


def _validate_order_inputs(expected, path):
    tables = expected['tables']
    for table, spec in tables.items():
        if not isinstance(spec, dict):
            raise FixtureError(f'{path}.tables.{table} 需要 JSON 对象')
        if 'rules' in spec:
            _rule_ids(spec['rules'], f'{path}.tables.{table}.rules')
    for table, contributions in expected.get('loaderOrderedDraws', {}).items():
        location = f'{path}.loaderOrderedDraws.{table}'
        if not isinstance(expected.get('draws', {}).get(table), list) or not isinstance(contributions, dict):
            raise FixtureError(f'{location} 需要 draws 基线数组和按修改器声明的增量')
        for modifier, drops in contributions.items():
            if not modifier.strip() or not isinstance(drops, list) or not all(isinstance(s, str) for s in drops):
                raise FixtureError(f'{location} 需要修改器 ID 与掉落字符串数组')
    for table, outcomes in expected.get('orderedTables', {}).items():
        location = f'{path}.orderedTables.{table}'
        if table not in tables or not isinstance(outcomes, list) or not outcomes:
            raise FixtureError(f'{location} 需要已声明的表和非空顺序变体数组')
        orders = set()
        members = None
        for index, outcome in enumerate(outcomes):
            variant = f'{location}[{index}]'
            if not isinstance(outcome, dict) or not isinstance(outcome.get('items'), dict):
                raise FixtureError(f'{variant}.items 需要 JSON 对象')
            drops = outcome.get('worldDraw')
            if not isinstance(drops, list) or not all(isinstance(s, str) for s in drops):
                raise FixtureError(f'{variant}.worldDraw 需要掉落字符串数组')
            order = _rule_ids(outcome.get('rules'), f'{variant}.rules')
            if not order or order in orders:
                raise FixtureError(f'{variant}.rules 需要非空且不重复的修改器顺序')
            if members is not None and set(order) != members:
                raise FixtureError(f'{variant}.rules 与首个变体的修改器集合不一致')
            members = set(order)
            orders.add(order)


def read_scenario(path: Path) -> ScenarioInput:
    """解析场景控制字段，保留各观察面的原生期望结构。"""
    raw = path.read_bytes()
    try:
        expected = json.loads(raw)
    except json.JSONDecodeError as error:
        raise FixtureError(f'{path}:{error.lineno} {error.msg}') from error
    _validate_fields(expected, SCHEMA['properties'], path)
    if not expected.get('tables'):
        raise FixtureError(f'{path}.tables 至少需要一张待观察的表')
    _validate_order_inputs(expected, path)
    expected.pop('$schema', None)
    launch = expected.pop('launch', {})
    _validate_fields(launch, SCHEMA['properties']['launch']['properties'], f'{path}.launch')
    preset = Preset(mods=tuple(launch.pop('mods', ())), **launch)
    if preset.pack is not None and not PROBE_ID.fullmatch(preset.pack):
        raise FixtureError(f'{path}.launch.pack 需要数据包目录名')
    if 'frequency' in expected and 'client' not in expected:
        raise FixtureError(f'{path}.frequency 需要 client 观察面')
    return ScenarioInput(preset, expected, hashlib.sha256(raw).hexdigest())


@dataclass
class Scenario:
    options: Namespace
    needs: LaunchNeeds
    expected: dict
    frequency: dict
    mods: tuple[Path, ...]
    generated: dict
    plan: dict

    def install(self, runtime):
        args = self.options
        server = runtime.directory / 'server'
        packs = server / 'world/datapacks'
        if args.server_config:
            shutil.copytree(args.server_config, server / 'config', dirs_exist_ok=True,
                            ignore=shutil.ignore_patterns('autojs.json'))
        if args.probability_cache:
            shutil.copytree(args.probability_cache, server / 'world' / LOOT_CACHE_PATH)
        for source in args.datapack:
            install_pack(source, packs / source.name)
        for name, files in self.generated.items():
            write_files(packs / name, files)
        if 'phases' in self.expected:
            write_json(server / 'config/unsuspiciousblock/condition-trust.json', dict(schema_version=1, allow=[]))
            write_json(server / 'world/serverconfig/unsuspiciousblock-loot-tracking.json',
                       dict(schema_version=1, blackbox_probing_enabled=True, blackbox_probing_blacklist=[]))
        packaged = {file.relative_to(packs).as_posix(): digest(file)
                    for file in sorted(packs.rglob('*')) if file.is_file()}
        for pack in self.plan['startupPackages']:
            if not pack['id'].startswith('file/'):
                continue
            name = pack['id'].removeprefix('file/')
            for relative, sha in pack['files'].items():
                if packaged.get(f'{name}/{relative}' if relative else name) != sha:
                    raise ProbeError(f'装配过程中资源发生变化: {name}/{relative}')
        config = {path.relative_to(server).as_posix(): digest(path)
                  for folder in (server / 'config', server / 'world/serverconfig')
                  for path in sorted(folder.rglob('*')) if path.is_file()}
        config['server.properties'] = digest(server / 'server.properties')
        runtime.manifest['scenarioInputs'] = self.manifest_inputs(packaged, config)
        write_json(runtime.directory / 'manifest.json', runtime.manifest)

    def manifest_inputs(self, packaged, config):
        return dict(
            **self.plan['inputs'], id=self.plan['id'], planFile='plan.json', worldGroup=self.plan['worldGroup'],
            includedExpectations=self.plan['includedExpectations'], generatedFiles=self.plan['generatedFiles'],
            startupPackages=[dict(id=p['id'], inputOrder=p['inputOrder']) for p in self.plan['startupPackages']],
            assertions=self.plan['expectedFile']['path'],
            assertionsSha256=self.plan['expectedFile']['sha256'], packagedFiles=packaged, configFiles=config)


def _source(path):
    return str(path.resolve()) if path else None


def _declared_tables(expected):
    tables = set(expected['tables']) | expected.get('worldDraws', {}).keys()
    for change in expected.get('configuration', []):
        tables.update(change['expect']['tables'])
    for table in tables:
        if not re.fullmatch(r'[a-z0-9_.-]+:[a-z0-9_./-]+', table):
            raise ProbeError(f'无效的表 ID: {table}')
    return sorted(tables)


def _packages(args, expected, needs, fixture_cache):
    packages = []
    generated = {}
    occupied = set()
    if needs.loot_fixture:
        mode = needs.loot_fixture_datapack_glms
        if mode not in fixture_cache:
            files = {path.relative_to(FIXTURE).as_posix(): path for path in sorted((FIXTURE / 'data').rglob('*'))
                     if path.is_file()}
            if mode:
                del files[GLM]
            fixture_cache[mode] = describe_pack('usb_loot_probe', files, FIXTURE)
        packages.append(fixture_cache[mode] | dict(id='mod/usb_loot_probe'))
    if args.world:
        for pack in sorted((args.world / 'datapacks').glob('*')):
            if pack.is_dir():
                files = {file.relative_to(pack).as_posix(): file for file in pack.rglob('*') if file.is_file()}
                occupied.update(files)
                packages.append(describe_pack(pack.name, files, pack.resolve()))
            elif pack.suffix == '.zip':
                packages.append(dict(id='file/' + pack.name, source=_source(pack), files={'': digest(pack)}))
    if needs.fixtures:
        source = SOURCE.parent / 'datapack'
        files = {name: source / name for name in ('pack.mcmeta', *needs.fixtures)}
        fixture = describe_pack('usb_probe', files, source)
        existing = next((pack for pack in packages if pack['id'] == fixture['id']), None)
        if existing:
            existing['files'].update(fixture['files'])
            existing['fixtureSource'] = str(source)
        else:
            packages.append(fixture)
        occupied.update(files)
    for source in args.datapack:
        if any(pack['id'].casefold() == 'file/' + source.name.casefold() for pack in packages):
            raise ProbeError(f'重复的数据包目录: {source.name}')
        files = pack_files(source)
        occupied.update(files)
        packages.append(describe_pack(source.name, files, source.resolve()))
    tables = _declared_tables(expected)
    entries = invocation_files(tables, occupied, has_metadata=any(
        pack['id'] == 'file/pli' and 'pack.mcmeta' in pack['files'] for pack in packages))
    if entries:
        generated['pli'] = entries
    if expected.get('blackboxFixture'):
        generated['loot-blackbox'] = blackbox_files()
    for name, contents in generated.items():
        description = describe_pack(name, contents, 'generated')
        existing = next((pack for pack in packages if pack['id'] == description['id']), None)
        if existing:
            if name != 'pli':
                raise ProbeError(f'生成包与输入包冲突: {name}')
            existing['files'].update(description['files'])
        else:
            packages.append(description)
    if args.scenario:
        resources = {key for pack in packages for key in pack['files']}
        for table in tables:
            if table.startswith(('usb_loot_probe:', 'usb_probability:')):
                namespace, path = table.split(':')
                if f'data/{namespace}/loot_table/{path}.json' not in resources:
                    raise ProbeError(f'{args.scenario} 缺少目标表: {table}')
    for index, pack in enumerate(packages):
        pack['inputOrder'] = index
    return packages, generated


def script_modules(expected, *, gui, frequency):
    """按场景期望推导随会话安装的脚本模块；运行与静态门禁共用这一入口。"""
    modules = [ScriptModule('server', 'loot_injection/observe.js')]
    if expected.get('blackboxFixture'):
        modules.extend((
            ScriptModule('server', 'loot_injection/observation-game.js'),
            ScriptModule('server', 'scripts/loot_ui_inspect.js'),
            ScriptModule('client', 'scripts/catalog_loading.js'),
            ScriptModule('client', 'scripts/loot_ui_inspect.js'),
            ScriptModule('client', 'loot_injection/observe-client.js'),
            ScriptModule('client', 'loot_injection/observation-client.js'),
        ))
    elif 'phases' in expected:
        modules.append(ScriptModule('server', 'loot_injection/compatibility.js'))
    elif gui:
        modules.extend((
            ScriptModule('client', 'scripts/catalog_loading.js'),
            ScriptModule('client', 'loot_injection/observe-client.js'),
        ))
        if any('revealRemoval' in row for row in expected['client'].values()):
            modules.append(ScriptModule('client', 'scripts/loot_ui_inspect.js'))
        if frequency:
            modules.extend((
                ScriptModule('server', 'loot_injection/frequency.js'),
                ScriptModule('client', 'scripts/simulation.js'),
                ScriptModule('client', 'loot_injection/frequency.js'),
            ))
    return tuple(modules)


def assemble(args, fixture_cache=None):
    if args.scenario:
        args.expect = SCENARIOS[args.scenario]
    source = read_scenario(args.expect)
    preset = source.preset if args.scenario else Preset()
    expected = source.expected
    if args.scenario:
        args.fixture |= preset.fixture
        args.rebuild_tables |= preset.rebuild
        if preset.pack:
            args.datapack.insert(0, SOURCE / preset.pack)
        if preset.track:
            args.include_table.append(preset.track)
    args.language = args.language or preset.language
    excluded = []
    phase_packages = []
    included = []
    if 'phases' in expected:
        from loot_injection.compatibility import prepare_compatibility
        prepare_compatibility(args, expected)
        overlay = SOURCE / expected['overlay']
        phase_packages = [dict(phase='overlay', enable=describe_pack(overlay.name, pack_files(overlay), overlay),
                               priority='above file/condition-compat'),
                          dict(phase='restore', disable='file/' + overlay.name)]
        for name in expected['include']:
            path = SCENARIOS[name]
            included.append(dict(path=str(path), sha256=digest(path)))
    datapack_glms = expected.pop('fixtureDatapackGlms', False)
    if datapack_glms and (not args.fixture or not any((source / GLM).is_file() for source in args.datapack)):
        raise ProbeError('专项目录需要 --fixture 以及显式声明活跃 GLM 的数据包')
    normal_world = bool(args.native_map or args.structure_facts)
    if normal_world and args.world:
        raise ProbeError('结构夹具使用全新普通世界')
    if expected.get('blackboxFixture'):
        if not args.fixture or args.world or normal_world:
            raise ProbeError('黑箱断言使用 --fixture 和全新超平坦世界')
        args.include_table.append(GUARDED)
    for path in (args.world, args.server_config, args.installed_server):
        if path and not path.is_dir():
            raise ProbeError(f'缺少输入目录: {path}')
    mods = tuple(args.mod) + (tuple(sorted(args.mods_dir.glob('*.jar'))) if args.mods_dir else ())
    missing = []
    if preset.mods and not mods:
        missing.append('--mod / --mods-dir')
    if preset.warm and not args.probability_cache:
        missing.append('--probability-cache')
    if missing and not args.plan:
        raise ProbeError(f'{args.scenario} 需要提供 {"、".join(missing)}')
    observations = [key for key in expected if key not in {
        'phases', 'include', 'overlay', 'trust', 'loaderOrderedRules', 'loaderOrderedDraws', 'orderedTables'
    }]
    frequency = expected.pop('frequency', {})
    gui = 'client' in expected or expected.get('blackboxFixture') or 'phases' in expected
    needs = LaunchNeeds(WITH_CLIENT if gui else ('server',), language=args.language,
                        modules=script_modules(expected, gui=gui, frequency=frequency),
                        loot_fixture=args.fixture, loot_fixture_datapack_glms=datapack_glms,
                        normal_world=normal_world, tracked_tables=tuple(dict.fromkeys(args.include_table)))
    packages, generated = _packages(args, expected, needs, {} if fixture_cache is None else fixture_cache)
    phases = list(expected.get('phases', ['initial']))
    if expected.get('blackboxFixture'):
        phases.extend(['configuration', 'restart', 'reload'])
    if any(spec.get('reload') for spec in frequency.values()):
        phases.append('frequencyReload')
    if args.rebuild_tables:
        phases.extend(['reload', 'rebuild'])
    if 'configuration' in expected:
        phases.append('configuration')
    for label, enabled in (('recordDraws', args.record_draws), ('nativeMap', args.native_map),
                           ('structureFacts', args.structure_facts), ('spark', args.spark_seconds),
                           ('sparkCold', args.spark_cold)):
        if enabled:
            observations.append(label)
    lanes = ['server']
    if gui:
        lanes.append('ui')
    if any(phase in phases for phase in ('reload', 'overlay', 'configuration', 'frequencyReload')):
        lanes.append('reload')
    if preset.mods or mods:
        lanes.append('external')
    if args.spark_seconds or args.spark_cold:
        lanes.append('performance')
    native_map = args.native_map.read_bytes() if args.native_map else None
    if native_map is not None:
        args.native_map_data = json.loads(native_map)
    inputs = dict(artifact=_source(args.artifact), config=_source(args.config), heapGiB=args.heap_gib,
                  world=_source(args.world), serverConfig=_source(args.server_config),
                  probabilityCache=_source(args.probability_cache), installedServer=_source(args.installed_server),
                  datapacks=[_source(source) for source in args.datapack], nativeMap=_source(args.native_map),
                  nativeMapSha256=hashlib.sha256(native_map).hexdigest() if native_map is not None else None,
                  structureFacts=args.structure_facts, neoforge=args.neoforge, offline=args.offline,
                  sparkSeconds=args.spark_seconds, mods=[dict(path=_source(mod), sha256=digest(mod)) for mod in mods])
    plan = dict(id=args.scenario or 'custom', loader='neoforge', needs=needs.describe(),
                startupPackages=packages, phases=phases, phasePackages=phase_packages, excludedPhases=excluded,
                fixtureMode='datapack-glms' if datapack_glms else 'shared-glms' if args.fixture else 'none',
                expectedFile=dict(path=_source(args.expect), sha256=source.sha256),
                includedExpectations=included, requiredMods=preset.mods, missingInputs=missing,
                cacheMode='warm' if args.probability_cache else 'warm-required' if preset.warm else 'cold',
                lanes=lanes, observations=observations, tables=list(expected['tables']), inputs=inputs,
                generatedFiles={name: list(files) for name, files in generated.items()})
    return Scenario(args, needs, expected, frequency, mods, generated, plan)


def planned_scenarios(args):
    """预览和静态门禁都按执行路径展开具名场景和组合夹具。"""
    if args.expect:
        yield assemble(args)
        return
    fixture_cache = {}
    for name in args.scenario or SCENARIOS:
        options = deepcopy(args)
        options.scenario = name
        yield assemble(options, fixture_cache)


def _isolation_reason(scenario):
    args, plan = scenario.options, scenario.plan
    if args.spark_seconds or args.spark_cold:
        return '性能采样独占启动与目录重建窗口'
    if args.world or plan['cacheMode'] != 'cold':
        return '指定存档或概率缓存需要独立副本'
    if plan['phases'] != ['initial']:
        return '阶段改变资源、配置或进程：' + ' / '.join(plan['phases'])
    if args.native_map or args.structure_facts:
        return '结构加载与地图存档需要全新普通世界'
    if plan['requiredMods'] or scenario.mods or args.server_config:
        return '外部模组或配置的全局状态独占世界'
    if args.datapack or args.include_table or plan['fixtureMode'] != 'shared-glms':
        return '独立资源包、收录规则或 GLM 清单'
    if scenario.frequency or 'sampleCounts' in scenario.expected or any(
            'baselineRun' in table for table in scenario.expected['tables'].values()):
        return '频率、采样计数或冷缓存基线需要独立窗口'
    if scenario.expected.keys() - {'tables', 'draws', 'worldDraws', 'client', 'orderedTables'}:
        return '专项观测依赖独立状态'
    if any('revealRemoval' in item for item in scenario.expected.get('client', {}).values()):
        return '管理命令改变玩家解锁状态'
    return ''


def plan_worlds(args):
    """保留选择顺序；仅在同组装配一份调用入口包，避免运行中为了加表而重载。"""
    groups = []
    occupied = set()
    for scenario in planned_scenarios(args):
        reason = _isolation_reason(scenario)
        tables = set(_declared_tables(scenario.expected))
        tables.update(scenario.expected.get('client', {}))
        tables.update(scenario.expected.get('draws', {}))
        if groups and not reason and groups[-1][0].needs == scenario.needs and not occupied.intersection(tables):
            groups[-1].append(scenario)
        else:
            groups.append([scenario])
            occupied.clear()
        occupied.update(tables)
        scenario.plan['worldReason'] = reason or '无相邻的同启动材料、表域互斥的常规场景'
        if reason:
            scenario.needs = replace(scenario.needs, own_world=True, own_world_reason=reason)
            scenario.plan['needs'] = scenario.needs.describe()

    for group in groups:
        first = group[0]
        members = [s.plan['id'] for s in group]
        for scenario in group:
            scenario.plan.update(worldGroup=members[0], worldMembers=members)
        if len(group) == 1:
            continue
        tables = {table: {} for s in group for table in _declared_tables(s.expected)}
        packages, generated = _packages(first.options, {'tables': tables}, first.needs, {})
        for scenario in group:
            scenario.generated = generated
            scenario.plan.update(startupPackages=packages, generatedFiles={k: list(v) for k, v in generated.items()},
                                 worldReason='共享 GLM、启动端和脚本相同，合并调用入口，逐项检查未解锁表域')
    return groups


def render_plan(args):
    plans = [scenario.plan for group in plan_worlds(args) for scenario in group]
    print(json.dumps(dict(mode='static-plan', gameStarted=False, scenarios=plans), ensure_ascii=False, indent=2))
    return 0
