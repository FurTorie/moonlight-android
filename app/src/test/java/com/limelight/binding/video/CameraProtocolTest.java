package com.limelight.binding.video;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

import java.nio.charset.StandardCharsets;

public class CameraProtocolTest {
    private static String hex(byte[] data) {
        StringBuilder text = new StringBuilder();
        for (byte value : data) {
            text.append(String.format("%02x", value));
        }
        return text.toString();
    }

    private static byte[] frame() {
        return "....frame".getBytes(StandardCharsets.US_ASCII);
    }

    /** Expected values come from an independent implementation of client_camera_protocol.h. */
    @Test
    public void matchesTheHostFormat() throws Exception {
        byte[] key = new byte[16];
        for (int i = 0; i < key.length; i++) {
            key[i] = (byte) i;
        }
        CameraProtocol protocol = new CameraProtocol(key, new byte[]{1, 2, 3, 4, 5, 6});
        assertEquals("565043414d010000aba5e559fbe67217010203040506", hex(protocol.greeting()));
        assertEquals("00000019709f2edbb96808f1ee5eb59c8b5654d600d4876014ccf6e2ff", hex(protocol.encrypt(frame(), 3)));
        assertEquals("000000191246a1014973f68f1c6df5a6ce6b842c2e4a3a561aac483727", hex(protocol.encrypt(frame(), 3)));
    }
}
