package com.liujinqi.music;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.media.MediaMetadata;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;

import java.io.File;
import java.io.InputStream;
import java.lang.ref.WeakReference;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class PlaybackService extends Service {
    static final String ACTION_UPDATE = "com.liujinqi.music.UPDATE";
    static final String ACTION_PLAY = "com.liujinqi.music.PLAY";
    static final String ACTION_PAUSE = "com.liujinqi.music.PAUSE";
    static final String ACTION_TOGGLE = "com.liujinqi.music.TOGGLE";
    static final String ACTION_NEXT = "com.liujinqi.music.NEXT";
    static final String ACTION_PREV = "com.liujinqi.music.PREV";
    static final String ACTION_STOP = "com.liujinqi.music.STOP";

    private static final String CHANNEL_ID = "music-playback";
    private static final int NOTIFICATION_ID = 1001;

    interface CommandListener {
        void onPlaybackCommand(String command);
    }

    private static WeakReference<CommandListener> listenerRef;

    static void setCommandListener(CommandListener listener) {
        listenerRef = listener == null ? null : new WeakReference<>(listener);
    }

    private MediaSession mediaSession;
    private NotificationManager notificationManager;
    private AudioManager audioManager;
    private AudioFocusRequest focusRequest;
    private PowerManager.WakeLock wakeLock;
    private ExecutorService executor;

    private String title = "在线音乐";
    private String artist = "";
    private String album = "";
    private String pic = "";
    private boolean playing = false;
    private long positionMs = 0;
    private long durationMs = 0;
    private Bitmap artwork;
    private String artworkKey = "";
    private boolean resumeOnFocusGain = false;

    @Override
    public void onCreate() {
        super.onCreate();
        notificationManager = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        audioManager = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
        executor = Executors.newSingleThreadExecutor();
        createChannel();

        mediaSession = new MediaSession(this, "LiuMusicSession");
        mediaSession.setCallback(new MediaSession.Callback() {
            @Override public void onPlay() { dispatch("play"); }
            @Override public void onPause() { dispatch("pause"); }
            @Override public void onSkipToNext() { dispatch("next"); }
            @Override public void onSkipToPrevious() { dispatch("prev"); }
            @Override public void onSeekTo(long pos) { dispatch("seek:" + (pos / 1000.0)); }
            @Override public void onStop() { dispatch("pause"); }
        });
        mediaSession.setActive(true);

        PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
        if (pm != null) {
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "LiuMusic:Playback");
            wakeLock.setReferenceCounted(false);
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent == null) return START_STICKY;
        String action = intent.getAction();
        if (ACTION_PLAY.equals(action)) { dispatch("play"); return START_STICKY; }
        if (ACTION_PAUSE.equals(action)) { dispatch("pause"); return START_STICKY; }
        if (ACTION_TOGGLE.equals(action)) { dispatch("toggle"); return START_STICKY; }
        if (ACTION_NEXT.equals(action)) { dispatch("next"); return START_STICKY; }
        if (ACTION_PREV.equals(action)) { dispatch("prev"); return START_STICKY; }
        if (ACTION_STOP.equals(action)) {
            dispatch("pause");
            stopForeground(STOP_FOREGROUND_REMOVE);
            stopSelf();
            return START_NOT_STICKY;
        }
        if (ACTION_UPDATE.equals(action)) {
            String newTitle = intent.getStringExtra("title");
            if (newTitle != null && !newTitle.isEmpty()) title = newTitle;
            String newArtist = intent.getStringExtra("artist");
            if (newArtist != null) artist = newArtist;
            String newAlbum = intent.getStringExtra("album");
            if (newAlbum != null) album = newAlbum;
            String newPic = intent.getStringExtra("pic");
            if (newPic != null && !newPic.equals(pic)) {
                pic = newPic;
                artwork = null;
                artworkKey = "";
                loadArtwork(pic);
            }
            playing = intent.getBooleanExtra("playing", playing);
            positionMs = Math.max(0, (long) (intent.getDoubleExtra("position", 0) * 1000));
            durationMs = Math.max(0, (long) (intent.getDoubleExtra("duration", 0) * 1000));
            if (playing) {
                // 不要在这里抢音频焦点：真正出声的是 WebView 的 <audio>，
                // 它自己会申请焦点。服务再申请会把 WebView 的焦点抢走，
                // 歌刚加载完就被系统暂停，点播放箭头也立刻停（真机已现）。
                acquireWakeLock();
            } else {
                releaseWakeLock();
            }
            updateSessionAndNotification();
        }
        return START_STICKY;
    }

    private void dispatch(String command) {
        CommandListener listener = listenerRef == null ? null : listenerRef.get();
        if (listener != null) listener.onPlaybackCommand(command);
    }

    private void createChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O || notificationManager == null) return;
        NotificationChannel channel = new NotificationChannel(
                CHANNEL_ID, "音乐播放", NotificationManager.IMPORTANCE_LOW);
        channel.setDescription("锁屏和通知栏播放控制");
        channel.setShowBadge(false);
        notificationManager.createNotificationChannel(channel);
    }

    private PendingIntent serviceIntent(String action, int requestCode) {
        Intent intent = new Intent(this, PlaybackService.class);
        intent.setAction(action);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) flags |= PendingIntent.FLAG_IMMUTABLE;
        return PendingIntent.getService(this, requestCode, intent, flags);
    }

    private void updateSessionAndNotification() {
        MediaMetadata.Builder metadata = new MediaMetadata.Builder()
                .putString(MediaMetadata.METADATA_KEY_TITLE, title)
                .putString(MediaMetadata.METADATA_KEY_ARTIST, artist)
                .putString(MediaMetadata.METADATA_KEY_ALBUM, album.isEmpty() ? "在线音乐" : album);
        if (durationMs > 0) metadata.putLong(MediaMetadata.METADATA_KEY_DURATION, durationMs);
        if (artwork != null) metadata.putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, artwork);
        mediaSession.setMetadata(metadata.build());

        long actions = PlaybackState.ACTION_PLAY
                | PlaybackState.ACTION_PAUSE
                | PlaybackState.ACTION_PLAY_PAUSE
                | PlaybackState.ACTION_SKIP_TO_NEXT
                | PlaybackState.ACTION_SKIP_TO_PREVIOUS
                | PlaybackState.ACTION_SEEK_TO;
        PlaybackState state = new PlaybackState.Builder()
                .setActions(actions)
                .setState(playing ? PlaybackState.STATE_PLAYING : PlaybackState.STATE_PAUSED,
                        positionMs, playing ? 1.0f : 0.0f)
                .build();
        mediaSession.setPlaybackState(state);

        Intent openIntent = new Intent(this, MainActivity.class);
        openIntent.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        int openFlags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) openFlags |= PendingIntent.FLAG_IMMUTABLE;
        PendingIntent contentIntent = PendingIntent.getActivity(this, 10, openIntent, openFlags);

        Notification.Builder builder;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            builder = new Notification.Builder(this, CHANNEL_ID);
        } else {
            builder = new Notification.Builder(this);
        }
        builder.setSmallIcon(R.drawable.ic_stat_music)
                .setContentTitle(title)
                .setContentText(artist.isEmpty() ? "在线音乐" : artist)
                .setContentIntent(contentIntent)
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .setOnlyAlertOnce(true)
                .setOngoing(playing)
                .setShowWhen(false)
                .addAction(android.R.drawable.ic_media_previous, "上一首", serviceIntent(ACTION_PREV, 11))
                .addAction(playing ? android.R.drawable.ic_media_pause : android.R.drawable.ic_media_play,
                        playing ? "暂停" : "播放", serviceIntent(ACTION_TOGGLE, 12))
                .addAction(android.R.drawable.ic_media_next, "下一首", serviceIntent(ACTION_NEXT, 13))
                .setStyle(new Notification.MediaStyle()
                        .setMediaSession(mediaSession.getSessionToken())
                        .setShowActionsInCompactView(0, 1, 2));
        if (artwork != null) builder.setLargeIcon(artwork);
        Notification notification = builder.build();

        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(NOTIFICATION_ID, notification,
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK);
            } else {
                startForeground(NOTIFICATION_ID, notification);
            }
        } catch (Exception ignored) {
            if (notificationManager != null) notificationManager.notify(NOTIFICATION_ID, notification);
        }
    }

    private void loadArtwork(String source) {
        if (source == null || source.isEmpty() || executor == null) return;
        final String key = source;
        executor.execute(() -> {
            Bitmap bitmap = null;
            try {
                if (source.startsWith("file://")) {
                    String path = Uri.parse(source).getPath();
                    if (path != null && new File(path).isFile()) {
                        bitmap = decodeSampled(path, 512);
                    }
                } else if (source.startsWith("http://") || source.startsWith("https://")) {
                    HttpURLConnection conn = (HttpURLConnection) new URL(source).openConnection();
                    conn.setConnectTimeout(8000);
                    conn.setReadTimeout(8000);
                    conn.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android) LiuMusic/1.0");
                    try (InputStream in = conn.getInputStream()) {
                        bitmap = BitmapFactory.decodeStream(in);
                    } finally {
                        conn.disconnect();
                    }
                }
            } catch (Exception ignored) { }
            if (bitmap != null && key.equals(pic)) {
                final Bitmap loadedBitmap = bitmap;
                new Handler(Looper.getMainLooper()).post(() -> {
                    if (!key.equals(pic)) return;
                    artwork = loadedBitmap;
                    artworkKey = key;
                    updateSessionAndNotification();
                });
            }
        });
    }

    private Bitmap decodeSampled(String path, int maxSize) {
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(path, bounds);
        int sample = 1;
        while (bounds.outWidth / sample > maxSize || bounds.outHeight / sample > maxSize) {
            sample *= 2;
        }
        BitmapFactory.Options opts = new BitmapFactory.Options();
        opts.inSampleSize = sample;
        return BitmapFactory.decodeFile(path, opts);
    }

    private void requestAudioFocus() {
        if (audioManager == null) return;
        AudioManager.OnAudioFocusChangeListener listener = change -> {
            if (change == AudioManager.AUDIOFOCUS_LOSS) {
                resumeOnFocusGain = false;
                dispatch("pause");
            } else if (change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT
                    || change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK) {
                resumeOnFocusGain = playing;
                dispatch("pause");
            } else if (change == AudioManager.AUDIOFOCUS_GAIN && resumeOnFocusGain) {
                resumeOnFocusGain = false;
                dispatch("play");
            }
        };
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            if (focusRequest == null) {
                AudioAttributes attrs = new AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                        .build();
                focusRequest = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                        .setAudioAttributes(attrs)
                        .setOnAudioFocusChangeListener(listener)
                        .setWillPauseWhenDucked(true)
                        .build();
            }
            audioManager.requestAudioFocus(focusRequest);
        } else {
            //noinspection deprecation
            audioManager.requestAudioFocus(listener, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN);
        }
    }

    private void acquireWakeLock() {
        try {
            if (wakeLock != null && !wakeLock.isHeld()) wakeLock.acquire(6L * 60L * 60L * 1000L);
        } catch (Exception ignored) { }
    }

    private void releaseWakeLock() {
        try {
            if (wakeLock != null && wakeLock.isHeld()) wakeLock.release();
        } catch (Exception ignored) { }
    }

    @Override
    public void onDestroy() {
        releaseWakeLock();
        if (mediaSession != null) {
            mediaSession.setActive(false);
            mediaSession.release();
        }
        if (executor != null) executor.shutdownNow();
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
