"""独立启动材料与隔离存档的所有权。"""
from contextlib import contextmanager
from functools import cache
import hashlib
import json
import os
from pathlib import Path
import shutil
import signal
import subprocess
import sys
import time
import zipfile

from .autojs import AutoJS, ProbeError, active_step, is_js_integer
from .console import ServerConsole
from .definition import LaunchNeeds
from . import launch
from .environment import (
    bridge_gradle_args,
    fixture_gradle_args,
    mod_ids,
    read_artifact,
    runtime_gradle_args,
    validate_mod_jar,
)
from .execution import write_json
from .metrics import Metrics
from .preparation import PreparationBatch, digest, materialize_launch, read_launch
from .processes import Cleanup, check_released_ports, close_process, start_process
from .workspace import resolve_session_directory


BRIDGE_DIR = Path('tools/probes/bridge')
LOOT_CACHE_PATH = Path('data/unsuspiciousblock/loot_cache')


def _version_tuple(version: str) -> tuple[int, ...] | None:
    parts = version.split('-', 1)[0].split('.')
    return tuple(int(part) for part in parts) if all(part.isdigit() for part in parts) else None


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
        self._live_entries = {}
        self._cleanup = Cleanup()
        self.cleanup_errors = self._cleanup.errors
        self.controls = {}
        self.launch = {}
        self.metrics = Metrics()
        self.batch = batch or PreparationBatch()
        self.manifest = {}
        self.history = []
        self.desktop = None
        self.console = None
        self.recipe_cards = recipe_cards
        self.compatibility_jar = compatibility_jar
        self.loot_profile = 'true' if loot_profile is None and needs.loot_profile else loot_profile
        self.neoforge_version = neoforge_version
        self.scripts = needs.scripts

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
        if self.needs.modules:
            self.manifest['scriptModules'] = []
            for module in self.needs.modules:
                path = self.root / 'tools/probes' / module.path
                if not path.is_file():
                    raise ProbeError(f'声明的脚本模块不存在: {module.path}')
                self.manifest['scriptModules'].append(
                    dict(side=module.side, path=module.path, sha256=digest(path)))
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
        (server / 'eula.txt').write_text('eula=true\n', encoding='utf-8')
        (server / 'server.properties').write_text(
            launch.server_properties(self.needs, game_port=self.config['gamePort']), encoding='utf-8')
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
            write_json(tracking, launch.tracking_settings(settings, self.needs))
        if 'client' in self.needs.sides:
            (self.directory / 'client/options.txt').write_text(launch.client_options(self.needs), encoding='utf-8')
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
        self._cleanup.raise_if_failed()
        if side in self.processes:
            if self.processes[side].poll() is None:
                raise ProbeError(f'{side} 已在运行')
            self.stop(side)
        argv = [self.config.get('java') or self.launch['java'], '-Xmx' + str(self.config.get('heapGib', 2)) + 'G']
        if side in self.needs.script_sides:
            argv.append(f'-Dautojs.port={self.config[f"{side}McpPort"]}')
        argv.extend(self.launch[side])
        extra_jvm = launch.jvm_properties(self.needs, self.loot_profile)
        if extra_jvm:
            argv[1:1] = list(extra_jvm)
        if side == 'client':
            quick_play = ['--quickPlaySingleplayer', singleplayer_world] if singleplayer_world else [
                '--quickPlayMultiplayer', f'127.0.0.1:{self.config["gamePort"]}']
            argv += ['--username', 'UsbProbe', '--uuid', 'b9c5a31d4c87383899d08bb059420281',
                     '--accessToken', '0', *quick_play,
                     '--width', '1100', '--height', '720']
        environment = {key: value for key, value in os.environ.items() if not key.startswith('AUTOJS_')}
        desktop = None
        if side == 'client' and self.config.get('background', False):
            from .desktop import BackgroundDesktop
            if self.desktop is None:
                self.desktop = BackgroundDesktop()
            self.manifest['desktop'] = dict(self.desktop.state(), closed=False)
            desktop = self.desktop.name

        stamp = time.time_ns()
        stdout = self.directory / f'{side}-process-{stamp}.log'
        stderr = self.directory / f'{side}-process-{stamp}.err.log'
        ports = [self.config['gamePort']] if side == 'server' else []
        if side in self.needs.script_sides:
            ports.append(self.config[f'{side}McpPort'])
        entry = dict(side=side, pid=None, argv=argv, gameDir=str(self.directory / side),
                     log=stdout.name, errLog=stderr.name, exitCode=None, ports=ports, released=False)
        self.history.append(entry)
        self._live_entries[side] = entry
        # Ctrl+C 可能在进程句柄返回、登记前送达，先完成所有权移交再响应。
        pending_interrupt = False

        def defer_interrupt(signum, frame):
            nonlocal pending_interrupt
            pending_interrupt = True

        try:
            with stdout.open('xb') as output, stderr.open('xb') as error_output:
                handler = signal.signal(signal.SIGINT, defer_interrupt)
                try:
                    process = start_process(argv, self.directory / side, output, error_output=error_output,
                                            environment=environment, with_input=side == 'server', desktop=desktop,
                                            ownership=entry)
                    self.processes[side] = process
                    entry['pid'] = process.pid
                    self.metrics.game_jvms += 1
                finally:
                    signal.signal(signal.SIGINT, handler)
                if pending_interrupt:
                    raise KeyboardInterrupt
        except BaseException as error:
            entry['launchError'] = f'{type(error).__name__}: {error}'
            if side not in self.processes:
                if not entry['pid'] or entry['released']:
                    del self._live_entries[side]
                self.cleanup_errors.extend(f'{side} 启动回收: {message}' for message in entry.get('cleanupErrors', ()))
            raise
        write_json(self.directory / 'manifest.json', self.manifest)
        if side == 'server':
            self.console = ServerConsole(process, stdout, self.metrics)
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
        trace = self.directory / f'{side}-rpc-{process.pid}.jsonl'
        # 同端 PID 被操作系统复用时，不向旧轨迹追加另一套从 1 开始的 RPC 序号。
        trace.touch(exist_ok=False)
        control = AutoJS(self.config[f'{side}McpPort'], side, trace, process.pid, self.metrics, self.manifest)
        self.controls[side] = control
        with self.metrics.measure(side + '.autojs'):
            control.connect(process)
            self.install(side)
        return control

    def install(self, side: str):
        root = self.root / 'tools/probes'
        shared, *scripts = self.scripts[side]
        sources = [(root / shared).read_text(encoding='utf-8'),
                   f'Probe.runId = {json.dumps(self.directory.name)};']
        sources.extend((root / path).read_text(encoding='utf-8') for path in scripts)
        self.controls[side].install('\n'.join(sources))

    def reinstall(self, sides=None):
        """在重载后按声明重新安装已连接端的脚本模块。"""
        selected = tuple(sides) if sides is not None else tuple(
            side for side in self.controls if side in self.needs.script_sides)
        for side in selected:
            if side not in self.controls:
                raise ProbeError(f'{side} 未连接，无法重新安装脚本')
        for side in selected:
            self.install(side)
            if side == 'client':
                # Java 通知序列跨脚本重载保留；安装前积压的事件无法精确归属到某一代脚本。
                self.controls[side].notification_gap = True
                self.collect_notifications()

    def collect_notifications(self):
        client = self.controls.get('client')
        if (client is None or not client.script_generation or 'probeBridge' not in self.manifest
                or 'scripts/client.js' not in self.scripts.get('client', ())):
            return
        step = active_step.get()
        in_step = step is not None and not client.notification_gap
        owner = step if in_step else self.manifest
        cursor = client.notification_cursor
        try:
            events = client.evaluate(f'Probe.notifications({cursor})')
            if not isinstance(events, list):
                raise ProbeError('通知响应必须是序列')
            previous = cursor
            for event in events:
                if not isinstance(event, dict) or not is_js_integer(event.get('seq')) or event['seq'] <= previous:
                    raise ProbeError(f'通知序号无效: {event}')
                if (not is_js_integer(event.get('tick')) or not is_js_integer(event.get('timeMs'))
                        or not isinstance(event.get('type'), str) or not isinstance(event.get('text'), str)
                        or type(event.get('hidden')) is not bool):
                    raise ProbeError(f'通知缺少时点、类型、原文或可见性: {event}')
                if event['seq'] > previous + 1:
                    owner.setdefault('evidenceGaps', []).append(
                        f'客户端 PID {client.pid} 遗漏通知 {previous + 1}..{event["seq"] - 1}')
                previous = int(event['seq'])
            if events:
                destination = step['notifications'] if in_step else self.manifest.setdefault('sessionNotifications', [])
                rpc = client.last_rpc
                source = dict(pid=client.pid, scriptGeneration=client.script_generation, file=rpc['file'], rpcId=rpc['id'])
                if 'byteOffset' in rpc:
                    source.update(byteOffset=rpc['byteOffset'], byteLength=rpc['byteLength'])
                destination.extend(dict(event, **source) for event in events)
                client.notification_cursor = previous
            client.notification_gap = False
        except Exception as error:
            client.notification_gap = True
            owner.setdefault('evidenceGaps', []).append(f'客户端 PID {client.pid} 读取通知失败: {error}')

    @contextmanager
    def capture_logs(self, owner, field):
        """窗口覆盖开始时存活和窗口中新启动的进程；已退出的历史日志不再参与后续读回。"""
        def size(name):
            try:
                return (self.directory / name).stat().st_size
            except OSError as error:
                owner.setdefault('evidenceGaps', []).append(f'{name} 无法读取日志位置: {error}')
                return None

        channels = {'log': 'stdout', 'errLog': 'stderr'}
        initial_count = len(self.history)
        live = tuple(self._live_entries.values())
        offsets = {process[key]: size(process[key]) for process in live for key in channels}
        ranges = owner[field] = []
        try:
            yield
        finally:
            for process in (*live, *self.history[initial_count:]):
                for key, kind in channels.items():
                    name = process[key]
                    start = offsets.get(name, 0)
                    if start is None or (end := size(name)) is None:
                        continue
                    if end < start:
                        owner.setdefault('evidenceGaps', []).append(f'{name} 日志被截断: {start} → {end}')
                        continue
                    ranges.append(dict(side=process['side'], pid=process['pid'], file=name, kind=kind,
                                       byteOffset=start, byteLength=end - start))

    def require_live_processes(self):
        for side, process in self.processes.items():
            reports = list((self.directory / side / 'crash-reports').glob('crash-*.txt'))
            if reports or process.poll() is not None:
                log = self.directory / self._live_entries[side]['log']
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

    def _request_exit(self, side, process, entry):
        if process.poll() is not None:
            return
        if side == 'server':
            try:
                process.stdin.write('stop\n')
                process.stdin.flush()
            except BrokenPipeError:
                pass  # 退出码仍由自有进程报告。
        elif side in self.controls:
            self.collect_notifications()
            try:
                self.controls[side].evaluate('(Probe.type("net.minecraft.client.Minecraft").getInstance().stop(), true)',
                                             purpose='cleanup')
            except ProbeError:
                pass  # stop 可先关闭 MCP；退出状态由自有进程确认。

        deadline = time.monotonic() + 40
        if side == 'server':
            try:
                process.wait(timeout=15)
                return
            except subprocess.TimeoutExpired:
                self.capture_shutdown_stack(entry)
        try:
            process.wait(timeout=max(0, deadline - time.monotonic()))
        except subprocess.TimeoutExpired as error:
            stack = f'，线程栈 {entry["shutdownJstack"]}' if 'shutdownJstack' in entry else ''
            raise ProbeError(f'未正常退出{stack}') from error

    def stop(self, side: str):
        self._stop(side)
        self._cleanup.raise_if_failed()

    def _stop(self, side):
        process = self.processes.get(side)
        if process is None:
            return
        entry = self._live_entries[side]
        if entry.get('cleanupErrors'):
            # 未确认回收时保留登记，已尝试关闭的原生句柄不能复用。
            return

        label = f'{side} PID {process.pid}'
        before = len(self.cleanup_errors)
        with self._cleanup.step(f'{label} 退出请求失败'):
            self._request_exit(side, process, entry)

        release_start = len(self.cleanup_errors)
        with self._cleanup.step(f'{label} 回收进程失败'):
            entry['terminatedProcessTree'] = close_process(process)
            if process.returncode is None:
                raise ProbeError('未确认进程退出')
        check_released_ports(entry['ports'], self._cleanup)
        released = len(self.cleanup_errors) == release_start
        if process.returncode:
            self.cleanup_errors.append(f'{label} 退出码 {process.returncode}')
        entry.update(exitCode=process.returncode, released=released, cleanupErrors=self.cleanup_errors[before:])
        self.controls.pop(side, None)
        if side == 'server':
            self.console = None
        if released:
            del self._live_entries[side]
            del self.processes[side]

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

    def close(self) -> list[str]:
        """回收所有自有资源并写回清单；中断在收尾后传播，错误仍可从 cleanup_errors 读取。"""
        with self.metrics.measure('cleanup'):
            for side in ('client', 'server'):
                with self._cleanup.step(f'{side} 收尾失败'):
                    self._stop(side)
            if self.desktop:
                state = self.manifest.setdefault('desktop', dict(name=self.desktop.name, closed=False))
                with self._cleanup.step('读取隔离桌面状态失败'):
                    state.update(self.desktop.state())
                    if not state['isolated']:
                        self.cleanup_errors.append('后台 desktop 成为了输入桌面')
                with self._cleanup.step(f'回收隔离桌面 {self.desktop.name} 失败'):
                    self.desktop.close()
                    state['closed'] = True
                    self.desktop = None

        if self.manifest:
            self.manifest['cleanupErrors'] = self.cleanup_errors
            with self._cleanup.step('保存会话清单失败'):
                self.manifest['metrics'] = self.metrics.summary()
                write_json(self.directory / 'manifest.json', self.manifest)
        if self._cleanup.interruption is not None:
            raise self._cleanup.interruption
        return self.cleanup_errors
