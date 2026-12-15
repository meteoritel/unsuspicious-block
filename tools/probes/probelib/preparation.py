"""只在同一批次内共享已校验的 Gradle 产物，保留启动参数使用的绝对路径。"""
from dataclasses import dataclass
import hashlib
import json
import os
from pathlib import Path
import shutil
import tempfile

from .autojs import ProbeError
from .environment import validate_mod_jar
from .processes import close_process, start_process


def digest(path: Path) -> str:
    with path.open('rb') as stream:
        return hashlib.file_digest(stream, 'sha256').hexdigest()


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


def build_key(root, arguments, host_sha, java):
    project = Path(arguments[arguments.index('-p') + 1])
    wrapper = root / ('gradlew.bat' if os.name == 'nt' else 'gradlew')
    files = [wrapper, root / 'gradle.properties', project / 'build.gradle', project / 'settings.gradle']
    gradle_home = Path(os.environ.get('GRADLE_USER_HOME', Path.home() / '.gradle'))
    files.extend(path for path in (project / 'gradle.properties', gradle_home / 'gradle.properties',
                                   gradle_home / 'init.gradle', gradle_home / 'init.gradle.kts') if path.is_file())
    for folder in (root / 'gradle/wrapper', project / 'src', gradle_home / 'init.d'):
        if folder.is_dir():
            files.extend(sorted(path for path in folder.rglob('*') if path.is_file()))
    java_home = os.environ.get('JAVA_HOME')
    executable = 'java.exe' if os.name == 'nt' else 'java'
    launcher = Path(java_home) / 'bin' / executable if java_home else shutil.which(executable)
    if not launcher:
        return None
    env = {key: value for key, value in os.environ.items()
           if key.startswith(('JAVA_', 'JDK_', 'GRADLE_', 'ORG_GRADLE_PROJECT_'))}
    try:
        for path in dict.fromkeys((Path(launcher).resolve(), Path(java or launcher).resolve())):
            files.extend((path, path.parents[1] / 'release'))
        sources = [(str(path), digest(path)) for path in files]
    except OSError:
        return None
    return hashlib.sha256(json.dumps([arguments, host_sha, sources, env], sort_keys=True).encode()).hexdigest()


def read_launch(directory, sides, minecraft, version, recipe_cards, *, repo_name=None):
    launch = json.loads((directory / 'launch.json').read_text(encoding='utf-8'))
    if (minecraft, version) != (launch['minecraft'], launch['neoforge']):
        raise ProbeError('当前探针启动材料的 Minecraft 或 NeoForge 版本不符')
    for side in sides:
        required = [directory / f'{side}Run{name}.txt' for name in ('Classpath', 'VmArgs', 'ProgramArgs')]
        if [Path(arg[1:]) for arg in launch[side] if arg.startswith('@')] != required:
            raise ProbeError(f'{side} 启动参数路径与准备目录不符')
        for path in [*required, directory / f'{side}LegacyClasspath.txt', directory / f'{side}Log4j2.xml']:
            if not path.is_file():
                raise ProbeError(f'缺少启动材料: {path}')
    for path in directory.glob('*Classpath.txt'):
        text = path.read_text(encoding='utf-8').replace('\\\\', '/').replace('\\', '/')
        repo_build = f'{repo_name}/neoforge/build' if repo_name else '/neoforge/build'
        if '/classes/java/main' in text or '/resources/main' in text or repo_build in text:
            raise ProbeError(f'运行面混入宿主源码: {path}')
    if recipe_cards:
        validate_mod_jar(Path(launch['jeiJar']), 'jei')
    return launch


def materialize_launch(source, target):
    shutil.copytree(source, target)
    source_text = str(source)
    target_text = str(target)
    for path in target.glob('*RunVmArgs.txt'):
        content = path.read_text(encoding='utf-8')
        content = content.replace(source_text.replace('\\', '\\\\'),
                                  target_text.replace('\\', '\\\\'))
        content = content.replace(source_text, target_text)
        content = content.replace(source.as_posix(), target.as_posix())
        path.write_text(content, encoding='utf-8', newline='\n')
    launch_path = target / 'launch.json'
    launch = json.loads(launch_path.read_text(encoding='utf-8'))
    for side in ('server', 'client'):
        if side in launch:
            launch[side] = [argument.replace(source_text, target_text) for argument in launch[side]]
    launch_path.write_text(json.dumps(launch, indent=2) + '\n', encoding='utf-8', newline='\n')


@dataclass(frozen=True)
class Prepared:
    directory: Path
    files: dict[Path, str]

    def intact(self):
        try:
            return all(digest(path) == expected for path, expected in self.files.items())
        except OSError:
            return False


class PreparationBatch:
    def __init__(self, directory: Path | None = None):
        self.directory = directory
        self.entries = {}

    def obtain(self, runtime, kind, arguments, log, validate, host_sha):
        root = runtime.root
        metrics = runtime.metrics
        key = None
        if self.directory is not None:
            key = build_key(root, arguments(Path('.')), host_sha, runtime.config.get('java'))
        record = dict(kind=kind, key=key, status='private' if key is None else 'miss')
        metrics.preparations.append(record)
        if key is not None:
            cached = self.entries.get(key)
            if cached and cached.intact():
                record.update(status='hit', directory=str(cached.directory))
                return cached.directory
            if cached:
                record['status'] = 'invalidated'
                del self.entries[key]
            self.directory.mkdir(exist_ok=True)
            directory = Path(tempfile.mkdtemp(prefix=kind + '-', dir=self.directory))
        else:
            directory = runtime.directory / kind
        record['directory'] = str(directory)
        with metrics.measure('gradle.' + kind):
            metrics.gradle_calls += 1
            gradle(root, arguments(directory), runtime.directory / log)
        if key is not None or kind != 'launch':
            files = validate(directory)
        if key is not None:
            hashes = {path: digest(path) for path in files}
            if key != build_key(root, arguments(Path('.')), host_sha, runtime.config.get('java')):
                raise ProbeError(f'{kind} 准备期间构建输入发生变化')
            self.entries[key] = Prepared(directory, hashes)
        return directory
