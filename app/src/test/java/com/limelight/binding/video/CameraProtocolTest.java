package com.limelight.binding.video;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;

import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;

public class CameraProtocolTest {
    private static String hex(byte[] data) {
        StringBuilder text = new StringBuilder();
        for (byte value : data) {
            text.append(String.format("%02x", value));
        }
        return text.toString();
    }

    private static byte[] bytes(String hex) {
        byte[] data = new byte[hex.length() / 2];
        for (int i = 0; i < data.length; i++) {
            data[i] = (byte) Integer.parseInt(hex.substring(2 * i, 2 * i + 2), 16);
        }
        return data;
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
        assertEquals("565043414d020000aba5e559fbe6721701020304050603", hex(protocol.greeting(3)));
        assertEquals("00000019fc361cf1bc0ff22f71f9724de9e2023900d4866014ccf6e2ff", hex(protocol.encryptFrame(frame(), 3, CameraProtocol.BACK)));
        assertEquals("00000014dc8590e00b5d29483c2a204f23becc072c493a56", hex(protocol.encryptAlive()));

        DataInputStream input = new DataInputStream(new ByteArrayInputStream(bytes(
                "00000014fccfedc467e8435b136198684ae5169722863ded00000014928dc884c27d765b37bc35f630303843f08dbdc5")));
        assertEquals(1 << CameraProtocol.BACK, protocol.readDemand(input));
        assertEquals(0, protocol.readDemand(input));
    }

    /** Nobody on the network may turn a camera on. */
    @Test
    public void rejectsForgedDemand() throws Exception {
        byte[] key = new byte[16];
        for (int i = 0; i < key.length; i++) {
            key[i] = (byte) i;
        }
        CameraProtocol protocol = new CameraProtocol(key, new byte[]{1, 2, 3, 4, 5, 6});
        byte[] message = bytes("00000014fccfedc467e8435b136198684ae5169722863ded");
        message[message.length - 3] ^= 1;
        assertThrows(GeneralSecurityException.class, () -> protocol.readDemand(new DataInputStream(new ByteArrayInputStream(message))));
    }
}
