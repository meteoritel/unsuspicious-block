"""统一探针结果、失败分类、原子落盘与进程退出码。"""
from dataclasses import asdict, dataclass, field
import json
import math
import os
from pathlib import Path
from typing import Any

from .report import render_subcommand


PASSED = 'pass'
FAILED = 'fail'
ERROR = 'error'
SKIPPED = 'skipped'
NOT_COVERED = 'not_covered'
STATUSES = (PASSED, FAILED, ERROR, SKIPPED, NOT_COVERED)


@dataclass(frozen=True)
class Outcome:
    """单个用例或阶段的判定结果。"""

    name: str
    status: str = ERROR
    failure_class: str | None = None
    message: str = ''
    checks: tuple[dict, ...] = ()
    actions: tuple[dict, ...] = ()
    screenshots: tuple[dict, ...] = ()
    coverage: tuple[str, ...] = ()

    def to_dict(self) -> dict:
        data = asdict(self)
        return dict(
            data,
            status=self.status,
            failureClass=self.failure_class,
            checks=[dict(item) for item in self.checks],
            actions=[dict(item) for item in self.actions],
            screenshots=[dict(item) for item in self.screenshots],
            coverage=list(self.coverage),
        )


def sanitize_json(value: Any) -> Any:
    """将非有限浮点规范为可读字符串，避免落盘非法 JSON 字面量（NaN/Infinity）。"""
    if isinstance(value, float):
        if math.isnan(value):
            return 'NaN'
        if math.isinf(value):
            return 'Infinity' if value > 0 else '-Infinity'
        return value
    if isinstance(value, dict):
        return {str(key): sanitize_json(item) for key, item in value.items()}
    if isinstance(value, (list, tuple)):
        return [sanitize_json(item) for item in value]
    return value


def write_json_safe(path: Path, value: Any) -> None:
    """使用同目录临时文件原子替换写入 JSON，避免中途失败留下半成品。"""
    path.parent.mkdir(parents=True, exist_ok=True)
    payload = json.dumps(sanitize_json(value), ensure_ascii=False, indent=2, allow_nan=False) + '\n'
    temporary = path.with_name(f'.{path.name}.{os.getpid()}.tmp')
    temporary.write_text(payload, encoding='utf-8', newline='\n')
    os.replace(temporary, path)


def exit_code(statuses) -> int:
    """任一项工具/清理错误返回 2，否则业务失败返回 1，其余返回 0。"""
    items = list(statuses)
    if any(status == ERROR for status in items):
        return 2
    if any(status == FAILED for status in items):
        return 1
    return 0


def classify_error(error: BaseException) -> str:
    """区分业务断言失败与配置、准备、协议、采集和清理错误。"""
    return FAILED if isinstance(error, AssertionError) else ERROR


def _coverage_gaps(record: dict) -> list[dict]:
    gaps = list(record.get('coverageGaps') or ())
    seen = {(item.get('phase'), item.get('id'), item.get('reason')) for item in gaps if isinstance(item, dict)}
    for item in record.get('incompleteCoverage') or ():
        if not isinstance(item, dict):
            continue
        signature = (item.get('phase'), item.get('id'), item.get('reason'))
        if signature not in seen:
            seen.add(signature)
            gaps.append(item)
    return gaps


@dataclass
class ExecutionResult:
    """单次探针会话的唯一终态发布对象，负责原子持久化与派生报告。"""

    name: str
    surface: str
    primary_file: str = 'result.json'
    record: dict = field(default_factory=dict)
    extra_dirs: list[Path] = field(default_factory=list)
    summary: dict | None = None
    cases: list[dict] | None = None

    def finish(self, error: BaseException | None, cleanup_errors: list[str]) -> int:
        record = self.record
        gaps = _coverage_gaps(record)
        if gaps:
            record['coverageGaps'] = gaps

        primary_status, primary_class, primary_failure = self._resolve_primary(error, gaps)
        cleanup = [str(item) for item in cleanup_errors if item]
        if cleanup:
            record['primaryStatus'] = primary_status
            record['primaryFailureClass'] = primary_class
            if primary_failure:
                record['primaryFailure'] = primary_failure
            record['cleanupErrors'] = cleanup
            record['status'] = ERROR
            record['failureClass'] = 'cleanup'
            cleanup_text = '; '.join(cleanup)
            record['failure'] = (
                f'{primary_failure} | 清理失败: {cleanup_text}' if primary_failure else f'清理失败: {cleanup_text}'
            )
        else:
            record['status'] = primary_status
            record['failureClass'] = primary_class
            if primary_failure:
                record['failure'] = primary_failure

        record['acceptable'] = record['status'] == PASSED and not gaps and not cleanup

        rendered_cases = self.cases if self.cases is not None else [self._case_record()]
        statuses = [record['status'], *(case.get('status', ERROR) for case in rendered_cases)]
        code = exit_code(statuses)
        record['exitCode'] = code

        directory = Path(record['artifactDir'])
        primary_path = directory / self.primary_file
        write_json_safe(primary_path, record)

        try:
            render_subcommand(
                directory,
                title=self.name,
                exit_code=code,
                primary_file=self.primary_file,
                cases=rendered_cases,
                extra_dirs=self.extra_dirs,
                summary=self.summary,
            )
        except Exception as report_error:
            # 派生报告失败不覆盖首发业务/工具结果，仅补充 reportError 并提升退出码。
            record['reportError'] = str(report_error)
            code = 2
            record['exitCode'] = code
            record['acceptable'] = False
            write_json_safe(primary_path, record)

        return code

    def _resolve_primary(self, error: BaseException | None, gaps: list[dict]) -> tuple[str, str | None, str]:
        record = self.record
        if error is not None:
            status = classify_error(error)
            failure_class = 'assertion' if status == FAILED else 'tool'
            failure = record.get('failure') or str(error)
            return status, failure_class, failure

        explicit_status = record.get('status')
        if explicit_status in (FAILED, ERROR, SKIPPED, NOT_COVERED):
            default_class = (
                'assertion' if explicit_status == FAILED
                else 'tool' if explicit_status == ERROR
                else 'coverage' if explicit_status == NOT_COVERED
                else None
            )
            return explicit_status, record.get('failureClass') or default_class, record.get('failure', '')

        if gaps:
            gap_summary = '; '.join(
                f'{item.get("phase", "")}/{item.get("id", "")}: {item.get("reason", "")}'.strip('/')
                for item in gaps
            )
            return NOT_COVERED, 'coverage', record.get('failure') or f'存在未覆盖项: {gap_summary}'

        if record.get('passed') or explicit_status == PASSED:
            return PASSED, None, ''

        return FAILED, record.get('failureClass') or 'assertion', record.get('failure', '')

    def _case_record(self) -> dict:
        record = self.record
        metrics = record.get('metrics')
        duration = round(metrics['elapsedMs'] / 1000, 3) if isinstance(metrics, dict) and 'elapsedMs' in metrics else 0
        case = dict(
            name=record.get('name', self.name),
            surface=self.surface,
            status=record.get('status', ERROR),
            message=record.get('failure', ''),
            duration=duration,
            executed=record.get('executed', True),
            assertions=record.get('assertions', []),
            actions=record.get('actions', []),
            checks=record.get('checks', []),
            screenshots=record.get('screenshots', []),
        )
        for field_name in (
            'primaryStatus', 'primaryFailure', 'cleanupErrors', 'coverageGaps', 'incompleteCoverage',
            'phases', 'excludedPhases', 'acceptable', 'reportError',
        ):
            if field_name in record and record[field_name]:
                case[field_name] = record[field_name]
        return case


def scenario_result(
    name: str,
    surface: str,
    record: dict,
    runtime,
    *,
    primary_file: str = 'result.json',
    extra_dirs: list[Path] | None = None,
    summary: dict | None = None,
    cases: list[dict] | None = None,
) -> ExecutionResult:
    """为专项探针构造唯一结果对象。"""
    record.setdefault('name', name)
    record.setdefault('artifactDir', str(runtime.directory))
    return ExecutionResult(
        name=name,
        surface=surface,
        primary_file=primary_file,
        record=record,
        extra_dirs=list(extra_dirs or ()),
        summary=summary,
        cases=cases,
    )
