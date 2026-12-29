package com.ayush.euphony;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;
import androidx.core.app.NotificationCompat;
import androidx.core.content.ContextCompat;
import androidx.core.content.FileProvider;
import java.io.BufferedInputStream;
import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.json.JSONObject;

public final class AppUpdateManager {
    public static final String VERSION_JSON_URL = "https://euphony-portal.vercel.app/version.json";
    public static final String EXTRA_TRIGGER_UPDATE = "com.ayush.euphony.EXTRA_TRIGGER_UPDATE";
    public static final String UPDATE_CHANNEL_ID = "euphony_app_updates_v2";
    public static final int UPDATE_NOTIFICATION_ID = 2002;

    private static final String PREFS_NAME = "euphony_updater_prefs";
    private static final String KEY_LAST_NOTIFIED_CODE = "last_notified_version_code";
    private static final String KEY_DOWNLOADED_CODE = "downloaded_version_code";
    private static final String KEY_JUST_UPDATED_VERSION = "just_updated_version_name";
    private static final String KEY_LIGHT_THEME = "app_light_theme";
    private static final String UPDATES_DIR_NAME = "updates";
    private static final String UPDATE_APK_NAME = "euphony-update.apk";
    private static final long CHECK_COOLDOWN_MS = 90_000L;

    private static final ExecutorService EXECUTOR = Executors.newSingleThreadExecutor();
    private static final ExecutorService DOWNLOAD_EXECUTOR = Executors.newCachedThreadPool();
    private static final Handler MAIN_HANDLER = new Handler(Looper.getMainLooper());

    private static long lastSuccessfulCheckMs = 0L;
    private static long lastAttemptMs = 0L;
    private static long sessionDeclinedVersionCode = 0L;
    private static boolean isUiFlowActive = false;
    private static UpdateInfo pendingInstallAfterPermission = null;
    private static UpdateInfo cachedAvailableUpdate = null;

    public static final class UpdateInfo {
        public final long versionCode;
        public final String versionName;
        public final String apkUrl;
        public final String fallbackApkUrl;
        public final String notes;
        public final boolean mandatory;

        public UpdateInfo(long versionCode, String versionName, String apkUrl, String fallbackApkUrl, String notes, boolean mandatory) {
            this.versionCode = versionCode;
            this.versionName = versionName;
            this.apkUrl = apkUrl;
            this.fallbackApkUrl = fallbackApkUrl != null ? fallbackApkUrl : "";
            this.notes = notes;
            this.mandatory = mandatory;
        }
    }

    private AppUpdateManager() {}

    public static void setAppLightTheme(Context context, boolean lightTheme) {
        if (context == null) return;
        try {
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putBoolean(KEY_LIGHT_THEME, lightTheme)
                .apply();
        } catch (Exception ignored) {}
    }

    public static boolean isAppLightTheme(Context context) {
        if (context == null) return false;
        try {
            return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getBoolean(KEY_LIGHT_THEME, false);
        } catch (Exception e) {
            return false;
        }
    }

    public static long getInstalledVersionCode(Context context) {
        try {
            PackageInfo info = context.getPackageManager().getPackageInfo(context.getPackageName(), 0);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                return info.getLongVersionCode();
            }
            return info.versionCode;
        } catch (Exception e) {
            return 0L;
        }
    }

    public static String getInstalledVersionName(Context context) {
        try {
            PackageInfo info = context.getPackageManager().getPackageInfo(context.getPackageName(), 0);
            return info.versionName != null ? info.versionName : "";
        } catch (Exception e) {
            return "";
        }
    }

    public static void markJustUpdated(Context context) {
        try {
            String ver = getInstalledVersionName(context);
            if (!ver.isEmpty()) {
                context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                    .edit()
                    .putString(KEY_JUST_UPDATED_VERSION, ver)
                    .apply();
            }
        } catch (Exception ignored) {}
    }

    public static void showJustUpdatedNoticeIfNeeded(final Activity activity) {
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) return;
        try {
            SharedPreferences prefs = activity.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
            String justUpdated = prefs.getString(KEY_JUST_UPDATED_VERSION, null);
            if (justUpdated != null && !justUpdated.isEmpty()) {
                prefs.edit().remove(KEY_JUST_UPDATED_VERSION).apply();
                MAIN_HANDLER.postDelayed(() -> {
                    if (!activity.isFinishing() && !activity.isDestroyed()) {
                        Toast.makeText(
                            activity.getApplicationContext(),
                            "Updated to Euphony v" + justUpdated,
                            Toast.LENGTH_LONG
                        ).show();
                    }
                }, 800L);
            }
        } catch (Exception ignored) {}
    }

    public static void cancelUpdateNotification(Context context) {
        try {
            NotificationManager nm = (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) {
                nm.cancel(UPDATE_NOTIFICATION_ID);
            }
        } catch (Exception ignored) {}
    }

    /**
     * Removes cached installer APKs so old downloaded installers never accumulate storage.
     */
    public static void cleanupStaleUpdates(Context context, boolean forceAll) {
        try {
            SharedPreferences prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
            long installedCode = getInstalledVersionCode(context);
            long downloadedCode = prefs.getLong(KEY_DOWNLOADED_CODE, 0L);

            boolean alreadyInstalled = downloadedCode > 0L && installedCode >= downloadedCode;
            File updatesDir = new File(context.getCacheDir(), UPDATES_DIR_NAME);
            if (updatesDir.exists() && updatesDir.isDirectory()) {
                File[] files = updatesDir.listFiles();
                if (files != null) {
                    long now = System.currentTimeMillis();
                    for (File file : files) {
                        boolean staleAge = (now - file.lastModified()) > (2L * 24L * 60L * 60L * 1000L);
                        if (forceAll || alreadyInstalled || staleAge || file.getName().endsWith(".part")) {
                            file.delete();
                        }
                    }
                }
            }

            if (forceAll || alreadyInstalled) {
                prefs.edit().remove(KEY_DOWNLOADED_CODE).apply();
                cancelUpdateNotification(context);
            }
        } catch (Exception ignored) {}
    }

    public static UpdateInfo checkForUpdateBlocking(Context context) {
        HttpURLConnection conn = null;
        try {
            String urlWithBust = VERSION_JSON_URL + "?t=" + System.currentTimeMillis();
            long currentCode = getInstalledVersionCode(context);

            conn = (HttpURLConnection) new URL(urlWithBust).openConnection();
            conn.setRequestMethod("GET");
            conn.setInstanceFollowRedirects(true);
            conn.setConnectTimeout(12000);
            conn.setReadTimeout(12000);
            conn.setUseCaches(false);
            conn.setRequestProperty("Cache-Control", "no-cache, no-store");
            conn.setRequestProperty("Pragma", "no-cache");
            conn.setRequestProperty("User-Agent", "EuphonyAndroid/" + currentCode);

            if (conn.getResponseCode() != HttpURLConnection.HTTP_OK) {
                return null;
            }

            StringBuilder sb = new StringBuilder();
            try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(conn.getInputStream(), StandardCharsets.UTF_8)
            )) {
                String line;
                while ((line = reader.readLine()) != null) {
                    sb.append(line);
                }
            }

            JSONObject json = new JSONObject(sb.toString());
            lastSuccessfulCheckMs = SystemClock.elapsedRealtime();

            long remoteCode = json.optLong("versionCode", 0L);
            String versionName = json.optString("versionName", "").trim();
            String apkUrl = json.optString("apkUrl", "").trim();
            String fallbackApkUrl = json.optString("fallbackApkUrl", "").trim();
            String notes = json.optString("notes", "").trim();
            boolean mandatory = json.optBoolean("mandatory", false);

            if (remoteCode > currentCode && !apkUrl.isEmpty()) {
                UpdateInfo info = new UpdateInfo(
                    remoteCode,
                    versionName.isEmpty() ? String.valueOf(remoteCode) : versionName,
                    apkUrl,
                    fallbackApkUrl,
                    notes,
                    mandatory
                );
                cachedAvailableUpdate = info;
                return info;
            } else {
                cachedAvailableUpdate = null;
            }
        } catch (Exception ignored) {
        } finally {
            if (conn != null) conn.disconnect();
        }
        return null;
    }

    public static void ensureNotificationChannel(Context context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            try {
                NotificationManager nm = (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
                if (nm == null) return;
                NotificationChannel channel = new NotificationChannel(
                    UPDATE_CHANNEL_ID,
                    "App Updates",
                    NotificationManager.IMPORTANCE_HIGH
                );
                channel.setDescription("Notifies when a new Euphony app update is ready to install");
                nm.createNotificationChannel(channel);
            } catch (Exception ignored) {}
        }
    }

    public static void showUpdateNotification(Context context, UpdateInfo info, boolean onlyIfNew) {
        if (info == null) return;
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                if (ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS)
                    != PackageManager.PERMISSION_GRANTED) {
                    return;
                }
            }

            SharedPreferences prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
            long lastNotified = prefs.getLong(KEY_LAST_NOTIFIED_CODE, 0L);
            if (onlyIfNew && lastNotified >= info.versionCode) {
                return;
            }

            NotificationManager nm = (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) return;

            ensureNotificationChannel(context);

            Intent tapIntent = new Intent(context, MainActivity.class);
            tapIntent.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_NEW_TASK);
            tapIntent.putExtra(EXTRA_TRIGGER_UPDATE, true);

            int flags = PendingIntent.FLAG_UPDATE_CURRENT
                | (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M ? PendingIntent.FLAG_IMMUTABLE : 0);
            PendingIntent pendingIntent = PendingIntent.getActivity(context, 42, tapIntent, flags);

            String title = "Euphony v" + info.versionName + " Update Available";
            String subtitle = (info.notes != null && !info.notes.isEmpty())
                ? info.notes
                : "Enjoy the new version and features!";

            NotificationCompat.Builder builder = new NotificationCompat.Builder(context, UPDATE_CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_music_note_notif)
                .setColor(Color.parseColor("#2563EB"))
                .setContentTitle(title)
                .setContentText(subtitle)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setDefaults(NotificationCompat.DEFAULT_ALL)
                .setContentIntent(pendingIntent)
                .addAction(R.drawable.ic_music_note_notif, "Update Now", pendingIntent)
                .setAutoCancel(true);

            nm.notify(UPDATE_NOTIFICATION_ID, builder.build());
            prefs.edit().putLong(KEY_LAST_NOTIFIED_CODE, info.versionCode).apply();
        } catch (Exception ignored) {}
    }

    public static void checkAndPromptInApp(final MainActivity activity, final boolean forcePromptOrDownload) {
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) return;
        if (isUiFlowActive) return;

        long now = SystemClock.elapsedRealtime();
        if (!forcePromptOrDownload) {
            if (lastSuccessfulCheckMs > 0L && (now - lastSuccessfulCheckMs) < CHECK_COOLDOWN_MS) {
                return;
            }
            if (lastAttemptMs > 0L && (now - lastAttemptMs) < 12_000L) {
                return;
            }
        }
        lastAttemptMs = now;

        final Context appCtx = activity.getApplicationContext();
        EXECUTOR.execute(() -> {
            final UpdateInfo info = checkForUpdateBlocking(appCtx);
            if (info == null) return;

            showUpdateNotification(appCtx, info, !forcePromptOrDownload);

            if (!forcePromptOrDownload && sessionDeclinedVersionCode >= info.versionCode) {
                return;
            }

            long uiDelay = forcePromptOrDownload ? 150L : 850L;
            MAIN_HANDLER.postDelayed(() -> {
                if (activity.isFinishing() || activity.isDestroyed() || isUiFlowActive) return;
                if (forcePromptOrDownload) {
                    startDownloadAndInstall(activity, info);
                } else {
                    showUpdateDialog(activity, info);
                }
            }, uiDelay);
        });
    }

    public static void onNotificationPermissionGranted(Context context) {
        if (cachedAvailableUpdate != null) {
            showUpdateNotification(context.getApplicationContext(), cachedAvailableUpdate, true);
        }
    }

    public static void onActivityResumed(final MainActivity activity) {
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) return;
        if (pendingInstallAfterPermission != null) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O || activity.getPackageManager().canRequestPackageInstalls()) {
                final UpdateInfo info = pendingInstallAfterPermission;
                pendingInstallAfterPermission = null;
                MAIN_HANDLER.postDelayed(() -> startDownloadAndInstall(activity, info), 250);
                return;
            }
        }
        checkAndPromptInApp(activity, false);
    }

    private static int dp(Context ctx, int dp) {
        return Math.round(TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP, dp, ctx.getResources().getDisplayMetrics()
        ));
    }

    private static GradientDrawable roundedBox(int fillColor, int strokeColor, int radiusPx) {
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(fillColor);
        gd.setCornerRadius(radiusPx);
        if (strokeColor != 0) {
            gd.setStroke(2, strokeColor);
        }
        return gd;
    }

    private static final class DialogPalette {
        final int cardBg;
        final int cardBorder;
        final int badgeText;
        final int titleText;
        final int bodyText;
        final int secondaryBtnBg;
        final int secondaryBtnText;
        final int primaryBtnBg;

        DialogPalette(boolean light) {
            if (light) {
                cardBg = Color.parseColor("#FFFFFF");
                cardBorder = Color.parseColor("#CBD5E1");
                badgeText = Color.parseColor("#0066FF");
                titleText = Color.parseColor("#0F172A");
                bodyText = Color.parseColor("#475569");
                secondaryBtnBg = Color.parseColor("#F1F5F9");
                secondaryBtnText = Color.parseColor("#475569");
                primaryBtnBg = Color.parseColor("#0066FF");
            } else {
                cardBg = Color.parseColor("#0F172A");
                cardBorder = Color.parseColor("#334155");
                badgeText = Color.parseColor("#38BDF8");
                titleText = Color.parseColor("#F8FAFC");
                bodyText = Color.parseColor("#CBD5E1");
                secondaryBtnBg = Color.parseColor("#1E293B");
                secondaryBtnText = Color.parseColor("#94A3B8");
                primaryBtnBg = Color.parseColor("#2563EB");
            }
        }
    }

    private static void showUpdateDialog(final Activity activity, final UpdateInfo info) {
        if (isUiFlowActive || activity.isFinishing() || activity.isDestroyed()) return;
        isUiFlowActive = true;

        DialogPalette pal = new DialogPalette(isAppLightTheme(activity));

        LinearLayout container = new LinearLayout(activity);
        container.setOrientation(LinearLayout.VERTICAL);
        container.setPadding(dp(activity, 24), dp(activity, 24), dp(activity, 24), dp(activity, 20));
        container.setBackground(roundedBox(pal.cardBg, pal.cardBorder, dp(activity, 22)));

        TextView badge = new TextView(activity);
        badge.setText("NEW VERSION AVAILABLE");
        badge.setTextColor(pal.badgeText);
        badge.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        badge.setTypeface(null, Typeface.BOLD);
        badge.setLetterSpacing(0.08f);
        container.addView(badge);

        TextView title = new TextView(activity);
        title.setText("Euphony v" + info.versionName + " Update Available");
        title.setTextColor(pal.titleText);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 19);
        title.setTypeface(null, Typeface.BOLD);
        LinearLayout.LayoutParams titleLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        );
        titleLp.topMargin = dp(activity, 6);
        container.addView(title, titleLp);

        TextView body = new TextView(activity);
        String releaseText = (info.notes != null && !info.notes.isEmpty())
            ? info.notes
            : "Enjoy the new version and features!";
        body.setText(releaseText + "\nUpdates in place — your account stays signed in.");
        body.setTextColor(pal.bodyText);
        body.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        body.setLineSpacing(dp(activity, 3), 1f);
        LinearLayout.LayoutParams bodyLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        );
        bodyLp.topMargin = dp(activity, 10);
        container.addView(body, bodyLp);

        LinearLayout actions = new LinearLayout(activity);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        actions.setGravity(Gravity.END);
        LinearLayout.LayoutParams actionsLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        );
        actionsLp.topMargin = dp(activity, 22);
        container.addView(actions, actionsLp);

        Button laterBtn = new Button(activity);
        laterBtn.setText("Later");
        laterBtn.setAllCaps(false);
        laterBtn.setTextColor(pal.secondaryBtnText);
        laterBtn.setBackground(roundedBox(pal.secondaryBtnBg, 0, dp(activity, 12)));
        laterBtn.setPadding(dp(activity, 18), dp(activity, 10), dp(activity, 18), dp(activity, 10));

        Button updateBtn = new Button(activity);
        updateBtn.setText("Update Now");
        updateBtn.setAllCaps(false);
        updateBtn.setTypeface(null, Typeface.BOLD);
        updateBtn.setTextColor(Color.WHITE);
        updateBtn.setBackground(roundedBox(pal.primaryBtnBg, 0, dp(activity, 12)));
        updateBtn.setPadding(dp(activity, 20), dp(activity, 10), dp(activity, 20), dp(activity, 10));

        LinearLayout.LayoutParams laterLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        );
        laterLp.rightMargin = dp(activity, 10);
        if (!info.mandatory) {
            actions.addView(laterBtn, laterLp);
        }
        actions.addView(updateBtn);

        final AlertDialog dialog = new AlertDialog.Builder(activity)
            .setView(container)
            .setCancelable(!info.mandatory)
            .create();

        if (dialog.getWindow() != null) {
            dialog.getWindow().setBackgroundDrawableResource(android.R.color.transparent);
        }

        laterBtn.setOnClickListener(v -> {
            sessionDeclinedVersionCode = info.versionCode;
            isUiFlowActive = false;
            dialog.dismiss();
        });

        updateBtn.setOnClickListener(v -> {
            dialog.dismiss();
            isUiFlowActive = false;
            startDownloadAndInstall(activity, info);
        });

        dialog.setOnCancelListener(d -> {
            sessionDeclinedVersionCode = info.versionCode;
            isUiFlowActive = false;
        });
        dialog.setOnDismissListener(d -> isUiFlowActive = false);
        dialog.show();
    }

    private static void startDownloadAndInstall(final Activity activity, final UpdateInfo info) {
        if (activity == null || activity.isFinishing() || activity.isDestroyed() || isUiFlowActive) return;

        final DialogPalette pal = new DialogPalette(isAppLightTheme(activity));

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !activity.getPackageManager().canRequestPackageInstalls()) {
            isUiFlowActive = true;
            pendingInstallAfterPermission = info;

            LinearLayout container = new LinearLayout(activity);
            container.setOrientation(LinearLayout.VERTICAL);
            container.setPadding(dp(activity, 24), dp(activity, 24), dp(activity, 24), dp(activity, 20));
            container.setBackground(roundedBox(pal.cardBg, pal.cardBorder, dp(activity, 22)));

            TextView title = new TextView(activity);
            title.setText("One-time Install Permission");
            title.setTextColor(pal.titleText);
            title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 19);
            title.setTypeface(null, Typeface.BOLD);
            container.addView(title);

            TextView msg = new TextView(activity);
            msg.setText("To install updates directly inside Euphony, allow \"Install unknown apps\" on the next screen, then press Back.");
            msg.setTextColor(pal.bodyText);
            msg.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
            LinearLayout.LayoutParams msgLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            );
            msgLp.topMargin = dp(activity, 10);
            container.addView(msg, msgLp);

            LinearLayout row = new LinearLayout(activity);
            row.setGravity(Gravity.END);
            LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            );
            rowLp.topMargin = dp(activity, 20);
            container.addView(row, rowLp);

            Button cancel = new Button(activity);
            cancel.setText("Cancel");
            cancel.setAllCaps(false);
            cancel.setTextColor(pal.secondaryBtnText);
            cancel.setBackground(roundedBox(pal.secondaryBtnBg, 0, dp(activity, 12)));
            LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            );
            cLp.rightMargin = dp(activity, 10);
            row.addView(cancel, cLp);

            Button allow = new Button(activity);
            allow.setText("Open Settings");
            allow.setAllCaps(false);
            allow.setTypeface(null, Typeface.BOLD);
            allow.setTextColor(Color.WHITE);
            allow.setBackground(roundedBox(pal.primaryBtnBg, 0, dp(activity, 12)));
            allow.setPadding(dp(activity, 18), dp(activity, 10), dp(activity, 18), dp(activity, 10));
            row.addView(allow);

            final AlertDialog permDialog = new AlertDialog.Builder(activity)
                .setView(container)
                .setCancelable(true)
                .create();
            if (permDialog.getWindow() != null) {
                permDialog.getWindow().setBackgroundDrawableResource(android.R.color.transparent);
            }

            cancel.setOnClickListener(v -> {
                pendingInstallAfterPermission = null;
                isUiFlowActive = false;
                permDialog.dismiss();
            });
            allow.setOnClickListener(v -> {
                isUiFlowActive = false;
                permDialog.dismiss();
                try {
                    Intent settingsIntent = new Intent(
                        Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:" + activity.getPackageName())
                    );
                    activity.startActivity(settingsIntent);
                } catch (Exception ignored) {}
            });
            permDialog.setOnCancelListener(d -> {
                pendingInstallAfterPermission = null;
                isUiFlowActive = false;
            });
            permDialog.setOnDismissListener(d -> isUiFlowActive = false);
            permDialog.show();
            return;
        }

        isUiFlowActive = true;
        final AtomicBoolean cancelled = new AtomicBoolean(false);

        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(activity, 24), dp(activity, 24), dp(activity, 24), dp(activity, 20));
        box.setBackground(roundedBox(pal.cardBg, pal.cardBorder, dp(activity, 22)));

        TextView title = new TextView(activity);
        title.setText("Downloading Euphony v" + info.versionName);
        title.setTextColor(pal.titleText);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
        title.setTypeface(null, Typeface.BOLD);
        box.addView(title);

        final TextView statusText = new TextView(activity);
        statusText.setText("Preparing update...");
        statusText.setTextColor(pal.bodyText);
        statusText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        LinearLayout.LayoutParams sLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        );
        sLp.topMargin = dp(activity, 8);
        box.addView(statusText, sLp);

        final ProgressBar progressBar = new ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal);
        progressBar.setMax(100);
        progressBar.setIndeterminate(true);
        LinearLayout.LayoutParams pLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        );
        pLp.topMargin = dp(activity, 14);
        box.addView(progressBar, pLp);

        LinearLayout cancelRow = new LinearLayout(activity);
        cancelRow.setGravity(Gravity.END);
        LinearLayout.LayoutParams crLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        );
        crLp.topMargin = dp(activity, 18);
        box.addView(cancelRow, crLp);

        final Button cancelBtn = new Button(activity);
        cancelBtn.setText("Cancel");
        cancelBtn.setAllCaps(false);
        cancelBtn.setTextColor(pal.secondaryBtnText);
        cancelBtn.setBackground(roundedBox(pal.secondaryBtnBg, 0, dp(activity, 12)));

        final Button browserBtn = new Button(activity);
        browserBtn.setText("Open in Browser");
        browserBtn.setAllCaps(false);
        browserBtn.setTypeface(null, Typeface.BOLD);
        browserBtn.setTextColor(Color.WHITE);
        browserBtn.setBackground(roundedBox(pal.primaryBtnBg, 0, dp(activity, 12)));
        browserBtn.setPadding(dp(activity, 16), dp(activity, 10), dp(activity, 16), dp(activity, 10));
        browserBtn.setVisibility(android.view.View.GONE);
        LinearLayout.LayoutParams bLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        );
        bLp.rightMargin = dp(activity, 10);
        cancelRow.addView(browserBtn, bLp);
        cancelRow.addView(cancelBtn);

        final AlertDialog progressDialog = new AlertDialog.Builder(activity)
            .setView(box)
            .setCancelable(false)
            .create();
        if (progressDialog.getWindow() != null) {
            progressDialog.getWindow().setBackgroundDrawableResource(android.R.color.transparent);
        }

        final AtomicReference<HttpURLConnection> activeConnRef = new AtomicReference<>(null);

        cancelBtn.setOnClickListener(v -> {
            cancelled.set(true);
            isUiFlowActive = false;
            final HttpURLConnection c = activeConnRef.getAndSet(null);
            if (c != null) {
                DOWNLOAD_EXECUTOR.execute(() -> {
                    try { c.disconnect(); } catch (Exception ignored) {}
                });
            }
            progressDialog.dismiss();
        });
        browserBtn.setOnClickListener(v -> {
            cancelled.set(true);
            isUiFlowActive = false;
            progressDialog.dismiss();
            try {
                activity.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse("https://euphony-portal.vercel.app")));
            } catch (Exception ignored) {}
        });
        progressDialog.setOnDismissListener(d -> isUiFlowActive = false);

        progressDialog.show();

        final Context appCtx = activity.getApplicationContext();
        DOWNLOAD_EXECUTOR.execute(() -> {
            File updatesDir = new File(appCtx.getCacheDir(), UPDATES_DIR_NAME);
            if (!updatesDir.exists()) updatesDir.mkdirs();

            cleanupStaleUpdates(appCtx, true);
            if (!updatesDir.exists()) updatesDir.mkdirs();

            File partFile = new File(updatesDir, UPDATE_APK_NAME + ".part");
            File finalFile = new File(updatesDir, UPDATE_APK_NAME);

            String versionSep = info.apkUrl.contains("?") ? "&" : "?";
            String primaryUrl = info.apkUrl + versionSep + "v=" + info.versionCode;
            String fallbackRaw = (info.fallbackApkUrl != null && !info.fallbackApkUrl.isEmpty())
                ? info.fallbackApkUrl
                : "https://raw.githubusercontent.com/ayush0807rai/euphony-portal/main/public/downloads/Euphony.apk";
            String fallbackSep = fallbackRaw.contains("?") ? "&" : "?";
            String fallbackUrl = fallbackRaw + fallbackSep + "v=" + info.versionCode;

            String[] candidateUrls = new String[] { primaryUrl, primaryUrl, fallbackUrl, fallbackUrl };
            long expectedTotalBytes = -1L;
            boolean success = false;

            for (int attempt = 0; attempt < candidateUrls.length && !cancelled.get(); attempt++) {
                String targetUrl = candidateUrls[attempt];
                HttpURLConnection conn = null;
                try {
                    long existingBytes = partFile.exists() ? partFile.length() : 0L;
                    if (attempt > 0) {
                        final int retryNum = attempt;
                        MAIN_HANDLER.post(() -> {
                            if (!cancelled.get() && !activity.isFinishing()) {
                                statusText.setText(retryNum >= 2
                                    ? "Switching to backup CDN mirror..."
                                    : "Reconnecting to download server...");
                            }
                        });
                    }

                    conn = (HttpURLConnection) new URL(targetUrl).openConnection();
                    activeConnRef.set(conn);
                    conn.setInstanceFollowRedirects(true);
                    conn.setConnectTimeout(10000);
                    conn.setReadTimeout(18000);
                    conn.setUseCaches(false);
                    conn.setRequestProperty("Accept-Encoding", "identity");
                    conn.setRequestProperty("Connection", "close");
                    conn.setRequestProperty("User-Agent", "EuphonyAndroid/" + info.versionCode);
                    if (existingBytes > 0L) {
                        conn.setRequestProperty("Range", "bytes=" + existingBytes + "-");
                    }
                    conn.connect();

                    int code = conn.getResponseCode();
                    boolean isPartial = (code == HttpURLConnection.HTTP_PARTIAL);
                    if (code != HttpURLConnection.HTTP_OK && !isPartial) {
                        throw new RuntimeException("HTTP " + code);
                    }

                    long contentLen = conn.getContentLengthLong();
                    if (isPartial) {
                        if (expectedTotalBytes <= 0L && contentLen > 0L) {
                            expectedTotalBytes = existingBytes + contentLen;
                        }
                    } else {
                        existingBytes = 0L;
                        expectedTotalBytes = contentLen;
                    }

                    final long totalBytesForUi = expectedTotalBytes;
                    long downloaded = existingBytes;
                    byte[] buffer = new byte[65536];

                    try (InputStream in = new BufferedInputStream(conn.getInputStream(), 65536);
                         FileOutputStream out = new FileOutputStream(partFile, isPartial)) {
                        int read;
                        long lastUiUpdate = 0L;
                        while ((read = in.read(buffer)) != -1) {
                            if (cancelled.get()) {
                                partFile.delete();
                                return;
                            }
                            out.write(buffer, 0, read);
                            downloaded += read;

                            long now = System.currentTimeMillis();
                            if (now - lastUiUpdate >= 80L || (totalBytesForUi > 0L && downloaded >= totalBytesForUi)) {
                                lastUiUpdate = now;
                                final long dCopy = downloaded;
                                MAIN_HANDLER.post(() -> {
                                    if (cancelled.get() || activity.isFinishing()) return;
                                    if (totalBytesForUi > 0L) {
                                        int pct = (int) Math.min(100L, (dCopy * 100L) / totalBytesForUi);
                                        progressBar.setIndeterminate(false);
                                        progressBar.setProgress(pct);
                                        statusText.setText(String.format(
                                            Locale.US,
                                            "%.1f / %.1f MB (%d%%)",
                                            dCopy / 1048576.0,
                                            totalBytesForUi / 1048576.0,
                                            pct
                                        ));
                                    } else {
                                        statusText.setText(String.format(
                                            Locale.US,
                                            "Downloaded %.1f MB...",
                                            dCopy / 1048576.0
                                        ));
                                    }
                                });
                            }
                        }
                        out.flush();
                    }

                    if (cancelled.get()) {
                        partFile.delete();
                        return;
                    }

                    if (partFile.length() >= 100_000L && (expectedTotalBytes <= 0L || partFile.length() >= expectedTotalBytes)) {
                        success = true;
                        break;
                    } else {
                        throw new RuntimeException("Incomplete APK download");
                    }
                } catch (final Exception err) {
                    if (cancelled.get()) {
                        partFile.delete();
                        return;
                    }
                    try {
                        Thread.sleep(450L);
                    } catch (InterruptedException ignored) {}
                } finally {
                    activeConnRef.compareAndSet(conn, null);
                    if (conn != null) {
                        try { conn.disconnect(); } catch (Exception ignored) {}
                    }
                }
            }

            if (cancelled.get()) {
                partFile.delete();
                return;
            }

            try {
                if (!success) {
                    throw new RuntimeException("All download attempts failed");
                }

                if (finalFile.exists()) finalFile.delete();
                if (!partFile.renameTo(finalFile) || finalFile.length() < 100_000L) {
                    throw new RuntimeException("Incomplete APK download");
                }

                appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                    .edit()
                    .putLong(KEY_DOWNLOADED_CODE, info.versionCode)
                    .apply();

                MAIN_HANDLER.post(() -> {
                    isUiFlowActive = false;
                    if (progressDialog.isShowing()) progressDialog.dismiss();
                    if (activity.isFinishing() || activity.isDestroyed()) return;

                    try {
                        Uri apkUri = FileProvider.getUriForFile(
                            activity,
                            activity.getPackageName() + ".fileprovider",
                            finalFile
                        );
                        Intent installIntent = new Intent(Intent.ACTION_VIEW);
                        installIntent.setDataAndType(apkUri, "application/vnd.android.package-archive");
                        installIntent.addFlags(
                            Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK
                        );
                        activity.startActivity(installIntent);
                    } catch (Exception e) {
                        try {
                            activity.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(info.apkUrl)));
                        } catch (Exception ignored) {}
                    }
                });
            } catch (final Exception err) {
                partFile.delete();
                MAIN_HANDLER.post(() -> {
                    isUiFlowActive = false;
                    if (!cancelled.get()) {
                        statusText.setText("Download failed. Tap Open in Browser to download directly.");
                        progressBar.setIndeterminate(false);
                        cancelBtn.setText("Close");
                        browserBtn.setVisibility(android.view.View.VISIBLE);
                    }
                });
            }
        });
    }
}
