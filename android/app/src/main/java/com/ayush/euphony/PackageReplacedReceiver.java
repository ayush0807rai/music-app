package com.ayush.euphony;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/**
 * Triggered automatically by Android on MY_PACKAGE_REPLACED and BOOT_COMPLETED.
 * Cleans up cached APK installers after updates, records update confirmation,
 * and keeps both background update checks scheduled across reboots/updates.
 */
public class PackageReplacedReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        if (context == null || intent == null) return;
        String action = intent.getAction();
        Context appCtx = context.getApplicationContext();

        if (Intent.ACTION_MY_PACKAGE_REPLACED.equals(action)) {
            AppUpdateManager.cleanupStaleUpdates(appCtx, true);
            AppUpdateManager.markJustUpdated(appCtx);
            AppUpdateCheckService.schedulePeriodic(appCtx, true);
            AppUpdateAlarmReceiver.schedule(appCtx);
            ListeningReminderManager.ensureScheduled(appCtx, true);
        } else if (Intent.ACTION_BOOT_COMPLETED.equals(action)) {
            AppUpdateCheckService.schedulePeriodic(appCtx, false);
            AppUpdateAlarmReceiver.schedule(appCtx);
            ListeningReminderManager.ensureScheduled(appCtx, false);
        }
    }
}
