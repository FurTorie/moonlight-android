package com.limelight.binding.video;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Arrays;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * Wire format of the camera connection. The host documents it in client_camera_protocol.h.
 */
class CameraProtocol {
    static final int PORT_OFFSET = 13;
    private static final byte[] MAGIC = {'V', 'P', 'C', 'A', 'M', 1, 0, 0};
    private static final int ID_SIZE = 8;
    private static final int NONCE_SIZE = 6;
    private static final int KEY_SIZE = 16;
    private static final int TAG_SIZE = 16;
    static final int HEADER_SIZE = 4;

    private final byte[] id;
    private final SecretKeySpec key;
    private final byte[] nonce;
    private int counter;

    CameraProtocol(byte[] sessionKey) throws GeneralSecurityException {
        this(sessionKey, new byte[NONCE_SIZE]);
        new SecureRandom().nextBytes(nonce);
    }

    CameraProtocol(byte[] sessionKey, byte[] nonce) throws GeneralSecurityException {
        this.id = Arrays.copyOf(derive("VibepolloCameraId", sessionKey), ID_SIZE);
        this.key = new SecretKeySpec(derive("VibepolloCameraKey", sessionKey), 0, KEY_SIZE, "AES");
        this.nonce = nonce;
    }

    private static byte[] derive(String label, byte[] sessionKey) throws GeneralSecurityException {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        digest.update(label.getBytes(StandardCharsets.US_ASCII));
        return digest.digest(sessionKey);
    }

    byte[] greeting() {
        return ByteBuffer.allocate(MAGIC.length + ID_SIZE + NONCE_SIZE).put(MAGIC).put(id).put(nonce).array();
    }

    /** @param plaintext HEADER_SIZE bytes to fill in, followed by an H.264 access unit */
    byte[] encrypt(byte[] plaintext, int rotation) throws GeneralSecurityException {
        plaintext[0] = 1;
        plaintext[1] = (byte) rotation;
        plaintext[2] = plaintext[3] = 0;

        byte[] iv = ByteBuffer.allocate(12).put(nonce).putShort((short) 0).putInt(counter++).array();
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(TAG_SIZE * 8, iv));
        byte[] encrypted = cipher.doFinal(plaintext);

        // Java appends the tag, while the host expects it first
        int length = encrypted.length - TAG_SIZE;
        return ByteBuffer.allocate(4 + encrypted.length)
                .putInt(encrypted.length)
                .put(encrypted, length, TAG_SIZE)
                .put(encrypted, 0, length)
                .array();
    }
}
