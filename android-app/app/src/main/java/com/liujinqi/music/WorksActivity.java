package com.liujinqi.music;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/** 「我的作品」：K歌录像列表，可播放、分享/上传（发微信等）、删除。视频本体在手机相册里。 */
public final class WorksActivity extends Activity {
    private LinearLayout listBox;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.rgb(14, 16, 19));
        root.setPadding(dp(16), dp(16), dp(16), dp(16));
        WindowInsetsHelper.apply(this, root, false, false,
                (left, top, right, bottom) -> root.setPadding(
                        dp(16) + left, dp(16) + top, dp(16) + right, dp(16) + bottom));

        LinearLayout topBar = new LinearLayout(this);
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        topBar.setGravity(Gravity.CENTER_VERTICAL);
        Button backButton = new Button(this);
        backButton.setText("‹ 返回");
        backButton.setTextSize(15);
        backButton.setOnClickListener(v -> finish());
        topBar.addView(backButton);
        TextView heading = new TextView(this);
        heading.setText("我的作品");
        heading.setTextColor(Color.WHITE);
        heading.setTextSize(22);
        heading.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        LinearLayout.LayoutParams headingParams = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        headingParams.leftMargin = dp(12);
        heading.setLayoutParams(headingParams);
        topBar.addView(heading);
        root.addView(topBar);

        TextView note = new TextView(this);
        note.setText("录好的K歌视频存在手机相册「在线音乐K歌」里，点分享就能发微信等。");
        note.setTextColor(Color.argb(200, 255, 255, 255));
        note.setTextSize(14);
        note.setPadding(0, dp(8), 0, dp(12));
        root.addView(note);

        ScrollView scroll = new ScrollView(this);
        listBox = new LinearLayout(this);
        listBox.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(listBox);
        root.addView(scroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        setContentView(root);
    }

    @Override
    protected void onResume() {
        super.onResume();
        refresh();
    }

    private void refresh() {
        listBox.removeAllViews();
        List<JSONObject> works = WorksStore.load(this);
        if (works.isEmpty()) {
            TextView empty = new TextView(this);
            empty.setText("还没有作品。\n先搜一首歌点开播放，再点「🎤 K歌录像」录一个。");
            empty.setTextColor(Color.argb(220, 255, 255, 255));
            empty.setTextSize(17);
            empty.setGravity(Gravity.CENTER);
            empty.setPadding(dp(12), dp(48), dp(12), dp(12));
            listBox.addView(empty);
            return;
        }
        SimpleDateFormat dateFormat = new SimpleDateFormat("M月d日 HH:mm", Locale.CHINA);
        for (JSONObject work : works) {
            String uriString = work.optString("uri");
            String workTitle = work.optString("title", "K歌作品");
            String artist = work.optString("artist");
            long durationMs = work.optLong("durationMs");
            long createdAt = work.optLong("createdAt");

            LinearLayout card = new LinearLayout(this);
            card.setOrientation(LinearLayout.VERTICAL);
            card.setBackgroundColor(Color.argb(38, 255, 255, 255));
            card.setPadding(dp(14), dp(12), dp(14), dp(12));
            LinearLayout.LayoutParams cardParams = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            cardParams.bottomMargin = dp(10);
            card.setLayoutParams(cardParams);

            TextView titleView = new TextView(this);
            titleView.setText("🎤 " + workTitle + (artist.isEmpty() ? "" : " · " + artist));
            titleView.setTextColor(Color.WHITE);
            titleView.setTextSize(17);
            titleView.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
            card.addView(titleView);

            TextView meta = new TextView(this);
            StringBuilder metaText = new StringBuilder();
            if (createdAt > 0) metaText.append(dateFormat.format(new Date(createdAt)));
            if (durationMs > 0) {
                if (metaText.length() > 0) metaText.append(" · ");
                metaText.append(KaraokeLogic.formatDuration(durationMs));
            }
            meta.setText(metaText.toString());
            meta.setTextColor(Color.argb(190, 255, 255, 255));
            meta.setTextSize(13);
            meta.setPadding(0, dp(2), 0, dp(8));
            card.addView(meta);

            LinearLayout actions = new LinearLayout(this);
            actions.setOrientation(LinearLayout.HORIZONTAL);
            Button playButton = actionButton("▶ 播放");
            playButton.setOnClickListener(v -> playWork(uriString));
            Button shareButton = actionButton("分享/上传");
            shareButton.setOnClickListener(v ->
                    KaraokeActivity.shareWork(this, Uri.parse(uriString), workTitle));
            Button deleteButton = actionButton("删除");
            deleteButton.setOnClickListener(v -> confirmDelete(uriString, workTitle));
            actions.addView(playButton);
            actions.addView(shareButton);
            actions.addView(deleteButton);
            card.addView(actions);
            listBox.addView(card);
        }
    }

    private Button actionButton(String text) {
        Button button = new Button(this);
        button.setText(text);
        button.setTextSize(16);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0, dp(50), 1f);
        params.rightMargin = dp(8);
        button.setLayoutParams(params);
        return button;
    }

    private void playWork(String uriString) {
        try {
            Intent intent = new Intent(Intent.ACTION_VIEW);
            intent.setDataAndType(Uri.parse(uriString), "video/mp4");
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            startActivity(intent);
        } catch (Exception e) {
            Toast.makeText(this, "打不开这个视频，去相册「在线音乐K歌」里看", Toast.LENGTH_LONG).show();
        }
    }

    private void confirmDelete(String uriString, String workTitle) {
        new AlertDialog.Builder(this)
                .setTitle("删掉这个作品？")
                .setMessage("《" + workTitle + "》会从相册里一起删掉，删了找不回来。")
                .setPositiveButton("删除", (d, w) -> {
                    boolean deleted = false;
                    try {
                        deleted = getContentResolver().delete(Uri.parse(uriString), null, null) > 0;
                    } catch (Exception ignored) { }
                    WorksStore.removeByUri(this, uriString);
                    Toast.makeText(this, deleted ? "已删除" : "已从列表去掉（相册里可能还要手动删）",
                            Toast.LENGTH_LONG).show();
                    refresh();
                })
                .setNegativeButton("不删", null)
                .show();
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}
