"""统一探针结果、失败分类与进程退出码。"""
from dataclasses import asdict, dataclass, field
from pathlib import Path
import json

from .report import render_subcommand


PASSED = "pass"
FAILED = "fail"
ERROR = "error"
SKIPPED = "skipped"
NOT_COVERED = "not_covered"
STATUSES = (PASSED, FAILED, ERROR, SKIPPED, NOT_COVERED)


@dataclass(frozen=True)
class Outcome:
    """单个用例或阶段的判定结果。"""

    name: str
    status: str = ERROR
    failure_class: str | None = None
    message: str = ""
    checks: tuple[dict, ...] = ()
    actions: tuple[dict, ...] = ()
    screenshots: tuple[dict, ...] = ()
    coverage: tuple[str, ...] = ()

    def to_dict(self) -> dict:
        data = asdict(self)
        return dict(data, status=self.status, failureClass=self.failure_class,
                    checks=[dict(item) for item in self.checks],
                    actions=[dict(item) for item in self.actions],
                    screenshots=[dict(item) for item in self.screenshots],
                    coverage=list(self.coverage))


def exit_code(statuses) -> int:
    """任一项工具/清理错误返回 2，否则业务失败返回 1，其余返回 0。"""
    statuses = list(statuses)
    if any(status == ERROR for status in statuses):
        return 2
    if any(status == FAILED for status in statuses):
        return 1
    return 0


def classify_error(error: BaseException) -> str:
    """区分业务断言与准备、协议、采集和清理错误。"""
    from .autojs import ProbeError

    return FAILED if isinstance(error, AssertionError) else ERROR if isinstance(error, ProbeError) else ERROR


@dataclass
class ExecutionResult:
    """单次探针会话的唯一结果对象，负责持久化与派生报告。"""

    name: str
    surface: str
    primary_file: str = "result.json"
    record: dict = field(default_factory=dict)

    def finish(self, error: BaseException | None, cleanup_errors: list[str]) -> int:
        record = self.record
        if cleanup_errors:
            record["status"] = ERROR
            record["failureClass"] = "cleanup"
            record["failure"] = record.get("failure") or "; ".join(cleanup_errors)
        elif error is not None:
            status = classify_error(error)
            record["status"] = status
            record["failureClass"] = "assertion" if status == FAILED else "tool"
            record["failure"] = record.get("failure") or str(error)
        elif record.get("passed"):
            record["status"] = PASSED
            record["failureClass"] = None
        elif record.get("status") in (FAILED, SKIPPED, NOT_COVERED, PASSED):
            record.setdefault("failureClass", "assertion" if record["status"] == FAILED else None)
        else:
            record["status"] = FAILED
            record["failureClass"] = record.get("failureClass") or "assertion"
        code = exit_code([record["status"]])
        record["exitCode"] = code
        write_json_safe(Path(record["artifactDir"]) / self.primary_file, record)
        render_subcommand(
            Path(record["artifactDir"]),
            title=self.name,
            exit_code=code,
            primary_file=self.primary_file,
            cases=[self._case_record()],
        )
        return code

    def _case_record(self) -> dict:
        record = self.record
        status = record.get("status", ERROR)
        return dict(
            name=record.get("name", self.name),
            surface=self.surface,
            status=status,
            message=record.get("failure", ""),
            assertions=record.get("assertions", []),
            actions=record.get("actions", []),
            checks=record.get("checks", []),
            screenshots=record.get("screenshots", []),
        )


def write_json_safe(path: Path, value) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(json.dumps(value, ensure_ascii=False, indent=2) + "\n", encoding="utf-8", newline="\n")


def scenario_result(name: str, surface: str, record: dict, runtime) -> ExecutionResult:
    """为战利品专项构造默认结果对象。"""
    record.setdefault("name", name)
    record.setdefault("artifactDir", str(runtime.directory))
    return ExecutionResult(name=name, surface=surface, record=record)
