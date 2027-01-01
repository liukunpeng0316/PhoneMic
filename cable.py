"""Explicit WinMM output. Never use WAVE_MAPPER or the default speakers."""
import ctypes as c
from collections import deque
import time

UINT, DWORD, WORD, PTR = c.c_uint, c.c_uint32, c.c_uint16, c.c_size_t
HANDLE = c.c_void_p
api = c.WinDLL("winmm")


class Caps(c.Structure):
    _fields_ = [('mid', WORD), ('pid', WORD), ('version', DWORD),
                ('name', c.c_wchar * 32), ('formats', DWORD), ('channels', WORD),
                ('reserved', WORD), ('support', DWORD)]


class Format(c.Structure):
    _pack_ = 1
    _fields_ = [('format', WORD), ('channels', WORD), ('rate', DWORD),
                ('bytes', DWORD), ('align', WORD), ('bits', WORD), ('extra', WORD)]


class Header(c.Structure):
    _fields_ = [('data', HANDLE), ('length', DWORD), ('recorded', DWORD),
                ('user', PTR), ('flags', DWORD), ('loops', DWORD),
                ('next', HANDLE), ('reserved', PTR)]


def check(code):
    if code:
        raise OSError(f'Windows 音频错误 {code}')


def device_name(device):
    caps = Caps()
    check(api.waveOutGetDevCapsW(device, c.byref(caps), c.sizeof(caps)))
    return caps.name


def endpoint(index):
    # DRV_QUERYFUNCTIONINSTANCEID: WinMM IDs can move on hot-plug.
    buf = c.create_unicode_buffer(512)
    check(api.waveOutMessage(HANDLE(index), 0x811, buf, PTR(c.sizeof(buf))))
    return buf.value.casefold()


def resolve(render):
    matches = []
    for i in range(api.waveOutGetNumDevs()):
        try:
            if render and endpoint(i) == render.casefold():
                matches.append((i, device_name(PTR(i))))
        except OSError:
            continue
    if len(matches) != 1:
        raise OSError('未找到唯一的虚拟音频线，未发送声音。请重启后再试。')
    return matches[0]


class Cable:
    def __init__(self, render, rate):
        index, name = resolve(render)
        self.handle = HANDLE()
        self.queue = deque()
        self.rate = rate
        self.max_queue = 6
        self.prime_frames = 3
        fmt = Format(1, 1, rate, rate * 2, 2, 16, 0)
        check(api.waveOutOpen(c.byref(self.handle), UINT(index), c.byref(fmt),
                              PTR(0), PTR(0), DWORD(0)))
        try:
            actual = UINT()
            check(api.waveOutGetID(self.handle, c.byref(actual)))
            if (actual.value != index or endpoint(actual.value) != render.casefold()
                    or device_name(self.handle) != name):
                raise OSError('音频设备已改变，未发送声音。')
            check(api.waveOutPause(self.handle))
            self.priming = True
            self.progress = time.monotonic()
        except OSError:
            self.close()
            raise

    def reclaim(self):
        while self.queue and self.queue[0][0].flags & 1:  # WHDR_DONE
            header, _ = self.queue[0]
            check(api.waveOutUnprepareHeader(self.handle, c.byref(header), c.sizeof(header)))
            self.queue.popleft()
            self.progress = time.monotonic()

    def queued(self):
        self.reclaim()
        return len(self.queue)

    def write(self, pcm):
        self.reclaim()
        if len(self.queue) >= self.max_queue:
            if time.monotonic() - self.progress > 1.5:
                raise OSError('虚拟音频线未响应，已停止接收。')
            return
        buf = c.create_string_buffer(pcm)
        header = Header(c.addressof(buf), len(pcm))
        check(api.waveOutPrepareHeader(self.handle, c.byref(header), c.sizeof(header)))
        self.queue.append((header, buf))  # Hold both until the driver is finished.
        check(api.waveOutWrite(self.handle, c.byref(header), c.sizeof(header)))
        if self.priming and len(self.queue) >= self.prime_frames:
            check(api.waveOutRestart(self.handle))
            self.priming = False

    def close(self):
        if self.handle:
            api.waveOutReset(self.handle)
            for header, _ in self.queue:
                api.waveOutUnprepareHeader(self.handle, c.byref(header), c.sizeof(header))
            api.waveOutClose(self.handle)
            self.handle = None
            self.queue.clear()
