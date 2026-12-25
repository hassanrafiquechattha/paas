package com.hassan.paas;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/** JVM tests for the pure logic (no Android): crypto + ADPCM.
 *  Run: javac -d /tmp/paas-test src/com/hassan/paas/Crypto.java \
 *       src/com/hassan/paas/Adpcm.java tests/PaasTest.java \
 *       && java -cp /tmp/paas-test com.hassan.paas.PaasTest */
public class PaasTest {
    private static void check(boolean ok, String name) {
        if (!ok) throw new AssertionError("FAIL: " + name);
        System.out.println("ok - " + name);
    }

    public static void main(String[] args) throws Exception {
        Crypto a = new Crypto(), b = new Crypto();
        String safetyA = a.handshake(b.publicKey());
        String safetyB = b.handshake(a.publicKey());
        check(safetyA.equals(safetyB), "safety numbers match both sides");

        byte[] msg = "salam, ye encrypted hai".getBytes(StandardCharsets.UTF_8);
        byte[] frame = a.encrypt(msg);
        check(Arrays.equals(b.decrypt(frame), msg), "encrypt/decrypt roundtrip");
        check(!Arrays.equals(a.encrypt(msg), frame), "fresh IV per frame");

        byte[] tampered = frame.clone();
        tampered[tampered.length - 1] ^= 1;
        boolean rejected = false;
        try { b.decrypt(tampered); } catch (Exception e) { rejected = true; }
        check(rejected, "tampered frame rejected by GCM tag");

        Adpcm enc = new Adpcm(), dec = new Adpcm();
        short[] pcm = new short[480];
        for (int i = 0; i < pcm.length; i++) {
            pcm[i] = (short) (8000 * Math.sin(i / 8.0));
        }
        byte[] packed = enc.encode(pcm, pcm.length);
        check(packed.length == 240, "ADPCM packs 480 samples into 240 bytes");
        short[] back = dec.decode(packed);
        long err = 0;
        for (int i = 0; i < pcm.length; i++) err += Math.abs(pcm[i] - back[i]);
        check(back.length == 480 && err / pcm.length < 1500,
                "ADPCM decode close to original (mean err " + err / pcm.length + ")");
        System.out.println("ALL PASS");
    }
}
