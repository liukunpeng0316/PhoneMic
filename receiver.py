"""Single authenticated RFCOMM stream (PM03 48kHz Opus + PM02/PM01 16kHz PCM fallback)."""
from array import array
from contextlib import closing
import math
import os
from pathlib import Path
import re
import select
import socket
import threading
import time

import bt
import jitter
import opus_codec
import routing
from hotkey_hook import GlobalHotkeyListener
from shortcut import Shortcut

RATE = 16000
FRAME = 640  # 20 ms of signed little-endian mono 16 kHz PCM (PM01/PM02)
OPUS_RATE = opus_codec.OPUS_RATE  # 48000 Hz
OPUS_FRAME = opus_codec.OPUS_FRAME_BYTES  # 1920 bytes (960 samples, 20 ms)
HELLO = b'PM01'
VOICE = b'PM02'
OPUS_V3 = b'PM03'


def receive(sock, size):
    buf = bytearray()
    while len(buf) < size:
        part = sock.recv(size - len(buf))
        if not part:
            raise EOFError
        buf.extend(part)
    return buf


def _open_sink(output, rate, v3):
    if v3:
        try:
            return output(rate)
        except TypeError:
            return output()
    return output()


def stream(sock, approve, output, meter, voice=None, configured=None,
           opus_ok=None, on_mode=None, on_mic_state=None, hooks=None, paced=None):
    sock.settimeout(5)
    hello = receive(sock, 4)
    if hello not in (HELLO, VOICE, OPUS_V3):
        return

    v3 = False
    controls = False
    if hello == OPUS_V3:
        can_opus = opus_codec.available() if opus_ok is None else bool(opus_ok())
        controls = True
        if can_opus:
            v3 = True
            sock.sendall(b'3')
        else:
            # Graceful fallback to PM02 16 kHz PCM on the same connection
            sock.sendall(b'2')
    elif hello == VOICE:
        controls = True
        # Before any approval prompt. Old receivers close an unknown hello.
        sock.sendall(b'2')

    if not approve():
        return

    send_lock = threading.Lock()

    def send(data):
        with send_lock:
            sock.sendall(data)

    decoder = opus_codec.OpusDecoder(OPUS_RATE, 1) if v3 else None
    raw_sink = _open_sink(output, OPUS_RATE if v3 else RATE, v3)
    use_pacing = (hasattr(raw_sink, 'guard') if paced is None else bool(paced)) and v3
    sink = jitter.PacedSink(raw_sink, rate=OPUS_RATE, plc_fn=decoder.plc) if use_pacing else raw_sink

    if hooks is not None and v3:
        hooks['send_wake'] = lambda: send(b'W')
        hooks['send_sleep'] = lambda: send(b'Z')
        hooks['protocol'] = 'PM03'
    elif hooks is not None:
        hooks['protocol'] = 'PM02' if controls else 'PM01'

    try:
        with closing(sink):
            session = os.urandom(8) if controls else b''
            send(b'Y' + session)
            sock.settimeout(4.5 if v3 else 4)
            count = 0
            last_frame = last_alive = last_tap = float('-inf')
            sequence = 0
            shortcut_mode = None
            capture_mode = 'always'

            def sync_shortcut_state():
                nonlocal shortcut_mode
                if controls:
                    state = b'R' if configured and configured() else b'N'
                    if shortcut_mode != state:
                        send(state)
                        shortcut_mode = state

            while True:
                if v3:
                    kind = receive(sock, 1)
                    now = time.monotonic()
                    if kind == b'O':
                        plen = int.from_bytes(receive(sock, 2), 'big')
                        if not 1 <= plen <= 1276:
                            raise OSError('手机音频包长度异常，请重新连接。')
                        payload = bytes(receive(sock, plen))
                        pcm = decoder.decode(payload)
                        if use_pacing:
                            sink.push(pcm)
                        else:
                            sink.write(pcm)
                        last_frame = last_alive = now
                        samples = array('h', pcm)
                        rms = math.sqrt(sum(v * v for v in samples) / len(samples))
                        count += 1
                        meter(count, min(1.0, rms / 9000))
                        sync_shortcut_state()
                        if count % 2 == 0:
                            send(b'.')
                        continue
                    if kind == b'S':
                        reason = receive(sock, 1)[0]
                        last_alive = now
                        if use_pacing:
                            sink.silence(standby=(reason == 1))
                        meter(count, 0.0)
                        if reason == 1 and on_mic_state:
                            on_mic_state('standby')
                        sync_shortcut_state()
                        send(b'k')
                        continue
                    if kind == b'M':
                        mode_byte = receive(sock, 1)[0]
                        if mode_byte not in (0, 1):
                            raise OSError('手机收音模式数据异常，请重新连接。')
                        last_alive = now
                        capture_mode = 'ondemand' if mode_byte == 1 else 'always'
                        if on_mode:
                            on_mode(capture_mode)
                        send(b'm' + bytes([mode_byte]))
                        sync_shortcut_state()
                        continue
                    if kind == b'C':
                        mic_byte = receive(sock, 1)[0]
                        if mic_byte not in (0, 1, 2):
                            raise OSError('手机开麦状态数据异常，请重新连接。')
                        last_alive = now
                        state_name = {0: 'standby', 1: 'active', 2: 'blocked'}[mic_byte]
                        if state_name != 'active':
                            meter(count, 0.0)
                            if use_pacing:
                                sink.silence(standby=True)
                        if on_mic_state:
                            on_mic_state(state_name)
                        send(b'k')
                        sync_shortcut_state()
                        continue
                    if kind == b'V':
                        request = receive(sock, 12)
                        number = int.from_bytes(request[8:], 'big')
                        result = b'B'
                        if request[:8] == session and number == sequence + 1:
                            sequence = number
                            fresh = (now - last_alive < 2.2) and (count > 0 or capture_mode == 'ondemand')
                            if voice and fresh and now - last_tap >= .55:
                                last_tap = now
                                result = voice()
                        send(b'!' + result)
                        if now - last_alive >= 4.5:
                            raise TimeoutError
                        continue
                    raise OSError('手机数据格式不正确，请重新连接。')

                # PM02 / PM01 legacy 16 kHz PCM path
                if controls:
                    kind = receive(sock, 1)
                    if kind == b'V':
                        request = receive(sock, 12)
                        number = int.from_bytes(request[8:], 'big')
                        now = time.monotonic()
                        result = b'B'
                        if request[:8] == session and number == sequence + 1:
                            sequence = number
                            if voice and count and now - last_frame < .65 and now - last_tap >= .55:
                                last_tap = now
                                result = voice()
                        send(b'!' + result)
                        if now - last_frame >= 4:
                            raise TimeoutError
                        continue
                    if kind != b'A':
                        raise OSError('手机数据格式不正确，请重新连接。')
                block = bytes(receive(sock, FRAME))
                sink.write(block)
                last_frame = last_alive = time.monotonic()
                samples = array('h', block)
                rms = math.sqrt(sum(v * v for v in samples) / len(samples))
                count += 1
                meter(count, min(1.0, rms / 9000))
                sync_shortcut_state()
                if count % 2 == 0:
                    send(b'.')
    finally:
        if hooks is not None:
            hooks.pop('send_wake', None)
            hooks.pop('send_sleep', None)
        if decoder is not None:
            decoder.close()


class Receiver:
    def __init__(self, publish, trusted_file=None, hotkey_factory=GlobalHotkeyListener):
        self.publish = publish
        self.shutdown = threading.Event()
        self.decision = threading.Event()
        self.current = None
        self.session = 0
        self.allowed = False
        self.trusted_file = trusted_file or Path(__file__).resolve().with_name('trusted-phone.txt')
        self.trusted = ''
        try:
            value = self.trusted_file.read_text('ascii').strip().upper()
            if re.fullmatch(r'(?:[0-9A-F]{2}:){5}[0-9A-F]{2}', value):
                self.trusted = value
        except (OSError, UnicodeError):
            pass
        self.lock = threading.Lock()
        self.reading = (0, 0)
        self.shortcut = Shortcut()
        self.capture_mode = 'always'
        self.mic_state = 'active'
        self.voice_input_active = False
        self.codec = 'pcm16'
        self.session_live = False
        self._wire_hooks = {}
        self.hotkey = None
        if hotkey_factory:
            try:
                self.hotkey = hotkey_factory(self._on_pc_hotkey, self.shortcut.is_suppressed)
            except Exception:
                self.hotkey = None

    def sync_hotkey(self):
        if not self.hotkey:
            return
        with self.lock:
            active = (
                not self.shutdown.is_set()
                and self.current is not None
                and self.allowed
                and 'send_wake' in self._wire_hooks
                and bool(self.shortcut.text)
                and not self.shortcut.editing
            )
            text = self.shortcut.text
        try:
            self.hotkey.sync(active, text)
        except Exception:
            pass

    def _on_pc_hotkey(self):
        notify = None
        with self.lock:
            if self.shutdown.is_set() or self.current is None or not self.allowed:
                return
            if self.capture_mode == 'ondemand':
                want_open = self.mic_state != 'active'
                action = self._wire_hooks.get('send_wake' if want_open else 'send_sleep')
                if action is None:
                    return
                self.voice_input_active = want_open
            else:
                want_green = not self.voice_input_active
                action = self._wire_hooks.get('send_wake' if want_green else 'send_sleep')
                if action is None:
                    return
                self.voice_input_active = want_green
                if self.session_live:
                    notify = (self.session, want_green, self.codec)
        try:
            action()
        except OSError:
            return
        if notify is not None:
            self.publish('voice', notify)

    def _on_mode(self, mode):
        with self.lock:
            self.capture_mode = mode
            self.voice_input_active = False
            if mode == 'always':
                self.mic_state = 'active'
            session = self.session
            live = self.session_live
            mic = self.mic_state
            codec = self.codec
        self.sync_hotkey()
        if live:
            if mode == 'always':
                self.publish('voice', (session, False, codec))
            else:
                self.publish('mode', (session, mode, mic, codec))

    def _on_mic_state(self, state):
        notify_voice = None
        notify_mode = None
        with self.lock:
            self.mic_state = state
            if self.capture_mode == 'always':
                # Phone sends C=1 on initial start OR silent reset (15s silence / 0.5s long-press)
                if state == 'active' and self.voice_input_active:
                    self.voice_input_active = False
                    if self.session_live:
                        notify_voice = (self.session, False, self.codec)
            else:
                self.voice_input_active = (state == 'active')
                if self.session_live:
                    notify_mode = (self.session, self.capture_mode, state, self.codec)
        if notify_voice is not None:
            self.publish('voice', notify_voice)
        elif notify_mode is not None:
            self.publish('mode', notify_mode)

    def forget(self):
        with self.lock:
            self.trusted_file.write_text('', encoding='ascii')
            self.trusted = ''

    def answer(self, session, allow):
        with self.lock:
            if self.current is None or session != self.session:
                return
            if allow and self.decision.is_set():
                return
            self.allowed = allow
            self.decision.set()
            if not allow:
                try:
                    self.current.shutdown(socket.SHUT_RDWR)
                except OSError:
                    pass
                self.current.close()

    def stop(self):
        self.shutdown.set()
        self.answer(self.session, False)
        if self.hotkey:
            try:
                self.hotkey.close()
            except Exception:
                pass

    def reserve_update(self):
        with self.lock:
            if self.current is not None or self.shutdown.is_set():
                return False
            self.shutdown.set()
            return True

    def approve(self, remote):
        self.remote = remote.upper()
        if not re.fullmatch(r'(?:[0-9A-F]{2}:){5}[0-9A-F]{2}', self.remote):
            return False
        with self.lock:
            if self.trusted == self.remote and not self.shutdown.is_set():
                self.allowed = True
                self.decision.set()
                return True
        self.publish('request', (self.session, self.remote[-5:]))
        until = time.monotonic() + 45
        while time.monotonic() < until:
            if self.decision.wait(.15):
                return self.allowed and not self.shutdown.is_set()
            # The phone must wait for Y. Readability here means cancellation or bad input.
            try:
                if select.select([self.current], [], [], 0)[0]:
                    return False
            except (OSError, ValueError):
                return False
        return False

    def output(self, rate=RATE):
        with self.lock:
            self.codec = 'opus48' if rate >= OPUS_RATE else 'pcm16'
        self.publish('waiting', self.session)
        return routing.Output(rate, self.live, lambda: not self.allowed or self.shutdown.is_set())

    def live(self):
        with self.lock:
            if not self.allowed or self.shutdown.is_set():
                raise EOFError
            if self.trusted != self.remote:
                self.trusted_file.write_text(self.remote, encoding='ascii')
                self.trusted = self.remote
            self.session_live = True
            mode = self.capture_mode
            mic = self.mic_state
            codec = self.codec
            session = self.session
        self.sync_hotkey()
        if mode == 'ondemand' and mic != 'active':
            self.publish('mode', (session, mode, mic, codec))
        else:
            self.publish('live', session)

    def meter(self, frames, level):
        self.reading = (frames, level)

    def voice(self):
        # Called synchronously by the only reader. Never enqueue input for a later session.
        notify = None
        with self.lock:
            if (self.shutdown.is_set() or self.current is None or not self.allowed or
                    (not self.reading[0] and self.codec != 'opus48') or
                    not self.trusted or self.trusted != self.remote):
                return b'B'
            result = self.shortcut.trigger()
            if result == b'K' and self.capture_mode == 'always':
                self.voice_input_active = not self.voice_input_active
                if self.session_live:
                    notify = (self.session, self.voice_input_active, self.codec)
        if notify is not None:
            self.publish('voice', notify)
        return result

    def run(self):
        try:
            routing.probe()
        except OSError as exc:
            self.publish('audio_error', str(exc))
            return
        try:
            with bt.listener() as (server, address):
                server.settimeout(0.4)
                self.publish('ready', address)
                while not self.shutdown.is_set():
                    try:
                        client, peer = server.accept()
                    except TimeoutError:
                        if time.monotonic() >= getattr(self, 'check_at', 0):
                            self.check_at = time.monotonic() + 3
                            if bt.radio_address() != address:
                                raise OSError('蓝牙适配器已改变，请重新启动')
                            bt.check_listener(address, server.getsockname()[1])
                        continue
                    with client:
                        with self.lock:
                            if self.shutdown.is_set():
                                break
                            self.session += 1
                            self.current = client
                            self.allowed = False
                            self.session_live = False
                            self.capture_mode = 'always'
                            self.mic_state = 'active'
                            self.voice_input_active = False
                            self.codec = 'pcm16'
                            self._wire_hooks = {}
                            self.decision.clear()
                        note = '连接已结束。使用同一部手机时，点「开始收音」即可重连。'
                        try:
                            stream(
                                client,
                                lambda: self.approve(peer[0]),
                                self.output,
                                self.meter,
                                self.voice,
                                lambda: bool(self.shortcut.text),
                                on_mode=self._on_mode,
                                on_mic_state=self._on_mic_state,
                                hooks=self._wire_hooks,
                            )
                        except EOFError:
                            pass
                        except TimeoutError:
                            note = '音频超时，请在手机上重新开始'
                        except routing.AudioError as exc:
                            note = str(exc)
                        except OSError as exc:
                            if self.allowed:
                                note = f'连接已停止。{exc}'
                        finally:
                            with self.lock:
                                self.current = None
                                self.session_live = False
                                self.capture_mode = 'always'
                                self.mic_state = 'active'
                                self.voice_input_active = False
                                self._wire_hooks = {}
                            self.sync_hotkey()
                            self.reading = (0, 0)
                            self.publish('idle', note)
        except bt.ReceiverConflict as exc:
            self.publish('conflict', str(exc))
        except Exception as exc:
            self.publish('error', str(exc))
        finally:
            if self.hotkey:
                try:
                    self.hotkey.close()
                except Exception:
                    pass
