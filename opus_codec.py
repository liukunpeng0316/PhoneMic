"""Offline libopus ctypes wrapper for 48 kHz mono 20 ms frames and native Opus PLC."""
import ctypes as c
from pathlib import Path
import threading

OPUS_RATE = 48000
OPUS_CHANNELS = 1
OPUS_FRAME_SAMPLES = 960  # 20 ms @ 48 kHz
OPUS_FRAME_BYTES = OPUS_FRAME_SAMPLES * 2
OPUS_APPLICATION_AUDIO = 2049
OPUS_SET_BITRATE_REQUEST = 4002
OPUS_SET_COMPLEXITY_REQUEST = 4010
OPUS_SET_SIGNAL_REQUEST = 4024
OPUS_SIGNAL_VOICE = 3001
OPUS_DEFAULT_BITRATE = 96000

_lock = threading.Lock()
_lib = None
_checked = False


def _candidate_paths():
    here = Path(__file__).resolve().parent
    return (
        here / 'opus.dll',
        here / 'runtime' / 'opus.dll',
        here / '.tools' / 'opus.dll',
    )


def _load():
    global _lib, _checked
    if _checked:
        return _lib
    with _lock:
        if _checked:
            return _lib
        for path in _candidate_paths():
            if not path.is_file():
                continue
            try:
                lib = c.CDLL(str(path))
                lib.opus_decoder_create.argtypes = [c.c_int32, c.c_int, c.POINTER(c.c_int)]
                lib.opus_decoder_create.restype = c.c_void_p
                lib.opus_decode.argtypes = [
                    c.c_void_p, c.c_char_p, c.c_int32, c.POINTER(c.c_int16), c.c_int, c.c_int
                ]
                lib.opus_decode.restype = c.c_int
                lib.opus_decoder_destroy.argtypes = [c.c_void_p]
                lib.opus_decoder_destroy.restype = None

                lib.opus_encoder_create.argtypes = [c.c_int32, c.c_int, c.c_int, c.POINTER(c.c_int)]
                lib.opus_encoder_create.restype = c.c_void_p
                lib.opus_encode.argtypes = [
                    c.c_void_p, c.POINTER(c.c_int16), c.c_int, c.c_char_p, c.c_int32
                ]
                lib.opus_encode.restype = c.c_int32
                lib.opus_encoder_ctl.argtypes = [c.c_void_p, c.c_int, c.c_int32]
                lib.opus_encoder_ctl.restype = c.c_int
                lib.opus_encoder_destroy.argtypes = [c.c_void_p]
                lib.opus_encoder_destroy.restype = None

                # Smoke test create/destroy once
                err = c.c_int(0)
                test = lib.opus_decoder_create(OPUS_RATE, OPUS_CHANNELS, c.byref(err))
                if test and err.value == 0:
                    lib.opus_decoder_destroy(test)
                    _lib = lib
                    break
            except OSError:
                continue
        _checked = True
        return _lib


def available():
    return _load() is not None


class OpusDecoder:
    def __init__(self, rate=OPUS_RATE, channels=OPUS_CHANNELS):
        lib = _load()
        if lib is None:
            raise OSError('Opus 解码库不可用')
        self._lib = lib
        self.rate = rate
        self.channels = channels
        self.frame_samples = rate // 50  # 20 ms
        err = c.c_int(0)
        handle = lib.opus_decoder_create(rate, channels, c.byref(err))
        if not handle or err.value != 0:
            raise OSError(f'Opus 解码器初始化失败 ({err.value})')
        self._handle = handle
        self._pcm = (c.c_int16 * (self.frame_samples * channels))()
        self._lock = threading.Lock()

    def decode(self, payload):
        if not payload:
            return self.plc()
        with self._lock:
            if not self._handle:
                raise OSError('Opus 解码器已关闭')
            n = self._lib.opus_decode(
                self._handle, bytes(payload), len(payload),
                self._pcm, self.frame_samples, 0
            )
            if n <= 0:
                raise OSError(f'Opus 解码失败 ({n})')
            return memoryview(self._pcm)[:n * self.channels].tobytes()

    def plc(self):
        """Generate a 20 ms Packet Loss Concealment frame using native libopus PLC."""
        with self._lock:
            if not self._handle:
                return bytes(self.frame_samples * self.channels * 2)
            n = self._lib.opus_decode(
                self._handle, None, 0, self._pcm, self.frame_samples, 0
            )
            if n <= 0:
                return bytes(self.frame_samples * self.channels * 2)
            return memoryview(self._pcm)[:n * self.channels].tobytes()

    def close(self):
        with self._lock:
            h, self._handle = self._handle, None
            if h:
                self._lib.opus_decoder_destroy(h)


class OpusEncoder:
    def __init__(self, rate=OPUS_RATE, channels=OPUS_CHANNELS, bitrate=OPUS_DEFAULT_BITRATE, complexity=5):
        lib = _load()
        if lib is None:
            raise OSError('Opus 编码库不可用')
        self._lib = lib
        self.rate = rate
        self.channels = channels
        self.frame_samples = rate // 50
        err = c.c_int(0)
        handle = lib.opus_encoder_create(rate, channels, OPUS_APPLICATION_AUDIO, c.byref(err))
        if not handle or err.value != 0:
            raise OSError(f'Opus 编码器初始化失败 ({err.value})')
        self._handle = handle
        lib.opus_encoder_ctl(handle, OPUS_SET_BITRATE_REQUEST, c.c_int32(bitrate))
        lib.opus_encoder_ctl(handle, OPUS_SET_COMPLEXITY_REQUEST, c.c_int32(complexity))
        lib.opus_encoder_ctl(handle, OPUS_SET_SIGNAL_REQUEST, c.c_int32(OPUS_SIGNAL_VOICE))
        self._out = c.create_string_buffer(1276)

    def encode(self, pcm_bytes):
        expected = self.frame_samples * self.channels * 2
        if len(pcm_bytes) != expected:
            raise ValueError(f'PCM 帧长度应为 {expected}，实际 {len(pcm_bytes)}')
        pcm_arr = (c.c_int16 * (self.frame_samples * self.channels)).from_buffer_copy(pcm_bytes)
        n = self._lib.opus_encode(self._handle, pcm_arr, self.frame_samples, self._out, len(self._out))
        if n <= 0:
            raise OSError(f'Opus 编码失败 ({n})')
        return self._out.raw[:n]

    def close(self):
        h, self._handle = self._handle, None
        if h:
            self._lib.opus_encoder_destroy(h)
