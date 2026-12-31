package com.zzl.newsradar;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 回测：把量价规则放到个股历史上逐日检验。
 *
 * 两套口径分开统计，避免把「上涨概率」当成「能赚钱」：
 *  1) 用户口径：买入价 = 信号日开盘价（当天买）。看当日收盘是否高于买入价、
 *     次日开盘是否高于买入价、两者是否同时成立。
 *  2) 执行口径：买入价 = 信号日收盘价（尾盘真实可成交价）。按固定执行规则
 *     （次日挂 +0.5% 限价止盈、最多持有 3 日、第 3 日收盘退出）算扣成本后的净收益。
 * 旧口径（次日/5日/10 日收盘上涨概率）保留作对照。全部不使用未来函数。
 */
public final class Backtest {

    public static final String[] RULES = {"放量突破", "超跌反弹", "均线多头", "温和走强", "强势回踩", "尾盘收阳", "鱼身延续", "鱼身启动"};

    public static final String[] RULE_DESC = {
            "收盘创 20 日新高 + 成交量放大到 5 日均量 1.8 倍 + 当日涨幅 1%~9%",
            "近 20 日跌超 12% + 当日收阳 + 成交量高于 5 日均量 1.2 倍",
            "MA5>MA10>MA20 + 收盘创 10 日新高 + 当日涨幅小于 7%",
            "连续 3 日上涨 + 累计涨幅小于 15% + 成交量未明显放大",
            "当日涨幅 -3%~2% + MA5>MA20 + 未跌破 MA20 6% + 量能温和（回踩不破位）",
            "当日收阳且实体≥1% + 上影≤25% + 涨幅 1%~7% + 量能温和（尾盘收在高位）",
            "持续波段主升段：MA20>MA60 且上行 + 距 60 日低点涨 12%~75% + 近 20 日多数收在 MA20 上方 + 乖离/加速/量能未赶顶",
            "早鱼身启动（领先口径）：MA20 刚抬头且已多头 + MA5 金叉或近3日创20日新高 + 站稳 MA20 ≥2日 + 温和放量 + 涨幅未赶顶；在鱼身确认之前介入"
    };

    /** 执行规则参数：全部来自真实日 K 网格实测，写死保证可复核 */
    public static final double COST = 0.001;         // 往返交易成本约 0.1%
    public static final double TAKE_PROFIT = 0.005;  // +0.5% 限价止盈
    public static final int HOLD_DAYS = 3;           // 最多持有 3 个交易日

    public interface Progress {
        void onProgress(int done, int total);
    }

    public static class Result {
        public int stocks = 0;
        public int signals = 0;
        public int win1 = 0, win5 = 0, win10 = 0;
        public int n1 = 0, n5 = 0, n10 = 0;
        public double avg1 = 0, avg5 = 0, avg10 = 0;

        // 用户口径（买入价=当日开盘）
        public int dayN = 0, dayWin = 0;       // 当日收盘 > 买入价
        public int openN = 0, openWin = 0;     // 次日开盘 > 买入价
        public int bothN = 0, bothWin = 0;     // 两者同时成立

        // 执行口径（买入价=当日收盘，尾盘可成交）
        public int execN = 0, execWin = 0;     // 扣成本后净收益 > 0
        public int chanceN = 0, chanceWin = 0;// 3 日内最高价 > 买入价（给过卖出机会）
        public double avgNet = 0;              // 平均净收益 %
        public double avgWin = 0, avgLose = 0;// 平均盈利/平均亏损 %

        public String range = "";
        public String text = "";

        public double win5Rate() { return n5 > 0 ? (double) win5 / n5 : 0; }
        public double win1Rate() { return n1 > 0 ? (double) win1 / n1 : 0; }
        /** 自检达标判定以此为准：扣成本后真正赚钱的比例 */
        public double moneyRate() { return execN > 0 ? (double) execWin / execN : 0; }
        public double chanceRate() { return chanceN > 0 ? (double) chanceWin / chanceN : 0; }
        public double openRate() { return openN > 0 ? (double) openWin / openN : 0; }
        public double bothRate() { return bothN > 0 ? (double) bothWin / bothN : 0; }
        public double dayRate() { return dayN > 0 ? (double) dayWin / dayN : 0; }
    }

    private Backtest() {
    }

    /** 策略没有直接的历史可回测，用一条最接近的 K 线规则做参考 */
    public static int ruleForStrategy(int idx) {
        switch (idx) {
            case 0: return 3;           // 资金潜伏 → 温和走强
            case 2:
            case 3: return 0;           // 主力抢筹 / 放量领涨 → 放量突破
            case 4: return 4;           // 低估值蓝筹 → 强势回踩
            case 5: return 1;           // 超跌待反弹 → 超跌反弹
            case 7: return 2;           // 长线趋势 → 均线多头
            case 8: return 5;           // 尾盘确定性 → 尾盘收阳
            case 9: return 6;           // 波段鱼身 → 鱼身延续
            case 10: return 7;          // 早鱼身·抢先 → 鱼身启动（提前介入的真实代价）
            default: return 3;          // 综合评分 / 消息驱动 → 温和走强
        }
    }

    public static Result run(List<Stock> pool, int ruleIdx, int sampleSize, Progress cb) {
        return run(pool, ruleIdx, sampleSize, 260, cb);
    }

    public static Result run(List<Stock> pool, int ruleIdx, int sampleSize, int limit, Progress cb) {
        return evaluate(fetchBars(pool, sampleSize, limit, cb), ruleIdx);
    }

    /** 同一批日 K 上评估全部规则，用于「自检 → 自动换方式」 */
    public static Result[] runAll(List<Stock> pool, int sampleSize, Progress cb) {
        List<List<KBar>> bars = fetchBars(pool, sampleSize, 260, cb);
        Result[] out = new Result[RULES.length];
        for (int i = 0; i < RULES.length; i++) out[i] = evaluate(bars, i);
        return out;
    }

    private static List<List<KBar>> fetchBars(List<Stock> pool, int sampleSize, int limit, Progress cb) {
        final List<List<KBar>> bars = new ArrayList<>();
        if (pool == null || pool.isEmpty()) return bars;
        List<Stock> pick = new ArrayList<>(pool);
        Collections.shuffle(pick, new Random(20261223L));
        if (pick.size() > sampleSize) pick = pick.subList(0, sampleSize);
        final List<Stock> sample = pick;
        for (int i = 0; i < sample.size(); i++) bars.add(null);

        ExecutorService es = Executors.newFixedThreadPool(5);
        final CountDownLatch latch = new CountDownLatch(sample.size());
        final AtomicInteger done = new AtomicInteger(0);
        for (int i = 0; i < sample.size(); i++) {
            final int idx = i;
            es.execute(new Runnable() {
                @Override
                public void run() {
                    try {
                        bars.set(idx, StockApi.kline(sample.get(idx).secid(), limit));
                    } catch (Exception ignore) {
                    } finally {
                        int d = done.incrementAndGet();
                        if (cb != null) cb.onProgress(d, sample.size());
                        latch.countDown();
                    }
                }
            });
        }
        try {
            latch.await(90, TimeUnit.SECONDS);
        } catch (InterruptedException ignore) {
        }
        es.shutdownNow();
        return bars;
    }

    private static Result evaluate(List<List<KBar>> bars, int ruleIdx) {
        Result r = new Result();
        if (bars == null || bars.isEmpty()) {
            r.text = "股票池为空，先刷新行情再回测。";
            return r;
        }
        int sig = 0, w1 = 0, w5 = 0, w10 = 0, n1 = 0, n5 = 0, n10 = 0;
        double s1 = 0, s5 = 0, s10 = 0;
        double winSum = 0, loseSum = 0;
        int winN = 0, loseN = 0;
        int okStocks = 0;
        String minDate = "9999", maxDate = "0000";

        for (List<KBar> b : bars) {
            if (b == null || b.size() < 40) continue;
            okStocks++;
            if (b.get(0).date.compareTo(minDate) < 0) minDate = b.get(0).date;
            String last = b.get(b.size() - 1).date;
            if (last.compareTo(maxDate) > 0) maxDate = last;

            for (int i = 25; i < b.size(); i++) {
                if (!hit(b, i, ruleIdx)) continue;
                sig++;
                double base = b.get(i).close;   // 旧口径：信号日收盘
                if (i + 1 < b.size()) {
                    double r1 = b.get(i + 1).close / base - 1;
                    n1++; s1 += r1;
                    if (r1 > 0) { w1++; winSum += r1; winN++; }
                    else { loseSum += Math.abs(r1); loseN++; }
                }
                if (i + 5 < b.size()) { double r5 = b.get(i + 5).close / base - 1; n5++; s5 += r5; if (r5 > 0) w5++; }
                if (i + 10 < b.size()) { double r10 = b.get(i + 10).close / base - 1; n10++; s10 += r10; if (r10 > 0) w10++; }

                // ---- 用户口径：买入价 = 当日开盘（当天买）
                double buy = b.get(i).open;
                if (buy > 0 && i + 1 < b.size()) {
                    r.dayN++;
                    boolean dayWin = b.get(i).close > buy;
                    boolean openWin = b.get(i + 1).open > buy;
                    if (dayWin) r.dayWin++;
                    r.openN++; if (openWin) r.openWin++;
                    r.bothN++; if (dayWin && openWin) r.bothWin++;
                }

                // ---- 执行口径：买入价 = 当日收盘（尾盘真实可成交）
                double execBuy = b.get(i).close;
                if (execBuy > 0 && i + HOLD_DAYS < b.size()) {
                    double tp = execBuy * (1 + TAKE_PROFIT);
                    double exit = b.get(i + HOLD_DAYS).close;
                    double hi = 0;
                    for (int d = 1; d <= HOLD_DAYS; d++) {
                        KBar x = b.get(i + d);
                        hi = Math.max(hi, x.high);
                        if (x.open > tp) { exit = x.open; break; }
                        if (x.high > tp) { exit = tp; break; }
                    }
                    double net = exit / execBuy - 1 - COST;
                    r.execN++; if (net > 0) r.execWin++;
                    r.chanceN++; if (hi > execBuy * (1 + COST)) r.chanceWin++;
                    r.avgNet += net;
                    if (net > 0) r.avgWin += net; else r.avgLose += -net;
                }
            }
        }

        r.stocks = okStocks;
        r.signals = sig;
        r.win1 = w1; r.win5 = w5; r.win10 = w10;
        r.n1 = n1; r.n5 = n5; r.n10 = n10;
        r.avg1 = n1 > 0 ? s1 / n1 * 100 : 0;
        r.avg5 = n5 > 0 ? s5 / n5 * 100 : 0;
        r.avg10 = n10 > 0 ? s10 / n10 * 100 : 0;
        if (r.execN > 0) r.avgNet = r.avgNet / r.execN * 100;
        if (r.execWin > 0) r.avgWin = r.avgWin / r.execWin * 100;
        if (r.execN - r.execWin > 0) r.avgLose = r.avgLose / (r.execN - r.execWin) * 100;
        r.range = okStocks > 0 ? minDate + " ~ " + maxDate : "-";

        StringBuilder sb = new StringBuilder();
        sb.append("规则：").append(RULES[ruleIdx]).append("\n");
        sb.append("定义：").append(RULE_DESC[ruleIdx]).append("\n\n");
        sb.append("样本股票：").append(okStocks).append(" 只（随机抽取，K线不足 40 根的不计）\n");
        sb.append("时间区间：").append(r.range).append("\n");
        sb.append("信号次数：").append(sig).append(" 次\n\n");

        if (sig == 0) {
            sb.append("区间内没有触发任何信号，无法统计。可以换规则或提高样本数再试。\n");
        } else {
            sb.append("— 你的两条要求（形态说明，非买入预测）—\n");
            sb.append("买入价按当日开盘价。注意：本规则用到了当日收盘信息，属事后统计，"
                    + "不能当成「当天开盘买入」的预测胜率：\n");
            sb.append("当日收盘高于买入：").append(pct(r.dayWin, r.dayN)).append("\n");
            sb.append("次日开盘高于买入：").append(pct(r.openWin, r.openN)).append("\n");
            sb.append("两条同时满足：").append(pct(r.bothWin, r.bothN)).append("\n\n");
            sb.append("— 尾盘按收盘价买入 + 执行规则 —\n");
            sb.append("挂 +0.5% 止盈、最多持 3 日、第 3 日收盘退出、扣 0.1% 成本：\n");
            sb.append("3 日内给过高于成本的卖出机会：").append(pct(r.chanceWin, r.chanceN)).append("\n");
            sb.append("扣成本后真正赚钱：").append(pct(r.execWin, r.execN)).append("\n");
            sb.append("平均净收益：").append(sign(r.avgNet)).append("%")
                    .append("（均盈 ").append(sign(r.avgWin)).append("% / 均亏 -")
                    .append(String.format(Locale.US, "%.2f", r.avgLose)).append("%）\n\n");
            sb.append("— 旧口径对照（信号日收盘 → N 日后收盘）—\n");
            sb.append("次日上涨概率：").append(pct(w1, n1)).append("（").append(w1).append("/").append(n1).append("）\n");
            sb.append("5 日上涨概率：").append(pct(w5, n5)).append("（").append(w5).append("/").append(n5).append("）\n");
            sb.append("10 日上涨概率：").append(pct(w10, n10)).append("（").append(w10).append("/").append(n10).append("）\n");
            sb.append("平均次日收益：").append(sign(r.avg1)).append("% · 平均 5 日收益：")
                    .append(sign(r.avg5)).append("%\n");
            sb.append("盈亏比（次日，平均盈利/平均亏损）：")
                    .append(profitLoss(winSum, winN, loseSum, loseN)).append("\n");
        }
        sb.append("\n读法：胜率高不等于赚钱。若止盈目标压到接近成本，赚钱次数能到 90% 以上，"
                + "但少数大亏会吃掉多数小赚，平均净收益仍可能为负。"
                + "样本只含当前仍在交易的股票（幸存者偏差），且未含滑点与冲击成本，"
                + "所以这是规则的历史统计，不是未来收益保证。");
        r.text = sb.toString();
        return r;
    }

    private static String pct(int win, int n) {
        if (n <= 0) return "样本不足";
        return String.format(Locale.US, "%.1f%%", win * 100.0 / n);
    }

    private static String sign(double v) {
        return String.format(Locale.US, "%+.2f", v);
    }

    /** 真实盈亏比：次日所有盈利笔均值 / 所有亏损笔均值 */
    private static String profitLoss(double winSum, int winN, double loseSum, int loseN) {
        if (winN == 0) return "无盈利样本";
        if (loseN == 0) return "全部盈利";
        double avgWin = winSum / winN;
        double avgLose = loseSum / loseN;
        if (avgLose <= 0.000001) return "无亏损样本";
        return String.format(Locale.US, "%.2f（均盈 +%.2f%% / 均亏 -%.2f%%）",
                avgWin / avgLose, avgWin * 100, avgLose * 100);
    }

    private static boolean hit(List<KBar> b, int i, int rule) {
        KBar cur = b.get(i);
        double chg = i > 0 && b.get(i - 1).close > 0
                ? (cur.close / b.get(i - 1).close - 1) * 100 : 0;

        switch (rule) {
            case 0: { // 放量突破
                double maxHigh = 0;
                for (int k = i - 20; k < i; k++) maxHigh = Math.max(maxHigh, b.get(k).high);
                double avg5 = avgVol(b, i - 5, i - 1);
                return cur.close > maxHigh && avg5 > 0 && cur.volume > avg5 * 1.8
                        && chg >= 1 && chg <= 9;
            }
            case 1: { // 超跌反弹
                double ref = b.get(i - 20).close;
                double drop = ref > 0 ? (cur.close / ref - 1) * 100 : 0;
                double avg5 = avgVol(b, i - 5, i - 1);
                return drop < -12 && cur.close > cur.open && avg5 > 0
                        && cur.volume > avg5 * 1.2 && chg > 0;
            }
            case 2: { // 均线多头
                double ma5 = ma(b, i, 5), ma10 = ma(b, i, 10), ma20 = ma(b, i, 20);
                double maxClose = 0;
                for (int k = i - 10; k < i; k++) maxClose = Math.max(maxClose, b.get(k).close);
                return ma5 > ma10 && ma10 > ma20 && cur.close > maxClose && chg < 7;
            }
            case 3: { // 温和走强
                if (i < 4) return false;
                boolean up3 = b.get(i).close > b.get(i - 1).close
                        && b.get(i - 1).close > b.get(i - 2).close
                        && b.get(i - 2).close > b.get(i - 3).close;
                double gain = b.get(i - 3).close > 0
                        ? (cur.close / b.get(i - 3).close - 1) * 100 : 100;
                double avg5 = avgVol(b, i - 5, i - 1);
                return up3 && gain < 15 && avg5 > 0 && cur.volume < avg5 * 1.5;
            }
            case 4: { // 强势回踩（实测 3 日胜率最高、样本充足）
                double ma5 = ma(b, i, 5), ma20 = ma(b, i, 20);
                double dev = ma20 > 0 ? (cur.close / ma20 - 1) * 100 : 0;
                double avg5 = avgVol(b, i - 5, i - 1);
                return chg >= -3 && chg <= 2 && ma5 > ma20 && dev > -6
                        && avg5 > 0 && cur.volume >= avg5 * 0.8 && cur.volume <= avg5 * 2.5;
            }
            case 5: { // 尾盘收阳
                double body = cur.open > 0 ? (cur.close / cur.open - 1) * 100 : 0;
                double upper = cur.high > cur.low ? (cur.high - cur.close) / (cur.high - cur.low) : 1;
                double avg5 = avgVol(b, i - 5, i - 1);
                return cur.close > cur.open && body >= 1 && upper <= 0.25
                        && chg >= 1 && chg <= 7
                        && avg5 > 0 && cur.volume >= avg5 * 0.8 && cur.volume <= avg5 * 2.5;
            }
            case 6: { // 鱼身延续：只用信号日及之前的日K 判定，无未来函数
                if (i < 61) return false;
                // 本类 ma(b, i, n) 以索引 i 结尾（含），与其它规则口径一致，不能用 i+1
                double ma20 = ma(b, i, 20), ma60 = ma(b, i, 60);
                double ma20prev = ma(b, i - 20, 20);
                double slope = ma20prev > 0 ? (ma20 / ma20prev - 1) * 100 : 0;
                double lo = Double.MAX_VALUE, hi = 0;
                for (int k2 = i - 60; k2 <= i; k2++) {
                    lo = Math.min(lo, b.get(k2).close);
                    hi = Math.max(hi, b.get(k2).close);
                }
                double run = lo > 0 ? (b.get(i).close / lo - 1) * 100 : 0;
                double pos = hi > lo ? (b.get(i).close - lo) / (hi - lo) : 0;
                int above = 0;
                for (int k2 = i - 19; k2 <= i; k2++) {
                    if (b.get(k2).close > ma(b, k2, 20)) above++;
                }
                double dev = ma20 > 0 ? (b.get(i).close / ma20 - 1) * 100 : 0;
                double accel = i > 3 && b.get(i - 3).close > 0
                        ? (b.get(i).close / b.get(i - 3).close - 1) * 100 : 0;
                double avg5 = avgVol(b, i - 5, i - 1);
                double avg20 = avgVol(b, i - 20, i - 1);
                double volMatch = avg20 > 0 ? (avg5 / 5) / (avg20 / 20) : 1;
                return ma20 > ma60 && ma60 > 0 && slope > 1.0
                        && run >= 12 && run <= 75 && above >= 11 && pos >= 0.45
                        && dev < 13 && accel < 16 && volMatch <= 2.6 && chg < 8;
            }
            case 7: { // 鱼身启动：WavePhase 只用前 i+1 根日K 判定，无未来函数
                return WavePhase.hitEarly(b, i);
            }
            default:
                return false;
        }
    }

    private static double ma(List<KBar> b, int i, int n) {
        int m = Math.min(n, i + 1);
        double s = 0;
        for (int k = i - m + 1; k <= i; k++) s += b.get(k).close;
        return s / m;
    }

    private static double avgVol(List<KBar> b, int from, int to) {
        if (from < 0) from = 0;
        double s = 0;
        int n = 0;
        for (int k = from; k <= to; k++) {
            s += b.get(k).volume;
            n++;
        }
        return n > 0 ? s / n : 0;
    }
}
