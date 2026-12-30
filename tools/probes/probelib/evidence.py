"""探针终态与证据的共享模型：发现项、附属产物与运行目录的归一化读取。"""
from dataclasses import asdict, dataclass, field
from pathlib import Path
import json
from typing import Any

from .log_scanner import scan_run_logs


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


def read_object(path: Path) -> dict:
    record = json.loads(path.read_text(encoding='utf-8'))
    if not isinstance(record, dict):
        raise ValueError(f'{path.name} 需要 JSON 对象')
    return record


def evidence_path(run_dir: Path, session: str, filename: str) -> str:
    """核心用例只在指定会话取证，专项直接使用运行根；禁止跨目录借图。"""
    base = run_dir / session
    path = base / filename
    if (not filename or Path(session).anchor or Path(filename).anchor
            or '..' in path.relative_to(run_dir).parts or not base.resolve().is_relative_to(run_dir.resolve())
            or not path.resolve().is_relative_to(base.resolve())):
        raise ValueError(f'证据路径越界或为空: {session}/{filename}')
    return path.relative_to(run_dir).as_posix()


def _observations(case: dict, field: str, resolve) -> list[dict]:
    observations = []
    for item in case.get(field, ()):
        if not isinstance(item['id'], str):
            raise ValueError('检查与断言需要字符串标识')
        if field == 'checks':
            status = 'pass' if item['passed'] else 'fail'
        else:
            status = item['status']
        observations.append(dict(item, status=status, evidence=[resolve(path) for path in item.get('evidence', ())]))
    return observations


def _case_view(directory: Path, case: dict, links: tuple[str, ...] = ()) -> dict:
    session = case.get('session', '')
    if not isinstance(session, str) or not isinstance(case['name'], str):
        raise ValueError('会话与用例名称必须是字符串')

    def resolve(path):
        return evidence_path(directory, session, path)

    name = case['name']
    actions = {}
    for action in case.get('actions', ()):
        key = action['id']
        if not isinstance(key, str) or not key or key in actions:
            raise ValueError(f'无效或重复的动作标识: {key}')
        actions[key] = action
    shots = []
    for shot in case.get('screenshots', ()):
        relative = resolve(shot['relative'])
        diagnostic = bool(shot.get('diagnostic'))
        shots.append(dict(
            case=name, relative=relative, available=(directory / relative).is_file(),
            language=shot.get('language', case.get('language')), source=shot.get('source'),
            purpose=shot.get('purpose', 'diagnostic' if diagnostic else 'acceptance'), diagnostic=diagnostic,
            **{key: shot[key] for key in ('stepId', 'frame', 'screen', 'width', 'height', 'guiScale', 'tick') if key in shot},
        ))
    steps = []
    for raw in case.get('steps', ()):
        if not all(isinstance(raw[key], str) for key in ('id', 'label', 'purpose')):
            raise ValueError('步骤缺少标识、标签或用途')
        step = dict(raw, actions=raw.get('actions', []), checks=raw.get('checks', []))
        step['notifications'] = [dict(event, file=resolve(event['file'])) for event in raw.get('notifications', ())]
        for field in ('rpc', 'logs'):
            step[field] = [dict(row, file=resolve(row['file'])) for row in raw.get(field, ())]
        for field in ('frames', 'requiredFrames'):
            step[field] = [resolve(path) for path in raw.get(field, ())]
        steps.append(step)
    return dict(
        case, session=session, links=links, status=case.get('status', 'unpublished'),
        message=case.get('message') or case.get('failure') or case.get('reason', ''),
        actions=actions, steps=steps, screenshots=shots,
        checks=_observations(case, 'checks', resolve), assertions=_observations(case, 'assertions', resolve),
        findings=[dict(item, case=name) for item in case.get('findings', ())],
        artifacts=[dict(item, path=resolve(item['path'])) for item in case.get('artifacts', ())],
    )


def batch_item(record: dict) -> dict:
    """批次只登记终态和首因；附件、动作及检查由有效的子主记录提供。"""
    fields = ('name', 'status', 'exitCode', 'reason', 'failure', 'failureClass', 'surface', 'reportError',
              'primaryStatus', 'primaryFailure', 'primaryFailureClass', 'cleanupErrors', 'execution', 'mechanical')
    return {key: record[key] for key in fields if key in record}


def publication_error(record: dict) -> str:
    if 'reportError' in record:
        return f'报告发布失败: {record["reportError"]}'
    required = {'publication', 'logIndex', 'review', 'execution', 'mechanical', 'status', 'runId'}
    if not required <= record.keys() or record.get('exitCode') not in (0, 1, 2):
        return '机器结果尚未完整发布'
    review = record['review']
    if (not isinstance(review, dict) or not isinstance(review.get('binding'), dict)
            or review['binding'].keys() != {'run', 'build', 'evidence'}
            or not isinstance(review.get('reviewer'), str) or not isinstance(review.get('items'), list)
            or not isinstance(review.get('gaps'), list) or 'status' not in review):
        return '复核记录或证据绑定损坏'
    return ''


def _validate_log_paths(directory: Path, logs: dict) -> None:
    """发布后目录内的路径仍可能被替换，离线重开时也要限制原文与报告链接。"""
    rpc = logs['rpc']
    files = set((*logs['crashes'], *logs['shutdownJstacks'], *rpc['files']))
    for group in (logs['scannedFiles'], logs['ticksBehind'], rpc['errors'], rpc['slowCalls']):
        files.update(row['file'] for row in group)
    for group in (logs['unknownIssues'], logs['expectedFixtureWarnings'], logs['knownEnvNoise']):
        for cluster in group:
            files.update(row['file'] for row in (cluster['first'], cluster['last'], *cluster['locations']))
    for path in files:
        if evidence_path(directory, '', path) != path:
            raise ValueError(f'日志索引路径不规范: {path}')


@dataclass
class RunEvidence:
    """保留原始主记录；主记录之外的路径均已投影到整轮运行根。"""

    directory: Path
    filename: str | None
    record: dict
    cases: list[dict] = field(default_factory=list, init=False)
    sessions: list[dict] = field(default_factory=list, init=False)
    children: dict[str, dict] = field(default_factory=dict, init=False)
    gaps: list[str] = field(default_factory=list, init=False)
    projection_errors: list[str] = field(default_factory=list, init=False)
    logs: dict = field(init=False)

    @classmethod
    def open(cls, directory: Path):
        for filename in PRIMARY_FILES:
            path = directory / filename
            if path.is_file():
                try:
                    record = read_object(directory / evidence_path(directory, '', filename))
                except (OSError, ValueError) as error:
                    run = cls(directory, filename, {})
                    run.gaps.append(f'{filename}: 主记录读取失败: {error}')
                    return run
                return cls(directory, filename, record)
        return cls(directory, None, {})

    def __post_init__(self):
        sources = self.entries
        if self.filename == 'probe-run.json':
            sessions = self.record.get('sessions', [])
            if not isinstance(sessions, list):
                self.projection_errors.append('会话列表损坏')
                sessions = []
        elif self.filename == 'batch.json':
            sessions = [dict(name=item['name']) for item in sources
                        if isinstance(item, dict) and item.get('executed') and item.get('name')]
        else:
            sessions = [dict(name='')] if sources else []

        for session in sessions:
            try:
                self.sessions.append(self._session(session))
            except (OSError, ValueError, KeyError, TypeError, AttributeError) as error:
                self.projection_errors.append(f'{self.filename}: 会话证据无效: {error}')
        for index, source in enumerate(sources, 1):
            if not isinstance(source, dict):
                self.projection_errors.append(f'{self.filename}: 第 {index} 项需要 JSON 对象')
                source = {}
            if not isinstance(source.get('name'), str) or not source['name']:
                self.gaps.append(f'{self.filename}: 第 {index} 项缺少用例名称')
                source = dict(source, name=f'未命名-{index}')
            try:
                if self.filename == 'batch.json':
                    case = self._scenario(source)
                else:
                    case = _case_view(self.directory, source)
            except (OSError, ValueError, KeyError, TypeError, AttributeError) as error:
                message = f'{source["name"]}: 用例证据无效: {error}'
                self.projection_errors.append(message)
                case = _case_view(self.directory, dict(name=source['name'], status='error', message=message))
            self.cases.append(case)
        self.logs = self.record.get('logIndex')
        if 'logIndex' in self.record:
            try:
                _validate_log_paths(self.directory, self.logs)
            except (OSError, ValueError, KeyError, TypeError) as error:
                self.projection_errors.append(f'日志索引无效: {error}')
                self.logs = None
        if self.logs is None:
            self.logs = scan_run_logs(self.directory, self.bases)

    @property
    def entries(self):
        if self.filename in ('probe-run.json', 'batch.json'):
            sources = self.record.get('cases' if self.filename == 'probe-run.json' else 'items', [])
            if not isinstance(sources, list):
                self.projection_errors.append(f'{self.filename}: 用例列表损坏')
                return []
            return sources
        return [self.record] if self.filename else []

    @property
    def bases(self):
        return [self.directory / session['name'] for session in self.sessions if session['name']]

    def _session(self, session: dict) -> dict:
        name = session['name']
        manifest = evidence_path(self.directory, name, self.record.get('buildManifest', 'manifest.json'))
        try:
            metadata = read_object(self.directory / manifest)
        except (OSError, ValueError) as error:
            self.gaps.append(f'{manifest}: 清单读取失败: {error}')
            metadata = {}
        if 'buildManifest' in self.record:
            build = metadata
        else:
            dependencies = metadata.get('dependencies')
            build = dependencies[0].get('sha256') if dependencies else None
        if not build:
            self.gaps.append(f'{manifest}: 缺少构建标识')
        elif self.record.get('buildHash', build) != build:
            self.gaps.append(f'{manifest}: 会话与运行构建不一致')
        for gap in (*session.get('evidenceGaps', ()), *metadata.get('evidenceGaps', ())):
            self.gaps.append(f'{manifest}: {gap}')

        def locations(rows):
            return [dict(row, file=evidence_path(self.directory, name, row['file'])) for row in rows]

        return dict(name=name, manifest=manifest, build=build,
                    tailLogs=locations(session.get('tailLogs', ())),
                    sessionNotifications=locations(metadata.get('sessionNotifications', ())))

    def _scenario(self, item: dict) -> dict:
        name = item['name']
        summary = dict(batch_item(item), executed=item.get('executed', False))
        if not summary['executed']:
            return _case_view(self.directory, summary)
        summary['session'] = name
        relative = evidence_path(self.directory, name, 'result.json')
        if item.get('relativeResult') != relative:
            self.gaps.append(f'{name}: 缺少子场景主记录引用 {relative}')
            return _case_view(self.directory, summary)
        try:
            child = read_object(self.directory / relative)
        except (OSError, ValueError) as error:
            self.gaps.append(f'{relative}: 子场景主记录读取失败: {error}')
            return _case_view(self.directory, summary)
        self.children[name] = child
        links = [relative]
        report = evidence_path(self.directory, name, 'index.html')
        if item.get('relativeReport') == report and (self.directory / report).is_file():
            links.append(report)
        if error := publication_error(child):
            self.gaps.append(f'{relative}: {error}')
            summary.update(status='error', message=error)
        elif any(item.get(key) != child.get(key) for key in ('name', 'status', 'exitCode')):
            self.gaps.append(f'{relative}: 子场景与批次索引不符')
        else:
            summary = child | summary
        return _case_view(self.directory, summary, tuple(links))

    def step(self, identifier: str) -> dict:
        for case in self.cases:
            for step in case['steps']:
                if step['id'] != identifier:
                    continue
                actions = [row for row in case['actions'].values() if row['id'] in step['actions']]
                checks = [row for row in case['checks'] if row['id'] in step['checks']
                          or set(row.get('actionIds', ())).intersection(step['actions'])]
                return dict(case=case['name'], step=step, actions=actions, checks=checks)
        raise ValueError(f'未找到步骤: {identifier}')
