package com.liujinqi.music;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Locale;

/**
 * 音频缓存 / 相机方向的纯逻辑：不依赖 Android，可在 JVM 上测。
 * 在线歌先下载到缓存再播本地文件（直连 meting 重定向地址在 liu 的 OPPO 上没声音）。
 */
final class CacheLogic {
    /** 付费/试听判定：在线歌时长 ≤65 秒视为试听，不要。 */
    static final long TRIAL_MAX_MS = 65000L;

    private CacheLogic() { }

    /** 缓存键：歌曲地址的 SHA-256 前 40 位十六进制。同一首歌地址不变就命中同一缓存。 */
    static String cacheKey(String url) {
        String value = url == null ? "" : url.trim();
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(value.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder();
            for (byte b : hash) hex.append(String.format(Locale.ROOT, "%02x", b));
            return hex.substring(0, 40);
        } catch (Exception e) {
            // SHA-256 在任何 JVM 上都有；真出问题时退化为 hashCode，保证不崩
            return String.format(Locale.ROOT, "%08x", value.hashCode());
        }
    }

    static String cacheFileName(String url, String ext) {
        String cleanExt = ext == null ? "" : ext.trim().toLowerCase(Locale.ROOT)
                .replaceAll("[^a-z0-9]", "");
        if (cleanExt.isEmpty()) cleanExt = "mp3";
        return cacheKey(url) + "." + cleanExt;
    }

    static boolean isTrialDuration(long durationMs) {
        return durationMs > 0 && durationMs <= TRIAL_MAX_MS;
    }

    /** 下载进度百分比：总大小未知返回 -1（界面显示「加载中…」），已知返回 0-100。 */
    static int progressPercent(long done, long total) {
        if (total <= 0) return -1;
        if (done <= 0) return 0;
        long percent = done * 100L / total;
        if (percent > 100) percent = 100;
        return (int) percent;
    }

    /** 防串歌：只有最新一次点歌的 token 回调才算数，旧下载的回调一律忽略。 */
    static boolean tokenMatches(String latestToken, String callbackToken) {
        return latestToken != null && !latestToken.isEmpty()
                && latestToken.equals(callbackToken);
    }

    /**
     * 录制方向提示（MediaRecorder.setOrientationHint）。
     * 竖屏固定时 deviceDegrees=0：后置常见 sensor=90 → hint 90；前置常见 sensor=270 → hint 270，
     * 录出来的视频才是正的竖屏，不倒不横。
     */
    static int orientationHint(int sensorOrientation, boolean frontFacing, int deviceDegrees) {
        int hint = frontFacing
                ? (sensorOrientation + deviceDegrees) % 360
                : (sensorOrientation - deviceDegrees + 360) % 360;
        return (hint + 360) % 360;
    }

    /**
     * 预览完整显示（fit）的缩放：取较小的一边，整个画面都看得见、留黑边，
     * 不像铺满裁切（Math.max）那样把脸放大裁掉。参数与 Camera2 常用公式一致：
     * scale = min(viewHeight / previewHeight, viewWidth / previewWidth)。
     */
    static double fitScale(int viewWidth, int viewHeight, int previewWidth, int previewHeight) {
        if (viewWidth <= 0 || viewHeight <= 0 || previewWidth <= 0 || previewHeight <= 0) return 1.0;
        return Math.min((double) viewHeight / previewHeight,
                (double) viewWidth / previewWidth);
    }
}
