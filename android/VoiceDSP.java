package local.phonemic;

/** Read little-endian signed PCM16 and measure the input peak. Never modify the capture buffer. */
final class VoiceDSP {
    static int unpack(byte[] raw, short[] pcm) {
        int peak = 0;
        for (int i = 0; i < pcm.length; i++) {
            short sample = (short) ((raw[2*i] & 255) | (raw[2*i+1] << 8));
            pcm[i] = sample;
            peak = Math.max(peak, Math.abs((int)sample));
        }
        return peak;
    }
}
