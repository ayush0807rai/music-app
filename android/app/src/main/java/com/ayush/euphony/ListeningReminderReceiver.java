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
 * Self-rescheduling 12-hour alarm receiver using ELAPSED_REALTIME_WAKEUP
 * so listening reminders arrive reliably even when the phone is locked/asleep.
 */
public class ListeningReminderReceiver extends BroadcastReceiver {
    private static final int ALARM_REQUEST_CODE = 3004;
    private static final ExecutorService EXECUTOR = Executors.newSingleThreadExecutor();

    public static void scheduleAfter(Context context, long delayMs) {
        if (context == null) return;
        try {
            AlarmManager am = (AlarmManager) context.getSystemService(Context.ALARM_SERVICE);
            if (am == null) return;

            Intent intent = new Intent(context, ListeningReminderReceiver.class);
            int flags = PendingIntent.FLAG_UPDATE_CURRENT
                | (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M ? PendingIntent.FLAG_IMMUTABLE : 0);
            PendingIntent pi = PendingIntent.getBroadcast(context, ALARM_REQUEST_CODE, intent, flags);

            long triggerAt = SystemClock.elapsedRealtime() + Math.max(60_000L, delayMs);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                am.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, triggerAt, pi);
            } else {
                am.set(AlarmManager.ELAPSED_REALTIME_WAKEUP, triggerAt, pi);
            }
        } catch (Exception ignored) {}
    }

    @Override
    public void onReceive(Context context, Intent intent) {
        if (context == null) return;
        final PendingResult pendingResult = goAsync();
        final Context appCtx = context.getApplicationContext();

        PowerManager.WakeLock wakeLock = null;
        try {
            PowerManager pm = (PowerManager) appCtx.getSystemService(Context.POWER_SERVICE);
            if (pm != null) {
                wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Euphony::ReminderWakeLock");
                wakeLock.setReferenceCounted(false);
                wakeLock.acquire(10_000L);
            }
        } catch (Exception ignored) {}

        final PowerManager.WakeLock wlRef = wakeLock;
        EXECUTOR.execute(() -> {
            try {
                ListeningReminderManager.handleScheduledTrigger(appCtx);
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
