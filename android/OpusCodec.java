package local.phonemic;

import io.github.jaredmdobson.concentus.OpusApplication;
import io.github.jaredmdobson.concentus.OpusBandwidth;
import io.github.jaredmdobson.concentus.OpusEncoder;
import io.github.jaredmdobson.concentus.OpusException;
import io.github.jaredmdobson.concentus.OpusSignal;
import java.io.IOException;

/** PM03: 48 kHz mono, 20 ms full-band Opus with a 192 kbps VBR target. */
final class OpusCodec {
    static final int RATE = 48000;
    static final int CHANNELS = 1;
    static final int FRAME_SAMPLES = 960;  // 20 ms @ 48 kHz
    static final int FRAME_BYTES = FRAME_SAMPLES * 2;
    static final int BITRATE = 192000;
    static final int MAX_PACKET = Wire.MAX_OPUS_PACKET;

    private final OpusEncoder encoder;

    OpusCodec() throws IOException {
        try {
            encoder = new OpusEncoder(RATE, CHANNELS, OpusApplication.OPUS_APPLICATION_AUDIO);
            encoder.setBitrate(BITRATE);
            encoder.setComplexity(5);
            encoder.setSignalType(OpusSignal.OPUS_SIGNAL_AUTO);
            encoder.setBandwidth(OpusBandwidth.OPUS_BANDWIDTH_FULLBAND);
            // Quiet and all-zero PCM go through the same 20 ms encoder call as speech.
            encoder.setUseDTX(false);
            encoder.setUseVBR(true);
            encoder.setUseConstrainedVBR(true);
        } catch (OpusException | RuntimeException e) {
            throw new IOException("Opus 编码器初始化失败", e);
        }
    }

    static boolean available() {
        try {
            new OpusCodec();
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    int encode(short[] pcm, byte[] out) throws IOException {
        if (pcm.length != FRAME_SAMPLES || out.length < MAX_PACKET)
            throw new IllegalArgumentException("Opus 帧或输出缓冲长度不符");
        try {
            int n = encoder.encode(pcm, 0, FRAME_SAMPLES, out, 0, MAX_PACKET);
            if (n <= 0 || n > MAX_PACKET) throw new IOException("Opus 编码异常");
            return n;
        } catch (OpusException | RuntimeException e) {
            throw new IOException("Opus 编码失败", e);
        }
    }
}
