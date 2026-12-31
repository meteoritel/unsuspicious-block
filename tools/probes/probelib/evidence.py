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
        row = dict(item, status=status, evidence=[resolve(path) for path in item.get('evidence', ())])
        if 'actualSection' in item:
            row['actual'] = case[item['actualSection']]
        observations.append(row)
    return observations


def observations(case: dict):
    for kind, rows in (('check', case['checks']), ('assertion', case['assertions'])):
        for index, row in enumerate(rows, 1):
            yield f'{kind}/{index}:{row["id"]}', row


def _case_view(directory: Path, case: dict, links: tuple[str, ...] = ()) -> dict:
    session = case.get('session', '')
    if not isinstance(session, str) or not isinstance(case['name'], str):
        raise ValueError('会话与用例名称必须是字符串')

    def resolve(path):
        return evidence_path(directory, session, path)

    def locations(rows):
        return [dict(row, file=resolve(row['file'])) for row in rows]

    name = case['name']
    actions = {}
    for action in case.get('actions', ()):
        key = action['id']
        if not isinstance(key, str) or not key or key in actions:
            raise ValueError(f'无效或重复的动作标识: {key}')
        actions[key] = action
    declared = {(step['id'], path) for step in case.get('steps', ()) for path in step.get('requiredFrames', ())}
    shots = []
    for shot in case.get('screenshots', ()):
        relative = resolve(shot['relative'])
        purpose = shot.get('purpose')
        if 'stepId' in shot:
            bound = (shot['stepId'], shot['relative']) in declared
        else:
            bound = shot.get('actionId') in actions
        diagnostic = bool(shot.get('diagnostic')) or purpose not in ('acceptance', 'asset') or not bound
        shots.append(dict(
            case=name, relative=relative, available=(directory / relative).is_file(),
            language=shot.get('language', case.get('language')), source=shot.get('source'),
            purpose='diagnostic' if diagnostic else purpose, diagnostic=diagnostic,
            **{key: shot[key] for key in ('stepId', 'actionId', 'sampleId', 'frame', 'screen', 'width', 'height',
                                          'guiScale', 'tick', 'scene', 'toastState') if key in shot},
        ))
    steps = []
    for raw in case.get('steps', ()):
        if not all(isinstance(raw[key], str) for key in ('id', 'label', 'purpose')):
            raise ValueError('步骤缺少标识、标签或用途')
        step = dict(raw, actions=raw.get('actions', []), checks=raw.get('checks', []))
        for field in ('notifications', 'rpc', 'logs'):
            step[field] = locations(raw.get(field, ()))
        for field in ('frames', 'requiredFrames'):
            step[field] = [resolve(path) for path in raw.get(field, ())]
        steps.append(step)

    samples = {}
    for locale in case.get('locales', ()):
        for sample in locale['samples']:
            samples[sample['sampleId']] = {key: sample[key] for key in ('lines', 'hasTooltipImage')}
    checks = _observations(case, 'checks', resolve)
    for check in checks:
        if check['id'] in samples:
            check['sample'] = samples[check['id']]
    view = dict(
        case, session=session, links=links, status=case.get('status', 'unpublished'),
        message=case.get('message') or case.get('failure') or case.get('reason', ''),
        actions=actions, steps=steps, screenshots=shots,
        scenarioLogs=locations(case.get('scenarioLogs', ())),
        checks=checks, assertions=_observations(case, 'assertions', resolve),
        findings=[dict(item, case=name) for item in case.get('findings', ())],
        artifacts=[dict(item, path=resolve(item['path'])) for item in case.get('artifacts', ())],
    )
    for step in steps:
        refs = step['observations'] = []
        for ref, row in observations(view):
            if 'stepId' in row:
                linked = row['stepId'] == step['id']
            else:
                linked = (ref.startswith('check/') and row['id'] in step['checks']
                          or any(action in step['actions'] for action in row.get('actionIds', ())))
            if linked:
                refs.append(ref)
    return view


def batch_item(record: dict) -> dict:
    """批次只登记终态和首因；附件、动作及检查由有效的子主记录提供。"""
    fields = ('name', 'status', 'exitCode', 'reason', 'failure', 'failureClass', 'surface', 'reportError',
              'primaryStatus', 'primaryFailure', 'primaryFailureClass', 'cleanupErrors', 'execution', 'mechanical',
              'worldGroup', 'worldReason', 'interrupted')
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


def log_files(logs: dict) -> set[str]:
    return {*(row['file'] for row in logs['scannedFiles']), *logs['rpc']['files'],
            *logs['crashes'], *logs['shutdownJstacks']}


def _validate_log_paths(directory: Path, logs: dict) -> None:
    """发布后目录内的路径仍可能被替换，离线重开时也要限制原文与报告链接。"""
    rpc = logs['rpc']
    files = log_files(logs)
    for copy, original in logs.get('copies', {}).items():
        if original not in files:
            raise ValueError(f'副本缺少进程原件: {copy} → {original}')
    files.update(logs.get('copies', ()))
    for group in (logs['ticksBehind'], rpc['errors'], rpc['slowCalls']):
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
    children: dict[str, 'RunEvidence'] = field(default_factory=dict, init=False)
    _groups: dict[str, list[str]] = field(default_factory=dict, init=False)
    _processes: tuple = field(default=(), init=False)
    _process_owners: dict[tuple, str] = field(default_factory=dict, init=False)
    screenshots: list[dict] = field(default_factory=list, init=False)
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
            sessions = []
            for item in sources:
                if isinstance(item, dict) and isinstance(item.get('worldGroup'), str):
                    self._groups.setdefault(item['worldGroup'], []).append(item.get('name'))
        else:
            sessions = sources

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
            self.screenshots.extend(case['screenshots'])
        self._index_unregistered_frames()
        self.logs = self.record.get('logIndex')
        if 'logIndex' in self.record:
            try:
                _validate_log_paths(self.directory, self.logs)
            except (OSError, ValueError, KeyError, TypeError, AttributeError) as error:
                self.projection_errors.append(f'日志索引无效: {error}')
                self.logs = None
        if self.logs is None:
            self.logs = self._scan_logs()

    def _index_unregistered_frames(self):
        # 采集失败或中断时，PNG 可能已经写盘，但尚未登记到用例。
        registered = {shot['relative'] for shot in self.screenshots}
        if len(registered) != len(self.screenshots):
            self.gaps.append('同一原图被重复登记')
        patterns = ('*.png', 'screenshots/**/*.png', 'client*/screenshots/*.png', 'recipe-cards/*.png')
        for base in (self.directory, *self.bases):
            for pattern in patterns:
                for path in sorted(base.glob(pattern)):
                    relative = path.relative_to(self.directory).as_posix()
                    if relative in registered or not path.is_file():
                        continue
                    if not path.resolve().is_relative_to(base.resolve()):
                        self.gaps.append(f'原图路径越界: {relative}')
                        continue
                    self.screenshots.append(dict(case='未绑定现场', relative=relative, available=True,
                                                 language=None, source=None, purpose='diagnostic', diagnostic=True))

    def _scan_logs(self):
        owners = [self.directory / s['name'] for s in self.sessions if 'copyOf' not in s]
        logs = scan_run_logs(self.directory, owners)
        originals = log_files(logs)
        copies = {}
        for session in self.sessions:
            if 'copyOf' not in session:
                continue
            name = session['name']
            for path in sorted(log_files(self.children[name].logs)):
                original = f'{session["copyOf"]}/{path}'
                if original in originals:
                    copies[f'{name}/{path}'] = original
        if copies:
            logs['copies'] = copies
        return logs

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
        name = session['name'] if self.filename == 'probe-run.json' else ''
        manifest = evidence_path(self.directory, name, 'manifest.json')
        try:
            metadata = read_object(self.directory / manifest)
        except (OSError, ValueError) as error:
            self.gaps.append(f'{manifest}: 清单读取失败: {error}')
            metadata = {}
        dependencies = metadata.get('dependencies')
        build = dependencies[0].get('sha256') if dependencies else None
        if not build:
            self.gaps.append(f'{manifest}: 缺少构建标识')
        elif self.record.get('buildHash', build) != build:
            self.gaps.append(f'{manifest}: 会话与运行构建不一致')
        session_gaps = session.get('evidenceGaps', ()) if name else ()
        for gap in (*session_gaps, *metadata.get('evidenceGaps', ())):
            self.gaps.append(f'{manifest}: {gap}')
        processes = metadata.get('processes', ())
        for process in processes:
            if 'shutdownJstack' in process:
                path = evidence_path(self.directory, name, process['shutdownJstack'])
                if not (self.directory / path).is_file():
                    self.gaps.append(f'{manifest}: 缺少停机线程栈 {path}')

        def locations(rows):
            return [dict(row, file=evidence_path(self.directory, name, row['file'])) for row in rows]

        info = dict(name=name, manifest=manifest, build=build, worldGroup=session.get('worldGroup', name),
                    worldReason=session.get('worldReason') or session.get('ownWorldReason'),
                    cleanupErrors=session.get('cleanupErrors', metadata.get('cleanupErrors', [])),
                    tailLogs=locations(session.get('tailLogs', ())),
                    sessionNotifications=locations(metadata.get('sessionNotifications', ())))
        if 'worldGroup' in session:
            # PID 可复用，进程日志文件名含启动时间；副本沿用同一份进程清单。
            self._processes = tuple((proc['side'], proc['pid'], proc['log']) for proc in processes if proc['pid'])
            members = session['worldMembers']
            if session['name'] not in members or members[0] != session['worldGroup']:
                self.gaps.append('场景与同档组成员不符')
            inputs = metadata.get('scenarioInputs', {})
            info['plan'] = evidence_path(self.directory, name, 'plan.json')
            if (inputs.get('id') != session['name'] or inputs.get('worldGroup') != session['worldGroup']
                    or inputs.get('planFile') != 'plan.json'):
                self.gaps.append(f'{manifest}: 场景、同档组或计划引用不符')
            try:
                plan = read_object(self.directory / info['plan'])
            except (OSError, ValueError) as error:
                self.gaps.append(f'计划读取失败: {error}')
            else:
                if plan.get('id') != session['name'] or any(plan.get(key) != session[key] for key in (
                        'worldGroup', 'worldMembers', 'worldReason')):
                    self.gaps.append('plan.json: 场景或同档组与主记录不符')
        return info

    def _batch_session(self, child: 'RunEvidence') -> dict:
        name = child.record['name']
        session, = child.sessions
        projected = dict(session, name=name)
        for key in ('manifest', 'plan'):
            projected[key] = evidence_path(self.directory, name, session[key])
        owner = self._process_owners.setdefault(child._processes, name) if child._processes else name
        if owner != session['worldGroup']:
            self.gaps.append(f'{name}: 同档组与实际进程归属 {owner} 不符')
        for key in ('tailLogs', 'sessionNotifications'):
            rows = session[key] if owner == name else ()
            projected[key] = [dict(row, file=evidence_path(self.directory, name, row['file'])) for row in rows]
        if owner != name:
            projected['copyOf'] = owner
            if log_files(child.logs) != log_files(self.children[owner].logs):
                self.gaps.append(f'{name}: 同档进程日志、RPC、崩溃报告或线程栈副本不完整')
        return projected

    def _scenario(self, item: dict) -> dict:
        name = item['name']
        group = item['worldGroup']
        members = self._groups[group]
        directory = self.directory / name
        if (Path(name).name != name or name in ('.', '..') or members[0] != group or members.count(name) != 1
                or directory.resolve() != self.directory.resolve() / name):
            raise ValueError(f'子场景目录或同档组无效: {name} / {group}')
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
        links = [relative]
        report = evidence_path(self.directory, name, 'index.html')
        if item.get('relativeReport') == report and (self.directory / report).is_file():
            links.append(report)
        elif item.get('relativeReport') is not None:
            self.gaps.append(f'{name}: 子场景报告引用无效: {report}')
        expected = dict(name=name, worldGroup=group, worldMembers=members, worldReason=item['worldReason'])
        if error := publication_error(child):
            self.gaps.append(f'{relative}: {error}')
            summary.update(status='error', message=error)
        else:
            expected.update(runId=name, status=item['status'], exitCode=item['exitCode'])
        if Path(child['artifactDir']).resolve() != directory.resolve() or any(
                child.get(key) != value for key, value in expected.items()):
            self.gaps.append(f'{relative}: 子场景与批次索引不符')
            return _case_view(self.directory, summary, tuple(links))

        run = RunEvidence(directory, 'result.json', child)
        if run.projection_errors:
            raise ValueError('; '.join(run.projection_errors))
        self.children[name] = run
        self.sessions.append(self._batch_session(run))
        self.gaps.extend(f'{name}: {gap}' for gap in run.gaps)
        return _case_view(self.directory, child | summary, tuple(links))

    def step(self, identifier: str) -> dict:
        for case in self.cases:
            for step in case['steps']:
                if step['id'] != identifier:
                    continue
                linked = {ref: row for ref, row in observations(case) if ref in step['observations']}
                return dict(case=case['name'], step=step, actions=[case['actions'][key] for key in step['actions']],
                            checks=[row for ref, row in linked.items() if ref.startswith('check/')],
                            assertions=[row for ref, row in linked.items() if ref.startswith('assertion/')],
                            coverageGaps=[gap for gap in case.get('coverageGaps', ()) if gap.get('stepId') == identifier])
        raise ValueError(f'未找到步骤: {identifier}')
