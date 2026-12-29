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

/**
 * Persisted JobScheduler backup for 12-hour listening reminders across OEM power managers
 * (Motorola, OnePlus ColorOS, Xiaomi HyperOS, Nothing OS).
 */
public class ListeningReminderJobService extends JobService {
    private static final int JOB_ID = 3003;
    private static final int SCHEDULE_REVISION = 1;
    private static final long REMINDER_INTERVAL_MS = 12L * 60L * 60L * 1000L; // 12 hours
    private static final String PREFS_NAME = "euphony_reminder_prefs";
    private static final String KEY_JOB_REV = "reminder_job_rev";

    private final ExecutorService executor = Executors.newSingleThreadExecutor();

    public static void schedulePeriodic(Context context, boolean forceReschedule) {
        if (context == null) return;
        try {
            JobScheduler scheduler = (JobScheduler) context.getSystemService(Context.JOB_SCHEDULER_SERVICE);
            if (scheduler == null) return;

            SharedPreferences prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
            int savedRev = prefs.getInt(KEY_JOB_REV, 0);

            if (!forceReschedule && savedRev == SCHEDULE_REVISION && scheduler.getPendingJob(JOB_ID) != null) {
                return;
            }

            scheduler.cancel(JOB_ID);
            ComponentName component = new ComponentName(context, ListeningReminderJobService.class);
            JobInfo.Builder builder = new JobInfo.Builder(JOB_ID, component)
                .setPersisted(true);

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                builder.setPeriodic(REMINDER_INTERVAL_MS, 30L * 60L * 1000L);
            } else {
                builder.setPeriodic(REMINDER_INTERVAL_MS);
            }

            scheduler.schedule(builder.build());
            prefs.edit().putInt(KEY_JOB_REV, SCHEDULE_REVISION).apply();
        } catch (Exception ignored) {}
    }

    @Override
    public boolean onStartJob(final JobParameters params) {
        executor.execute(() -> {
            try {
                ListeningReminderManager.handleScheduledTrigger(getApplicationContext());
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
