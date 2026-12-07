"""独立启动材料与隔离存档的所有权。"""
from dataclasses import dataclass
from functools import cache
import hashlib
import json
import os
from pathlib import Path
import shutil
import socket
import subprocess
import sys
import time
import tomllib
import zipfile

from .autojs import AutoJS, ProbeError
from .console import ServerConsole
from .processes import close_process, start_process
from .workspace import resolve_session_directory


WITH_CLIENT = ('server', 'client')
RECIPE_CARD_DIR = Path('tools/probes/recipe_cards')
PORT_DEFAULTS = {'serverMcpPort': 25585, 'clientMcpPort': 25586, 'gamePort': 25575}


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
    wiki_desert: bool = False

    @property
    def script_sides(self):
        return self.sides if self.autojs is None else self.autojs

    def describe(self):
        return dict(sides=self.sides, autojs=self.script_sides, fixtures=self.fixtures,
                    recipeCards=self.recipe_cards, ownWorld=self.own_world, language=self.language,
                    lootDebug=self.loot_debug, lootFixture=self.loot_fixture, wikiDesert=self.wiki_desert)


def write_json(path: Path, value):
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(json.dumps(value, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')


def digest(path: Path) -> str:
    with path.open('rb') as stream:
        return hashlib.file_digest(stream, 'sha256').hexdigest()


def validate_mod_jar(path: Path, mod_id: str) -> Path:
    jar = path.resolve(strict=True)
    with zipfile.ZipFile(jar) as archive:
        metadata = tomllib.loads(archive.read('META-INF/neoforge.mods.toml').decode('utf-8'))
        if mod_id not in {mod['modId'] for mod in metadata['mods']}:
            raise ProbeError(f'JAR 缺少 NeoForge 模组 {mod_id}: {jar}')
    return jar


def read_config(path: Path, script_sides: tuple[str, ...]) -> dict:
    config = json.loads(path.read_text(encoding='utf-8'))
    if not isinstance(config, dict):
        raise ProbeError('探针配置须为 JSON 对象')
    if script_sides:
        for key, mod_id in (('autojsJar', 'autojs'), ('rhinoJar', 'rhino')):
            config[key] = str(validate_mod_jar(Path(config[key]), mod_id))
    if config.get('acceptEula') is not True:
        raise ProbeError('首次运行需接受 Minecraft EULA，并在本地配置显式设置 acceptEula=true')
    keys = ('gamePort', *(f'{side}McpPort' for side in script_sides))
    ports = [config.setdefault(key, PORT_DEFAULTS[key]) for key in keys]
    if any(type(port) is not int or not 1024 <= port <= 65535 for port in ports) or len(set(ports)) != len(ports):
        raise ProbeError('游戏与 MCP 端口需互异且位于 1024..65535')
    for port in ports:
        with socket.socket() as listener:
            listener.bind(('127.0.0.1', port))
    return config


def read_artifact(path: Path) -> dict:
    host = json.loads(path.read_text(encoding='utf-8'))
    if not isinstance(host, dict) or any(not isinstance(host.get(key), str) or not host[key]
                                        for key in ('jar', 'kit', 'minecraft', 'neoforge')):
        raise ProbeError('产物 manifest 需要 jar、kit、minecraft、neoforge 字符串')
    Path(host['jar']).resolve(strict=True)
    return host


def read_recipe_card_artifact(path: Path, host: dict) -> dict:
    """读取并校验工具专属产物，防止探针加载错误版本的客户端 Mod。"""
    try:
        artifact = json.loads(path.read_text(encoding='utf-8'))
    except FileNotFoundError as error:
        raise ProbeError(f'配方卡片工具产物清单不存在：{path}') from error
    if not isinstance(artifact, dict) or any(not isinstance(artifact.get(key), str) or not artifact[key]
                                            for key in ('jar', 'minecraft', 'neoforge', 'jei')):
        raise ProbeError('配方卡片产物 manifest 需要 jar、minecraft、neoforge、jei 字符串')
    expected_jei = None
    for line in (Path(__file__).resolve().parents[3] / 'gradle.properties').read_text(encoding='utf-8').splitlines():
        if line.startswith('jei_version='):
            expected_jei = line.split('=', 1)[1].strip()
            break
    if (artifact['minecraft'], artifact['neoforge']) != (host['minecraft'], host['neoforge']) \
            or (expected_jei is not None and artifact['jei'] != expected_jei):
        raise ProbeError('配方卡片工具与宿主 Minecraft、NeoForge 或 JEI 版本不一致')
    jar = validate_mod_jar(Path(artifact['jar']), 'usb_recipe_cards')
    return dict(artifact, jar=str(jar), sha256=digest(jar))


def gradle(root: Path, arguments: list[str], log: Path):
    wrapper = root / ('gradlew.bat' if os.name == 'nt' else 'gradlew')
    command = [str(wrapper), '--no-daemon', '--console=plain', *arguments]
    with log.open('w', encoding='utf-8') as output:
        process = start_process(command, root, output)
        try:
            code = process.wait()
        finally:
            if close_process(process):
                output.write('\n探针已回收 Gradle 进程树中的剩余进程。\n')
    if code:
        raise ProbeError(f'Gradle 退出 {code}: {log}')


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
                 loot_profile=None, compatibility_jar=None, neoforge_version=None):
        self.root, self.config = root, config
        self.directory = resolve_session_directory(root, directory)
        self.needs = needs
        self.processes = {}
        self.outputs = {}
        self.controls = {}
        self.launch = {}
        self.manifest = {}
        self.history = []
        self.desktop = None
        self.console = None
        self.recipe_cards = recipe_cards
        self.compatibility_jar = compatibility_jar
        self.loot_profile = loot_profile
        self.neoforge_version = neoforge_version
        self.recipe_card_artifact = None

    def prepare(self, artifact: Path, recipe_card_artifact: Path | None = None, *,
                installed_server: Path | None = None, extra_mods: tuple[Path, ...] = (),
                offline: bool = False, world: Path | None = None):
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
        if self.recipe_cards is not None:
            tool_runtime = self.root / RECIPE_CARD_DIR / 'runtime'
            tool_manifest = recipe_card_artifact or tool_runtime / 'build/artifact.json'
            if recipe_card_artifact is not None and not tool_manifest.exists():
                raise ProbeError(f'指定的配方卡片工具产物清单不存在：{tool_manifest}')
            if recipe_card_artifact is None:
                gradle(self.root, ['-p', str(tool_runtime), 'writeToolArtifact'],
                      self.directory / 'recipe-cards-build.log')
            self.recipe_card_artifact = read_recipe_card_artifact(tool_manifest, host)

        launch_dir = self.directory / 'launch'
        launch_version = self.neoforge_version or host['neoforge']
        developer_sides = tuple(side for side in self.needs.sides
                                if side != 'server' or installed_server is None)
        if developer_sides:
            runtime = self.root / 'tools/probes/runtime'
            runtime_args = ['-p', str(runtime), f'-Pprobe_sides={",".join(developer_sides)}',
                            f'-Pprobe_neoforge_version={launch_version}',
                            f'-Pprobe_launch_dir={launch_dir}']
            if self.recipe_cards is not None:
                runtime_args.append('-Pinclude_recipe_cards=true')
            if offline:
                runtime_args.append('--offline')
            runtime_args.append('prepareProbeRuntime')
            gradle(self.root, runtime_args, self.directory / 'prepare.log')
            self.launch = json.loads((launch_dir / 'launch.json').read_text(encoding='utf-8'))
        if installed_server is not None:
            installed = self.installed_launch(installed_server, launch_dir, host['minecraft'], launch_version)
            self.launch = installed | self.launch
            write_json(launch_dir / 'launch.json', self.launch)
        if (host['minecraft'], launch_version) != (self.launch['minecraft'], self.launch['neoforge']):
            raise ProbeError('当前探针启动材料的 Minecraft 或 NeoForge 版本不符')
        if self.recipe_cards is not None and self.launch.get('jei') != self.recipe_card_artifact['jei']:
            raise ProbeError('探针启动面未包含与工具匹配的 JEI runtime')
        # 独立工程无需宿主输出；意外接入源码时提前拒绝。
        for path in launch_dir.glob('*Classpath.txt'):
            text = path.read_text(encoding='utf-8').replace('\\\\', '/').replace('\\', '/')
            if '/classes/java/main' in text or '/resources/main' in text or 'unsuspiciousBlock-1.21.1-multi/neoforge/build' in text:
                raise ProbeError(f'运行面混入宿主源码: {path}')
        scripts = []
        if self.needs.script_sides:
            scripts = [Path(self.config['autojsJar']), Path(self.config['rhinoJar'])]
        jars = [host_jar, *scripts]
        resolved_extras = list(extra_mods)
        if self.needs.loot_fixture:
            fixture_dir = self.root / 'tools/probes/loot_injection/fixture'
            build = ['-p', str(fixture_dir), f'-Pprobe_neoforge_version={launch_version}', 'jar']
            if offline:
                build.append('--offline')
            gradle(self.root, build, self.directory / 'fixture-build.log')
            resolved_extras.append(fixture_dir / 'build/libs/loot-injection-fixture.jar')
        extras = [dict(path=str(jar.resolve(strict=True)), sha256=digest(jar)) for jar in resolved_extras]
        filenames = [jar.name for jar in jars] + [Path(entry['path']).name for entry in extras]
        if len(set(filenames)) != len(filenames):
            raise ProbeError('宿主、脚本依赖和附加模组的文件名须互异')
        self.manifest = dict(artifactMode='jar', host=host, nested=nested,
                             dependencies=[dict(path=str(jar), sha256=digest(jar)) for jar in jars],
                             launch=self.launch, processes=self.history, needs=self.needs.describe(), fixtures={},
                             extraMods=extras)
        if self.compatibility_jar is not None:
            self.manifest['compatibilityDependencies'] = [
                dict(path=str(self.compatibility_jar), sha256=digest(self.compatibility_jar))]
        if self.recipe_card_artifact is not None:
            self.manifest['recipeCardTool'] = self.recipe_card_artifact
            jei = Path(self.launch['jeiJar'])
            self.manifest['clientDependencies'] = [
                dict(path=self.recipe_card_artifact['jar'], sha256=self.recipe_card_artifact['sha256']),
                dict(path=str(jei), sha256=digest(jei)),
            ]
        write_json(self.directory / 'manifest.json', self.manifest)
        for side in self.needs.sides:
            game = self.directory / side
            (game / 'mods').mkdir(parents=True)
            scripted = side in self.needs.script_sides
            side_jars = self.manifest['dependencies'] if scripted else self.manifest['dependencies'][:1]
            side_jars = side_jars + extras + self.manifest.get('compatibilityDependencies', [])
            if side == 'client':
                side_jars = side_jars + self.manifest.get('clientDependencies', [])
            for entry in side_jars:
                jar = Path(entry['path'])
                shutil.copy2(jar, game / 'mods' / jar.name)
                if digest(game / 'mods' / jar.name) != entry['sha256']:
                    raise ProbeError(f'复制期间发布物变化: {jar}')
            if scripted:
                write_json(game / 'config/autojs.json', dict(enabled=True, unrestricted=True,
                           bindAddress='127.0.0.1', port=self.config[f'{side}McpPort'],
                           enableServerSide=True, enableClientSide=True, evalTimeoutMs=3000,
                           maxResultChars=100000, logEval=True))
        server = self.directory / 'server'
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
        (server / 'server.properties').write_text(
            f'server-ip=127.0.0.1\nserver-port={self.config["gamePort"]}\nonline-mode=false\n'
            f'level-type=minecraft:flat\nlevel-seed=1\nspawn-protection=0\nview-distance={view_distance}\n'
            'simulation-distance=3\n'
            'max-players=1\nallow-flight=true\ngamemode=survival\ndifficulty=peaceful\n'
            f'function-permission-level=2\n{generator}', encoding='utf-8')
        resources = self.root / 'tools/probes/datapack'
        if world is not None:
            shutil.copytree(world, server / 'world', ignore=shutil.ignore_patterns(
                'session.lock', 'unsuspiciousblock_loot_probability.dat'))
        if self.needs.fixtures:
            pack = server / 'world/datapacks/usb_probe'
            for relative in dict.fromkeys(('pack.mcmeta', *self.needs.fixtures)):
                target = pack / relative
                target.parent.mkdir(parents=True, exist_ok=True)
                shutil.copy2(resources / relative, target)
                self.manifest['fixtures'][relative] = digest(target)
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

    def start(self, side: str, *, wait_for_tick: bool = False):
        if side not in self.needs.sides:
            raise ProbeError(f'会话未声明 {side}')
        if side in self.processes:
            if self.processes[side].poll() is None:
                raise ProbeError(f'{side} 已在运行')
            self.stop(side)
        output = (self.directory / f'{side}-process-{time.time_ns()}.log').open('w', encoding='utf-8')
        self.outputs[side] = output
        argv = [self.config.get('java', self.launch['java']), '-Xmx' + str(self.config.get('heapGib', 2)) + 'G']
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
            argv += ['--username', 'UsbProbe', '--uuid', 'b9c5a31d4c87383899d08bb059420281',
                     '--accessToken', '0', '--quickPlayMultiplayer', f'127.0.0.1:{self.config["gamePort"]}',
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
            process = start_process(argv, self.directory / side, output, environment=environment,
                                    with_input=side == 'server', desktop=desktop)
        except BaseException:
            output.close()
            self.outputs.pop(side)
            raise
        self.processes[side] = process
        self.history.append(dict(side=side, pid=process.pid, argv=argv, gameDir=str(self.directory / side),
                                 log=Path(output.name).name, exitCode=None))
        write_json(self.directory / 'manifest.json', self.manifest)
        if side == 'server':
            self.console = ServerConsole(process, Path(output.name))
            self.console.wait_ready()
            if wait_for_tick:
                marker = f'usb-probe-ready-{process.pid}'
                self.console.command('say ' + marker)
                self.console.wait(lambda line, _: line.endswith('[Server] ' + marker) or None,
                                  timeout=150, description='等待首个可用的服务端 tick')
        if side not in self.needs.script_sides:
            return
        control = AutoJS(self.config[f'{side}McpPort'], side, self.directory / f'{side}-rpc-{process.pid}.jsonl')
        self.controls[side] = control
        control.connect(process)
        self.install(side)
        return control

    def install(self, side: str):
        source = (self.root / 'tools/probes/scripts/shared.js').read_text(encoding='utf-8')
        source += f'\nProbe.runId = {json.dumps(self.directory.name)};\n'
        source += (self.root / f'tools/probes/scripts/{side}.js').read_text(encoding='utf-8')
        if side == 'client':
            source += (self.root / 'tools/probes/scripts/ui.js').read_text(encoding='utf-8')
            if self.recipe_cards is not None:
                source += '\n' + (self.root / RECIPE_CARD_DIR / 'export.js').read_text(encoding='utf-8')
        self.controls[side].install(source)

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
                try:
                    process.wait(timeout=40)
                except subprocess.TimeoutExpired:
                    forced = True
        finally:
            try:
                entry['terminatedProcessTree'] = close_process(process)
            finally:
                self.outputs.pop(side).close()
                self.controls.pop(side, None)
                self.processes.pop(side)
                if side == 'server':
                    self.console = None
                entry['exitCode'] = process.returncode
                write_json(self.directory / 'manifest.json', self.manifest)
        if forced:
            raise ProbeError(f'{side} 未正常退出，已终止自有 PID {process.pid}')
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
