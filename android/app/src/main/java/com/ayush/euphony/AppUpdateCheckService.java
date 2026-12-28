package com.ayush.euphony;

import android.app.job.JobInfo;
import android.app.job.JobParameters;
import android.app.job.JobScheduler;
import android.app.job.JobService;
import android.content.ComponentName;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class AppUpdateCheckService extends JobService {
    private static final int JOB_ID = 3001;
    private static final int SCHEDULE_REVISION = 2; // Forces upgrading old 6-hr jobs to 15-min jobs
    private static final long CHECK_INTERVAL_MS = 15L * 60L * 1000L; // 15 minutes
    private static final String PREFS_NAME = "euphony_updater_prefs";
    private static final String KEY_JOB_REV = "job_schedule_revision";

    private final ExecutorService executor = Executors.newSingleThreadExecutor();

    public static void schedulePeriodic(Context context, boolean forceReschedule) {
        try {
            JobScheduler scheduler = (JobScheduler) context.getSystemService(Context.JOB_SCHEDULER_SERVICE);
            if (scheduler == null) return;

            SharedPreferences prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
            int savedRev = prefs.getInt(KEY_JOB_REV, 0);

            if (!forceReschedule && savedRev == SCHEDULE_REVISION && scheduler.getPendingJob(JOB_ID) != null) {
                return;
            }

            scheduler.cancel(JOB_ID);
            ComponentName component = new ComponentName(context, AppUpdateCheckService.class);
            JobInfo.Builder builder = new JobInfo.Builder(JOB_ID, component)
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .setPersisted(true);

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                builder.setPeriodic(CHECK_INTERVAL_MS, 5L * 60L * 1000L);
            } else {
                builder.setPeriodic(CHECK_INTERVAL_MS);
            }

            scheduler.schedule(builder.build());
            prefs.edit().putInt(KEY_JOB_REV, SCHEDULE_REVISION).apply();
        } catch (Exception ignored) {}
    }

    @Override
    public boolean onStartJob(final JobParameters params) {
        executor.execute(() -> {
            try {
                Context appCtx = getApplicationContext();
                AppUpdateAlarmReceiver.scheduleNext(appCtx, 150_000L);
                AppUpdateManager.UpdateInfo info = AppUpdateManager.checkForUpdateBlocking(appCtx);
                if (info != null) {
                    AppUpdateManager.showUpdateNotification(appCtx, info, true);
                }
            } finally {
                jobFinished(params, false);
            }
        });
        return true;
    }

    @Override
    public boolean onStopJob(JobParameters params) {
        return true;
    }
}
