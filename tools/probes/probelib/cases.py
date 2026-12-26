"""单次用例的动作、观察、证据绑定和清理。"""
from collections import defaultdict
from contextlib import contextmanager
import json
import math
import time

from .autojs import ProbeError
from .evidence import Artifact, Finding
from .runtime import write_json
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
        self.verdict = Verdict(required)
        self._active_checks = ()
        self._evidence = defaultdict(list)
        self.cleanups = []
        self.client_baseline = None
        self.tables = set()
        self.scene_owned = False
        self.original_op = None
        self.player_baseline = None

    @property
    def server(self):
        return self.runtime.controls['server']

    @property
    def client(self):
        if 'client' not in self.runtime.controls:
            entry = self._record_action('client', 'start client')
            self.runtime.start('client')
            with self.runtime.metrics.measure('client.playerReady'):
                server = wait_for(lambda: self.server.evaluate('Probe.ready()'), lambda value: value['player'])
                client = wait_for(lambda: self.runtime.controls['client'].evaluate('Probe.ready()'),
                                  lambda value: value['player'])
            self.equal('两端玩家身份', client['uuid'], server['uuid'])
            entry.update(result=client, status='completed', completedAt=time.time())
            self.runtime.manifest.setdefault('clientEnvironments', []).append(self.runtime.controls['client'].evaluate('Probe.environment()'))
            write_json(self.runtime.directory / 'manifest.json', self.runtime.manifest)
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

    def own_table(self, table):
        if table not in self.tables:
            self.own_scene()
            expression = f'Probe.command({json.dumps("execute as UsbProbe run usb journal reset " + table)})'
            self.defer('server', expression)
            self.action('server', expression)
            self.expect('清空本场景表并自然同步', lambda: self.client.evaluate(f'Probe.journal({json.dumps(table)})'),
                        lambda value: not value['unlocked'] and value['history'] is None,
                        expected='未解锁且无历史')
            self.tables.add(table)
            self.record['ownedTables'] = sorted(self.tables)

    def cleanup(self):
        errors = self.record.setdefault('cleanupErrors', [])
        # 清理只使用已启动且当前有效的连接；重启不会留下旧 control。
        if 'client' in self.runtime.controls:
            try:
                self.runtime.controls['client'].evaluate('(Probe.releaseInput(), Probe.closeScreen())')
            except Exception as error:
                errors.append(f'释放输入: {error}')
        for side, expression in reversed(self.cleanups):
            if side not in self.runtime.controls:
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
        return errors

    def equal(self, label, actual, expected):
        self.record['phase'] = 'assert'
        self.record['assertions'].append(dict(label=label, expected=expected, actual=actual, passed=actual == expected))
        if actual != expected:
            raise AssertionError(f'{label}: expected={expected!r}, actual={actual!r}')

    @contextmanager
    def step(self, *checks: Check):
        """将作用域内的动作关联到必验项，允许多个独立阶段共同提供证据。"""
        for check in checks:
            self.verdict.require_pending(check)
        previous = self._active_checks
        self._active_checks = tuple(dict.fromkeys((*previous, *checks)))
        try:
            yield
        finally:
            self._active_checks = previous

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
        self.verdict.wait(check, observe, expected, timeout, actions=self._action_ids(check, actions))

    def expect(self, label, query, accept, *, expected, timeout=45):
        self.record['phase'] = 'assert'
        deadline = time.monotonic() + timeout
        actual = None
        while True:
            actual = query()
            passed = bool(accept(actual))
            if passed or time.monotonic() >= deadline:
                self.record['assertions'].append(dict(label=label, expected=expected, actual=actual, passed=passed))
                if not passed:
                    raise AssertionError(f'{label}: expected={expected!r}, actual={actual!r}')
                return actual
            time.sleep(.15)

    def action(self, side, expression):
        self.record['phase'] = side + '-action'
        control = self.client if side == 'client' else self.server
        entry = self._record_action(side, expression, channel='autojs.action')
        key = entry['id']
        try:
            value = control.action(key, expression)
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

    def _record_action(self, side, expression, *, channel='autojs'):
        actions = self.record.setdefault('actions', [])
        entry = dict(id=f'{self.record["name"]}/{len(actions)}', side=side, expression=expression,
                     channel=channel, status='pending', submittedAt=time.time())
        actions.append(entry)
        for check in self._active_checks:
            self._evidence[check].append(entry['id'])
        return entry

    def restart_server(self, *, fresh_client=False):
        self.record['phase'] = 'server-restart'
        entry = self._record_action('server', 'restart server')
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
        return self.action('client', f'Probe.click({json.dumps(key)})')

    def resize(self, width, height):
        self.action('client', f'Probe.resize({width},{height})')
        return wait_for(lambda: self.client.evaluate('Probe.layout()'),
                        lambda layout: layout['window'] == [width, height])

    def hover(self, key):
        self.stable_layout()
        self.action('client', f'Probe.hover({json.dumps(key)})')
        wait_for(lambda: self.client.evaluate(f'Probe.hovered({json.dumps(key)})'), bool)

    def screenshot(self, name):
        self.record['phase'] = 'capture'
        path = self.runtime.directory / f'{self.record["name"]}-{name}.png'
        result = capture_f2(self.runtime.directory / 'client/screenshots', path, timeout=30,
                            press=lambda: self.action('client', 'Probe.pressF2()'))
        result['relative'] = path.name
        self.record['screenshots'].append(result)
        return result

    def diagnostic_screenshot(self):
        if 'client' not in self.runtime.controls:
            return
        path = self.runtime.directory / f'{self.record["name"]}-failure.png'
        phase = self.record.get('phase', 'capture')
        try:
            result = capture_frame(self, path, timeout=10)
            result.update(relative=path.name, diagnostic=True)
            self.record['screenshots'].append(result)
        except Exception as error:
            self.record['diagnosticCaptureError'] = str(error)
        finally:
            self.record['phase'] = phase
