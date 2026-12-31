package com.zzl.newsradar;

import java.util.List;
import java.util.Locale;

/**
 * 波段阶段识别：更早发现「鱼身」启动，并把鱼头 / 鱼身 / 鱼尾分成独立分类。
 *
 * 全部只用真实日K 序列：signals(b, end) 只读取 b 的前 end 根（索引 0..end-1），
 * 因此可以在历史上逐日回溯、也能给回测用，绝不会读到未来数据。
 *
 * 与旧版 computeWave 的差别：旧鱼身判定要求 MA20 斜率 >1%、距低点涨 ≥12%、
 * 已走 ≥8 日，属于「趋势已确立」的右侧确认，必然滞后。这里另做一套领先信号
 * （短期均线金叉 / 20 日新高突破 / MA20 刚抬头 / 站稳 MA20 / 温和放量），
 * 在鱼身正式确认之前就报「早鱼身·启动」，并用 lead() 回溯算出真实提前天数。
 */
public final class WavePhase {

    public static final int ST_NONE = 0;
    public static final int ST_EARLY = 1;   // 早鱼身·启动（领先信号已出现，鱼身尚未确认）
    public static final int ST_HEAD = 2;    // 鱼头·刚启动（趋势刚起来，未触发领先信号）
    public static final int ST_BODY = 3;    // 鱼身·主升段（旧版确认口径）
    public static final int ST_TAIL = 4;    // 鱼尾·赶顶/衰竭

    public static final String[] NAMES = {
            "无明显波段", "早鱼身·启动", "鱼头·刚启动", "鱼身·主升段", "鱼尾·赶顶"};

    /** 领先信号分门槛：≥ 此值才纳入「早鱼身」分类与第 11 策略 */
    public static final int EARLY_MIN = 55;

    public static final class Sig {
        public double ma5, ma10, ma20, ma60, slope, slope5;
        public double run, pos, above, pull, volMatch, dev, accel, vol5, chg, gain5;
        public int days, aboveStreak, breakoutAge;
        public boolean cross, breakout, ma20Turn, volMild, aboveMa20;
        public double earlyScore;
        public boolean early, body, tail, trend;
    }

    /** 回溯结果：早期信号首次出现 → 旧口径鱼身首次确认，真实提前天数 */
    public static final class Lead {
        public int earlyIdx = -1, bodyIdx = -1;
        public int earlyDays = 0;    // 早期信号出现至今的交易日数
        public int leadDays = -1;    // 提前天数（确认日-早期日）；-1 = 尚未确认
        public boolean confirmed = false;

        public String brief() {
            if (leadDays >= 0) return "历史上该信号比鱼身确认提前 " + leadDays + " 个交易日";
            if (earlyDays > 0) return "启动第 " + earlyDays + " 日，鱼身尚未确认";
            return "暂无可回溯的启动信号";
        }
    }

    private WavePhase() {
    }

    /** 前 end 根日K 的最后 len 根收盘均值（与 MarketLab.ma 同口径） */
    private static double ma(List<KBar> b, int end, int len) {
        if (b == null || end < len || b.size() < end) return 0;
        double s = 0;
        for (int i = end - len; i < end; i++) s += b.get(i).close;
        return s / len;
    }

    private static double avgVol(List<KBar> b, int from, int end) {
        if (from < 0) from = 0;
        double s = 0;
        int c = 0;
        for (int i = from; i < end; i++) { s += b.get(i).volume; c++; }
        return c > 0 ? s / c : 0;
    }

    private static double clamp(double v, double lo, double hi) {
        return v < lo ? lo : (v > hi ? hi : v);
    }

    /**
     * 用 b 的前 end 根日K（索引 0..end-1）算全套指标与领先信号。
     * 需要至少 61 根（60 日均线 + 20 日前 MA20 对照），不足返回 null。
     */
    public static Sig signals(List<KBar> b, int end) {
        if (b == null || end < 61 || b.size() < end) return null;
        int last = end - 1;
        double px = b.get(last).close;
        if (px <= 0) return null;
        Sig s = new Sig();
        s.ma5 = ma(b, end, 5);
        s.ma10 = ma(b, end, 10);
        s.ma20 = ma(b, end, 20);
        s.ma60 = ma(b, end, 60);
        double ma20prev = ma(b, end - 20, 20);
        double ma20p5 = ma(b, end - 5, 20);
        s.slope = ma20prev > 0 ? (s.ma20 / ma20prev - 1) * 100 : 0;
        s.slope5 = ma20p5 > 0 ? (s.ma20 / ma20p5 - 1) * 100 : 0;

        int from = end - 60;
        double lo = Double.MAX_VALUE, hi = 0;
        int loIdx = from;
        for (int i = from; i < end; i++) {
            if (b.get(i).close < lo) { lo = b.get(i).close; loIdx = i; }
            if (b.get(i).close > hi) hi = b.get(i).close;
        }
        if (lo <= 0 || hi <= lo) return null;
        s.run = (px / lo - 1) * 100;
        s.days = last - loIdx;
        s.pos = (px - lo) / (hi - lo);

        int above = 0, tot = 0;
        double upVol = 0, dnVol = 0;
        int upN = 0, dnN = 0;
        for (int i = Math.max(20, end - 20); i < end; i++) {
            double m = ma(b, i + 1, 20);
            tot++;
            if (b.get(i).close > m) above++;
            if (i > 0 && b.get(i - 1).close > 0) {
                if (b.get(i).close >= b.get(i - 1).close) { upVol += b.get(i).volume; upN++; }
                else { dnVol += b.get(i).volume; dnN++; }
            }
        }
        s.above = tot > 0 ? (double) above / tot : 0;
        double upAvg = upN > 0 ? upVol / upN : 0;
        double dnAvg = dnN > 0 ? dnVol / dnN : 0;
        s.volMatch = dnAvg > 0 ? upAvg / dnAvg : (upAvg > 0 ? 2 : 1);
        double peak = 0, pull = 0;
        for (int i = Math.max(0, end - 10); i < end; i++) {
            if (b.get(i).high > peak) peak = b.get(i).high;
            if (peak > 0) pull = Math.min(pull, (b.get(i).low / peak - 1) * 100);
        }
        s.pull = pull;
        s.dev = s.ma20 > 0 ? (px / s.ma20 - 1) * 100 : 0;
        s.accel = b.get(end - 4).close > 0 ? (px / b.get(end - 4).close - 1) * 100 : 0;
        s.chg = b.get(last - 1).close > 0 ? (px / b.get(last - 1).close - 1) * 100 : 0;
        s.gain5 = b.get(end - 6).close > 0 ? (px / b.get(end - 6).close - 1) * 100 : 0;
        double av5 = avgVol(b, end - 5, end), av20 = avgVol(b, end - 20, end);
        s.vol5 = av20 > 0 ? av5 / av20 : 1;

        // ---- 领先信号：都只用 end 及之前的日K ----
        // 近 6 日内出现过 MA5 上穿 MA10（不是只看当天，否则信号窗口太窄容易漏掉刚启动几天的票）
        s.cross = false;
        for (int t = end - 1; t >= Math.max(61, end - 6); t--) {
            double c5 = ma(b, t + 1, 5), c10 = ma(b, t + 1, 10);
            double p5 = ma(b, t, 5), p10 = ma(b, t, 10);
            if (p10 > 0 && p5 <= p10 && c5 > c10) { s.cross = true; break; }
        }
        s.aboveStreak = 0;
        for (int i = last; i >= Math.max(20, end - 12); i--) {
            double m = ma(b, i + 1, 20);
            if (m > 0 && b.get(i).close > m) s.aboveStreak++;
            else break;
        }
        s.aboveMa20 = s.ma20 > 0 && px > s.ma20;
        // MA20 刚抬头：近 5 日 MA20 上行即可，允许还没上穿 MA60（这正是「更早」的关键）
        s.ma20Turn = s.ma60 > 0 && s.slope5 > 0.02
                && (s.ma20 > s.ma60 * 0.99 || s.slope > 0.3);
        s.volMild = s.vol5 >= 0.9 && s.vol5 <= 2.6;
        // 近 5 日内是否首次收盘创 20 日新高（breakoutAge = 距今几个交易日）
        s.breakoutAge = 99;
        for (int t = end - 1; t >= Math.max(61, end - 5); t--) {
            double mx = 0;
            for (int k = t - 20; k < t; k++) mx = Math.max(mx, b.get(k).close);
            if (mx > 0 && b.get(t).close > mx) { s.breakoutAge = last - t; break; }
        }
        s.breakout = s.breakoutAge <= 3;

        s.trend = s.ma20 > s.ma60 && s.ma60 > 0 && s.slope > 1.0;
        s.tail = tail(s);
        s.body = body(s);
        s.early = early(s);
        s.earlyScore = earlyScore(s);
        return s;
    }

    /** 旧版鱼身确认口径，逐字对齐 MarketLab.computeWave，用于回溯提前量 */
    public static boolean body(Sig s) {
        return s.trend
                && s.run >= 12 && s.run <= 75
                && s.days >= 8 && s.days <= 60
                && s.above >= 0.55 && s.pull > -14
                && s.dev < 13 && s.accel < 16 && s.vol5 <= 2.6
                && s.pos >= 0.45;
    }

    public static boolean tail(Sig s) {
        return s.dev > 16 || s.accel > 20 || s.vol5 > 3.0
                || (s.run > 85 && s.days < 20);
    }

    /**
     * 早鱼身·启动：趋势刚抬头 + 有明确启动触发（金叉/突破）+ 站稳 MA20
     * + 温和放量 + 涨幅还没到赶顶。刻意不要求 slope>1% / 涨≥12% / 走≥8日，
     * 这三条正是旧口径滞后的来源。
     */
    public static boolean early(Sig s) {
        return s.ma20Turn && s.aboveMa20 && s.aboveStreak >= 2
                && (s.cross || s.breakout)
                && s.gain5 >= 1.5 && s.gain5 <= 18
                && s.chg > -3 && s.chg < 9
                && s.dev < 9 && s.accel < 14
                && s.pull > -12
                && s.volMild
                && s.run >= 2 && s.run <= 60
                && s.aboveStreak <= 12;   // 站稳 MA20 太久就不算「早」了
    }

    /** 领先信号分 0~100：越早、越干净、量价越配合越高 */
    public static double earlyScore(Sig s) {
        double sc = 0;
        sc += clamp(s.slope5 * 4.0, 0, 18);          // MA20 刚抬头的力度
        sc += clamp(s.gain5 * 1.2, 0, 16);           // 启动力度
        if (s.cross) sc += 16;                        // 短期均线金叉
        if (s.breakout) sc += 14;                     // 20 日新高突破
        sc += Math.min(s.aboveStreak, 6) * 2.5;      // 站稳 MA20 的连续天数
        sc += clamp(s.vol5 * 5.0, 0, 10);            // 温和放量
        sc += clamp(s.volMatch * 4.0, 0, 8);         // 涨放量 / 跌缩量
        sc += clamp(12 + s.pull, 0, 10);             // 回调浅
        sc -= Math.max(0, s.dev - 6) * 1.5;          // 乖离偏大扣分
        sc -= Math.max(0, s.accel - 9) * 1.2;        // 短期加速扣分
        if (s.aboveStreak <= 4) sc += 8;             // 按启动日数，越早越高
        else if (s.aboveStreak <= 8) sc += 4;
        return clamp(sc, 0, 100);
    }

    /** 四组互斥归属：鱼尾 > 鱼身 > 早鱼身 > 鱼头 > 无明显 */
    public static int stage(int wvPhase, boolean earlyOk) {
        if (wvPhase == 3) return ST_TAIL;
        if (wvPhase == 2) return ST_BODY;
        if (earlyOk) return ST_EARLY;
        if (wvPhase == 1) return ST_HEAD;
        return ST_NONE;
    }

    /** 回溯最近 30 个交易日：早期信号 vs 其后的旧口径鱼身确认 */
    public static Lead lead(List<KBar> b, int end) {
        Lead l = new Lead();
        int lo = Math.max(61, end - 30);
        for (int t = lo; t <= end; t++) {
            Sig s = signals(b, t);
            if (s == null) continue;
            if (l.earlyIdx < 0 && s.early && s.earlyScore >= EARLY_MIN) l.earlyIdx = t;
            // 鱼身确认只认「早期信号之后 20 日内」的那一次，避免把别的波段算进来虚增提前量
            if (l.earlyIdx >= 0 && l.bodyIdx < 0 && s.body && t - l.earlyIdx <= 20) l.bodyIdx = t;
            if (l.earlyIdx >= 0 && l.bodyIdx >= 0) break;
        }
        // earlyDays 用「当前这一段连续启动」的起点，而不是窗口内最早那次，
        // 否则启动第 3 日的票也会被写成第 29 日，破坏「越早越前」的排序。
        int runStart = -1;
        for (int t = end; t >= lo; t--) {
            Sig s = signals(b, t);
            if (s != null && s.early && s.earlyScore >= EARLY_MIN) runStart = t;
            else break;
        }
        if (runStart >= 0) l.earlyDays = end - runStart + 1;
        else if (l.earlyIdx >= 0) l.earlyDays = end - l.earlyIdx;
        if (l.bodyIdx >= 0) l.confirmed = true;
        if (l.earlyIdx >= 0 && l.bodyIdx >= 0 && l.bodyIdx > l.earlyIdx
                && l.bodyIdx - l.earlyIdx <= 20) {
            l.leadDays = l.bodyIdx - l.earlyIdx;
        }
        return l;
    }

    /** 给回测用：第 i 根（含）出现早期启动信号，只用前 i+1 根日K，无未来函数 */
    public static boolean hitEarly(List<KBar> b, int i) {
        Sig s = signals(b, i + 1);
        return s != null && s.early && s.earlyScore >= EARLY_MIN;
    }

    /** 可解释依据：领先信号 + 提前天数，写进详情页与分类卡片 */
    public static String earlyLine(Sig s, Lead l, boolean ok) {
        StringBuilder sb = new StringBuilder();
        sb.append(ok ? "早鱼身·启动（领先信号 " + (int) s.earlyScore + "/100）" : "领先信号未达门槛")
                .append("｜");
        if (s.cross) sb.append("MA5 上穿 MA10 · ");
        if (s.breakout) sb.append("近 3 日创 20 日新高 · ");
        sb.append("MA20 近5日 ").append(String.format(Locale.US, "%+.2f", s.slope5)).append("%")
                .append("（刚抬头）· 连续站上 MA20 ").append(s.aboveStreak).append(" 日")
                .append(" · 近5日 ").append(String.format(Locale.US, "%+.1f", s.gain5)).append("%")
                .append(" · 量比 ").append(String.format(Locale.US, "%.2f", s.vol5))
                .append(" · 距低点 ").append(String.format(Locale.US, "%+.1f", s.run)).append("%")
                .append("（已走 ").append(s.days).append(" 日）\n");
        sb.append("回溯：").append(l.brief());
        sb.append("。旧鱼身确认要等 MA20 斜率 >1%、涨 ≥12%、走 ≥8 日；"
                + "这里是提前观察，不是预测，启动失败要按破 MA20 离场。");
        return sb.toString();
    }
}
