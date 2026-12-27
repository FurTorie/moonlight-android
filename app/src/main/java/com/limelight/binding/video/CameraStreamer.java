package com.limelight.binding.video;

import android.annotation.SuppressLint;
import android.content.Context;
import android.hardware.camera2.CameraAccessException;
import android.hardware.camera2.CameraCaptureSession;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraDevice;
import android.hardware.camera2.CameraManager;
import android.hardware.camera2.CaptureRequest;
import android.hardware.camera2.params.StreamConfigurationMap;
import android.hardware.display.DisplayManager;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaFormat;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.util.Range;
import android.util.Size;
import android.view.Display;
import android.view.Surface;

import androidx.annotation.NonNull;

import com.limelight.LimeLog;
import com.limelight.nvstream.jni.MoonBridge;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.security.GeneralSecurityException;
import java.util.Collections;

/**
 * Sends the device camera to the host, which shows it as a webcam.
 * <p>
 * It uses its own connection, so that camera traffic never delays gamepad input.
 */
public class CameraStreamer {
    private static final Size PREFERRED_SIZE = new Size(1280, 720);
    private static final int FPS = 30;
    private static final int BITRATE = 4_000_000;
    private static final int TIMEOUT_MS = 5000;

    public interface Listener {
        /** Called from a background thread if the camera stops by itself. */
        void onCameraFailed();
    }

    private final Context context;
    private final Listener listener;
    private final String host;
    private final int port;
    private final byte[] sessionKey;

    private volatile Session session;
    private Session previous;
    private boolean front = true;

    public CameraStreamer(Context context, Listener listener, String host, int httpPort, byte[] sessionKey) {
        this.context = context;
        this.listener = listener;
        this.host = host;
        this.port = httpPort + CameraProtocol.PORT_OFFSET;
        this.sessionKey = sessionKey;
    }

    public static boolean isSupportedByHost() {
        return (MoonBridge.getHostFeatureFlags() & MoonBridge.LI_FF_CLIENT_CAMERA) != 0;
    }

    public boolean isRunning() {
        return session != null;
    }

    /** The caller must hold the CAMERA permission. */
    public synchronized void start() {
        if (session == null) {
            session = new Session(front, previous);
            previous = session;
            session.start();
        }
    }

    public synchronized void stop() {
        Session stopping = session;
        session = null;
        if (stopping != null) {
            stopping.requestStop();
        }
    }

    public synchronized void switchCamera() {
        front = !front;
        if (session != null) {
            stop();
            start();
        }
    }

    private synchronized void onEnded(Session ended) {
        if (session == ended) {
            session = null;
            listener.onCameraFailed();
        }
    }

    /** One camera, encoder and connection. All of them are released by its own thread. */
    private class Session extends Thread {
        private final boolean wantFront;
        private Session predecessor;
        private final Object lock = new Object();
        private volatile boolean stopping;
        private volatile Socket socket;
        private CameraDevice camera;
        private boolean cameraFailed;
        private int sensorOrientation;
        private boolean facingFront;

        Session(boolean wantFront, Session predecessor) {
            super("Camera");
            this.predecessor = predecessor;
            this.wantFront = wantFront;
        }

        void requestStop() {
            stopping = true;
            interrupt();
            // Closing is the only way to interrupt a blocked write
            Socket current = socket;
            if (current != null) {
                new Thread(() -> close(current)).start();
            }
        }

        private void close(Socket target) {
            try {
                target.close();
            } catch (IOException ignored) {}
        }

        @Override
        public void run() {
            HandlerThread cameraThread = new HandlerThread("CameraCallbacks");
            cameraThread.start();
            MediaCodec encoder = null;
            Surface surface = null;
            try {
                if (predecessor != null) {
                    // Android opens one camera at a time on many devices
                    predecessor.join(TIMEOUT_MS);
                    predecessor = null;
                }
                CameraProtocol protocol = new CameraProtocol(sessionKey);
                Socket connection = new Socket();
                socket = connection;
                if (stopping) {
                    return;
                }
                // Little buffering: on a slow network the encoder waits and skips pictures
                // instead of falling behind.
                connection.setSendBufferSize(128 * 1024);
                connection.setTcpNoDelay(true);
                connection.setSoTimeout(TIMEOUT_MS);
                connection.connect(new InetSocketAddress(host, port), TIMEOUT_MS);
                connection.getOutputStream().write(protocol.greeting());
                if (connection.getInputStream().read() != 1) {
                    throw new IOException("The host refused the camera");
                }

                CameraManager manager = (CameraManager) context.getSystemService(Context.CAMERA_SERVICE);
                String id = findCamera(manager);
                Size size = chooseSize(manager.getCameraCharacteristics(id));

                MediaFormat format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, size.getWidth(), size.getHeight());
                format.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface);
                format.setInteger(MediaFormat.KEY_BIT_RATE, BITRATE);
                format.setInteger(MediaFormat.KEY_FRAME_RATE, FPS);
                format.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 2);
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                    format.setInteger(MediaFormat.KEY_PRIORITY, 0);
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    format.setInteger(MediaFormat.KEY_MAX_B_FRAMES, 0);
                }
                encoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC);
                encoder.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
                surface = encoder.createInputSurface();
                encoder.start();

                openCamera(manager, id, surface, new Handler(cameraThread.getLooper()));
                LimeLog.info("Camera streaming started: " + size + (facingFront ? " front" : " back"));
                send(encoder, protocol);
            } catch (InterruptedException ignored) {
                // Asked to stop
            } catch (IOException | GeneralSecurityException | CameraAccessException | RuntimeException e) {
                // Camera and codec drivers throw all kinds of unchecked exceptions
                if (!stopping) {
                    LimeLog.warning("Camera streaming failed: " + e);
                }
            } finally {
                synchronized (lock) {
                    stopping = true;
                    if (camera != null) {
                        camera.close();
                        camera = null;
                    }
                }
                if (encoder != null) {
                    try {
                        encoder.stop();
                    } catch (IllegalStateException ignored) {}
                    encoder.release();
                }
                if (surface != null) {
                    surface.release();
                }
                if (socket != null) {
                    close(socket);
                }
                cameraThread.quitSafely();
                LimeLog.info("Camera streaming stopped");
                onEnded(this);
            }
        }

        private String findCamera(CameraManager manager) throws CameraAccessException, IOException {
            String fallback = null;
            for (String id : manager.getCameraIdList()) {
                Integer facing = manager.getCameraCharacteristics(id).get(CameraCharacteristics.LENS_FACING);
                if (facing != null && facing == (wantFront ? CameraCharacteristics.LENS_FACING_FRONT : CameraCharacteristics.LENS_FACING_BACK)) {
                    return id;
                }
                if (fallback == null) {
                    fallback = id;
                }
            }
            if (fallback == null) {
                throw new IOException("No camera");
            }
            return fallback;
        }

        private Size chooseSize(CameraCharacteristics characteristics) throws IOException {
            Integer orientation = characteristics.get(CameraCharacteristics.SENSOR_ORIENTATION);
            sensorOrientation = orientation != null ? orientation : 0;
            Integer facing = characteristics.get(CameraCharacteristics.LENS_FACING);
            facingFront = facing != null && facing == CameraCharacteristics.LENS_FACING_FRONT;

            StreamConfigurationMap map = characteristics.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);
            Size[] sizes = map != null ? map.getOutputSizes(MediaCodec.class) : null;
            if (sizes == null || sizes.length == 0) {
                throw new IOException("This camera can't record");
            }
            long wanted = (long) PREFERRED_SIZE.getWidth() * PREFERRED_SIZE.getHeight();
            Size best = null;
            long bestDistance = Long.MAX_VALUE;
            for (Size size : sizes) {
                if (size.equals(PREFERRED_SIZE)) {
                    return size;
                }
                long distance = Math.abs((long) size.getWidth() * size.getHeight() - wanted);
                if (size.getWidth() <= 1920 && size.getHeight() <= 1088 && distance < bestDistance) {
                    best = size;
                    bestDistance = distance;
                }
            }
            if (best == null) {
                throw new IOException("No usable camera size");
            }
            return best;
        }

        @SuppressLint("MissingPermission")
        private void openCamera(CameraManager manager, String id, Surface surface, Handler handler)
                throws CameraAccessException, InterruptedException, IOException {
            manager.openCamera(id, new CameraDevice.StateCallback() {
                @Override
                public void onOpened(@NonNull CameraDevice device) {
                    synchronized (lock) {
                        if (stopping) {
                            device.close();
                            return;
                        }
                        camera = device;
                        lock.notifyAll();
                    }
                }

                @Override
                public void onDisconnected(@NonNull CameraDevice device) {
                    fail(device, "taken by another application");
                }

                @Override
                public void onError(@NonNull CameraDevice device, int error) {
                    fail(device, "error " + error);
                }
            }, handler);

            CameraDevice device;
            synchronized (lock) {
                long deadline = System.nanoTime() + TIMEOUT_MS * 1_000_000L;
                while (camera == null && !cameraFailed) {
                    long left = (deadline - System.nanoTime()) / 1_000_000;
                    if (left <= 0) {
                        break;
                    }
                    lock.wait(left);
                }
                device = camera;
            }
            if (device == null) {
                throw new IOException("The camera didn't open");
            }

            CaptureRequest.Builder request = device.createCaptureRequest(CameraDevice.TEMPLATE_RECORD);
            request.addTarget(surface);
            request.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, chooseFps(manager.getCameraCharacteristics(id)));
            device.createCaptureSession(Collections.singletonList(surface), new CameraCaptureSession.StateCallback() {
                @Override
                public void onConfigured(@NonNull CameraCaptureSession captureSession) {
                    try {
                        captureSession.setRepeatingRequest(request.build(), null, handler);
                    } catch (CameraAccessException | IllegalStateException e) {
                        fail(null, e.toString());
                    }
                }

                @Override
                public void onConfigureFailed(@NonNull CameraCaptureSession captureSession) {
                    fail(null, "configuration refused");
                }
            }, handler);
        }

        private void fail(CameraDevice device, String reason) {
            synchronized (lock) {
                if (!stopping) {
                    LimeLog.warning("Camera lost: " + reason);
                }
                if (device != null) {
                    device.close();
                }
                cameraFailed = true;
                lock.notifyAll();
            }
        }

        private Range<Integer> chooseFps(CameraCharacteristics characteristics) {
            Range<Integer> best = null;
            Range<Integer>[] ranges = characteristics.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES);
            if (ranges != null) {
                for (Range<Integer> range : ranges) {
                    // A low minimum lets the camera expose longer in a dark room
                    if (range.getUpper() == FPS && (best == null || range.getLower() < best.getLower())) {
                        best = range;
                    }
                }
            }
            return best != null ? best : new Range<>(FPS, FPS);
        }

        /** Clockwise quarter turns that make the picture upright on the host. */
        private int uprightRotation() {
            // Read for every picture: turning the device upside down triggers no configuration change
            Display display = ((DisplayManager) context.getSystemService(Context.DISPLAY_SERVICE)).getDisplay(Display.DEFAULT_DISPLAY);
            int device = display != null ? display.getRotation() * 90 : 0;
            int degrees = facingFront ? sensorOrientation + device : sensorOrientation - device + 360;
            return degrees / 90 % 4;
        }

        private void send(MediaCodec encoder, CameraProtocol protocol) throws IOException, GeneralSecurityException, InterruptedException {
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            byte[] parameterSets = new byte[0];
            boolean started = false;
            long lastFrame = System.nanoTime();
            while (!stopping) {
                if (Thread.interrupted()) {
                    throw new InterruptedException();
                }
                synchronized (lock) {
                    if (cameraFailed) {
                        throw new IOException("Camera lost");
                    }
                }
                int index = encoder.dequeueOutputBuffer(info, 100_000);
                if (index < 0) {
                    if (System.nanoTime() - lastFrame > TIMEOUT_MS * 1_000_000L) {
                        throw new IOException("The camera sends no picture");
                    }
                    continue;
                }
                lastFrame = System.nanoTime();
                ByteBuffer buffer = encoder.getOutputBuffer(index);
                if (buffer == null || info.size == 0) {
                    encoder.releaseOutputBuffer(index, false);
                    continue;
                }
                buffer.position(info.offset).limit(info.offset + info.size);
                if ((info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0) {
                    parameterSets = new byte[info.size];
                    buffer.get(parameterSets);
                    encoder.releaseOutputBuffer(index, false);
                    continue;
                }

                // Every key frame carries the parameter sets, so the host can recover at any of them
                boolean key = (info.flags & MediaCodec.BUFFER_FLAG_KEY_FRAME) != 0;
                int prefix = key ? parameterSets.length : 0;
                byte[] plaintext = new byte[CameraProtocol.HEADER_SIZE + prefix + info.size];
                System.arraycopy(parameterSets, 0, plaintext, CameraProtocol.HEADER_SIZE, prefix);
                buffer.get(plaintext, CameraProtocol.HEADER_SIZE + prefix, info.size);
                encoder.releaseOutputBuffer(index, false);

                started |= key;
                if (started) {
                    socket.getOutputStream().write(protocol.encrypt(plaintext, uprightRotation()));
                }
            }
        }
    }
}
