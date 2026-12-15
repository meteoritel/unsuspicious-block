"""按会话统计嵌套阶段的墙钟耗时与控制面开销。"""
from contextlib import contextmanager
from time import monotonic


class Metrics:
    def __init__(self):
        self.started = monotonic()
        self.stages = {}
        self.rpc = {}
        self.preparations = []
        self.events = []
        self.game_jvms = 0
        self.reloads = 0
        self.gradle_calls = 0

    @contextmanager
    def measure(self, name):
        started = monotonic()
        try:
            yield
        finally:
            stage = self.stages.setdefault(name, dict(calls=0, elapsedMs=0))
            stage['calls'] += 1
            stage['elapsedMs'] += round((monotonic() - started) * 1000, 3)

    def record_rpc(self, side, request_bytes, response_bytes, elapsed_ms):
        totals = self.rpc.setdefault(side, dict(calls=0, requestBytes=0, responseBytes=0, elapsedMs=0))
        totals['calls'] += 1
        totals['requestBytes'] += request_bytes
        totals['responseBytes'] += response_bytes
        totals['elapsedMs'] += elapsed_ms

    def include(self, session):
        self.game_jvms += session.game_jvms
        self.reloads += session.reloads
        self.gradle_calls += session.gradle_calls
        self.preparations.extend(session.preparations)
        self.events.extend(session.events)
        for name, values in session.stages.items():
            stage = self.stages.setdefault(name, dict(calls=0, elapsedMs=0))
            stage['calls'] += values['calls']
            stage['elapsedMs'] += values['elapsedMs']
        for side, values in session.rpc.items():
            totals = self.rpc.setdefault(side, dict.fromkeys(values, 0))
            for key, value in values.items():
                totals[key] += value

    def summary(self):
        return dict(elapsedMs=round((monotonic() - self.started) * 1000, 3), stages=self.stages,
                    gradleCalls=self.gradle_calls, gameJvms=self.game_jvms, reloads=self.reloads,
                    rpc=self.rpc, preparations=self.preparations, events=self.events)
