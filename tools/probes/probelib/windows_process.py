"""在根进程执行前将其纳入 Job Object，回收同一启动产生的子进程。"""
import ctypes as ct
from ctypes import wintypes as wt
import msvcrt
import os
import subprocess
import time

from .autojs import ProbeError
from .processes import Cleanup


CREATE_SUSPENDED = 0x00000004
CREATE_UNICODE_ENVIRONMENT = 0x00000400
CREATE_NO_WINDOW = 0x08000000
JOB_OBJECT_LIMIT_KILL_ON_JOB_CLOSE = 0x00002000
JOB_BASIC_ACCOUNTING = 1
JOB_PROCESS_IDS = 3
JOB_EXTENDED_LIMITS = 9
SYNCHRONIZE = 0x00100000
PROCESS_QUERY_LIMITED_INFORMATION = 0x1000
ERROR_INVALID_PARAMETER = 87
ERROR_MORE_DATA = 234
WAIT_OBJECT_0 = 0
WAIT_TIMEOUT = 258


class _StartupInfo(ct.Structure):
    _fields_ = [('cb', wt.DWORD), ('reserved', wt.LPWSTR), ('desktop', wt.LPWSTR), ('title', wt.LPWSTR),
                ('x', wt.DWORD), ('y', wt.DWORD), ('width', wt.DWORD), ('height', wt.DWORD),
                ('charsX', wt.DWORD), ('charsY', wt.DWORD), ('fill', wt.DWORD), ('flags', wt.DWORD),
                ('show', wt.WORD), ('reservedSize', wt.WORD), ('reservedData', ct.c_void_p),
                ('stdin', wt.HANDLE), ('stdout', wt.HANDLE), ('stderr', wt.HANDLE)]


class _ProcessInfo(ct.Structure):
    _fields_ = [('process', wt.HANDLE), ('thread', wt.HANDLE), ('pid', wt.DWORD), ('tid', wt.DWORD)]


class _BasicLimits(ct.Structure):
    _fields_ = [('processTime', ct.c_longlong), ('jobTime', ct.c_longlong), ('flags', wt.DWORD),
                ('minWorkingSet', ct.c_size_t), ('maxWorkingSet', ct.c_size_t), ('processLimit', wt.DWORD),
                ('affinity', ct.c_size_t), ('priority', wt.DWORD), ('scheduling', wt.DWORD)]


class _ExtendedLimits(ct.Structure):
    _fields_ = [('basic', _BasicLimits), ('io', ct.c_ulonglong * 6), ('processMemory', ct.c_size_t),
                ('jobMemory', ct.c_size_t), ('peakProcessMemory', ct.c_size_t), ('peakJobMemory', ct.c_size_t)]


class _Accounting(ct.Structure):
    _fields_ = [('userTime', ct.c_longlong), ('kernelTime', ct.c_longlong),
                ('periodUserTime', ct.c_longlong), ('periodKernelTime', ct.c_longlong),
                ('pageFaults', wt.DWORD), ('processes', wt.DWORD),
                ('activeProcesses', wt.DWORD), ('terminatedProcesses', wt.DWORD)]


_kernel = ct.WinDLL('kernel32', use_last_error=True)


def _bind(name, result, *arguments):
    function = getattr(_kernel, name)
    function.argtypes = arguments
    function.restype = result
    return function


_create_job = _bind('CreateJobObjectW', wt.HANDLE, ct.c_void_p, wt.LPCWSTR)
_set_job = _bind('SetInformationJobObject', wt.BOOL, wt.HANDLE, ct.c_int, ct.c_void_p, wt.DWORD)
_query_job = _bind('QueryInformationJobObject', wt.BOOL, wt.HANDLE, ct.c_int, ct.c_void_p,
                   wt.DWORD, ct.POINTER(wt.DWORD))
_assign_job = _bind('AssignProcessToJobObject', wt.BOOL, wt.HANDLE, wt.HANDLE)
_terminate_job = _bind('TerminateJobObject', wt.BOOL, wt.HANDLE, wt.UINT)
_create_process = _bind('CreateProcessW', wt.BOOL, wt.LPCWSTR, wt.LPWSTR,
                        ct.c_void_p, ct.c_void_p, wt.BOOL, wt.DWORD, ct.c_void_p, wt.LPCWSTR,
                        ct.POINTER(_StartupInfo), ct.POINTER(_ProcessInfo))
_terminate_process = _bind('TerminateProcess', wt.BOOL, wt.HANDLE, wt.UINT)
_open_process = _bind('OpenProcess', wt.HANDLE, wt.DWORD, wt.BOOL, wt.DWORD)
_in_job = _bind('IsProcessInJob', wt.BOOL, wt.HANDLE, wt.HANDLE, ct.POINTER(wt.BOOL))
_resume_thread = _bind('ResumeThread', wt.DWORD, wt.HANDLE)
_wait = _bind('WaitForSingleObject', wt.DWORD, wt.HANDLE, wt.DWORD)
_exit_code = _bind('GetExitCodeProcess', wt.BOOL, wt.HANDLE, ct.POINTER(wt.DWORD))
_close = _bind('CloseHandle', wt.BOOL, wt.HANDLE)


def _checked(result):
    if not result:
        raise ct.WinError(ct.get_last_error())
    return result


def _command_line(argv, environment):
    if not str(argv[0]).lower().endswith('.bat'):
        return subprocess.list2cmdline(argv)
    # cmd 的批处理入口只展开这一层变量，路径内的 % 与 ! 保持字面值。
    if any('"' in arg or '\r' in arg or '\n' in arg for arg in argv):
        raise ProbeError('Gradle 批处理参数包含引号或换行')
    environment['USB_PROBE_GRADLE_COMMAND'] = ' '.join(f'"{arg}"' for arg in argv)
    cmd = subprocess.list2cmdline([os.environ['SystemRoot'] + r'\System32\cmd.exe'])
    return cmd + ' /d /v:off /s /c "%USB_PROBE_GRADLE_COMMAND%"'


class WindowsProcess:
    """持有原生根进程与 Job 句柄，支持普通窗口与指定 desktop。"""

    def __init__(self, argv, directory, output, error_output, environment, with_input, desktop, ownership):
        # CreateProcessW 返回时即可交付中断，原生输出缓冲区本身必须归实例所有。
        self._info = _ProcessInfo()
        self.job = None
        self.stdin = None
        self.returncode = None
        self.ownership = ownership if ownership is not None else {}
        self.ownership['jobAssigned'] = False
        try:
            self.job = _checked(_create_job(None, None))
            limits = _ExtendedLimits()
            limits.basic.flags = JOB_OBJECT_LIMIT_KILL_ON_JOB_CLOSE
            _checked(_set_job(self.job, JOB_EXTENDED_LIMITS, ct.byref(limits), ct.sizeof(limits)))
            if with_input:
                read_fd, write_fd = os.pipe()
                self.stdin = os.fdopen(write_fd, 'w', encoding='utf-8')
                child_input = os.fdopen(read_fd, 'rb')
            else:
                child_input = open(os.devnull, 'rb')
            with child_input:
                self._start(argv, directory, child_input, output, error_output, environment, desktop)
        except BaseException as error:
            self.ownership.update(pid=self.pid, launchError=f'{type(error).__name__}: {error}')
            try:
                self.close()
            except Exception as cleanup_error:
                error.add_note(f'Windows 启动回收失败: {cleanup_error}')
            raise

    @property
    def pid(self):
        return self._info.pid

    def _start(self, argv, directory, child_input, output, error_output, environment, desktop):
        environment = dict(os.environ if environment is None else environment)
        command = ct.create_unicode_buffer(_command_line(argv, environment))
        variables = ct.create_unicode_buffer('\0'.join(f'{key}={value}' for key, value in
                                                       sorted(environment.items(), key=lambda pair: pair[0].upper())) + '\0\0')
        streams = (child_input, output) if error_output is None or error_output is output else (
            child_input, output, error_output)
        handles = [msvcrt.get_osfhandle(stream.fileno()) for stream in streams]
        stderr_handle = handles[1] if len(handles) == 2 else handles[2]
        inherited = [os.get_handle_inheritable(handle) for handle in handles]
        startup = _StartupInfo(cb=ct.sizeof(_StartupInfo), desktop=desktop, flags=subprocess.STARTF_USESTDHANDLES,
                               stdin=handles[0], stdout=handles[1], stderr=stderr_handle)
        try:
            for handle in handles:
                os.set_handle_inheritable(handle, True)
            flags = CREATE_SUSPENDED | CREATE_NO_WINDOW | CREATE_UNICODE_ENVIRONMENT
            _checked(_create_process(None, command, None, None, True, flags, variables, str(directory),
                                     ct.byref(startup), ct.byref(self._info)))
            self.ownership['pid'] = self.pid
            _checked(_assign_job(self.job, self._info.process))
            self.ownership['jobAssigned'] = True
            if _resume_thread(self._info.thread) == 0xffffffff:
                raise ct.WinError(ct.get_last_error())
        finally:
            if self._info.thread:
                _close(self._info.thread)
            for handle, previous in zip(handles, inherited):
                os.set_handle_inheritable(handle, previous)

    def poll(self):
        if self.returncode is not None:
            return self.returncode
        state = _wait(self._info.process, 0)
        if state == WAIT_TIMEOUT:
            return None
        if state != WAIT_OBJECT_0:
            raise ct.WinError(ct.get_last_error())
        code = wt.DWORD()
        _checked(_exit_code(self._info.process, ct.byref(code)))
        self.returncode = code.value
        return self.returncode

    def wait(self, timeout=None):
        deadline = None if timeout is None else time.monotonic() + timeout
        while (code := self.poll()) is None:
            if deadline is not None and time.monotonic() >= deadline:
                raise subprocess.TimeoutExpired(str(self.pid), timeout)
            # 在 Python 线程重新取得控制权时交付 Ctrl+C。
            if _wait(self._info.process, 100) not in (WAIT_OBJECT_0, WAIT_TIMEOUT):
                raise ct.WinError(ct.get_last_error())
        return code

    def peak_job_memory(self):
        """读取本次会话进程树自创建以来的峰值提交内存。"""
        limits = _ExtendedLimits()
        _checked(_query_job(self.job, JOB_EXTENDED_LIMITS, ct.byref(limits), ct.sizeof(limits), None))
        return limits.peakJobMemory

    def _active_processes(self):
        accounting = _Accounting()
        _checked(_query_job(self.job, JOB_BASIC_ACCOUNTING, ct.byref(accounting), ct.sizeof(accounting), None))
        return accounting.activeProcesses

    def _member_ids(self):
        capacity = self._active_processes()
        while capacity:
            class ProcessIds(ct.Structure):
                _fields_ = [('assigned', wt.DWORD), ('listed', wt.DWORD), ('ids', ct.c_size_t * capacity)]

            members = ProcessIds()
            if _query_job(self.job, JOB_PROCESS_IDS, ct.byref(members), ct.sizeof(members), None):
                return members.ids[:members.listed]
            error = ct.get_last_error()
            if error != ERROR_MORE_DATA:
                raise ct.WinError(error)
            capacity = max(capacity * 2, members.assigned)
        return ()

    def _terminate_tree(self):
        handles = []
        try:
            for pid in self._member_ids():
                handle = _open_process(SYNCHRONIZE | PROCESS_QUERY_LIMITED_INFORMATION, False, pid)
                if not handle:
                    error = ct.get_last_error()
                    if error == ERROR_INVALID_PARAMETER:
                        continue  # 进程在查询 PID 后退出。
                    raise ct.WinError(error)
                member = wt.BOOL()
                try:
                    _checked(_in_job(handle, self.job, ct.byref(member)))
                    if member.value:
                        handles.append(handle)
                finally:
                    if not member.value:
                        _close(handle)
            _checked(_terminate_job(self.job, 1))
            deadline = time.monotonic() + 10
            for handle in handles:
                state = _wait(handle, max(0, int((deadline - time.monotonic()) * 1000)))
                if state == WAIT_TIMEOUT:
                    raise ProbeError('Windows 探针子进程退出超时')
                if state != WAIT_OBJECT_0:
                    raise ct.WinError(ct.get_last_error())
            while self._active_processes():
                if time.monotonic() >= deadline:
                    raise ProbeError('Windows 探针进程树终止超时')
                time.sleep(.05)
        finally:
            for handle in handles:
                _close(handle)

    def close(self):
        cleanup = Cleanup()
        forced = False
        if self.job:
            with cleanup.step('终止 Windows Job 进程树'):
                if self._active_processes():
                    forced = True
                    self._terminate_tree()
        # 未入 Job 的挂起根进程必须独立处理，即使查询或终止 Job 已失败。
        if self._info.process:
            with cleanup.step(f'回收根进程 PID {self.pid}'):
                if self.poll() is None:
                    forced = True
                    _checked(_terminate_process(self._info.process, 1))
                self.wait(timeout=10)
        if self.stdin is not None:
            with cleanup.step('关闭进程输入'):
                self.stdin.close()
        if self._info.process:
            with cleanup.step('关闭根进程句柄'):
                _checked(_close(self._info.process))
                self._info.process = None
        if self.job:
            with cleanup.step('关闭 Windows Job 句柄'):
                _checked(_close(self.job))
                self.job = None
        self.ownership.update(exitCode=self.returncode, released=not cleanup.errors,
                              terminatedProcessTree=forced, cleanupErrors=cleanup.errors)
        cleanup.raise_if_failed()
        return forced
