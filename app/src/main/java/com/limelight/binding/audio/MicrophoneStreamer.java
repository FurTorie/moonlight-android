package com.limelight.binding.audio;

import android.annotation.SuppressLint;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import android.media.audiofx.AcousticEchoCanceler;
import android.media.audiofx.NoiseSuppressor;
import android.os.Process;

import com.limelight.LimeLog;
import com.limelight.nvstream.jni.MoonBridge;

/**
 * Captures the device microphone and sends it to the host while a stream is running.
 * <p>
 * Packets are unreliable and sent from a dedicated thread, so a slow network drops
 * a bit of voice instead of delaying gamepad input.
 */
public class MicrophoneStreamer {
    private static final int SAMPLE_RATE = 48000;
    // 20 ms: the shortest duration where Opus can embed error correction efficiently
    private static final int FRAME_SAMPLES = SAMPLE_RATE / 50;

    public interface Listener {
        /** Called from the capture thread if the microphone can't be used. */
        void onMicrophoneFailed();
    }

    private final Listener listener;
    private volatile boolean running;
    private Thread thread;

    public MicrophoneStreamer(Listener listener) {
        this.listener = listener;
    }

    public static boolean isSupportedByHost() {
        return (MoonBridge.getHostFeatureFlags() & MoonBridge.LI_FF_CLIENT_MICROPHONE) != 0;
    }

    public synchronized boolean isRunning() {
        return running;
    }

    /** The caller must hold RECORD_AUDIO. */
    public synchronized void start() {
        if (running) {
            return;
        }
        stop();
        running = true;
        thread = new Thread(this::capture, "Microphone");
        thread.start();
    }

    /** Returns once nothing is sent anymore, so the connection can be closed safely. */
    public synchronized void stop() {
        running = false;
        if (thread != null) {
            boolean interrupted = false;
            while (thread.isAlive()) {
                try {
                    thread.join();
                } catch (InterruptedException e) {
                    interrupted = true;
                }
            }
            thread = null;
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    @SuppressLint("MissingPermission")
    private static AudioRecord openRecorder() {
        int minBytes = AudioRecord.getMinBufferSize(SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
        if (minBytes <= 0) {
            return null;
        }
        int bufferBytes = Math.max(minBytes, FRAME_SAMPLES * 2 * 4);

        // VOICE_COMMUNICATION enables the device's echo cancellation. Without it, the host
        // would hear its own sound coming back from the speakers.
        int[] sources = {MediaRecorder.AudioSource.VOICE_COMMUNICATION, MediaRecorder.AudioSource.MIC};
        for (int source : sources) {
            AudioRecord recorder = null;
            try {
                recorder = new AudioRecord(source, SAMPLE_RATE,
                        AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, bufferBytes);
                if (recorder.getState() == AudioRecord.STATE_INITIALIZED) {
                    recorder.startRecording();
                    if (recorder.getRecordingState() == AudioRecord.RECORDSTATE_RECORDING) {
                        return recorder;
                    }
                }
            } catch (IllegalArgumentException | IllegalStateException | SecurityException e) {
                LimeLog.warning("Microphone source " + source + " unavailable: " + e.getMessage());
            }
            if (recorder != null) {
                recorder.release();
            }
        }
        return null;
    }

    private void capture() {
        Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO);

        boolean failed = true;
        AcousticEchoCanceler echoCanceler = null;
        NoiseSuppressor noiseSuppressor = null;
        AudioRecord recorder = openRecorder();
        try {
            if (recorder == null || !MoonBridge.startMicrophone()) {
                return;
            }

            if (AcousticEchoCanceler.isAvailable()) {
                echoCanceler = AcousticEchoCanceler.create(recorder.getAudioSessionId());
                if (echoCanceler != null) {
                    echoCanceler.setEnabled(true);
                }
            }
            if (NoiseSuppressor.isAvailable()) {
                noiseSuppressor = NoiseSuppressor.create(recorder.getAudioSessionId());
                if (noiseSuppressor != null) {
                    noiseSuppressor.setEnabled(true);
                }
            }

            LimeLog.info("Microphone streaming started");
            short[] frame = new short[FRAME_SAMPLES];
            int filled = 0;
            while (running) {
                int read = recorder.read(frame, filled, FRAME_SAMPLES - filled);
                if (read < 0) {
                    LimeLog.warning("Microphone read failed: " + read);
                    return;
                }
                filled += read;
                if (filled == FRAME_SAMPLES) {
                    filled = 0;
                    MoonBridge.sendMicrophoneFrame(frame);
                }
            }
            failed = false;
        } catch (RuntimeException e) {
            // Audio effects throw unchecked exceptions on some devices
            LimeLog.warning("Microphone streaming failed: " + e);
        } finally {
            if (echoCanceler != null) {
                echoCanceler.release();
            }
            if (noiseSuppressor != null) {
                noiseSuppressor.release();
            }
            if (recorder != null) {
                recorder.release();
            }
            MoonBridge.stopMicrophone();
            LimeLog.info("Microphone streaming stopped");

            boolean unexpected = failed && running;
            running = false;
            if (unexpected) {
                listener.onMicrophoneFailed();
            }
        }
    }
}
