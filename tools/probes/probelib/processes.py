"""启动并回收探针自有进程。"""
from contextlib import contextmanager
import os
import socket
import subprocess

from .autojs import ProbeError


class Cleanup:
    """独立记录每一步的失败，所有自有资源均已尝试回收后再传播中断。"""

    def __init__(self):
        self.errors: list[str] = []
        self.interruption: BaseException | None = None

    @contextmanager
    def step(self, label):
        try:
            yield
        except BaseException as error:
            self.errors.append(f'{label}: {type(error).__name__}: {error}'.rstrip(': '))
            if not isinstance(error, Exception) and self.interruption is None:
                self.interruption = error

    def raise_if_failed(self):
        if self.interruption is not None:
            raise self.interruption
        if self.errors:
            raise ProbeError('; '.join(self.errors))


def check_released_ports(ports, cleanup):
    for port in ports:
        with cleanup.step(f'端口 127.0.0.1:{port} 未释放'), socket.socket() as listener:
            listener.bind(('127.0.0.1', port))


def start_process(argv, directory, output, *, error_output=None, environment=None, with_input=False, desktop=None,
                  ownership=None):
    if os.name == 'nt':
        from .windows_process import WindowsProcess
        return WindowsProcess(argv, directory, output, error_output, environment, with_input, desktop, ownership)
    return subprocess.Popen(argv, cwd=directory, env=environment,
                            stdin=subprocess.PIPE if with_input else subprocess.DEVNULL,
                            stdout=output, stderr=error_output or subprocess.STDOUT, text=True, encoding='utf-8')


def close_process(process):
    if os.name == 'nt':
        return process.close()
    try:
        if process.poll() is None:
            process.kill()
            process.wait(timeout=10)
    finally:
        if process.stdin is not None:
            process.stdin.close()
    return False
