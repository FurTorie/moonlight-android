package com.limelight.binding.input;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.os.SystemClock;
import android.view.KeyEvent;

import androidx.test.core.app.ApplicationProvider;

import com.limelight.nvstream.jni.MoonBridge;

import org.junit.After;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.Implementation;
import org.robolectric.annotation.Implements;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.Duration;
import java.util.List;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28, application = android.app.Application.class, shadows = LatencyTrackerTest.ShadowBridge.class)
public class LatencyTrackerTest {
    @Implements(MoonBridge.class)
    public static class ShadowBridge {
        @Implementation
        protected static void __staticInitializer__() {}

        @Implementation
        protected static long getControllerSendStats() {
            return (2000L << 32) | 5000L;
        }
    }

    private final Context context = ApplicationProvider.getApplicationContext();

    @After
    public void tearDown() {
        LatencyTracker.stop();
    }

    private static KeyEvent eventAgedBy(long ms) {
        long now = SystemClock.uptimeMillis();
        return new KeyEvent(now - ms, now - ms, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BUTTON_A, 0);
    }

    private static LatencyTracker.Sample finish() {
        return LatencyTracker.finishWindow((8L << 32) | 1, 3f, 4f, 120f, 118f, 0f);
    }

    @Test
    public void ignoresEventsUntilStarted() {
        LatencyTracker.onGamepadEvent(eventAgedBy(10));
        assertNull(finish());
    }

    @Test
    public void addsUpStagesAndKeepsVeryLongDelays() throws Exception {
        org.robolectric.shadows.ShadowSystemClock.advanceBy(Duration.ofSeconds(10));
        LatencyTracker.start(context, "test");
        LatencyTracker.onGamepadEvent(eventAgedBy(4));
        LatencyTracker.onGamepadEvent(eventAgedBy(8));
        LatencyTracker.onFrameReceived(5_000);
        LatencyTracker.onFrameDecoded(10_000_000L);
        LatencyTracker.onFrameDisplayed(1_500_000_000L);

        LatencyTracker.Sample sample = finish();
        assertNotNull(sample);
        assertEquals(6f, sample.inputAvg, 0.01f);
        assertEquals(8f, sample.inputMax, 0.01f);
        assertEquals(2f, sample.sendAvg, 0.01f);
        assertEquals(5f, sample.sendMax, 0.01f);
        assertEquals(1500f, sample.screenMax, 0.01f);
        // 6 input + 2 send + 8 network + 3 host + 5 receive + 1500 screen
        assertEquals(1524f, sample.total, 0.01f);

        // The next window starts empty and falls back to the decoding time
        LatencyTracker.onFrameDecoded(12_000_000L);
        sample = finish();
        assertEquals(-1f, sample.inputAvg, 0f);
        assertEquals(12f, sample.screenAvg, 0.01f);

        LatencyTracker.stop();
        File[] files = null;
        List<String> lines = null;
        for (int i = 0; i < 50 && (lines == null || lines.size() < 4); i++) {
            Thread.sleep(20);
            files = context.getExternalFilesDir(null).listFiles((dir, name) -> name.startsWith("latence-"));
            if (files != null && files.length == 1) {
                lines = Files.readAllLines(files[0].toPath(), StandardCharsets.UTF_8);
            }
        }
        assertNotNull(lines);
        assertEquals(4, lines.size());
        int columns = lines.get(1).split(";", -1).length;
        assertEquals(columns, lines.get(2).split(";", -1).length);
        assertEquals(columns, lines.get(3).split(";", -1).length);
        assertTrue(lines.get(2), lines.get(2).contains(";1500,0;1524,0;"));
    }
}
