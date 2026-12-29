package com.ayush.euphony;

import android.Manifest;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.os.Build;
import androidx.core.app.NotificationCompat;
import androidx.core.content.ContextCompat;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Sends one cute, minimalist listening reminder notification every 12 hours
 * in a non-repeating shuffled sequence of the 13 curated prompts.
 * Completely independent from AppUpdateManager so update alerts are unchanged.
 */
public final class ListeningReminderManager {
    public static final String REMINDER_CHANNEL_ID = "euphony_listening_reminders_v1";
    public static final int REMINDER_NOTIFICATION_ID = 2003;
    public static final long REMINDER_INTERVAL_MS = 12L * 60L * 60L * 1000L; // 12 hours
    private static final long MIN_INTERVAL_GUARD_MS = 11L * 60L * 60L * 1000L; // 11 hours

    private static final String PREFS_NAME = "euphony_reminder_prefs";
    private static final String KEY_SHUFFLE_ORDER = "shuffle_order";
    private static final String KEY_SHUFFLE_POS = "shuffle_pos";
    private static final String KEY_LAST_INDEX = "last_index";
    private static final String KEY_NEXT_TRIGGER_WALL_MS = "next_trigger_wall_ms";
    private static final String KEY_LAST_SENT_WALL_MS = "last_sent_wall_ms";

    private static final SecureRandom RANDOM = new SecureRandom();
    private static final Object LOCK = new Object();

    private static final String[][] MESSAGES = new String[][] {
        { "Your queue misses you", "One tap to press play." },
        { "Headphones on?", "Your soundtrack is waiting." },
        { "Too quiet out there", "Let\u2019s fix that in 3 seconds." },
        { "Just one song", "(We both know it won\u2019t stop at one.)" },
        { "Main character moment", "Press play and own the vibe." },
        { "Morning coffee + Euphony", "Start the day on the right note." },
        { "Late night thoughts?", "Cue up something chill." },
        { "Current mood: ?", "Pick a mood and drift away." },
        { "Remember this one?", "Your liked songs are ready for a replay." },
        { "Solo the vocals today?", "Your Stem Mixer is ready to play." },
        { "Start a Live Jam?", "Music hits better together." },
        { "Little pause, big mood", "Take a 3-minute song break." },
        { "Same vibe, new spin", "Pick up right where you left off." }
    };

    private ListeningReminderManager() {}

    public static void ensureNotificationChannel(Context context) {
        if (context == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return;
        try {
            NotificationManager nm = (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) return;
            NotificationChannel channel = new NotificationChannel(
                REMINDER_CHANNEL_ID,
                "Listening Reminders",
                NotificationManager.IMPORTANCE_DEFAULT
            );
            channel.setDescription("Occasional minimalist music nudges from Euphony");
            channel.setLockscreenVisibility(Notification.VISIBILITY_PUBLIC);
            nm.createNotificationChannel(channel);
        } catch (Exception ignored) {}
    }

    public static void ensureScheduled(Context context, boolean forceReschedule) {
        if (context == null) return;
        Context appCtx = context.getApplicationContext();
        ensureNotificationChannel(appCtx);

        long delayMs;
        synchronized (LOCK) {
            SharedPreferences prefs = appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
            long now = System.currentTimeMillis();
            long nextWallMs = prefs.getLong(KEY_NEXT_TRIGGER_WALL_MS, 0L);

            if (nextWallMs <= 0L || nextWallMs <= now) {
                nextWallMs = now + REMINDER_INTERVAL_MS;
                prefs.edit().putLong(KEY_NEXT_TRIGGER_WALL_MS, nextWallMs).apply();
            }

            delayMs = Math.max(60_000L, Math.min(REMINDER_INTERVAL_MS, nextWallMs - now));
        }

        ListeningReminderReceiver.scheduleAfter(appCtx, delayMs);
        ListeningReminderJobService.schedulePeriodic(appCtx, forceReschedule);
    }

    public static void handleScheduledTrigger(Context context) {
        if (context == null) return;
        Context appCtx = context.getApplicationContext();

        long nextDelayMs = REMINDER_INTERVAL_MS;
        boolean shouldSend = false;

        synchronized (LOCK) {
            SharedPreferences prefs = appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
            long now = System.currentTimeMillis();
            long nextWallMs = prefs.getLong(KEY_NEXT_TRIGGER_WALL_MS, 0L);
            long lastSentMs = prefs.getLong(KEY_LAST_SENT_WALL_MS, 0L);

            // Another mechanism already scheduled the next 12h slot further in the future
            if (nextWallMs > now + 60_000L) {
                nextDelayMs = Math.min(REMINDER_INTERVAL_MS, nextWallMs - now);
            } else if (lastSentMs > 0L && (now - lastSentMs) < MIN_INTERVAL_GUARD_MS) {
                long updatedNext = lastSentMs + REMINDER_INTERVAL_MS;
                if (updatedNext <= now) {
                    updatedNext = now + REMINDER_INTERVAL_MS;
                }
                prefs.edit().putLong(KEY_NEXT_TRIGGER_WALL_MS, updatedNext).apply();
                nextDelayMs = Math.max(60_000L, Math.min(REMINDER_INTERVAL_MS, updatedNext - now));
            } else {
                long updatedNext = now + REMINDER_INTERVAL_MS;
                prefs.edit().putLong(KEY_NEXT_TRIGGER_WALL_MS, updatedNext).apply();
                nextDelayMs = REMINDER_INTERVAL_MS;

                boolean userActive = MainActivity.isAppForeground() || MediaPlaybackService.isActivelyPlaying();
                if (!userActive) {
                    shouldSend = true;
                }
            }
        }

        ListeningReminderReceiver.scheduleAfter(appCtx, nextDelayMs);
        ListeningReminderJobService.schedulePeriodic(appCtx, false);

        if (shouldSend) {
            showReminderNotification(appCtx);
        }
    }

    private static int nextShuffledMessageIndex(SharedPreferences prefs) {
        int count = MESSAGES.length;
        String orderStr = prefs.getString(KEY_SHUFFLE_ORDER, "");
        int pos = prefs.getInt(KEY_SHUFFLE_POS, 0);
        int lastIndex = prefs.getInt(KEY_LAST_INDEX, -1);

        List<Integer> order = new ArrayList<>(count);
        if (orderStr != null && !orderStr.isEmpty()) {
            String[] parts = orderStr.split(",");
            if (parts.length == count) {
                try {
                    for (String part : parts) {
                        int val = Integer.parseInt(part.trim());
                        if (val >= 0 && val < count && !order.contains(val)) {
                            order.add(val);
                        }
                    }
                } catch (Exception ignored) {
                    order.clear();
                }
            }
        }

        if (order.size() != count || pos < 0 || pos >= count) {
            order.clear();
            for (int i = 0; i < count; i++) {
                order.add(i);
            }
            Collections.shuffle(order, RANDOM);
            if (lastIndex >= 0 && count > 1 && order.get(0) == lastIndex) {
                int swapIdx = 1 + RANDOM.nextInt(count - 1);
                Collections.swap(order, 0, swapIdx);
            }
            pos = 0;
        }

        int chosen = order.get(pos);
        int nextPos = pos + 1;

        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < order.size(); i++) {
            if (i > 0) sb.append(',');
            sb.append(order.get(i));
        }

        prefs.edit()
            .putString(KEY_SHUFFLE_ORDER, sb.toString())
            .putInt(KEY_SHUFFLE_POS, nextPos)
            .putInt(KEY_LAST_INDEX, chosen)
            .apply();

        return chosen;
    }

    private static void showReminderNotification(Context context) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                if (ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS)
                    != PackageManager.PERMISSION_GRANTED) {
                    return;
                }
            }

            NotificationManager nm = (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) return;

            ensureNotificationChannel(context);

            String[] message;
            synchronized (LOCK) {
                SharedPreferences prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
                int idx = nextShuffledMessageIndex(prefs);
                message = MESSAGES[idx];
                prefs.edit().putLong(KEY_LAST_SENT_WALL_MS, System.currentTimeMillis()).apply();
            }

            Intent launchIntent = new Intent(context, MainActivity.class);
            launchIntent.setFlags(
                Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_NEW_TASK
            );

            int flags = PendingIntent.FLAG_UPDATE_CURRENT
                | (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M ? PendingIntent.FLAG_IMMUTABLE : 0);
            PendingIntent pendingIntent = PendingIntent.getActivity(context, 43, launchIntent, flags);

            NotificationCompat.Builder builder = new NotificationCompat.Builder(context, REMINDER_CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_music_note_notif)
                .setColor(Color.parseColor("#2563EB"))
                .setContentTitle(message[0])
                .setContentText(message[1])
                .setPriority(NotificationCompat.PRIORITY_DEFAULT)
                .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                .setDefaults(NotificationCompat.DEFAULT_SOUND)
                .setContentIntent(pendingIntent)
                .setAutoCancel(true);

            nm.notify(REMINDER_NOTIFICATION_ID, builder.build());
        } catch (Exception ignored) {}
    }
}
