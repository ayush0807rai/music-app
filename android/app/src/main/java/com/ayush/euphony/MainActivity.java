package com.ayush.euphony;

import android.Manifest;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.view.Window;
import android.webkit.JavascriptInterface;
import android.webkit.WebSettings;
import android.webkit.WebView;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.core.view.WindowInsetsControllerCompat;
import com.getcapacitor.BridgeActivity;
import java.lang.ref.WeakReference;

public class MainActivity extends BridgeActivity {
    private static WeakReference<MainActivity> instanceRef = new WeakReference<>(null);
    private static volatile boolean appForeground = false;
    private int lastTopInsetDp = 0;

    public static boolean isAppForeground() {
        return appForeground;
    }
    private int lastBottomInsetDp = 0;
    private String pendingOAuthUrl = null;
    private String pendingAppLinkUrl = null;

    private void handleOAuthIntent(Intent intent) {
        if (intent == null) return;
        Uri data = intent.getData();
        if (data != null) {
            final String incomingUrl = data.toString();
            if ("com.ayush.euphony".equals(data.getScheme()) && "auth-callback".equals(data.getHost())) {
                pendingOAuthUrl = incomingUrl;
                dispatchOAuthCallback(incomingUrl);
            } else if ("https".equals(data.getScheme()) && "euphony-music.vercel.app".equals(data.getHost())) {
                if (incomingUrl.contains("access_token=") || incomingUrl.contains("code=")) {
                    pendingOAuthUrl = incomingUrl;
                    dispatchOAuthCallback(incomingUrl);
                } else if (data.getQueryParameter("song") != null || data.getQueryParameter("jam") != null) {
                    pendingAppLinkUrl = incomingUrl;
                    dispatchAppLink(incomingUrl);
                }
            }
        }
    }

    private void dispatchAppLink(final String appLinkUrl) {
        if (appLinkUrl == null || appLinkUrl.isEmpty()) return;
        runOnUiThread(() -> {
            try {
                WebView webView = getBridge().getWebView();
                if (webView != null) {
                    String safeUrl = appLinkUrl.replace("\\", "\\\\").replace("'", "\\'");
                    String js = "window.dispatchEvent(new CustomEvent('euphony-app-link',{detail:{url:'" + safeUrl + "'}}));";
                    webView.evaluateJavascript(js, null);
                }
            } catch (Exception ignored) {}
        });
    }

    private void dispatchOAuthCallback(final String callbackUrl) {
        if (callbackUrl == null || callbackUrl.isEmpty()) return;
        runOnUiThread(() -> {
            try {
                WebView webView = getBridge().getWebView();
                if (webView != null) {
                    String safeUrl = callbackUrl.replace("\\", "\\\\").replace("'", "\\'");
                    String js = "window.dispatchEvent(new CustomEvent('euphony-oauth-callback',{detail:{url:'" + safeUrl + "'}}));";
                    webView.evaluateJavascript(js, null);
                }
            } catch (Exception ignored) {}
        });
    }

    public static void dispatchMediaAction(final String action, final double positionSec) {
        final MainActivity activity = instanceRef.get();
        if (activity == null) return;
        activity.runOnUiThread(() -> {
            try {
                WebView webView = activity.getBridge().getWebView();
                if (webView != null) {
                    String js = String.format(
                        java.util.Locale.US,
                        "window.dispatchEvent(new CustomEvent('euphony-native-media-action',{detail:{action:'%s',position:%f}}));",
                        action,
                        positionSec
                    );
                    webView.evaluateJavascript(js, null);
                }
            } catch (Exception ignored) {}
        });
    }

    private void injectSafeAreaInsets() {
        try {
            Window window = getWindow();
            if (window != null) {
                WindowInsetsCompat rootInsets = ViewCompat.getRootWindowInsets(window.getDecorView());
                if (rootInsets != null) {
                    Insets sysBars = rootInsets.getInsets(WindowInsetsCompat.Type.statusBars() | WindowInsetsCompat.Type.displayCutout());
                    Insets navBars = rootInsets.getInsets(WindowInsetsCompat.Type.navigationBars() | WindowInsetsCompat.Type.tappableElement());
                    float density = getResources().getDisplayMetrics().density;
                    if (density <= 0f) density = 1f;
                    int topDp = Math.round(sysBars.top / density);
                    int bottomDp = Math.round(navBars.bottom / density);
                    if (topDp > 0) lastTopInsetDp = topDp;
                    lastBottomInsetDp = bottomDp;
                }
            }
            WebView webView = getBridge().getWebView();
            if (webView != null) {
                String js = String.format(
                    java.util.Locale.US,
                    "if(document&&document.documentElement&&document.documentElement.style){document.documentElement.style.setProperty('--native-safe-top','%dpx');document.documentElement.style.setProperty('--native-safe-bottom','%dpx');}",
                    lastTopInsetDp,
                    lastBottomInsetDp
                );
                webView.evaluateJavascript(js, null);
            }
        } catch (Exception ignored) {}
    }

    @Override
    public void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        instanceRef = new WeakReference<>(this);

        try {
            Window window = getWindow();
            if (window != null) {
                WindowCompat.setDecorFitsSystemWindows(window, false);
                window.setStatusBarColor(Color.TRANSPARENT);
                window.setNavigationBarColor(Color.TRANSPARENT);
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    window.setStatusBarContrastEnforced(false);
                    window.setNavigationBarContrastEnforced(false);
                }

                WindowInsetsControllerCompat insetsController = WindowCompat.getInsetsController(window, window.getDecorView());
                if (insetsController != null) {
                    insetsController.setAppearanceLightStatusBars(false);
                    insetsController.setAppearanceLightNavigationBars(false);
                }

                ViewCompat.setOnApplyWindowInsetsListener(window.getDecorView(), (v, windowInsets) -> {
                    Insets sysBars = windowInsets.getInsets(WindowInsetsCompat.Type.statusBars() | WindowInsetsCompat.Type.displayCutout());
                    Insets navBars = windowInsets.getInsets(WindowInsetsCompat.Type.navigationBars() | WindowInsetsCompat.Type.tappableElement());
                    float density = getResources().getDisplayMetrics().density;
                    if (density <= 0f) density = 1f;
                    lastTopInsetDp = Math.round(sysBars.top / density);
                    lastBottomInsetDp = Math.round(navBars.bottom / density);
                    injectSafeAreaInsets();
                    return windowInsets;
                });
            }
        } catch (Exception ignored) {}

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                ActivityCompat.requestPermissions(this, new String[]{Manifest.permission.POST_NOTIFICATIONS}, 101);
            }
        }

        try {
            WebView webView = getBridge().getWebView();
            if (webView != null) {
                WebSettings settings = webView.getSettings();
                settings.setMediaPlaybackRequiresUserGesture(false);
                webView.setBackgroundColor(Color.parseColor("#02103A"));
                webView.addJavascriptInterface(new NativeMediaBridge(), "EuphonyNativeMedia");
                webView.postDelayed(this::injectSafeAreaInsets, 400);
                webView.postDelayed(this::injectSafeAreaInsets, 1200);
                webView.postDelayed(this::injectSafeAreaInsets, 2500);
            }
        } catch (Exception ignored) {}

        handleOAuthIntent(getIntent());

        AppUpdateManager.ensureNotificationChannel(this);
        AppUpdateManager.cleanupStaleUpdates(this, false);
        AppUpdateManager.showJustUpdatedNoticeIfNeeded(this);
        AppUpdateCheckService.schedulePeriodic(this, false);
        AppUpdateAlarmReceiver.schedule(this);
        ListeningReminderManager.ensureScheduled(this, false);
        boolean triggerUpdate = getIntent() != null && getIntent().getBooleanExtra(AppUpdateManager.EXTRA_TRIGGER_UPDATE, false);
        AppUpdateManager.checkAndPromptInApp(this, triggerUpdate);
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == 101 && grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
            AppUpdateManager.onNotificationPermissionGranted(this);
        }
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleOAuthIntent(intent);
        if (intent != null && intent.getBooleanExtra(AppUpdateManager.EXTRA_TRIGGER_UPDATE, false)) {
            AppUpdateManager.checkAndPromptInApp(this, true);
        }
    }

    @Override
    public void onResume() {
        super.onResume();
        appForeground = true;
        instanceRef = new WeakReference<>(this);
        AppUpdateManager.onActivityResumed(this);
        try { ViewCompat.requestApplyInsets(getWindow().getDecorView()); } catch (Exception ignored) {}
        injectSafeAreaInsets();
        if (pendingOAuthUrl != null) {
            final String url = pendingOAuthUrl;
            try {
                WebView webView = getBridge().getWebView();
                if (webView != null) {
                    webView.postDelayed(() -> dispatchOAuthCallback(url), 300);
                }
            } catch (Exception ignored) {}
        }
        if (pendingAppLinkUrl != null) {
            final String url = pendingAppLinkUrl;
            try {
                WebView webView = getBridge().getWebView();
                if (webView != null) {
                    webView.postDelayed(() -> dispatchAppLink(url), 300);
                }
            } catch (Exception ignored) {}
        }
    }

    @Override
    public void onPause() {
        appForeground = false;
        super.onPause();
    }

    @Override
    public void onDestroy() {
        appForeground = false;
        super.onDestroy();
    }

    public class NativeMediaBridge {
        @JavascriptInterface
        public void updateMetadata(String title, String artist, String album, String artworkUrl, double durationSec, boolean isLiked) {
            try {
                Intent intent = new Intent(MainActivity.this, MediaPlaybackService.class);
                intent.setAction(MediaPlaybackService.ACTION_UPDATE_METADATA);
                intent.putExtra("title", title != null ? title : "Euphony");
                intent.putExtra("artist", artist != null ? artist : "");
                intent.putExtra("album", album != null ? album : "Euphony");
                intent.putExtra("artworkUrl", artworkUrl != null ? artworkUrl : "");
                intent.putExtra("durationMs", durationSec > 0 ? (long) (durationSec * 1000.0) : 0L);
                intent.putExtra("isLiked", isLiked);
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    startForegroundService(intent);
                } else {
                    startService(intent);
                }
            } catch (Exception ignored) {}
        }

        @JavascriptInterface
        public void updatePlaybackState(boolean isPlaying, double positionSec, double durationSec) {
            try {
                Intent intent = new Intent(MainActivity.this, MediaPlaybackService.class);
                intent.setAction(MediaPlaybackService.ACTION_UPDATE_STATE);
                intent.putExtra("isPlaying", isPlaying);
                intent.putExtra("positionMs", positionSec >= 0 ? (long) (positionSec * 1000.0) : 0L);
                intent.putExtra("durationMs", durationSec > 0 ? (long) (durationSec * 1000.0) : 0L);
                if (isPlaying && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    startForegroundService(intent);
                } else {
                    startService(intent);
                }
            } catch (Exception ignored) {}
        }

        @JavascriptInterface
        public void updateLikedState(boolean isLiked) {
            try {
                Intent intent = new Intent(MainActivity.this, MediaPlaybackService.class);
                intent.setAction(MediaPlaybackService.ACTION_UPDATE_LIKED);
                intent.putExtra("isLiked", isLiked);
                startService(intent);
            } catch (Exception ignored) {}
        }

        @JavascriptInterface
        public void stop() {
            try {
                Intent intent = new Intent(MainActivity.this, MediaPlaybackService.class);
                intent.setAction(MediaPlaybackService.ACTION_STOP);
                startService(intent);
            } catch (Exception ignored) {}
        }

        @JavascriptInterface
        public String getAppVersion() {
            return AppUpdateManager.getInstalledVersionName(MainActivity.this);
        }

        @JavascriptInterface
        public String consumePendingOAuthUrl() {
            String url = pendingOAuthUrl;
            pendingOAuthUrl = null;
            return url != null ? url : "";
        }

        @JavascriptInterface
        public String consumePendingAppLinkUrl() {
            String url = pendingAppLinkUrl;
            pendingAppLinkUrl = null;
            return url != null ? url : "";
        }

        @JavascriptInterface
        public void openAuthTab(final String url) {
            if (url == null || url.isEmpty()) return;
            runOnUiThread(() -> {
                try {
                    Intent intent = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
                    Bundle customTabExtras = new Bundle();
                    customTabExtras.putBinder("android.support.customtabs.extra.SESSION", null);
                    intent.putExtras(customTabExtras);
                    intent.putExtra("android.support.customtabs.extra.TOOLBAR_COLOR", Color.parseColor("#000000"));
                    startActivity(intent);
                } catch (Exception ignored) {}
            });
        }

        @JavascriptInterface
        public void setStatusBarAppearance(final boolean lightBackground) {
            AppUpdateManager.setAppLightTheme(MainActivity.this, lightBackground);
            runOnUiThread(() -> {
                try {
                    Window window = getWindow();
                    if (window != null) {
                        window.setStatusBarColor(Color.TRANSPARENT);
                        window.setNavigationBarColor(Color.TRANSPARENT);
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                            window.setStatusBarContrastEnforced(false);
                            window.setNavigationBarContrastEnforced(false);
                        }
                        WindowInsetsControllerCompat controller = WindowCompat.getInsetsController(window, window.getDecorView());
                        if (controller != null) {
                            controller.setAppearanceLightStatusBars(lightBackground);
                            controller.setAppearanceLightNavigationBars(lightBackground);
                        }
                    }
                    injectSafeAreaInsets();
                } catch (Exception ignored) {}
            });
        }
    }
}
