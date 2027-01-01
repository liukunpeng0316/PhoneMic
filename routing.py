"""Private pipe to the installed Windows audio guard. No PCM leaves this process."""
from pathlib import Path
import subprocess
import threading
import time

import cable

HOME = Path(__file__).resolve().parent
HELP = {
    'MISSING': '音频线未就绪。新装后请重启电脑，仍未就绪请重开安装向导。',
    'DENIED': '尚未授权自动切换，请通过电脑安装向导阅读并同意。',
    'BUSY': '已有接收端正在使用麦克风，请稍后再试。',
    'CHANGED': '声音设备已改变，已停止接收并保留你的选择。',
    'RECOVER': '原麦克风暂时无法恢复。请接回设备，再重开接收端。',
    'TIMEOUT': '收音超时，已停止。请在手机上重新开始。',
    'FAILED': '无法安全切换麦克风，请接回原设备并重试。',
}


class AudioError(OSError):
    pass


class Guard:
    def __init__(self):
        exe = HOME / 'PhoneMic.exe'
        if not exe.is_file():
            raise AudioError('请先运行新版电脑安装向导，再打开已安装的接收端。')
        self._lock = threading.Lock()
        self.proc = subprocess.Popen([exe, '/audio-guard'], cwd=HOME,
            stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.DEVNULL,
            creationflags=subprocess.CREATE_NO_WINDOW)
        try:
            reply = self.read()
            if not reply.startswith('READY {0.0.0.'):
                raise AudioError(HELP.get(reply, HELP['FAILED']))
            self.render = reply[6:]
        except BaseException:
            self.release()
            raise

    def read(self):
        return self.proc.stdout.readline().decode('ascii', errors='replace').strip()

    def command(self, op):
        with self._lock:
            if not self.proc:
                raise AudioError(HELP['FAILED'])
            try:
                self.proc.stdin.write(op + b'\n')
                self.proc.stdin.flush()
            except BrokenPipeError:
                pass  # A watchdog timeout can already be waiting in the reply pipe.
            reply = self.read()
            if reply != 'OK':
                self._release_locked()
                if not reply and (HOME / 'mic.restore').is_file():
                    # The guard itself died. A fresh guard replays the pending journal.
                    Guard().release()
                raise AudioError(HELP.get(reply, HELP['FAILED']))

    def _release_locked(self):
        p, self.proc = self.proc, None
        if not p:
            return
        try:
            p.stdin.close()
        except BrokenPipeError:
            pass
        p.stdout.close()
        try:
            p.wait(4)
        except subprocess.TimeoutExpired:
            raise AudioError(HELP['RECOVER']) from None

    def release(self):
        with self._lock:
            self._release_locked()

    def close(self):
        with self._lock:
            if not self.proc:
                return
            try:
                try:
                    self.proc.stdin.write(b'STOP\n')
                    self.proc.stdin.flush()
                except BrokenPipeError:
                    pass
                reply = self.read()
                self._release_locked()
                if reply != 'OK':
                    raise AudioError(HELP.get(reply, HELP['FAILED']))
            finally:
                if self.proc:
                    self._release_locked()


def probe():
    # Also retries a pending restore from an interrupted session, before listening.
    guard = Guard()
    try:
        cable.resolve(guard.render)
    finally:
        guard.close()


class Output:
    """Streams PCM to VB-CABLE while running Guard PING off the audio thread."""

    def __init__(self, rate, on_live, cancelled):
        self.guard = Guard()
        self.on_live = on_live
        self.cancelled = cancelled
        self.started = False
        self._stop = threading.Event()
        self._ping_thread = None
        self._error = None
        try:
            self.sink = cable.Cable(self.guard.render, rate)
            if rate >= 48000 and hasattr(self.sink, 'max_queue'):
                self.sink.max_queue = 10
                self.sink.prime_frames = 2
        except BaseException:
            self.guard.close()
            raise

    def _ping_loop(self):
        while not self._stop.wait(0.55):
            if self.cancelled():
                break
            try:
                self.guard.command(b'PING')
            except BaseException as exc:
                self._error = exc
                break

    def write(self, pcm):
        if self.cancelled():
            raise EOFError
        if self._error is not None:
            raise self._error
        self.sink.write(pcm)
        if not self.started:
            if self.cancelled():
                raise EOFError
            self.guard.command(b'START')
            self.started = True
            self.on_live()
            self._ping_thread = threading.Thread(
                target=self._ping_loop, name='PhoneMic-guard-ping', daemon=True
            )
            self._ping_thread.start()

    def close(self):
        self._stop.set()
        thread = self._ping_thread
        if thread is not None and thread.is_alive():
            thread.join(2.0)
        try:
            self.sink.close()
        finally:
            self.guard.close()
