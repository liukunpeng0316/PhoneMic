"""Adaptive jitter buffer and smooth 20 ms playback pacer for 48 kHz Opus / PCM."""
from array import array
from collections import deque
import math
import threading
import time


def _clamp16(value):
    if value > 32767:
        return 32767
    if value < -32768:
        return -32768
    return int(value)


def _fade_in(pcm_bytes, samples):
    buf = array('h', pcm_bytes)
    n = min(samples, len(buf))
    for i in range(n):
        gain = 0.5 - 0.5 * math.cos(math.pi * i / n)
        buf[i] = _clamp16(buf[i] * gain)
    return buf.tobytes()


def _fade_out(pcm_bytes, samples):
    buf = array('h', pcm_bytes)
    total = len(buf)
    n = min(samples, total)
    start = total - n
    for i in range(n):
        gain = 0.5 + 0.5 * math.cos(math.pi * (i + 1) / n)
        buf[start + i] = _clamp16(buf[start + i] * gain)
    return buf.tobytes()


def _splice_frames(first_bytes, second_bytes, overlap_samples):
    """Merge two 20 ms frames into one 20 ms frame with a smooth crossfade (clock-drift trim)."""
    a = array('h', first_bytes)
    b = array('h', second_bytes)
    total = len(a)
    ov = min(overlap_samples, total // 2)
    half = total // 2
    out = array('h', [0] * total)
    cut = half - ov // 2
    for i in range(cut):
        out[i] = a[i]
    for i in range(ov):
        w = 0.5 - 0.5 * math.cos(math.pi * (i + 0.5) / ov)
        sa = a[cut + i]
        sb = b[total - (total - cut) + i]
        out[cut + i] = _clamp16(sa * (1.0 - w) + sb * w)
    tail_start = cut + ov
    for i in range(tail_start, total):
        out[i] = b[i]
    return out.tobytes()


class AdaptiveJitterBuffer:
    """Smooths Bluetooth burst arrival, handles clock drift, VAD silence and Opus PLC."""

    def __init__(self, rate=48000, frame_ms=20, min_target=2, max_target=6, max_depth=12):
        self.rate = rate
        self.frame_samples = rate * frame_ms // 1000
        self.frame_bytes = self.frame_samples * 2
        self.fade_samples = max(32, rate * 5 // 1000)  # 5 ms micro-ramp
        self.min_target = min_target
        self.max_target = max_target
        self.max_depth = max_depth
        self.silence_frame = bytes(self.frame_bytes)
        self._lock = threading.Lock()
        self._queue = deque()
        self._jitter_s = 0.008
        self._last_arrival = None
        self.target_frames = min_target
        self._priming = True
        self._in_silence = False
        self._was_silent = True
        self._plc_streak = 0
        self._last_tail = 0
        # Telemetry counters for diagnostics & automated tests
        self.pushed = 0
        self.popped = 0
        self.plc_frames = 0
        self.trimmed = 0
        self.silence_frames = 0

    def queued(self):
        with self._lock:
            return len(self._queue)

    def push(self, pcm_bytes, now=None):
        if len(pcm_bytes) != self.frame_bytes:
            raise ValueError(f'期望 {self.frame_bytes} 字节帧，实际 {len(pcm_bytes)}')
        now = time.monotonic() if now is None else now
        with self._lock:
            if self._last_arrival is not None and not self._in_silence:
                dt = now - self._last_arrival
                if 0.0 <= dt < 0.25:
                    err = abs(dt - 0.020)
                    # Fast attack, gentle decay on jitter estimate
                    alpha = 0.25 if err > self._jitter_s else 0.04
                    self._jitter_s += alpha * (err - self._jitter_s)
                    needed = self.min_target + int(self._jitter_s / 0.012)
                    self.target_frames = max(self.min_target, min(self.max_target, needed))
            self._last_arrival = now
            self._in_silence = False
            self._queue.append(pcm_bytes)
            self.pushed += 1
            # Smooth overlap-add trim instead of hard-dropping frames on clock drift / burst
            ceiling = min(self.max_depth, max(self.target_frames + 4, 7))
            while len(self._queue) > ceiling:
                f1 = self._queue.popleft()
                f2 = self._queue.popleft()
                self._queue.appendleft(_splice_frames(f1, f2, self.fade_samples))
                self.trimmed += 1

    def mark_silence(self, standby=False):
        with self._lock:
            self._in_silence = True
            self._last_arrival = None
            if standby:
                # Immediately drop any stale frames when mic is explicitly closed
                self._queue.clear()
                self._priming = True

    def pop(self, plc_fn=None):
        with self._lock:
            if self._priming:
                if self._in_silence or len(self._queue) < self.target_frames:
                    self.silence_frames += 1
                    self._was_silent = True
                    return self.silence_frame
                self._priming = False

            if self._queue:
                frame = self._queue.popleft()
                self.popped += 1
                self._plc_streak = 0
                if self._was_silent:
                    frame = _fade_in(frame, self.fade_samples)
                    self._was_silent = False
                # If entering silence and this is the very last queued frame, ramp its tail cleanly
                if self._in_silence and not self._queue:
                    frame = _fade_out(frame, self.fade_samples)
                    self._was_silent = True
                    self._priming = True
                return frame

            # Queue is empty
            if self._in_silence:
                self._priming = True
                self._was_silent = True
                self.silence_frames += 1
                return self.silence_frame

            # Transient underrun during active speech -> Opus PLC up to 3 frames, then fade cleanly
            if plc_fn is not None and self._plc_streak < 3:
                self._plc_streak += 1
                self.plc_frames += 1
                frame = plc_fn()
                if len(frame) != self.frame_bytes:
                    frame = self.silence_frame
                elif self._plc_streak == 3:
                    frame = _fade_out(frame, self.fade_samples * 2)
                    self._was_silent = True
                    self._priming = True
                else:
                    self._was_silent = False
                return frame

            self._was_silent = True
            self._priming = True
            self.silence_frames += 1
            return self.silence_frame


class PacedSink:
    """Drives a blocking WinMM sink on a steady 20 ms clock from an AdaptiveJitterBuffer."""

    def __init__(self, sink, rate=48000, plc_fn=None):
        self.sink = sink
        self.plc_fn = plc_fn
        self.buffer = AdaptiveJitterBuffer(rate=rate, min_target=2, max_target=6, max_depth=12)
        self._stop = threading.Event()
        self._started = False
        self._error = None
        self._lock = threading.Lock()
        self._thread = None

    def start(self):
        with self._lock:
            if self._started or self._stop.is_set():
                return
            self._started = True
            # Write one initial silence frame synchronously so Guard START & on_live() fire immediately
            self.sink.write(self.buffer.silence_frame)
            self._thread = threading.Thread(target=self._loop, name='PhoneMic-pacer', daemon=True)
            self._thread.start()

    def push(self, pcm_bytes):
        self.check_error()
        self.buffer.push(pcm_bytes)
        if not self._started:
            self.start()

    def silence(self, standby=False):
        self.check_error()
        self.buffer.mark_silence(standby=standby)
        if not self._started:
            self.start()

    def check_error(self):
        err = self._error
        if err is not None:
            raise err

    def _loop(self):
        interval = 0.020
        next_tick = time.monotonic() + interval
        while not self._stop.is_set():
            now = time.monotonic()
            wait = next_tick - now
            if wait > 0:
                if self._stop.wait(wait):
                    break
            elif wait < -0.100:
                next_tick = now
            next_tick += interval
            frame = self.buffer.pop(self.plc_fn)
            try:
                self.sink.write(frame)
            except BaseException as exc:
                self._error = exc
                break

    def close(self):
        self._stop.set()
        thread = self._thread
        if thread is not None and thread.is_alive():
            thread.join(1.5)
            if thread.is_alive():
                raise OSError('音频输出未能及时停止')
        self.sink.close()
