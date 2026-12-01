"""探针运行目录的命名与归属。"""
from datetime import datetime
from pathlib import Path

from .autojs import ProbeError


RUNS_DIR = Path('.local/probes/runs')
RUN_DIR_HELP = f'{RUNS_DIR.as_posix()}/ 下尚不存在的子目录'


def resolve_session_directory(root: Path, directory: Path) -> Path:
    workspace = root.resolve() / RUNS_DIR
    path = directory.resolve()
    if path == workspace or not path.is_relative_to(workspace):
        raise ProbeError(f'运行目录须位于 {workspace} 下: {path}')
    return path


def resolve_run_directory(root: Path, requested: Path | None = None, *, prefix: str = '') -> Path:
    """解析新运行目录，保留调用方在准备完成后原子创建目录的时机。"""
    if requested is None:
        requested = root / RUNS_DIR / f'{prefix}{datetime.now():%Y%m%d-%H%M%S-%f}'
    directory = resolve_session_directory(root, requested)
    if directory.exists():
        raise ProbeError(f'运行目录须尚不存在: {directory}')
    return directory
