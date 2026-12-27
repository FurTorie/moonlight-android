package com.limelight;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;

import androidx.annotation.RequiresApi;
import androidx.core.content.ContextCompat;

/**
 * Keeps the process, the CPU and therefore the connection alive while the stream is in the background.
 * Game owns the stream itself.
 */
@RequiresApi(Build.VERSION_CODES.O)
public class StreamKeepAliveService extends Service {
    private static final String ACTION_DISCONNECT = "com.limelight.DISCONNECT_STREAM";
    private static final String EXTRA_PC_NAME = "pcName";
    private static final String EXTRA_WAKE_LOCK_MS = "wakeLockMs";
    private static final String CHANNEL_ID = "stream_background";
    private static final int NOTIFICATION_ID = 0x5354;

    // Only accessed on the main thread
    private static boolean wanted;
    private static StreamKeepAliveService running;

    private PowerManager.WakeLock wakeLock;

    /** @param durationMs how long the stream may stay in the background, or 0 for no limit */
    static void start(Context context, String pcName, long durationMs) {
        wanted = true;
        try {
            ContextCompat.startForegroundService(context, new Intent(context, StreamKeepAliveService.class)
                    .putExtra(EXTRA_PC_NAME, pcName)
                    .putExtra(EXTRA_WAKE_LOCK_MS, durationMs));
        } catch (RuntimeException e) {
            // Android may refuse it. The stream then lasts as long as the system lets the process run.
            LimeLog.warning("Unable to start the background service: " + e);
        }
    }

    static void stop() {
        wanted = false;
        // A service that is still starting must reach startForeground() first or Android
        // kills the app. onStartCommand() stops it in that case.
        if (running != null) {
            running.stopSelf();
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && ACTION_DISCONNECT.equals(intent.getAction())) {
            if (Game.instance != null) {
                Game.instance.disconnect();
            }
            stopSelf();
            return START_NOT_STICKY;
        }

        Notification notification = buildNotification(intent != null ? intent.getStringExtra(EXTRA_PC_NAME) : null);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK);
        } else {
            startForeground(NOTIFICATION_ID, notification);
        }

        running = this;
        if (!wanted) {
            stopSelf();
            return START_NOT_STICKY;
        }

        releaseWakeLock();
        wakeLock = ((PowerManager) getSystemService(Context.POWER_SERVICE))
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Artemis:BackgroundStream");
        wakeLock.setReferenceCounted(false);
        long durationMs = intent != null ? intent.getLongExtra(EXTRA_WAKE_LOCK_MS, 0) : 0;
        if (durationMs > 0) {
            // Leave time to disconnect cleanly
            wakeLock.acquire(durationMs + 30_000);
        } else {
            wakeLock.acquire();
        }
        return START_NOT_STICKY;
    }

    private Notification buildNotification(String pcName) {
        NotificationManager manager = getSystemService(NotificationManager.class);
        manager.createNotificationChannel(new NotificationChannel(CHANNEL_ID,
                getString(R.string.background_stream_channel), NotificationManager.IMPORTANCE_LOW));

        // Game is singleTask, so this returns to the running stream
        PendingIntent open = PendingIntent.getActivity(this, 0,
                new Intent(this, Game.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE);
        PendingIntent disconnect = PendingIntent.getService(this, 1,
                new Intent(this, StreamKeepAliveService.class).setAction(ACTION_DISCONNECT), PendingIntent.FLAG_IMMUTABLE);

        return new Notification.Builder(this, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_computer)
                .setContentTitle(pcName != null ? pcName : getString(R.string.app_label))
                .setContentText(getString(R.string.background_stream_text))
                .setContentIntent(open)
                .setOngoing(true)
                .addAction(new Notification.Action.Builder(null, getString(R.string.game_menu_disconnect), disconnect).build())
                .build();
    }

    @Override
    public void onTaskRemoved(Intent rootIntent) {
        // Swiping the app away means that the user is done with it
        if (Game.instance != null) {
            Game.instance.disconnect();
        }
        stopSelf();
    }

    private void releaseWakeLock() {
        if (wakeLock != null && wakeLock.isHeld()) {
            wakeLock.release();
        }
        wakeLock = null;
    }

    @Override
    public void onDestroy() {
        running = null;
        releaseWakeLock();
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
