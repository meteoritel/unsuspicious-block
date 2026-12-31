"""将 AutoJS 的传输信封收敛成显式 side 的短求值。"""
from contextvars import ContextVar
from http.client import HTTPException
import json
import time
from urllib.error import HTTPError
from urllib.request import Request, urlopen


active_case = ContextVar('active_case', default=None)
active_step = ContextVar('active_step', default=None)


class ProbeError(RuntimeError):
    """配置、协议或运行环境未满足用例前置条件。"""


def is_js_integer(value) -> bool:
    # Rhino 将序号和 tick 也序列化为 1.0；不能把布尔值或小数截成有效回执。
    return type(value) in (int, float) and value.is_integer()


class AutoJS:
    def __init__(self, port: int, side: str, trace, pid: int, metrics, manifest):
        self.url = f'http://127.0.0.1:{port}/mcp'
        self.side = side
        self.trace = trace
        self.pid = pid
        self.script_generation = 0
        self.notification_cursor = 0
        self.notification_gap = False
        self.metrics = metrics
        self.manifest = manifest
        self.sequence = 0
        self.last_rpc = None

    def rpc(self, method: str, params: dict, *, meta: dict | None = None):
        self.sequence += 1
        payload = dict(jsonrpc='2.0', id=self.sequence, method=method, params=params)
        request = Request(self.url, json.dumps(payload).encode(), {'Content-Type': 'application/json'})
        started = time.monotonic()
        exchange = dict(id=self.sequence, side=self.side, pid=self.pid, method=method,
                        scriptGeneration=self.script_generation, submittedAt=time.time(), purpose='setup')
        if meta:
            exchange.update(meta)
        if 'scriptChars' not in exchange:
            exchange['params'] = params
        step = active_step.get()
        if step is not None:
            exchange['stepId'] = step['id']
            if step['purpose'] == 'cleanup':
                exchange['purpose'] = 'cleanup'
        location = dict(file=self.trace.name, id=self.sequence, side=self.side, pid=self.pid,
                        scriptGeneration=exchange['scriptGeneration'], actionId=exchange.get('actionId'),
                        purpose=exchange['purpose'], path='bridge')
        if step is not None:
            step['rpc'].append(location)
        raw = b''
        try:
            with urlopen(request, timeout=8) as response:
                exchange.update(status=response.status, headers=list(response.headers.items()))
                raw = response.read()
                body = raw.decode('utf-8', errors='replace')
                exchange['body'] = body
                envelope = json.loads(body)
        except HTTPError as error:
            with error:
                raw = error.read()
                body = raw.decode('utf-8', errors='replace')
                exchange.update(status=error.code, headers=list(error.headers.items()), body=body)
            raise ProbeError(f'{self.side} HTTP {error.code}: {body}') from error
        except (OSError, HTTPException, ValueError) as error:
            exchange['error'] = str(error)
            raise ProbeError(f'{self.side} HTTP/JSON: {error}') from error
        finally:
            exchange['elapsedMs'] = round((time.monotonic() - started) * 1000, 3)
            exchange.update(requestBytes=len(request.data), responseBytes=len(raw))
            self.metrics.record_rpc(self.side, len(request.data), len(raw), exchange['elapsedMs'])
            try:
                line = (json.dumps(exchange, ensure_ascii=False) + '\n').encode('utf-8')
                with self.trace.open('ab') as stream:
                    offset = stream.tell()
                    stream.write(line)
                location.update(byteOffset=offset, byteLength=len(line))
            except (OSError, ValueError) as error:
                # 轨迹写入失败不能覆盖调用本身的错误，尤其不能触发副作用重试。
                owner = step if step is not None else self.manifest
                owner.setdefault('evidenceGaps', []).append(f'{self.trace.name} RPC {self.sequence}: {error}')
            self.last_rpc = location
        if not isinstance(envelope, dict) or envelope.get('jsonrpc') != '2.0' or envelope.get('id') != self.sequence or 'error' in envelope or 'result' not in envelope:
            raise ProbeError(f'{self.side} JSON-RPC: {envelope}')
        return envelope['result']

    def tool(self, name: str, arguments: dict, *, meta: dict | None = None):
        trace_meta = dict(tool=name, **(meta or {}))
        result = self.rpc('tools/call', dict(name=name, arguments=arguments), meta=trace_meta)
        try:
            content = result['content']
            if len(content) != 1 or content[0]['type'] != 'text':
                raise ValueError('需要单个 text 结果')
            value = json.loads(content[0]['text'])
        except (KeyError, IndexError, TypeError, ValueError) as error:
            raise ProbeError(f'{self.side} MCP 结果格式: {result}') from error
        if not isinstance(value, dict):
            raise ProbeError(f'{self.side} MCP 内层需要对象: {value}')
        if diagnostics := value.get('diagnostics'):
            owner = active_case.get() or self.manifest
            owner.setdefault('diagnostics', {}).setdefault(self.side, []).extend(diagnostics)
        if result.get('isError') or value.get('ok') is False or name == 'eval_js' and value.get('ok') is not True:
            raise ProbeError(f'{self.side} {name}: {value}')
        return value

    def connect(self, process, timeout: float = 180):
        deadline = time.monotonic() + timeout
        last = '尚未连接'
        while time.monotonic() < deadline:
            if process.poll() is not None:
                raise ProbeError(f'{self.side} 启动退出 {process.returncode}，查看进程日志')
            try:
                self.rpc('initialize', dict(protocolVersion='2024-11-05', capabilities={},
                                            clientInfo=dict(name='usb-probes', version='1')))
                names = {tool['name'] for tool in self.rpc('tools/list', {})['tools']}
                if not {'status', 'eval_js'}.issubset(names):
                    raise ProbeError(f'缺少工具: {names}')
                status = self.tool('status', {})
                if any(s['side'] == self.side and s['available'] for s in status['sides']):
                    return status
                last = str(status)
            except ProbeError as error:
                last = str(error)
            time.sleep(.5)
        raise ProbeError(f'{self.side} 就绪超时: {last}')

    @staticmethod
    def _preview(expression: str, limit: int = 180) -> str:
        compact = ' '.join(expression.split())
        return compact if len(compact) <= limit else compact[:limit] + '…'

    def evaluate(self, expression: str, *, action_id: str | None = None, purpose='observation'):
        meta = dict(exprPreview=self._preview(expression), purpose=purpose)
        if action_id is not None:
            meta['actionId'] = action_id
        result = self.tool('eval_js', dict(code=f'JSON.stringify({expression})', side=self.side, timeout_ms=3000), meta=meta)
        try:
            return json.loads(result['value'])
        except (KeyError, TypeError, ValueError) as error:
            raise ProbeError(f'{self.side} 非结构化或截断求值: {result}') from error

    def install(self, source: str):
        # 安装脚本省略整段正文，仅在 RPC 轨迹中记录字节体量与标记，避免撑爆日志。
        meta = dict(exprPreview='<install script>', scriptChars=len(source), purpose='setup',
                    scriptGeneration=self.script_generation + 1)
        self.tool('eval_js', dict(code=source, side=self.side, timeout_ms=3000), meta=meta)
        self.script_generation += 1

    def action(self, action_id: str, expression: str, *, purpose='operation'):
        key = json.dumps(action_id)
        try:
            result = self.evaluate(f'Probe.action({key}, function(actionId) {{ return {expression}; }})',
                                   action_id=action_id, purpose=purpose)
        except ProbeError as original:
            # AutoJS 超时不取消任务；查询排在同一 side 队列后，永不重发副作用。
            try:
                result = self.evaluate(f'Probe.actions[{key}] || null', action_id=action_id)
            except ProbeError:
                raise original
            if not isinstance(result, dict) or result.get('state') not in ('done', 'error'):
                raise ProbeError(f'{action_id} 结果不明，需终止本实例: {original}') from original
            owner = active_case.get() or self.manifest
            owner.setdefault('actionRecoveries', {}).setdefault(self.side, []).append(
                dict(actionId=action_id, state=result['state'], cause=str(original), pid=self.pid,
                     scriptGeneration=self.script_generation, file=self.trace.name, rpcId=self.sequence))
        if result['state'] != 'done':
            raise ProbeError(f'{action_id}: {result}')
        return result.get('value')
