"""统一探针结果、失败分类、原子落盘与进程退出码。"""
from dataclasses import dataclass
import json
import math
import os
from pathlib import Path
import sys
from typing import Any

from .evidence import RunEvidence, publication_error
from .report import render_html, write_junit
from .review import machine_state, review_state, review_template


PASSED = 'pass'
FAILED = 'fail'
ERROR = 'error'
SKIPPED = 'skipped'
NOT_COVERED = 'not_covered'


def sanitize_json(value: Any) -> Any:
    """将非有限浮点规范为可读字符串，避免落盘非法 JSON 字面量（NaN/Infinity）。"""
    if isinstance(value, float):
        if math.isnan(value):
            return 'NaN'
        if math.isinf(value):
            return 'Infinity' if value > 0 else '-Infinity'
        return value
    if isinstance(value, dict):
        normalized = value
        for key, item in value.items():
            clean = sanitize_json(item)
            if clean is item and isinstance(key, str):
                continue
            if normalized is value:
                normalized = value.copy()
            if not isinstance(key, str):
                del normalized[key]
            normalized[str(key)] = clean
        return normalized
    if isinstance(value, (list, tuple)):
        normalized = value
        for index, item in enumerate(value):
            clean = sanitize_json(item)
            if clean is not item:
                if normalized is value:
                    normalized = list(value)
                normalized[index] = clean
        return normalized
    return value


def write_json(path: Path, value: Any) -> None:
    """使用同目录临时文件原子替换写入 JSON，避免中途失败留下半成品。"""
    path.parent.mkdir(parents=True, exist_ok=True)
    temporary = path.with_name(f'.{path.name}.{os.getpid()}.tmp')
    try:
        with temporary.open('w', encoding='utf-8', newline='\n') as stream:
            json.dump(sanitize_json(value), stream, ensure_ascii=False, indent=2, allow_nan=False)
            stream.write('\n')
        os.replace(temporary, path)
    finally:
        temporary.unlink(missing_ok=True)


def _outcome(record: dict, status: str, failure_class: str | None, failure: str, cleanup: list[str],
             publication_errors=()):
    if cleanup or publication_errors:
        record.update(primaryStatus=status, primaryFailureClass=failure_class, primaryFailure=failure,
                      cleanupErrors=list(dict.fromkeys(cleanup)))
    if cleanup:
        message = '清理失败: ' + '; '.join(record['cleanupErrors'])
        failure = f'{failure} | {message}' if failure else message
        status, failure_class = ERROR, 'cleanup'
    if publication_errors:
        failure = ' | '.join(filter(None, (failure, *publication_errors)))
        status, failure_class = ERROR, 'publication'
    record.update(status=status, failureClass=failure_class)
    if failure:
        record['failure'] = failure


def _publish(directory: Path, filename: str, record: dict, title: str, summary: dict | None) -> int:
    """进程退出后冻结机器结果和日志；只有此处可写 JUnit。"""
    record.setdefault('runId', directory.name)
    record['acceptable'] = False
    record['exitCode'] = {ERROR: 2, FAILED: 1}.get(record['status'], 0)
    primary = directory / filename
    run = None
    interruption = None

    def publication_failed(error):
        nonlocal interruption
        record.setdefault('primaryStatus', record['status'])
        record.setdefault('primaryFailureClass', record['failureClass'])
        record.setdefault('primaryFailure', record.get('failure', ''))
        if not isinstance(error, Exception):
            record['interrupted'] = True
            if interruption is None:
                interruption = error
        record.setdefault('reportError', str(error) or type(error).__name__)
        record.update(exitCode=2, execution=ERROR, status=ERROR, failureClass='publication')
        record.pop('review', None)
        try:
            write_json(primary, record)
        except OSError as write_error:
            print(f'{primary}: 发布失败: {error}；主记录写入失败: {write_error}', file=sys.stderr)

    try:
        run = RunEvidence(directory, filename, sanitize_json(record))
        if run.projection_errors:
            raise ValueError('; '.join(run.projection_errors))
        states = set()
        for raw, case in zip(run.entries, run.cases, strict=True):
            execution, mechanical = machine_state(case)
            raw.update(execution=execution, mechanical=mechanical)
            case.update(execution=execution, mechanical=mechanical)
            states.add(mechanical)
        if 'mismatched' in states:
            mechanical = 'mismatched'
        elif not states or 'missing' in states or record.get('coverageGaps'):
            mechanical = 'missing'
        else:
            mechanical = 'matched'
        run.record.update(execution='error' if record['status'] == ERROR else 'completed', mechanical=mechanical,
                          publication=dict(title=title, summary=sanitize_json(summary)), logIndex=run.logs)
        run.record['review'] = review_state(run, publishing=True)
        record.update(run.record)
        write_json(primary, record)
        render_html(run, record['review'], pending_junit=True)
    except BaseException as error:
        publication_failed(error)

    # 展示报告同属发布结果，JUnit 必须反映它们的失败。
    if run is not None and 'publication' in run.record:
        run.record.update(record)
        try:
            write_junit(run)
        except BaseException as error:
            publication_failed(error)
    if interruption is not None:
        raise interruption
    return record['exitCode']


def review_run(directory: Path, draft: dict | None = None) -> dict:
    """仅对已发布的机器记录导出或提交复核，保留全部原始机器字段。"""
    run = RunEvidence.open(directory)
    if error := publication_error(run.record):
        raise ValueError(error)
    if run.projection_errors:
        raise ValueError('; '.join(run.projection_errors))
    if draft is None:
        return review_template(run)
    review = review_state(run, draft)
    updated = dict(run.record, review=review, acceptable=review['status'] == 'accepted')
    write_json(directory / run.filename, updated)
    try:
        render_html(run, review)
    except Exception:
        write_json(directory / run.filename, run.record)
        raise
    return review


def finalize_run(directory: Path, record: dict, *, primary_file: str = 'probe-run.json',
                 title: str = 'neoforge-probes', summary: dict | None = None) -> int:
    """从各项首发结果聚合整轮，清理失败单独升级退出码。"""
    cases = record['items' if primary_file == 'batch.json' else 'cases']
    cleanup = list(record.get('cleanupErrors', ()))
    gaps = list(record.get('coverageGaps', ()))
    failures = {}
    publication_errors = []
    for case in cases:
        cleanup.extend(case.get('cleanupErrors', ()))
        gaps.extend(case.get('coverageGaps', ()))
        if 'reportError' in case:
            publication_errors.append(f'{case["name"]}: 报告发布失败: {case["reportError"]}')
        status = case.get('primaryStatus', case['status'])
        if status == 'pending':
            status = ERROR
        failures.setdefault(status, case)
    if gaps:
        record['coverageGaps'] = gaps
    if record.get('interrupted'):
        status, category, message = ERROR, 'interrupted', record.get('error') or record.get('failure') or '运行中断'
    elif record.get('error') or record.get('failure'):
        status, category, message = ERROR, 'tool', record.get('error') or record['failure']
    elif ERROR in failures or FAILED in failures:
        status = ERROR if ERROR in failures else FAILED
        case = failures[status]
        category = 'assertion' if status == FAILED else case.get('primaryFailureClass', case.get('failureClass')) or 'tool'
        message = case.get('primaryFailure') or case.get('message') or case.get('failure', '')
        if case['status'] == 'pending':
            message = f'{case["name"]}: 用例未生成完整终态'
    elif gaps or NOT_COVERED in failures or (SKIPPED in failures and not publication_errors and not cleanup):
        status, category, message = NOT_COVERED, 'coverage', '存在未执行或未覆盖项'
    elif not cases or failures.keys() - {PASSED, SKIPPED}:
        status, category, message = ERROR, 'tool', '用例未生成完整终态'
    else:
        status, category, message = PASSED, None, ''
    _outcome(record, status, category, message, cleanup, publication_errors)
    return _publish(directory, primary_file, record, title, summary)


@dataclass
class ExecutionResult:
    """单会话专项直接发布自己的观察记录。"""

    record: dict
    surface: str
    primary_file: str = 'result.json'
    summary: dict | None = None

    def finish_session(self, error: BaseException | None, *, case) -> int:
        """独占会话先停机、发布，再传播最早的中断；普通失败仍按退出码返回。"""
        interruption = None if isinstance(error, Exception) else error
        self.record['artifactDir'] = str(case.runtime.directory)
        if isinstance(error, Exception):
            try:
                case.diagnostic_screenshot()
            except BaseException as capture_error:
                self.record.setdefault('evidenceGaps', []).append(
                    f'失败现场采集: {type(capture_error).__name__}: {capture_error}'.rstrip(': '))
                if not isinstance(capture_error, Exception):
                    interruption = capture_error
        try:
            case.close_session()
        except BaseException as close_error:
            if not isinstance(close_error, Exception) and interruption is None:
                interruption = close_error
        if interruption is not None:
            self.record['interrupted'] = True
        try:
            return self.finish(error if error is not None else interruption)
        finally:
            if interruption is not None:
                raise interruption

    def finish(self, error: BaseException | None) -> int:
        record = self.record
        record['surface'] = self.surface
        if error is not None:
            status = FAILED if isinstance(error, AssertionError) else ERROR
            category = 'assertion' if status == FAILED else 'tool'
            if not isinstance(error, Exception):
                record['interrupted'] = True
                category = 'interrupted'
            message = str(error) or type(error).__name__
        elif record.get('interrupted') and record.get('status') != ERROR:
            status, category, message = ERROR, 'interrupted', record.get('error') or '运行中断'
        elif record.get('status') in (FAILED, ERROR, NOT_COVERED, SKIPPED):
            status = record['status']
            category = record.get('failureClass') or {FAILED: 'assertion', ERROR: 'tool'}.get(status, 'coverage')
            message = record.get('failure', '')
        elif record.get('coverageGaps'):
            status, category, message = NOT_COVERED, 'coverage', '存在未覆盖项'
        elif record.get('status') in (PASSED, 'sampled'):
            status, category, message = record['status'], None, ''
        else:
            status, category, message = ERROR, 'tool', '专项未生成完整终态'
        publication_errors = [record['reportError']] if 'reportError' in record else []
        _outcome(record, status, category, message, record.get('cleanupErrors', []), publication_errors)
        return _publish(Path(record['artifactDir']), self.primary_file, record, record['name'], self.summary)
