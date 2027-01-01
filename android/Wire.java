package local.phonemic;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;

// Bluetooth RFCOMM: PM03 Opus, PM02 and PM01 PCM.
final class Wire {
    static final int RATE = 16000, FRAME = 640;
    static final int RATE_48K = 48000, FRAME_48K = 1920, MAX_OPUS_PACKET = 1276;

    interface ControlListener {
        void onRemoteWake();
        void onRemoteSleep();
    }

    private final InputStream in;
    private final OutputStream out;
    private final Object writeLock = new Object();
    private volatile long sent, acknowledged;
    volatile long lastReply;
    volatile boolean closed;
    private final byte[] session = new byte[8];
    private final byte[] packet = new byte[FRAME + 1];
    private final byte[] opusPacket = new byte[MAX_OPUS_PACKET + 3];
    private int protocol = 1; // 1 = PM01, 2 = PM02, 3 = PM03
    private boolean framed;
    private long sequence, queuedAt, lastTap;
    private boolean pending, waiting;
    private String result;
    private volatile ControlListener listener;
    private Runnable firstReceipt;
    volatile int mode; // 0 starting, L legacy, R ready, N not configured

    Wire(InputStream in, OutputStream out) {
        this.in = in;
        this.out = out;
    }

    void setControlListener(ControlListener listener) {
        this.listener = listener;
    }

    boolean isV3() {
        return protocol == 3;
    }

    boolean isFramed() {
        return framed;
    }

    /** Probe PM03 when wantV3 is true; returns 3 (PM03), 2 (PM02 fallback), or 0 (closed). */
    int probeProtocol(boolean wantV3) throws IOException {
        synchronized (writeLock) {
            out.write((wantV3 ? "PM03" : "PM02").getBytes(StandardCharsets.US_ASCII));
            out.flush();
        }
        int reply = in.read();
        if (wantV3 && reply == '3') {
            protocol = 3;
            framed = true;
            return 3;
        }
        if (reply == '2') {
            protocol = 2;
            framed = true;
            return 2;
        }
        protocol = 1;
        framed = false;
        return 0;
    }

    /** Legacy PM02 probe (preserved for interop and VoiceSim tests). */
    boolean probe() throws IOException {
        return probeProtocol(false) == 2;
    }

    void open() throws IOException {
        open(null);
    }

    void open(Runnable onFirstReceipt) throws IOException {
        if (!framed) {
            synchronized (writeLock) {
                out.write("PM01".getBytes(StandardCharsets.US_ASCII));
                out.flush();
            }
            mode = 'L';
        }
        if (readByte() != 'Y') throw new IOException("电脑未允许接收");
        if (framed) for (int i = 0; i < session.length; i++) session[i] = (byte) readByte();
        lastReply = System.nanoTime();
        firstReceipt = onFirstReceipt;
        Thread reader = new Thread(() -> {
            try {
                while (!closed) {
                    int code = readByte();
                    if (code == '.') {
                        if (sent - acknowledged < 2) throw new IOException("无效音频回执");
                        acknowledged += 2;
                        lastReply = System.nanoTime();
                        audioConfirmed();
                    } else if (protocol == 3 && code == 'k') {
                        // Control acknowledgements are not audio receipts. They can arrive
                        // before the LIVE transition and must never save a peer.
                        lastReply = System.nanoTime();
                    } else if (protocol == 3 && code == 'm') {
                        // Consume the mode reply, including the 1.6.0 capability bit.
                        readByte();
                        lastReply = System.nanoTime();
                    } else if (protocol == 3 && code == 'W') {
                        lastReply = System.nanoTime();
                        ControlListener l = listener;
                        if (l != null) l.onRemoteWake();
                    } else if (protocol == 3 && code == 'Z') {
                        lastReply = System.nanoTime();
                        ControlListener l = listener;
                        if (l != null) l.onRemoteSleep();
                    } else if (framed && (code == 'R' || code == 'N')) {
                        mode = code;
                        lastReply = System.nanoTime();
                    } else if (framed && code == '!') {
                        received(readByte());
                    } else break;
                }
            } catch (IOException ignored) {
            } finally {
                closed = true;
            }
        }, "PhoneMic-ack");
        reader.setDaemon(true);
        reader.start();
    }

    private synchronized void audioConfirmed() {
        if (!closed && firstReceipt != null) {
            firstReceipt.run();
            firstReceipt = null;
        }
    }

    private int readByte() throws IOException {
        int value = in.read();
        if (value < 0) throw new IOException("连接已断开");
        return value;
    }

    synchronized String requestVoice() {
        long now = System.nanoTime();
        if (closed) return "已断开，请重新连接";
        if (mode == 'L') return "旧版电脑端仅支持收音，请更新";
        if (mode == 'N') return "请先在电脑端设置语音快捷键";
        long replyWindow = protocol == 3 ? 2500000000L : 1000000000L;
        if (mode != 'R' || now - lastReply > replyWindow) return "连接尚未就绪";
        if (pending || waiting || (lastTap != 0 && now - lastTap < 650000000L)) return "请稍候再点";
        lastTap = queuedAt = now;
        pending = true;
        result = null;
        return "正在请求电脑…";
    }

    synchronized void cancel() {
        closed = true;
        pending = waiting = false;
        result = null;
    }

    private synchronized byte[] takeRequest() {
        if (!pending) return null;
        pending = false;
        if (closed || mode != 'R' || System.nanoTime() - queuedAt > 600000000L) {
            result = "请求已过期，未发送";
            return null;
        }
        byte[] request = new byte[13];
        request[0] = 'V';
        System.arraycopy(session, 0, request, 1, 8);
        long n = ++sequence;
        for (int i = 0; i < 4; i++) request[12 - i] = (byte) (n >>> (8 * i));
        waiting = true;
        return request;
    }

    private synchronized void received(int code) {
        if (!waiting) return;
        waiting = false;
        result = code == 'K' ? "已发送一次快捷键"
            : code == 'N' ? "请在电脑端设置快捷键"
            : code == 'B' ? "未触发，请松开按键后稍候再试"
            : "快捷键发送失败，请检查电脑端";
    }

    synchronized String takeResult() {
        String value = result;
        result = null;
        if (waiting && System.nanoTime() - lastTap > 2500000000L)
            return "未收到触发结果，请重连";
        return value;
    }

    void sendMode(boolean onDemand) throws IOException {
        if (protocol != 3 || closed) return;
        byte[] msg = new byte[]{'M', (byte) (onDemand ? 1 : 0)};
        synchronized (writeLock) {
            out.write(msg);
            out.flush();
        }
    }

    void sendMicState(int stateCode) throws IOException {
        if (protocol != 3 || closed) return;
        byte[] msg = new byte[]{'C', (byte) stateCode};
        synchronized (writeLock) {
            out.write(msg);
            out.flush();
        }
    }

    // One capture writer, with the reader only increasing acknowledged.
    int opusSlots() {
        return 10 - (int) (sent - acknowledged);
    }

    boolean pushOpus(byte[] payload, int length) throws IOException {
        if (protocol != 3) throw new IllegalStateException("Not PM03");
        if (closed) throw new IOException("电脑已断开");
        if (length <= 0 || length > MAX_OPUS_PACKET || length > payload.length)
            throw new IllegalArgumentException();
        if (opusSlots() <= 0) return false;
        sent++;
        byte[] request = takeRequest();
        synchronized (writeLock) {
            opusPacket[0] = 'O';
            opusPacket[1] = (byte) ((length >>> 8) & 0xFF);
            opusPacket[2] = (byte) (length & 0xFF);
            System.arraycopy(payload, 0, opusPacket, 3, length);
            out.write(opusPacket, 0, length + 3);
            if (request != null) out.write(request);
            out.flush();
        }
        return true;
    }

    boolean push(byte[] bytes) throws IOException {
        if (closed) throw new IOException("电脑已断开");
        if (bytes.length != FRAME) throw new IllegalArgumentException();
        if (sent - acknowledged >= 8) return false;
        sent++;
        synchronized (writeLock) {
            if (framed) {
                packet[0] = 'A';
                System.arraycopy(bytes, 0, packet, 1, FRAME);
                out.write(packet);
                byte[] request = takeRequest();
                if (request != null) out.write(request);
            } else {
                out.write(bytes);
            }
            out.flush();
        }
        return true;
    }
}
