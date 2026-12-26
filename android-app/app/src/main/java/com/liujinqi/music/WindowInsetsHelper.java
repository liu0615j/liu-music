package com.liujinqi.music;

import android.app.Activity;
import android.graphics.Color;
import android.graphics.Insets;
import android.os.Build;
import android.view.View;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowInsetsController;

/**
 * 统一处理状态栏、导航栏、刘海和键盘占用的高度。
 *
 * targetSdk 35 在 Android 15+ 会强制 edge-to-edge，页面会铺到系统栏下面；
 * 这里把真实 insets 交给每个页面自己的容器，避免写死 36dp/40dp 猜状态栏高度。
 */
final class WindowInsetsHelper {
    interface Listener {
        void onInsets(int left, int top, int right, int bottom);
    }

    private WindowInsetsHelper() { }

    static void apply(Activity activity, View root, boolean includeIme,
                      boolean lightBars, Listener listener) {
        Window window = activity.getWindow();
        window.setStatusBarColor(Color.TRANSPARENT);
        window.setNavigationBarColor(Color.TRANSPARENT);
        if (Build.VERSION.SDK_INT >= 30) {
            window.setDecorFitsSystemWindows(false);
        }
        setLightBars(window, lightBars);

        // v2.8：真机（OPPO）上 insets 回调给的 top 可能是 0，
        // 标题上半截被状态栏盖住。先按系统状态栏高度兜底，
        // 回调来了也取两者较大值，标题永远在状态栏下方完整显示。
        int statusBarHeight = statusBarHeight(activity);
        listener.onInsets(0, statusBarHeight, 0, 0);

        root.setOnApplyWindowInsetsListener((view, insets) -> {
            int left;
            int top;
            int right;
            int bottom;
            if (Build.VERSION.SDK_INT >= 30) {
                int types = WindowInsets.Type.statusBars()
                        | WindowInsets.Type.navigationBars()
                        | WindowInsets.Type.displayCutout();
                if (includeIme) types |= WindowInsets.Type.ime();
                Insets bars = insets.getInsets(types);
                left = bars.left;
                top = bars.top;
                right = bars.right;
                bottom = bars.bottom;
            } else {
                // API 26-29：adjustResize 时 system window inset 底部包含键盘高度。
                left = insets.getSystemWindowInsetLeft();
                top = insets.getSystemWindowInsetTop();
                right = insets.getSystemWindowInsetRight();
                bottom = insets.getSystemWindowInsetBottom();
            }
            listener.onInsets(left, Math.max(top, statusBarHeight), right, bottom);
            return WindowInsets.CONSUMED;
        });
        root.requestApplyInsets();
    }

    private static int statusBarHeight(Activity activity) {
        int id = activity.getResources().getIdentifier(
                "status_bar_height", "dimen", "android");
        return id > 0
                ? activity.getResources().getDimensionPixelSize(id)
                : 0;
    }

    static void setLightBars(Window window, boolean lightBars) {
        if (Build.VERSION.SDK_INT >= 30) {
            WindowInsetsController controller = window.getInsetsController();
            if (controller != null) {
                int appearance = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                        | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
                controller.setSystemBarsAppearance(lightBars ? appearance : 0, appearance);
            }
            return;
        }

        int flags = View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION;
        if (lightBars) {
            flags |= View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
            if (Build.VERSION.SDK_INT >= 26) {
                flags |= View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
            }
        }
        window.getDecorView().setSystemUiVisibility(flags);
    }
}
