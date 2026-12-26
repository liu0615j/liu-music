package com.liujinqi.music;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.graphics.Color;
import android.media.MediaMetadataRetriever;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.OpenableColumns;
import android.text.Html;
import android.util.Log;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.ConsoleMessage;
import android.webkit.JavascriptInterface;
import android.webkit.JsPromptResult;
import android.webkit.JsResult;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;
import java.util.HashSet;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class MainActivity extends Activity implements PlaybackService.CommandListener {
    private static final String TAG = "LiuMusic";
    private static final int REQ_FILE_CHOOSER = 1001;
    private static final int REQ_IMPORT = 1002;
    private static final int REQ_NOTIFICATION = 1003;
    private static final long MAX_DOWNLOAD_BYTES = 250L * 1024L * 1024L;
    private static final long MAX_IMPORT_BYTES = 500L * 1024L * 1024L;

    private WebView webView;
    private FrameLayout rootView;
    private LibraryStore store;
    private ExecutorService executor;
    private Handler mainHandler;
    private ValueCallback<Uri[]> filePathCallback;
    private boolean notificationPermissionAsked = false;
    private JSONObject currentTrackJson;
    private boolean playbackServiceStarted = false;
    // 点歌先下载缓存再播本地文件；token 防串歌：只有最新一次点歌的回调算数
    private ExecutorService playbackExecutor;
    private ExecutorService probeExecutor;
    private volatile String latestPlaybackToken = "";
    private volatile String latestProbeToken = "";
    private final Set<String> savingUrls = new HashSet<>();

    @Override
    @SuppressLint("SetJavaScriptEnabled")
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        store = new LibraryStore(this);
        executor = Executors.newFixedThreadPool(2);
        playbackExecutor = Executors.newSingleThreadExecutor();
        probeExecutor = Executors.newFixedThreadPool(4);
        mainHandler = new Handler(Looper.getMainLooper());
        PlaybackService.setCommandListener(this);

        // v2.7：原生容器吃真实 WindowInsets（状态栏+导航栏+刘海+键盘），
        // 把整个 WebView 推到状态栏下方；页面 CSS 只需 sticky top:0，
        // 不再猜 safe-area、也不写死状态栏高度。键盘弹出时底部 padding
        // 跟着键盘高度走，页面不会被键盘盖住。首页是白底，状态栏区域
        // 用白色底+深色图标；打开全屏歌词时由 JS 切成深色底+白色图标。
        webView = new WebView(this);
        webView.setLayoutParams(new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        rootView = new FrameLayout(this);
        rootView.setBackgroundColor(Color.WHITE);
        rootView.addView(webView);
        WindowInsetsHelper.apply(this, rootView, true, true,
                (left, top, right, bottom) -> rootView.setPadding(left, top, right, bottom));
        setContentView(rootView);

        WebSettings settings = webView.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setDatabaseEnabled(true);
        settings.setMediaPlaybackRequiresUserGesture(false);
        settings.setAllowFileAccess(true);
        settings.setAllowContentAccess(true);
        settings.setAllowFileAccessFromFileURLs(true);
        settings.setAllowUniversalAccessFromFileURLs(true);
        settings.setMixedContentMode(WebSettings.MIXED_CONTENT_ALWAYS_ALLOW);
        settings.setLoadWithOverviewMode(true);
        settings.setUseWideViewPort(true);
        settings.setSupportZoom(false);
        settings.setBuiltInZoomControls(false);
        settings.setDisplayZoomControls(false);
        settings.setUserAgentString(settings.getUserAgentString() + " LiuMusic/2.8");

        webView.addJavascriptInterface(new AndroidBridge(), "AndroidApp");
        webView.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                Uri uri = request.getUrl();
                String scheme = uri.getScheme();
                if ("file".equals(scheme) || "about".equals(scheme) || "data".equals(scheme)) {
                    return false;
                }
                if ("http".equals(scheme) || "https".equals(scheme)) {
                    try {
                        Intent intent = new Intent(Intent.ACTION_VIEW, uri);
                        startActivity(intent);
                    } catch (Exception ignored) { }
                    return true;
                }
                return false;
            }
        });
        webView.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onShowFileChooser(WebView view, ValueCallback<Uri[]> callback,
                                             FileChooserParams params) {
                if (filePathCallback != null) filePathCallback.onReceiveValue(null);
                filePathCallback = callback;
                try {
                    Intent intent = params.createIntent();
                    intent.addCategory(Intent.CATEGORY_OPENABLE);
                    startActivityForResult(intent, REQ_FILE_CHOOSER);
                    return true;
                } catch (Exception e) {
                    filePathCallback = null;
                    return false;
                }
            }

            @Override
            public boolean onJsAlert(WebView view, String url, String message, JsResult result) {
                new AlertDialog.Builder(MainActivity.this)
                        .setMessage(message)
                        .setPositiveButton("好", (d, w) -> result.confirm())
                        .setOnCancelListener(d -> result.cancel())
                        .show();
                return true;
            }

            @Override
            public boolean onJsConfirm(WebView view, String url, String message, JsResult result) {
                new AlertDialog.Builder(MainActivity.this)
                        .setMessage(message)
                        .setPositiveButton("确定", (d, w) -> result.confirm())
                        .setNegativeButton("取消", (d, w) -> result.cancel())
                        .setOnCancelListener(d -> result.cancel())
                        .show();
                return true;
            }

            @Override
            public boolean onJsPrompt(WebView view, String url, String message,
                                      String defaultValue, JsPromptResult result) {
                EditText input = new EditText(MainActivity.this);
                input.setSingleLine(true);
                input.setText(defaultValue == null ? "" : defaultValue);
                new AlertDialog.Builder(MainActivity.this)
                        .setMessage(message)
                        .setView(input)
                        .setPositiveButton("确定", (d, w) -> result.confirm(input.getText().toString()))
                        .setNegativeButton("取消", (d, w) -> result.cancel())
                        .setOnCancelListener(d -> result.cancel())
                        .show();
                return true;
            }

            @Override
            public boolean onConsoleMessage(ConsoleMessage consoleMessage) {
                Log.d(TAG, consoleMessage.message() + " (" + consoleMessage.sourceId()
                        + ":" + consoleMessage.lineNumber() + ")");
                return true;
            }
        });
        webView.setDownloadListener((url, userAgent, contentDisposition, mimeType, contentLength) -> {
            toast("点歌曲右边的 ⬇ 就能存进本地歌库");
        });

        webView.loadUrl("file:///android_asset/index.html");
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_FILE_CHOOSER) {
            Uri[] results = null;
            if (resultCode == RESULT_OK && data != null) {
                String dataString = data.getDataString();
                ClipData clip = data.getClipData();
                if (clip != null && clip.getItemCount() > 0) {
                    results = new Uri[clip.getItemCount()];
                    for (int i = 0; i < clip.getItemCount(); i++) {
                        results[i] = clip.getItemAt(i).getUri();
                    }
                } else if (dataString != null) {
                    results = new Uri[]{Uri.parse(dataString)};
                }
            }
            if (filePathCallback != null) {
                filePathCallback.onReceiveValue(results);
                filePathCallback = null;
            }
            return;
        }
        if (requestCode == REQ_IMPORT) {
            if (resultCode != RESULT_OK || data == null) return;
            List<Uri> uris = new ArrayList<>();
            ClipData clip = data.getClipData();
            if (clip != null) {
                for (int i = 0; i < clip.getItemCount(); i++) {
                    Uri uri = clip.getItemAt(i).getUri();
                    if (uri != null) uris.add(uri);
                }
            } else if (data.getData() != null) {
                uris.add(data.getData());
            }
            if (!uris.isEmpty()) importSongs(uris);
        }
    }

    @Override
    public void onBackPressed() {
        if (webView == null) {
            moveTaskToBack(true);
            return;
        }
        webView.evaluateJavascript(
                "(window.__androidHandleBack && window.__androidHandleBack()) ? '1' : '0'",
                value -> {
                    if (!"\"1\"".equals(value)) moveTaskToBack(true);
                });
    }

    @Override
    protected void onDestroy() {
        PlaybackService.setCommandListener(null);
        try {
            Intent stop = new Intent(this, PlaybackService.class);
            stop.setAction(PlaybackService.ACTION_STOP);
            startService(stop);
        } catch (Exception ignored) { }
        latestPlaybackToken = "";
        if (executor != null) executor.shutdownNow();
        if (playbackExecutor != null) playbackExecutor.shutdownNow();
        if (probeExecutor != null) probeExecutor.shutdownNow();
        if (webView != null) {
            webView.destroy();
            webView = null;
        }
        super.onDestroy();
    }

    @Override
    public void onPlaybackCommand(String command) {
        mainHandler.post(() -> {
            if (webView != null) {
                webView.evaluateJavascript(
                        "window.__androidPlaybackCommand && window.__androidPlaybackCommand("
                                + JSONObject.quote(command) + ")", null);
            }
        });
    }

    private void toast(String message) {
        mainHandler.post(() -> {
            Toast.makeText(this, message, Toast.LENGTH_LONG).show();
            if (webView != null) {
                webView.evaluateJavascript(
                        "window.__androidToast && window.__androidToast("
                                + JSONObject.quote(message) + ")", null);
            }
        });
    }

    private void notifyLocalUpdated() {
        mainHandler.post(() -> {
            if (webView != null) {
                webView.evaluateJavascript(
                        "window.__androidLocalUpdated && window.__androidLocalUpdated()", null);
            }
        });
    }

    private void notifySearch(String query) {
        mainHandler.post(() -> {
            if (webView != null) {
                webView.evaluateJavascript(
                        "window.__androidSearch && window.__androidSearch("
                                + JSONObject.quote(query) + ")", null);
            }
        });
    }

    private void maybeRequestNotificationPermission() {
        if (notificationPermissionAsked) return;
        notificationPermissionAsked = true;
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, REQ_NOTIFICATION);
        }
    }

    private void updatePlaybackService(boolean playing, double position, double duration) {
        if (currentTrackJson == null) return;
        maybeRequestNotificationPermission();
        Intent intent = new Intent(this, PlaybackService.class);
        intent.setAction(PlaybackService.ACTION_UPDATE);
        intent.putExtra("title", currentTrackJson.optString("title", "在线音乐"));
        intent.putExtra("artist", currentTrackJson.optString("artist"));
        intent.putExtra("album", currentTrackJson.optString("album"));
        intent.putExtra("pic", currentTrackJson.optString("pic"));
        intent.putExtra("playing", playing);
        intent.putExtra("position", position);
        intent.putExtra("duration", duration);
        try {
            if (!playbackServiceStarted && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                startForegroundService(intent);
            } else {
                startService(intent);
            }
            playbackServiceStarted = true;
        } catch (Exception e) {
            playbackServiceStarted = false;
            Log.w(TAG, "Cannot start playback service", e);
        }
    }

    final class AndroidBridge {
        @JavascriptInterface
        public void setDarkSystemBars(boolean dark) {
            mainHandler.post(() -> {
                if (rootView != null) {
                    rootView.setBackgroundColor(dark ? 0xFF0E1013 : Color.WHITE);
                }
                WindowInsetsHelper.setLightBars(getWindow(), !dark);
            });
        }

        @JavascriptInterface
        public String getLocalTracks() {
            return store.tracksForJs().toString();
        }

        @JavascriptInterface
        public String getStorageInfo() {
            return store.storageInfo().toString();
        }

        @JavascriptInterface
        public void importSongs() {
            mainHandler.post(() -> {
                Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                intent.addCategory(Intent.CATEGORY_OPENABLE);
                intent.setType("audio/*");
                intent.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
                intent.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{
                        "audio/*", "audio/mpeg", "audio/mp4", "audio/x-m4a",
                        "audio/flac", "audio/x-flac", "audio/ogg", "audio/wav",
                        "audio/x-wav", "audio/aac", "audio/opus"
                });
                try {
                    startActivityForResult(intent, REQ_IMPORT);
                } catch (Exception e) {
                    toast("打不开文件选择，换个文件管理器试试");
                }
            });
        }

        @JavascriptInterface
        public void saveSong(String json) {
            executor.execute(() -> saveOnlineSong(json));
        }

        /**
         * 点歌播放：在线歌先下载到缓存再回调 file:// 本地地址，JS 播本地文件。
         * 直连 meting 重定向地址在 liu 的手机上没声音，所以不直连。
         * token 由 JS 每次点歌递增，切歌后旧下载自动取消、旧回调忽略，不串歌。
         */
        @JavascriptInterface
        public void preparePlayback(String token, String json) {
            String requestToken = token == null ? "" : token;
            latestPlaybackToken = requestToken;
            // 必须捕获本次 token：排队任务运行时 latestPlaybackToken 可能已经
            // 被下一次点歌改掉，读最新值会把旧歌当成新歌回调，造成串歌。
            playbackExecutor.execute(() -> preparePlaybackAsync(requestToken, json));
        }

        /**
         * 后台预检搜索结果时长：试听在用户点开前就去掉，完整歌才标「全曲」。
         * token 区分每一轮搜索/列表，旧一轮结果不会改到新列表上。
         */
        @JavascriptInterface
        public void probeTracks(String token, String json) {
            String requestToken = token == null ? "" : token;
            latestProbeToken = requestToken;
            try {
                JSONArray tracks = new JSONArray(json == null ? "[]" : json);
                int count = Math.min(tracks.length(), 24);
                for (int i = 0; i < count; i++) {
                    JSONObject track = tracks.optJSONObject(i);
                    if (track == null) continue;
                    String url = track.optString("url").trim();
                    if (!(url.startsWith("http://") || url.startsWith("https://"))) continue;
                    probeExecutor.execute(() -> probeTrackAsync(requestToken, url));
                }
            } catch (Exception e) {
                Log.w(TAG, "Cannot start track probe", e);
            }
        }

        @JavascriptInterface
        public void deleteSong(String id) {
            executor.execute(() -> {
                boolean removed = store.delete(id);
                notifyLocalUpdated();
                toast(removed ? "已从本地歌库删掉" : "这首歌已经不在本地歌库了");
            });
        }

        @JavascriptInterface
        public void pasteLink() {
            mainHandler.post(() -> handlePasteLink());
        }

        @JavascriptInterface
        public void onTrackChanged(String json, boolean playing, double position, double duration) {
            try {
                currentTrackJson = new JSONObject(json);
            } catch (Exception ignored) {
                currentTrackJson = new JSONObject();
            }
            mainHandler.post(() -> updatePlaybackService(playing, position, duration));
        }

        @JavascriptInterface
        public void openKaraoke(String json) {
            mainHandler.post(() -> {
                try {
                    JSONObject track = new JSONObject(json);
                    Intent intent = new Intent(MainActivity.this, KaraokeActivity.class);
                    intent.putExtra("title", track.optString("title", "未知歌曲"));
                    intent.putExtra("artist", track.optString("artist"));
                    intent.putExtra("url", track.optString("url"));
                    intent.putExtra("lrc", track.optString("lrc"));
                    intent.putExtra("local", track.optBoolean("local", false));
                    intent.putExtra("lyrics", track.optString("lyrics"));
                    startActivity(intent);
                } catch (Exception e) {
                    toast("K歌页面打开失败，重新点一次试试");
                }
            });
        }

        @JavascriptInterface
        public void openWorks() {
            mainHandler.post(() -> {
                try {
                    startActivity(new Intent(MainActivity.this, WorksActivity.class));
                } catch (Exception e) {
                    toast("我的作品打开失败，重新点一次试试");
                }
            });
        }

        @JavascriptInterface
        public void onPlaybackState(boolean playing, double position, double duration) {
            mainHandler.post(() -> updatePlaybackService(playing, position, duration));
        }
    }

    private void preparePlaybackAsync(String token, String json) {
        if (!CacheLogic.tokenMatches(latestPlaybackToken, token)) return;
        try {
            JSONObject track = new JSONObject(json);
            String url = track.optString("url").trim();
            String title = track.optString("title").trim();
            String artist = track.optString("artist").trim();
            if (url.startsWith("file://")) {
                notifyPlaybackReady(token, url, 0);
                return;
            }
            if (!(url.startsWith("http://") || url.startsWith("https://"))) {
                notifyPlaybackError(token, "fail", "这首歌没有可用的播放地址，换一首试试");
                return;
            }
            // 已存本地歌库的直接播本地文件，不重复下载；地址失效恢复时
            // JS 会要求绕过本地等价匹配，避免坏缓存/坏本地文件反复挡住新地址。
            File local = track.optBoolean("bypassLocal", false)
                    ? null : store.findLocalSongFile(url, title, artist);
            if (local != null) {
                notifyPlaybackReady(token, Uri.fromFile(local).toString(),
                        AudioCache.readDurationMs(local));
                return;
            }
            AudioCache.Result result = AudioCache.ensureCached(this, url,
                    (percent, done, total) -> notifyPlaybackProgress(token, percent),
                    () -> !CacheLogic.tokenMatches(latestPlaybackToken, token));
            if (!CacheLogic.tokenMatches(latestPlaybackToken, token)) return;
            if (CacheLogic.isTrialDuration(result.durationMs)) {
                AudioCache.deleteCached(this, url);
                notifyPlaybackError(token, "trial", "这首是付费/试听，已去掉");
                return;
            }
            notifyPlaybackReady(token, Uri.fromFile(result.file).toString(), result.durationMs);
        } catch (AudioCache.CancelledException e) {
            // 切歌了，旧下载取消，什么都不回调
        } catch (Exception e) {
            Log.w(TAG, "Prepare playback failed", e);
            notifyPlaybackError(token, "fail",
                    "这首加载失败，检查网络后点播放重试，或换下一首");
        }
    }

    private void notifyPlaybackProgress(String token, int percent) {
        if (!CacheLogic.tokenMatches(latestPlaybackToken, token)) return;
        mainHandler.post(() -> {
            if (webView != null && CacheLogic.tokenMatches(latestPlaybackToken, token)) {
                webView.evaluateJavascript(
                        "window.__androidPlaybackProgress && window.__androidPlaybackProgress("
                                + JSONObject.quote(token) + "," + percent + ")", null);
            }
        });
    }

    private void notifyPlaybackReady(String token, String fileUrl, long durationMs) {
        if (!CacheLogic.tokenMatches(latestPlaybackToken, token)) return;
        mainHandler.post(() -> {
            if (webView != null && CacheLogic.tokenMatches(latestPlaybackToken, token)) {
                webView.evaluateJavascript(
                        "window.__androidPlaybackReady && window.__androidPlaybackReady("
                                + JSONObject.quote(token) + "," + JSONObject.quote(fileUrl)
                                + "," + durationMs + ")", null);
            }
        });
    }

    private void notifyPlaybackError(String token, String code, String message) {
        if (!CacheLogic.tokenMatches(latestPlaybackToken, token)) return;
        mainHandler.post(() -> {
            if (webView != null && CacheLogic.tokenMatches(latestPlaybackToken, token)) {
                webView.evaluateJavascript(
                        "window.__androidPlaybackError && window.__androidPlaybackError("
                                + JSONObject.quote(token) + "," + JSONObject.quote(code)
                                + "," + JSONObject.quote(message) + ")", null);
            }
        });
    }

    private void probeTrackAsync(String token, String url) {
        if (!token.equals(latestProbeToken)) return;
        long durationMs = probeDurationMs(url);
        if (!token.equals(latestProbeToken)) return;
        mainHandler.post(() -> {
            if (webView != null && token.equals(latestProbeToken)) {
                webView.evaluateJavascript(
                        "window.__androidProbeResult && window.__androidProbeResult("
                                + JSONObject.quote(token) + "," + JSONObject.quote(url)
                                + "," + durationMs + ")", null);
            }
        });
    }

    /**
     * 只读远程音频元数据判断时长，不把整首歌下载下来。
     * 返回 >0 为时长毫秒，0 为没验出来，-1 为地址已失效/HTTP 错误。
     */
    private long probeDurationMs(String url) {
        String finalUrl = url;
        try {
            HttpURLConnection conn = openFollowingRedirects(url);
            try {
                int code = conn.getResponseCode();
                if (code < 200 || code >= 300) return -1;
                finalUrl = conn.getURL().toString();
            } finally {
                conn.disconnect();
            }
        } catch (Exception e) {
            return -1;
        }

        long durationMs = readRemoteDurationMs(finalUrl);
        if (durationMs <= 0 && !finalUrl.equals(url)) {
            durationMs = readRemoteDurationMs(url);
        }
        return Math.max(0, durationMs);
    }

    private long readRemoteDurationMs(String url) {
        MediaMetadataRetriever retriever = new MediaMetadataRetriever();
        try {
            Map<String, String> headers = new HashMap<>();
            headers.put("User-Agent",
                    "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 Chrome/120 Mobile Safari/537.36 LiuMusic/2.8");
            headers.put("Referer", "https://music.163.com/");
            retriever.setDataSource(url, headers);
            String duration = retriever.extractMetadata(
                    MediaMetadataRetriever.METADATA_KEY_DURATION);
            return duration == null ? 0 : Long.parseLong(duration);
        } catch (Exception ignored) {
            return 0;
        } finally {
            try { retriever.release(); } catch (Exception ignored) { }
        }
    }

    private void saveOnlineSong(String json) {
        File temp = null;
        String savingUrl = "";
        try {
            JSONObject track = new JSONObject(json);
            String title = track.optString("title", "未知歌曲").trim();
            String artist = track.optString("artist", "未知歌手").trim();
            String album = track.optString("album").trim();
            String url = track.optString("url").trim();
            if (!(url.startsWith("http://") || url.startsWith("https://"))) {
                toast("这首歌没有可存的音频地址");
                return;
            }
            if (store.containsSource(url, title, artist)) {
                toast("这首已经存进本地歌库了");
                notifyLocalUpdated();
                return;
            }
            synchronized (savingUrls) {
                if (!savingUrls.add(url)) {
                    toast("这首正在存，等一下就好");
                    return;
                }
                savingUrl = url;
            }

            String id = UUID.randomUUID().toString();
            temp = new File(store.songsDir(), id + ".part");
            DownloadResult result = downloadToFile(url, temp, MAX_DOWNLOAD_BYTES);
            long durationMs = readDurationMs(temp);
            if (durationMs > 0 && durationMs <= 65000) {
                LibraryStore.deleteQuietly(temp);
                toast("这首是付费/试听，没有存");
                return;
            }
            if (durationMs <= 0) {
                LibraryStore.deleteQuietly(temp);
                toast("存歌失败：拿到的不是完整音频");
                return;
            }

            String ext = extensionFor(url, result.contentType, result.contentDisposition);
            File dest = new File(store.songsDir(), id + "." + ext);
            if (!temp.renameTo(dest)) throw new IOException("Cannot move downloaded song");
            temp = null;

            String coverName = downloadCover(id, track.optString("pic"));
            String lyricsName = downloadLyrics(id, track.optString("lrc"), track.optString("lrcText"));

            JSONObject item = new JSONObject();
            item.put("id", id);
            item.put("title", title.isEmpty() ? "未知歌曲" : title);
            item.put("artist", artist.isEmpty() ? "未知歌手" : artist);
            item.put("album", album);
            item.put("fileName", dest.getName());
            item.put("coverName", coverName);
            item.put("lyricsName", lyricsName);
            item.put("sourceUrl", url);
            item.put("source", track.optString("source", "netease"));
            item.put("durationMs", durationMs);
            item.put("size", dest.length());
            item.put("hash", result.sha256);
            item.put("createdAt", System.currentTimeMillis());
            store.add(item);
            notifyLocalUpdated();
            toast("存好了：《" + title + "》已进本地歌库");
        } catch (Exception e) {
            Log.w(TAG, "Save song failed", e);
            toast("存歌失败，网络或歌曲地址失效，换一首试试");
        } finally {
            LibraryStore.deleteQuietly(temp);
            if (!savingUrl.isEmpty()) {
                synchronized (savingUrls) { savingUrls.remove(savingUrl); }
            }
        }
    }

    private void importSongs(List<Uri> uris) {
        executor.execute(() -> {
            int added = 0;
            int skipped = 0;
            int failed = 0;
            for (Uri uri : uris) {
                File temp = null;
                try {
                    String displayName = queryDisplayName(uri);
                    String mime = getContentResolver().getType(uri);
                    String id = UUID.randomUUID().toString();
                    temp = new File(store.songsDir(), id + ".part");
                    String hash;
                    try (InputStream in = getContentResolver().openInputStream(uri)) {
                        if (in == null) throw new IOException("Cannot open file");
                        hash = copyToFile(in, temp, MAX_IMPORT_BYTES);
                    }
                    if (store.containsHash(hash)) {
                        skipped++;
                        LibraryStore.deleteQuietly(temp);
                        temp = null;
                        continue;
                    }

                    MediaMetadataRetriever retriever = new MediaMetadataRetriever();
                    String title = "";
                    String artist = "";
                    String album = "";
                    long durationMs = 0;
                    byte[] embeddedPicture = null;
                    try {
                        retriever.setDataSource(temp.getAbsolutePath());
                        title = safe(retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE));
                        artist = safe(retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST));
                        album = safe(retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUM));
                        String duration = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION);
                        if (duration != null) durationMs = Long.parseLong(duration);
                        embeddedPicture = retriever.getEmbeddedPicture();
                    } finally {
                        try { retriever.release(); } catch (Exception ignored) { }
                    }
                    if (durationMs <= 0) throw new IOException("Not an audio file");
                    if (title.isEmpty()) title = stripExtension(displayName);
                    if (title.isEmpty()) title = "导入的歌曲";
                    if (artist.isEmpty()) artist = "未知歌手";

                    String ext = extensionFor(displayName, mime, "");
                    File dest = new File(store.songsDir(), id + "." + ext);
                    if (!temp.renameTo(dest)) throw new IOException("Cannot move imported song");
                    temp = null;

                    String coverName = "";
                    if (embeddedPicture != null && embeddedPicture.length > 0) {
                        coverName = id + ".jpg";
                        try (FileOutputStream out = new FileOutputStream(new File(store.coversDir(), coverName))) {
                            out.write(embeddedPicture);
                        } catch (IOException ignored) {
                            coverName = "";
                        }
                    }

                    JSONObject item = new JSONObject();
                    item.put("id", id);
                    item.put("title", title);
                    item.put("artist", artist);
                    item.put("album", album);
                    item.put("fileName", dest.getName());
                    item.put("coverName", coverName);
                    item.put("lyricsName", "");
                    item.put("sourceUrl", "");
                    item.put("source", "imported");
                    item.put("durationMs", durationMs);
                    item.put("size", dest.length());
                    item.put("hash", hash);
                    item.put("createdAt", System.currentTimeMillis());
                    store.add(item);
                    added++;
                } catch (Exception e) {
                    failed++;
                    Log.w(TAG, "Import failed", e);
                } finally {
                    LibraryStore.deleteQuietly(temp);
                }
            }
            notifyLocalUpdated();
            if (added > 0) {
                toast("导入好了：" + added + " 首已进本地歌库"
                        + (skipped > 0 ? "，重复的跳过 " + skipped + " 首" : "")
                        + (failed > 0 ? "，失败 " + failed + " 首" : ""));
            } else if (skipped > 0) {
                toast("这些歌已经在本地歌库里了");
            } else {
                toast("导入失败，确认选的是 MP3 / FLAC 等音频文件");
            }
        });
    }

    private String queryDisplayName(Uri uri) {
        String name = "";
        try (Cursor cursor = getContentResolver().query(uri,
                new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) {
                int index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (index >= 0) name = safe(cursor.getString(index));
            }
        } catch (Exception ignored) { }
        if (name.isEmpty()) {
            String segment = uri.getLastPathSegment();
            if (segment != null) name = segment;
        }
        return name;
    }

    private void handlePasteLink() {
        ClipboardManager clipboard = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        String text = "";
        if (clipboard != null && clipboard.hasPrimaryClip()) {
            ClipData clip = clipboard.getPrimaryClip();
            if (clip != null && clip.getItemCount() > 0) {
                CharSequence value = clip.getItemAt(0).coerceToText(this);
                if (value != null) text = value.toString().trim();
            }
        }
        if (text.isEmpty()) {
            toast("剪贴板是空的，先复制分享链接或歌名");
            return;
        }
        String query = ShareLinkParser.queryFromShareText(text);
        if (!query.isEmpty()) {
            toast("识别到了，正在搜：" + query);
            notifySearch(query);
            return;
        }
        String url = ShareLinkParser.extractUrl(text);
        if (url.isEmpty()) {
            toast("没识别出来，先复制带歌名的分享文字");
            return;
        }
        toast("正在识别链接…");
        executor.execute(() -> {
            String title = fetchShareTitle(url);
            if (title.isEmpty()) {
                toast("这个链接没识别出歌名，复制带歌名的分享文字再试");
            } else {
                toast("识别到了，正在搜：" + title);
                notifySearch(title);
            }
        });
    }

    private String fetchShareTitle(String url) {
        try {
            HttpURLConnection conn = openFollowingRedirects(url);
            String contentType = safe(conn.getContentType());
            byte[] bytes;
            try (InputStream in = conn.getInputStream()) {
                bytes = readLimited(in, 512 * 1024);
            } finally {
                conn.disconnect();
            }
            Charset charset = StandardCharsets.UTF_8;
            Matcher charsetMatcher = Pattern.compile("(?i)charset=([a-z0-9._-]+)").matcher(contentType);
            if (charsetMatcher.find()) {
                try { charset = Charset.forName(charsetMatcher.group(1)); } catch (Exception ignored) { }
            }
            String html = new String(bytes, charset);
            String title = metaContent(html, "og:title");
            if (title.isEmpty()) title = metaContent(html, "twitter:title");
            if (title.isEmpty()) {
                Matcher matcher = Pattern.compile("(?is)<title[^>]*>(.*?)</title>").matcher(html);
                if (matcher.find()) title = matcher.group(1);
            }
            title = Html.fromHtml(title).toString().replaceAll("\\s+", " ").trim();
            return ShareLinkParser.cleanShareTitle(title);
        } catch (Exception e) {
            Log.w(TAG, "Fetch share title failed", e);
            return "";
        }
    }

    private static String metaContent(String html, String property) {
        Pattern[] patterns = new Pattern[]{
                Pattern.compile("(?is)<meta[^>]+(?:property|name)=[\"']" + Pattern.quote(property)
                        + "[\"'][^>]+content=[\"']([^\"']+)[\"']"),
                Pattern.compile("(?is)<meta[^>]+content=[\"']([^\"']+)[\"'][^>]+(?:property|name)=[\"']"
                        + Pattern.quote(property) + "[\"']")
        };
        for (Pattern pattern : patterns) {
            Matcher matcher = pattern.matcher(html);
            if (matcher.find()) return matcher.group(1).trim();
        }
        return "";
    }

    private String downloadCover(String id, String picUrl) {
        if (picUrl == null || !(picUrl.startsWith("http://") || picUrl.startsWith("https://"))) return "";
        File temp = new File(store.coversDir(), id + ".part");
        try {
            DownloadResult result = downloadToFile(picUrl, temp, 8L * 1024L * 1024L);
            String ext = extensionFor(picUrl, result.contentType, result.contentDisposition);
            if (!ext.equals("jpg") && !ext.equals("jpeg") && !ext.equals("png") && !ext.equals("webp")) {
                ext = "jpg";
            }
            File dest = new File(store.coversDir(), id + "." + ext);
            if (!temp.renameTo(dest)) return "";
            return dest.getName();
        } catch (Exception ignored) {
            LibraryStore.deleteQuietly(temp);
            return "";
        }
    }

    private String downloadLyrics(String id, String lrcUrl, String lrcText) {
        try {
            String text = lrcText == null ? "" : lrcText;
            if (text.isEmpty() && lrcUrl != null
                    && (lrcUrl.startsWith("http://") || lrcUrl.startsWith("https://"))) {
                HttpURLConnection conn = openFollowingRedirects(lrcUrl);
                try (InputStream in = conn.getInputStream()) {
                    text = new String(readLimited(in, 1024 * 1024), StandardCharsets.UTF_8);
                } finally {
                    conn.disconnect();
                }
            }
            if (text.trim().isEmpty()) return "";
            String name = id + ".lrc";
            try (FileOutputStream out = new FileOutputStream(new File(store.lyricsDir(), name))) {
                out.write(text.getBytes(StandardCharsets.UTF_8));
            }
            return name;
        } catch (Exception ignored) {
            return "";
        }
    }

    private static final class DownloadResult {
        String contentType = "";
        String contentDisposition = "";
        String sha256 = "";
        long bytes = 0;
    }

    private DownloadResult downloadToFile(String url, File dest, long maxBytes) throws IOException {
        HttpURLConnection conn = openFollowingRedirects(url);
        try {
            int code = conn.getResponseCode();
            if (code < 200 || code >= 300) throw new IOException("HTTP " + code);
            DownloadResult result = new DownloadResult();
            result.contentType = safe(conn.getContentType());
            result.contentDisposition = safe(conn.getHeaderField("Content-Disposition"));
            try (InputStream in = conn.getInputStream()) {
                result.sha256 = copyToFile(in, dest, maxBytes);
            }
            result.bytes = dest.length();
            if (result.bytes <= 0) throw new IOException("Empty download");
            return result;
        } finally {
            conn.disconnect();
        }
    }

    private HttpURLConnection openFollowingRedirects(String url) throws IOException {
        String current = url;
        for (int i = 0; i < 6; i++) {
            HttpURLConnection conn = (HttpURLConnection) new URL(current).openConnection();
            conn.setInstanceFollowRedirects(false);
            conn.setConnectTimeout(15000);
            conn.setReadTimeout(30000);
            conn.setRequestProperty("User-Agent",
                    "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 Chrome/120 Mobile Safari/537.36 LiuMusic/2.8");
            conn.setRequestProperty("Accept", "*/*");
            conn.setRequestProperty("Referer", "https://music.163.com/");
            int code = conn.getResponseCode();
            if (code == HttpURLConnection.HTTP_MOVED_PERM
                    || code == HttpURLConnection.HTTP_MOVED_TEMP
                    || code == HttpURLConnection.HTTP_SEE_OTHER
                    || code == 307 || code == 308) {
                String location = conn.getHeaderField("Location");
                conn.disconnect();
                if (location == null || location.isEmpty()) throw new IOException("Redirect without location");
                current = new URL(new URL(current), location).toString();
                continue;
            }
            return conn;
        }
        throw new IOException("Too many redirects");
    }

    private static String copyToFile(InputStream in, File dest, long maxBytes) throws IOException {
        MessageDigest digest;
        try {
            digest = MessageDigest.getInstance("SHA-256");
        } catch (Exception e) {
            throw new IOException(e);
        }
        long total = 0;
        byte[] buffer = new byte[64 * 1024];
        try (OutputStream out = new FileOutputStream(dest)) {
            int n;
            while ((n = in.read(buffer)) >= 0) {
                if (n == 0) continue;
                total += n;
                if (total > maxBytes) throw new IOException("File too large");
                digest.update(buffer, 0, n);
                out.write(buffer, 0, n);
            }
            out.flush();
        }
        StringBuilder hex = new StringBuilder();
        for (byte b : digest.digest()) hex.append(String.format(Locale.ROOT, "%02x", b));
        return hex.toString();
    }

    private static byte[] readLimited(InputStream in, int maxBytes) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[16 * 1024];
        int total = 0;
        int n;
        while ((n = in.read(buffer)) >= 0) {
            if (n == 0) continue;
            total += n;
            if (total > maxBytes) {
                out.write(buffer, 0, Math.max(0, maxBytes - (total - n)));
                break;
            }
            out.write(buffer, 0, n);
        }
        return out.toByteArray();
    }

    private static long readDurationMs(File file) {
        MediaMetadataRetriever retriever = new MediaMetadataRetriever();
        try {
            retriever.setDataSource(file.getAbsolutePath());
            String duration = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION);
            return duration == null ? 0 : Long.parseLong(duration);
        } catch (Exception ignored) {
            return 0;
        } finally {
            try { retriever.release(); } catch (Exception ignored) { }
        }
    }

    static String extensionFor(String nameOrUrl, String contentType, String contentDisposition) {
        String candidate = "";
        if (contentDisposition != null) {
            Matcher matcher = Pattern.compile("(?i)filename\\*?=(?:UTF-8'')?[\"']?([^\"';]+)")
                    .matcher(contentDisposition);
            if (matcher.find()) candidate = matcher.group(1);
        }
        if (candidate.isEmpty()) candidate = safe(nameOrUrl);
        candidate = candidate.split("[?#]")[0];
        int slash = Math.max(candidate.lastIndexOf('/'), candidate.lastIndexOf('\\'));
        if (slash >= 0) candidate = candidate.substring(slash + 1);
        int dot = candidate.lastIndexOf('.');
        if (dot >= 0 && dot < candidate.length() - 1) {
            String ext = candidate.substring(dot + 1).toLowerCase(Locale.ROOT)
                    .replaceAll("[^a-z0-9]", "");
            if (ext.length() >= 2 && ext.length() <= 5) return ext;
        }
        String type = safe(contentType).toLowerCase(Locale.ROOT);
        if (type.contains("flac")) return "flac";
        if (type.contains("ogg") || type.contains("opus")) return "ogg";
        if (type.contains("wav")) return "wav";
        if (type.contains("aac")) return "aac";
        if (type.contains("mp4") || type.contains("m4a")) return "m4a";
        if (type.contains("png")) return "png";
        if (type.contains("webp")) return "webp";
        if (type.contains("jpeg") || type.contains("jpg")) return "jpg";
        return "mp3";
    }

    private static String stripExtension(String name) {
        String value = safe(name).trim();
        int dot = value.lastIndexOf('.');
        if (dot > 0) value = value.substring(0, dot);
        return value.trim();
    }

    private static String safe(String value) {
        return value == null ? "" : value.trim();
    }
}
