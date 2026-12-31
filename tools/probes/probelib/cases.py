"""单次用例的动作、观察、证据绑定和清理。"""
from collections import defaultdict
from contextlib import contextmanager, nullcontext
import json
import math
from pathlib import Path
import sys
import time

from .autojs import ProbeError, active_step
from .evidence import Artifact, Finding
from .execution import FAILED, PASSED, write_json
from .screenshots import capture_f2, capture_frame
from .verdicts import Check, Verdict, wait_for


def catalog_generation(control):
    """读取服务端目录代次，供 reload 重建 AutoJS 作用域期间轮询。"""
    return int(control.evaluate(
        'String(Java.loadClass("com.meteorite.tools.probe.server.LootCatalogProbe").generation())'
    ))


class Case:
    def __init__(self, runtime, record, required=()):
        self.runtime, self.record = runtime, record
        self.artifact_dir = Path(record.get('artifactDir', runtime.directory))
        self.case_id = f'{runtime.directory.parent.name}/{runtime.directory.name}/{record["name"]}'
        self.verdict = Verdict(required)
        self._active_checks = ()
        self._evidence = defaultdict(list)
        self.cleanups = []
        self.client_baseline = None
        self.scene_owned = False
        self.original_op = None
        self.player_baseline = None
        self.cleanup_interrupt = None

    @property
    def server(self):
        return self.runtime.controls['server']

    @property
    def client(self):
        if 'client' not in self.runtime.controls:
            entry = self._record_action('client', 'start client', channel='process')
            try:
                control = self.runtime.start('client')
                entry.update(pid=control.pid, scriptGeneration=control.script_generation)
                with self.runtime.metrics.measure('client.playerReady'):
                    server = wait_for(lambda: self.server.evaluate('Probe.ready()'), lambda value: value['player'])
                    client = wait_for(lambda: control.evaluate('Probe.ready()'), lambda value: value['player'])
                self.equal('两端玩家身份', client['uuid'], server['uuid'])
                self.runtime.manifest.setdefault('clientEnvironments', []).append(control.evaluate('Probe.environment()'))
                write_json(self.runtime.directory / 'manifest.json', self.runtime.manifest)
            except Exception as error:
                entry.update(status='error', error=str(error), completedAt=time.time())
                raise
            entry.update(result=client, status='completed', completedAt=time.time())
        control = self.runtime.controls['client']
        if self.client_baseline is None:
            self.client_baseline = control.evaluate('Probe.presentation()')
            self.record['presentationBefore'] = self.client_baseline
            self.defer('client', f'Probe.restorePresentation({json.dumps(self.client_baseline)})')
        return control

    def defer(self, side, expression):
        self.cleanups.append((side, expression))

    def own_scene(self):
        if not self.scene_owned:
            self.player_baseline = self.server.evaluate('Probe.capturePlayerState()')
            self.record['playerBefore'] = self.player_baseline
            self.defer('server', f'Probe.restorePlayerState({json.dumps(self.player_baseline)})')
            was_op = self.server.evaluate('Probe.server().getPlayerList().isOp(Probe.player().getGameProfile())')
            self.original_op = was_op
            self.record['opBefore'] = was_op
            self.defer('server', 'Probe.command("' + ('op' if was_op else 'deop') + ' UsbProbe")')
            self.scene_owned = True

    def reset_table(self, table, *, reset_after):
        client = self.client
        self.own_scene()
        expression = f'Probe.command({json.dumps("execute as UsbProbe run usb journal reset " + table)})'
        if reset_after:
            self.defer('server', expression)
            self.record.setdefault('ownedTables', []).append(table)
        self.action('server', expression)
        self.expect('清空本场景表并自然同步', lambda: client.evaluate(f'Probe.journal({json.dumps(table)})'),
                    lambda value: not value['unlocked'] and value['history'] is None,
                    expected='未解锁且无历史')

    def cleanup(self):
        errors = self.record.setdefault('cleanupErrors', [])
        try:
            with self.step(label='恢复输入、窗口与场景', purpose='cleanup'):
                self._restore(errors)
        except Exception as error:
            errors.append(f'清理用例失败: {error}')
        if self.cleanup_interrupt is not None:
            raise self.cleanup_interrupt

    @contextmanager
    def restore(self, label):
        """在关闭界面前恢复场景控件，清理失败单列，保留业务首因。"""
        primary = sys.exception()
        try:
            with self.step(label=label, purpose='cleanup'):
                yield
        except BaseException as error:
            self.record.setdefault('cleanupErrors', []).append(f'{label}: {type(error).__name__}: {error}')
            if not isinstance(error, Exception):
                if primary is None:
                    raise
                if self.cleanup_interrupt is None:
                    self.cleanup_interrupt = primary if not isinstance(primary, Exception) else error

    def close_session(self):
        """独占会话先恢复现场，再回收进程，两个阶段共用同一份错误记录。"""
        errors = self.record.setdefault('cleanupErrors', [])
        interrupted = None
        try:
            self.cleanup()
        except BaseException as error:
            errors.append(f'场景恢复中断: {type(error).__name__}')
            interrupted = error
        try:
            self.runtime.close()
        except BaseException as error:
            errors.append(f'会话关闭失败: {type(error).__name__}: {error}')
            if interrupted is None:
                raise
        finally:
            errors.extend(self.runtime.cleanup_errors)
        if interrupted is not None:
            raise interrupted

    def _restore(self, errors):
        # 清理只使用已启动且当前有效的连接；重启不会留下旧 control。
        if 'client' in self.runtime.controls:
            for expression in ('Probe.releaseInput()', 'Probe.closeScreen()'):
                try:
                    self.runtime.controls['client'].evaluate(expression)
                except Exception as error:
                    errors.append(f'client {expression}: {error}')
        for side, expression in reversed(self.cleanups):
            if side not in self.runtime.controls:
                errors.append(f'{side} 已断开，无法执行 {expression}')
                continue
            try:
                self.runtime.controls[side].evaluate(expression)
            except Exception as error:
                errors.append(f'{side} {expression}: {error}')
        if self.client_baseline is not None and 'client' in self.runtime.controls:
            try:
                self.record['presentationAfter'] = wait_for(
                    lambda: self.runtime.controls['client'].evaluate('Probe.presentation()'),
                    lambda value: value == self.client_baseline, timeout=10)
            except Exception as error:
                errors.append(f'恢复窗口: {error}')
        server_control = self.runtime.controls.get('server')
        player_online = False
        if server_control is not None and (self.player_baseline is not None or self.original_op is not None):
            try:
                player_online = bool(server_control.evaluate('Probe.player() !== null'))
            except Exception as error:
                errors.append(f'检查清理期玩家在线状态: {error}')
        if self.player_baseline is not None and player_online:
            try:
                actual = server_control.evaluate('Probe.capturePlayerState()')
                self.record['playerAfter'] = actual
                if not self._player_states_match(actual, self.player_baseline):
                    errors.append(f'恢复玩家状态: expected={self.player_baseline}, actual={actual}')
            except Exception as error:
                errors.append(f'恢复玩家状态: {error}')
        if self.original_op is not None and player_online:
            try:
                actual = server_control.evaluate('Probe.server().getPlayerList().isOp(Probe.player().getGameProfile())')
                self.record['opAfter'] = actual
                if actual != self.original_op:
                    errors.append(f'恢复权限: expected={self.original_op}, actual={actual}')
            except Exception as error:
                errors.append(f'恢复权限: {error}')

    def equal(self, label, actual, expected):
        self._assertion(label, actual, expected, actual == expected)

    def _assertion(self, label, actual, expected, passed):
        self.record['phase'] = 'assert'
        observation = dict(id=label, expected=expected, actual=actual, status=PASSED if passed else FAILED)
        if (step := active_step.get()) is not None:
            observation.update(stepId=step['id'], actionIds=list(step['actions']))
        self.record['assertions'].append(observation)
        if not passed:
            raise AssertionError(f'{label}: expected={expected!r}, actual={actual!r}')

    @contextmanager
    def step(self, *checks: Check, label=None, purpose='operation', frames=()):
        """保留步骤内只读请求和输入的同一时间窗；重启时分别截取新旧进程的区间。"""
        for check in checks:
            self.verdict.require_pending(check)
        previous = self._active_checks
        steps = self.record.setdefault('steps', [])
        ids = [check.id for check in checks]
        step = dict(id=f'{self.case_id}/step-{len(steps) + 1}', label=label or ', '.join(ids),
                    purpose=purpose, checks=ids, actions=[], rpc=[], frames=[], notifications=[],
                    requiredFrames=[f'{self.record["name"]}-{name}.png' for name in frames])
        self.runtime.collect_notifications()
        steps.append(step)
        token = active_step.set(step)
        self._active_checks = tuple(dict.fromkeys((*previous, *checks)))
        try:
            with self.runtime.capture_logs(step, 'logs'):
                step['startedAt'] = time.time()
                try:
                    yield step
                except Exception as error:
                    step['error'] = str(error)
                    if purpose != 'cleanup' and 'failedStep' not in self.record:
                        self.record['failedStep'] = step['id']
                        self._active_checks = ()
                        self._capture_failure(step)
                    raise
                finally:
                    self.runtime.collect_notifications()
                    step['completedAt'] = time.time()
        finally:
            self._active_checks = previous
            active_step.reset(token)

    def _action_ids(self, check: Check, actions):
        ids = dict.fromkeys((*self._evidence[check], *actions))
        if actions:
            known = {action['id'] for action in self.record.get('actions', ())}
            if unknown := ids.keys() - known:
                raise ProbeError(f'{check.id} 引用了当前用例之外的动作 {sorted(unknown)}')
        return tuple(ids)

    def check(self, check: Check, actual, expected, *, actions=(), observation=None):
        self.record['phase'] = 'assert'
        self.verdict.check(check, actual, expected, actions=self._action_ids(check, actions), observation=observation)

    def await_check(self, check: Check, observe, expected, *, timeout=45, actions=()):
        self.record['phase'] = 'assert'
        return self.verdict.wait(check, observe, expected, timeout, actions=self._action_ids(check, actions))

    def expect(self, label, query, accept, *, expected, timeout=45):
        self.record['phase'] = 'assert'
        deadline = time.monotonic() + timeout
        actual = None
        while True:
            actual = query()
            passed = bool(accept(actual))
            if passed or time.monotonic() >= deadline:
                self._assertion(label, actual, expected, passed)
                return actual
            time.sleep(.15)

    def action(self, side, expression, *, path='bridge'):
        self.record['phase'] = side + '-action'
        control = self.client if side == 'client' else self.server
        entry = self._record_action(side, expression, channel='autojs.action', path=path)
        key = entry['id']
        try:
            value = control.action(key, expression, purpose=entry['purpose'])
        except Exception as error:
            entry.update(status='error', failureClass='tool', error=str(error), completedAt=time.time())
            raise
        entry.update(result=value, status='completed', completedAt=time.time())
        return value

    def commands(self, *commands):
        self.record['phase'] = 'server-command'
        entry = self._record_action('server', list(commands), channel='console')
        try:
            self.runtime.console.command(*commands)
        except Exception as error:
            entry.update(status='error', failureClass='tool', error=str(error), completedAt=time.time())
            raise
        entry.update(status='submitted', completedAt=time.time())
        return entry['id']

    def finding(self, identifier, severity, message, data=None):
        entry = Finding(identifier, severity, message, data).as_dict()
        self.record.setdefault('findings', []).append(entry)
        return entry

    def artifact(self, kind, label, path, **meta):
        entry = Artifact(kind, label, str(path), meta).as_dict()
        self.record.setdefault('artifacts', []).append(entry)
        return entry

    @property
    def last_action(self):
        return self.record['actions'][-1]['id']

    def _record_action(self, side, expression, *, channel, path=None):
        actions = self.record.setdefault('actions', [])
        step = active_step.get()
        entry = dict(id=f'{self.case_id}/action-{len(actions) + 1}', side=side, expression=expression,
                     channel=channel, path=path or channel, status='pending', submittedAt=time.time(),
                     purpose=step['purpose'] if step else 'operation')
        if step is not None:
            entry['stepId'] = step['id']
            step['actions'].append(entry['id'])
            if 'error' in step:
                entry['purpose'] = 'diagnostic'
        if side in self.runtime.processes:
            entry['pid'] = self.runtime.processes[side].pid
        if side in self.runtime.controls:
            entry['scriptGeneration'] = self.runtime.controls[side].script_generation
        actions.append(entry)
        for check in self._active_checks:
            self._evidence[check].append(entry['id'])
        return entry

    def restart_server(self, *, fresh_client=False):
        self.record['phase'] = 'server-restart'
        entry = self._record_action('server', 'restart server', channel='process')
        try:
            if 'client' in self.runtime.processes:
                self.runtime.stop('client')
            before = self.runtime.processes['server'].pid
            self.runtime.stop('server')
            if fresh_client:
                self.runtime.fresh_client()
            self.runtime.start('server')
        except Exception as error:
            entry.update(status='error', failureClass='tool', error=str(error), completedAt=time.time())
            raise
        entry.update(
            result=dict(before=before, after=self.runtime.processes['server'].pid, freshClient=fresh_client),
            status='completed',
            completedAt=time.time(),
        )
        return entry['id']

    def reload_resources(self, *, timeout=90, label=None, wait_generation=True):
        """重载服务端数据，等待目录代次推进并自动重装已声明脚本模块。"""
        self.record['phase'] = 'server-reload'
        before = catalog_generation(self.server) if wait_generation else None
        self.action('server', 'Probe.command("reload")')
        generation = None
        if wait_generation:
            if label:
                generation = self.expect(label, lambda: catalog_generation(self.server),
                                          lambda value: value > before, expected={'generationGreaterThan': before},
                                          timeout=timeout)
            else:
                generation = wait_for(lambda: catalog_generation(self.server), lambda value: value > before,
                                      timeout=timeout)
        self.runtime.reinstall()
        if (step := active_step.get()) is not None:
            step.setdefault('reloads', []).append(dict(before=before, after=generation, actionId=self.last_action))
        return generation

    @staticmethod
    def _player_states_match(actual, expected):
        return (actual['dimension'] == expected['dimension']
                and actual['gameMode'] == expected['gameMode']
                and actual['health'] == expected['health']
                and all(abs(current - original) < 0.01
                        for current, original in zip(actual['position'], expected['position']))
                and all(abs(math.remainder(current - original, 360)) < 0.1
                        for current, original in zip(actual['rotation'], expected['rotation'])))

    def stable_layout(self):
        previous = None
        def stable(value):
            nonlocal previous
            same = value == previous
            previous = value
            return same
        return wait_for(lambda: self.client.evaluate('Probe.layout()'), stable)

    def click(self, key):
        self.stable_layout()
        return self.action('client', f'Probe.click({json.dumps(key)})', path='screen-event')

    def resize(self, width, height):
        self.action('client', f'Probe.resize({width},{height})')
        return wait_for(lambda: self.client.evaluate('Probe.layout()'),
                        lambda layout: layout['window'] == [width, height])

    def hover(self, key):
        self.stable_layout()
        self.action('client', f'Probe.hover({json.dumps(key)})')
        wait_for(lambda: self.client.evaluate(f'Probe.hovered({json.dumps(key)})'), bool)

    def screenshot(self, name):
        path = self.artifact_dir / f'{self.record["name"]}-{name}.png'
        current = active_step.get()
        if current is not None and path.name in current['requiredFrames']:
            scope = nullcontext(current)
        else:
            scope = self.step(label=name, purpose='observation', frames=(name,))
        with scope as step:
            self.record['phase'] = 'capture'
            result = capture_f2(self.runtime.directory / 'client/screenshots', path, timeout=30,
                                press=lambda: self.action('client', 'Probe.pressF2()', path='client-key'))
            result.update(relative=path.name, actionId=self.last_action, purpose='acceptance', stepId=step['id'])
            step['frames'].append(path.name)
            self.record['screenshots'].append(result)
            return result

    def diagnostic_screenshot(self):
        if 'failedStep' in self.record or 'client' not in self.runtime.controls:
            return
        with self.step(label='保留失败现场', purpose='diagnostic') as step:
            self._capture_failure(step)

    def _capture_failure(self, step):
        if 'client' not in self.runtime.controls:
            return
        path = self.artifact_dir / f'{self.record["name"]}-failure.png'
        phase = self.record.get('phase', 'capture')
        try:
            result = capture_frame(self, path, timeout=10)
            result.update(relative=path.name, diagnostic=True, purpose='diagnostic',
                          stepId=step['id'], actionId=self.last_action)
            step['frames'].append(path.name)
            self.record['screenshots'].append(result)
        except Exception as error:
            step.setdefault('evidenceGaps', []).append(f'现场截图 {path.name} 失败: {error}')
        finally:
            self.record['phase'] = phase
