package com.ayush.euphony;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.PowerManager;
import android.os.SystemClock;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Self-rescheduling background update check (~2.5 minutes interval, using ELAPSED_REALTIME_WAKEUP)
 * so update notifications arrive in the notification drawer and lock screen even when the screen is off.
 */
public class AppUpdateAlarmReceiver extends BroadcastReceiver {
    private static final int ALARM_REQUEST_CODE = 3002;
    private static final long CHECK_INTERVAL_MS = 150_000L; // 2.5 minutes
    private static final ExecutorService EXECUTOR = Executors.newSingleThreadExecutor();

    public static void schedule(Context context) {
        scheduleNext(context, CHECK_INTERVAL_MS);
    }

    public static void scheduleNext(Context context, long delayMs) {
        try {
            AlarmManager am = (AlarmManager) context.getSystemService(Context.ALARM_SERVICE);
            if (am == null) return;

            Intent intent = new Intent(context, AppUpdateAlarmReceiver.class);
            int flags = PendingIntent.FLAG_UPDATE_CURRENT
                | (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M ? PendingIntent.FLAG_IMMUTABLE : 0);
            PendingIntent pi = PendingIntent.getBroadcast(context, ALARM_REQUEST_CODE, intent, flags);

            long triggerAt = SystemClock.elapsedRealtime() + delayMs;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                am.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, triggerAt, pi);
            } else {
                am.set(AlarmManager.ELAPSED_REALTIME_WAKEUP, triggerAt, pi);
            }
        } catch (Exception ignored) {}
    }

    @Override
    public void onReceive(final Context context, Intent intent) {
        if (context == null) return;
        final PendingResult pendingResult = goAsync();
        final Context appCtx = context.getApplicationContext();

        PowerManager.WakeLock wakeLock = null;
        try {
            PowerManager pm = (PowerManager) appCtx.getSystemService(Context.POWER_SERVICE);
            if (pm != null) {
                wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Euphony::UpdateCheckWakeLock");
                wakeLock.setReferenceCounted(false);
                wakeLock.acquire(15_000L);
            }
        } catch (Exception ignored) {}

        // Schedule the next ~2.5-min wakeup check right away
        scheduleNext(appCtx, CHECK_INTERVAL_MS);

        final PowerManager.WakeLock wlRef = wakeLock;
        EXECUTOR.execute(() -> {
            try {
                AppUpdateManager.UpdateInfo info = AppUpdateManager.checkForUpdateBlocking(appCtx);
                if (info != null) {
                    AppUpdateManager.showUpdateNotification(appCtx, info, true);
                }
            } finally {
                try {
                    if (wlRef != null && wlRef.isHeld()) {
                        wlRef.release();
                    }
                } catch (Exception ignored) {}
                try {
                    pendingResult.finish();
                } catch (Exception ignored) {}
            }
        });
    }
}
