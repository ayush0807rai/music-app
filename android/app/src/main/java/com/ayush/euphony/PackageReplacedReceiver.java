package com.ayush.euphony;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/**
 * Triggered automatically by Android immediately after Euphony updates in-place.
 * Deletes cached update APKs so no extra installer copies remain on the user's phone,
 * clears the update notification, and keeps periodic background checks scheduled.
 */
public class PackageReplacedReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        if (context == null || intent == null) return;
        if (!Intent.ACTION_MY_PACKAGE_REPLACED.equals(intent.getAction())) return;

        AppUpdateManager.cleanupStaleUpdates(context.getApplicationContext(), true);
        AppUpdateCheckService.schedulePeriodic(context.getApplicationContext());
    }
}
