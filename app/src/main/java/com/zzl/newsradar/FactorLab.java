package com.zzl.newsradar;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.nio.charset.Charset;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * 因子量化检验：新闻事件 / 细分赛道 / 生肖年这类主题，不能凭感觉硬凑进选股。
 * 用真实日 K 做事件研究，统计"信号出现后 5/10 日"的胜率与平均收益，
 * 只有样本量、胜率、平均收益同时达标，才允许该因子影响选股打分与排序。
 * 检验结果按自然日缓存，避免每次进页面都拉几十只股票的日 K。
 */
public final class FactorLab {

    private static final String FILE = "factor_stats.json";
    private static final int MAX_KLINE = 320;
    private static final int MAX_CODES_PER_FACTOR = 6;

    public static final class Factor {
        public String name = "";
        public String kind = "";       // sector / lore
        public int samples = 0;
        public double win5 = 0;        // 0~1
        public double avg5 = 0;        // 小数收益，0.01 = 1%
        public double avg10 = 0;
        public boolean passed = false;
        public double weight = 0;      // 允许的最大加/减分
        public String note = "";

        public String line() {
            return name + "：" + (passed ? "通过" : "未通过") + " · 5日胜率 "
                    + String.format(Locale.US, "%.0f%%", win5 * 100)
                    + "（" + samples + "次）· 5日 " + pct(avg5)
                    + " · 10日 " + pct(avg10);
        }
    }

    public static final class Report {
        public String day = "";
        public final List<Factor> factors = new ArrayList<>();

        public Factor get(String name) {
            for (Factor f : factors) if (f.name.equals(name)) return f;
            return null;
        }

        public int passedCount() {
            int n = 0;
            for (Factor f : factors) if (f.passed) n++;
            return n;
        }

        public String text() {
            if (factors.isEmpty()) return "还没检验过因子。点「检验因子」用真实日 K 跑一遍。";
            StringBuilder sb = new StringBuilder();
            sb.append("检验日 ").append(day).append(" · 通过 ").append(passedCount())
                    .append("/").append(factors.size()).append(" 个\n");
            sb.append("口径：赛道/主题篮子取代表股，信号日之后持有 5 日；"
                    + "样本≥20、5日胜率≥52%、平均收益>0.4% 才准入选股打分。\n\n");
            for (Factor f : factors) {
                sb.append("· ").append(f.line()).append("\n");
                if (!f.note.isEmpty()) sb.append("   ").append(f.note).append("\n");
            }
            sb.append("\n没通过或没检验的主题只作展示，不会给个股加分——不硬凑。");
            return sb.toString();
        }
    }

    private FactorLab() {
    }

    private static String today() {
        return new SimpleDateFormat("yyyyMMdd", Locale.CHINA).format(new Date());
    }

    public static Report load(Context ctx) {
        Report rep = new Report();
        File f = new File(ctx.getFilesDir(), FILE);
        if (!f.exists()) return rep;
        try {
            byte[] buf = readFile(f);
            JSONObject root = new JSONObject(new String(buf, Charset.forName("UTF-8")));
            rep.day = root.optString("d", "");
            JSONArray arr = root.optJSONArray("f");
            if (arr == null) return rep;
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                Factor x = new Factor();
                x.name = o.optString("n", "");
                x.kind = o.optString("k", "sector");
                x.samples = o.optInt("s", 0);
                x.win5 = o.optDouble("w", 0);
                x.avg5 = o.optDouble("a", 0);
                x.avg10 = o.optDouble("b", 0);
                x.passed = o.optBoolean("p", false);
                x.weight = o.optDouble("g", 0);
                x.note = o.optString("m", "");
                if (!x.name.isEmpty()) rep.factors.add(x);
            }
        } catch (Exception ignore) {
        }
        return rep;
    }

    private static void save(Context ctx, Report rep) {
        try {
            JSONObject root = new JSONObject();
            root.put("d", rep.day);
            JSONArray arr = new JSONArray();
            for (Factor f : rep.factors) {
                JSONObject o = new JSONObject();
                o.put("n", f.name);
                o.put("k", f.kind);
                o.put("s", f.samples);
                o.put("w", f.win5);
                o.put("a", f.avg5);
                o.put("b", f.avg10);
                o.put("p", f.passed);
                o.put("g", f.weight);
                o.put("m", f.note);
                arr.put(o);
            }
            root.put("f", arr);
            Util.atomicWrite(new File(ctx.getFilesDir(), FILE),
                    root.toString().getBytes(Charset.forName("UTF-8")));
        } catch (Exception ignore) {
        }
    }

    /** 候选因子：有消息面信号的赛道 + 固定核心赛道 + 事件/玄学主题 */
    public static List<String> candidates(NewsSignal.Signal sig) {
        Set<String> names = new java.util.LinkedHashSet<>();
        if (sig != null) {
            for (NewsSignal.TrackSignal t : sig.tracks) {
                if (Math.abs(t.value) >= 0.2) names.add(t.name);
                if (names.size() >= 6) break;
            }
        }
        String[] core = {"半导体设备", "AI算力与服务器", "券商", "锂电池", "光模块与CPO", "白酒"};
        for (String c : core) {
            if (names.size() >= 8) break;
            names.add(c);
        }
        for (String l : Sector.loreTracks()) names.add(l);
        return new ArrayList<>(names);
    }

    /** 跑一次量化检验（耗时操作，必须在后台线程调用） */
    public static Report verify(Context ctx, List<Stock> all, NewsSignal.Signal sig,
                                FactorLab.Progress cb) {
        Report rep = new Report();
        rep.day = today();
        List<String> names = candidates(sig);
        // 先把所有需要的代码 → secid 建立好，保证同一只票只拉一次日 K
        java.util.Map<String, String> secidOf = new java.util.HashMap<>();
        for (Stock s : all) secidOf.put(s.code, s.secid());
        List<String> jobs = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        java.util.Map<String, List<String>> factorCodes = new java.util.HashMap<>();
        for (String name : names) {
            List<String> codes = new ArrayList<>();
            for (String c : Sector.codesOf(name)) {
                if (codes.size() >= MAX_CODES_PER_FACTOR) break;
                codes.add(c);
                String secid = secidOf.containsKey(c) ? secidOf.get(c) : guessSecid(c);
                if (!secid.isEmpty() && seen.add(secid)) jobs.add(secid);
            }
            factorCodes.put(name, codes);
        }

        final java.util.Map<String, List<KBar>> bars = new java.util.HashMap<>();
        ExecutorService pool = Executors.newFixedThreadPool(4);
        final CountDownLatch latch = new CountDownLatch(jobs.size());
        final int[] done = {0};
        for (final String secid : jobs) {
            pool.execute(new Runnable() {
                @Override
                public void run() {
                    try {
                        List<KBar> b = StockApi.kline(secid, MAX_KLINE, 1);
                        if (b != null && !b.isEmpty()) {
                            synchronized (bars) {
                                bars.put(secid, b);
                            }
                        }
                    } catch (Exception ignore) {
                    } finally {
                        synchronized (done) {
                            done[0]++;
                        }
                        if (cb != null) cb.onProgress(done[0], jobs.size());
                        latch.countDown();
                    }
                }
            });
        }
        try {
            latch.await(60, TimeUnit.SECONDS);
        } catch (InterruptedException ignore) {
        }
        pool.shutdownNow();

        for (String name : names) {
            Factor f = new Factor();
            f.name = name;
            f.kind = Sector.isLore(name) ? "lore" : "sector";
            int n = 0, win = 0;
            double sum5 = 0, sum10 = 0;
            for (String c : factorCodes.get(name)) {
                String secid = secidOf.containsKey(c) ? secidOf.get(c) : guessSecid(c);
                List<KBar> b = bars.get(secid);
                if (b == null || b.size() < 30) continue;
                List<Integer> days = f.kind.equals("lore")
                        ? calendarSignals(b, name) : momentumSignals(b);
                for (int i : days) {
                    if (i + 5 >= b.size()) continue;
                    double r5 = b.get(i + 5).close / b.get(i).close - 1;
                    double r10 = i + 10 < b.size() ? b.get(i + 10).close / b.get(i).close - 1 : r5;
                    n++;
                    if (r5 > 0) win++;
                    sum5 += r5;
                    sum10 += r10;
                }
            }
            f.samples = n;
            f.win5 = n > 0 ? (double) win / n : 0;
            f.avg5 = n > 0 ? sum5 / n : 0;
            f.avg10 = n > 0 ? sum10 / n : 0;
            boolean enough = f.kind.equals("lore") ? n >= 12 : n >= 20;
            double minWin = f.kind.equals("lore") ? 0.55 : 0.52;
            double minRet = f.kind.equals("lore") ? 0.006 : 0.004;
            f.passed = enough && f.win5 >= minWin && f.avg5 > minRet;
            double cap = f.kind.equals("lore") ? 6 : 10;
            f.weight = f.passed ? clamp(f.avg5 * 300, 1.5, cap) : 0;
            f.note = !enough ? "样本仅 " + n + " 次，证据不足，不参与选股"
                    : (f.passed ? "量化达标，最多允许 ±" + String.format(Locale.US, "%.1f", f.weight) + " 分"
                    : "历史不赚钱（5日 " + pct(f.avg5) + "），本次不给权重");
            if (f.kind.equals("lore")) f.note += "（日历/玄学主题，样本天然有限，从严）";
            rep.factors.add(f);
        }
        save(ctx, rep);
        return rep;
    }

    public interface Progress {
        void onProgress(int done, int total);
    }

    /** 赛道因子：放量上涨日近似"消息/资金共振"，间隔 10 日避免样本重叠 */
    private static List<Integer> momentumSignals(List<KBar> b) {
        List<Integer> out = new ArrayList<>();
        int last = -100;
        for (int i = 6; i + 5 < b.size(); i++) {
            double prev = b.get(i - 1).close;
            if (prev <= 0) continue;
            double chg = b.get(i).close / prev - 1;
            double avgVol = 0;
            for (int k = i - 5; k < i; k++) avgVol += b.get(k).volume;
            avgVol /= 5;
            if (avgVol > 0 && chg >= 0.03 && b.get(i).volume >= 1.5 * avgVol && i - last >= 10) {
                out.add(i);
                last = i;
            }
        }
        return out;
    }

    /** 日历/玄学因子：每年固定窗口内第一个交易日，近 320 根日 K 约覆盖 3~4 年 */
    private static List<Integer> calendarSignals(List<KBar> b, String name) {
        List<Integer> out = new ArrayList<>();
        Set<String> usedYears = new HashSet<>();
        for (int i = 0; i + 5 < b.size(); i++) {
            String d = b.get(i).date;
            if (d.length() < 10) continue;
            String year = d.substring(0, 4);
            if (usedYears.contains(year)) continue;
            int month, day;
            try {
                month = Integer.parseInt(d.substring(5, 7));
                day = Integer.parseInt(d.substring(8, 10));
            } catch (Exception e) {
                continue;
            }
            boolean hit;
            if ("生肖马年概念".equals(name)) {
                hit = month == 1;                       // 生肖年切换窗口
            } else {
                hit = (month == 1 && day >= 10) || month == 2;  // 春节消费窗口近似
            }
            if (hit) {
                usedYears.add(year);
                out.add(i);
            }
        }
        return out;
    }

    /** 当前是否处于日历/玄学主题的活跃窗口（仅影响展示，不绕过量化检验） */
    public static boolean activeNow(String name) {
        if ("生肖马年概念".equals(name)) {
            Calendar c = Calendar.getInstance();
            return (c.get(Calendar.YEAR) - 4) % 12 == 6;   // 6 = 马年（公历年近似）
        }
        if ("春节消费".equals(name)) {
            Calendar c = Calendar.getInstance();
            int m = c.get(Calendar.MONTH) + 1, d = c.get(Calendar.DAY_OF_MONTH);
            return (m == 1 && d >= 10) || m == 2;
        }
        return false;
    }

    private static String guessSecid(String code) {
        if (code == null || code.length() < 6) return "";
        return (code.startsWith("6") ? "1." : "0.") + code;
    }

    private static String pct(double v) {
        return String.format(Locale.US, "%+.2f%%", v * 100);
    }

    private static double clamp(double v, double lo, double hi) {
        return v < lo ? lo : (v > hi ? hi : v);
    }

    private static byte[] readFile(File f) throws Exception {
        java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
        try (java.io.FileInputStream in = new java.io.FileInputStream(f)) {
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
        }
        return bos.toByteArray();
    }
}
