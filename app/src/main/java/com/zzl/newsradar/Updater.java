package com.zzl.newsradar;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.content.pm.SigningInfo;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 应用内检查更新：GitHub Releases -> 下载 APK -> 校验包名/签名/版本号 -> 交给系统安装器覆盖安装。
 * Android 不允许普通应用静默安装，最后一步仍需用户在系统界面点「安装」。
 */
public final class Updater {

    private static final String API_BASE = "https://api.github.com/repos/";
    private static final String UA = "NewsRadar-Android";
    /** 下载线路：直连优先，失败后依次尝试公开 GitHub 加速镜像（前缀拼在原地址前） */
    private static final String[] MIRRORS = {
            "https://ghfast.top/",
            "https://gh-proxy.com/",
            "https://ghproxy.net/"
    };
    private static final long AUTO_CHECK_GAP = 12 * 3600 * 1000L;

    private Updater() {
    }

    // ------------------------------------------------------------ 数据结构

    public static final class Release {
        public boolean ok = false;
        public boolean newer = false;
        public String repo = "";
        public String tag = "";
        public String version = "";
        public String notes = "";
        public String apkName = "";
        public String apkUrl = "";
        public String pageUrl = "";
        public long size = 0;
        public String error = "";
    }

    public interface Cb {
        /** 主线程回调；percent 为 -1 表示总量未知 */
        void onProgress(int percent, String text);

        /** 主线程回调 */
        void onDone(boolean ok, File file, String msg);
    }

    interface Sink {
        void pct(int percent, long got, long total);
    }

    // ------------------------------------------------------------ 仓库地址

    /** 接受 "owner/repo"、"https://github.com/owner/repo"、带 .git / 末尾斜杠等写法，统一成 owner/repo */
    public static String normalizeRepo(String raw) {
        if (raw == null) return "";
        String s = raw.trim();
        if (s.isEmpty()) return "";
        s = s.replace(" ", "");
        int idx = s.indexOf("github.com/");
        if (idx >= 0) {
            s = s.substring(idx + "github.com/".length());
        } else if (s.startsWith("http://") || s.startsWith("https://")) {
            s = s.substring(s.indexOf("://") + 3);
        }
        while (s.startsWith("/")) s = s.substring(1);
        if (s.startsWith("www.")) s = s.substring(4);
        int q = s.indexOf('?');
        if (q >= 0) s = s.substring(0, q);
        int h = s.indexOf('#');
        if (h >= 0) s = s.substring(0, h);
        if (s.endsWith("/")) s = s.substring(0, s.length() - 1);
        if (s.toLowerCase(Locale.US).endsWith(".git")) s = s.substring(0, s.length() - 4);
        String[] p = s.split("/");
        if (p.length < 2 || p[0].isEmpty() || p[1].isEmpty()) return "";
        // owner / repo 只允许 GitHub 合法字符
        if (!p[0].matches("[A-Za-z0-9](?:[A-Za-z0-9-]{0,38})")) return "";
        if (!p[1].matches("[A-Za-z0-9._-]+")) return "";
        return p[0] + "/" + p[1];
    }

    // ------------------------------------------------------------ 版本比较

    /** "v2.3.1" / "release-2.3" -> "2.3.1" / "2.3"；解析不出数字时返回空串 */
    public static String normalizeVersion(String raw) {
        if (raw == null) return "";
        String s = raw.trim();
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("([0-9]+(?:\\.[0-9]+){0,3})").matcher(s);
        if (!m.find()) return "";
        String v = m.group(1);
        while (v.length() > 1 && (v.startsWith("0") && !v.startsWith("0."))) {
            v = v.substring(1);
        }
        return v;
    }

    /** a > b 返回 1，a < b 返回 -1，无法比较或相等返回 0 */
    public static int compareVersion(String a, String b) {
        String va = normalizeVersion(a);
        String vb = normalizeVersion(b);
        if (va.isEmpty() || vb.isEmpty()) return 0;
        String[] pa = va.split("\\.");
        String[] pb = vb.split("\\.");
        int n = Math.max(pa.length, pb.length);
        for (int i = 0; i < n; i++) {
            int x = i < pa.length ? parseInt(pa[i]) : 0;
            int y = i < pb.length ? parseInt(pb[i]) : 0;
            if (x != y) return x > y ? 1 : -1;
        }
        return 0;
    }

    private static int parseInt(String s) {
        try {
            return Integer.parseInt(s);
        } catch (Exception e) {
            return 0;
        }
    }

    // ------------------------------------------------------------ 检查更新

    public static String currentVersion(Context c) {
        try {
            PackageInfo pi = c.getPackageManager().getPackageInfo(c.getPackageName(), 0);
            return pi.versionName == null ? "" : pi.versionName;
        } catch (Exception e) {
            return "";
        }
    }

    private static long versionCode(PackageInfo pi) {
        if (pi == null) return 0L;
        if (Build.VERSION.SDK_INT >= 28) return pi.getLongVersionCode();
        return pi.versionCode;
    }

    /** 同步请求 GitHub Releases，务必在子线程调用 */
    public static Release check(String repoInput, String currentVersion) {
        Release r = new Release();
        String repo = normalizeRepo(repoInput);
        if (repo.isEmpty()) {
            r.error = "请先填写 GitHub 仓库（格式：用户名/仓库名）";
            return r;
        }
        r.repo = repo;
        String body = null;
        String err = null;
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(API_BASE + repo + "/releases?per_page=10").openConnection();
            c.setConnectTimeout(15000);
            c.setReadTimeout(12000);
            c.setInstanceFollowRedirects(true);
            c.setRequestProperty("User-Agent", UA);
            c.setRequestProperty("Accept", "application/vnd.github+json");
            c.setRequestProperty("X-GitHub-Api-Version", "2022-11-28");
            int code = c.getResponseCode();
            if (code == 200) {
                body = readText(c.getInputStream());
            } else if (code == 404) {
                err = "仓库不存在或还没有发布 Release";
            } else if (code == 403 || code == 429) {
                err = "GitHub 接口被限流（HTTP " + code + "），过一会儿再试";
            } else {
                err = "GitHub 返回 HTTP " + code;
            }
        } catch (Exception e) {
            err = "连不上 GitHub（" + e.getClass().getSimpleName() + "），请检查当前网络能否访问 github.com";
        } finally {
            if (c != null) c.disconnect();
        }
        if (body == null) {
            r.error = err == null ? "检查更新失败" : err;
            return r;
        }
        return parseReleaseList(body, currentVersion);
    }

    /** 解析 /releases 返回的 JSON 数组：取最新一个带 .apk 附件的非 draft Release */
    static Release parseReleaseList(String json, String currentVersion) {
        Release r = new Release();
        try {
            JSONArray arr = new JSONArray(json);
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null || o.optBoolean("draft", false)) continue;
                JSONArray assets = o.optJSONArray("assets");
                if (assets == null) continue;
                JSONObject apk = null;
                for (int j = 0; j < assets.length(); j++) {
                    JSONObject a = assets.optJSONObject(j);
                    if (a == null) continue;
                    if (a.optString("name", "").toLowerCase(Locale.US).endsWith(".apk")) {
                        apk = a;
                        break;
                    }
                }
                if (apk == null) continue;
                r.tag = o.optString("tag_name", "").trim();
                r.version = normalizeVersion(r.tag);
                if (r.version.isEmpty()) r.version = r.tag;
                r.notes = o.optString("body", "");
                r.pageUrl = o.optString("html_url", "");
                r.apkName = apk.optString("name", "");
                r.apkUrl = apk.optString("browser_download_url", "").trim();
                r.size = apk.optLong("size", 0);
                if (r.apkUrl.isEmpty()) {
                    r.error = "Release 的 APK 附件缺少下载地址";
                    return r;
                }
                r.ok = true;
                r.newer = compareVersion(r.version, currentVersion) > 0;
                return r;
            }
            r.error = "最新 Release 里没有 .apk 附件（请把 APK 上传到 Release 附件）";
        } catch (Exception e) {
            r.error = "解析 GitHub 返回失败";
        }
        return r;
    }

    /** 启动时静默检查：已配置仓库、距离上次检查超过 12 小时且有新版本才弹窗 */
    public static void autoCheck(final Activity act) {
        if (act == null || act.isFinishing()) return;
        final String repo = Prefs.updateRepo(act);
        if (normalizeRepo(repo).isEmpty()) return;
        if (!Util.isNetworkAvailable(act)) return;
        long last = Prefs.updateLastCheck(act);
        long now = System.currentTimeMillis();
        if (last > 0 && now - last < AUTO_CHECK_GAP && now >= last) return;
        final Context app = act.getApplicationContext();
        final String cur = currentVersion(act);
        new Thread(new Runnable() {
            @Override
            public void run() {
                final Release r = check(repo, cur);
                new Handler(Looper.getMainLooper()).post(new Runnable() {
                    @Override
                    public void run() {
                        if (act.isFinishing() || act.isDestroyed()) return;
                        if (r.ok) Prefs.setUpdateLastCheck(app, System.currentTimeMillis());
                        if (r.ok && r.newer) showUpdateDialog(act, r);
                    }
                });
            }
        }, "update-check").start();
    }

    // ------------------------------------------------------------ 下载

    /** 下载并校验 APK；回调都在主线程。文件落在 files/updates/ 下 */
    public static void downloadApk(final Context app, final Release rel, final Cb cb) {
        final Handler h = new Handler(Looper.getMainLooper());
        final String ver = normalizeVersion(rel.version);
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    File dir = new File(app.getFilesDir(), "updates");
                    if (!dir.exists() && !dir.mkdirs()) {
                        done(h, cb, false, null, "无法创建下载目录");
                        return;
                    }
                    File[] olds = dir.listFiles();
                    if (olds != null) {
                        for (File f : olds) {
                            if (f.isFile()) f.delete();
                        }
                    }
                    String name = "newsradar-" + (ver.isEmpty() ? "update" : ver.replaceAll("[^0-9.]", "")) + ".apk";
                    if (name.equals("newsradar-.apk")) name = "newsradar-update.apk";
                    File out = new File(dir, name);

                    List<String> urls = new ArrayList<>();
                    urls.add(rel.apkUrl);
                    for (String m : MIRRORS) urls.add(m + rel.apkUrl);

                    String last = "没有可用的下载地址";
                    for (int i = 0; i < urls.size(); i++) {
                        final String line = i == 0 ? "直连 GitHub：" : "备用线路 " + i + "：";
                        post(h, cb, 0, line + "连接中…");
                        String err = fetch(urls.get(i), out, rel.size, new Sink() {
                            @Override
                            public void pct(int percent, long got, long total) {
                                String size = human(got) + (total > 0 ? " / " + human(total) : "");
                                post(h, cb, percent, line + "下载中 " + size);
                            }
                        });
                        if (err != null) {
                            last = line + err;
                            out.delete();
                            continue;
                        }
                        if (!verifyApk(app, out, true)) {
                            last = line + "下载的文件校验未通过（包名/签名/版本不符或文件损坏）";
                            out.delete();
                            continue;
                        }
                        done(h, cb, true, out, "已下载并通过校验");
                        return;
                    }
                    done(h, cb, false, null, last);
                } catch (Exception e) {
                    done(h, cb, false, null, "下载异常：" + e.getClass().getSimpleName());
                }
            }
        }, "update-download").start();
    }

    private static void post(Handler h, final Cb cb, final int pct, final String text) {
        h.post(new Runnable() {
            @Override
            public void run() {
                if (cb != null) cb.onProgress(pct, text);
            }
        });
    }

    private static void done(Handler h, final Cb cb, final boolean ok, final File f, final String msg) {
        h.post(new Runnable() {
            @Override
            public void run() {
                if (cb != null) cb.onDone(ok, f, msg);
            }
        });
    }

    /**
     * 单线路下载到 out；成功返回 null，失败返回简短原因。
     * 校验：HTTP 200、非 HTML、长度与 Content-Length（或预期大小）一致、ZIP 魔数 PK。
     */
    static String fetch(String url, File out, long expect, Sink sink) {
        HttpURLConnection c = null;
        InputStream in = null;
        FileOutputStream fo = null;
        File tmp = new File(out.getParentFile(), out.getName() + ".part");
        boolean ok = false;
        try {
            c = (HttpURLConnection) new URL(url).openConnection();
            c.setConnectTimeout(15000);
            c.setReadTimeout(20000);
            c.setInstanceFollowRedirects(true);
            c.setRequestProperty("User-Agent", UA);
            c.setRequestProperty("Accept", "*/*");
            int code = c.getResponseCode();
            if (code != 200) return "HTTP " + code;
            String ct = c.getContentType();
            if (ct != null && ct.toLowerCase(Locale.US).contains("text/html")) return "返回了网页而不是 APK";
            long len = c.getContentLengthLong();
            long total = len > 0 ? len : expect;
            in = c.getInputStream();
            fo = new FileOutputStream(tmp);
            byte[] buf = new byte[16384];
            long got = 0;
            int lastPct = -2;
            int n;
            while ((n = in.read(buf)) > 0) {
                fo.write(buf, 0, n);
                got += n;
                int pct = total > 0 ? (int) Math.min(99, got * 100 / total) : -1;
                if (pct != lastPct) {
                    lastPct = pct;
                    if (sink != null) sink.pct(pct, got, total);
                }
            }
            fo.flush();
            fo.getFD().sync();
            fo.close();
            fo = null;
            in.close();
            in = null;
            if (got < 1024) return "文件太小，不是有效 APK";
            if (len > 0 && got != len) return "下载不完整（" + got + "/" + len + " 字节）";
            if (expect > 0 && got != expect) return "文件大小与 Release 声明不一致（" + got + "/" + expect + " 字节）";
            if (!looksLikeZip(tmp)) return "文件头不是 APK/ZIP";
            if (out.exists()) out.delete();
            if (!tmp.renameTo(out)) {
                // 个别文件系统 rename 覆盖失败：复制后再删临时文件
                copy(tmp, out);
                tmp.delete();
            }
            ok = true;
            return null;
        } catch (Exception e) {
            return "网络中断（" + e.getClass().getSimpleName() + "）";
        } finally {
            if (fo != null) try { fo.close(); } catch (Exception ignore) {}
            if (in != null) try { in.close(); } catch (Exception ignore) {}
            if (c != null) c.disconnect();
            if (!ok) tmp.delete();
        }
    }

    private static void copy(File from, File to) throws Exception {
        FileInputStream fi = new FileInputStream(from);
        FileOutputStream fo = new FileOutputStream(to);
        try {
            byte[] b = new byte[16384];
            int n;
            while ((n = fi.read(b)) > 0) fo.write(b, 0, n);
            fo.flush();
        } finally {
            fi.close();
            fo.close();
        }
    }

    private static boolean looksLikeZip(File f) {
        FileInputStream fi = null;
        try {
            fi = new FileInputStream(f);
            int a = fi.read();
            int b = fi.read();
            return a == 'P' && b == 'K';
        } catch (Exception e) {
            return false;
        } finally {
            if (fi != null) try { fi.close(); } catch (Exception ignore) {}
        }
    }

    // ------------------------------------------------------------ 校验

    /**
     * 校验下载的 APK：
     * 1) 包名必须是 com.zzl.newsradar；
     * 2) 版本号必须高于当前安装版本；
     * 3) 签名证书必须与当前应用完全一致（否则覆盖安装必失败）。
     */
    public static boolean verifyApk(Context c, File apk, boolean requireNewer) {
        if (apk == null || !apk.exists() || apk.length() < 1024) return false;
        try {
            int flags = Build.VERSION.SDK_INT >= 28
                    ? PackageManager.GET_SIGNING_CERTIFICATES
                    : PackageManager.GET_SIGNATURES;
            PackageManager pm = c.getPackageManager();
            PackageInfo mine = pm.getPackageInfo(c.getPackageName(), flags);
            PackageInfo arc = pm.getPackageArchiveInfo(apk.getAbsolutePath(), flags);
            if (arc == null || arc.applicationInfo == null) return false;
            if (!c.getPackageName().equals(arc.packageName)) return false;
            if (requireNewer && versionCode(arc) <= versionCode(mine)) return false;
            List<String> a = signerDigests(mine);
            List<String> b = signerDigests(arc);
            return !a.isEmpty() && a.equals(b);
        } catch (Exception e) {
            return false;
        }
    }

    @SuppressWarnings("deprecation")
    private static List<String> signerDigests(PackageInfo pi) {
        List<String> out = new ArrayList<>();
        try {
            Signature[] sigs = null;
            if (Build.VERSION.SDK_INT >= 28) {
                SigningInfo si = pi.signingInfo;
                if (si != null) {
                    sigs = si.hasMultipleSigners()
                            ? si.getApkContentsSigners()
                            : si.getSigningCertificateHistory();
                }
            } else {
                sigs = pi.signatures;
            }
            if (sigs == null) return out;
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            for (Signature s : sigs) {
                if (s == null) continue;
                out.add(hex(md.digest(s.toByteArray())));
            }
            java.util.Collections.sort(out);
        } catch (Exception ignore) {
        }
        return out;
    }

    private static String hex(byte[] b) {
        StringBuilder sb = new StringBuilder();
        for (byte x : b) sb.append(String.format(Locale.US, "%02x", x & 0xFF));
        return sb.toString();
    }

    // ------------------------------------------------------------ 安装

    public static boolean needsInstallPermission(Context c) {
        if (Build.VERSION.SDK_INT >= 26) {
            try {
                return !c.getPackageManager().canRequestPackageInstalls();
            } catch (Exception e) {
                return false;
            }
        }
        return false;
    }

    public static void openInstallSettings(Activity a) {
        try {
            if (Build.VERSION.SDK_INT >= 26) {
                Intent i = new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:" + a.getPackageName()));
                a.startActivity(i);
            } else {
                a.startActivity(new Intent(Settings.ACTION_SECURITY_SETTINGS));
            }
        } catch (Exception e) {
            Toast.makeText(a, "请到系统设置里允许本应用「安装未知应用」", Toast.LENGTH_LONG).show();
        }
    }

    /** 调起系统安装器；无「安装未知应用」权限时返回 false */
    public static boolean install(Context c, File apk) {
        if (apk == null || !apk.exists()) return false;
        if (needsInstallPermission(c)) return false;
        try {
            Uri uri = ApkProvider.uriFor(apk);
            Intent it = new Intent(Intent.ACTION_VIEW);
            it.setDataAndType(uri, "application/vnd.android.package-archive");
            it.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
            c.startActivity(it);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    /** 刚从「安装未知应用」授权页返回时调用：有待安装包且已授权就继续安装 */
    public static void resumePending(Activity act) {
        if (act == null || act.isFinishing()) return;
        String p = Prefs.pendingApk(act);
        if (p == null || p.isEmpty()) return;
        File f = new File(p);
        if (!f.exists()) {
            Prefs.setPendingApk(act, "");
            return;
        }
        if (needsInstallPermission(act)) return;
        Prefs.setPendingApk(act, "");
        if (install(act, f)) {
            Toast.makeText(act, "已授权，开始安装新版本", Toast.LENGTH_SHORT).show();
        } else {
            Toast.makeText(act, "下载的安装包已丢失或无法唤起安装器，请重新检查更新", Toast.LENGTH_LONG).show();
        }
    }

    public static void openUrl(Context c, String url) {
        if (url == null || url.isEmpty()) return;
        try {
            Intent it = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
            it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            c.startActivity(it);
        } catch (Exception e) {
            Toast.makeText(c, "没有可用的浏览器", Toast.LENGTH_SHORT).show();
        }
    }

    // ------------------------------------------------------------ 弹窗

    /** 更新弹窗：显示版本差异与说明，点「立即更新」下载并校验，再点「立即安装」进系统安装器 */
    public static void showUpdateDialog(final Activity act, final Release rel) {
        if (act == null || act.isFinishing() || rel == null || !rel.ok) return;
        final Handler h = new Handler(Looper.getMainLooper());
        final int pad = Ui.dp(act, 20);

        LinearLayout box = new LinearLayout(act);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(pad, Ui.dp(act, 6), pad, 0);

        String head = "当前 v" + currentVersion(act) + " → 最新 " + rel.tag
                + (rel.size > 0 ? " · " + human(rel.size) : "");
        box.addView(Ui.tv(act, head, 13f, Ui.TEXT, true));

        String note = rel.notes == null ? "" : rel.notes.trim();
        if (note.length() > 400) note = note.substring(0, 400) + "…";
        if (!note.isEmpty()) {
            TextView body = Ui.tv(act, note, 12f, Ui.BODY, false);
            body.setLineSpacing(Ui.dp(act, 3), 1f);
            body.setPadding(0, Ui.dp(act, 8), 0, 0);
            box.addView(body);
        }

        TextView tip = Ui.tv(act, "下载完成后先校验包名、签名、版本号（签名与当前应用一致才会放行），"
                + "再交给系统安装器覆盖安装；设置和复盘记录保留，最后在系统弹窗点「安装」。",
                11f, Ui.DIM, false);
        tip.setPadding(0, Ui.dp(act, 10), 0, 0);
        box.addView(tip);

        final ProgressBar bar = new ProgressBar(act, null, android.R.attr.progressBarStyleHorizontal);
        bar.setMax(100);
        bar.setProgress(0);
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(act, 8));
        blp.topMargin = Ui.dp(act, 12);
        bar.setLayoutParams(blp);
        bar.setVisibility(View.GONE);
        box.addView(bar);

        final TextView state = Ui.tv(act, "点「立即更新」开始下载。", 11.5f, Ui.ACCENT, false);
        state.setPadding(0, Ui.dp(act, 8), 0, Ui.dp(act, 4));
        box.addView(state);

        final AlertDialog dlg = new AlertDialog.Builder(act)
                .setTitle("发现新版本 " + rel.tag)
                .setView(box)
                .setPositiveButton("立即更新", null)
                .setNegativeButton("稍后", null)
                .setNeutralButton("打开 Release 页", null)
                .create();
        dlg.show();
        if (dlg.getButton(AlertDialog.BUTTON_NEUTRAL) != null) {
            dlg.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    openUrl(act, rel.pageUrl);
                }
            });
        }

        final TextView pos = dlg.getButton(AlertDialog.BUTTON_POSITIVE);
        final boolean[] busy = {false};
        final File[] apkFile = {null};

        if (pos == null) return;
        pos.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (apkFile[0] != null && apkFile[0].exists()) {
                    // 已下载并校验：进入安装
                    if (needsInstallPermission(act)) {
                        Prefs.setPendingApk(act, apkFile[0].getAbsolutePath());
                        dlg.dismiss();
                        Toast.makeText(act, "下载并校验完成。请在随后页面打开「允许安装未知应用」，返回本应用后会自动继续安装。",
                                Toast.LENGTH_LONG).show();
                        openInstallSettings(act);
                        return;
                    }
                    if (install(act, apkFile[0])) {
                        Prefs.setPendingApk(act, "");
                        dlg.dismiss();
                    } else {
                        state.setText("无法唤起系统安装器，请点「稍后」后重新检查更新。");
                        state.setTextColor(Ui.WARN);
                    }
                    return;
                }
                if (busy[0]) return;
                busy[0] = true;
                pos.setEnabled(false);
                pos.setText("下载中…");
                bar.setVisibility(View.VISIBLE);
                bar.setProgress(0);
                state.setTextColor(Ui.ACCENT);
                state.setText("正在连接 GitHub…");
                downloadApk(act.getApplicationContext(), rel, new Cb() {
                    @Override
                    public void onProgress(int percent, String text) {
                        if (percent >= 0) bar.setProgress(percent);
                        state.setText(text);
                    }

                    @Override
                    public void onDone(boolean ok, File file, String msg) {
                        busy[0] = false;
                        pos.setEnabled(true);
                        if (ok && file != null) {
                            apkFile[0] = file;
                            bar.setProgress(100);
                            pos.setText("立即安装");
                            state.setTextColor(Ui.GOOD);
                            state.setText("已下载并通过校验（" + human(file.length()) + "），点「立即安装」交给系统安装器。");
                        } else {
                            bar.setVisibility(View.GONE);
                            pos.setText("重试");
                            state.setTextColor(Ui.WARN);
                            state.setText("下载失败：" + msg + "。可点「重试」，或点「打开 Release 页」用浏览器手动下载。");
                        }
                    }
                });
            }
        });
    }

    // ------------------------------------------------------------ 文案

    static String human(long bytes) {
        if (bytes <= 0) return "0 B";
        if (bytes < 1024) return bytes + " B";
        if (bytes < 1024 * 1024) return String.format(Locale.US, "%.1f KB", bytes / 1024.0);
        return String.format(Locale.US, "%.2f MB", bytes / 1048576.0);
    }

    private static String readText(InputStream in) throws Exception {
        try {
            java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
            byte[] b = new byte[8192];
            int n;
            while ((n = in.read(b)) > 0) bo.write(b, 0, n);
            return new String(bo.toByteArray(), "UTF-8");
        } finally {
            in.close();
        }
    }
}
