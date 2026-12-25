package com.limelight.binding.input;

import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.net.wifi.WifiInfo;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.Environment;
import android.os.SystemClock;
import android.provider.MediaStore;
import android.view.InputEvent;

import androidx.annotation.RequiresApi;

import com.limelight.LimeLog;
import com.limelight.nvstream.jni.MoonBridge;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Measures each stage between a gamepad event and the matching picture on screen, and writes
 * one CSV line per second to Download/ArtemisDorian.
 *
 * Not visible from here: the gamepad's own Bluetooth/USB link and the game's reaction time.
 */
public final class LatencyTracker {
    private static final String DIRECTORY = "ArtemisDorian";
    private static final long MAX_ACTIVE_GAP_MS = 1000;
    private static final int MAX_FILES = 30;

    private static final class Stat {
        private long count, sum, max;

        void add(long value) {
            if (value < 0) {
                return;
            }
            count++;
            sum += value;
            max = Math.max(max, value);
        }

        // Average in milliseconds, or -1 without samples
        float avg(float unitsPerMs) {
            return count == 0 ? -1 : sum / unitsPerMs / count;
        }

        float max(float unitsPerMs) {
            return count == 0 ? -1 : max / unitsPerMs;
        }

        void clear() {
            count = sum = max = 0;
        }
    }

    /** Results for the last window, in milliseconds. -1 means that nothing was measured. */
    public static final class Sample {
        public float inputAvg, inputMax, sendAvg, sendMax, screenAvg, screenMax, total;
    }

    private static final Object lock = new Object();
    private static final Stat input = new Stat();
    private static final Stat inputGap = new Stat();
    private static final Stat receive = new Stat();
    private static final Stat decode = new Stat();
    private static final Stat screen = new Stat();
    private static long lastInputTimeMs;
    private static boolean enabled;

    private static Context appContext;
    private static ExecutorService writerThread;
    private static Writer writer; // Only used on writerThread

    private LatencyTracker() {}

    public static void start(Context context, final String configuration) {
        synchronized (lock) {
            if (enabled) {
                return;
            }
            clearLocked();
            lastInputTimeMs = 0;
            appContext = context.getApplicationContext();
            writerThread = Executors.newSingleThreadExecutor();
            enabled = true;
            writerThread.execute(() -> openFile(configuration));
        }
    }

    public static void stop() {
        synchronized (lock) {
            if (!enabled) {
                return;
            }
            enabled = false;
            writerThread.execute(LatencyTracker::closeFile);
            writerThread.shutdown();
            writerThread = null;
        }
    }

    /** Call when a gamepad event reaches the app, before processing it. */
    public static void onGamepadEvent(InputEvent event) {
        synchronized (lock) {
            if (!enabled) {
                return;
            }
            long eventTimeMs = event.getEventTime();
            input.add(SystemClock.uptimeMillis() - eventTimeMs);

            // Longer pauses just mean that nobody touched the gamepad
            long gap = eventTimeMs - lastInputTimeMs;
            if (lastInputTimeMs != 0 && gap < MAX_ACTIVE_GAP_MS) {
                inputGap.add(gap);
            }
            lastInputTimeMs = eventTimeMs;
        }
    }

    public static void onFrameReceived(long receiveDurationUs) {
        synchronized (lock) {
            if (enabled) {
                receive.add(receiveDurationUs);
            }
        }
    }

    public static void onFrameDecoded(long decodeDurationNs) {
        synchronized (lock) {
            if (enabled) {
                decode.add(decodeDurationNs / 1000);
            }
        }
    }

    /** Time from the last network packet of a frame until the frame is on screen. */
    public static void onFrameDisplayed(long durationNs) {
        synchronized (lock) {
            if (enabled) {
                screen.add(durationNs / 1000);
            }
        }
    }

    /** Ends the current one-second window, logs it and returns the values for the overlay. */
    public static Sample finishWindow(long rttInfo, float hostAvgMs, float hostMaxMs,
                                      float receivedFps, float renderedFps, float lossPercent) {
        synchronized (lock) {
            if (!enabled) {
                return null;
            }

            long sendInfo = MoonBridge.getControllerSendStats();
            int rttMs = rttInfo == -1 ? -1 : (int) (rttInfo >> 32);
            int rttVarianceMs = rttInfo == -1 ? -1 : (int) rttInfo;

            Sample s = new Sample();
            s.inputAvg = input.avg(1);
            s.inputMax = input.max(1);
            s.sendAvg = sendInfo == -1 ? -1 : (sendInfo >>> 32) / 1000f;
            s.sendMax = sendInfo == -1 ? -1 : (sendInfo & 0xFFFFFFFFL) / 1000f;
            // Some decoders never report displayed frames: fall back to the decoding time
            s.screenAvg = screen.count > 0 ? screen.avg(1000) : decode.avg(1000);
            s.screenMax = screen.count > 0 ? screen.max(1000) : decode.max(1000);
            s.total = positive(s.inputAvg) + positive(s.sendAvg) + positive(rttMs) +
                    positive(hostAvgMs) + positive(receive.avg(1000)) + positive(s.screenAvg);

            final StringBuilder line = new StringBuilder(
                    new SimpleDateFormat("HH:mm:ss", Locale.US).format(new Date()));
            line.append(';').append(input.count);
            append(line, s.inputAvg, s.inputMax, inputGap.max(1), s.sendAvg, s.sendMax,
                    rttMs, rttVarianceMs, hostAvgMs, hostMaxMs,
                    receive.avg(1000), receive.max(1000), decode.avg(1000), decode.max(1000),
                    screen.avg(1000), screen.max(1000), s.total,
                    receivedFps, renderedFps, lossPercent);
            clearLocked();

            writerThread.execute(() -> writeLine(line.append(wifiState()).append('\n').toString()));
            return s;
        }
    }

    private static float positive(float value) {
        return Math.max(0, value);
    }

    private static void append(StringBuilder line, float... values) {
        for (float value : values) {
            line.append(';');
            if (value >= 0) {
                // Semicolons and decimal commas open correctly in a French spreadsheet
                line.append(String.format(Locale.FRANCE, "%.1f", value));
            }
        }
    }

    private static void clearLocked() {
        input.clear();
        inputGap.clear();
        receive.clear();
        decode.clear();
        screen.clear();
    }

    @SuppressWarnings("deprecation")
    private static String wifiState() {
        try {
            WifiManager wifi = (WifiManager) appContext.getSystemService(Context.WIFI_SERVICE);
            WifiInfo info = wifi.getConnectionInfo();
            return ";" + info.getFrequency() + ";" + info.getRssi() + ";" + info.getLinkSpeed();
        } catch (RuntimeException e) {
            return ";;;";
        }
    }

    private static void openFile(String configuration) {
        String name = "latence-" + new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(new Date()) + ".csv";
        try {
            OutputStream stream;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ContentValues values = new ContentValues();
                values.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
                values.put(MediaStore.MediaColumns.MIME_TYPE, "text/csv");
                values.put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/" + DIRECTORY);
                ContentResolver resolver = appContext.getContentResolver();
                deleteOldFiles(resolver);
                Uri uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
                stream = uri == null ? null : resolver.openOutputStream(uri);
            } else {
                stream = new FileOutputStream(new File(appContext.getExternalFilesDir(null), name));
            }
            if (stream == null) {
                throw new IOException("No output stream");
            }

            writer = new OutputStreamWriter(stream, StandardCharsets.UTF_8);
            // The byte order mark makes spreadsheets read the accents correctly
            writeLine("\uFEFF" + configuration + "\n" +
                    "heure;evenements_manette;manette_moy_ms;manette_max_ms;ecart_max_ms;" +
                    "envoi_moy_ms;envoi_max_ms;reseau_ar_ms;reseau_variance_ms;" +
                    "pc_moy_ms;pc_max_ms;reception_moy_ms;reception_max_ms;" +
                    "decodage_moy_ms;decodage_max_ms;ecran_moy_ms;ecran_max_ms;total_estime_ms;" +
                    "images_recues_s;images_affichees_s;perte_pct;wifi_mhz;wifi_dbm;wifi_mbps\n");
        } catch (IOException | RuntimeException e) {
            LimeLog.warning("Unable to create the latency log: " + e);
            writer = null;
        }
    }

    // Logs are written for every stream, so only keep the most recent ones
    @RequiresApi(Build.VERSION_CODES.Q)
    private static void deleteOldFiles(ContentResolver resolver) {
        Uri downloads = MediaStore.Downloads.EXTERNAL_CONTENT_URI;
        try (Cursor cursor = resolver.query(downloads, new String[]{MediaStore.MediaColumns._ID},
                MediaStore.MediaColumns.OWNER_PACKAGE_NAME + "=? AND " +
                        MediaStore.MediaColumns.DISPLAY_NAME + " LIKE 'latence-%'",
                new String[]{appContext.getPackageName()},
                MediaStore.MediaColumns.DISPLAY_NAME + " DESC")) {
            if (cursor == null) {
                return;
            }
            cursor.moveToPosition(MAX_FILES - 2);
            while (cursor.moveToNext()) {
                resolver.delete(ContentUris.withAppendedId(downloads, cursor.getLong(0)), null, null);
            }
        } catch (RuntimeException e) {
            LimeLog.warning("Unable to clean up the latency logs: " + e);
        }
    }

    private static void writeLine(String line) {
        if (writer == null) {
            return;
        }
        try {
            writer.write(line);
            writer.flush();
        } catch (IOException e) {
            LimeLog.warning("Unable to write the latency log: " + e);
            closeFile();
        }
    }

    private static void closeFile() {
        if (writer != null) {
            try {
                writer.close();
            } catch (IOException ignored) {
            }
            writer = null;
        }
    }
}
