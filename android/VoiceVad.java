package local.phonemic;

/** Read-only analysis for the 15-second green-to-blue indicator reset. */
final class VoiceVad {
    static final int VOICE_SILENCE_RESET_FRAMES = 750; // 750 x 20 ms = 15.0 s silence -> auto-reset green to blue
    static volatile int voiceSilenceResetFrames = VOICE_SILENCE_RESET_FRAMES;

    // The 85 Hz filter runs on detector state, never on transmitted PCM.
    private final double b0, a1, a2;
    private double x1, x2, y1, y2;
    private double noiseFloor = 140.0;
    private double filteredPeak;
    private int voiceSilentFrames;

    VoiceVad(int frameSamples) {
        double w = 2.0 * Math.PI * 85.0 / (frameSamples * 50); // 20 ms frames
        double alpha = Math.sin(w) / Math.sqrt(2.0);
        b0 = (1.0 + Math.cos(w)) * 0.5 / (1.0 + alpha);
        a1 = -2.0 * Math.cos(w) / (1.0 + alpha);
        a2 = (1.0 - alpha) / (1.0 + alpha);
    }

    void reset() {
        x1 = x2 = y1 = y2 = 0.0;
        noiseFloor = 140.0;
        voiceSilentFrames = 0;
    }

    private double detectionLevel(short[] pcm, int count) {
        filteredPeak = 0;
        if (count <= 0) return 0.0;
        double sum = 0.0;
        for (int i = 0; i < count; i++) {
            double x = pcm[i];
            double v = b0 * (x - 2 * x1 + x2) - a1 * y1 - a2 * y2;
            x2 = x1;
            x1 = x;
            y2 = y1;
            y1 = v;
            filteredPeak = Math.max(filteredPeak, Math.abs(v));
            sum += v * v;
        }
        return 1.12 * Math.sqrt(sum / count);
    }

    double threshold() {
        return Math.max(240.0, noiseFloor * 2.5);
    }

    /** Analyze one 20 ms frame. Returns true if speech is present. */
    boolean analyze(short[] pcm, int count) {
        double level = detectionLevel(pcm, count);
        double th = threshold();
        // Quiet raw sources can have a low RMS even during speech. Require
        // both contrast above the measured background and a real AC peak.
        boolean softOnset = filteredPeak >= 165 && level >= Math.max(30.0, noiseFloor * 2.5);
        if (level >= th || softOnset) {
            // Very slow upward drift only so sustained speech never raises the noise floor
            noiseFloor += 0.002 * (Math.min(level, 900.0) - noiseFloor);
            return true;
        }
        // Adapt noise floor faster downward, gently upward on steady room hum
        double alpha = level < noiseFloor ? 0.12 : 0.025;
        noiseFloor += alpha * (level - noiseFloor);
        if (noiseFloor < 10.0) noiseFloor = 10.0;
        else if (noiseFloor > 900.0) noiseFloor = 900.0;
        return false;
    }

    void resetVoiceSilence() {
        voiceSilentFrames = 0;
    }

    /** Track consecutive silent frames while in green voice-input state. Returns true at 15 s threshold. */
    boolean tickVoiceSilence(boolean speech) {
        if (speech) {
            voiceSilentFrames = 0;
            return false;
        }
        voiceSilentFrames++;
        return voiceSilentFrames >= Math.max(1, voiceSilenceResetFrames);
    }

    int voiceSilentFrames() {
        return voiceSilentFrames;
    }
}
