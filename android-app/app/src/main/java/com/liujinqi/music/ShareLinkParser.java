package com.liujinqi.music;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class ShareLinkParser {
    private ShareLinkParser() { }

    static String extractUrl(String text) {
        if (text == null) return "";
        Matcher matcher = Pattern.compile("https?://[^\\s<>\"']+").matcher(text);
        if (!matcher.find()) return "";
        String url = matcher.group();
        while (!url.isEmpty() && "，。；;、)）]】".indexOf(url.charAt(url.length() - 1)) >= 0) {
            url = url.substring(0, url.length() - 1);
        }
        return url;
    }

    static String queryFromShareText(String text) {
        if (text == null) return "";
        String url = extractUrl(text);
        String value = url.isEmpty() ? text : text.replace(url, " ");
        Matcher sharedByArtist = Pattern.compile(
                "(?:分享)?([^《，。；;]{1,30}?)的(?:单曲|歌曲)《([^》]{1,80})》").matcher(value);
        if (sharedByArtist.find()) {
            String artist = sharedByArtist.group(1).replace("分享", " ").trim();
            String title = sharedByArtist.group(2).trim();
            if (!artist.isEmpty() && artist.length() <= 30) return (title + " " + artist).trim();
            return title;
        }
        Matcher book = Pattern.compile("《([^》]{1,80})》").matcher(value);
        String bookTitle = book.find() ? book.group(1).trim() : "";

        value = value.replaceAll("(?i)https?://\\S+", " ");
        String[] phrases = {
                "分享歌曲", "分享单曲", "分享专辑", "分享歌单", "来自网易云音乐", "网易云音乐",
                "QQ音乐", "酷狗音乐", "酷我音乐", "咪咕音乐", "汽水音乐", "我正在听",
                "一起来听", "推荐歌曲", "歌曲详情", "点击链接", "打开链接", "复制链接",
                "查看详情", "立即收听", "快来听听", "分享给你", "分享"
        };
        for (String phrase : phrases) value = value.replace(phrase, " ");
        value = value.replaceAll("@[^\\s，。；;]+", " ");
        value = value.replaceAll("[\\[\\]【】()（）<>《》\"“”'‘’|｜]", " ");
        value = value.replaceAll("\\s+", " ").trim();
        value = value.replaceAll("^[\\-—–:：,，.。;；/\\\\]+|[\\-—–:：,，.。;；/\\\\]+$", "").trim();

        if (!bookTitle.isEmpty()) {
            String rest = value.replace(bookTitle, " ").replaceAll("\\s+", " ").trim()
                    .replaceAll("^[\\-—–:：,，.。;；/\\\\]+|[\\-—–:：,，.。;；/\\\\]+$", "").trim();
            if (rest.length() >= 2 && rest.length() <= 40) return (bookTitle + " " + rest).trim();
            return bookTitle;
        }
        if (value.length() < 2 || value.length() > 80) return "";
        String compact = value.replaceAll("\\s", "");
        if (compact.equals("歌曲") || compact.equals("音乐") || compact.equals("单曲")) return "";
        return value;
    }

    static String cleanShareTitle(String title) {
        if (title == null) return "";
        String value = title.replaceAll("\\s+", " ").trim();
        String[] suffixes = {
                " - 网易云音乐", "_网易云音乐", " | 网易云音乐", " - QQ音乐", "_QQ音乐",
                " | QQ音乐", " - 酷狗音乐", "_酷狗音乐", " - 酷我音乐", "_酷我音乐",
                " - 咪咕音乐", "_咪咕音乐", " - 歌曲详情", " - 单曲", " - 歌曲"
        };
        for (String suffix : suffixes) {
            if (value.endsWith(suffix)) value = value.substring(0, value.length() - suffix.length()).trim();
        }
        value = value.replace("分享歌曲", " ").replace("分享单曲", " ").trim();
        if (value.length() < 2 || value.length() > 100) return "";
        String compact = value.replaceAll("\\s", "");
        if (compact.equals("网易云音乐") || compact.equals("QQ音乐") || compact.equals("酷狗音乐")) return "";
        return value;
    }
}
