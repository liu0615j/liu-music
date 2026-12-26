package com.liujinqi.music;

public final class CacheLogicTest {
    private static void check(String name, Object actual, Object expected) {
        if (!expected.equals(actual)) {
            throw new AssertionError(name + ": expected <" + expected + "> but got <" + actual + ">");
        }
        System.out.println("OK " + name + " -> " + actual);
    }

    private static void checkTrue(String name, boolean actual) {
        check(name, actual, true);
    }

    private static void checkClose(String name, double actual, double expected) {
        if (Math.abs(actual - expected) > 0.0001) {
            throw new AssertionError(name + ": expected <" + expected + "> but got <" + actual + ">");
        }
        System.out.println("OK " + name + " -> " + actual);
    }

    public static void main(String[] args) {
        String urlA = "https://meting.example.top/api?server=netease&type=url&id=123";
        String urlB = "https://meting.example.top/api?server=netease&type=url&id=456";

        // 缓存命名：同一地址同名（命中缓存），不同歌不同名，扩展名清洗
        check("cache key stable", CacheLogic.cacheKey(urlA), CacheLogic.cacheKey(urlA));
        checkTrue("cache key differs", !CacheLogic.cacheKey(urlA).equals(CacheLogic.cacheKey(urlB)));
        check("cache key length", CacheLogic.cacheKey(urlA).length(), 40);
        checkTrue("cache file name ext",
                CacheLogic.cacheFileName(urlA, "MP3").endsWith(".mp3"));
        checkTrue("cache file name default ext",
                CacheLogic.cacheFileName(urlA, "").endsWith(".mp3"));
        checkTrue("cache file name same song same file",
                CacheLogic.cacheFileName(urlA, "mp3").equals(CacheLogic.cacheFileName(urlA, "mp3")));

        // 试听判定：≤65 秒拒绝，完整歌放行，未知时长不误判
        checkTrue("trial 30s", CacheLogic.isTrialDuration(30000));
        checkTrue("trial 65s", CacheLogic.isTrialDuration(65000));
        check("full 66s", CacheLogic.isTrialDuration(66000), false);
        check("full 4min", CacheLogic.isTrialDuration(240000), false);
        check("unknown 0", CacheLogic.isTrialDuration(0), false);

        // 下载进度：未知总大小 -1，已知 0-100 钳制
        check("progress unknown", CacheLogic.progressPercent(100, 0), -1);
        check("progress 0", CacheLogic.progressPercent(0, 1000), 0);
        check("progress 45", CacheLogic.progressPercent(450, 1000), 45);
        check("progress clamp", CacheLogic.progressPercent(2000, 1000), 100);

        // token 防串歌：只有最新 token 的回调算数
        checkTrue("token match", CacheLogic.tokenMatches("7", "7"));
        check("token stale", CacheLogic.tokenMatches("8", "7"), false);
        check("token empty latest", CacheLogic.tokenMatches("", ""), false);
        check("token null", CacheLogic.tokenMatches(null, "7"), false);

        // 录制方向：竖屏后置 sensor 90 → 90，前置 sensor 270 → 270，不倒不横
        check("hint back portrait", CacheLogic.orientationHint(90, false, 0), 90);
        check("hint front portrait", CacheLogic.orientationHint(270, true, 0), 270);
        check("hint back landscape", CacheLogic.orientationHint(90, false, 90), 0);
        check("hint front landscape", CacheLogic.orientationHint(270, true, 90), 0);

        // 预览 fit：完整显示取较小边，不铺满裁切
        // 手机竖屏 1080x2400，预览 1280x720：min(2400/720, 1080/1280)=0.84375
        checkClose("fit portrait", CacheLogic.fitScale(1080, 2400, 1280, 720), 0.84375);
        checkClose("fit exact", CacheLogic.fitScale(720, 1280, 1280, 720), 0.5625);
        checkClose("fit guard zero", CacheLogic.fitScale(0, 2400, 1280, 720), 1.0);

        System.out.println("All CacheLogic tests passed");
    }
}
