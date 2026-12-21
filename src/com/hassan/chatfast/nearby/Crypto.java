package com.hassan.chatfast.nearby;

import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.security.spec.ECGenParameterSpec;
import java.security.spec.X509EncodedKeySpec;
import javax.crypto.Cipher;
import javax.crypto.KeyAgreement;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/** Ephemeral ECDH (secp256r1) + HKDF-SHA256 + AES-256-GCM. Fresh keys per session. */
final class Crypto {
    private final KeyPair pair;
    private SecretKeySpec key; // session key after handshake

    Crypto() throws Exception {
        KeyPairGenerator gen = KeyPairGenerator.getInstance("EC");
        gen.initialize(new ECGenParameterSpec("secp256r1"));
        pair = gen.generateKeyPair();
    }

    byte[] publicKey() {
        return pair.getPublic().getEncoded(); // X.509
    }

    /** Completes handshake; returns the safety number both sides compare aloud. */
    String handshake(byte[] peerPublic) throws Exception {
        KeyAgreement agree = KeyAgreement.getInstance("ECDH");
        agree.init(pair.getPrivate());
        agree.doPhase(KeyFactory.getInstance("EC")
                .generatePublic(new X509EncodedKeySpec(peerPublic)), true);
        byte[] secret = agree.generateSecret();
        key = new SecretKeySpec(hkdf(secret, "ChatFastNearby v1"), "AES");

        // Safety number: hash of both keys in sorted order, as 6 groups of 5 digits.
        byte[] a = publicKey(), b = peerPublic;
        MessageDigest sha = MessageDigest.getInstance("SHA-256");
        if (compare(a, b) > 0) { byte[] t = a; a = b; b = t; }
        sha.update(a); sha.update(b);
        byte[] hash = sha.digest();
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < 6; i++) {
            int n = ((hash[i * 2] & 0xff) << 8 | (hash[i * 2 + 1] & 0xff)) % 100000;
            out.append(String.format("%05d ", n));
        }
        return out.toString().trim();
    }

    /** Encrypts one frame: returns IV(12) || ciphertext+tag. */
    byte[] encrypt(byte[] plain) throws Exception {
        byte[] iv = new byte[12];
        new SecureRandom().nextBytes(iv);
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(128, iv));
        byte[] body = cipher.doFinal(plain);
        byte[] out = new byte[iv.length + body.length];
        System.arraycopy(iv, 0, out, 0, iv.length);
        System.arraycopy(body, 0, out, iv.length, body.length);
        return out;
    }

    byte[] decrypt(byte[] frame) throws Exception {
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE, key,
                new GCMParameterSpec(128, frame, 0, 12));
        return cipher.doFinal(frame, 12, frame.length - 12);
    }

    // HKDF-SHA256, 32-byte output, zero salt.
    private static byte[] hkdf(byte[] ikm, String info) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(new byte[32], "HmacSHA256"));
        byte[] prk = mac.doFinal(ikm);
        mac.init(new SecretKeySpec(prk, "HmacSHA256"));
        mac.update(info.getBytes(StandardCharsets.UTF_8));
        mac.update((byte) 1);
        return mac.doFinal();
    }

    private static int compare(byte[] a, byte[] b) {
        for (int i = 0; i < Math.min(a.length, b.length); i++) {
            int d = (a[i] & 0xff) - (b[i] & 0xff);
            if (d != 0) return d;
        }
        return a.length - b.length;
    }
}
