"""启动并回收探针自有进程。"""
import os
import subprocess


def start_process(argv, directory, output, *, error_output=None, environment=None, with_input=False, desktop=None):
    if os.name == 'nt':
        from .windows_process import WindowsProcess
        return WindowsProcess(argv, directory, output, error_output, environment, with_input, desktop)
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
