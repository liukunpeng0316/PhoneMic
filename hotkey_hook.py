"""Windows WH_KEYBOARD_LL physical hotkey watcher with strict anti-loopback filtering.

Active whenever connected via PM03 with a configured voice shortcut.
Never blocks or swallows user keys (always forwards via CallNextHookEx).
"""
import ctypes as c
from ctypes import wintypes as w
import threading
import time

from shortcut import INJECTED_TAG, parse

WH_KEYBOARD_LL = 13
WM_KEYDOWN = 0x0100
WM_KEYUP = 0x0101
WM_SYSKEYDOWN = 0x0104
WM_SYSKEYUP = 0x0105
WM_QUIT = 0x0012
LLKHF_LOWER_IL_INJECTED = 0x02
LLKHF_INJECTED = 0x10
INJECTED_MASK = LLKHF_INJECTED | LLKHF_LOWER_IL_INJECTED

# Generic modifiers -> acceptable physical VK codes
MOD_VKS = {
    0x11: {0x11, 0xA2, 0xA3},  # Ctrl
    0x12: {0x12, 0xA4, 0xA5},  # Alt
    0x10: {0x10, 0xA0, 0xA1},  # Shift
    0x5B: {0x5B, 0x5C},        # Win
}
ALL_MOD_VKS = {0x10, 0x11, 0x12, 0x5B, 0x5C, 0xA0, 0xA1, 0xA2, 0xA3, 0xA4, 0xA5}


class KBDLLHOOKSTRUCT(c.Structure):
    _fields_ = [
        ('vkCode', w.DWORD),
        ('scanCode', w.DWORD),
        ('flags', w.DWORD),
        ('time', w.DWORD),
        ('dwExtraInfo', c.c_size_t),
    ]


class MSG(c.Structure):
    _fields_ = [
        ('hwnd', c.c_void_p),
        ('message', c.c_uint),
        ('wParam', c.c_size_t),
        ('lParam', c.c_ssize_t),
        ('time', w.DWORD),
        ('pt', w.POINT),
    ]


HOOKPROC = c.WINFUNCTYPE(c.c_ssize_t, c.c_int, c.c_size_t, c.c_ssize_t)


class HotkeyMatcher:
    """Pure state machine for matching a physical voice hotkey with 4-layer anti-loopback."""

    def __init__(self, shortcut_text='', is_suppressed=None, debounce=0.50):
        self.is_suppressed = is_suppressed or (lambda now: False)
        self.debounce = debounce
        self._lock = threading.Lock()
        self.text = ''
        self.mods = ()
        self.main = None
        self.enabled = False
        self.down_vks = set()
        self.armed = True
        self.last_fire = float('-inf')
        if shortcut_text:
            self.configure(shortcut_text)

    def configure(self, shortcut_text):
        with self._lock:
            self.down_vks.clear()
            self.armed = True
            if not shortcut_text:
                self.text = ''
                self.mods = ()
                self.main = None
                return
            chord = parse(shortcut_text)
            self.text = shortcut_text
            self.mods = chord[:-1]
            self.main = chord[-1]

    def set_enabled(self, enabled):
        with self._lock:
            self.enabled = bool(enabled)
            if not self.enabled:
                self.down_vks.clear()
                self.armed = True

    def on_event(self, vk, is_up, flags=0, extra=0, now=None):
        """Return True iff a genuine physical user press of the configured shortcut occurred."""
        now = time.monotonic() if now is None else now
        # Layer 1 & 2: Hard-reject injected / synthetic events (SendInput sets LLKHF_INJECTED)
        if (flags & INJECTED_MASK) != 0 or extra == INJECTED_TAG:
            return False

        with self._lock:
            if is_up:
                self.down_vks.discard(vk)
                if self.main is not None and vk == self.main:
                    self.armed = True
                return False

            # Layer 3: Reject events during/right after local SendInput suppression window
            if self.is_suppressed(now):
                return False

            was_down = vk in self.down_vks
            self.down_vks.add(vk)

            # Layer 4: Must be enabled, configured, non-repeat, and armed
            if not self.enabled or self.main is None or was_down or not self.armed:
                return False
            if vk != self.main:
                return False

            # Check required modifiers are currently held
            allowed_mods = set()
            for mod in self.mods:
                group = MOD_VKS[mod]
                if not (self.down_vks & group):
                    return False
                allowed_mods |= group

            # Reject unexpected extra modifiers (e.g. pressing Ctrl+F8 shouldn't trigger F8)
            extra_mods = (self.down_vks & ALL_MOD_VKS) - allowed_mods - {self.main}
            if extra_mods:
                return False

            if now - self.last_fire < self.debounce:
                return False

            self.armed = False
            self.last_fire = now
            return True


class GlobalHotkeyListener:
    """Installs WH_KEYBOARD_LL on a private thread while connected with a configured shortcut."""

    def __init__(self, on_trigger, is_suppressed):
        self.on_trigger = on_trigger
        self.matcher = HotkeyMatcher(is_suppressed=is_suppressed)
        self._lock = threading.Lock()
        self._thread = None
        self._thread_id = 0
        self._ready = threading.Event()
        self._user = c.WinDLL('user32', use_last_error=True)
        self._kernel = c.WinDLL('kernel32', use_last_error=True)
        self._user.SetWindowsHookExW.argtypes = [c.c_int, HOOKPROC, c.c_void_p, w.DWORD]
        self._user.SetWindowsHookExW.restype = c.c_void_p
        self._user.CallNextHookEx.argtypes = [c.c_void_p, c.c_int, c.c_size_t, c.c_ssize_t]
        self._user.CallNextHookEx.restype = c.c_ssize_t
        self._user.UnhookWindowsHookEx.argtypes = [c.c_void_p]
        self._user.UnhookWindowsHookEx.restype = w.BOOL
        self._user.GetMessageW.argtypes = [c.POINTER(MSG), c.c_void_p, c.c_uint, c.c_uint]
        self._user.GetMessageW.restype = w.BOOL
        self._user.PostThreadMessageW.argtypes = [w.DWORD, c.c_uint, c.c_size_t, c.c_ssize_t]
        self._user.PostThreadMessageW.restype = w.BOOL
        self._kernel.GetCurrentThreadId.restype = w.DWORD
        self._proc = None

    def sync(self, active, shortcut_text):
        """Enable or disable the global hook cleanly based on current connection & mode."""
        with self._lock:
            try:
                self.matcher.configure(shortcut_text if active else '')
            except ValueError:
                active = False
            self.matcher.set_enabled(active and bool(shortcut_text))
            want_thread = bool(active and shortcut_text)
            if want_thread and self._thread is None:
                self._ready.clear()
                self._thread = threading.Thread(
                    target=self._run, name='PhoneMic-hotkey', daemon=True
                )
                self._thread.start()
                self._ready.wait(1.0)
            elif not want_thread and self._thread is not None:
                self._stop_locked()

    def _stop_locked(self):
        tid = self._thread_id
        thread = self._thread
        self._thread = None
        self._thread_id = 0
        if tid:
            self._user.PostThreadMessageW(tid, WM_QUIT, 0, 0)
        if thread is not None and thread.is_alive() and thread is not threading.current_thread():
            thread.join(1.5)

    def _run(self):
        self._thread_id = self._kernel.GetCurrentThreadId()
        hook = None

        def callback(code, wparam, lparam):
            if code == 0 and lparam:
                info = c.cast(lparam, c.POINTER(KBDLLHOOKSTRUCT)).contents
                if wparam in (WM_KEYDOWN, WM_SYSKEYDOWN, WM_KEYUP, WM_SYSKEYUP):
                    is_up = wparam in (WM_KEYUP, WM_SYSKEYUP)
                    if self.matcher.on_event(
                        int(info.vkCode), is_up, int(info.flags), int(info.dwExtraInfo)
                    ):
                        # Dispatch off the hook callback so we never stall OS input queue
                        threading.Thread(
                            target=self.on_trigger, name='PhoneMic-hotkey-fire', daemon=True
                        ).start()
            return self._user.CallNextHookEx(hook, code, wparam, lparam)

        self._proc = HOOKPROC(callback)
        hook = self._user.SetWindowsHookExW(WH_KEYBOARD_LL, self._proc, None, 0)
        self._ready.set()
        if not hook:
            return
        try:
            msg = MSG()
            while self._user.GetMessageW(c.byref(msg), None, 0, 0) > 0:
                pass
        finally:
            self._user.UnhookWindowsHookEx(hook)

    def close(self):
        with self._lock:
            self.matcher.set_enabled(False)
            self._stop_locked()
