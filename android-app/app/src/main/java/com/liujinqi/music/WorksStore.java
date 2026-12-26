package com.liujinqi.music;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/** 「我的作品」索引：视频本体存在手机相册里，这里只记 uri/歌名/时间，方便 App 内列表、播放、分享、删除。 */
final class WorksStore {
    private WorksStore() { }

    private static File indexFile(Context context) {
        return new File(context.getFilesDir(), "karaoke_works.json");
    }

    static synchronized List<JSONObject> load(Context context) {
        List<JSONObject> works = new ArrayList<>();
        File file = indexFile(context);
        if (!file.exists()) return works;
        try (FileInputStream in = new FileInputStream(file)) {
            byte[] buffer = new byte[(int) Math.min(file.length(), 1024 * 1024)];
            int read = 0;
            int n;
            while (read < buffer.length && (n = in.read(buffer, read, buffer.length - read)) > 0) {
                read += n;
            }
            JSONArray array = new JSONArray(new String(buffer, 0, read, StandardCharsets.UTF_8));
            for (int i = 0; i < array.length(); i++) {
                JSONObject item = array.optJSONObject(i);
                if (item != null && !item.optString("uri").isEmpty()) works.add(item);
            }
        } catch (Exception ignored) { }
        return works;
    }

    static synchronized void add(Context context, JSONObject work) {
        List<JSONObject> works = load(context);
        works.add(0, work);
        save(context, works);
    }

    static synchronized void removeByUri(Context context, String uri) {
        List<JSONObject> works = load(context);
        List<JSONObject> kept = new ArrayList<>();
        for (JSONObject item : works) {
            if (!uri.equals(item.optString("uri"))) kept.add(item);
        }
        save(context, kept);
    }

    private static void save(Context context, List<JSONObject> works) {
        try {
            JSONArray array = new JSONArray();
            for (JSONObject item : works) array.put(item);
            try (FileOutputStream out = new FileOutputStream(indexFile(context))) {
                out.write(array.toString().getBytes(StandardCharsets.UTF_8));
            }
        } catch (Exception ignored) { }
    }
}
