"""探针运行环境的单一配置模型、校验与共享会话入口。"""
from dataclasses import asdict, dataclass, fields
import json
from pathlib import Path
import shutil
import socket
import tomllib
import zipfile

from .autojs import ProbeError
from .workspace import RUN_DIR_HELP, resolve_run_directory


DEFAULT_CONFIG_PATH = Path('.local/probes.json')
EXAMPLE_CONFIG_PATH = Path('tools/probes/config.example.json')
PORT_DEFAULTS = {'serverMcpPort': 25585, 'clientMcpPort': 25586, 'gamePort': 25575}


@dataclass(frozen=True)
class ProbeEnvironment:
    """探针本地环境配置契约；所有允许键及其默认值均以此处为唯一真源。"""

    autojsJar: str = ''
    rhinoJar: str = ''
    sparkJar: str = ''
    acceptEula: bool = False
    background: bool = False
    java: str = ''
    heapGib: int = 2
    serverMcpPort: int = 25585
    clientMcpPort: int = 25586
    gamePort: int = 25575


ALLOWED_KEYS = frozenset(field.name for field in fields(ProbeEnvironment))


def example_config_dict() -> dict:
    """生成示例配置结构，保证键集合与 ProbeEnvironment 一致。"""
    sample = asdict(ProbeEnvironment(
        autojsJar='D:/path/to/unsuspiciousBlock/.local/probes/dependences/AutoJS-neoforge-1.21.1-1.0.0.jar',
        rhinoJar='D:/path/to/unsuspiciousBlock/.local/probes/dependences/rhino-2101.2.7-build.81.jar',
        background=True,
    ))
    return sample


def mod_ids(jar: Path) -> set[str]:
    """读取 NeoForge 模组 JAR 声明的 modId 集合。"""
    with zipfile.ZipFile(jar) as archive:
        descriptor = 'META-INF/neoforge.mods.toml'
        if descriptor not in archive.namelist():
            return set()
        metadata = tomllib.loads(archive.read(descriptor).decode('utf-8'))
    return {mod['modId'] for mod in metadata['mods']}


def validate_mod_jar(path: Path, mod_id: str) -> Path:
    """校验路径存在且包含指定 NeoForge modId。"""
    jar = path.resolve(strict=True)
    if mod_id not in mod_ids(jar):
        raise ProbeError(f'JAR 缺少 NeoForge 模组 {mod_id}: {jar}')
    return jar


def read_artifact(path: Path) -> dict:
    """读取并校验宿主 writeProbeArtifact 生成的产物清单。"""
    host = json.loads(path.read_text(encoding='utf-8'))
    if not isinstance(host, dict) or any(not isinstance(host.get(key), str) or not host[key]
                                        for key in ('jar', 'kit', 'minecraft', 'neoforge')):
        raise ProbeError('产物 manifest 需要 jar、kit、minecraft、neoforge 字符串')
    Path(host['jar']).resolve(strict=True)
    return host


def _validate_java(value: object) -> str:
    if not isinstance(value, str):
        raise ProbeError('配置项 java 须为字符串路径或空字符串')
    trimmed = value.strip()
    if not trimmed:
        return ''
    candidate = Path(trimmed)
    if candidate.is_file():
        return str(candidate.resolve())
    resolved = shutil.which(trimmed)
    if resolved:
        return str(Path(resolved).resolve())
    raise ProbeError(f'配置项 java 指向的可执行文件不存在: {value}')


def _validate_heap_gib(value: object) -> int:
    if type(value) is not int or not 1 <= value <= 64:
        raise ProbeError(f'配置项 heapGib 须为 1..64 的正整数: {value!r}')
    return value


def _validate_bool(name: str, value: object) -> bool:
    if type(value) is not bool:
        raise ProbeError(f'配置项 {name} 须为布尔值: {value!r}')
    return value


def load_environment(
    path: Path,
    script_sides: tuple[str, ...] = (),
    *,
    require_eula: bool = True,
    check_ports: bool = True,
    bind_ports: bool = True,
    overrides: dict | None = None,
) -> tuple[dict, dict[str, str]]:
    """加载并严格校验探针环境配置，返回生效配置字典与各键来源。"""
    raw = json.loads(path.read_text(encoding='utf-8'))
    if not isinstance(raw, dict):
        raise ProbeError('探针配置须为 JSON 对象')
    unknown = sorted(set(raw) - ALLOWED_KEYS)
    if unknown:
        raise ProbeError(f'未知配置键: {", ".join(unknown)}')

    defaults = asdict(ProbeEnvironment())
    config = dict(defaults)
    sources = {key: 'default' for key in defaults}
    for key, value in raw.items():
        config[key] = value
        sources[key] = 'file'
    if overrides:
        for key, value in overrides.items():
            if key not in ALLOWED_KEYS:
                raise ProbeError(f'未知配置键: {key}')
            if value is not None:
                config[key] = value
                sources[key] = 'cli'

    config['acceptEula'] = _validate_bool('acceptEula', config['acceptEula'])
    config['background'] = _validate_bool('background', config['background'])
    config['heapGib'] = _validate_heap_gib(config['heapGib'])
    config['java'] = _validate_java(config['java'])

    if script_sides:
        for key, mod_id in (('autojsJar', 'autojs'), ('rhinoJar', 'rhino')):
            raw_jar = config.get(key)
            if not isinstance(raw_jar, str) or not raw_jar.strip():
                raise ProbeError(f'启用 AutoJS 时须在配置中提供 {key}')
            config[key] = str(validate_mod_jar(Path(raw_jar), mod_id))
    else:
        for key in ('autojsJar', 'rhinoJar'):
            if not isinstance(config.get(key), str):
                raise ProbeError(f'配置项 {key} 须为字符串')

    spark = config.get('sparkJar')
    if not isinstance(spark, str):
        raise ProbeError('配置项 sparkJar 须为字符串')
    config['sparkJar'] = str(validate_mod_jar(Path(spark), 'spark')) if spark.strip() else ''

    if require_eula and config['acceptEula'] is not True:
        raise ProbeError('首次运行需接受 Minecraft EULA，并在本地配置显式设置 acceptEula=true')

    if check_ports:
        port_keys = ('gamePort', *(f'{side}McpPort' for side in script_sides)) if script_sides else tuple(PORT_DEFAULTS)
        ports = [config[key] for key in port_keys]
        if any(type(port) is not int or not 1024 <= port <= 65535 for port in ports) or len(set(ports)) != len(ports):
            raise ProbeError('游戏与 MCP 端口需互异且位于 1024..65535')
        if bind_ports:
            for port in ports:
                with socket.socket() as listener:
                    listener.bind(('127.0.0.1', port))
    return config, sources


def read_config(path: Path, script_sides: tuple[str, ...]) -> dict:
    """读取并校验运行所需的探针环境配置。"""
    config, _ = load_environment(path, script_sides)
    return config


def runtime_gradle_args(
    runtime_dir: Path,
    sides: tuple[str, ...],
    neoforge_version: str,
    launch_dir: Path,
    *,
    recipe_cards: bool = False,
    offline: bool = False,
) -> list[str]:
    """构建独立运行时准备工程的 Gradle 参数。"""
    args = [
        '-p', str(runtime_dir),
        f'-Pprobe_sides={",".join(sides)}',
        f'-Pprobe_neoforge_version={neoforge_version}',
        f'-Pprobe_launch_dir={launch_dir}',
    ]
    if recipe_cards:
        args.append('-Pinclude_recipe_cards=true')
    if offline:
        args.append('--offline')
    args.append('prepareProbeRuntime')
    return args


def bridge_gradle_args(
    bridge_dir: Path,
    neoforge_version: str,
    host_jar: Path,
    build_dir: Path,
    *,
    offline: bool = False,
) -> list[str]:
    """构建探针桥接工程的 Gradle 参数。"""
    args = [
        '-p', str(bridge_dir),
        f'-Pprobe_neoforge_version={neoforge_version}',
        f'-Pprobe_host_jar={host_jar}',
        f'-Pprobe_build_dir={build_dir}',
        'jar',
    ]
    if offline:
        args.append('--offline')
    return args


def fixture_gradle_args(
    fixture_dir: Path,
    neoforge_version: str,
    host_jar: Path,
    build_dir: Path,
    *,
    offline: bool = False,
    datapack_glms: bool = False,
) -> list[str]:
    """构建战利品注入夹具工程的 Gradle 参数。"""
    args = [
        '-p', str(fixture_dir),
        f'-Pprobe_host_jar={host_jar}',
        f'-Pprobe_neoforge_version={neoforge_version}',
        f'-Pprobe_build_dir={build_dir}',
        'jar',
    ]
    if datapack_glms:
        args.insert(-1, '-Pprobe_datapack_glms=true')
    if offline:
        args.append('--offline')
    return args


def add_session_arguments(
    parser,
    *,
    artifact_default: Path | None = None,
    config_default: Path | None = None,
    run_dir_aliases: tuple[str, ...] = ('--run-dir',),
    run_dir_dest: str = 'run_dir',
    include_neoforge: bool = False,
    include_offline: bool = False,
    include_heap: bool = False,
):
    """向命令解析器注册统一的探针环境与运行目录参数。"""
    parser.add_argument('--config', type=Path, default=config_default, help='本地依赖配置，默认 .local/probes.json')
    parser.add_argument(*run_dir_aliases, dest=run_dir_dest, type=Path, help=RUN_DIR_HELP)
    parser.add_argument('--artifact', type=Path, default=artifact_default, help='宿主 artifact.json 路径')
    parser.add_argument('--background', action='store_true', help='在独立 Windows desktop 运行客户端，不抢焦点或鼠标')
    if include_neoforge:
        parser.add_argument('--neoforge', help='显式覆盖本次会话的 NeoForge 版本（不可低于宿主声明版本）')
    if include_offline:
        parser.add_argument('--offline', action='store_true', help='使用 Gradle 离线缓存')
    if include_heap:
        parser.add_argument('--heap-gib', type=int, help='覆盖本地配置的 JVM 最大堆（GiB）')


def apply_cli_overrides(config: dict, args) -> dict:
    """将命令行参数中的环境覆盖项写入已加载配置。"""
    if getattr(args, 'background', False):
        config['background'] = True
    heap = getattr(args, 'heap_gib', None)
    if heap is not None:
        config['heapGib'] = _validate_heap_gib(heap)
    return config


def open_session(root: Path, args, needs, prefix: str, **runtime_options):
    """统一执行目录解析、环境校验与隔离会话构建。"""
    from .runtime import Runtime

    requested = getattr(args, 'run_dir', None)
    if requested is None:
        requested = getattr(args, 'output', None)
    directory = resolve_run_directory(root, requested, prefix=prefix)
    config_path = args.config or (root / DEFAULT_CONFIG_PATH)
    overrides = {}
    if getattr(args, 'background', False):
        overrides['background'] = True
    if getattr(args, 'heap_gib', None) is not None:
        overrides['heapGib'] = args.heap_gib
    config, _ = load_environment(config_path, needs.script_sides, overrides=overrides)
    if getattr(args, 'artifact', None) is not None:
        read_artifact(args.artifact)
    directory.mkdir(parents=True)
    print(f'证据目录 {directory}', flush=True)
    return Runtime(
        root,
        directory,
        config,
        needs,
        neoforge_version=getattr(args, 'neoforge', None),
        **runtime_options,
    )
