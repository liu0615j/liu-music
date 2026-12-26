package com.liujinqi.music;

public final class ShareLinkParserTest {
    private static void check(String name, String actual, String expected) {
        if (!expected.equals(actual)) {
            throw new AssertionError(name + ": expected <" + expected + "> but got <" + actual + ">");
        }
        System.out.println("OK " + name + " -> " + actual);
    }

    public static void main(String[] args) {
        check("netease share text",
                ShareLinkParser.queryFromShareText("分享周杰伦的单曲《晴天》 https://music.163.com/song?id=186016&userid=123"),
                "晴天 周杰伦");
        check("qq share text",
                ShareLinkParser.queryFromShareText("我正在听《稻香》周杰伦，QQ音乐 https://i.y.qq.com/v8/playsong.html?songmid=abc"),
                "稻香 周杰伦");
        check("plain song",
                ShareLinkParser.queryFromShareText("青花瓷 周杰伦"),
                "青花瓷 周杰伦");
        check("url only",
                ShareLinkParser.queryFromShareText("https://music.163.com/song?id=186016"),
                "");
        check("extract url punctuation",
                ShareLinkParser.extractUrl("听这个：https://music.163.com/song?id=186016。"),
                "https://music.163.com/song?id=186016");
        check("clean title",
                ShareLinkParser.cleanShareTitle("晴天 - 周杰伦 - 网易云音乐"),
                "晴天 - 周杰伦");
        System.out.println("All ShareLinkParser tests passed");
    }
}
