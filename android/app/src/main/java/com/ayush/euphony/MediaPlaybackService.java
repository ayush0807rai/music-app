package com.ayush.euphony;

import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.OptIn;
import androidx.media3.common.HeartRating;
import androidx.media3.common.MediaItem;
import androidx.media3.common.MediaMetadata;
import androidx.media3.common.Player;
import androidx.media3.common.Rating;
import androidx.media3.common.SimpleBasePlayer;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.session.CommandButton;
import androidx.media3.session.DefaultMediaNotificationProvider;
import androidx.media3.session.MediaSession;
import androidx.media3.session.MediaSessionService;
import androidx.media3.session.SessionCommand;
import androidx.media3.session.SessionResult;
import com.google.common.collect.ImmutableList;
import com.google.common.util.concurrent.Futures;
import com.google.common.util.concurrent.ListenableFuture;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

@OptIn(markerClass = UnstableApi.class)
public class MediaPlaybackService extends MediaSessionService {
    public static final String ACTION_UPDATE_METADATA = "com.ayush.euphony.ACTION_UPDATE_METADATA";
    public static final String ACTION_UPDATE_STATE = "com.ayush.euphony.ACTION_UPDATE_STATE";
    public static final String ACTION_UPDATE_LIKED = "com.ayush.euphony.ACTION_UPDATE_LIKED";
    public static final String ACTION_TOGGLE_LIKE = "com.ayush.euphony.ACTION_TOGGLE_LIKE";
    public static final String ACTION_STOP = "com.ayush.euphony.ACTION_STOP";

    private static final String CUSTOM_ACTION_TOGGLE_LIKE = "com.ayush.euphony.TOGGLE_LIKE";
    private static final String CHANNEL_ID = "euphony_playback_channel";
    private static final int NOTIFICATION_ID = 1001;
    private static volatile boolean activelyPlaying = false;

    public static boolean isActivelyPlaying() {
        return activelyPlaying;
    }

    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private PowerManager.WakeLock wakeLock;
    private EuphonyBridgePlayer bridgePlayer;
    private MediaSession mediaSession;

    private String currentTitle = "Euphony";
    private String currentArtist = "";
    private String currentAlbum = "Euphony";
    private String currentArtworkUrl = "";
    private byte[] currentArtworkBytes = null;
    private boolean isPlaying = false;
    private boolean isLiked = false;
    private boolean hasLoadedTrack = false;
    private boolean pendingForegroundStart = false;
    private long currentPositionMs = 0L;
    private long lastPositionSyncElapsedMs = 0L;
    private long currentDurationMs = 0L;

    @Override
    public void onCreate() {
        super.onCreate();
        createNotificationChannel();

        PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
        if (pm != null) {
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Euphony::MediaPlaybackWakeLock");
            wakeLock.setReferenceCounted(false);
        }

        DefaultMediaNotificationProvider notificationProvider =
            new DefaultMediaNotificationProvider.Builder(this)
                .setChannelId(CHANNEL_ID)
                .setNotificationId(NOTIFICATION_ID)
                .build();
        notificationProvider.setSmallIcon(R.drawable.ic_music_note_notif);
        setMediaNotificationProvider(notificationProvider);

        bridgePlayer = new EuphonyBridgePlayer(Looper.getMainLooper());

        Intent openAppIntent = new Intent(this, MainActivity.class);
        openAppIntent.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        int pendingFlags = PendingIntent.FLAG_UPDATE_CURRENT |
            (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M ? PendingIntent.FLAG_IMMUTABLE : 0);
        PendingIntent sessionActivityIntent = PendingIntent.getActivity(this, 0, openAppIntent, pendingFlags);

        Bundle sessionExtras = new Bundle();
        sessionExtras.putBoolean("android.media.playback.ALWAYS_RESERVE_SPACE_FOR.ACTION_SKIP_TO_PREVIOUS", true);
        sessionExtras.putBoolean("android.media.playback.ALWAYS_RESERVE_SPACE_FOR.ACTION_SKIP_TO_NEXT", true);

        ImmutableList<CommandButton> buttons = buildCustomButtons();
        mediaSession = new MediaSession.Builder(this, bridgePlayer)
            .setId("euphony_media_session")
            .setSessionActivity(sessionActivityIntent)
            .setSessionExtras(sessionExtras)
            .setMediaButtonPreferences(buttons)
            .setCallback(new MediaSessionCallback())
            .build();
        mediaSession.setCustomLayout(buttons);
        addSession(mediaSession);
    }

    private ImmutableList<CommandButton> buildCustomButtons() {
        int iconConst = isLiked ? CommandButton.ICON_HEART_FILLED : CommandButton.ICON_HEART_UNFILLED;
        int customRes = isLiked ? R.drawable.ic_heart_filled : R.drawable.ic_heart_outline;
        String label = isLiked ? "Unlike" : "Like";
        Bundle extras = new Bundle();
        extras.putBoolean("isLiked", isLiked);
        SessionCommand command = new SessionCommand(CUSTOM_ACTION_TOGGLE_LIKE, Bundle.EMPTY);
        CommandButton heartButton = new CommandButton.Builder(iconConst)
            .setDisplayName(label)
            .setCustomIconResId(customRes)
            .setSessionCommand(command)
            .setExtras(extras)
            .setSlots(CommandButton.SLOT_BACK_SECONDARY, CommandButton.SLOT_OVERFLOW)
            .setEnabled(true)
            .build();
        return ImmutableList.of(heartButton);
    }

    private void syncButtonsAndState(boolean forceNotificationUpdate, boolean forceForeground) {
        if (forceForeground) {
            pendingForegroundStart = true;
        }
        if (bridgePlayer != null) {
            bridgePlayer.notifyStateChanged();
        }
        if (mediaSession != null) {
            ImmutableList<CommandButton> buttons = buildCustomButtons();
            mediaSession.setMediaButtonPreferences(buttons);
            mediaSession.setCustomLayout(buttons);
            if (forceNotificationUpdate && hasLoadedTrack) {
                try {
                    triggerNotificationUpdate();
                } catch (Exception ignored) {}
            }
        }
    }

    @Override
    public void onUpdateNotification(@NonNull MediaSession session, boolean startInForegroundRequired) {
        boolean requireFg = startInForegroundRequired || pendingForegroundStart || isPlaying;
        pendingForegroundStart = false;
        super.onUpdateNotification(session, requireFg);
    }

    private void updateWakeLock() {
        activelyPlaying = isPlaying;
        try {
            if (isPlaying) {
                if (wakeLock != null && !wakeLock.isHeld()) {
                    wakeLock.acquire(4 * 60 * 60 * 1000L);
                }
            } else {
                if (wakeLock != null && wakeLock.isHeld()) {
                    wakeLock.release();
                }
            }
        } catch (Exception ignored) {}
    }

    @Override
    public int onStartCommand(@Nullable Intent intent, int flags, int startId) {
        if (intent == null) {
            return super.onStartCommand(null, flags, startId);
        }
        String action = intent.getAction();
        if (ACTION_UPDATE_METADATA.equals(action)) {
            hasLoadedTrack = true;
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
                currentArtworkBytes = null;
                loadArtworkAsync(artworkUrl);
            }
            syncButtonsAndState(true, true);
            return START_NOT_STICKY;
        } else if (ACTION_UPDATE_STATE.equals(action)) {
            hasLoadedTrack = true;
            boolean prevPlaying = isPlaying;
            boolean prevLiked = isLiked;
            long prevDuration = currentDurationMs;

            isPlaying = intent.getBooleanExtra("isPlaying", false);
            currentPositionMs = Math.max(0L, intent.getLongExtra("positionMs", currentPositionMs));
            lastPositionSyncElapsedMs = SystemClock.elapsedRealtime();
            long durationMs = intent.getLongExtra("durationMs", 0L);
            if (durationMs > 0) {
                currentDurationMs = durationMs;
            }
            if (intent.hasExtra("isLiked")) {
                isLiked = intent.getBooleanExtra("isLiked", isLiked);
            }

            updateWakeLock();

            boolean importantChanged = (prevPlaying != isPlaying) || (prevLiked != isLiked) || (prevDuration != currentDurationMs);
            if (importantChanged) {
                syncButtonsAndState(true, isPlaying);
            } else if (bridgePlayer != null) {
                bridgePlayer.notifyStateChanged();
            }
            return START_NOT_STICKY;
        } else if (ACTION_UPDATE_LIKED.equals(action)) {
            isLiked = intent.getBooleanExtra("isLiked", false);
            syncButtonsAndState(hasLoadedTrack, isPlaying);
            return START_NOT_STICKY;
        } else if (ACTION_TOGGLE_LIKE.equals(action)) {
            isLiked = !isLiked;
            syncButtonsAndState(hasLoadedTrack, isPlaying);
            MainActivity.dispatchMediaAction("toggle_like", -1);
            return START_NOT_STICKY;
        } else if (ACTION_STOP.equals(action)) {
            isPlaying = false;
            hasLoadedTrack = false;
            updateWakeLock();
            if (bridgePlayer != null) {
                bridgePlayer.notifyStateChanged();
            }
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                    stopForeground(STOP_FOREGROUND_REMOVE);
                } else {
                    stopForeground(true);
                }
            } catch (Exception ignored) {}
            stopSelf();
            return START_NOT_STICKY;
        }
        return super.onStartCommand(intent, flags, startId);
    }

    private void loadArtworkAsync(final String urlStr) {
        if (urlStr == null || !urlStr.startsWith("http")) {
            return;
        }
        executor.execute(() -> {
            byte[] encoded = null;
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
                            Bitmap scaled = raw;
                            int maxSize = 512;
                            if (raw.getWidth() > maxSize || raw.getHeight() > maxSize) {
                                float scale = Math.min((float) maxSize / raw.getWidth(), (float) maxSize / raw.getHeight());
                                scaled = Bitmap.createScaledBitmap(raw, Math.round(raw.getWidth() * scale), Math.round(raw.getHeight() * scale), true);
                            }
                            ByteArrayOutputStream baos = new ByteArrayOutputStream();
                            scaled.compress(Bitmap.CompressFormat.JPEG, 85, baos);
                            encoded = baos.toByteArray();
                            if (scaled != raw) {
                                scaled.recycle();
                            }
                            raw.recycle();
                        }
                    }
                }
            } catch (Exception ignored) {
            } finally {
                if (conn != null) conn.disconnect();
            }
            if (encoded != null && urlStr.equals(currentArtworkUrl)) {
                final byte[] resultBytes = encoded;
                if (bridgePlayer != null) {
                    bridgePlayer.getApplicationLooper();
                    new android.os.Handler(Looper.getMainLooper()).post(() -> {
                        if (urlStr.equals(currentArtworkUrl)) {
                            currentArtworkBytes = resultBytes;
                            syncButtonsAndState(true, isPlaying);
                        }
                    });
                }
            }
        });
    }

    private long estimatedPositionMs() {
        if (!isPlaying || lastPositionSyncElapsedMs <= 0L) {
            return currentPositionMs;
        }
        long elapsed = Math.max(0L, SystemClock.elapsedRealtime() - lastPositionSyncElapsedMs);
        long pos = currentPositionMs + elapsed;
        return currentDurationMs > 0L ? Math.min(pos, currentDurationMs) : pos;
    }

    private void createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationManager manager = getSystemService(NotificationManager.class);
            if (manager != null) {
                NotificationChannel channel = new NotificationChannel(
                    CHANNEL_ID,
                    "Euphony Playback",
                    NotificationManager.IMPORTANCE_LOW
                );
                channel.setDescription("Media playback controls for lock screen and status bar");
                channel.setShowBadge(false);
                channel.setLockscreenVisibility(android.app.Notification.VISIBILITY_PUBLIC);
                manager.createNotificationChannel(channel);
            }
        }
    }

    @Nullable
    @Override
    public MediaSession onGetSession(@NonNull MediaSession.ControllerInfo controllerInfo) {
        return mediaSession;
    }

    @Override
    public void onTaskRemoved(@Nullable Intent rootIntent) {
        isPlaying = false;
        hasLoadedTrack = false;
        updateWakeLock();
        MainActivity.dispatchMediaAction("pause", -1);
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                stopForeground(STOP_FOREGROUND_REMOVE);
            } else {
                stopForeground(true);
            }
        } catch (Exception ignored) {}
        stopSelf();
        super.onTaskRemoved(rootIntent);
    }

    @Override
    public void onDestroy() {
        isPlaying = false;
        activelyPlaying = false;
        updateWakeLock();
        if (mediaSession != null) {
            mediaSession.release();
            mediaSession = null;
        }
        if (bridgePlayer != null) {
            bridgePlayer.release();
            bridgePlayer = null;
        }
        executor.shutdownNow();
        super.onDestroy();
    }

    private class MediaSessionCallback implements MediaSession.Callback {
        @NonNull
        @Override
        public MediaSession.ConnectionResult onConnect(
            @NonNull MediaSession session,
            @NonNull MediaSession.ControllerInfo controller
        ) {
            MediaSession.ConnectionResult base = MediaSession.Callback.super.onConnect(session, controller);
            return new MediaSession.ConnectionResult.AcceptedResultBuilder(session)
                .setAvailableSessionCommands(
                    base.availableSessionCommands.buildUpon()
                        .add(new SessionCommand(CUSTOM_ACTION_TOGGLE_LIKE, Bundle.EMPTY))
                        .add(SessionCommand.COMMAND_CODE_SESSION_SET_RATING)
                        .build()
                )
                .setAvailablePlayerCommands(base.availablePlayerCommands)
                .setMediaButtonPreferences(buildCustomButtons())
                .setCustomLayout(buildCustomButtons())
                .build();
        }

        @NonNull
        @Override
        public ListenableFuture<SessionResult> onCustomCommand(
            @NonNull MediaSession session,
            @NonNull MediaSession.ControllerInfo controller,
            @NonNull SessionCommand customCommand,
            @NonNull Bundle args
        ) {
            if (CUSTOM_ACTION_TOGGLE_LIKE.equals(customCommand.customAction)) {
                isLiked = !isLiked;
                syncButtonsAndState(true, isPlaying);
                MainActivity.dispatchMediaAction("toggle_like", -1);
                return Futures.immediateFuture(new SessionResult(SessionResult.RESULT_SUCCESS));
            }
            return MediaSession.Callback.super.onCustomCommand(session, controller, customCommand, args);
        }

        @NonNull
        @Override
        public ListenableFuture<SessionResult> onSetRating(
            @NonNull MediaSession session,
            @NonNull MediaSession.ControllerInfo controller,
            @NonNull Rating rating
        ) {
            boolean targetLiked = (rating instanceof HeartRating)
                ? ((HeartRating) rating).isHeart()
                : !isLiked;
            if (targetLiked != isLiked) {
                isLiked = targetLiked;
                syncButtonsAndState(true, isPlaying);
                MainActivity.dispatchMediaAction("toggle_like", -1);
            }
            return Futures.immediateFuture(new SessionResult(SessionResult.RESULT_SUCCESS));
        }
    }

    private class EuphonyBridgePlayer extends SimpleBasePlayer {
        private final Player.Commands supportedCommands = new Player.Commands.Builder()
            .addAll(
                Player.COMMAND_PLAY_PAUSE,
                Player.COMMAND_PREPARE,
                Player.COMMAND_STOP,
                Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM,
                Player.COMMAND_SEEK_TO_DEFAULT_POSITION,
                Player.COMMAND_SEEK_TO_NEXT,
                Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM,
                Player.COMMAND_SEEK_TO_PREVIOUS,
                Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM,
                Player.COMMAND_GET_CURRENT_MEDIA_ITEM,
                Player.COMMAND_GET_TIMELINE,
                Player.COMMAND_GET_METADATA,
                Player.COMMAND_SET_MEDIA_ITEM
            )
            .build();

        EuphonyBridgePlayer(Looper looper) {
            super(looper);
        }

        void notifyStateChanged() {
            invalidateState();
        }

        @NonNull
        @Override
        protected State getState() {
            MediaMetadata.Builder metaBuilder = new MediaMetadata.Builder()
                .setTitle(currentTitle)
                .setArtist(currentArtist)
                .setAlbumTitle(currentAlbum)
                .setIsPlayable(true)
                .setMediaType(MediaMetadata.MEDIA_TYPE_MUSIC)
                .setUserRating(new HeartRating(isLiked));

            if (currentArtworkBytes != null) {
                metaBuilder.setArtworkData(currentArtworkBytes, MediaMetadata.PICTURE_TYPE_FRONT_COVER);
            } else if (currentArtworkUrl != null && currentArtworkUrl.startsWith("http")) {
                metaBuilder.setArtworkUri(Uri.parse(currentArtworkUrl));
            }
            MediaMetadata metadata = metaBuilder.build();

            State.Builder stateBuilder = new State.Builder()
                .setAvailableCommands(supportedCommands)
                .setPlayWhenReady(isPlaying, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
                .setPlaybackState(hasLoadedTrack ? Player.STATE_READY : Player.STATE_IDLE)
                .setContentPositionMs(MediaPlaybackService.this::estimatedPositionMs);

            if (hasLoadedTrack) {
                MediaItem item = new MediaItem.Builder()
                    .setMediaId("euphony_current")
                    .setMediaMetadata(metadata)
                    .build();
                MediaItemData.Builder itemData = new MediaItemData.Builder("euphony_current")
                    .setMediaItem(item)
                    .setMediaMetadata(metadata)
                    .setIsSeekable(true);
                if (currentDurationMs > 0L) {
                    itemData.setDurationUs(currentDurationMs * 1000L);
                }
                stateBuilder
                    .setPlaylist(ImmutableList.of(itemData.build()))
                    .setCurrentMediaItemIndex(0);
            }
            return stateBuilder.build();
        }

        @NonNull
        @Override
        protected ListenableFuture<?> handleSetPlayWhenReady(boolean playWhenReady) {
            isPlaying = playWhenReady;
            lastPositionSyncElapsedMs = SystemClock.elapsedRealtime();
            updateWakeLock();
            invalidateState();
            MainActivity.dispatchMediaAction(playWhenReady ? "play" : "pause", -1);
            return Futures.immediateVoidFuture();
        }

        @NonNull
        @Override
        protected ListenableFuture<?> handleSeek(int mediaItemIndex, long positionMs, int seekCommand) {
            if (seekCommand == Player.COMMAND_SEEK_TO_NEXT || seekCommand == Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM) {
                MainActivity.dispatchMediaAction("next", -1);
            } else if (seekCommand == Player.COMMAND_SEEK_TO_PREVIOUS || seekCommand == Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM) {
                MainActivity.dispatchMediaAction("prev", -1);
            } else {
                long targetMs = Math.max(0L, positionMs);
                currentPositionMs = targetMs;
                lastPositionSyncElapsedMs = SystemClock.elapsedRealtime();
                invalidateState();
                MainActivity.dispatchMediaAction("seek", targetMs / 1000.0);
            }
            return Futures.immediateVoidFuture();
        }

        @NonNull
        @Override
        protected ListenableFuture<?> handleStop() {
            isPlaying = false;
            updateWakeLock();
            invalidateState();
            MainActivity.dispatchMediaAction("pause", -1);
            return Futures.immediateVoidFuture();
        }
    }
}
