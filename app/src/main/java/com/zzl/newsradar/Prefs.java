package com.zzl.newsradar;

import android.content.Context;
import android.content.SharedPreferences;

/** 用户设置的轻量持久化 */
public final class Prefs {

    private static final String FILE = "newsradar";
    private static final String K_WINDOW = "window_days";
    private static final String K_AUTO = "auto_refresh";
    private static final String K_LAST = "last_update";
    private static final String K_REPO = "update_repo";
    private static final String K_UPDATE_CHECK = "update_last_check";
    private static final String K_PENDING_APK = "update_pending_apk";

    private Prefs() {
    }

    public static String fileName() {
        return FILE;
    }

    private static SharedPreferences sp(Context c) {
        return c.getSharedPreferences(FILE, Context.MODE_PRIVATE);
    }

    public static int window(Context c) {
        return sp(c).getInt(K_WINDOW, 30);
    }

    public static void setWindow(Context c, int days) {
        sp(c).edit().putInt(K_WINDOW, days).apply();
    }

    public static boolean autoRefresh(Context c) {
        return sp(c).getBoolean(K_AUTO, true);
    }

    public static void setAutoRefresh(Context c, boolean on) {
        sp(c).edit().putBoolean(K_AUTO, on).apply();
    }

    public static long lastUpdate(Context c) {
        return sp(c).getLong(K_LAST, 0L);
    }

    public static void setLastUpdate(Context c, long ms) {
        sp(c).edit().putLong(K_LAST, ms).apply();
    }

    /** 胜率缓存：按规则存 "日期|5日胜率|5日次数|次日胜率|次日次数|区间" */
    public static String win(Context c, String key) {
        return sp(c).getString("win_" + key, "");
    }

    public static void setWin(Context c, String key, String v) {
        sp(c).edit().putString("win_" + key, v).apply();
    }

    // ---------- 应用更新（GitHub Releases）

    public static String updateRepo(Context c) {
        return sp(c).getString(K_REPO, "mk101-code/NewsRadar");
    }

    public static void setUpdateRepo(Context c, String repo) {
        sp(c).edit().putString(K_REPO, repo == null ? "" : repo).apply();
    }

    public static long updateLastCheck(Context c) {
        return sp(c).getLong(K_UPDATE_CHECK, 0L);
    }

    public static void setUpdateLastCheck(Context c, long ms) {
        sp(c).edit().putLong(K_UPDATE_CHECK, ms).apply();
    }

    /** 已下载校验完成、等待「安装未知应用」授权后继续安装的包路径 */
    public static String pendingApk(Context c) {
        return sp(c).getString(K_PENDING_APK, "");
    }

    public static void setPendingApk(Context c, String path) {
        sp(c).edit().putString(K_PENDING_APK, path == null ? "" : path).apply();
    }
}
