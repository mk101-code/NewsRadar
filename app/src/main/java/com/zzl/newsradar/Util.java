package com.zzl.newsradar;

import android.content.Context;
import android.net.ConnectivityManager;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.Charset;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.text.SimpleDateFormat;
import java.util.Calendar;
import java.util.Date;
import java.util.Locale;
import java.util.TimeZone;

/** 小工具：日期解析、HTML 清理 */
public final class Util {

    private static final String[] PATTERNS = {
            "EEE, dd MMM yyyy HH:mm:ss zzz",
            "EEE, dd MMM yyyy HH:mm:ss Z",
            "yyyy-MM-dd'T'HH:mm:ssXXX",
            "yyyy-MM-dd'T'HH:mm:ss'Z'",
            "yyyy-MM-dd HH:mm:ss Z",
            "yyyy-MM-dd HH:mm:ss",
            "yyyy/MM/dd HH:mm:ss",
            "yyyy-MM-dd HH:mm",
            "yyyy-MM-dd"
    };

    private Util() {
    }

    /** 轻量 HTTPS GET，供补充行情字段用；失败返回 null，不抛异常 */
    public static String httpGet(String urlStr) {
        HttpURLConnection conn = null;
        try {
            URL url = new URL(urlStr);
            conn = (HttpURLConnection) url.openConnection();
            conn.setConnectTimeout(6000);
            conn.setReadTimeout(8000);
            conn.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 13; Mobile)");
            conn.setRequestProperty("Referer", "https://finance.sina.com.cn/");
            conn.setInstanceFollowRedirects(true);
            if (conn.getResponseCode() != 200) return null;
            try (InputStream in = conn.getInputStream()) {
                ByteArrayOutputStream bos = new ByteArrayOutputStream();
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
                return new String(bos.toByteArray(), Charset.forName("UTF-8"));
            }
        } catch (Exception e) {
            return null;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    public static long parseDate(String raw) {
        if (raw == null) return 0L;
        // 个别源（36氪 www.feed）写成 "yyyy-MM-dd HH:mm:ss  +0800"，先把多余空格规整掉
        String s = raw.trim().replaceAll("\\s+", " ");
        if (s.isEmpty()) return 0L;
        for (String p : PATTERNS) {
            try {
                SimpleDateFormat f = new SimpleDateFormat(p, Locale.US);
                if (p.endsWith("'Z'")) {
                    f.setTimeZone(TimeZone.getTimeZone("UTC"));
                }
                Date d = f.parse(s);
                if (d != null) return d.getTime();
            } catch (Exception ignore) {
            }
        }
        return 0L;
    }

    public static String strip(String html) {
        if (html == null) return "";
        String s = html.replaceAll("<[^>]+>", " ");
        s = s.replace("&nbsp;", " ").replace("&amp;", "&").replace("&quot;", "\"")
                .replace("&lt;", "<").replace("&gt;", ">").replace("&#39;", "'")
                .replace("&ldquo;", "“").replace("&rdquo;", "”").replace("&mdash;", "—")
                .replace("&hellip;", "…");
        s = s.replaceAll("\\s+", " ").trim();
        if (s.length() > 300) s = s.substring(0, 300) + "…";
        return s;
    }

    public static String shortTime(long ms) {
        if (ms <= 0) return "时间未知";
        long diff = System.currentTimeMillis() - ms;
        long min = diff / 60000L;
        if (min < 1) return "刚刚";
        if (min < 60) return min + " 分钟前";
        long hour = min / 60;
        if (hour < 24) return hour + " 小时前";
        long day = hour / 24;
        if (day < 30) return day + " 天前";
        return new SimpleDateFormat("yyyy-MM-dd", Locale.CHINA).format(new Date(ms));
    }

    /** A 股常规交易时段（含集合竞价与盘后 5 分钟），按系统时区判断 */
    public static boolean isTradingTime() {
        Calendar c = Calendar.getInstance();
        int dow = c.get(Calendar.DAY_OF_WEEK);
        if (dow == Calendar.SATURDAY || dow == Calendar.SUNDAY) return false;
        int min = c.get(Calendar.HOUR_OF_DAY) * 60 + c.get(Calendar.MINUTE);
        return (min >= 9 * 60 + 15 && min <= 11 * 60 + 35)
                || (min >= 13 * 60 && min <= 15 * 60 + 5);
    }

    /** 原子写文件：先写临时文件再替换，避免中途异常把原记录写成半个 JSON */
    public static boolean atomicWrite(File target, byte[] data) {
        File parent = target.getParentFile();
        if (parent != null && !parent.exists() && !parent.mkdirs()) return false;
        File tmp = new File(parent, target.getName() + ".tmp");
        FileOutputStream out = null;
        try {
            out = new FileOutputStream(tmp);
            out.write(data);
            out.flush();
            out.getFD().sync();
            out.close();
            out = null;
            try {
                Files.move(tmp.toPath(), target.toPath(),
                        StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (Exception noAtomic) {
                // Android 7 (API 24/25) 可能不支持 ATOMIC_MOVE，退化为普通替换
                try {
                    Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING);
                } catch (Exception e) {
                    // 绝不先删原文件：替换失败时保留原文件，避免把记录丢光
                    return tmp.renameTo(target);
                }
            }
            return true;
        } catch (Exception ignore) {
            return false;
        } finally {
            if (out != null) {
                try { out.close(); } catch (Exception ignore) {}
            }
        }
    }

    /** 网络是否可用：声明了 ACCESS_NETWORK_STATE，拉取前先判断，避免无网时空转 */
    public static boolean isNetworkAvailable(Context c) {
        try {
            ConnectivityManager cm = (ConnectivityManager) c.getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm == null) return true;
            // minSdk 24，直接用未弃用的 NetworkCapabilities；判断失败时按可用处理
            android.net.Network n = cm.getActiveNetwork();
            if (n == null) return false;
            android.net.NetworkCapabilities cap = cm.getNetworkCapabilities(n);
            return cap == null
                    || cap.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET);
        } catch (Exception e) {
            return true;
        }
    }

    /** 判断 yyyy-MM-dd 形式的日期是否在最近 days 天内 */
    public static boolean withinDays(String ymd, int days) {
        if (ymd == null || ymd.length() < 10) return false;
        try {
            SimpleDateFormat f = new SimpleDateFormat("yyyy-MM-dd", Locale.US);
            f.setLenient(false);
            long t = f.parse(ymd.substring(0, 10)).getTime();
            long cutoff = System.currentTimeMillis() - days * 86400000L;
            return t >= cutoff && t <= System.currentTimeMillis() + 86400000L;
        } catch (Exception e) {
            return false;
        }
    }
}
