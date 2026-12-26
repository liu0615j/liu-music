package com.liujinqi.music;

import android.content.Context;
import android.media.MediaMetadataRetriever;
import android.util.Log;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.Arrays;
import java.util.Comparator;
import java.util.UUID;
import java.util.function.BooleanSupplier;

/**
 * 在线音频缓存：先把歌下载到手机缓存文件，再播本地文件。
 * 原因：meting 的 type=url 地址会重定向到网易云 CDN，WebView &lt;audio&gt; 和
 * MediaPlayer 直连这个地址在 liu 的 OPPO 上一直没声音（进度停 0:00），
 * 但原生下载（带 Referer/UA、手动跟重定向）存歌是成功的。所以点歌和 K歌伴奏
 * 都走这里：下载（带进度、可取消）→ 本地文件播放。同一首歌再播直接用缓存。
 */
final class AudioCache {
    private static final String TAG = "LiuMusicCache";
    private static final long MAX_BYTES = 250L * 1024L * 1024L;
    private static final long MAX_CACHE_BYTES = 400L * 1024L * 1024L;

    private AudioCache() { }

    interface ProgressListener {
        /** percent 为 -1 表示总大小未知。 */
        void onProgress(int percent, long done, long total);
    }

    static final class CancelledException extends IOException {
        CancelledException() { super("cancelled"); }
    }

    static final class Result {
        final File file;
        final long durationMs;
        final boolean fromCache;

        Result(File file, long durationMs, boolean fromCache) {
            this.file = file;
            this.durationMs = durationMs;
            this.fromCache = fromCache;
        }
    }

    static File cacheDir(Context context) {
        File dir = new File(context.getCacheDir(), "audio-cache");
        //noinspection ResultOfMethodCallIgnored
        dir.mkdirs();
        return dir;
    }

    /** 找已缓存的文件（按地址哈希命名，扩展名不限）；没有返回 null。 */
    static File findCached(Context context, String url) {
        String key = CacheLogic.cacheKey(url);
        File[] files = cacheDir(context).listFiles();
        if (files == null) return null;
        for (File file : files) {
            String name = file.getName();
            if (file.isFile() && file.length() > 0
                    && name.startsWith(key + ".") && !name.endsWith(".part")) {
                return file;
            }
        }
        return null;
    }

    /**
     * 保证这首歌在缓存里：命中直接返回；没命中就下载（进度回调、切歌可取消）。
     * 拿到的一定是能读出时长的音频文件；时长 ≤65 秒的试听也返回，由调用方按规则拒绝并删缓存。
     */
    static Result ensureCached(Context context, String url, ProgressListener progress,
                               BooleanSupplier cancelled) throws IOException {
        File cached = findCached(context, url);
        if (cached != null) {
            long durationMs = readDurationMs(cached);
            if (durationMs > 0) {
                //noinspection ResultOfMethodCallIgnored
                cached.setLastModified(System.currentTimeMillis());
                if (progress != null) progress.onProgress(100, cached.length(), cached.length());
                return new Result(cached, durationMs, true);
            }
            LibraryStore.deleteQuietly(cached);
        }

        if (cancelled != null && cancelled.getAsBoolean()) throw new CancelledException();
        HttpURLConnection conn = openFollowingRedirects(url, cancelled);
        File part = null;
        try {
            int code = conn.getResponseCode();
            if (code < 200 || code >= 300) throw new IOException("HTTP " + code);
            String contentType = conn.getContentType() == null ? "" : conn.getContentType();
            String disposition = conn.getHeaderField("Content-Disposition");
            long total = conn.getContentLengthLong();
            String key = CacheLogic.cacheKey(url);
            part = new File(cacheDir(context), key + "." + UUID.randomUUID() + ".part");
            long done = 0;
            int lastPercent = -2;
            byte[] buffer = new byte[64 * 1024];
            try (InputStream in = conn.getInputStream();
                 OutputStream out = new FileOutputStream(part)) {
                int n;
                while ((n = in.read(buffer)) >= 0) {
                    if (n == 0) continue;
                    if (cancelled != null && cancelled.getAsBoolean()) {
                        throw new CancelledException();
                    }
                    done += n;
                    if (done > MAX_BYTES) throw new IOException("File too large");
                    out.write(buffer, 0, n);
                    if (progress != null) {
                        int percent = CacheLogic.progressPercent(done, total);
                        if (percent != lastPercent) {
                            lastPercent = percent;
                            progress.onProgress(percent, done, total);
                        }
                    }
                }
                out.flush();
            }
            if (done <= 0) throw new IOException("Empty download");

            String ext = MainActivity.extensionFor(url, contentType,
                    disposition == null ? "" : disposition);
            File dest = new File(cacheDir(context), CacheLogic.cacheFileName(url, ext));
            if (dest.exists() && dest.length() > 0) {
                // 并发下载同一首：别人先下好了，用现成的
                LibraryStore.deleteQuietly(part);
                part = null;
            } else if (!part.renameTo(dest)) {
                throw new IOException("Cannot move cached song");
            } else {
                part = null;
            }

            long durationMs = readDurationMs(dest);
            if (durationMs <= 0) {
                LibraryStore.deleteQuietly(dest);
                throw new IOException("Not an audio file");
            }
            prune(context, dest);
            return new Result(dest, durationMs, false);
        } finally {
            conn.disconnect();
            LibraryStore.deleteQuietly(part);
        }
    }

    static void deleteCached(Context context, String url) {
        File cached = findCached(context, url);
        if (cached != null) LibraryStore.deleteQuietly(cached);
    }

    static long readDurationMs(File file) {
        MediaMetadataRetriever retriever = new MediaMetadataRetriever();
        try {
            retriever.setDataSource(file.getAbsolutePath());
            String duration = retriever.extractMetadata(
                    MediaMetadataRetriever.METADATA_KEY_DURATION);
            return duration == null ? 0 : Long.parseLong(duration);
        } catch (Exception ignored) {
            return 0;
        } finally {
            try { retriever.release(); } catch (Exception ignored) { }
        }
    }

    /** 缓存别无限涨：超过上限就删最久没听的（刚下的这首不删）。 */
    private static void prune(Context context, File keep) {
        try {
            File[] files = cacheDir(context).listFiles();
            if (files == null) return;
            long total = 0;
            for (File file : files) if (file.isFile()) total += file.length();
            if (total <= MAX_CACHE_BYTES) return;
            Arrays.sort(files, Comparator.comparingLong(File::lastModified));
            for (File file : files) {
                if (total <= MAX_CACHE_BYTES) break;
                if (!file.isFile() || file.equals(keep)) continue;
                long len = file.length();
                if (file.delete()) total -= len;
            }
        } catch (Exception e) {
            Log.w(TAG, "prune cache failed", e);
        }
    }

    /** 和存歌同一套：带 Referer/UA、手动跟重定向（meting type=url 会跳到网易云 CDN）。 */
    private static HttpURLConnection openFollowingRedirects(String url,
            BooleanSupplier cancelled) throws IOException {
        String current = url;
        for (int i = 0; i < 6; i++) {
            if (cancelled != null && cancelled.getAsBoolean()) throw new CancelledException();
            HttpURLConnection conn = (HttpURLConnection) new URL(current).openConnection();
            conn.setInstanceFollowRedirects(false);
            conn.setConnectTimeout(15000);
            conn.setReadTimeout(30000);
            conn.setRequestProperty("User-Agent",
                    "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 Chrome/120 Mobile Safari/537.36 LiuMusic/2.9");
            conn.setRequestProperty("Accept", "*/*");
            conn.setRequestProperty("Referer", "https://music.163.com/");
            int code = conn.getResponseCode();
            if (code == HttpURLConnection.HTTP_MOVED_PERM
                    || code == HttpURLConnection.HTTP_MOVED_TEMP
                    || code == HttpURLConnection.HTTP_SEE_OTHER
                    || code == 307 || code == 308) {
                String location = conn.getHeaderField("Location");
                conn.disconnect();
                if (location == null || location.isEmpty()) {
                    throw new IOException("Redirect without location");
                }
                current = new URL(new URL(current), location).toString();
                continue;
            }
            return conn;
        }
        throw new IOException("Too many redirects");
    }
}
