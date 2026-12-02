"""Windows 客户端运行在独立 desktop，窗口与指针不会进入用户桌面。"""
import ctypes
from ctypes import wintypes
import os
from uuid import uuid4

from .autojs import ProbeError


class BackgroundDesktop:
    """拥有后台窗口 desktop；调用方在客户端退出后关闭，不切换输入桌面。"""

    def __init__(self):
        if os.name != 'nt':
            raise ProbeError('--background 当前使用 Windows desktop，需要 Windows')
        self.name = 'UsbProbe_' + uuid4().hex
        self.user32 = ctypes.WinDLL('user32', use_last_error=True)
        self.user32.CreateDesktopW.argtypes = [wintypes.LPCWSTR, wintypes.LPCWSTR,
                                              ctypes.c_void_p, wintypes.DWORD,
                                              wintypes.DWORD, ctypes.c_void_p]
        self.user32.CreateDesktopW.restype = wintypes.HANDLE
        self.user32.CloseDesktop.argtypes = [wintypes.HANDLE]
        self.user32.CloseDesktop.restype = wintypes.BOOL
        self.user32.OpenInputDesktop.argtypes = [wintypes.DWORD, wintypes.BOOL, wintypes.DWORD]
        self.user32.OpenInputDesktop.restype = wintypes.HANDLE
        self.user32.GetUserObjectInformationW.argtypes = [wintypes.HANDLE, ctypes.c_int,
                                                        ctypes.c_void_p, wintypes.DWORD,
                                                        ctypes.POINTER(wintypes.DWORD)]
        self.user32.GetUserObjectInformationW.restype = wintypes.BOOL
        self.input_name = self._input_name()
        # 只申请创建窗口、菜单、读取/写入对象和枚举权，不申请切换 desktop。
        self.handle = self.user32.CreateDesktopW(self.name, None, None, 0, 0x00C7, None)
        if not self.handle:
            raise ctypes.WinError(ctypes.get_last_error())

    def _input_name(self):
        handle = self.user32.OpenInputDesktop(0, False, 0x0001)
        if not handle:
            raise ctypes.WinError(ctypes.get_last_error())
        try:
            name = ctypes.create_unicode_buffer(256)
            needed = wintypes.DWORD()
            if not self.user32.GetUserObjectInformationW(handle, 2, name, ctypes.sizeof(name), ctypes.byref(needed)):
                raise ctypes.WinError(ctypes.get_last_error())
            return name.value
        finally:
            self.user32.CloseDesktop(handle)

    def state(self):
        current = self._input_name()
        return dict(mode='windows-desktop', name=self.name, inputBefore=self.input_name,
                    inputNow=current, isolated=current != self.name)

    def close(self):
        if self.handle:
            if not self.user32.CloseDesktop(self.handle):
                raise ctypes.WinError(ctypes.get_last_error())
            self.handle = None
