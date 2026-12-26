package com.liujinqi.music;

import android.content.Context;
import android.net.Uri;
import android.os.StatFs;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

final class LibraryStore {
    private final File rootDir;
    private final File songsDir;
    private final File coversDir;
    private final File lyricsDir;
    private final File libraryFile;

    LibraryStore(Context context) {
        rootDir = new File(context.getFilesDir(), "music-library");
        songsDir = new File(rootDir, "songs");
        coversDir = new File(rootDir, "covers");
        lyricsDir = new File(rootDir, "lyrics");
        libraryFile = new File(rootDir, "library.json");
        //noinspection ResultOfMethodCallIgnored
        songsDir.mkdirs();
        //noinspection ResultOfMethodCallIgnored
        coversDir.mkdirs();
        //noinspection ResultOfMethodCallIgnored
        lyricsDir.mkdirs();
    }

    File songsDir() { return songsDir; }
    File coversDir() { return coversDir; }
    File lyricsDir() { return lyricsDir; }

    synchronized JSONArray readRaw() {
        if (!libraryFile.isFile()) return new JSONArray();
        try {
            byte[] bytes = readAll(libraryFile, 20L * 1024L * 1024L);
            String text = new String(bytes, StandardCharsets.UTF_8).trim();
            if (text.isEmpty()) return new JSONArray();
            return new JSONArray(text);
        } catch (Exception ignored) {
            return new JSONArray();
        }
    }

    synchronized void writeRaw(JSONArray array) throws IOException {
        File tmp = new File(rootDir, "library.json.tmp");
        try (FileOutputStream out = new FileOutputStream(tmp)) {
            out.write(array.toString().getBytes(StandardCharsets.UTF_8));
            out.flush();
        }
        if (libraryFile.exists() && !libraryFile.delete()) {
            throw new IOException("Cannot replace library file");
        }
        if (!tmp.renameTo(libraryFile)) {
            throw new IOException("Cannot save library file");
        }
    }

    synchronized void add(JSONObject item) throws IOException {
        JSONArray array = readRaw();
        array.put(item);
        writeRaw(array);
    }

    synchronized boolean delete(String id) {
        JSONArray array = readRaw();
        JSONArray kept = new JSONArray();
        boolean removed = false;
        for (int i = 0; i < array.length(); i++) {
            JSONObject item = array.optJSONObject(i);
            if (item == null) continue;
            if (id.equals(item.optString("id"))) {
                removed = true;
                deleteQuietly(new File(songsDir, item.optString("fileName")));
                String cover = item.optString("coverName");
                if (!cover.isEmpty()) deleteQuietly(new File(coversDir, cover));
                String lyrics = item.optString("lyricsName");
                if (!lyrics.isEmpty()) deleteQuietly(new File(lyricsDir, lyrics));
            } else {
                kept.put(item);
            }
        }
        if (removed) {
            try { writeRaw(kept); } catch (IOException ignored) { }
        }
        return removed;
    }

    synchronized boolean containsSource(String sourceUrl, String title, String artist) {
        JSONArray array = readRaw();
        String wantedTitle = normalize(title);
        String wantedArtist = normalize(artist);
        for (int i = 0; i < array.length(); i++) {
            JSONObject item = array.optJSONObject(i);
            if (item == null) continue;
            if (sourceUrl != null && !sourceUrl.isEmpty() && sourceUrl.equals(item.optString("sourceUrl"))) {
                return true;
            }
            if (!wantedTitle.isEmpty()
                    && wantedTitle.equals(normalize(item.optString("title")))
                    && wantedArtist.equals(normalize(item.optString("artist")))) {
                return true;
            }
        }
        return false;
    }

    /** 已存进本地歌库的歌直接用本地文件播，不再下载。按来源地址或歌名+歌手匹配。 */
    synchronized File findLocalSongFile(String sourceUrl, String title, String artist) {
        JSONArray array = readRaw();
        String wantedTitle = normalize(title);
        String wantedArtist = normalize(artist);
        for (int i = 0; i < array.length(); i++) {
            JSONObject item = array.optJSONObject(i);
            if (item == null) continue;
            boolean match = (sourceUrl != null && !sourceUrl.isEmpty()
                    && sourceUrl.equals(item.optString("sourceUrl")))
                    || (!wantedTitle.isEmpty()
                    && wantedTitle.equals(normalize(item.optString("title")))
                    && wantedArtist.equals(normalize(item.optString("artist"))));
            if (!match) continue;
            File song = new File(songsDir, item.optString("fileName"));
            if (song.isFile() && song.length() > 0) return song;
        }
        return null;
    }

    synchronized boolean containsHash(String hash) {
        if (hash == null || hash.isEmpty()) return false;
        JSONArray array = readRaw();
        for (int i = 0; i < array.length(); i++) {
            JSONObject item = array.optJSONObject(i);
            if (item != null && hash.equals(item.optString("hash"))) return true;
        }
        return false;
    }

    synchronized JSONArray tracksForJs() {
        JSONArray raw = readRaw();
        JSONArray out = new JSONArray();
        for (int i = raw.length() - 1; i >= 0; i--) {
            JSONObject item = raw.optJSONObject(i);
            if (item == null) continue;
            File song = new File(songsDir, item.optString("fileName"));
            if (!song.isFile()) continue;
            JSONObject track = new JSONObject();
            try {
                track.put("id", item.optString("id"));
                track.put("title", item.optString("title", "未知歌曲"));
                track.put("artist", item.optString("artist", "未知歌手"));
                track.put("album", item.optString("album"));
                track.put("url", Uri.fromFile(song).toString());
                String coverName = item.optString("coverName");
                File cover = coverName.isEmpty() ? null : new File(coversDir, coverName);
                track.put("pic", cover != null && cover.isFile() ? Uri.fromFile(cover).toString() : "");
                String lyricsName = item.optString("lyricsName");
                File lyrics = lyricsName.isEmpty() ? null : new File(lyricsDir, lyricsName);
                String lyricsText = "";
                if (lyrics != null && lyrics.isFile()) {
                    try {
                        lyricsText = new String(readAll(lyrics, 1024L * 1024L), StandardCharsets.UTF_8);
                    } catch (IOException ignored) { }
                }
                track.put("lrc", "");
                track.put("lrcText", lyricsText);
                track.put("full", true);
                track.put("cross", false);
                track.put("local", true);
                track.put("source", item.optString("source", "local"));
                track.put("sourceUrl", item.optString("sourceUrl"));
                track.put("dur", formatDuration(item.optLong("durationMs")));
                track.put("size", item.optLong("size", song.length()));
                out.put(track);
            } catch (JSONException ignored) { }
        }
        return out;
    }

    synchronized JSONObject storageInfo() {
        JSONArray tracks = tracksForJs();
        long bytes = 0;
        for (int i = 0; i < tracks.length(); i++) {
            JSONObject t = tracks.optJSONObject(i);
            if (t != null) bytes += t.optLong("size");
        }
        long free = 0;
        try {
            StatFs stat = new StatFs(rootDir.getAbsolutePath());
            free = stat.getAvailableBytes();
        } catch (Exception ignored) { }
        JSONObject info = new JSONObject();
        try {
            info.put("count", tracks.length());
            info.put("bytes", bytes);
            info.put("freeBytes", free);
        } catch (JSONException ignored) { }
        return info;
    }

    static String normalize(String value) {
        if (value == null) return "";
        return value.toLowerCase(Locale.ROOT)
                .replaceAll("[\\s\\-_·・,，。.:：;；'’\"“”()（）\\[\\]]", "");
    }

    static String formatDuration(long ms) {
        if (ms <= 0) return "";
        long seconds = Math.round(ms / 1000.0);
        return String.format(Locale.ROOT, "%d:%02d", seconds / 60, seconds % 60);
    }

    static byte[] readAll(File file, long maxBytes) throws IOException {
        long len = file.length();
        if (len > maxBytes) throw new IOException("File too large");
        byte[] data = new byte[(int) len];
        try (FileInputStream in = new FileInputStream(file)) {
            int offset = 0;
            while (offset < data.length) {
                int n = in.read(data, offset, data.length - offset);
                if (n < 0) break;
                offset += n;
            }
            if (offset != data.length) throw new IOException("Short read");
        }
        return data;
    }

    static void deleteQuietly(File file) {
        if (file != null && file.exists()) {
            //noinspection ResultOfMethodCallIgnored
            file.delete();
        }
    }
}
