"""One explicitly configured, local-only voice shortcut with loopback suppression."""
import ctypes as c
from pathlib import Path
import threading
import time

MODS = {'Ctrl': 0x11, 'Alt': 0x12, 'Shift': 0x10, 'Win': 0x5B}
SINGLE = {'左 Ctrl': 0xA2, '右 Ctrl': 0xA3, '左 Alt': 0xA4, '右 Alt': 0xA5,
          '左 Shift': 0xA0, '右 Shift': 0xA1}
FUNCTION = {'F'+str(i+1): 0x70+i for i in range(24)}
KEYS = {**SINGLE, **FUNCTION, '空格': 32,
        **{ch: ord(ch) for ch in 'ABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789'}}
EXTENDED = {0x5B, 0xA3, 0xA5}
INJECTED_TAG = 0x504D4943  # 'PMIC' marker for SendInput anti-loopback
HOME = Path(__file__).resolve().parent


def parse(text):
    parts = text.split('+')
    mods, main = parts[:-1], parts[-1]
    if main not in KEYS or len(set(mods)) != len(mods) or any(m not in MODS for m in mods):
        raise ValueError('请选择一个有效快捷键。')
    if main in SINGLE and mods:
        raise ValueError('选左右控制键时，请取消上面的组合键。')
    if main not in SINGLE and main not in FUNCTION and not set(mods) & {'Ctrl','Alt','Win'}:
        raise ValueError('字母、数字或空格需搭配 Ctrl、Alt 或 Win。')
    return tuple(MODS[m] for m in MODS if m in mods) + (KEYS[main],)


class KeyboardInput(c.Structure):
    _fields_ = [('vk', c.c_ushort), ('scan', c.c_ushort), ('flags', c.c_uint),
                ('time', c.c_uint), ('extra', c.c_size_t)]


class Payload(c.Union):
    _fields_ = [('key', KeyboardInput), ('mouse', c.c_byte * (32 if c.sizeof(c.c_void_p)==8 else 24))]


class Input(c.Structure):
    _fields_ = [('type', c.c_uint), ('payload', Payload)]


class Keyboard:
    def __init__(self):
        self.api = c.WinDLL('user32', use_last_error=True)
        self.api.SendInput.argtypes = [c.c_uint, c.POINTER(Input), c.c_int]
        self.api.SendInput.restype = c.c_uint
        self.api.GetAsyncKeyState.restype = c.c_short

    def down(self, vk):
        return bool(self.api.GetAsyncKeyState(vk) & 0x8000)

    def submit(self, events):
        batch = (Input * len(events))()
        for item, (vk, up) in zip(batch, events):
            item.type = 1  # INPUT_KEYBOARD
            item.payload.key = KeyboardInput(vk, self.api.MapVirtualKeyW(vk, 0) & 255,
                                             int(vk in EXTENDED) | (2 if up else 0), 0, INJECTED_TAG)
        return self.api.SendInput(len(batch), batch, c.sizeof(Input))


def tap(device, chord):
    if any(device.down(k) for k in set(chord) | {16,17,18,91,92}):
        return b'B'
    events = [(key, False) for key in chord] + [(key, True) for key in reversed(chord)]
    sent = device.submit(events)
    if sent == len(events):
        return b'K'
    # Never replay a key-down. Release only our accepted, still unmatched presses.
    pending = min(sent, len(events) - sent)
    for vk in reversed(chord[:pending]):
        for _ in range(3):
            try:
                if device.submit([(vk, True)]) == 1:
                    break
            except OSError:
                continue
    return b'E'


class Shortcut:
    def __init__(self, path=None, keyboard=None):
        self.path = path or HOME/'voice-shortcut.txt'
        self.lock = threading.Lock()
        self.keyboard = keyboard or Keyboard()
        self.last = float('-inf')
        self.suppress_until = float('-inf')
        self.editing = False
        self.text = ''
        try:
            value = self.path.read_text('utf8').strip()
            parse(value)
            self.text = value
        except (OSError, ValueError):
            pass

    def is_suppressed(self, now=None):
        now = time.monotonic() if now is None else now
        return now < self.suppress_until

    def save(self, value):
        if value:
            parse(value)
        with self.lock:
            tmp = self.path.with_suffix('.tmp')
            tmp.write_text(value, 'utf8')
            tmp.replace(self.path)
            self.text = value

    def trigger(self):
        with self.lock:
            if not self.text:
                return b'N'
            now = time.monotonic()
            if self.editing or now - self.last < .55:
                return b'B'
            self.last = now
            self.suppress_until = max(self.suppress_until, now + 0.60)
            try:
                return tap(self.keyboard, parse(self.text))
            except (ValueError, OSError, c.ArgumentError):
                return b'E'
            finally:
                self.suppress_until = max(self.suppress_until, time.monotonic() + 0.45)
