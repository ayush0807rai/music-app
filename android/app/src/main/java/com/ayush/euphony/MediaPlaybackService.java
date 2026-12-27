package com.ayush.euphony;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.drawable.Icon;
import android.media.MediaMetadata;
import android.media.Rating;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.os.Build;
import android.os.Bundle;
import android.os.IBinder;
import android.os.PowerManager;
import android.os.SystemClock;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class MediaPlaybackService extends Service {
    public static final String CHANNEL_ID = "euphony_playback_channel";
    public static final int NOTIFICATION_ID = 1001;

    public static final String ACTION_UPDATE_METADATA = "com.ayush.euphony.UPDATE_METADATA";
    public static final String ACTION_UPDATE_STATE = "com.ayush.euphony.UPDATE_STATE";
    public static final String ACTION_UPDATE_LIKED = "com.ayush.euphony.UPDATE_LIKED";
    public static final String ACTION_TOGGLE_LIKE = "com.ayush.euphony.ACTION_TOGGLE_LIKE";
    public static final String ACTION_PLAY = "com.ayush.euphony.ACTION_PLAY";
    public static final String ACTION_PAUSE = "com.ayush.euphony.ACTION_PAUSE";
    public static final String ACTION_NEXT = "com.ayush.euphony.ACTION_NEXT";
    public static final String ACTION_PREV = "com.ayush.euphony.ACTION_PREV";
    public static final String ACTION_STOP = "com.ayush.euphony.ACTION_STOP";
    public static final String CUSTOM_ACTION_TOGGLE_LIKE = "TOGGLE_LIKE";

    private MediaSession mediaSession;
    private NotificationManager notificationManager;
    private PowerManager.WakeLock wakeLock;
    private final ExecutorService executor = Executors.newSingleThreadExecutor();

    private String currentTitle = "Euphony";
    private String currentArtist = "";
    private String currentAlbum = "Euphony";
    private String currentArtworkUrl = "";
    private Bitmap currentArtwork = null;
    private long currentDurationMs = 0L;
    private long currentPositionMs = 0L;
    private boolean isPlaying = false;
    private boolean isLiked = false;
    private boolean isForeground = false;

    @Override
    public void onCreate() {
        super.onCreate();
        notificationManager = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        try {
            PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
            if (pm != null) {
                wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Euphony::MediaPlaybackWakeLock");
                wakeLock.setReferenceCounted(false);
            }
        } catch (Exception ignored) {}
        createNotificationChannel();

        mediaSession = new MediaSession(this, "EuphonyMediaSession");
        mediaSession.setRatingType(Rating.RATING_HEART);
        Bundle sessionExtras = new Bundle();
        sessionExtras.putBoolean("android.media.playback.ALWAYS_RESERVE_SPACE_FOR.ACTION_SKIP_TO_PREVIOUS", true);
        sessionExtras.putBoolean("android.media.playback.ALWAYS_RESERVE_SPACE_FOR.ACTION_SKIP_TO_NEXT", true);
        mediaSession.setExtras(sessionExtras);
        mediaSession.setFlags(
            MediaSession.FLAG_HANDLES_MEDIA_BUTTONS |
            MediaSession.FLAG_HANDLES_TRANSPORT_CONTROLS
        );
        mediaSession.setCallback(new MediaSession.Callback() {
            @Override
            public void onPlay() {
                MainActivity.dispatchMediaAction("play", -1);
            }

            @Override
            public void onPause() {
                MainActivity.dispatchMediaAction("pause", -1);
            }

            @Override
            public void onSkipToNext() {
                MainActivity.dispatchMediaAction("next", -1);
            }

            @Override
            public void onSkipToPrevious() {
                MainActivity.dispatchMediaAction("prev", -1);
            }

            @Override
            public void onSeekTo(long pos) {
                currentPositionMs = Math.max(0L, pos);
                updateMediaSessionState();
                MainActivity.dispatchMediaAction("seek", pos / 1000.0);
            }

            @Override
            public void onSetRating(Rating rating) {
                isLiked = rating != null && rating.hasHeart() ? rating.isRated() : !isLiked;
                updateMediaSessionMetadata();
                updateMediaSessionState();
                updateNotification();
                MainActivity.dispatchMediaAction("toggle_like", -1);
            }

            @Override
            public void onCustomAction(String action, Bundle extras) {
                if (CUSTOM_ACTION_TOGGLE_LIKE.equals(action)) {
                    isLiked = !isLiked;
                    updateMediaSessionMetadata();
                    updateMediaSessionState();
                    updateNotification();
                    MainActivity.dispatchMediaAction("toggle_like", -1);
                }
            }

            @Override
            public void onStop() {
                MainActivity.dispatchMediaAction("pause", -1);
                stopSelf();
            }
        });
        mediaSession.setActive(true);
        updateMediaSessionState();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent == null) {
            return START_NOT_STICKY;
        }
        String action = intent.getAction();
        if (ACTION_UPDATE_METADATA.equals(action)) {
            String title = intent.getStringExtra("title");
            String artist = intent.getStringExtra("artist");
            String album = intent.getStringExtra("album");
            String artworkUrl = intent.getStringExtra("artworkUrl");
            long durationMs = intent.getLongExtra("durationMs", 0L);

            currentTitle = (title != null && !title.isEmpty()) ? title : "Euphony";
            currentArtist = (artist != null) ? artist : "";
            currentAlbum = (album != null && !album.isEmpty()) ? album : "Euphony";
            if (durationMs > 0) {
                currentDurationMs = durationMs;
            }
            if (intent.hasExtra("isLiked")) {
                isLiked = intent.getBooleanExtra("isLiked", false);
            }

            if (artworkUrl != null && !artworkUrl.equals(currentArtworkUrl)) {
                currentArtworkUrl = artworkUrl;
                loadArtworkAsync(artworkUrl);
            }
            updateMediaSessionMetadata();
            updateMediaSessionState();
            updateNotification();
        } else if (ACTION_UPDATE_STATE.equals(action)) {
            isPlaying = intent.getBooleanExtra("isPlaying", false);
            currentPositionMs = Math.max(0L, intent.getLongExtra("positionMs", currentPositionMs));
            long durationMs = intent.getLongExtra("durationMs", 0L);
            if (intent.hasExtra("isLiked")) {
                isLiked = intent.getBooleanExtra("isLiked", isLiked);
            }
            if (durationMs > 0 && durationMs != currentDurationMs) {
                currentDurationMs = durationMs;
                updateMediaSessionMetadata();
            }
            updateMediaSessionState();
            updateNotification();
        } else if (ACTION_UPDATE_LIKED.equals(action)) {
            isLiked = intent.getBooleanExtra("isLiked", false);
            updateMediaSessionMetadata();
            updateMediaSessionState();
            updateNotification();
        } else if (ACTION_TOGGLE_LIKE.equals(action)) {
            isLiked = !isLiked;
            updateMediaSessionMetadata();
            updateMediaSessionState();
            updateNotification();
            MainActivity.dispatchMediaAction("toggle_like", -1);
        } else if (ACTION_PLAY.equals(action)) {
            MainActivity.dispatchMediaAction("play", -1);
        } else if (ACTION_PAUSE.equals(action)) {
            MainActivity.dispatchMediaAction("pause", -1);
        } else if (ACTION_NEXT.equals(action)) {
            MainActivity.dispatchMediaAction("next", -1);
        } else if (ACTION_PREV.equals(action)) {
            MainActivity.dispatchMediaAction("prev", -1);
        } else if (ACTION_STOP.equals(action)) {
            isPlaying = false;
            updateMediaSessionState();
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                stopForeground(STOP_FOREGROUND_REMOVE);
            } else {
                stopForeground(true);
            }
            isForeground = false;
            stopSelf();
        }
        return START_NOT_STICKY;
    }

    private void loadArtworkAsync(final String urlStr) {
        if (urlStr == null || !urlStr.startsWith("http")) {
            return;
        }
        executor.execute(() -> {
            Bitmap bmp = null;
            HttpURLConnection conn = null;
            try {
                URL url = new URL(urlStr);
                conn = (HttpURLConnection) url.openConnection();
                conn.setConnectTimeout(6000);
                conn.setReadTimeout(6000);
                conn.setInstanceFollowRedirects(true);
                conn.connect();
                if (conn.getResponseCode() == HttpURLConnection.HTTP_OK) {
                    try (InputStream is = conn.getInputStream()) {
                        Bitmap raw = BitmapFactory.decodeStream(is);
                        if (raw != null) {
                            int maxSize = 512;
                            if (raw.getWidth() > maxSize || raw.getHeight() > maxSize) {
                                float scale = Math.min((float) maxSize / raw.getWidth(), (float) maxSize / raw.getHeight());
                                bmp = Bitmap.createScaledBitmap(raw, Math.round(raw.getWidth() * scale), Math.round(raw.getHeight() * scale), true);
                                if (bmp != raw) raw.recycle();
                            } else {
                                bmp = raw;
                            }
                        }
                    }
                }
            } catch (Exception ignored) {
            } finally {
                if (conn != null) conn.disconnect();
            }
            if (bmp != null && urlStr.equals(currentArtworkUrl)) {
                currentArtwork = bmp;
                updateMediaSessionMetadata();
                updateNotification();
            }
        });
    }

    private void updateMediaSessionMetadata() {
        if (mediaSession == null) return;
        MediaMetadata.Builder builder = new MediaMetadata.Builder()
            .putString(MediaMetadata.METADATA_KEY_TITLE, currentTitle)
            .putString(MediaMetadata.METADATA_KEY_ARTIST, currentArtist)
            .putString(MediaMetadata.METADATA_KEY_ALBUM, currentAlbum)
            .putRating(MediaMetadata.METADATA_KEY_USER_RATING, Rating.newHeartRating(isLiked));
        if (currentDurationMs > 0) {
            builder.putLong(MediaMetadata.METADATA_KEY_DURATION, currentDurationMs);
        }
        if (currentArtwork != null) {
            builder.putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, currentArtwork);
            builder.putBitmap(MediaMetadata.METADATA_KEY_ART, currentArtwork);
        }
        mediaSession.setMetadata(builder.build());
    }

    private void updateMediaSessionState() {
        if (mediaSession == null) return;
        long actions =
            PlaybackState.ACTION_PLAY |
            PlaybackState.ACTION_PAUSE |
            PlaybackState.ACTION_PLAY_PAUSE |
            PlaybackState.ACTION_SKIP_TO_NEXT |
            PlaybackState.ACTION_SKIP_TO_PREVIOUS |
            PlaybackState.ACTION_SEEK_TO |
            PlaybackState.ACTION_SET_RATING |
            PlaybackState.ACTION_STOP;
        int state = isPlaying ? PlaybackState.STATE_PLAYING : PlaybackState.STATE_PAUSED;
        float speed = isPlaying ? 1.0f : 0.0f;
        int heartIcon = isLiked ? R.drawable.ic_heart_filled : R.drawable.ic_heart_outline;
        String heartLabel = isLiked ? "Unlike" : "Like";
        Bundle customExtras = new Bundle();
        customExtras.putBoolean("isLiked", isLiked);
        PlaybackState.CustomAction likeAction = new PlaybackState.CustomAction.Builder(
            CUSTOM_ACTION_TOGGLE_LIKE,
            heartLabel,
            heartIcon
        ).setExtras(customExtras).build();
        PlaybackState playbackState = new PlaybackState.Builder()
            .setActions(actions)
            .addCustomAction(likeAction)
            .setState(state, currentPositionMs, speed, SystemClock.elapsedRealtime())
            .build();
        mediaSession.setPlaybackState(playbackState);
    }

    private void updateNotification() {
        Intent openAppIntent = new Intent(this, MainActivity.class);
        openAppIntent.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        int pendingFlags = PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M ? PendingIntent.FLAG_IMMUTABLE : 0);
        PendingIntent contentIntent = PendingIntent.getActivity(this, 0, openAppIntent, pendingFlags);

        PendingIntent likeIntent = buildServiceIntent(ACTION_TOGGLE_LIKE, 4, pendingFlags);
        PendingIntent prevIntent = buildServiceIntent(ACTION_PREV, 1, pendingFlags);
        PendingIntent playPauseIntent = buildServiceIntent(isPlaying ? ACTION_PAUSE : ACTION_PLAY, 2, pendingFlags);
        PendingIntent nextIntent = buildServiceIntent(ACTION_NEXT, 3, pendingFlags);

        Notification.Action likeNotifAction = new Notification.Action.Builder(
            Icon.createWithResource(this, isLiked ? R.drawable.ic_heart_filled : R.drawable.ic_heart_outline),
            isLiked ? "Unlike" : "Like",
            likeIntent).build();
        Notification.Action prevAction = new Notification.Action.Builder(
            Icon.createWithResource(this, android.R.drawable.ic_media_previous),
            "Previous",
            prevIntent).build();
        Notification.Action playPauseAction = new Notification.Action.Builder(
            Icon.createWithResource(this, isPlaying ? android.R.drawable.ic_media_pause : android.R.drawable.ic_media_play),
            isPlaying ? "Pause" : "Play",
            playPauseIntent).build();
        Notification.Action nextAction = new Notification.Action.Builder(
            Icon.createWithResource(this, android.R.drawable.ic_media_next),
            "Next",
            nextIntent).build();

        Notification.Builder builder = (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
            ? new Notification.Builder(this, CHANNEL_ID)
            : new Notification.Builder(this);

        builder
            .setContentTitle(currentTitle)
            .setContentText(currentArtist)
            .setSubText(currentAlbum)
            .setSmallIcon(R.drawable.ic_music_note_notif)
            .setContentIntent(contentIntent)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setOngoing(isPlaying)
            .setOnlyAlertOnce(true)
            .addAction(prevAction)
            .addAction(playPauseAction)
            .addAction(nextAction)
            .addAction(likeNotifAction)
            .setStyle(new Notification.MediaStyle()
                .setMediaSession(mediaSession.getSessionToken())
                .setShowActionsInCompactView(0, 1, 2));

        if (currentArtwork != null) {
            builder.setLargeIcon(currentArtwork);
        }

        Notification notification = builder.build();

        try {
            if (isPlaying) {
                if (wakeLock != null && !wakeLock.isHeld()) {
                    wakeLock.acquire(4 * 60 * 60 * 1000L);
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK);
                } else {
                    startForeground(NOTIFICATION_ID, notification);
                }
                isForeground = true;
            } else {
                if (wakeLock != null && wakeLock.isHeld()) {
                    wakeLock.release();
                }
                // Satisfy Android 12-17+ startForegroundService contract before detaching when paused
                if (!isForeground) {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK);
                    } else {
                        startForeground(NOTIFICATION_ID, notification);
                    }
                    isForeground = true;
                }
                if (isForeground) {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                        stopForeground(STOP_FOREGROUND_DETACH);
                    } else {
                        stopForeground(false);
                    }
                    isForeground = false;
                }
                if (notificationManager != null) {
                    notificationManager.notify(NOTIFICATION_ID, notification);
                }
            }
        } catch (Exception ignored) {
            if (notificationManager != null) {
                try { notificationManager.notify(NOTIFICATION_ID, notification); } catch (Exception ignored2) {}
            }
        }
    }

    private PendingIntent buildServiceIntent(String action, int requestCode, int flags) {
        Intent intent = new Intent(this, MediaPlaybackService.class);
        intent.setAction(action);
        return PendingIntent.getService(this, requestCode, intent, flags);
    }

    private void createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && notificationManager != null) {
            NotificationChannel channel = new NotificationChannel(
                CHANNEL_ID,
                "Euphony Playback",
                NotificationManager.IMPORTANCE_LOW
            );
            channel.setDescription("Media playback controls for lock screen and status bar");
            channel.setShowBadge(false);
            channel.setLockscreenVisibility(Notification.VISIBILITY_PUBLIC);
            notificationManager.createNotificationChannel(channel);
        }
    }

    @Override
    public void onTaskRemoved(Intent rootIntent) {
        isPlaying = false;
        MainActivity.dispatchMediaAction("pause", -1);
        try {
            if (wakeLock != null && wakeLock.isHeld()) {
                wakeLock.release();
            }
        } catch (Exception ignored) {}
        if (mediaSession != null) {
            try { mediaSession.setActive(false); } catch (Exception ignored) {}
        }
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                stopForeground(STOP_FOREGROUND_REMOVE);
            } else {
                stopForeground(true);
            }
            isForeground = false;
            if (notificationManager != null) {
                notificationManager.cancel(NOTIFICATION_ID);
            }
        } catch (Exception ignored) {}
        stopSelf();
        super.onTaskRemoved(rootIntent);
    }

    @Override
    public void onDestroy() {
        super.onDestroy();
        try {
            if (wakeLock != null && wakeLock.isHeld()) {
                wakeLock.release();
            }
        } catch (Exception ignored) {}
        if (mediaSession != null) {
            mediaSession.setActive(false);
            mediaSession.release();
            mediaSession = null;
        }
        executor.shutdownNow();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
