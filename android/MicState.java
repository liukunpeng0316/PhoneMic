package local.phonemic;

/** Main-thread state shared across Activity recreation. Sessions never auto-start. */
final class MicState {
    static final int WAVE_HISTORY = 56; // Timeline waveform bars (oldest left -> newest right)
    static final String IDLE_STOP_NOTE = "超过 30 分钟未使用语音输入，已自动停止收音";

    enum Phase { IDLE, STARTING, CONNECTING, WAITING, LIVE, STOPPING }
    Phase phase = Phase.IDLE;
    String address, remembered, note = "", result = "";
    boolean knownComputer() { return address != null && address.equals(remembered); }
    long ticket, liveAt, lastElapsed, lastTriggerAt;
    volatile boolean visible;
    boolean background;
    boolean voiceInputActive; // false = Glacier Blue standby, true = Emerald Green active voice input
    boolean opusActive;       // true when PM03 48 kHz Opus is active
    private int samplePeak;
    private long waveAt;
    private static final long WINDOW_NS = 100_000_000L;
    private static final double DISPLAY_RANGE = Math.log1p(32768.0 / 8.0);
    enum Input { NORMAL, ZERO, MUTED, RESTRICTED, WAIT_READ, WAIT_SEND }
    Input input = Input.NORMAL;
    String version = "";

    String inputHint() {
        switch (input) {
            case ZERO: return "暂未测到麦克风输入";
            case MUTED: return "系统麦克风已静音";
            case RESTRICTED: return "系统限制收音，请检查麦克风占用";
            case WAIT_READ: return "等待麦克风返回采样";
            case WAIT_SEND: return "正在等待蓝牙发送";
            default: return "";
        }
    }
    String transport() {
        return opusActive ? "蓝牙 Opus" : "蓝牙 PCM";
    }
    int peak, mode;
    final int[] levels = new int[23];
    final float[] waveHistory = new float[WAVE_HISTORY];
    final byte[] waveMode = new byte[WAVE_HISTORY]; // 0 = Glacier Blue, 1 = Emerald Green
    long feedbackUntil;

    void meterSamples(int amplitude) {
        samplePeak = Math.min(32768, Math.max(0, amplitude));
        peak = Math.min(100, (samplePeak+149)/150);
        System.arraycopy(levels, 1, levels, 0, levels.length - 1);
        levels[levels.length - 1] = peak;
        // The main-thread meter delivers one peak per window. Render callbacks
        // may repeat or stall, so they must never create history samples.
        if (live() && visible) {
            long now = System.nanoTime();
            if (waveAt != 0 && now-waveAt > 4*WINDOW_NS) clearWave();
            waveAt = now;
            // Log scale with a soft knee at 8 PCM counts. Zero stays exactly zero.
            pushWaveSample((float)(Math.log1p(samplePeak / 8.0) / DISPLAY_RANGE), voiceInputActive);
        } else if (waveAt != 0) clearWave();
    }

    void meter(int volume) {
        meterSamples(volume*150);
    }

    /** Push one timeline sample on the right edge, scrolling older samples left. */
    void pushWaveSample(float normalizedAmp, boolean voiceGreen) {
        float clamped = Math.max(0f, Math.min(1f, normalizedAmp));
        System.arraycopy(waveHistory, 1, waveHistory, 0, WAVE_HISTORY - 1);
        System.arraycopy(waveMode, 1, waveMode, 0, WAVE_HISTORY - 1);
        waveHistory[WAVE_HISTORY - 1] = clamped;
        waveMode[WAVE_HISTORY - 1] = (byte) (voiceGreen ? 1 : 0);
    }

    boolean hasFreshMeter() {
        return visible && waveAt != 0 && System.nanoTime()-waveAt <= 4*WINDOW_NS;
    }

    float waveOffset() {
        if (waveAt == 0) return 0f;
        return Math.min(1f, Math.max(0f, (System.nanoTime()-waveAt)/(float)WINDOW_NS));
    }

    boolean isWaveQuiet() {
        for (int i = 0; i < WAVE_HISTORY; i++) {
            if (waveHistory[i] > 0f) return false;
        }
        return true;
    }

    void clearMeter() {
        input = Input.NORMAL;
        peak = samplePeak = 0;
        java.util.Arrays.fill(levels, 0);
        clearWave();
    }

    void clearWave() {
        waveAt = 0;
        java.util.Arrays.fill(waveHistory, 0f);
        java.util.Arrays.fill(waveMode, (byte) 0);
    }

    int db() {
        if (samplePeak == 0) return -96;
        return (int)Math.round(20.0*Math.log10(samplePeak/32768.0));
    }

    void touchTrigger(long millis) {
        if (millis > 0) lastTriggerAt = millis;
    }

    void feedback(String text, long millis) {
        result = text == null ? "" : text;
        feedbackUntil = result.isEmpty() ? 0L : millis + 2200L;
    }

    boolean busy() { return phase != Phase.IDLE; }
    boolean live() { return phase == Phase.LIVE; }

    boolean prepare(long token, boolean permitted, boolean notifications) {
        if (!visible || busy() || !permitted || address == null || token == 0) return false;
        phase = Phase.STARTING;
        ticket = token;
        background = notifications;
        note = result = "";
        lastElapsed = 0;
        lastTriggerAt = 0;
        voiceInputActive = false;
        opusActive = false;
        clearMeter();
        mode = 0;
        feedbackUntil = 0;
        return true;
    }

    boolean accept(long token, boolean permitted) {
        if (token != ticket || phase != Phase.STARTING || !visible || !permitted) return false;
        phase = Phase.CONNECTING;
        return true;
    }

    void transmitting(long now) {
        transmitting(now, opusActive);
    }

    void transmitting(long now, boolean opus) {
        if (phase == Phase.CONNECTING || phase == Phase.WAITING) {
            phase = Phase.LIVE;
            liveAt = now;
            lastTriggerAt = now;
            lastElapsed = 0;
            voiceInputActive = false;
            opusActive = opus;
        }
    }

    boolean canContinue(boolean notificationActive) {
        if (phase == Phase.STARTING) return visible;
        if (phase == Phase.STOPPING || !busy()) return false;
        if (!notificationActive) background = false;
        return visible || background;
    }

    boolean stopping(long token, String reason) {
        if (!busy() || token != ticket || phase == Phase.STOPPING) return false;
        phase = Phase.STOPPING;
        note = reason;
        voiceInputActive = false;
        return true;
    }

    void finish(long token) {
        if (token != ticket) return;
        background = false;
        phase = Phase.IDLE;
        ticket = liveAt = lastTriggerAt = 0;
        mode = 0;
        voiceInputActive = false;
        opusActive = false;
        clearMeter();
        result = "";
        feedbackUntil = 0;
    }
}
