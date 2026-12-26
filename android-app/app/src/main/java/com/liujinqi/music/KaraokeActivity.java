package com.liujinqi.music;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ContentValues;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.graphics.Matrix;
import android.graphics.RectF;
import android.graphics.SurfaceTexture;
import android.hardware.camera2.CameraAccessException;
import android.hardware.camera2.CameraCaptureSession;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraDevice;
import android.hardware.camera2.CameraManager;
import android.hardware.camera2.CaptureRequest;
import android.hardware.camera2.params.StreamConfigurationMap;
import android.media.AudioAttributes;
import android.media.MediaPlayer;
import android.media.MediaRecorder;
import android.media.PlaybackParams;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.provider.MediaStore;
import android.provider.Settings;
import android.util.Log;
import android.util.Size;
import android.view.Gravity;
import android.view.Surface;
import android.view.TextureView;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 全民K歌式页面：前置摄像头预览 + 歌词滚动 + 原生 MediaPlayer 伴奏（可升降调/调音量）
 * + MediaRecorder 录像（麦克风收人声，外放时伴奏一起录进去）。
 * 录完保存到手机相册 Movies/在线音乐K歌，再用系统分享发微信等；没有服务器也能保存。
 */
public final class KaraokeActivity extends Activity {
    private static final String TAG = "LiuMusicKaraoke";
    private static final int REQ_PERMISSIONS = 2001;
    private static final int REQ_STORAGE = 2002;
    private static final String ALBUM_DIR = "在线音乐K歌";

    private String title = "未知歌曲";
    private String artist = "";
    private String songUrl = "";
    private String lrcUrl = "";
    private boolean localSong = false;
    private List<KaraokeLogic.LyricLine> lyricLines = new ArrayList<>();

    private TextureView previewView;
    private TextView titleView;
    private TextView lyricPrevView;
    private TextView lyricCurView;
    private TextView lyricNextView;
    private TextView pitchLabelView;
    private TextView statusView;
    private TextView countdownView;
    private Button recordButton;
    private Button previewPlayButton;
    private Button flipButton;
    private LinearLayout permissionPanel;

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private HandlerThread cameraThread;
    private Handler cameraHandler;
    private CameraDevice cameraDevice;
    private CameraCaptureSession captureSession;
    private String cameraId;
    private boolean useFrontCamera = true; // 默认前置，点「翻转」切换
    private boolean cameraOpening = false;
    private int sensorOrientation = 270;
    private Size videoSize = new Size(1280, 720);
    private Size previewSize = new Size(1280, 720);
    private Surface previewSurface;

    private MediaPlayer player;
    private boolean playerPrepared = false;
    private boolean playerError = false;
    private boolean playerDownloading = false;
    private boolean playerTrial = false;
    private int semitones = 0;
    private float accompanimentVolume = 0.8f;

    private MediaRecorder recorder;
    private Surface recorderSurface;
    private File tempRecording;
    private boolean recording = false;
    private boolean startingRecording = false;
    private long recordingStartedAt = 0;

    private ExecutorService executor;
    private ExecutorService downloadExecutor;
    private boolean destroyed = false;

    private final Runnable tickRunnable = new Runnable() {
        @Override
        public void run() {
            updateLyricsAndTimer();
            mainHandler.postDelayed(this, 120);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        executor = Executors.newSingleThreadExecutor();
        downloadExecutor = Executors.newSingleThreadExecutor();
        Intent intent = getIntent();
        title = safe(intent.getStringExtra("title"), "未知歌曲");
        artist = safe(intent.getStringExtra("artist"), "");
        songUrl = safe(intent.getStringExtra("url"), "");
        lrcUrl = safe(intent.getStringExtra("lrc"), "");
        localSong = intent.getBooleanExtra("local", false);
        lyricLines = parseLyricsJson(intent.getStringExtra("lyrics"));

        buildUi();
        titleView.setText(artist.isEmpty() ? title : title + " · " + artist);
        if (lyricLines.isEmpty() && (lrcUrl.startsWith("http://") || lrcUrl.startsWith("https://"))) {
            fetchLyrics();
        }
        updateLyricsAndTimer();

        if (songUrl.isEmpty()) {
            statusView.setText("这首歌没有伴奏地址，先回去选一首能播的歌");
            recordButton.setEnabled(false);
            previewPlayButton.setEnabled(false);
        } else {
            preparePlayer();
        }

        if (hasCameraAndMic()) {
            permissionPanel.setVisibility(View.GONE);
            startCameraThread();
            if (previewView.isAvailable()) openCamera();
        } else {
            permissionPanel.setVisibility(View.VISIBLE);
            requestPermissions(new String[]{Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO},
                    REQ_PERMISSIONS);
        }
        mainHandler.post(tickRunnable);
    }

    // ---------- 界面 ----------

    private void buildUi() {
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);

        previewView = new TextureView(this);
        previewView.setLayoutParams(new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        previewView.setSurfaceTextureListener(new TextureView.SurfaceTextureListener() {
            @Override
            public void onSurfaceTextureAvailable(SurfaceTexture surface, int width, int height) {
                if (hasCameraAndMic()) {
                    if (cameraThread == null) startCameraThread();
                    openCamera();
                }
            }

            @Override
            public void onSurfaceTextureSizeChanged(SurfaceTexture surface, int width, int height) {
                configureTransform(width, height);
            }

            @Override
            public boolean onSurfaceTextureDestroyed(SurfaceTexture surface) {
                return true;
            }

            @Override
            public void onSurfaceTextureUpdated(SurfaceTexture surface) { }
        });
        root.addView(previewView);

        // 顶部：返回 / 歌名 / 我的作品
        LinearLayout topBar = new LinearLayout(this);
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        topBar.setGravity(Gravity.CENTER_VERTICAL);
        topBar.setPadding(dp(10), dp(6), dp(10), dp(6));
        topBar.setBackgroundColor(Color.argb(110, 0, 0, 0));
        Button backButton = smallButton("‹ 返回");
        backButton.setOnClickListener(v -> finish());
        topBar.addView(backButton);
        titleView = new TextView(this);
        titleView.setTextColor(Color.WHITE);
        titleView.setTextSize(16);
        titleView.setSingleLine(true);
        titleView.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams titleParams = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        titleView.setLayoutParams(titleParams);
        topBar.addView(titleView);
        Button worksButton = smallButton("我的作品");
        worksButton.setOnClickListener(v -> startActivity(new Intent(this, WorksActivity.class)));
        topBar.addView(worksButton);
        // 右上角翻转：前后摄像头切换
        flipButton = smallButton("翻转");
        GradientDrawable flipBg = new GradientDrawable();
        flipBg.setColor(Color.argb(120, 0, 0, 0));
        flipBg.setCornerRadius(dp(999));
        flipBg.setStroke(dp(1), Color.argb(160, 255, 255, 255));
        flipButton.setBackground(flipBg);
        LinearLayout.LayoutParams flipParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        flipParams.leftMargin = dp(8);
        flipButton.setLayoutParams(flipParams);
        flipButton.setOnClickListener(v -> flipCamera());
        topBar.addView(flipButton);
        FrameLayout.LayoutParams topParams = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        topParams.gravity = Gravity.TOP;
        root.addView(topBar, topParams);

        // 歌词：上一句 / 当前句大字 / 下一句
        LinearLayout lyricBox = new LinearLayout(this);
        lyricBox.setOrientation(LinearLayout.VERTICAL);
        lyricBox.setGravity(Gravity.CENTER_HORIZONTAL);
        lyricBox.setPadding(dp(18), dp(10), dp(18), dp(10));
        lyricBox.setBackgroundColor(Color.argb(90, 0, 0, 0));
        lyricPrevView = lyricText(15, Color.argb(200, 255, 255, 255));
        lyricCurView = lyricText(26, Color.rgb(245, 197, 24));
        lyricCurView.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        lyricNextView = lyricText(15, Color.argb(200, 255, 255, 255));
        lyricBox.addView(lyricPrevView);
        lyricBox.addView(lyricCurView);
        lyricBox.addView(lyricNextView);
        FrameLayout.LayoutParams lyricParams = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lyricParams.gravity = Gravity.TOP;
        lyricParams.topMargin = dp(64);
        root.addView(lyricBox, lyricParams);

        countdownView = new TextView(this);
        countdownView.setTextColor(Color.WHITE);
        countdownView.setTextSize(96);
        countdownView.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        countdownView.setGravity(Gravity.CENTER);
        countdownView.setVisibility(View.GONE);
        FrameLayout.LayoutParams countdownParams = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        root.addView(countdownView, countdownParams);

        // 底部控制区
        LinearLayout controls = new LinearLayout(this);
        controls.setOrientation(LinearLayout.VERTICAL);
        controls.setPadding(dp(16), dp(10), dp(16), dp(16));
        controls.setBackgroundColor(Color.argb(165, 0, 0, 0));

        statusView = new TextView(this);
        statusView.setTextColor(Color.WHITE);
        statusView.setTextSize(15);
        statusView.setGravity(Gravity.CENTER);
        statusView.setText("伴奏加载中…");
        controls.addView(statusView);

        LinearLayout pitchRow = new LinearLayout(this);
        pitchRow.setOrientation(LinearLayout.HORIZONTAL);
        pitchRow.setGravity(Gravity.CENTER_VERTICAL);
        pitchRow.setPadding(0, dp(8), 0, 0);
        Button downButton = bigButton("降调");
        downButton.setOnClickListener(v -> changePitch(-1));
        pitchLabelView = new TextView(this);
        pitchLabelView.setText(KaraokeLogic.pitchLabel(semitones));
        pitchLabelView.setTextColor(Color.rgb(245, 197, 24));
        pitchLabelView.setTextSize(20);
        pitchLabelView.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        pitchLabelView.setGravity(Gravity.CENTER);
        pitchLabelView.setLayoutParams(new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        Button upButton = bigButton("升调");
        upButton.setOnClickListener(v -> changePitch(1));
        pitchRow.addView(downButton);
        pitchRow.addView(pitchLabelView);
        pitchRow.addView(upButton);
        controls.addView(pitchRow);

        LinearLayout volumeRow = new LinearLayout(this);
        volumeRow.setOrientation(LinearLayout.HORIZONTAL);
        volumeRow.setGravity(Gravity.CENTER_VERTICAL);
        volumeRow.setPadding(0, dp(4), 0, 0);
        TextView volumeLabel = new TextView(this);
        volumeLabel.setText("伴奏音量");
        volumeLabel.setTextColor(Color.WHITE);
        volumeLabel.setTextSize(15);
        volumeRow.addView(volumeLabel);
        SeekBar volumeBar = new SeekBar(this);
        volumeBar.setMax(100);
        volumeBar.setProgress(80);
        volumeBar.setLayoutParams(new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        volumeBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                accompanimentVolume = progress / 100f;
                if (player != null) {
                    try { player.setVolume(accompanimentVolume, accompanimentVolume); }
                    catch (Exception ignored) { }
                }
            }

            @Override public void onStartTrackingTouch(SeekBar seekBar) { }
            @Override public void onStopTrackingTouch(SeekBar seekBar) { }
        });
        volumeRow.addView(volumeBar);
        controls.addView(volumeRow);

        TextView hint = new TextView(this);
        hint.setText("想把伴奏录进去就外放，别戴耳机；戴耳机录出来只有人声。录完自动存到手机相册。");
        hint.setTextColor(Color.argb(215, 255, 255, 255));
        hint.setTextSize(13);
        hint.setGravity(Gravity.CENTER);
        hint.setPadding(0, dp(2), 0, dp(8));
        controls.addView(hint);

        LinearLayout actionRow = new LinearLayout(this);
        actionRow.setOrientation(LinearLayout.HORIZONTAL);
        actionRow.setGravity(Gravity.CENTER_VERTICAL);
        previewPlayButton = bigButton("▶ 试听伴奏");
        previewPlayButton.setLayoutParams(new LinearLayout.LayoutParams(0, dp(58), 1f));
        previewPlayButton.setOnClickListener(v -> togglePreviewPlay());
        recordButton = bigButton("● 开始录制");
        recordButton.setTextColor(Color.WHITE);
        recordButton.setBackgroundColor(Color.rgb(214, 40, 57));
        LinearLayout.LayoutParams recordParams = new LinearLayout.LayoutParams(0, dp(58), 1.4f);
        recordParams.leftMargin = dp(10);
        recordButton.setLayoutParams(recordParams);
        recordButton.setOnClickListener(v -> {
            if (recording) stopRecordingAndSave();
            else startRecordingFlow();
        });
        actionRow.addView(previewPlayButton);
        actionRow.addView(recordButton);
        controls.addView(actionRow);

        FrameLayout.LayoutParams controlsParams = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        controlsParams.gravity = Gravity.BOTTOM;
        root.addView(controls, controlsParams);

        // 权限被拒时的说明面板
        permissionPanel = new LinearLayout(this);
        permissionPanel.setOrientation(LinearLayout.VERTICAL);
        permissionPanel.setGravity(Gravity.CENTER);
        permissionPanel.setPadding(dp(28), dp(28), dp(28), dp(28));
        permissionPanel.setBackgroundColor(Color.argb(225, 10, 10, 12));
        TextView permissionText = new TextView(this);
        permissionText.setText("K歌录像要用摄像头和麦克风。\n点下面按钮允许；要是点了拒绝，就去手机「设置 → 应用 → 在线音乐 → 权限」把摄像头和麦克风打开，再回来。");
        permissionText.setTextColor(Color.WHITE);
        permissionText.setTextSize(17);
        permissionText.setGravity(Gravity.CENTER);
        permissionPanel.addView(permissionText);
        Button allowButton = bigButton("允许摄像头和麦克风");
        LinearLayout.LayoutParams allowParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(56));
        allowParams.topMargin = dp(18);
        allowButton.setLayoutParams(allowParams);
        allowButton.setOnClickListener(v -> requestPermissions(
                new String[]{Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO}, REQ_PERMISSIONS));
        permissionPanel.addView(allowButton);
        Button settingsButton = bigButton("去设置里开");
        LinearLayout.LayoutParams settingsParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(56));
        settingsParams.topMargin = dp(10);
        settingsButton.setLayoutParams(settingsParams);
        settingsButton.setOnClickListener(v -> {
            try {
                Intent intent = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.parse("package:" + getPackageName()));
                startActivity(intent);
            } catch (Exception ignored) { }
        });
        permissionPanel.addView(settingsButton);
        permissionPanel.setVisibility(View.GONE);
        root.addView(permissionPanel, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // 摄像头画面铺满，但按钮、歌词和底部控制区避开状态栏/导航栏/刘海，
        // 不再写死顶部 36dp 猜状态栏高度。
        WindowInsetsHelper.apply(this, root, false, false, (left, top, right, bottom) -> {
            topBar.setPadding(dp(10) + left, dp(6) + top, dp(10) + right, dp(6));
            lyricParams.topMargin = dp(64) + top;
            lyricBox.setLayoutParams(lyricParams);
            controls.setPadding(dp(16) + left, dp(10), dp(16) + right, dp(16) + bottom);
            permissionPanel.setPadding(dp(28) + left, dp(28) + top,
                    dp(28) + right, dp(28) + bottom);
        });

        setContentView(root);
    }

    private Button smallButton(String text) {
        Button button = new Button(this);
        button.setText(text);
        button.setTextSize(15);
        button.setTextColor(Color.WHITE);
        button.setBackgroundColor(Color.argb(70, 255, 255, 255));
        button.setMinHeight(dp(44));
        button.setPadding(dp(14), 0, dp(14), 0);
        return button;
    }

    private Button bigButton(String text) {
        Button button = new Button(this);
        button.setText(text);
        button.setTextSize(18);
        button.setTextColor(Color.WHITE);
        button.setBackgroundColor(Color.argb(80, 255, 255, 255));
        button.setMinHeight(dp(52));
        button.setPadding(dp(18), 0, dp(18), 0);
        return button;
    }

    private TextView lyricText(int sizeSp, int color) {
        TextView view = new TextView(this);
        view.setTextSize(sizeSp);
        view.setTextColor(color);
        view.setGravity(Gravity.CENTER);
        view.setShadowLayer(6, 0, 2, Color.BLACK);
        return view;
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    // ---------- 权限 ----------

    private boolean hasCameraAndMic() {
        return checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
                && checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED;
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_PERMISSIONS) {
            if (hasCameraAndMic()) {
                permissionPanel.setVisibility(View.GONE);
                if (cameraThread == null) startCameraThread();
                if (previewView.isAvailable() && cameraDevice == null) openCamera();
            } else {
                permissionPanel.setVisibility(View.VISIBLE);
                toast("没允许摄像头和麦克风，录不了。点「允许」或去设置里开。");
            }
        }
    }

    // ---------- 伴奏（原生播放，绕开网页没声音） ----------

    /**
     * 伴奏先下载到缓存再播本地文件：直连 meting 重定向地址在 liu 的手机上没声音，
     * 原生下载存歌是成功的，所以 K歌伴奏也走下载。已存本地的歌直接用本地文件。
     */
    private void preparePlayer() {
        if (playerDownloading || playerPrepared) return;
        playerError = false;
        playerTrial = false;
        if (localSong || songUrl.startsWith("file://")) {
            setupPlayerWithSource(songUrl);
            return;
        }
        playerDownloading = true;
        recordButton.setEnabled(false);
        previewPlayButton.setEnabled(false);
        statusView.setText("伴奏下载中…");
        downloadExecutor.execute(() -> {
            try {
                AudioCache.Result result = AudioCache.ensureCached(this, songUrl,
                        (percent, done, total) -> mainHandler.post(() -> {
                            if (!destroyed && playerDownloading) {
                                statusView.setText(percent >= 0
                                        ? "伴奏下载中 " + percent + "%"
                                        : "伴奏下载中…");
                            }
                        }),
                        () -> destroyed);
                mainHandler.post(() -> {
                    playerDownloading = false;
                    if (destroyed) return;
                    if (CacheLogic.isTrialDuration(result.durationMs)) {
                        AudioCache.deleteCached(this, songUrl);
                        playerTrial = true;
                        playerError = true;
                        statusView.setText("这首是付费/试听，不能K歌，回去换一首完整的");
                        recordButton.setEnabled(false);
                        previewPlayButton.setEnabled(false);
                        return;
                    }
                    setupPlayerWithSource(result.file.getAbsolutePath());
                });
            } catch (AudioCache.CancelledException e) {
                mainHandler.post(() -> playerDownloading = false);
            } catch (Exception e) {
                Log.w(TAG, "download accompaniment failed", e);
                mainHandler.post(() -> {
                    playerDownloading = false;
                    if (destroyed) return;
                    playerError = true;
                    statusView.setText("伴奏下载失败：检查网络/代理，点「重试下载」再试");
                    previewPlayButton.setText("↻ 重试下载");
                    previewPlayButton.setEnabled(true);
                    recordButton.setEnabled(true);
                });
            }
        });
    }

    private void setupPlayerWithSource(String source) {
        if (player != null) {
            try { player.release(); } catch (Exception ignored) { }
            player = null;
        }
        playerPrepared = false;
        player = new MediaPlayer();
        player.setAudioAttributes(new AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                .build());
        player.setOnPreparedListener(mp -> {
            playerPrepared = true;
            int durationMs = mp.getDuration();
            if (!localSong && CacheLogic.isTrialDuration(durationMs)) {
                playerTrial = true;
                playerError = true;
                statusView.setText("这首是付费/试听，不能K歌，回去换一首完整的");
                recordButton.setEnabled(false);
                previewPlayButton.setEnabled(false);
                return;
            }
            applyPitchAndVolume();
            previewPlayButton.setText("▶ 试听伴奏");
            previewPlayButton.setEnabled(true);
            recordButton.setEnabled(true);
            statusView.setText("伴奏好了（" + KaraokeLogic.formatDuration(durationMs)
                    + "），调好升降调，点「开始录制」");
        });
        player.setOnErrorListener((mp, what, extra) -> {
            playerError = true;
            playerPrepared = false;
            statusView.setText("伴奏播放失败：点「重试下载」再试，或换一首");
            previewPlayButton.setText("↻ 重试下载");
            previewPlayButton.setEnabled(true);
            recordButton.setEnabled(true);
            return true;
        });
        player.setOnCompletionListener(mp -> {
            previewPlayButton.setText("▶ 试听伴奏");
            if (recording) stopRecordingAndSave();
        });
        try {
            player.setDataSource(source);
            player.prepareAsync();
        } catch (Exception e) {
            playerError = true;
            statusView.setText("伴奏打开失败：点「重试下载」再试，或换一首");
            previewPlayButton.setText("↻ 重试下载");
            previewPlayButton.setEnabled(true);
            recordButton.setEnabled(true);
            Log.w(TAG, "setupPlayerWithSource failed", e);
        }
    }

    private void applyPitchAndVolume() {
        if (player == null) return;
        try { player.setVolume(accompanimentVolume, accompanimentVolume); }
        catch (Exception ignored) { }
        try {
            PlaybackParams params = new PlaybackParams();
            params.setSpeed(1.0f);
            params.setPitch(KaraokeLogic.pitchFactor(semitones));
            player.setPlaybackParams(params);
        } catch (Exception e) {
            Log.w(TAG, "setPlaybackParams failed", e);
        }
    }

    private void changePitch(int delta) {
        int next = KaraokeLogic.clampSemitones(semitones + delta);
        if (next == semitones) {
            toast(delta > 0 ? "已经升到最高了（升6调）" : "已经降到最低了（降6调）");
            return;
        }
        semitones = next;
        pitchLabelView.setText(KaraokeLogic.pitchLabel(semitones));
        // 播放中实时变调；没在播时只记下来，开始播时再套用（避免 setPlaybackParams 把暂停的歌带起来）
        if (player != null && playerPrepared && safeIsPlaying()) applyPitchAndVolume();
    }

    private boolean safeIsPlaying() {
        try { return player != null && player.isPlaying(); }
        catch (Exception e) { return false; }
    }

    private void togglePreviewPlay() {
        if (recording || startingRecording) return;
        if (!playerPrepared) {
            if (playerDownloading) {
                toast("伴奏还在下载，等一下");
            } else if (playerTrial) {
                toast("这首是付费/试听，不能K歌，换一首完整的");
            } else if (playerError) {
                previewPlayButton.setText("▶ 试听伴奏");
                preparePlayer(); // 重新下载伴奏
            } else {
                toast("伴奏还在加载，等一下");
            }
            return;
        }
        try {
            if (player.isPlaying()) {
                player.pause();
                previewPlayButton.setText("▶ 试听伴奏");
            } else {
                applyPitchAndVolume();
                player.start();
                previewPlayButton.setText("❚❚ 暂停试听");
            }
        } catch (Exception e) {
            toast("伴奏播放失败，换一首试试");
        }
    }

    // ---------- 歌词 ----------

    private List<KaraokeLogic.LyricLine> parseLyricsJson(String json) {
        List<KaraokeLogic.LyricLine> lines = new ArrayList<>();
        if (json == null || json.isEmpty()) return lines;
        try {
            JSONArray array = new JSONArray(json);
            for (int i = 0; i < array.length(); i++) {
                JSONObject item = array.optJSONObject(i);
                if (item == null) continue;
                String text = item.optString("text").trim();
                if (text.isEmpty()) continue;
                long timeMs = Math.round(item.optDouble("t", 0) * 1000.0);
                lines.add(new KaraokeLogic.LyricLine(Math.max(0, timeMs), text));
            }
            Collections.sort(lines, (a, b) -> Long.compare(a.timeMs, b.timeMs));
        } catch (Exception ignored) { }
        return lines;
    }

    private void fetchLyrics() {
        executor.execute(() -> {
            try {
                HttpURLConnection conn = (HttpURLConnection) new URL(lrcUrl).openConnection();
                conn.setConnectTimeout(10000);
                conn.setReadTimeout(15000);
                conn.setRequestProperty("Referer", "https://music.163.com/");
                StringBuilder builder = new StringBuilder();
                try (InputStream in = conn.getInputStream()) {
                    byte[] buffer = new byte[16 * 1024];
                    int n;
                    int total = 0;
                    while ((n = in.read(buffer)) >= 0 && total < 1024 * 1024) {
                        builder.append(new String(buffer, 0, n, StandardCharsets.UTF_8));
                        total += n;
                    }
                } finally {
                    conn.disconnect();
                }
                List<KaraokeLogic.LyricLine> lines = KaraokeLogic.parseLrc(builder.toString());
                mainHandler.post(() -> {
                    if (!destroyed && lyricLines.isEmpty() && !lines.isEmpty()) {
                        lyricLines = lines;
                        updateLyricsAndTimer();
                    }
                });
            } catch (Exception ignored) { }
        });
    }

    private void updateLyricsAndTimer() {
        if (destroyed) return;
        long positionMs = 0;
        if (player != null && playerPrepared) {
            try { positionMs = player.getCurrentPosition(); } catch (Exception ignored) { }
        }
        if (lyricLines.isEmpty()) {
            lyricPrevView.setText("");
            lyricCurView.setText("暂无歌词");
            lyricNextView.setText("");
        } else {
            int index = KaraokeLogic.lyricIndexAt(lyricLines, positionMs);
            if (index < 0) {
                lyricPrevView.setText("");
                lyricCurView.setText("♪ 前奏 ♪");
                lyricNextView.setText(lyricLines.get(0).text);
            } else {
                lyricPrevView.setText(index > 0 ? lyricLines.get(index - 1).text : "");
                lyricCurView.setText(lyricLines.get(index).text);
                lyricNextView.setText(index + 1 < lyricLines.size()
                        ? lyricLines.get(index + 1).text : "");
            }
        }
        if (recording) {
            long elapsed = System.currentTimeMillis() - recordingStartedAt;
            statusView.setText("🔴 录制中 " + KaraokeLogic.formatDuration(elapsed)
                    + " · " + KaraokeLogic.pitchLabel(semitones));
        }
    }

    // ---------- 摄像头预览 ----------

    private void startCameraThread() {
        cameraThread = new HandlerThread("karaoke-camera");
        cameraThread.start();
        cameraHandler = new Handler(cameraThread.getLooper());
    }

    /** 找指定朝向的摄像头 id；没有返回 null。 */
    private String findCameraId(boolean front) {
        try {
            CameraManager manager = (CameraManager) getSystemService(CAMERA_SERVICE);
            for (String id : manager.getCameraIdList()) {
                CameraCharacteristics characteristics = manager.getCameraCharacteristics(id);
                Integer facing = characteristics.get(CameraCharacteristics.LENS_FACING);
                int wanted = front ? CameraCharacteristics.LENS_FACING_FRONT
                        : CameraCharacteristics.LENS_FACING_BACK;
                if (facing != null && facing == wanted) return id;
            }
        } catch (Exception e) {
            Log.w(TAG, "findCameraId failed", e);
        }
        return null;
    }

    /** 翻转摄像头：录制中不让翻，切换时先关旧的再开新的。 */
    private void flipCamera() {
        if (recording || startingRecording) {
            toast("录制中不能翻转，录完再翻");
            return;
        }
        if (!hasCameraAndMic()) {
            permissionPanel.setVisibility(View.VISIBLE);
            return;
        }
        if (cameraOpening) return;
        boolean targetFront = !useFrontCamera;
        if (findCameraId(targetFront) == null) {
            toast(targetFront ? "这台手机没找到前置摄像头" : "这台手机没找到后置摄像头");
            return;
        }
        useFrontCamera = targetFront;
        closeCamera();
        openCamera();
        toast(useFrontCamera ? "已翻到前置摄像头" : "已翻到后置摄像头");
    }

    private void closeCamera() {
        if (captureSession != null) {
            try { captureSession.close(); } catch (Exception ignored) { }
            captureSession = null;
        }
        if (cameraDevice != null) {
            try { cameraDevice.close(); } catch (Exception ignored) { }
            cameraDevice = null;
        }
        if (previewSurface != null) {
            try { previewSurface.release(); } catch (Exception ignored) { }
            previewSurface = null;
        }
        cameraOpening = false;
    }

    private void openCamera() {
        if (!hasCameraAndMic() || cameraDevice != null || cameraOpening) return;
        try {
            CameraManager manager = (CameraManager) getSystemService(CAMERA_SERVICE);
            String chosen = findCameraId(useFrontCamera);
            if (chosen == null) chosen = findCameraId(!useFrontCamera);
            if (chosen == null) {
                toast("这台手机没找到摄像头");
                return;
            }
            cameraId = chosen;
            CameraCharacteristics characteristics = manager.getCameraCharacteristics(cameraId);
            Integer facing = characteristics.get(CameraCharacteristics.LENS_FACING);
            if (facing != null) {
                useFrontCamera = facing == CameraCharacteristics.LENS_FACING_FRONT;
            }
            Integer orientation = characteristics.get(CameraCharacteristics.SENSOR_ORIENTATION);
            sensorOrientation = orientation == null ? (useFrontCamera ? 270 : 90) : orientation;
            StreamConfigurationMap map = characteristics.get(
                    CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);
            if (map != null) {
                videoSize = chooseVideoSize(map.getOutputSizes(MediaRecorder.class));
                previewSize = choosePreviewSize(map.getOutputSizes(SurfaceTexture.class), videoSize);
            }
            SurfaceTexture texture = previewView.getSurfaceTexture();
            if (texture == null) return;
            texture.setDefaultBufferSize(previewSize.getWidth(), previewSize.getHeight());
            configureTransform(previewView.getWidth(), previewView.getHeight());
            cameraOpening = true;
            manager.openCamera(cameraId, new CameraDevice.StateCallback() {
                @Override
                public void onOpened(CameraDevice camera) {
                    cameraOpening = false;
                    if (destroyed) {
                        camera.close();
                        return;
                    }
                    cameraDevice = camera;
                    createSession(false);
                }

                @Override
                public void onDisconnected(CameraDevice camera) {
                    camera.close();
                    if (cameraDevice == camera) cameraDevice = null;
                    cameraOpening = false;
                }

                @Override
                public void onError(CameraDevice camera, int error) {
                    camera.close();
                    if (cameraDevice == camera) cameraDevice = null;
                    cameraOpening = false;
                    mainHandler.post(() -> toast("摄像头打开失败，关掉其他用摄像头的 App 再试"));
                }
            }, cameraHandler);
        } catch (CameraAccessException | SecurityException e) {
            cameraOpening = false;
            Log.w(TAG, "openCamera failed", e);
            toast("摄像头打开失败，检查权限后再试");
        }
    }

    private Size chooseVideoSize(Size[] sizes) {
        if (sizes == null || sizes.length == 0) return new Size(1280, 720);
        Size best = null;
        for (Size size : sizes) {
            if (size.getWidth() == 1280 && size.getHeight() == 720) return size;
            if (size.getWidth() > 1920 || size.getHeight() > 1080) continue;
            if (size.getWidth() < 640 || size.getHeight() < 480) continue;
            if (best == null || (long) size.getWidth() * size.getHeight()
                    > (long) best.getWidth() * best.getHeight()) {
                best = size;
            }
        }
        return best == null ? sizes[0] : best;
    }

    private Size choosePreviewSize(Size[] sizes, Size video) {
        if (sizes == null || sizes.length == 0) return video;
        double videoAspect = (double) video.getWidth() / video.getHeight();
        Size best = null;
        for (Size size : sizes) {
            if (size.getWidth() > 1920) continue;
            double aspect = (double) size.getWidth() / size.getHeight();
            if (Math.abs(aspect - videoAspect) > 0.05) continue;
            if (best == null || size.getWidth() > best.getWidth()) best = size;
        }
        return best == null ? video : best;
    }

    /**
     * 预览完整显示整个画面（fit，不裁切）：人完整、变小，上下留黑边没关系，
     * 和录制画面比例一致、所见即所得。前置镜像（像照镜子），后置不镜像。竖屏固定。
     */
    private void configureTransform(int viewWidth, int viewHeight) {
        if (viewWidth <= 0 || viewHeight <= 0) return;
        Matrix matrix = new Matrix();
        RectF viewRect = new RectF(0, 0, viewWidth, viewHeight);
        float centerX = viewRect.centerX();
        float centerY = viewRect.centerY();
        RectF bufferRect = new RectF(0, 0, previewSize.getHeight(), previewSize.getWidth());
        bufferRect.offset(centerX - bufferRect.centerX(), centerY - bufferRect.centerY());
        matrix.setRectToRect(viewRect, bufferRect, Matrix.ScaleToFit.FILL);
        float scale = (float) CacheLogic.fitScale(viewWidth, viewHeight,
                previewSize.getWidth(), previewSize.getHeight());
        matrix.postScale(scale, scale, centerX, centerY);
        if (useFrontCamera) matrix.postScale(-1f, 1f, centerX, centerY);
        previewView.setTransform(matrix);
    }

    private void createSession(boolean withRecorder) {
        if (cameraDevice == null) return;
        try {
            if (captureSession != null) {
                captureSession.close();
                captureSession = null;
            }
            SurfaceTexture texture = previewView.getSurfaceTexture();
            if (texture == null) return;
            texture.setDefaultBufferSize(previewSize.getWidth(), previewSize.getHeight());
            previewSurface = new Surface(texture);
            List<Surface> surfaces = new ArrayList<>();
            surfaces.add(previewSurface);
            if (withRecorder && recorderSurface != null) surfaces.add(recorderSurface);
            cameraDevice.createCaptureSession(surfaces, new CameraCaptureSession.StateCallback() {
                @Override
                public void onConfigured(CameraCaptureSession session) {
                    captureSession = session;
                    startRepeating(withRecorder);
                }

                @Override
                public void onConfigureFailed(CameraCaptureSession session) {
                    mainHandler.post(() -> {
                        toast("摄像头启动失败，退出重进试试");
                        if (startingRecording) abortStartingRecording();
                    });
                }
            }, cameraHandler);
        } catch (CameraAccessException e) {
            Log.w(TAG, "createSession failed", e);
            if (startingRecording) abortStartingRecording();
        }
    }

    private void startRepeating(boolean withRecorder) {
        if (cameraDevice == null || captureSession == null) return;
        try {
            int template = withRecorder ? CameraDevice.TEMPLATE_RECORD : CameraDevice.TEMPLATE_PREVIEW;
            CaptureRequest.Builder builder = cameraDevice.createCaptureRequest(template);
            builder.addTarget(previewSurface);
            if (withRecorder && recorderSurface != null) builder.addTarget(recorderSurface);
            builder.set(CaptureRequest.CONTROL_AF_MODE,
                    CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO);
            builder.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON);
            captureSession.setRepeatingRequest(builder.build(), null, cameraHandler);
        } catch (CameraAccessException e) {
            Log.w(TAG, "startRepeating failed", e);
        }
    }

    // ---------- 录制 ----------

    private void startRecordingFlow() {
        if (recording || startingRecording) return;
        if (!hasCameraAndMic()) {
            permissionPanel.setVisibility(View.VISIBLE);
            return;
        }
        if (cameraDevice == null) {
            toast("摄像头还没打开，等一下或退出重进");
            return;
        }
        if (!playerPrepared) {
            if (playerDownloading) {
                toast("伴奏还在下载，等下完再录");
            } else if (playerTrial) {
                toast("这首是付费/试听，不能K歌，换一首完整的");
            } else if (playerError) {
                toast("伴奏重新下载中，下好再点开始录制");
                previewPlayButton.setText("▶ 试听伴奏");
                preparePlayer();
            } else {
                toast("伴奏还在加载，等一下");
            }
            return;
        }
        startingRecording = true;
        recordButton.setEnabled(false);
        previewPlayButton.setEnabled(false);
        try {
            if (safeIsPlaying()) player.pause();
            player.seekTo(0);
        } catch (Exception ignored) { }
        if (!setupRecorder()) {
            abortStartingRecording();
            toast("录像准备失败，退出重进试试");
            return;
        }
        createSession(true);
        runCountdown(3);
    }

    private void runCountdown(int number) {
        if (destroyed || !startingRecording) return;
        if (number <= 0) {
            countdownView.setVisibility(View.GONE);
            beginRecording();
            return;
        }
        countdownView.setText(String.valueOf(number));
        countdownView.setVisibility(View.VISIBLE);
        statusView.setText("准备好，马上开始唱…");
        mainHandler.postDelayed(() -> runCountdown(number - 1), 800);
    }

    private boolean setupRecorder() {
        try {
            File dir = new File(getCacheDir(), "karaoke");
            if (!dir.exists()) dir.mkdirs();
            tempRecording = new File(dir, "rec_" + System.currentTimeMillis() + ".mp4");
            recorder = new MediaRecorder();
            recorder.setAudioSource(MediaRecorder.AudioSource.MIC);
            recorder.setVideoSource(MediaRecorder.VideoSource.SURFACE);
            recorder.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4);
            recorder.setOutputFile(tempRecording.getAbsolutePath());
            recorder.setVideoEncodingBitRate(6_000_000);
            recorder.setVideoFrameRate(30);
            recorder.setVideoSize(videoSize.getWidth(), videoSize.getHeight());
            recorder.setVideoEncoder(MediaRecorder.VideoEncoder.H264);
            recorder.setAudioEncoder(MediaRecorder.AudioEncoder.AAC);
            recorder.setAudioEncodingBitRate(128_000);
            recorder.setAudioSamplingRate(44100);
            // 竖屏固定：前置/后置分别算方向提示，录出来的视频不倒不横
            recorder.setOrientationHint(
                    CacheLogic.orientationHint(sensorOrientation, useFrontCamera, 0));
            recorder.prepare();
            recorderSurface = recorder.getSurface();
            return true;
        } catch (Exception e) {
            Log.w(TAG, "setupRecorder failed", e);
            releaseRecorder();
            return false;
        }
    }

    private void beginRecording() {
        if (destroyed || recorder == null) {
            abortStartingRecording();
            return;
        }
        try {
            recorder.start();
        } catch (Exception e) {
            Log.w(TAG, "recorder.start failed", e);
            toast("录像启动失败，退出重进试试");
            abortStartingRecording();
            return;
        }
        recording = true;
        startingRecording = false;
        recordingStartedAt = System.currentTimeMillis();
        try {
            applyPitchAndVolume();
            player.start();
        } catch (Exception e) {
            toast("伴奏没放出来，但还在录，点停止后重录");
        }
        recordButton.setEnabled(true);
        recordButton.setText("■ 停止并保存");
        if (flipButton != null) flipButton.setEnabled(false);
        previewPlayButton.setEnabled(false);
        updateLyricsAndTimer();
    }

    private void abortStartingRecording() {
        // 摄像头回调在子线程，碰 UI 前切回主线程
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainHandler.post(this::abortStartingRecording);
            return;
        }
        startingRecording = false;
        countdownView.setVisibility(View.GONE);
        releaseRecorder();
        if (tempRecording != null) {
            tempRecording.delete();
            tempRecording = null;
        }
        recordButton.setEnabled(true);
        recordButton.setText("● 开始录制");
        previewPlayButton.setEnabled(true);
        createSession(false);
    }

    private void stopRecordingAndSave() {
        if (!recording) return;
        recording = false;
        long elapsedMs = System.currentTimeMillis() - recordingStartedAt;
        try { if (safeIsPlaying()) player.pause(); } catch (Exception ignored) { }
        previewPlayButton.setText("▶ 试听伴奏");
        boolean stopOk = true;
        try {
            if (recorder != null) recorder.stop();
        } catch (RuntimeException e) {
            // 录得太短（不足约1秒）stop 会抛异常，文件不可用
            stopOk = false;
            Log.w(TAG, "recorder.stop failed", e);
        }
        releaseRecorder();
        recordButton.setText("● 开始录制");
        recordButton.setEnabled(false);
        if (flipButton != null) flipButton.setEnabled(true);
        previewPlayButton.setEnabled(true);
        createSession(false);

        File recorded = tempRecording;
        tempRecording = null;
        if (!stopOk || recorded == null || !recorded.exists() || recorded.length() == 0
                || elapsedMs < 1000) {
            if (recorded != null) recorded.delete();
            statusView.setText("录得太短了，没保存。再录一遍，唱几句再停。");
            recordButton.setEnabled(true);
            return;
        }
        statusView.setText("正在保存到相册…");
        String fileName = KaraokeLogic.workFileName(title, System.currentTimeMillis());
        executor.execute(() -> {
            Uri savedUri = saveToGallery(recorded, fileName);
            recorded.delete();
            mainHandler.post(() -> {
                if (destroyed) return;
                recordButton.setEnabled(true);
                if (savedUri == null) {
                    statusView.setText("保存失败，检查手机存储空间后再录");
                    toast("保存失败，检查手机存储空间后再录");
                    return;
                }
                try {
                    JSONObject work = new JSONObject();
                    work.put("uri", savedUri.toString());
                    work.put("title", title);
                    work.put("artist", artist);
                    work.put("fileName", fileName);
                    work.put("durationMs", elapsedMs);
                    work.put("createdAt", System.currentTimeMillis());
                    WorksStore.add(this, work);
                } catch (Exception ignored) { }
                statusView.setText("保存好了，在相册「" + ALBUM_DIR + "」里");
                showSavedDialog(savedUri);
            });
        });
    }

    private void showSavedDialog(Uri uri) {
        new AlertDialog.Builder(this)
                .setTitle("录好了，已保存到相册")
                .setMessage("在手机相册「" + ALBUM_DIR + "」里，也在 App 的「我的作品」里。"
                        + "现在就能分享/上传到微信等，不用服务器。")
                .setPositiveButton("分享/上传", (d, w) -> shareWork(uri))
                .setNeutralButton("我的作品", (d, w) ->
                        startActivity(new Intent(this, WorksActivity.class)))
                .setNegativeButton("再录一遍", null)
                .show();
    }

    static void shareWork(Activity activity, Uri uri, String workTitle) {
        try {
            Intent intent = new Intent(Intent.ACTION_SEND);
            intent.setType("video/mp4");
            intent.putExtra(Intent.EXTRA_STREAM, uri);
            intent.putExtra(Intent.EXTRA_TEXT, "我唱的《" + workTitle + "》");
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            activity.startActivity(Intent.createChooser(intent, "分享/上传到微信等"));
        } catch (Exception e) {
            Toast.makeText(activity, "没找到能分享的应用，去相册里分享也行", Toast.LENGTH_LONG).show();
        }
    }

    private void shareWork(Uri uri) {
        shareWork(this, uri, title);
    }

    /** 保存到相册 Movies/在线音乐K歌，返回 MediaStore Uri；失败返回 null。 */
    private Uri saveToGallery(File source, String fileName) {
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                ContentValues values = new ContentValues();
                values.put(MediaStore.Video.Media.DISPLAY_NAME, fileName);
                values.put(MediaStore.Video.Media.MIME_TYPE, "video/mp4");
                values.put(MediaStore.Video.Media.RELATIVE_PATH,
                        Environment.DIRECTORY_MOVIES + "/" + ALBUM_DIR);
                values.put(MediaStore.Video.Media.IS_PENDING, 1);
                Uri uri = getContentResolver().insert(
                        MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values);
                if (uri == null) return null;
                try (InputStream in = new FileInputStream(source);
                     OutputStream out = getContentResolver().openOutputStream(uri)) {
                    if (out == null) throw new IllegalStateException("no output stream");
                    copy(in, out);
                }
                ContentValues done = new ContentValues();
                done.put(MediaStore.Video.Media.IS_PENDING, 0);
                getContentResolver().update(uri, done, null, null);
                return uri;
            }
            // Android 8/9（API 26-28）：优先存公共 Movies 目录，没存储权限就存 App 目录并登记进相册
            File destDir;
            if (checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE)
                    == PackageManager.PERMISSION_GRANTED) {
                destDir = new File(Environment.getExternalStoragePublicDirectory(
                        Environment.DIRECTORY_MOVIES), ALBUM_DIR);
            } else {
                File external = getExternalFilesDir(Environment.DIRECTORY_MOVIES);
                destDir = external == null ? getFilesDir() : new File(external, ALBUM_DIR);
            }
            if (!destDir.exists()) destDir.mkdirs();
            File dest = new File(destDir, fileName);
            try (InputStream in = new FileInputStream(source);
                 OutputStream out = new java.io.FileOutputStream(dest)) {
                copy(in, out);
            }
            ContentValues values = new ContentValues();
            values.put(MediaStore.Video.Media.DATA, dest.getAbsolutePath());
            values.put(MediaStore.Video.Media.DISPLAY_NAME, fileName);
            values.put(MediaStore.Video.Media.MIME_TYPE, "video/mp4");
            Uri uri = getContentResolver().insert(
                    MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values);
            if (uri != null) return uri;
            // 登记相册失败也不丢文件：返回文件 Uri 供 App 内记录（分享可能受限）
            return Uri.fromFile(dest);
        } catch (Exception e) {
            Log.w(TAG, "saveToGallery failed", e);
            return null;
        }
    }

    private static void copy(InputStream in, OutputStream out) throws Exception {
        byte[] buffer = new byte[64 * 1024];
        int n;
        while ((n = in.read(buffer)) >= 0) {
            if (n > 0) out.write(buffer, 0, n);
        }
        out.flush();
    }

    private void releaseRecorder() {
        if (recorder != null) {
            try { recorder.reset(); } catch (Exception ignored) { }
            try { recorder.release(); } catch (Exception ignored) { }
            recorder = null;
        }
        if (recorderSurface != null) {
            try { recorderSurface.release(); } catch (Exception ignored) { }
            recorderSurface = null;
        }
    }

    // ---------- 生命周期 ----------

    @Override
    protected void onResume() {
        super.onResume();
        if (hasCameraAndMic()) {
            permissionPanel.setVisibility(View.GONE);
            if (cameraThread == null) startCameraThread();
            if (previewView.isAvailable() && cameraDevice == null) openCamera();
        }
        // Android 8/9 存相册需要存储权限，提前要，免得录完才发现存不了
        if (Build.VERSION.SDK_INT < 29
                && checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE)
                != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.WRITE_EXTERNAL_STORAGE}, REQ_STORAGE);
        }
    }

    @Override
    protected void onPause() {
        if (recording) stopRecordingAndSave();
        try { if (safeIsPlaying()) player.pause(); } catch (Exception ignored) { }
        previewPlayButton.setText("▶ 试听伴奏");
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        destroyed = true;
        mainHandler.removeCallbacks(tickRunnable);
        if (recording) {
            recording = false;
            try { if (recorder != null) recorder.stop(); } catch (Exception ignored) { }
        }
        releaseRecorder();
        closeCamera();
        if (cameraThread != null) {
            cameraThread.quitSafely();
            cameraThread = null;
        }
        if (player != null) {
            try { player.release(); } catch (Exception ignored) { }
            player = null;
        }
        if (executor != null) executor.shutdownNow();
        if (downloadExecutor != null) downloadExecutor.shutdownNow();
        super.onDestroy();
    }

    private void toast(String message) {
        Toast.makeText(this, message, Toast.LENGTH_LONG).show();
    }

    private static String safe(String value, String fallback) {
        return value == null || value.trim().isEmpty() ? fallback : value.trim();
    }
}
