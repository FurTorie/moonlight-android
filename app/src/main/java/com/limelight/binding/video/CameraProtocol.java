package com.limelight.binding.video;

import java.io.DataInputStream;
import java.io.IOException;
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
    private static final byte[] MAGIC = {'V', 'P', 'C', 'A', 'M', 2, 0, 0};
    private static final int ID_SIZE = 8;
    private static final int NONCE_SIZE = 6;
    private static final int KEY_SIZE = 16;
    private static final int TAG_SIZE = 16;
    static final int HEADER_SIZE = 4;

    /** Camera indexes. Sets of cameras are bit masks of 1 << index. */
    static final int FRONT = 0;
    static final int BACK = 1;
    static final int CAMERAS = 2;

    private static final byte FRAME = 1;
    private static final byte DEMAND = 2;
    private static final byte ALIVE = 3;

    /** Both directions share a key and a nonce, so the direction is part of the IV. */
    private static final int CLIENT_TO_HOST = 0;
    private static final int HOST_TO_CLIENT = 1;

    private final byte[] id;
    private final SecretKeySpec key;
    private final byte[] nonce;
    private int sent;
    private int received;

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

    byte[] greeting(int cameras) {
        return ByteBuffer.allocate(MAGIC.length + ID_SIZE + NONCE_SIZE + 1).put(MAGIC).put(id).put(nonce).put((byte) cameras).array();
    }

    private byte[] iv(int direction, int counter) {
        return ByteBuffer.allocate(12).put(nonce).put((byte) direction).put((byte) 0).putInt(counter).array();
    }

    /** @param plaintext HEADER_SIZE bytes to fill in, followed by an H.264 access unit */
    byte[] encryptFrame(byte[] plaintext, int rotation, int camera) throws GeneralSecurityException {
        plaintext[0] = FRAME;
        plaintext[1] = (byte) rotation;
        plaintext[2] = (byte) camera;
        plaintext[3] = 0;
        return encrypt(plaintext);
    }

    byte[] encryptAlive() throws GeneralSecurityException {
        return encrypt(new byte[]{ALIVE, 0, 0, 0});
    }

    private byte[] encrypt(byte[] plaintext) throws GeneralSecurityException {
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(TAG_SIZE * 8, iv(CLIENT_TO_HOST, sent++)));
        byte[] encrypted = cipher.doFinal(plaintext);

        // Java appends the tag, while the host expects it first
        int length = encrypted.length - TAG_SIZE;
        return ByteBuffer.allocate(4 + encrypted.length)
                .putInt(encrypted.length)
                .put(encrypted, length, TAG_SIZE)
                .put(encrypted, 0, length)
                .array();
    }

    /** @return the set of cameras that applications on the host are using */
    int readDemand(DataInputStream input) throws IOException, GeneralSecurityException {
        if (input.readInt() != TAG_SIZE + HEADER_SIZE) {
            throw new IOException("Unexpected message size");
        }
        byte[] tag = new byte[TAG_SIZE];
        byte[] encrypted = new byte[HEADER_SIZE + TAG_SIZE];
        input.readFully(tag);
        input.readFully(encrypted, 0, HEADER_SIZE);
        System.arraycopy(tag, 0, encrypted, HEADER_SIZE, TAG_SIZE);

        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(TAG_SIZE * 8, iv(HOST_TO_CLIENT, received++)));
        byte[] plaintext = cipher.doFinal(encrypted);
        if (plaintext[0] != DEMAND) {
            throw new IOException("Unexpected message");
        }
        return plaintext[1];
    }
}
