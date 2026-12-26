package com.liujinqi.music;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** K歌纯逻辑：升降调、歌词定位、LRC 解析、作品文件名。不依赖 Android，可在 JVM 上测。 */
final class KaraokeLogic {
    static final int MIN_SEMITONES = -6;
    static final int MAX_SEMITONES = 6;

    private KaraokeLogic() { }

    static final class LyricLine {
        final long timeMs;
        final String text;

        LyricLine(long timeMs, String text) {
            this.timeMs = timeMs;
            this.text = text == null ? "" : text;
        }
    }

    static int clampSemitones(int semitones) {
        if (semitones < MIN_SEMITONES) return MIN_SEMITONES;
        if (semitones > MAX_SEMITONES) return MAX_SEMITONES;
        return semitones;
    }

    /** 半音数 -> PlaybackParams pitch 倍率：2^(n/12)。 */
    static float pitchFactor(int semitones) {
        return (float) Math.pow(2.0, semitones / 12.0);
    }

    static String pitchLabel(int semitones) {
        int n = clampSemitones(semitones);
        if (n == 0) return "原调";
        if (n > 0) return "升" + n + "调";
        return "降" + (-n) + "调";
    }

    /** 当前播放位置对应哪一行歌词：最后一个 timeMs <= positionMs 的下标；还没到第一行返回 -1。 */
    static int lyricIndexAt(List<LyricLine> lines, long positionMs) {
        if (lines == null || lines.isEmpty()) return -1;
        int lo = 0;
        int hi = lines.size() - 1;
        int result = -1;
        while (lo <= hi) {
            int mid = (lo + hi) >>> 1;
            if (lines.get(mid).timeMs <= positionMs) {
                result = mid;
                lo = mid + 1;
            } else {
                hi = mid - 1;
            }
        }
        return result;
    }

    private static final Pattern STAMP = Pattern.compile("\\[(\\d+):(\\d+(?:\\.\\d+)?)\\]");
    private static final Pattern OFFSET = Pattern.compile("\\[offset:\\s*(-?\\d+)\\]", Pattern.CASE_INSENSITIVE);
    private static final Pattern ANY_TAG = Pattern.compile("\\[[^\\]]*\\]");

    /** 解析 LRC 文本（支持一行多个时间戳和 [offset:]），按时间排序。 */
    static List<LyricLine> parseLrc(String text) {
        List<LyricLine> out = new ArrayList<>();
        if (text == null || text.trim().isEmpty()) return out;
        long offsetMs = 0;
        Matcher om = OFFSET.matcher(text);
        if (om.find()) {
            try { offsetMs = Long.parseLong(om.group(1)); } catch (NumberFormatException ignored) { }
        }
        for (String rawLine : text.split("\n")) {
            Matcher stamps = STAMP.matcher(rawLine);
            List<Long> times = new ArrayList<>();
            while (stamps.find()) {
                long minutes = Long.parseLong(stamps.group(1));
                double seconds = Double.parseDouble(stamps.group(2));
                times.add(minutes * 60000L + Math.round(seconds * 1000.0) + offsetMs);
            }
            if (times.isEmpty()) continue;
            String lyric = ANY_TAG.matcher(rawLine).replaceAll("").trim();
            if (lyric.isEmpty()) continue;
            for (long t : times) out.add(new LyricLine(Math.max(0, t), lyric));
        }
        Collections.sort(out, (a, b) -> Long.compare(a.timeMs, b.timeMs));
        return out;
    }

    /** 作品文件名：歌名_20261226_001530.mp4，歌名里的非法字符去掉。 */
    static String workFileName(String title, long epochMillis) {
        return workFileName(title, epochMillis, TimeZone.getDefault());
    }

    static String workFileName(String title, long epochMillis, TimeZone zone) {
        String base = sanitizeTitle(title);
        SimpleDateFormat format = new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.ROOT);
        format.setTimeZone(zone);
        return base + "_" + format.format(new Date(epochMillis)) + ".mp4";
    }

    static String sanitizeTitle(String title) {
        String value = title == null ? "" : title.trim();
        value = value.replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]", " ").replaceAll("\\s+", " ").trim();
        if (value.length() > 40) value = value.substring(0, 40).trim();
        return value.isEmpty() ? "K歌作品" : value;
    }

    static String formatDuration(long ms) {
        if (ms < 0) ms = 0;
        long totalSeconds = ms / 1000;
        return (totalSeconds / 60) + ":" + String.format(Locale.ROOT, "%02d", totalSeconds % 60);
    }
}
