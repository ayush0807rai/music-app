package com.ayush.euphony;

import android.app.job.JobInfo;
import android.app.job.JobParameters;
import android.app.job.JobScheduler;
import android.app.job.JobService;
import android.content.ComponentName;
import android.content.Context;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class AppUpdateCheckService extends JobService {
    private static final int JOB_ID = 3001;
    private static final long CHECK_INTERVAL_MS = 6L * 60L * 60L * 1000L; // Every 6 hours
    private final ExecutorService executor = Executors.newSingleThreadExecutor();

    public static void schedulePeriodic(Context context) {
        try {
            JobScheduler scheduler = (JobScheduler) context.getSystemService(Context.JOB_SCHEDULER_SERVICE);
            if (scheduler == null) return;
            if (scheduler.getPendingJob(JOB_ID) != null) return;

            ComponentName component = new ComponentName(context, AppUpdateCheckService.class);
            JobInfo job = new JobInfo.Builder(JOB_ID, component)
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .setPeriodic(CHECK_INTERVAL_MS)
                .setPersisted(true)
                .build();
            scheduler.schedule(job);
        } catch (Exception ignored) {}
    }

    @Override
    public boolean onStartJob(final JobParameters params) {
        executor.execute(() -> {
            try {
                AppUpdateManager.UpdateInfo info = AppUpdateManager.checkForUpdateBlocking(getApplicationContext());
                if (info != null) {
                    AppUpdateManager.showUpdateNotification(getApplicationContext(), info, true);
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
