package com.yuup.froggygeostudio;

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

/**
 * Lightweight specialUse Foreground Service that keeps the app process out of Android 15/16/17's
 * 60-second background app freezer while Froggy Geo Studio Autopilot is active.
 *
 * License: GPL-3.0-or-later
 */
public class FroggyKeepAliveService extends Service {

    public static final String ACTION_START = "com.yuup.froggygeostudio.KEEP_ALIVE_START";
    public static final String ACTION_STOP = "com.yuup.froggygeostudio.KEEP_ALIVE_STOP";
    private static final String CHANNEL_ID = "froggy_keepalive_channel";
    private static final int FOREGROUND_ID = 2002;

    public static void startSafely(Context ctx, String detail) {
        if (ctx == null) return;
        try {
            Intent i = new Intent(ctx, FroggyKeepAliveService.class);
            i.setAction(ACTION_START);
            if (detail != null) i.putExtra("detail", detail);
            ctx.startForegroundService(i);
        } catch (Throwable ignored) {
            // Gracefully ignore background FGS restrictions on Android 14+ if user hasn't opened app yet
        }
    }

    public static void stopSafely(Context ctx) {
        if (ctx == null) return;
        try {
            Intent i = new Intent(ctx, FroggyKeepAliveService.class);
            i.setAction(ACTION_STOP);
            ctx.startService(i);
        } catch (Throwable ignored) {
            try {
                ctx.stopService(new Intent(ctx, FroggyKeepAliveService.class));
            } catch (Throwable ignored2) {
            }
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent != null ? intent.getAction() : ACTION_START;
        if (ACTION_STOP.equals(action)) {
            try {
                stopForeground(STOP_FOREGROUND_REMOVE);
            } catch (Throwable ignored) {
            }
            stopSelf();
            return START_NOT_STICKY;
        }

        String detail = (intent != null && intent.hasExtra("detail"))
                ? intent.getStringExtra("detail")
                : "Autopilot armed — keeping Accessibility service active.";

        try {
            ensureChannel();
            Notification notif = buildNotification(detail);
            if (Build.VERSION.SDK_INT >= 34) {
                startForeground(FOREGROUND_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
            } else {
                startForeground(FOREGROUND_ID, notif);
            }
        } catch (Throwable ignored) {
            stopSelf();
            return START_NOT_STICKY;
        }
        return START_STICKY;
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    private void ensureChannel() {
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (nm == null) return;
        NotificationChannel ch = new NotificationChannel(
                CHANNEL_ID,
                "Froggy Autopilot Keep-Alive",
                NotificationManager.IMPORTANCE_LOW
        );
        ch.setDescription("Prevents Android from freezing Froggy Geo Studio while organizing your island.");
        nm.createNotificationChannel(ch);
    }

    private Notification buildNotification(String detail) {
        Intent openIntent = new Intent(this, MainActivity.class);
        openIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent openPi = PendingIntent.getActivity(
                this, 201, openIntent,
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT
        );

        Intent stopIntent = new Intent(FroggyAccessibilityService.ACTION_STOP_AUTOPILOT);
        stopIntent.setPackage(getPackageName());
        PendingIntent stopPi = PendingIntent.getBroadcast(
                this, 202, stopIntent,
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT
        );

        return new Notification.Builder(this, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_launcher)
                .setContentTitle("Froggy Geo Studio Autopilot")
                .setContentText(detail)
                .setContentIntent(openPi)
                .setOngoing(true)
                .addAction(new Notification.Action.Builder(null, "STOP", stopPi).build())
                .build();
    }
}
