package com.hassan.chatfast.nearby;

/** IMA-ADPCM codec: 16-bit PCM -> 4-bit nibbles. 16 kHz mono = 64 kbps. */
final class Adpcm {
    private static final int[] STEP = {
        7, 8, 9, 10, 11, 12, 13, 14, 16, 17, 19, 21, 23, 25, 28, 31, 34, 37, 41, 45,
        50, 55, 60, 66, 73, 80, 88, 97, 107, 118, 130, 143, 157, 173, 190, 209, 230,
        253, 279, 307, 337, 371, 408, 449, 494, 544, 598, 658, 724, 796, 876, 963,
        1060, 1166, 1282, 1411, 1552, 1707, 1878, 2066, 2272, 2499, 2749, 3024, 3327,
        3660, 4026, 4428, 4871, 5358, 5894, 6484, 7132, 7845, 8630, 9493, 10442,
        11487, 12635, 13899, 15289, 16818, 18500, 20350, 22385, 24623, 27086, 29794,
        32767
    };
    private static final int[] INDEX = {-1, -1, -1, -1, 2, 4, 6, 8};

    private int pred, index;

    private int step(int nibble) {
        int diff = STEP[index] >> 3;
        if ((nibble & 4) != 0) diff += STEP[index];
        if ((nibble & 2) != 0) diff += STEP[index] >> 1;
        if ((nibble & 1) != 0) diff += STEP[index] >> 2;
        pred += (nibble & 8) != 0 ? -diff : diff;
        pred = Math.max(-32768, Math.min(32767, pred));
        index = Math.max(0, Math.min(88, index + INDEX[nibble & 7]));
        return pred;
    }

    /** Encodes samples into packed nibbles (2 samples per byte). */
    byte[] encode(short[] samples, int count) {
        byte[] out = new byte[(count + 1) / 2];
        for (int i = 0; i < count; i++) {
            int diff = samples[i] - pred;
            int nibble = diff < 0 ? 8 : 0;
            diff = Math.abs(diff);
            int step = STEP[index];
            if (diff >= step) { nibble |= 4; diff -= step; }
            if (diff >= step >> 1) { nibble |= 2; diff -= step >> 1; }
            if (diff >= step >> 2) nibble |= 1;
            step(nibble);
            if ((i & 1) == 0) out[i / 2] = (byte) (nibble << 4);
            else out[i / 2] |= (byte) nibble;
        }
        return out;
    }

    /** Decodes packed nibbles back to PCM samples. */
    short[] decode(byte[] data) {
        short[] out = new short[data.length * 2];
        for (int i = 0; i < out.length; i++) {
            int nibble = (i & 1) == 0 ? (data[i / 2] >> 4) & 15 : data[i / 2] & 15;
            out[i] = (short) step(nibble);
        }
        return out;
    }
}
