package com.liujinqi.music;

import java.util.List;
import java.util.TimeZone;

public final class KaraokeLogicTest {
    private static void check(String name, Object actual, Object expected) {
        if (!expected.equals(actual)) {
            throw new AssertionError(name + ": expected <" + expected + "> but got <" + actual + ">");
        }
        System.out.println("OK " + name + " -> " + actual);
    }

    private static void checkClose(String name, double actual, double expected) {
        if (Math.abs(actual - expected) > 0.0001) {
            throw new AssertionError(name + ": expected <" + expected + "> but got <" + actual + ">");
        }
        System.out.println("OK " + name + " -> " + actual);
    }

    public static void main(String[] args) {
        // 升降调倍率 2^(n/12)
        checkClose("pitch 0", KaraokeLogic.pitchFactor(0), 1.0);
        checkClose("pitch +12", KaraokeLogic.pitchFactor(12), 2.0);
        checkClose("pitch -12", KaraokeLogic.pitchFactor(-12), 0.5);
        checkClose("pitch +1", KaraokeLogic.pitchFactor(1), 1.059463);
        checkClose("pitch -6", KaraokeLogic.pitchFactor(-6), 0.707107);
        checkClose("pitch +6", KaraokeLogic.pitchFactor(6), 1.414214);

        // 范围钳制 -6..+6
        check("clamp high", KaraokeLogic.clampSemitones(9), 6);
        check("clamp low", KaraokeLogic.clampSemitones(-9), -6);
        check("clamp mid", KaraokeLogic.clampSemitones(2), 2);

        // 调名显示
        check("label 0", KaraokeLogic.pitchLabel(0), "原调");
        check("label +1", KaraokeLogic.pitchLabel(1), "升1调");
        check("label -2", KaraokeLogic.pitchLabel(-2), "降2调");
        check("label clamp", KaraokeLogic.pitchLabel(99), "升6调");

        // LRC 解析：多时间戳、offset、元数据行忽略、排序
        List<KaraokeLogic.LyricLine> lines = KaraokeLogic.parseLrc(
                "[ti:晴天]\n[offset:500]\n[00:10.00]故事的小黄花\n"
                        + "[00:05.50][00:20.00]重复的一句\n[00:15.25]从出生那年就飘着\n");
        check("lrc count", lines.size(), 4);
        check("lrc first time", lines.get(0).timeMs, 6000L);
        check("lrc first text", lines.get(0).text, "重复的一句");
        check("lrc second time", lines.get(1).timeMs, 10500L);
        check("lrc last time", lines.get(3).timeMs, 20500L);
        check("lrc empty", KaraokeLogic.parseLrc("").size(), 0);
        check("lrc null", KaraokeLogic.parseLrc(null).size(), 0);

        // 歌词行定位
        check("index before first", KaraokeLogic.lyricIndexAt(lines, 0), -1);
        check("index at first", KaraokeLogic.lyricIndexAt(lines, 6000), 0);
        check("index between", KaraokeLogic.lyricIndexAt(lines, 12000), 1);
        check("index exact third", KaraokeLogic.lyricIndexAt(lines, 15750), 2);
        check("index after last", KaraokeLogic.lyricIndexAt(lines, 999999), 3);
        check("index empty list", KaraokeLogic.lyricIndexAt(java.util.Collections.emptyList(), 1000), -1);

        // 作品文件名
        TimeZone shanghai = TimeZone.getTimeZone("Asia/Shanghai");
        long epoch = 1766668500000L; // 2025-12-25 21:15:00 Asia/Shanghai
        check("file name", KaraokeLogic.workFileName("晴天", epoch, shanghai),
                "晴天_20251225_211500.mp4");
        check("file name illegal chars", KaraokeLogic.workFileName("a/b:c*d?e", epoch, shanghai),
                "a b c d e_20251225_211500.mp4");
        check("file name empty title", KaraokeLogic.workFileName("", epoch, shanghai),
                "K歌作品_20251225_211500.mp4");
        check("sanitize long", KaraokeLogic.sanitizeTitle(
                "1234567890123456789012345678901234567890EXTRA").length(), 40);

        // 时长格式
        check("duration 0", KaraokeLogic.formatDuration(0), "0:00");
        check("duration 65s", KaraokeLogic.formatDuration(65000), "1:05");
        check("duration 10min", KaraokeLogic.formatDuration(600000), "10:00");

        System.out.println("All KaraokeLogic tests passed");
    }
}
