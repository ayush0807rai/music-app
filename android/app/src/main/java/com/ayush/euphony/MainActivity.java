package com.ayush.euphony;

import android.Manifest;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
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
    private int lastTopInsetDp = 0;
    private int lastBottomInsetDp = 0;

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
            WebView webView = getBridge().getWebView();
            if (webView != null) {
                String js = String.format(
                    java.util.Locale.US,
                    "document.documentElement.style.setProperty('--native-safe-top','%dpx');document.documentElement.style.setProperty('--native-safe-bottom','%dpx');",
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

                WindowInsetsControllerCompat insetsController = WindowCompat.getInsetsController(window, window.getDecorView());
                if (insetsController != null) {
                    insetsController.setAppearanceLightStatusBars(false);
                    insetsController.setAppearanceLightNavigationBars(false);
                }

                ViewCompat.setOnApplyWindowInsetsListener(window.getDecorView(), (v, windowInsets) -> {
                    Insets sysBars = windowInsets.getInsets(WindowInsetsCompat.Type.statusBars() | WindowInsetsCompat.Type.displayCutout());
                    Insets navBars = windowInsets.getInsets(WindowInsetsCompat.Type.navigationBars());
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
                webView.addJavascriptInterface(new NativeMediaBridge(), "EuphonyNativeMedia");
                webView.postDelayed(this::injectSafeAreaInsets, 400);
                webView.postDelayed(this::injectSafeAreaInsets, 1200);
            }
        } catch (Exception ignored) {}
    }

    @Override
    public void onResume() {
        super.onResume();
        instanceRef = new WeakReference<>(this);
        injectSafeAreaInsets();
    }

    public class NativeMediaBridge {
        @JavascriptInterface
        public void updateMetadata(String title, String artist, String album, String artworkUrl, double durationSec) {
            try {
                Intent intent = new Intent(MainActivity.this, MediaPlaybackService.class);
                intent.setAction(MediaPlaybackService.ACTION_UPDATE_METADATA);
                intent.putExtra("title", title != null ? title : "Euphony");
                intent.putExtra("artist", artist != null ? artist : "");
                intent.putExtra("album", album != null ? album : "Euphony");
                intent.putExtra("artworkUrl", artworkUrl != null ? artworkUrl : "");
                intent.putExtra("durationMs", durationSec > 0 ? (long) (durationSec * 1000.0) : 0L);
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
        public void stop() {
            try {
                Intent intent = new Intent(MainActivity.this, MediaPlaybackService.class);
                intent.setAction(MediaPlaybackService.ACTION_STOP);
                startService(intent);
            } catch (Exception ignored) {}
        }

        @JavascriptInterface
        public void setStatusBarAppearance(final boolean lightBackground) {
            runOnUiThread(() -> {
                try {
                    Window window = getWindow();
                    if (window != null) {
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
