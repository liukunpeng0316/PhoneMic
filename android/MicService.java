package local.phonemic;

import android.Manifest;
import android.app.*;
import android.bluetooth.*;
import android.content.*;
import android.content.pm.*;
import android.media.*;
import android.media.audiofx.NoiseSuppressor;
import android.os.*;
import android.service.notification.StatusBarNotification;
import java.io.IOException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/** One manual recording session per authorized RFCOMM connection. */
public final class MicService extends Service {
    static final MicState state = new MicState();
    static final long DEFAULT_IDLE_STOP_MS = 30L * 60L * 1000L; // 30 min without voice trigger -> auto-stop
    static volatile long idleStopMs = DEFAULT_IDLE_STOP_MS;
    static final String IDLE_STOP_NOTE = MicState.IDLE_STOP_NOTE;

    private static MicService owner;
    private static final int ID = 904;
    private static final int ID_IDLE_NOTICE = 905;
    private static final String CHANNEL = "transmission.v1";
    private static final String VISIBLE_ONLY = "通知不可见，已停止后台收音";
    private static final long BG_WATCH_MS = 1200L; // Power-saving background watch interval (1000-1500 ms)

    private final Handler main = new Handler(Looper.getMainLooper());
    private Session session;
    private boolean promoted;
    private boolean pendingIdleNotice;
    private long lastCheck;

    static boolean permitted(Context c) {
        return c.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED &&
            (Build.VERSION.SDK_INT < 31 || c.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED);
    }

    static boolean notifications(Context c) {
        try {
            NotificationManager manager = c.getSystemService(NotificationManager.class);
            if (Build.VERSION.SDK_INT >= 33 &&
                c.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
                return false;
            if (!manager.areNotificationsEnabled()) return false;
            NotificationChannel channel = manager.getNotificationChannel(CHANNEL);
            return channel == null || channel.getImportance() >= NotificationManager.IMPORTANCE_LOW;
        } catch (RuntimeException unavailable) {
            return false;
        }
    }

    static void begin(Activity activity) {
        long ticket = SystemClock.elapsedRealtimeNanos();
        if (!state.prepare(ticket, permitted(activity), notifications(activity))) return;
        Intent request = new Intent(activity, MicService.class).putExtra("ticket", ticket);
        try {
            ComponentName name = state.background
                ? activity.startForegroundService(request)
                : activity.startService(request);
            if (name == null) throw new IllegalStateException();
        } catch (RuntimeException blocked) {
            stop(ticket, "服务未启动，请在当前页面重试");
        }
    }

    static void visible(boolean visible) {
        state.visible = visible;
        if (!visible && state.busy()) {
            if (owner == null || state.phase == MicState.Phase.STARTING) stop(state.ticket, "已取消连接");
            else owner.checkNotice();
        }
    }

    static void voice() {
        if (owner == null || !state.live() || !state.visible) return;
        Session s = owner.session;
        if (s != null && !s.cancelled.get() && s.wire != null) {
            s.toggleVoice();
        }
    }

    /** Long-press 0.5 s reset: return from green voice-input state to blue standby WITHOUT sending shortcut. */
    static void resetVoiceState() {
        if (owner == null || !state.live() || !state.voiceInputActive) return;
        Session s = owner.session;
        if (s != null && !s.cancelled.get()) {
            s.resetVoiceSilent("已复位状态");
        }
    }

    static void stop(long ticket, String reason) {
        if (state.live() && state.ticket == ticket && state.liveAt > 0)
            state.lastElapsed = Math.max(0L, SystemClock.elapsedRealtime() - state.liveAt);
        if (!state.stopping(ticket, reason)) return;
        MicService active = owner;
        if (active == null || active.session == null) {
            state.finish(ticket);
            if (active != null) active.end();
            return;
        }
        active.session.cancel();
        // Keep the update and reconnect gates closed until AudioRecord.release().
    }

    private PendingIntent stopAction(long token) {
        Intent intent = new Intent(this, MicStop.class).putExtra("ticket", token)
            .setAction("local.phonemic.STOP." + token);
        return PendingIntent.getBroadcast(this, 0, intent, PendingIntent.FLAG_IMMUTABLE);
    }

    private Notification notice(boolean recording) {
        int icon = getResources().getIdentifier("mic_status", "drawable", getPackageName());
        PendingIntent open = PendingIntent.getActivity(this, 0,
            new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE);
        PendingIntent stop = stopAction(state.ticket);
        String title = !recording ? "正在连接电脑" : "手机麦克风正在收音";
        String body = !recording ? "电脑允许后开始收音 · 点此返回" : state.transport() + " · 持续传声中";
        Notification.Builder b = new Notification.Builder(this, CHANNEL)
            .setSmallIcon(icon).setOngoing(true).setOnlyAlertOnce(true).setShowWhen(false)
            .setContentIntent(open).setDeleteIntent(stop).setColor(MicLayout.AC_MAIN)
            .setVisibility(Notification.VISIBILITY_PUBLIC).setCategory(Notification.CATEGORY_SERVICE)
            .setContentTitle(title)
            .setContentText(body)
            .addAction(new Notification.Action.Builder(android.R.drawable.ic_menu_revert, "返回应用", open).build())
            .addAction(new Notification.Action.Builder(android.R.drawable.ic_delete,
                recording ? "停止收音" : "取消连接", stop).build());
        if (recording) b.setUsesChronometer(true).setWhen(System.currentTimeMillis()
            - Math.max(0L, SystemClock.elapsedRealtime() - state.liveAt)).setShowWhen(true);
        if (Build.VERSION.SDK_INT >= 31) b.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE);
        return b.build();
    }

    private void postIdleStopNotice() {
        if (!notifications(this)) return;
        try {
            int icon = getResources().getIdentifier("mic_status", "drawable", getPackageName());
            PendingIntent open = PendingIntent.getActivity(this, 1,
                new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_IMMUTABLE);
            Notification n = new Notification.Builder(this, CHANNEL)
                .setSmallIcon(icon).setOngoing(false).setAutoCancel(true).setShowWhen(true)
                .setContentIntent(open).setColor(MicLayout.AC_MAIN)
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .setContentTitle("已自动停止收音")
                .setContentText("超过 30 分钟未使用语音输入，已自动停止收音")
                .build();
            getSystemService(NotificationManager.class).notify(ID_IDLE_NOTICE, n);
        } catch (RuntimeException ignored) {
        }
    }

    private void cancelIdleNotice() {
        try {
            getSystemService(NotificationManager.class).cancel(ID_IDLE_NOTICE);
        } catch (RuntimeException ignored) {
        }
    }

    private void updateNotification(boolean recording) {
        if (!promoted || !state.background) return;
        try {
            getSystemService(NotificationManager.class).notify(ID, notice(recording));
        } catch (RuntimeException lost) {
            if (!state.canContinue(false)) stop(state.ticket, VISIBLE_ONLY);
        }
    }

    private void promote() {
        NotificationChannel channel = new NotificationChannel(CHANNEL, "麦克风传声", NotificationManager.IMPORTANCE_LOW);
        channel.setShowBadge(false);
        getSystemService(NotificationManager.class).createNotificationChannel(channel);
        Notification n = notice(false);
        if (Build.VERSION.SDK_INT >= 30) startForeground(ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE);
        else startForeground(ID, n);
        promoted = true;
    }

    private boolean posted() {
        if (!promoted || !notifications(this)) return false;
        try {
            for (StatusBarNotification n : getSystemService(NotificationManager.class).getActiveNotifications())
                if (n.getId() == ID && CHANNEL.equals(n.getNotification().getChannelId())) return true;
        } catch (RuntimeException ignored) {}
        return false;
    }

    private void checkNotice() {
        if (!state.canContinue(posted()) || (!state.background &&
            (!getSystemService(PowerManager.class).isInteractive() ||
             getSystemService(KeyguardManager.class).isKeyguardLocked()))) stop(state.ticket, VISIBLE_ONLY);
    }

    private void autoStopIdle(long token) {
        pendingIdleNotice = !state.visible && notifications(this);
        stop(token, IDLE_STOP_NOTE);
    }

    private void end() {
        if (owner == this) owner = null;
        if (promoted) {
            stopForeground(STOP_FOREGROUND_REMOVE);
            promoted = false;
        }
        if (pendingIdleNotice) {
            pendingIdleNotice = false;
            postIdleStopNotice();
        }
        stopSelf();
    }

    @Override public IBinder onBind(Intent intent) { return null; }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        long token = intent == null ? 0 : intent.getLongExtra("ticket", 0);
        if (session != null) return START_NOT_STICKY;
        if (!state.accept(token, permitted(this))) {
            if (token == state.ticket) stop(token, "请在应用内重新开始");
            stopSelf(startId);
            return START_NOT_STICKY;
        }
        owner = this;
        pendingIdleNotice = false;
        cancelIdleNotice();
        try {
            if (state.background) promote();
            BluetoothAdapter adapter = getSystemService(BluetoothManager.class).getAdapter();
            if (adapter == null || !adapter.isEnabled()) throw new IllegalStateException();
            Session next = new Session(adapter.getRemoteDevice(state.address), token);
            session = next;
            lastCheck = SystemClock.elapsedRealtime() + 500;
            new Thread(next, "PhoneMic-audio").start();
            main.postDelayed(next.watch, 180);
        } catch (RuntimeException failed) {
            session = null;
            stop(token, "无法启动，请检查蓝牙和麦克风权限");
        }
        return START_NOT_STICKY;
    }

    @Override public void onDestroy() {
        if (owner == this) {
            owner = null;
            if (session != null) {
                state.stopping(session.ticket, "服务已停止");
                session.cancel();
                main.removeCallbacks(session.watch);
            }
            if (promoted) stopForeground(STOP_FOREGROUND_REMOVE);
            promoted = false;
        }
        super.onDestroy();
    }

    private static final class CaptureFailure extends IOException {
        CaptureFailure() { super("麦克风读取失败，请重新开始收音"); }
    }

    private final class Session implements Runnable, Wire.ControlListener {
        final BluetoothDevice device;
        final long ticket;
        final long since = System.nanoTime();
        final AtomicBoolean cancelled = new AtomicBoolean();
        volatile BluetoothSocket socket;
        private volatile AudioRecord activeRecord;
        private NoiseSuppressor suppressor;
        volatile Wire wire;
        volatile boolean live;
        volatile boolean probing;
        private final AtomicInteger peak = new AtomicInteger();
        private volatile int zeroFrames;
        private volatile boolean reading;
        private volatile long lastSample, readSince;
        private long nextPolicyCheck;

        // Cross-thread voice-input state coordination
        volatile boolean voiceActiveFlag;
        volatile boolean resetVoiceSilenceFlag;
        volatile boolean syncSilentResetToPc;
        int pendingVoiceTarget = -1; // main-thread only: -1 none, 0 -> blue, 1 -> green

        final Runnable watch = new Runnable() {
            public void run() {
                if (session != Session.this || cancelled.get()) return;
                long now = System.nanoTime(), millis = SystemClock.elapsedRealtime();
                long checkInterval = state.visible ? 500L : BG_WATCH_MS;
                if (millis - lastCheck >= checkInterval) {
                    lastCheck = millis;
                    if (!permitted(MicService.this)) { stop(ticket, "麦克风或蓝牙权限已关闭"); return; }
                    checkNotice();
                    if (cancelled.get()) return;
                }
                if (reading && now-readSince>3500000000L) {
                    stop(ticket,"麦克风读取超时，请重新开始收音");
                    return;
                }
                long replyTimeout = (wire != null && wire.isV3()) ? 4500000000L : 4000000000L;
                if (live && (wire.closed || now - wire.lastReply > replyTimeout)) {
                    stop(ticket, !wire.closed && reading ? "麦克风读取超时，请重新开始收音" : "蓝牙连接中断，已停止传声");
                    return;
                }
                if (!live && now - since > 90000000000L) {
                    stop(ticket, "连接超时，请先在系统蓝牙设置中配对");
                    return;
                }
                if (live) {
                    long idleLimit = idleStopMs;
                    if (idleLimit > 0 && state.lastTriggerAt > 0 && millis - state.lastTriggerAt >= idleLimit) {
                        autoStopIdle(ticket);
                        return;
                    }
                    // Max over the display interval, not just the last 20 ms.
                    int high = peak.getAndSet(0);
                    state.meterSamples(high);
                    if (now-lastSample>1800000000L)
                        state.input = reading ? MicState.Input.WAIT_READ : MicState.Input.WAIT_SEND;
                    else if (zeroFrames >= 100 && state.visible) {
                        if (millis>=nextPolicyCheck) {
                            nextPolicyCheck=millis+500;
                            state.input = inputState();
                        }
                    }
                    else state.input = MicState.Input.NORMAL;
                    if (state.mode != wire.mode) {
                        state.mode = wire.mode;
                        state.result = "";
                        state.feedbackUntil = 0;
                    }
                    String result = wire.takeResult();
                    if (result != null) {
                        if ("已发送一次快捷键".equals(result)) {
                            int target = pendingVoiceTarget;
                            pendingVoiceTarget = -1;
                            boolean nextActive = target >= 0 ? (target == 1) : !state.voiceInputActive;
                            state.voiceInputActive = nextActive;
                            voiceActiveFlag = nextActive;
                            if (nextActive) resetVoiceSilenceFlag = true;
                            state.touchTrigger(millis);
                            state.result = "";
                            state.feedbackUntil = 0;
                        } else {
                            pendingVoiceTarget = -1;
                            state.feedback(result, millis);
                        }
                    } else if (millis >= state.feedbackUntil) {
                        state.result = "";
                    }
                }
                main.postDelayed(this, state.visible ? 100L : BG_WATCH_MS);
            }
        };

        Session(BluetoothDevice device, long ticket) {
            this.device = device;
            this.ticket = ticket;
        }

        void toggleVoice() {
            Wire w = wire;
            if (w == null || cancelled.get()) return;
            String reply = w.requestVoice();
            long now = SystemClock.elapsedRealtime();
            if ("正在请求电脑…".equals(reply)) {
                pendingVoiceTarget = state.voiceInputActive ? 0 : 1;
                state.touchTrigger(now);
            }
            state.feedback(reply, now);
        }

        void resetVoiceSilent(String message) {
            pendingVoiceTarget = -1;
            state.voiceInputActive = false;
            voiceActiveFlag = false;
            resetVoiceSilenceFlag = true;
            syncSilentResetToPc = true;
            state.feedback(message, SystemClock.elapsedRealtime());
        }

        @Override public void onRemoteWake() {
            voiceActiveFlag = true;
            resetVoiceSilenceFlag = true;
            main.post(() -> {
                if (session != this || cancelled.get() || !state.live()) return;
                pendingVoiceTarget = -1;
                state.voiceInputActive = true;
                state.result = "";
                state.feedbackUntil = 0;
                state.touchTrigger(SystemClock.elapsedRealtime());
            });
        }

        @Override public void onRemoteSleep() {
            voiceActiveFlag = false;
            resetVoiceSilenceFlag = true;
            main.post(() -> {
                if (session != this || cancelled.get() || !state.live()) return;
                pendingVoiceTarget = -1;
                state.voiceInputActive = false;
                state.result = "";
                state.feedbackUntil = 0;
                state.touchTrigger(SystemClock.elapsedRealtime());
            });
        }

        // Request only the session noise suppressor, after startRecording.
        // Keep the handle even if the request fails, for release on every exit.
        private void requestSystemSuppression(AudioRecord record) {
            try {
                if (!NoiseSuppressor.isAvailable()) return;
                int id = record.getAudioSessionId();
                if (id <= 0) return;
                NoiseSuppressor ns = NoiseSuppressor.create(id);
                suppressor = ns;
                if (ns != null) ns.setEnabled(true);
            } catch (RuntimeException | LinkageError unavailable) {
                // Optional system effect. Never switch sources because of it.
            }
        }

        private boolean readFrame(AudioRecord record, byte[] frame) throws IOException {
            int done = 0;
            readSince=System.nanoTime();
            reading = true;
            try {
                while (done < frame.length && !cancelled.get()) {
                    int n = record.read(frame, done, frame.length - done);
                    if (n <= 0) throw new CaptureFailure();
                    done += n;
                }
                lastSample = System.nanoTime();
            } catch (IllegalStateException failed) {
                throw new CaptureFailure();
            } finally {
                reading = false;
            }
            return !cancelled.get();
        }

        private MicState.Input inputState() {
            // Exact digital zero is also legitimate silence. Do not switch
            // automatically or try another source under a system restriction.
            AudioRecord rec = activeRecord;
            try {
                AudioManager audio = getSystemService(AudioManager.class);
                if (audio == null || rec == null) return MicState.Input.ZERO;
                if (audio.isMicrophoneMute()) return MicState.Input.MUTED;
                if (Build.VERSION.SDK_INT >= 29) {
                    AudioRecordingConfiguration config = rec.getActiveRecordingConfiguration();
                    if (config == null) return MicState.Input.ZERO;
                    if (config.isClientSilenced()) return MicState.Input.RESTRICTED;
                }
            } catch (RuntimeException unavailable) { /* Unknown policy: no retry. */ }
            return MicState.Input.ZERO;
        }

        private void observe(int amplitude) {
            zeroFrames = amplitude == 0 ? Math.min(150, zeroFrames + 1) : 0;
            int prev;
            do {
                prev = peak.get();
                if (amplitude <= prev) return;
            } while (!peak.compareAndSet(prev, amplitude));
        }

        private AudioRecord startCapture(int rate, byte[] firstFrame) throws IOException {
            int mono = AudioFormat.CHANNEL_IN_MONO, pcm = AudioFormat.ENCODING_PCM_16BIT;
            int min = AudioRecord.getMinBufferSize(rate, mono, pcm);
            if (min <= 0) throw new IOException("不支持当前采样率");
            int bufSize = Math.max(min, firstFrame.length * 4);
            int[] sources = {MediaRecorder.AudioSource.VOICE_RECOGNITION, MediaRecorder.AudioSource.MIC};
            for (int source : sources) {
                if (cancelled.get()) return null;
                boolean ready = false;
                try {
                    AudioRecord record = new AudioRecord(source, rate, mono, pcm, bufSize);
                    synchronized (this) { activeRecord = record; }
                    if (record.getState() != AudioRecord.STATE_INITIALIZED ||
                            record.getSampleRate() != rate || record.getChannelCount() != 1) continue;
                    synchronized (this) {
                        if (cancelled.get()) return null;
                        record.startRecording();
                    }
                    if (!cancelled.get()) requestSystemSuppression(record);
                    if (record.getRecordingState() != AudioRecord.RECORDSTATE_RECORDING) continue;
                    // Some devices initialize successfully but reject the first read.
                    // Keep that first frame, including valid digital silence.
                    if (!readFrame(record, firstFrame)) return null;
                    ready = true;
                    return record;
                } catch (SecurityException denied) {
                    throw denied;
                } catch (RuntimeException | IOException unavailable) {
                    // Try the next source at the negotiated format.
                } finally {
                    if (!ready) releaseCapture();
                }
            }
            throw new IOException("麦克风初始化失败");
        }

        void releaseCapture() {
            AudioRecord rec;
            synchronized (this) {
                rec = activeRecord;
                activeRecord = null;
            }
            if (suppressor != null) {
                try { suppressor.release(); } catch (RuntimeException ignored) {}
                suppressor = null;
            }
            if (rec != null) {
                try { rec.stop(); } catch (RuntimeException ignored) {}
                try { rec.release(); } catch (RuntimeException ignored) {}
            }
        }

        void cancel() {
            cancelled.set(true);
            Wire connected = wire;
            if (connected != null) connected.cancel();
            synchronized (this) {
                if (activeRecord != null) {
                    try { activeRecord.stop(); } catch (RuntimeException ignored) {}
                }
            }
            BluetoothSocket s = socket;
            if (s != null) try { s.close(); } catch (IOException | RuntimeException ignored) {}
        }

        private boolean canUseV3Locally() {
            try {
                if (!OpusCodec.available()) return false;
                return AudioRecord.getMinBufferSize(
                    OpusCodec.RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT) > 0;
            } catch (Throwable ignored) {
                return false;
            }
        }

        private int negotiate() throws IOException {
            boolean wantV3 = canUseV3Locally();
            int proto = probeOnce(wantV3);
            if (proto > 0 || cancelled.get()) return proto;
            if (wantV3) {
                // Old 1.3.0 PC rejected PM03 -> reconnect and probe PM02
                reconnectForFallback();
                if (cancelled.get()) return 0;
                proto = probeOnce(false);
                if (proto > 0 || cancelled.get()) return proto;
            }
            // Old 1.1.1 PC rejected PM02 -> reconnect and use PM01
            reconnectForFallback();
            return 1;
        }

        private int probeOnce(boolean wantV3) {
            final BluetoothSocket current = socket;
            probing = true;
            Runnable deadline = () -> {
                if (probing) try { current.close(); } catch (IOException ignored) {}
            };
            main.postDelayed(deadline, 3000);
            try {
                return wire.probeProtocol(wantV3);
            } catch (IOException ignored) {
                return 0;
            } finally {
                probing = false;
                main.removeCallbacks(deadline);
            }
        }

        private void reconnectForFallback() throws IOException {
            BluetoothSocket old = socket;
            if (old != null) try { old.close(); } catch (IOException ignored) {}
            SystemClock.sleep(300);
            if (cancelled.get()) return;
            socket = device.createRfcommSocketToServiceRecord(Pairing.SERVICE);
            if (cancelled.get()) return;
            socket.connect();
            wire = new Wire(socket.getInputStream(), socket.getOutputStream());
        }

        private void handleVoiceSilenceTick(VoiceVad vad, boolean speech, boolean isV3) throws IOException {
            if (resetVoiceSilenceFlag) {
                resetVoiceSilenceFlag = false;
                vad.resetVoiceSilence();
            }
            if (syncSilentResetToPc) {
                syncSilentResetToPc = false;
                if (isV3) wire.sendMicState(1); // Tell PC continuous mode reset voice input to blue (no shortcut!)
            }
            if (voiceActiveFlag) {
                if (vad.tickVoiceSilence(speech)) {
                    voiceActiveFlag = false;
                    vad.resetVoiceSilence();
                    if (isV3) wire.sendMicState(1);
                    main.post(() -> {
                        if (session != this || cancelled.get() || !state.live()) return;
                        pendingVoiceTarget = -1;
                        state.voiceInputActive = false;
                        state.feedback("静音 15 秒，已归蓝，传声继续", SystemClock.elapsedRealtime());
                    });
                }
            } else {
                vad.resetVoiceSilence();
            }
        }

        private void runV3Opus() throws IOException {
            OpusCodec opus = new OpusCodec();
            VoiceVad vad = new VoiceVad(OpusCodec.FRAME_SAMPLES);
            wire.setControlListener(this);

            short[] pcm = new short[OpusCodec.FRAME_SAMPLES];
            byte[] raw = new byte[OpusCodec.FRAME_BYTES];
            byte[] encoded = new byte[OpusCodec.MAX_PACKET];

            AudioRecord record = startCapture(OpusCodec.RATE, raw);
            if (record == null || cancelled.get()) return;

            wire.sendMode(false);
            wire.sendMicState(1);
            live = true;
            main.post(() -> {
                if (session != this || cancelled.get()) return;
                state.transmitting(SystemClock.elapsedRealtime(), true);
                updateNotification(true);
            });

            do {
                observe(VoiceDSP.unpack(raw, pcm));
                handleVoiceSilenceTick(vad, vad.analyze(pcm, pcm.length), true);

                // Keep the recorder's exact samples up to the lossy Opus encoder.
                // The only live frame limit is Bluetooth backpressure.
                if (wire.opusSlots() > 0) {
                    int len = opus.encode(pcm, encoded);
                    wire.pushOpus(encoded, len);
                }
            } while (readFrame(record, raw));
        }

        private void runLegacyPcm16() throws IOException {
            byte[] frame = new byte[Wire.FRAME];
            AudioRecord record = startCapture(Wire.RATE, frame);
            if (record == null || cancelled.get()) return;
            live = true;
            main.post(() -> {
                if (session != this || cancelled.get()) return;
                state.transmitting(SystemClock.elapsedRealtime(), false);
                updateNotification(true);
            });
            VoiceVad vad = new VoiceVad(Wire.FRAME / 2);
            short[] scratch = new short[Wire.FRAME / 2];
            do {
                // PM01/02 send the original byte buffer. Only the meter reads the copy.
                observe(VoiceDSP.unpack(frame, scratch));
                handleVoiceSilenceTick(vad, vad.analyze(scratch, scratch.length), false);
                wire.push(frame);
            } while (readFrame(record, frame));
        }

        @Override public void run() {
            String failure = "请打开电脑端并确认蓝牙配对";
            try {
                socket = device.createRfcommSocketToServiceRecord(Pairing.SERVICE);
                if (cancelled.get()) return;
                socket.connect();
                wire = new Wire(socket.getInputStream(), socket.getOutputStream());
                int proto = negotiate();
                if (cancelled.get()) return;
                failure = "请在电脑端允许接收后重试";
                main.post(() -> {
                    if (session == this && !cancelled.get()) state.phase = MicState.Phase.WAITING;
                });
                wire.open(() -> main.post(() -> {
                    if (session == this && !cancelled.get())
                        SavedComputer.confirmed(MicService.this, state, ticket);
                }));
                if (cancelled.get()) return;
                failure = "请检查麦克风权限和占用";
                if (proto == 3) {
                    runV3Opus();
                } else {
                    runLegacyPcm16();
                }
            } catch (IOException | RuntimeException e) {
                final String reason = e instanceof CaptureFailure && live ? e.getMessage() :
                    live || (wire != null && wire.closed)
                    ? "连接已断开，请检查蓝牙后重试" : failure;
                main.post(() -> state.stopping(ticket, reason));
            } finally {
                cancel();
                releaseCapture();
                main.post(() -> {
                    main.removeCallbacks(watch);
                    if (session != this) return;
                    session = null;
                    state.finish(ticket);
                    if (owner == MicService.this) end();
                });
            }
        }
    }
}
