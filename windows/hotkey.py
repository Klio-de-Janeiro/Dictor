"""Windows system shortcut with a message loop separate from Tk."""

import ctypes
from ctypes import wintypes
from threading import Event, Thread


SHORTCUT = "Ctrl + Shift + F9"
MOD_CONTROL = 0x0002
MOD_SHIFT = 0x0004
MOD_NOREPEAT = 0x4000
VK_F9 = 0x78
WM_HOTKEY = 0x0312
WM_QUIT = 0x0012
WM_USER = 0x0400
HOTKEY_ID = 1


class RecordingHotkey:
    def __init__(self, notify, availability):
        self.user32 = ctypes.WinDLL("user32")
        self.user32.PostThreadMessageW.argtypes = (
            wintypes.DWORD, wintypes.UINT, wintypes.WPARAM, wintypes.LPARAM,
        )
        self.user32.PostThreadMessageW.restype = wintypes.BOOL
        self.thread_id = None
        self.closed = Event()
        self.thread = Thread(target=self.listen, args=(notify, availability), daemon=True)
        self.thread.start()

    def listen(self, notify, availability):
        message = wintypes.MSG()
        user32 = self.user32
        user32.PeekMessageW(ctypes.byref(message), None, WM_USER, WM_USER, 0)
        self.thread_id = ctypes.windll.kernel32.GetCurrentThreadId()
        if self.closed.is_set():
            return
        modifiers = MOD_CONTROL | MOD_SHIFT | MOD_NOREPEAT
        registered = bool(user32.RegisterHotKey(None, HOTKEY_ID, modifiers, VK_F9))
        availability(registered)
        if not registered:
            return
        try:
            while not self.closed.is_set() and user32.GetMessageW(ctypes.byref(message), None, 0, 0) > 0:
                if message.message == WM_HOTKEY and message.wParam == HOTKEY_ID:
                    notify()
        finally:
            user32.UnregisterHotKey(None, HOTKEY_ID)

    def close(self):
        self.closed.set()
        if self.thread_id is not None and self.thread.is_alive():
            self.user32.PostThreadMessageW(self.thread_id, WM_QUIT, 0, 0)
        self.thread.join(timeout=1)
