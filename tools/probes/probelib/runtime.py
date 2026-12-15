"""独立启动材料与隔离存档的所有权。"""
from dataclasses import dataclass, field
from functools import cache
import hashlib
import json
import os
from pathlib import Path
import shutil
import subprocess
import sys
import time
import zipfile

from .autojs import AutoJS, ProbeError
from .console import ServerConsole
from .environment import (
    PORT_DEFAULTS,
    bridge_gradle_args,
    fixture_gradle_args,
    mod_ids,
    read_artifact,
    read_config,
    runtime_gradle_args,
    validate_mod_jar,
)
from .execution import write_json_safe
from .metrics import Metrics
from .preparation import PreparationBatch, digest, gradle, materialize_launch, read_launch
from .processes import close_process, start_process
from .workspace import resolve_session_directory


WITH_CLIENT = ('server', 'client')
BRIDGE_DIR = Path('tools/probes/bridge')
LOOT_CACHE_PATH = Path('data/unsuspiciousblock/loot_cache')


@dataclass(frozen=True)
class LaunchNeeds:
    sides: tuple[str, ...] = ('server',)
    fixtures: tuple[str, ...] = ()
    recipe_cards: bool = False
    own_world: bool = False
    autojs: tuple[str, ...] | None = None
    language: str = 'en_us'
    loot_debug: bool = False
    loot_fixture: bool = False
    loot_fixture_datapack_glms: bool = False
    wiki_desert: bool = False
    normal_world: bool = False
    tracked_tables: tuple[str, ...] = ()
    loot_profile: bool = False
    own_world_reason: str = field(default='', compare=False)

    @property
    def script_sides(self):
        return self.sides if self.autojs is None else self.autojs

    def session_key(self):
        """显式声明可共享会话的材料键；世界归属仍由 own_world 单独判定。"""
        return self

    def describe(self):
        return dict(sides=self.sides, autojs=self.script_sides, fixtures=self.fixtures,
                    recipeCards=self.recipe_cards, ownWorld=self.own_world,
                    ownWorldReason=self.own_world_reason, language=self.language,
                    lootDebug=self.loot_debug, lootFixture=self.loot_fixture, wikiDesert=self.wiki_desert,
                    lootFixtureDatapackGlms=self.loot_fixture_datapack_glms,
                    normalWorld=self.normal_world, trackedTables=self.tracked_tables,
                    lootProfile=self.loot_profile)


def _version_tuple(version: str) -> tuple[int, ...] | None:
    parts = version.split('-', 1)[0].split('.')
    return tuple(int(part) for part in parts) if all(part.isdigit() for part in parts) else None


def write_json(path: Path, value):
    write_json_safe(path, value)


@cache
def check_script_contracts(root: Path):
    checker = root / 'tools/checks/check-probes.py'
    result = subprocess.run([sys.executable, str(checker), '--root', str(root)], cwd=root, check=False,
                            capture_output=True, encoding='utf-8')
    if result.returncode:
        detail = '\n'.join(output.strip() for output in (result.stdout, result.stderr) if output.strip())
        raise ProbeError(f'探针静态门禁退出 {result.returncode}\n{detail}')
    return result.stdout, result.stderr


class Runtime:
    def __init__(self, root: Path, directory: Path, config: dict, needs: LaunchNeeds, *, recipe_cards=None,
                 loot_profile=None, compatibility_jar=None, neoforge_version=None, batch=None):
        self.root, self.config = root, config
        self.directory = resolve_session_directory(root, directory)
        self.needs = needs
        self.processes = {}
        self.outputs = {}
        self.error_outputs = {}
        self.controls = {}
        self.launch = {}
        self.metrics = Metrics()
        self.batch = batch or PreparationBatch()
        self.manifest = {}
        self.history = []
        self.archived_diagnostics = {}
        self.archived_recoveries = {}
        self.desktop = None
        self.console = None
        self.recipe_cards = recipe_cards
        self.compatibility_jar = compatibility_jar
        self.loot_profile = 'true' if loot_profile is None and needs.loot_profile else loot_profile
        self.neoforge_version = neoforge_version

    def prepare(self, artifact: Path, *,
                installed_server: Path | None = None, extra_mods: tuple[Path, ...] = (),
                offline: bool = False, world: Path | None = None):
        with self.metrics.measure('prepare'):
            self._prepare(artifact, installed_server, extra_mods, offline, world)

    def _prepare(self, artifact, installed_server, extra_mods, offline, world):
        if self.needs.script_sides:
            stdout, stderr = check_script_contracts(self.root)
            write_json(self.directory / 'probe-contracts.json', dict(stdout=stdout, stderr=stderr))
        host = read_artifact(artifact)
        host_jar = Path(host['jar']).resolve(strict=True)
        with zipfile.ZipFile(host_jar) as archive:
            nested = {name: hashlib.sha256(archive.read(name)).hexdigest()
                      for name in archive.namelist() if name.endswith('.jar')}
            if not any('meteos-ui-kit' in name for name in nested):
                raise ProbeError('宿主发布 JAR 未内嵌 kit')
        host_digest = digest(host_jar)
        launch_dir = self.directory / 'launch'
        launch_version = self.neoforge_version or host['neoforge']
        parsed_launch = _version_tuple(launch_version)
        parsed_host = _version_tuple(host['neoforge'])
        if parsed_launch is not None and parsed_host is not None and parsed_launch < parsed_host:
            raise ProbeError(f'NeoForge 版本 {launch_version} 低于宿主最低要求 {host["neoforge"]}')
        developer_sides = tuple(side for side in self.needs.sides
                                if side != 'server' or installed_server is None)
        # 官方安装参数会改写 launch.json，固定在会话目录内。
        batch = self.batch if installed_server is None else PreparationBatch()
        if developer_sides:
            def launch_args(output):
                return runtime_gradle_args(self.root / 'tools/probes/runtime', developer_sides, launch_version,
                                           output, recipe_cards=self.needs.recipe_cards, offline=offline)

            def launch_files(output):
                launch = read_launch(output, developer_sides, host['minecraft'], launch_version,
                                     self.needs.recipe_cards, repo_name=self.root.name)
                files = [path for path in output.iterdir() if path.is_file()]
                files.append(Path(launch['java']))
                if self.needs.recipe_cards:
                    files.append(Path(launch['jeiJar']))
                return files

            source = batch.obtain(self, 'launch', launch_args, 'prepare.log', launch_files, host_digest)
            if source != launch_dir:
                materialize_launch(source, launch_dir)
            self.launch = read_launch(launch_dir, developer_sides, host['minecraft'], launch_version,
                                      self.needs.recipe_cards, repo_name=self.root.name)
        if installed_server is not None:
            installed = self.installed_launch(installed_server, launch_dir, host['minecraft'], launch_version)
            self.launch = installed | self.launch
            write_json(launch_dir / 'launch.json', self.launch)
        scripts = []
        bridge = None
        if self.needs.script_sides:
            scripts = [Path(self.config['autojsJar']), Path(self.config['rhinoJar'])]

            def bridge_args(output):
                return bridge_gradle_args(self.root / BRIDGE_DIR, launch_version, host_jar, output, offline=offline)

            bridge_path = 'libs/usb-probe-bridge.jar'
            bridge_build = batch.obtain(self, 'bridge', bridge_args, 'bridge-build.log',
                                        lambda path: [validate_mod_jar(path / bridge_path, 'usb_probe_bridge')],
                                        host_digest)
            bridge_jar = bridge_build / bridge_path
            bridge = dict(path=str(bridge_jar), sha256=digest(bridge_jar), hostSha256=host_digest)
        jars = [host_jar, *scripts]
        resolved_extras = list(extra_mods)
        if self.needs.loot_fixture:
            def fixture_args(output):
                return fixture_gradle_args(self.root / 'tools/probes/loot_injection/fixture', launch_version,
                                           host_jar, output, offline=offline,
                                           datapack_glms=self.needs.loot_fixture_datapack_glms)

            fixture_path = 'libs/loot-injection-fixture.jar'
            fixture_build = batch.obtain(self, 'fixture', fixture_args, 'fixture-build.log',
                                         lambda path: [validate_mod_jar(path / fixture_path, 'usb_loot_probe')],
                                         host_digest)
            resolved_extras.append(fixture_build / fixture_path)
        extras = [dict(path=str(jar.resolve(strict=True)), sha256=digest(jar)) for jar in resolved_extras]
        profiling = []
        if spark := self.config.get('sparkJar'):
            configured = Path(spark)
            configured_entry = dict(path=spark, sha256=digest(configured))
            supplied = [entry for entry in extras if entry['sha256'] == configured_entry['sha256']
                        or 'spark' in mod_ids(Path(entry['path']))]
            profiling = supplied[:1] or [configured_entry]
            spark_names = {configured.name.casefold(), Path(profiling[0]['path']).name.casefold()}
            extras = [entry for entry in extras if entry not in supplied
                      and Path(entry['path']).name.casefold() not in spark_names]
        filenames = [jar.name for jar in jars] + [Path(entry['path']).name for entry in extras + profiling]
        if bridge is not None:
            filenames.append(Path(bridge['path']).name)
        if len(set(filenames)) != len(filenames):
            raise ProbeError('宿主、脚本依赖和附加模组的文件名须互异')
        self.manifest = dict(artifactMode='jar', host=host, nested=nested,
                             dependencies=[dict(path=str(host_jar), sha256=host_digest),
                                           *(dict(path=str(jar), sha256=digest(jar)) for jar in scripts)],
                             launch=self.launch, processes=self.history, needs=self.needs.describe(), fixtures={},
                             extraMods=extras, profilingDependencies=profiling)
        if bridge is not None:
            self.manifest['probeBridge'] = bridge
        if self.compatibility_jar is not None:
            self.manifest['compatibilityDependencies'] = [
                dict(path=str(self.compatibility_jar), sha256=digest(self.compatibility_jar))]
        if self.needs.recipe_cards:
            jei = validate_mod_jar(Path(self.launch['jeiJar']), 'jei')
            self.manifest['clientDependencies'] = [
                dict(path=str(jei), sha256=digest(jei), version=self.launch['jei']),
            ]
        write_json(self.directory / 'manifest.json', self.manifest)
        for side in self.needs.sides:
            game = self.directory / side
            (game / 'mods').mkdir(parents=True)
            scripted = side in self.needs.script_sides
            side_jars = self.manifest['dependencies'] if scripted else self.manifest['dependencies'][:1]
            if scripted:
                side_jars = [*side_jars, bridge]
            side_jars = side_jars + extras + profiling + self.manifest.get('compatibilityDependencies', [])
            if side == 'client':
                side_jars = side_jars + self.manifest.get('clientDependencies', [])
            for entry in side_jars:
                jar = Path(entry['path'])
                shutil.copy2(jar, game / 'mods' / jar.name)
                if digest(game / 'mods' / jar.name) != entry['sha256']:
                    raise ProbeError(f'复制期间发布物变化: {jar}')
            if scripted:
                # 关闭整段脚本源码回显，改由 AutoJS RPC JSONL 记录精简请求摘要。
                write_json(game / 'config/autojs.json', dict(enabled=True, unrestricted=True,
                           bindAddress='127.0.0.1', port=self.config[f'{side}McpPort'],
                           enableServerSide=True, enableClientSide=True, evalTimeoutMs=3000,
                           maxResultChars=100000, logEval=False))
        server = self.directory / 'server'
        server.mkdir(exist_ok=True)
        view_distance = 9 if self.needs.wiki_desert else 3
        generator = ''
        if self.needs.wiki_desert:
            # 沙面延伸到布景以外，远景仍由同一高度的沙地填满。
            desert = dict(biome='minecraft:desert', lakes=False, features=False, layers=[
                dict(block='minecraft:bedrock', height=1),
                dict(block='minecraft:sandstone', height=159),
                dict(block='minecraft:sand', height=4),
            ])
            generator = f'generator-settings={json.dumps(desert, separators=(",", ":"))}\n'
        (server / 'eula.txt').write_text('eula=true\n', encoding='utf-8')
        level_type = 'normal' if self.needs.normal_world else 'flat'
        (server / 'server.properties').write_text(
            f'server-ip=127.0.0.1\nserver-port={self.config["gamePort"]}\nonline-mode=false\n'
            f'level-type=minecraft:{level_type}\nlevel-seed=1\nspawn-protection=0\nview-distance={view_distance}\n'
            'simulation-distance=3\n'
            'max-players=1\nallow-flight=true\ngamemode=survival\ndifficulty=peaceful\n'
            f'function-permission-level=2\n{generator}', encoding='utf-8')
        resources = self.root / 'tools/probes/datapack'
        if world is not None:
            def ignore_world_files(directory, names):
                relative = Path(directory).relative_to(world)
                ignored = ('session.lock',) if relative == Path('.') else ()
                if relative == LOOT_CACHE_PATH.parent:
                    ignored = (LOOT_CACHE_PATH.name,)
                return set(ignored).intersection(names)

            shutil.copytree(world, server / 'world', ignore=ignore_world_files)
        if self.needs.fixtures:
            pack = server / 'world/datapacks/usb_probe'
            for relative in dict.fromkeys(('pack.mcmeta', *self.needs.fixtures)):
                target = pack / relative
                target.parent.mkdir(parents=True, exist_ok=True)
                shutil.copy2(resources / relative, target)
                self.manifest['fixtures'][relative] = digest(target)
        if self.needs.tracked_tables:
            tracking = server / 'world/serverconfig/unsuspiciousblock-loot-tracking.json'
            settings = json.loads(tracking.read_text(encoding='utf-8')) if tracking.exists() else {'schema_version': 1}
            rules = settings.get('additional_tracking_rules', [])
            settings['additional_tracking_rules'] = list(dict.fromkeys([*rules, *self.needs.tracked_tables]))
            write_json(tracking, settings)
        if 'client' in self.needs.sides:
            presentation = 'renderClouds:"false"\nshowAutosaveIndicator:false\nbobView:false\nattackIndicator:0\n'
            (self.directory / 'client/options.txt').write_text(
                f'pauseOnLostFocus:false\nguiScale:2\nrenderDistance:{view_distance}\nmaxFps:30\nfullscreen:false\n'
                f'onboardAccessibility:false\ntutorialStep:none\nlang:{self.needs.language}\n'
                + (presentation if self.needs.wiki_desert else ''), encoding='utf-8')
        write_json(self.directory / 'manifest.json', self.manifest)

    def installed_launch(self, installed: Path, directory: Path, minecraft: str, version: str):
        libraries = installed.resolve(strict=True) / 'libraries'
        name = 'win_args.txt' if os.name == 'nt' else 'unix_args.txt'
        source = libraries / 'net/neoforged/neoforge' / version / name
        original = source.read_text(encoding='utf-8')
        if f'--fml.mcVersion {minecraft}\n' not in original or f'--fml.neoForgeVersion {version}\n' not in original:
            raise ProbeError(f'普通安装的 Minecraft 或 NeoForge 版本不符: {source}')
        path = libraries.as_posix()
        lines = []
        for line in original.splitlines():
            if line.startswith('-p libraries/'):
                line = '-p "' + line[3:].replace('libraries/', path + '/') + '"'
            if line.startswith('-DlegacyClassPath=libraries/') or line == '-DlibraryDirectory=libraries':
                line = '"' + line.replace('=libraries', '=' + path, 1).replace(os.pathsep + 'libraries/',
                             os.pathsep + path + '/') + '"'
            lines.append(line)
        directory.mkdir(exist_ok=True)
        args = directory / name
        args.write_text('\n'.join(lines) + '\n', encoding='utf-8')
        return dict(java='java', minecraft=minecraft, neoforge=version, source=str(source),
                    server=['@' + str(args), 'nogui'])

    def start(self, side: str, *, wait_for_tick: bool = False, singleplayer_world: str | None = None):
        with self.metrics.measure(side + '.start'):
            return self._start(side, wait_for_tick, singleplayer_world)

    def _start(self, side, wait_for_tick, singleplayer_world):
        if side not in self.needs.sides:
            raise ProbeError(f'会话未声明 {side}')
        if side in self.processes:
            if self.processes[side].poll() is None:
                raise ProbeError(f'{side} 已在运行')
            self.stop(side)
        stamp = time.time_ns()
        output = (self.directory / f'{side}-process-{stamp}.log').open('w', encoding='utf-8')
        error_output = (self.directory / f'{side}-process-{stamp}.err.log').open('w', encoding='utf-8')
        self.outputs[side] = output
        self.error_outputs[side] = error_output
        argv = [self.config.get('java') or self.launch['java'], '-Xmx' + str(self.config.get('heapGib', 2)) + 'G']
        if side in self.needs.script_sides:
            argv.append(f'-Dautojs.port={self.config[f"{side}McpPort"]}')
        argv.extend(self.launch[side])
        extra_jvm = []
        if self.loot_profile is not None:
            extra_jvm.extend(['-Xlog:gc=info', '-Dusb.loot.profile=' + self.loot_profile])
        if self.needs.loot_debug:
            extra_jvm.append('-Dusb.loot.debug=true')
        if extra_jvm:
            argv[1:1] = extra_jvm
        if side == 'client':
            quick_play = ['--quickPlaySingleplayer', singleplayer_world] if singleplayer_world else [
                '--quickPlayMultiplayer', f'127.0.0.1:{self.config["gamePort"]}']
            argv += ['--username', 'UsbProbe', '--uuid', 'b9c5a31d4c87383899d08bb059420281',
                     '--accessToken', '0', *quick_play,
                     '--width', '1100', '--height', '720']
        environment = {key: value for key, value in os.environ.items() if not key.startswith('AUTOJS_')}
        try:
            desktop = None
            if side == 'client' and self.config.get('background', False):
                from .desktop import BackgroundDesktop
                if self.desktop is None:
                    self.desktop = BackgroundDesktop()
                self.manifest['desktop'] = self.desktop.state()
                desktop = self.desktop.name
            process = start_process(argv, self.directory / side, output, error_output=error_output,
                                    environment=environment, with_input=side == 'server', desktop=desktop)
        except BaseException:
            output.close()
            error_output.close()
            self.outputs.pop(side, None)
            self.error_outputs.pop(side, None)
            if side == 'client' and self.desktop is not None and side not in self.processes:
                try:
                    self.desktop.close()
                except OSError:
                    pass
                self.desktop = None
            raise
        self.metrics.game_jvms += 1
        self.processes[side] = process
        self.history.append(dict(side=side, pid=process.pid, argv=argv, gameDir=str(self.directory / side),
                                 log=Path(output.name).name, errLog=Path(error_output.name).name, exitCode=None))
        write_json(self.directory / 'manifest.json', self.manifest)
        if side == 'server':
            self.console = ServerConsole(process, Path(output.name), self.metrics)
            with self.metrics.measure('server.ready'):
                self.console.wait_ready()
            if wait_for_tick:
                marker = f'usb-probe-ready-{process.pid}'
                self.console.command('say ' + marker)
                with self.metrics.measure('server.firstTick'):
                    self.console.wait(lambda line, _: line.endswith('[Server] ' + marker) or None,
                                      timeout=150, description='等待首个可用的服务端 tick')
        if side not in self.needs.script_sides:
            return
        control = AutoJS(self.config[f'{side}McpPort'], side, self.directory / f'{side}-rpc-{process.pid}.jsonl',
                         self.metrics)
        self.controls[side] = control
        with self.metrics.measure(side + '.autojs'):
            control.connect(process)
            self.install(side)
        return control

    def install(self, side: str):
        scripts = self.root / 'tools/probes/scripts'
        names = [f'{side}.js']
        if side == 'client':
            names.append('ui.js')
            if self.needs.recipe_cards:
                names.append('recipe_cards.js')
        sources = [(scripts / 'shared.js').read_text(encoding='utf-8'),
                   f'Probe.runId = {json.dumps(self.directory.name)};']
        sources.extend((scripts / name).read_text(encoding='utf-8') for name in names)
        self.controls[side].install('\n'.join(sources))

    def require_live_processes(self):
        for side, process in self.processes.items():
            reports = list((self.directory / side / 'crash-reports').glob('crash-*.txt'))
            if reports or process.poll() is not None:
                log = self.outputs[side].name
                raise ProbeError(f'{side} 游戏异常中止：退出码 {process.returncode}，日志 {log}，崩溃报告 {reports}')

    def capture_shutdown_stack(self, entry):
        path = self.directory / f'server-shutdown-jstack-{entry["pid"]}-{time.time_ns()}.txt'
        entry['shutdownJstack'] = path.name
        try:
            resolved = shutil.which(entry['argv'][0])
            if resolved is None:
                raise ProbeError(f'无法定位用于采集 jstack 的 java 可执行文件: {entry["argv"][0]}')
            java = Path(resolved).resolve()
            jstack = java.with_name('jstack' + java.suffix)
            with path.open('wb') as output:
                result = subprocess.run([str(jstack), '-l', str(entry['pid'])],
                                        stdout=output, stderr=subprocess.STDOUT, timeout=12)
            entry['shutdownJstackExitCode'] = result.returncode
        except (OSError, ProbeError, subprocess.TimeoutExpired) as error:
            entry['shutdownJstackError'] = str(error)

    def stop(self, side: str):
        process = self.processes.get(side)
        if process is None:
            return
        forced = False
        entry = next(entry for entry in reversed(self.history) if entry['pid'] == process.pid)
        try:
            if process.poll() is None:
                if side == 'server':
                    try:
                        process.stdin.write('stop\n')
                        process.stdin.flush()
                    except BrokenPipeError:
                        pass  # 退出码仍由自有进程报告。
                elif side in self.controls:
                    try:
                        self.controls[side].evaluate('(Probe.type("net.minecraft.client.Minecraft").getInstance().stop(), true)')
                    except ProbeError:
                        pass  # stop 可先关闭 MCP；退出状态由自有进程确认。
                deadline = time.monotonic() + 40
                if side == 'server':
                    try:
                        process.wait(timeout=15)
                    except subprocess.TimeoutExpired:
                        self.capture_shutdown_stack(entry)
                if process.poll() is None:
                    try:
                        process.wait(timeout=max(0, deadline - time.monotonic()))
                    except subprocess.TimeoutExpired:
                        forced = True
        finally:
            try:
                entry['terminatedProcessTree'] = close_process(process)
            finally:
                for stream_map in (self.outputs, self.error_outputs):
                    stream = stream_map.pop(side, None)
                    if stream is not None:
                        try:
                            stream.close()
                        except OSError:
                            pass
                control = self.controls.pop(side, None)
                if control is not None:
                    self.archived_diagnostics.setdefault(side, []).extend(control.diagnostics)
                    self.archived_recoveries.setdefault(side, []).extend(control.recoveries)
                self.processes.pop(side, None)
                if side == 'server':
                    self.console = None
                entry['exitCode'] = process.returncode
                if self.manifest:
                    write_json(self.directory / 'manifest.json', self.manifest)
        if forced:
            stack = f'，线程栈 {entry["shutdownJstack"]}' if 'shutdownJstack' in entry else ''
            raise ProbeError(f'{side} 未正常退出，已终止自有 PID {process.pid}{stack}')
        if process.returncode:
            raise ProbeError(f'{side} 退出码 {process.returncode}')

    def fresh_client(self):
        if 'client' in self.processes:
            raise ProbeError('清空客户端缓存前须先正常停止客户端')
        client = self.directory / 'client'
        backup = self.directory / f'client-saved-{time.time_ns()}'
        client.rename(backup)
        client.mkdir()
        for name in ('mods', 'config'):
            shutil.copytree(backup / name, client / name)
        shutil.copy2(backup / 'options.txt', client / 'options.txt')
        self.manifest.setdefault('freshClientProfiles', []).append(str(backup))
        write_json(self.directory / 'manifest.json', self.manifest)

    def close(self):
        with self.metrics.measure('cleanup'):
            errors = self._close()
        if self.manifest:
            self.manifest['metrics'] = self.metrics.summary()
            try:
                write_json(self.directory / 'manifest.json', self.manifest)
            except OSError as error:
                errors.append(str(error))
        return errors

    def _close(self):
        errors = []
        for side in ('client', 'server'):
            try:
                self.stop(side)
            except (ProbeError, OSError, subprocess.TimeoutExpired) as error:
                errors.append(str(error))
        if self.desktop:
            try:
                self.manifest['desktop'] = self.desktop.state()
                if not self.manifest['desktop']['isolated']:
                    errors.append('后台 desktop 成为了输入桌面')
                write_json(self.directory / 'manifest.json', self.manifest)
            except OSError as error:
                errors.append(str(error))
            finally:
                try:
                    self.desktop.close()
                except OSError as error:
                    errors.append(str(error))
        return errors
