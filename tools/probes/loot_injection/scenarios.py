"""将命名场景与显式参数装配成同一份计划。此阶段只读取输入文件。"""
from copy import deepcopy
from dataclasses import dataclass
import hashlib
import json
from pathlib import Path
import re
import shutil

from loot_injection.observation_fixture import GUARDED, blackbox_files
from loot_injection.packages import FIXTURE, GLM, SOURCE, describe_pack, install_pack, invocation_files, pack_files, write_files
from probelib.autojs import ProbeError
from probelib.definition import ScriptModule
from probelib.runtime import LOOT_CACHE_PATH, LaunchNeeds, WITH_CLIENT, digest, write_json


@dataclass(frozen=True)
class Preset:
    fixture: bool = False
    pack: str | None = None
    rebuild: bool = False
    track: str | None = None
    mods: tuple[str, ...] = ()
    language: str = 'en_us'
    warm: bool = False


ARCHAION = ('Archaion', 'AAA Particles')
ARTIFACTS = ('Artifacts', 'Curios')
RELICS = ('Relics', 'Curios', 'OctoLib', 'Architectury')
SCENARIOS = {
    'fixture': Preset(fixture=True),
    'joint-input': Preset(fixture=True),
    'random-paths': Preset(fixture=True),
    'deepening': Preset(fixture=True, rebuild=True),
    'semantic-matrix': Preset(fixture=True, pack='semantic-matrix', rebuild=True, track='usb_loot_probe:extra/apple'),
    'resilience': Preset(fixture=True, pack='resilience'),
    'scoped-unknown': Preset(fixture=True, pack='scoped-unknown'),
    'negated-ability': Preset(fixture=True, pack='negated-ability', rebuild=True),
    'glm-fallback': Preset(fixture=True, pack='glm-fallback', track='usb_loot_probe:chests/glm_fallback'),
    'probability-cutover': Preset(fixture=True, mods=ARCHAION),
    'artifacts': Preset(pack='ordered-probability', mods=ARTIFACTS),
    'relics-artifacts-ui': Preset(mods=(*RELICS, 'Artifacts'), language='zh_cn'),
    'relics-frequency': Preset(mods=RELICS),
    'evolution': Preset(fixture=True, pack='evolution'),
    'evolution-binding': Preset(fixture=True, pack='evolution-binding'),
    'evolution-ui': Preset(fixture=True, pack='evolution', warm=True),
    'direct-items': Preset(pack='independent-drops', mods=('Nautec', 'GeckoLib', 'Curios', 'Flame Chase Artifacts')),
    'condition-compat': Preset(fixture=True),
    'resilience-blackbox': Preset(fixture=True),
}


@dataclass
class Scenario:
    needs: LaunchNeeds
    expected: dict
    frequency: dict
    mods: tuple[Path, ...]
    generated: dict
    plan: dict
    modules: tuple[ScriptModule, ...] = ()

    def install(self, args, runtime):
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
        runtime.manifest['scenarioInputs'] = dict(
            **self.plan['inputs'], id=self.plan['id'], planFile='plan.json',
            includedExpectations=self.plan['includedExpectations'], generatedFiles=self.plan['generatedFiles'],
            startupPackages=[dict(id=p['id'], inputOrder=p['inputOrder']) for p in self.plan['startupPackages']],
            assertions=self.plan['expectedFile']['path'],
            assertionsSha256=self.plan['expectedFile']['sha256'], packagedFiles=packaged, configFiles=config)
        write_json(runtime.directory / 'manifest.json', runtime.manifest)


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
    if expected.get('blackboxFixture') or 'linkedModUi' in expected:
        modules.extend((
            ScriptModule('server', 'loot_injection/observation-game.js'),
            ScriptModule('server', 'scripts/loot_ui_inspect.js'),
            ScriptModule('server', 'loot_injection/observation-relics.js'),
            ScriptModule('client', 'scripts/catalog_loading.js'),
            ScriptModule('client', 'scripts/loot_ui_inspect.js'),
            ScriptModule('client', 'loot_injection/observe-client.js'),
            ScriptModule('client', 'loot_injection/observation-client.js'),
            ScriptModule('client', 'loot_injection/observation-relics-client.js'),
            ScriptModule('client', 'loot_injection/relics-unified.js'),
        ))
    elif 'phases' in expected:
        modules.append(ScriptModule('server', 'loot_injection/compatibility.js'))
    elif gui:
        modules.extend((
            ScriptModule('client', 'scripts/catalog_loading.js'),
            ScriptModule('client', 'loot_injection/observe-client.js'),
        ))
        if any(isinstance(row, dict) and 'revealRemoval' in row for row in expected.values()):
            modules.append(ScriptModule('client', 'scripts/loot_ui_inspect.js'))
        if frequency:
            modules.extend((
                ScriptModule('server', 'loot_injection/frequency.js'),
                ScriptModule('client', 'scripts/simulation.js'),
                ScriptModule('client', 'loot_injection/frequency.js'),
            ))
    return tuple(modules)


def assemble(args, fixture_cache=None):
    if isinstance(args.scenario, list):
        args.scenario = args.scenario[0] if args.scenario else None
    preset = SCENARIOS[args.scenario] if args.scenario else Preset()
    if args.scenario:
        args.expect = SOURCE / f'{args.scenario}.json'
        args.fixture |= preset.fixture
        args.rebuild_tables |= preset.rebuild
        if preset.pack:
            args.datapack.insert(0, SOURCE / preset.pack)
        if preset.track:
            args.include_table.append(preset.track)
    args.language = args.language or preset.language
    raw = args.expect.read_bytes()
    expected = json.loads(raw)
    if not expected.get('tables'):
        raise ProbeError('至少声明一个待观察的表')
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
            path = SOURCE / f'{name}.json'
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
    fixtures = ('data/usb_probe/function/loot_frequency/relics.mcfunction',) if frequency else ()
    gui = 'client' in expected or expected.get('blackboxFixture') or 'linkedModUi' in expected or 'phases' in expected
    needs = LaunchNeeds(WITH_CLIENT if gui else ('server',), fixtures, language=args.language,
                        loot_fixture=args.fixture, loot_fixture_datapack_glms=datapack_glms,
                        normal_world=normal_world, tracked_tables=tuple(dict.fromkeys(args.include_table)))
    modules = script_modules(expected, gui=gui, frequency=frequency)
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
                expectedFile=dict(path=_source(args.expect), sha256=hashlib.sha256(raw).hexdigest()),
                includedExpectations=included, requiredMods=preset.mods, missingInputs=missing,
                cacheMode='warm' if args.probability_cache else 'warm-required' if preset.warm else 'cold',
                lanes=lanes, observations=observations, tables=list(expected['tables']), inputs=inputs,
                generatedFiles={name: list(files) for name, files in generated.items()})
    return Scenario(needs, expected, frequency, mods, generated, plan, tuple(modules))


def render_plan(args):
    names = args.scenario if isinstance(args.scenario, list) else [args.scenario] if args.scenario else []
    if names:
        fixture_cache = {}
        plans = []
        for name in names:
            options = deepcopy(args)
            options.scenario = name
            plans.append(assemble(options, fixture_cache).plan)
    elif args.expect:
        plans = [assemble(args).plan]
    else:
        plans = []
        fixture_cache = {}
        for name in SCENARIOS:
            options = deepcopy(args)
            options.scenario = name
            plans.append(assemble(options, fixture_cache).plan)
    print(json.dumps(dict(mode='static-plan', gameStarted=False, scenarios=plans), ensure_ascii=False, indent=2))
    return 0
