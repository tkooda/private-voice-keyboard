package com.ionecho.privatevoicekeyboard;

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
import android.util.Log;

/**
 * Keeps the mic of a keyboard recording open while the keyboard is hidden
 * ("Keep listening when you switch apps"). Android lets an app use the mic
 * in the background only from a foreground service of type microphone, with
 * a notification. Started while the keyboard is on screen and recording;
 * the Stop action of the notification stops the recording like the mic tap.
 */
public class ListeningService extends Service {
    private static final String TAG = "ListeningService";
    private static final String CHANNEL = "listening";
    private static final int NOTIFICATION_ID = 1;
    private static final String ACTION_STOP = "stop";
    /** The marker file that turns the setting on (default OFF). */
    static final String KEEP_LISTENING = "keep_listening";

    /** Run on the main thread for the Stop action; set by the keyboard. */
    static volatile Runnable onStop;

    /**
     * Started but not yet in the foreground; a stop then waits for
     * onStartCommand, since Android crashes the app if the service stops
     * before startForeground. Main thread only.
     */
    private static boolean starting;
    private static boolean stopWanted;

    /** Starts the service; call only while the keyboard is on screen. */
    static void start(Context ctx) {
        stopWanted = false;
        try {
            ctx.startForegroundService(new Intent(ctx, ListeningService.class));
            starting = true;
        } catch (RuntimeException e) {
            Log.w(TAG, "cannot start", e);
        }
    }

    static void stop(Context ctx) {
        if (starting) {
            stopWanted = true;
            return;
        }
        ctx.stopService(new Intent(ctx, ListeningService.class));
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && ACTION_STOP.equals(intent.getAction())) {
            Runnable stop = onStop;
            if (stop != null) stop.run();
            stopSelf();
            return START_NOT_STICKY;
        }
        NotificationManager nm = getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel(CHANNEL,
                getString(R.string.listening_notification), NotificationManager.IMPORTANCE_LOW));
        PendingIntent stop = PendingIntent.getService(this, 0,
                new Intent(this, ListeningService.class).setAction(ACTION_STOP),
                PendingIntent.FLAG_IMMUTABLE);
        Notification notification = new Notification.Builder(this, CHANNEL)
                .setSmallIcon(R.drawable.ic_mic)
                .setContentTitle(getString(R.string.listening_notification))
                .setOngoing(true)
                .addAction(new Notification.Action.Builder(null,
                        getString(R.string.listening_stop), stop).build())
                .build();
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(NOTIFICATION_ID, notification,
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE);
            } else {
                startForeground(NOTIFICATION_ID, notification);
            }
        } catch (RuntimeException e) {
            // Not allowed now (e.g. the keyboard was already hidden): the
            // recording goes on as without this service.
            Log.w(TAG, "startForeground failed", e);
            stopSelf();
        }
        starting = false;
        if (stopWanted) {
            stopWanted = false;
            stopSelf();
        }
        return START_NOT_STICKY;
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
