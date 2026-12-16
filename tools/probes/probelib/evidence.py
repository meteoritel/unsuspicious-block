"""探针终态与证据的共享模型：发现项、附属产物与运行目录的归一化读取。"""
from dataclasses import asdict, dataclass, field
from pathlib import Path
import json
from typing import Any


PRIMARY_FILES = ('probe-run.json', 'batch.json', 'result.json', 'benchmark.json', 'tooltip-report.json')
FINDING_SEVERITIES = ('info', 'warn', 'error')


@dataclass(frozen=True)
class Finding:
    """面向复核者与摘要的发现项；不直接参与用例状态判定。"""

    id: str
    severity: str
    message: str
    data: Any = None

    def __post_init__(self):
        if self.severity not in FINDING_SEVERITIES:
            raise ValueError(f'未知发现项级别: {self.severity}')

    def as_dict(self) -> dict:
        return asdict(self)


@dataclass(frozen=True)
class Artifact:
    """用例附属产物，报告统一按此结构渲染链接。"""

    kind: str
    label: str
    path: str
    meta: dict = field(default_factory=dict)

    def as_dict(self) -> dict:
        return asdict(self)


def load_primary(run_dir: Path) -> tuple[str | None, dict]:
    """按统一优先级读取运行目录的主记录。"""
    for filename in PRIMARY_FILES:
        candidate = run_dir / filename
        if candidate.is_file():
            return filename, json.loads(candidate.read_text(encoding='utf-8'))
    return None, {}


def discover_bases(run_dir: Path, primary_name: str | None, primary: dict) -> list[Path]:
    """按主记录里的会话/场景标识定位分端证据目录。"""
    bases: list[Path] = []
    if primary_name == 'probe-run.json':
        for session in primary.get('sessions', ()):
            if isinstance(session, dict) and session.get('name'):
                bases.append(run_dir / session['name'])
    elif primary_name == 'batch.json':
        for item in primary.get('items', ()):
            if isinstance(item, dict) and item.get('name'):
                bases.append(run_dir / item['name'])
    elif primary_name == 'tooltip-report.json':
        for loc in primary.get('locales', ()):
            if isinstance(loc, dict) and loc.get('lang'):
                bases.append(run_dir / loc['lang'])
    else:
        for child in sorted(run_dir.iterdir()):
            if child.is_dir() and (child / 'manifest.json').is_file():
                bases.append(child)
    return bases


def case_entries(primary_name: str | None, primary: dict) -> list[dict]:
    """把不同主记录的用例列表归一化为 case 字典序列。"""
    if primary_name == 'probe-run.json':
        return [case for case in primary.get('cases', ()) if isinstance(case, dict)]
    if primary_name == 'batch.json':
        return [item for item in primary.get('items', ()) if isinstance(item, dict)]
    if primary_name is None:
        return []
    return [primary]


def case_findings(case: dict) -> list[dict]:
    return [item for item in case.get('findings', ()) if isinstance(item, dict)]


def case_artifacts(case: dict) -> list[dict]:
    return [item for item in case.get('artifacts', ()) if isinstance(item, dict) and item.get('path')]


def collect_findings(cases: list[dict]) -> list[dict]:
    """为摘要投影带用例归属的发现项。"""
    entries = []
    for case in cases:
        name = str(case.get('name', 'unknown'))
        for finding in case_findings(case):
            entries.append(dict(case=name, **finding))
    return entries

