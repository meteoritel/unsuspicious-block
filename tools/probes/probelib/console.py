"""控制隔离服务端并读取当前进程写出的完整日志行。"""
import re
import time

from .autojs import ProbeError


class ServerConsole:
    def __init__(self, process, log, metrics=None):
        self.process, self.log = process, log
        self.metrics = metrics
        self.offset = 0
        self.events = []

    def command(self, *commands):
        pipe = self.process.stdin
        pipe.write('\n'.join(commands) + '\n')
        pipe.flush()
        for command in commands:
            self.events.append(dict(channel='console', command=command, status='submitted'))
        if self.metrics is not None:
            self.metrics.reloads += sum(
                command.strip() == 'reload'
                or command.startswith(('datapack enable ', 'datapack disable '))
                or command.strip().startswith('usb journal catalog rebuild')
                for command in commands)
            self.metrics.events.extend(dict(channel='console', command=command) for command in commands)

    def wait(self, observe, *, timeout, description):
        deadline = time.monotonic() + timeout
        while time.monotonic() < deadline:
            with self.log.open('rb') as stream:
                stream.seek(self.offset)
                for raw in stream:
                    if not raw.endswith(b'\n'):
                        break
                    offset = self.offset
                    self.offset += len(raw)
                    line = raw.decode('utf-8', errors='replace').rstrip('\r\n')
                    result = observe(line, offset)
                    if result is not None:
                        return result
            if self.process.poll() is not None:
                raise ProbeError(f'{description}期间服务端退出 {self.process.returncode}: {self.log}')
            time.sleep(.15)
        raise ProbeError(f'{description}超时: {self.log}')

    def wait_ready(self):
        self.wait(lambda line, _: re.search(r'\bDone \([^)]+\)! For help, type "help"$', line),
                  timeout=180, description='等待服务端就绪')
