"""执行已登记的必验项，并保留独立预期和原始观察。"""
from dataclasses import dataclass
import time

from .autojs import ProbeError


def wait_for(query, accept, timeout=45):
    deadline = time.monotonic() + timeout
    last = None
    while time.monotonic() < deadline:
        last = query()
        if accept(last):
            return last
        time.sleep(.15)
    raise ProbeError(f'等待超时，最后状态: {last}')


@dataclass(frozen=True, slots=True)
class Check:
    id: str
    basis: str
    source: str

    def __post_init__(self):
        if not self.id.strip() or not self.basis.strip() or not self.source.strip():
            raise ProbeError(f'必验项 {self.id!r} 需要填写 ID、独立预期依据和观察来源')


class Verdict:
    def __init__(self, required):
        self.required = {check.id: check for check in required}
        self.results = {}

    def require_pending(self, check: Check):
        if self.required.get(check.id) is not check or check.id in self.results:
            raise ProbeError(f'必验项未登记或重复执行: {check.id}')

    def check(self, check: Check, actual, expected, *, actions, observation=None):
        self.require_pending(check)
        if actual is ... or expected is ...:
            raise ProbeError(f'{check.id} 尚未填写实际观察或独立预期')
        passed = actual == expected
        record = dict(id=check.id, basis=check.basis, source=check.source, phase='assert',
                      actual=actual, expected=expected, passed=passed, actionIds=list(actions))
        if observation is not None:
            record['observation'] = observation
        self.results[check.id] = record
        if not passed:
            raise AssertionError(f'{check.id}: expected={expected!r}, actual={actual!r}')

    def wait(self, check: Check, observe, expected, timeout, *, actions):
        self.require_pending(check)
        deadline = time.monotonic() + timeout
        while True:
            actual = observe()
            if actual == expected or time.monotonic() >= deadline:
                self.check(check, actual, expected, actions=actions)
                return actual
            time.sleep(.15)

    def complete(self):
        missing = self.required.keys() - self.results.keys()
        if not self.required or missing:
            raise ProbeError('缺少必验项: ' + (', '.join(sorted(missing)) or '用例未声明'))
        failed = [name for name, result in self.results.items() if not result['passed']]
        if failed:
            raise AssertionError('必验项失败: ' + ', '.join(failed))
