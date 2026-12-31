package com.zzl.newsradar;

import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 备用行情源（新浪）只有价量、没有资金与量比/60日字段。
 * 这里用两个真实接口给「成交额靠前」的候选补齐：
 *  1) 新浪个股资金流 MoneyFlow.ssi_ssfx_flzjtj → 主力净流入 / 超大单净额
 *  2) 真实日 K（新浪/腾讯/东财多源回退）→ 60日/年初至今、量比、周K/月K 趋势
 * 结果按代码缓存 5 分钟，避免 60 秒自动刷新时反复打接口。
 */
public final class MarketLab {

    public interface Progress {
        void onProgress(int done, int total);
    }

    private static final long TTL = 5 * 60 * 1000L;
    private static final String FUND_URL =
            "https://vip.stock.finance.sina.com.cn/quotes_service/api/json_v2.php/"
                    + "MoneyFlow.ssi_ssfx_flzjtj?daima=";

    private static final class Fund {
        double mainNet, superNet, superRatio;
        long ts;
    }

    private static final class KInfo {
        double chg60, chgYtd, volRatio, wChg, mChg, mDrawdown, kMa20, kMa60, kVol5;
        // 最新一根日K 的当日形态，供「尾盘确定性」策略与执行方案使用
        double kOpen, kClose, kHigh, kLow, kBody, kUpper, kMa5, kMa10, kDayVR;
        int wUpWeeks, mUpMonths;
        // 逐股真实波动（供买卖点计算）：近14日真实波幅 ATR、近20日高低/振幅
        double kAtr14, kLow20, kHigh20, kRange20, kAmp20;
        // 波段（鱼身）识别：全部由同一批真实日K 序列算出，不额外联网
        int wvPhase, wvDays, wvWeeks;
        double wvScore, wvRun, wvPos, wvSlope, wvAbove, wvPull, wvVolMatch, wvDev, wvAccel;
        String wvLine = "";
        // v3.1 早期启动（更早发现鱼身）+ 四组阶段归属
        int wvStage, wvEarlyDays, wvLead;
        double wvEarly, wvGain5;
        String wvEarlyLine = "";
        long ts;
    }

    private static final Map<String, Fund> FUND = new ConcurrentHashMap<>();
    private static final Map<String, KInfo> KINFO = new ConcurrentHashMap<>();

    public static volatile int lastFundOk = 0, lastFundFail = 0;
    public static volatile int lastKOk = 0, lastKFail = 0;

    private MarketLab() {
    }

    /** 给成交额靠前的候选补字段；只补真实取到的，取不到保持 0 且不打 full 标记 */
    public static void enrich(List<Stock> all, int fundMax, int kMax, Progress cb) {
        lastFundOk = lastFundFail = lastKOk = lastKFail = 0;
        if (all == null || all.isEmpty()) return;
        List<Stock> byAmount = new ArrayList<>();
        for (Stock s : all) if (s.amount >= 3e7 && s.price > 0) byAmount.add(s);
        Collections.sort(byAmount, new Comparator<Stock>() {
            @Override
            public int compare(Stock a, Stock b) {
                return Double.compare(b.amount, a.amount);
            }
        });
        final List<Stock> fundList = new ArrayList<>();
        for (Stock s : byAmount) {
            if (fundList.size() < fundMax) fundList.add(s);
            else break;
        }
        // 日K 补齐名单：一半按成交额（保证大盘股/活跃股覆盖），另一半按细分赛道轮转配额，
        // 让 87 个赛道尽量都有真实日K，板块级「持续波段」统计才有意义。
        final List<Stock> kList = new ArrayList<>();
        final Set<String> kSeen = new HashSet<>();
        int core = (int) (kMax * 0.6);
        for (Stock s : byAmount) {
            if (kList.size() >= core) break;
            if (kSeen.add(s.code)) kList.add(s);
        }
        Map<String, List<Stock>> byTrack = new LinkedHashMap<>();
        for (Stock s : byAmount) {
            String t = Sector.sectorOf(s);
            if (t.isEmpty()) continue;
            byTrack.computeIfAbsent(t, x -> new ArrayList<>()).add(s);  // 已按成交额降序
        }
        for (int round = 0; round < 4 && kList.size() < kMax; round++) {
            for (List<Stock> l : byTrack.values()) {
                if (kList.size() >= kMax) break;
                if (round >= l.size()) continue;
                Stock s = l.get(round);
                if (kSeen.add(s.code)) kList.add(s);
            }
        }

        long now = System.currentTimeMillis();
        final List<String> fundTodo = new ArrayList<>();
        for (Stock s : fundList) {
            Fund f = FUND.get(s.code);
            if (f == null || now - f.ts > TTL) fundTodo.add(s.code);
        }
        final Map<String, Stock> kTodo = new LinkedHashMap<>();
        for (Stock s : kList) {
            KInfo k = KINFO.get(s.code);
            if (k == null || now - k.ts > TTL) kTodo.put(s.code, s);
        }
        final int total = fundTodo.size() + kTodo.size();
        if (total == 0) {
            apply(all);
            countApplied(all);
            return;
        }
        final CountDownLatch latch = new CountDownLatch(total);
        final AtomicInteger done = new AtomicInteger(0);
        ExecutorService es = Executors.newFixedThreadPool(8);
        for (final String code : fundTodo) {
            es.execute(new Runnable() {
                @Override
                public void run() {
                    try {
                        Fund f = fetchFund(code);
                        if (f != null) {
                            f.ts = System.currentTimeMillis();
                            FUND.put(code, f);
                            lastFundOk++;
                        } else lastFundFail++;
                    } finally {
                        int d = done.incrementAndGet();
                        if (cb != null) cb.onProgress(d, total);
                        latch.countDown();
                    }
                }
            });
        }
        for (final Map.Entry<String, Stock> e : kTodo.entrySet()) {
            es.execute(new Runnable() {
                @Override
                public void run() {
                    try {
                        KInfo k = fetchK(e.getValue());
                        if (k != null) {
                            k.ts = System.currentTimeMillis();
                            KINFO.put(e.getKey(), k);
                            lastKOk++;
                        } else lastKFail++;
                    } finally {
                        int d = done.incrementAndGet();
                        if (cb != null) cb.onProgress(d, total);
                        latch.countDown();
                    }
                }
            });
        }
        try {
            latch.await(50, TimeUnit.SECONDS);
        } catch (InterruptedException ignore) {
        }
        es.shutdownNow();
        apply(all);
        countApplied(all);
    }

    /** 缓存命中时也让状态行显示实际生效的补齐数量 */
    private static void countApplied(List<Stock> all) {
        int f = 0, k = 0;
        for (Stock s : all) {
            if (s.fundOk) f++;
            if (s.kOk) k++;
        }
        lastFundOk = f;
        lastKOk = k;
    }

    private static void apply(List<Stock> all) {
        for (Stock s : all) {
            Fund f = FUND.get(s.code);
            if (f != null) {
                s.mainNet = f.mainNet;
                s.superNet = f.superNet;
                s.superRatio = f.superRatio;
                s.fundOk = true;
            }
            KInfo k = KINFO.get(s.code);
            if (k != null) {
                s.chg60 = k.chg60;
                s.chgYtd = k.chgYtd;
                if (!s.full) s.volRatio = k.volRatio;
                s.wChg = k.wChg;
                s.mChg = k.mChg;
                s.wUpWeeks = k.wUpWeeks;
                s.mUpMonths = k.mUpMonths;
                s.mDrawdown = k.mDrawdown;
                s.kMa20 = k.kMa20;
                s.kMa60 = k.kMa60;
                s.kVol5 = k.kVol5;
                s.kOpen = k.kOpen;
                s.kClose = k.kClose;
                s.kHigh = k.kHigh;
                s.kLow = k.kLow;
                s.kBody = k.kBody;
                s.kUpper = k.kUpper;
                s.kMa5 = k.kMa5;
                s.kMa10 = k.kMa10;
                s.kDayVR = k.kDayVR;
                s.kAtr14 = k.kAtr14;
                s.kLow20 = k.kLow20;
                s.kHigh20 = k.kHigh20;
                s.kRange20 = k.kRange20;
                s.kAmp20 = k.kAmp20;
                s.wvPhase = k.wvPhase;
                s.wvScore = k.wvScore;
                s.wvRun = k.wvRun;
                s.wvPos = k.wvPos;
                s.wvSlope = k.wvSlope;
                s.wvAbove = k.wvAbove;
                s.wvPull = k.wvPull;
                s.wvVolMatch = k.wvVolMatch;
                s.wvDev = k.wvDev;
                s.wvAccel = k.wvAccel;
                s.wvDays = k.wvDays;
                s.wvWeeks = k.wvWeeks;
                s.wvLine = k.wvLine;
                s.wvStage = k.wvStage;
                s.wvEarly = k.wvEarly;
                s.wvGain5 = k.wvGain5;
                s.wvEarlyDays = k.wvEarlyDays;
                s.wvLead = k.wvLead;
                s.wvEarlyLine = k.wvEarlyLine;
                s.kOk = true;
                s.longLine = "周K 近4周 " + signed(k.wChg) + "% · 连阳 " + k.wUpWeeks + " 周"
                        + " ｜ 月K 近3月 " + signed(k.mChg) + "% · 连阳 " + k.mUpMonths + " 月"
                        + " · 距年内高点 " + signed(k.mDrawdown) + "%"
                        + " ｜ 日线 MA20/MA60 " + (k.kMa60 > 0
                        ? (k.kMa20 > k.kMa60 ? "多头" : "空头") : "-");
            }
        }
    }

    /** 新浪个股资金流：netamount 主力净额，r0_in-r0_out 超大单净额 */
    private static Fund fetchFund(String code) {
        String sym = sym(code);
        if (sym.isEmpty()) return null;
        String body = Util.httpGet(FUND_URL + sym);
        if (body == null || !body.trim().startsWith("{")) return null;
        try {
            JSONObject o = new JSONObject(body);
            double net = o.optDouble("netamount", 0);
            double r0in = o.optDouble("r0_in", 0);
            double r0out = o.optDouble("r0_out", 0);
            if (net == 0 && r0in == 0) return null;
            Fund f = new Fund();
            f.mainNet = net;
            f.superNet = r0in - r0out;
            double r0r = o.optDouble("r0_ratio", 0);
            f.superRatio = r0r != 0 ? r0r * 100 : 0;
            return f;
        } catch (Exception ignore) {
            return null;
        }
    }

    private static KInfo fetchK(Stock s) {
        List<KBar> b = StockApi.kline(s.secid(), 250);
        if (b == null || b.size() < 40) return null;
        KInfo k = new KInfo();
        int n = b.size();
        double last = b.get(n - 1).close;
        if (last <= 0) return null;
        if (n > 60) k.chg60 = (last / b.get(n - 61).close - 1) * 100;
        String year = b.get(n - 1).date.substring(0, 4);
        for (int i = n - 1; i >= 0; i--) {
            if (!b.get(i).date.startsWith(year)) {
                if (i + 1 < n && b.get(i + 1).close > 0) k.chgYtd = (last / b.get(i + 1).close - 1) * 100;
                break;
            }
        }
        double sum5 = 0, sum20 = 0, prev5 = 0;
        for (int i = Math.max(0, n - 5); i < n; i++) sum5 += b.get(i).volume;
        for (int i = Math.max(0, n - 20); i < n; i++) sum20 += b.get(i).volume;
        for (int i = Math.max(0, n - 6); i < n - 1; i++) prev5 += b.get(i).volume;
        int c5 = Math.min(5, n), c20 = Math.min(20, n);
        k.kVol5 = sum20 > 0 ? (sum5 / c5) / (sum20 / c20) : 1;
        k.volRatio = prev5 > 0 ? b.get(n - 1).volume / (prev5 / Math.max(1, Math.min(5, n - 1))) : 1;
        k.kMa20 = ma(b, n, 20);
        k.kMa60 = ma(b, n, 60);
        k.kMa5 = ma(b, n, 5);
        k.kMa10 = ma(b, n, 10);
        KBar kb = b.get(n - 1);
        k.kOpen = kb.open;
        k.kClose = kb.close;
        k.kHigh = kb.high;
        k.kLow = kb.low;
        k.kBody = kb.open > 0 ? (kb.close / kb.open - 1) * 100 : 0;
        k.kUpper = kb.high > kb.low ? (kb.high - kb.close) / (kb.high - kb.low) : 1;
        k.kDayVR = k.volRatio;

        List<KBar> weeks = aggregate(b, true);
        List<KBar> months = aggregate(b, false);
        int wn = weeks.size(), mn = months.size();
        if (wn >= 5) k.wChg = (weeks.get(wn - 1).close / weeks.get(wn - 5).close - 1) * 100;
        if (mn >= 4) k.mChg = (months.get(mn - 1).close / months.get(mn - 4).close - 1) * 100;
        for (int i = wn - 1; i >= 0 && weeks.get(i).close > weeks.get(i).open; i--) k.wUpWeeks++;
        for (int i = mn - 1; i >= 0 && months.get(i).close > months.get(i).open; i--) k.mUpMonths++;
        double hi = 0;
        for (int i = Math.max(0, mn - 12); i < mn; i++) hi = Math.max(hi, months.get(i).high);
        k.mDrawdown = hi > 0 ? (last / hi - 1) * 100 : 0;
        computeVol(k, b, n);
        computeWave(k, b, n);
        return k;
    }

    /**
     * 逐股真实波动：用 fetchK 已取到的 250 根日K 算 ATR14、近20日高低与平均振幅。
     * 单位统一为「占收盘价的百分比」，供 TradePlan 给每只票单独定买卖点，
     * 不再用全市场统一的固定百分比。不额外联网、不用未来数据。
     */
    private static void computeVol(KInfo k, List<KBar> b, int n) {
        int from = Math.max(1, n - 14);
        double sum = 0;
        int cnt = 0;
        for (int i = from; i < n; i++) {
            KBar cur = b.get(i), prev = b.get(i - 1);
            double tr = Math.max(cur.high - cur.low,
                    Math.max(Math.abs(cur.high - prev.close), Math.abs(cur.low - prev.close)));
            if (tr > 0 && cur.close > 0) {
                sum += tr / cur.close * 100;
                cnt++;
            }
        }
        k.kAtr14 = cnt > 0 ? sum / cnt : 0;
        double lo = Double.MAX_VALUE, hi = 0, amp = 0;
        int c = 0;
        for (int i = Math.max(0, n - 20); i < n; i++) {
            KBar x = b.get(i);
            if (x.low > 0) {
                lo = Math.min(lo, x.low);
                hi = Math.max(hi, x.high);
                amp += (x.high - x.low) / x.low * 100;
                c++;
            }
        }
        k.kLow20 = lo == Double.MAX_VALUE ? 0 : lo;
        k.kHigh20 = hi;
        k.kAmp20 = c > 0 ? amp / c : 0;
        k.kRange20 = (c > 0 && k.kLow20 > 0) ? (hi - lo) / k.kLow20 * 100 : 0;
    }

    /**
     * 波段（鱼身）识别：只用 fetchK 已取到的真实日K 序列，不额外联网、不用未来数据。
     * 鱼身 = 中期趋势已确立、台阶式上行、回调浅、量价配合、但还没加速赶顶。
     */
    private static void computeWave(KInfo k, List<KBar> b, int n) {
        int win = Math.min(60, n);
        int from = n - win;
        double lo = Double.MAX_VALUE, hi = 0;
        int loIdx = from;
        for (int i = from; i < n; i++) {
            if (b.get(i).close < lo) { lo = b.get(i).close; loIdx = i; }
            if (b.get(i).close > hi) hi = b.get(i).close;
        }
        double last = b.get(n - 1).close;
        if (lo <= 0 || hi <= lo || last <= 0) {
            k.wvLine = "日K 区间数据不足，波段未判定";
            return;
        }
        k.wvRun = (last / lo - 1) * 100;
        k.wvDays = n - 1 - loIdx;
        k.wvPos = (last - lo) / (hi - lo);
        double ma20now = ma(b, n, 20);
        double ma20prev = ma(b, n - 20, 20);
        k.wvSlope = ma20prev > 0 ? (ma20now / ma20prev - 1) * 100 : 0;
        int above = 0, tot = 0;
        double upVol = 0, dnVol = 0;
        int upN = 0, dnN = 0;
        for (int i = Math.max(20, n - 20); i < n; i++) {
            double m = ma(b, i + 1, 20);
            tot++;
            if (b.get(i).close > m) above++;
            if (i > 0 && b.get(i - 1).close > 0) {
                if (b.get(i).close >= b.get(i - 1).close) { upVol += b.get(i).volume; upN++; }
                else { dnVol += b.get(i).volume; dnN++; }
            }
        }
        k.wvAbove = tot > 0 ? (double) above / tot : 0;
        double upAvg = upN > 0 ? upVol / upN : 0;
        double dnAvg = dnN > 0 ? dnVol / dnN : 0;
        k.wvVolMatch = dnAvg > 0 ? upAvg / dnAvg : (upAvg > 0 ? 2 : 1);
        double peak = 0, pull = 0;
        for (int i = Math.max(0, n - 10); i < n; i++) {
            if (b.get(i).high > peak) peak = b.get(i).high;
            if (peak > 0) pull = Math.min(pull, (b.get(i).low / peak - 1) * 100);
        }
        k.wvPull = pull;
        k.wvDev = ma20now > 0 ? (last / ma20now - 1) * 100 : 0;
        k.wvAccel = n > 3 && b.get(n - 4).close > 0 ? (last / b.get(n - 4).close - 1) * 100 : 0;
        List<KBar> weeks = aggregate(b, true);
        for (int i = weeks.size() - 1; i >= Math.max(0, weeks.size() - 8); i--) {
            if (weeks.get(i).close > weeks.get(i).open) k.wvWeeks++;
            else break;
        }

        boolean trend = k.kMa20 > k.kMa60 && k.kMa60 > 0 && k.wvSlope > 1.0;
        boolean tail = k.wvDev > 16 || k.wvAccel > 20 || k.kVol5 > 3.0
                || (k.wvRun > 85 && k.wvDays < 20);
        boolean body = trend
                && k.wvRun >= 12 && k.wvRun <= 75
                && k.wvDays >= 8 && k.wvDays <= 60
                && k.wvAbove >= 0.55 && k.wvPull > -14
                && k.wvDev < 13 && k.wvAccel < 16 && k.kVol5 <= 2.6
                && k.wvPos >= 0.45;
        if (body) k.wvPhase = 2;
        else if (tail) k.wvPhase = 3;
        else if (trend && k.wvRun > 6) k.wvPhase = 1;
        else k.wvPhase = 0;

        double sc = 0;
        sc += clamp(k.wvSlope * 2.0, 0, 18);      // 均线斜率：趋势方向
        sc += k.wvAbove * 22;                      // 均线上方占比：台阶式上行的稳定度
        sc += clamp(14 + k.wvPull, 0, 14);         // 回调越浅越像鱼身
        sc += clamp(k.wvVolMatch * 6, 0, 12);      // 涨放量/跌缩量
        sc += Math.min(k.wvWeeks, 5) * 2.4;        // 周线连阳
        sc += clamp(k.wvRun / 3.0, 0, 14);         // 已走幅度
        sc -= Math.max(0, k.wvDev - 8) * 1.2;      // 乖离过大扣分
        sc -= Math.max(0, k.wvAccel - 12) * 0.8;   // 短期加速扣分
        sc += (1 - Math.min(1, Math.abs(k.wvPos - 0.7))) * 6;
        k.wvScore = clamp(sc, 0, 100);
        if (k.wvPhase == 3) k.wvScore = Math.min(k.wvScore, 45);  // 鱼尾不给高分

        // v3.1 早期启动：同一批真实日K 的领先信号 + 回溯最近 30 日算真实提前天数。
        // 原 wvPhase 判定阈值完全不动，避免影响既有「波段鱼身」策略与板块持续波段榜。
        WavePhase.Sig es = WavePhase.signals(b, n);
        if (es != null) {
            boolean earlyOk = es.early && es.earlyScore >= WavePhase.EARLY_MIN;
            k.wvStage = WavePhase.stage(k.wvPhase, earlyOk);
            k.wvEarly = es.earlyScore;
            k.wvGain5 = es.gain5;
            WavePhase.Lead ld = WavePhase.lead(b, n);
            k.wvEarlyDays = ld.earlyDays;
            k.wvLead = ld.leadDays;
            k.wvEarlyLine = WavePhase.earlyLine(es, ld, earlyOk);
        }

        String ph = WavePhase.NAMES[k.wvStage];
        k.wvLine = ph + " · 已走 " + k.wvDays + " 日 · 距阶段低点 " + signed(k.wvRun) + "%"
                + " · MA20斜率 " + signed(k.wvSlope) + "%"
                + " · 近20日在MA20上方 " + (int) (k.wvAbove * 100) + "%"
                + " · 10日最大回撤 " + signed(k.wvPull) + "%"
                + " · 量价配合 " + String.format(Locale.US, "%.2f", k.wvVolMatch)
                + " · 乖离 " + signed(k.wvDev) + "%"
                + " · 周连阳 " + k.wvWeeks + " 周"
                + " · 持续度 " + (int) k.wvScore + "/100";
        if (!k.wvEarlyLine.isEmpty()) k.wvLine += "\n【早期启动】" + k.wvEarlyLine;
    }

    private static double clamp(double v, double lo, double hi) {
        return v < lo ? lo : (v > hi ? hi : v);
    }

    private static double ma(List<KBar> b, int n, int len) {
        if (n < len) return 0;
        double s = 0;
        for (int i = n - len; i < n; i++) s += b.get(i).close;
        return s / len;
    }

    /** 日K → 周K / 月K（按自然周、自然月聚合，开=首日开，收=末日收） */
    private static List<KBar> aggregate(List<KBar> daily, boolean week) {
        List<KBar> out = new ArrayList<>();
        String curKey = "";
        KBar cur = null;
        SimpleDateFormat f = new SimpleDateFormat("yyyy-MM-dd", Locale.CHINA);
        Calendar cal = Calendar.getInstance(Locale.CHINA);
        cal.setFirstDayOfWeek(Calendar.MONDAY);
        for (KBar d : daily) {
            String key;
            if (!week) key = d.date.length() >= 7 ? d.date.substring(0, 7) : d.date;
            else {
                try {
                    Date dt = f.parse(d.date);
                    cal.setTime(dt);
                    key = cal.get(Calendar.YEAR) + "-" + cal.get(Calendar.WEEK_OF_YEAR);
                } catch (Exception e) {
                    key = d.date.length() >= 7 ? d.date.substring(0, 7) : d.date;
                }
            }
            if (!key.equals(curKey)) {
                if (cur != null) out.add(cur);
                cur = new KBar();
                cur.date = d.date;
                cur.open = d.open;
                cur.close = d.close;
                cur.high = d.high;
                cur.low = d.low;
                cur.volume = d.volume;
                curKey = key;
            } else {
                cur.close = d.close;
                cur.high = Math.max(cur.high, d.high);
                cur.low = Math.min(cur.low, d.low);
                cur.volume += d.volume;
            }
        }
        if (cur != null) out.add(cur);
        return out;
    }

    private static String sym(String code) {
        if (code == null || code.length() != 6) return "";
        if (code.startsWith("6")) return "sh" + code;
        if (code.startsWith("8") || code.startsWith("4") || code.startsWith("92")) return "bj" + code;
        return "sz" + code;
    }

    private static String signed(double v) {
        return String.format(Locale.US, "%+.1f", v);
    }
}
