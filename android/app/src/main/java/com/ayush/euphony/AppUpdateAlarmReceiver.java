package com.ayush.euphony;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.SystemClock;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Backup background update check alarm that fires across ColorOS / Motorola / HyperOS devices
 * even when JobScheduler periodic jobs are deferred, posting an external system notification
 * before the user opens the app.
 */
public class AppUpdateAlarmReceiver extends BroadcastReceiver {
    private static final int ALARM_REQUEST_CODE = 3002;
    private static final ExecutorService EXECUTOR = Executors.newSingleThreadExecutor();

    public static void schedule(Context context) {
        try {
            AlarmManager am = (AlarmManager) context.getSystemService(Context.ALARM_SERVICE);
            if (am == null) return;

            Intent intent = new Intent(context, AppUpdateAlarmReceiver.class);
            int flags = PendingIntent.FLAG_UPDATE_CURRENT
                | (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M ? PendingIntent.FLAG_IMMUTABLE : 0);
            PendingIntent pi = PendingIntent.getBroadcast(context, ALARM_REQUEST_CODE, intent, flags);

            long firstTrigger = SystemClock.elapsedRealtime() + (2L * 60L * 1000L);
            am.setInexactRepeating(
                AlarmManager.ELAPSED_REALTIME,
                firstTrigger,
                AlarmManager.INTERVAL_FIFTEEN_MINUTES,
                pi
            );
        } catch (Exception ignored) {}
    }

    @Override
    public void onReceive(final Context context, Intent intent) {
        if (context == null) return;
        final PendingResult pendingResult = goAsync();
        final Context appCtx = context.getApplicationContext();

        EXECUTOR.execute(() -> {
            try {
                AppUpdateManager.UpdateInfo info = AppUpdateManager.checkForUpdateBlocking(appCtx);
                if (info != null) {
                    AppUpdateManager.showUpdateNotification(appCtx, info, true);
                }
            } finally {
                try {
                    pendingResult.finish();
                } catch (Exception ignored) {}
            }
        });
    }
}
