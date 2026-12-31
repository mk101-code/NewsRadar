package com.zzl.newsradar;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 实时选股策略：快照量价/资金规则 + 消息面因子（必须经过 FactorLab 量化检验才计分）。
 * 所有结果落到具体 A 股个股，赛道只是匹配与解释维度；不使用未来函数。
 */
public final class StockStrategy {

    public static final String[] NAMES = {
            "资金潜伏", "综合评分", "主力抢筹", "放量领涨", "低估值蓝筹", "超跌待反弹", "消息驱动", "长线趋势", "尾盘确定性", "波段鱼身", "早鱼身·抢先"};

    public static final String[] DESC = {
            "超大单或主力净流入为正、股价横着不动，资金在悄悄建仓",
            "量比、换手、涨幅、资金、估值五项加权，取 55 分以上",
            "主力净流入占成交额比例高、股价还没大幅拉升的",
            "放量上涨、换手适中，短线动能最强的",
            "低市盈率、大市值、走势平稳的",
            "60 日跌幅大、当日出现放量翻红的",
            "细分赛道新闻偏多且该因子历史上确实赚钱，才纳入候选",
            "日线多头 + 周K/月K 趋势向上、回撤可控，用真实日K 聚合",
            "按回测实测「扣成本后净赚比例」最高的两种日K形态选票，并给出可执行方案",
            "用真实日K 识别已走出来的持续波段（鱼身）：趋势确立、台阶上行、回调浅、未赶顶，只吃主升段中段",
            "在鱼身正式确认前用领先信号（MA5金叉/20日新高/MA20刚抬头/站稳MA20/温和放量）提前发现，按启动日数排序，越早越前"};

    /** 回测自检发现胜率不达标时收紧候选，避免继续按低效规则推票 */
    private static volatile boolean tighten = false;

    public static void setTighten(boolean b) {
        tighten = b;
    }

    public static boolean isTighten() {
        return tighten;
    }

    private StockStrategy() {
    }

    public static List<Stock> run(List<Stock> all, int idx) {
        return run(all, idx, null, null, "");
    }

    public static List<Stock> run(List<Stock> all, int idx, NewsSignal.Signal sig,
                                  FactorLab.Report rep, String trackFilter) {
        return run(all, idx, sig, rep, trackFilter, null);
    }

    /**
     * @param pulse       准实时差分捕捉到的异动（code → 描述），null 表示未开启捕捉
     */
    public static List<Stock> run(List<Stock> all, int idx, NewsSignal.Signal sig,
                                  FactorLab.Report rep, String trackFilter,
                                  Map<String, String> pulse) {
        List<Stock> out = new ArrayList<>();
        boolean newsReady = sig != null && sig.count > 0;
        // 通过检验且当前处于活跃窗口的日历/玄学主题，给篮子内具体个股加分
        Set<String> loreCodes = new HashSet<>();
        if (rep != null) {
            for (FactorLab.Factor f : rep.factors) {
                if (f.passed && "lore".equals(f.kind) && FactorLab.activeNow(f.name)) {
                    for (Stock s : Sector.basket(f.name, all)) loreCodes.add(s.code);
                }
            }
        }

        for (Stock s : all) {
            s.sector = Sector.sectorOf(s);
            s.newsScore = 0;
            s.newsLine = "";
            s.basis = "";
            s.pulseText = "";
            s.execLine = "";
            if (trackFilter != null && !trackFilter.isEmpty() && !trackFilter.equals(s.sector)) continue;
            // 快速跳水的票不进候选，避免"刚跳水还被推成机会"
            if (pulse != null && pulse.containsKey(s.code) && pulse.get(s.code).contains("跳水")) continue;
            if (!basicOk(s)) continue;
            // 备用源缺资金/量比/60日字段时，由 MarketLab 用真实个股资金流与日K 补齐；
            // 只有补齐成功才让依赖这些字段的策略参与命中，绝不把 0 当作「没资金」误判
            if ((idx == 0 || idx == 2) && !s.full && !s.fundOk) continue;
            if (idx == 5 && !s.full && !s.kOk) continue;
            if ((idx == 7 || idx == 8 || idx == 9 || idx == 10) && !s.kOk) continue;

            boolean hit;
            switch (idx) {
                case 0:
                    hit = (s.superRatio >= 2 || s.mainRatio() >= 4)
                            && s.chgPct > -4 && s.chgPct < 2.5
                            && s.volRatio >= 0.5 && s.volRatio <= 3.5
                            && s.amount >= 5e7;
                    break;
                case 2:
                    hit = s.mainRatio() > 8 && s.chgPct > -1 && s.chgPct < 7
                            && s.volRatio > 1.2 && s.amount > 1e8;
                    break;
                case 3:
                    // 基础模式下没有量比，改用成交额/换手确认"放量"
                    hit = s.chgPct >= 2 && s.chgPct <= 7
                            && (s.full ? s.volRatio > 2 : s.turnover >= 3)
                            && s.turnover >= 3 && s.turnover <= 12 && s.amount > 1e8;
                    break;
                case 4:
                    hit = s.pe >= 5 && s.pe <= 20 && s.totalCap > 3e10
                            && s.chgPct > -3 && s.turnover < 5;
                    break;
                case 5:
                    hit = s.chg60 < -15 && s.chgPct > 0 && s.volRatio > 1.1 && s.chgYtd < 0;
                    break;
                case 6:
                    hit = newsHit(s, sig, rep);
                    break;
                case 7:
                    // 长线：日线 MA20>MA60，周K/月K 不同时走坏，回撤可控，不追当日大涨
                    hit = s.kMa20 > s.kMa60 && s.kMa60 > 0
                            && s.mChg > -10 && s.wChg > -8 && s.mDrawdown > -35
                            && s.chgPct < 7 && s.amount > 5e7
                            && (s.pe <= 0 || s.pe < 80);
                    break;
                case 8: {
                    // 尾盘确定性：对应回测里「净赚比例」最高的两种形态，全部用真实日K 字段
                    boolean mild = s.kDayVR >= 0.8 && s.kDayVR <= 2.5;
                    boolean tail = s.kClose > s.kOpen && s.kBody >= 1 && s.kUpper <= 0.25
                            && s.chgPct >= 1 && s.chgPct <= 7 && mild;
                    double dev = s.kMa20 > 0 ? (s.kClose / s.kMa20 - 1) * 100 : -99;
                    boolean pull = s.chgPct >= -3 && s.chgPct <= 2
                            && s.kMa5 > s.kMa20 && s.kMa20 > 0 && dev > -6 && mild;
                    hit = (tail || pull) && s.amount > 5e7 && s.chgPct < 9.5
                            && (s.pe <= 0 || s.pe < 80);
                    break;
                }
                case 9: {
                    // 波段鱼身：只吃已确立、仍在延续、尚未赶顶的主升段中段；鱼头鱼尾都不进
                    hit = s.wvPhase == 2 && s.wvScore >= 52
                            && s.kMa5 > s.kMa20 && s.kMa20 > 0
                            && s.chgPct > -7 && s.chgPct < 8
                            && s.amount > 5e7
                            && (s.pe <= 0 || s.pe < 90);
                    break;
                }
                case 10: {
                    // 早鱼身·抢先：领先信号已出现、鱼身尚未确认、也没赶顶，越早越优先
                    hit = s.wvStage == WavePhase.ST_EARLY && s.wvEarly >= WavePhase.EARLY_MIN
                            && s.chgPct > -5 && s.chgPct < 9
                            && s.amount > 5e7
                            && (s.pe <= 0 || s.pe < 90);
                    break;
                }
                default:
                    hit = true;
                    break;
            }
            if (!hit) continue;

            int base;
            if (idx == 10) {
                base = scoreEarly(s);
            } else if (idx == 9) {
                base = scoreWave(s);
            } else if (idx == 8) {
                base = scoreCertain(s);
            } else if (idx == 7) {
                base = scoreLong(s);
            } else if (idx == 6) {
                base = (int) Math.round(50 + s.newsScore * 0.8);
            } else {
                base = idx == 0 ? scoreStealth(s) : score(s, idx);
            }
            if (idx == 1 && base < (tighten ? 66 : 55)) continue;

            double news = newsAdjust(s, sig, rep);
            s.newsScore = news;
            // 回测自检不达标时收紧：不推追高、消息明确偏空的票
            if (tighten && (s.chgPct >= 5 || news <= -3)) continue;
            double event = 0;
            if (loreCodes.contains(s.code) && rep != null) {
                FactorLab.Factor f = rep.get(activeLoreName(rep));
                if (f != null) event = Math.min(6, f.weight);
            }
            double pulseBoost = 0;
            if (pulse != null && pulse.containsKey(s.code)) {
                s.pulseText = pulse.get(s.code);
                pulseBoost = 5;
                // 消息面同向偏多时，异动权重再抬一点，但不叠加到失控
                if (news > 2) pulseBoost = 7;
            }

            // 消息面明显偏空时不硬选：剔除无正向支撑的个股
            if (newsReady && sig.overall <= -0.6 && news < 0 && event <= 0) continue;
            if (newsReady && !s.sector.isEmpty()
                    && sig.trackValue(s.sector) <= -0.8
                    && sig.trackCountOf(s.sector) >= 3) continue;

            s.score = clamp(base + news + event + pulseBoost, 5, 98);
            s.reasons = reasons(s, idx);
            s.advice = advice(s, s.score, idx, news, event, pulseBoost);
            s.basis = basis(s, idx, sig, rep, event);
            s.execLine = execPlan(s, idx);
            if (idx == 8) s.basis += " ｜ " + s.execLine;
            out.add(s);
        }
        Collections.sort(out, new Comparator<Stock>() {
            @Override
            public int compare(Stock a, Stock b) {
                // 早鱼身按「启动第几日」优先，越早发现越靠前，其次才看综合分
                if (idx == 10 && a.wvEarlyDays != b.wvEarlyDays) return a.wvEarlyDays - b.wvEarlyDays;
                if (b.score != a.score) return b.score - a.score;
                return Double.compare(b.chgPct, a.chgPct);
            }
        });
        return out;
    }

    private static String activeLoreName(FactorLab.Report rep) {
        for (FactorLab.Factor f : rep.factors) {
            if (f.passed && "lore".equals(f.kind) && FactorLab.activeNow(f.name)) return f.name;
        }
        return "";
    }

    /** 消息驱动策略的准入：新闻偏多 + 该赛道因子量化检验通过 + 基本量价不追高 */
    private static boolean newsHit(Stock s, NewsSignal.Signal sig, FactorLab.Report rep) {
        if (sig == null || sig.count == 0 || rep == null || s.sector.isEmpty()) return false;
        FactorLab.Factor f = rep.get(s.sector);
        if (f == null || !f.passed) return false;
        double tv = sig.trackValue(s.sector);
        int n = sig.trackCountOf(s.sector);
        if (tv < (n >= 2 ? 0.35 : 0.5) || n < 1) return false;
        if (s.chgPct <= -4 || s.chgPct >= 8) return false;
        if (s.amount < 5e7 || s.turnover < 0.3) return false;
        return !(s.pe < 0 || s.netProfit < 0);
    }

    /**
     * 消息面调整分：只有"该赛道因子通过量化检验"才允许计分，避免拿新闻硬凑买入理由。
     * 全局情绪给小权重，赛道情绪给主权重，权重上限由历史平均收益决定。
     */
    private static double newsAdjust(Stock s, NewsSignal.Signal sig, FactorLab.Report rep) {
        if (sig == null || sig.count == 0 || s.sector.isEmpty()) {
            s.newsLine = "无可用消息面数据，新闻因子不参与打分";
            return 0;
        }
        double tv = sig.trackValue(s.sector);
        int n = sig.trackCountOf(s.sector);
        if (n < 1 || Math.abs(tv) < 0.2) {
            s.newsLine = "「" + s.sector + "」近窗新闻不足，消息面不计分";
            return 0;
        }
        FactorLab.Factor f = rep == null ? null : rep.get(s.sector);
        if (f == null || !f.passed) {
            s.newsLine = "「" + s.sector + "」消息面 " + signed(tv) + "（" + n + " 条），"
                    + "但因子未通过量化检验，按规则不计分";
            return 0;
        }
        double global = clamp(sig.overall * 1.5, -3, 3);
        double track = clamp(tv * 3, -9, 9);
        double scale = 0.5 + f.weight / 20.0;
        if (n == 1) scale *= 0.6;   // 只有一条新闻时权重打折，避免单条标题 dominating
        double v = clamp((global + track) * scale, -12, 12);
        s.newsLine = "「" + s.sector + "」消息面 " + signed(tv) + "（" + n + " 条）\n"
                + "全市场情绪 " + signed(sig.overall) + "（" + sig.verdict() + "）\n"
                + "量化检验：" + f.line() + "\n"
                + "本股消息面净调整 " + String.format(Locale.US, "%+.1f", v) + " 分";
        return v;
    }

    /** 按板块区分涨跌停幅度：主板 ±10%，创业板/科创板 ±20%，北交所 ±30% */
    private static double limitPct(Stock s) {
        String c = s.code;
        if (c.startsWith("30") || c.startsWith("68")) return 19.8;
        if (s.market == 0 && (c.startsWith("8") || c.startsWith("4") || c.startsWith("92"))) return 29.8;
        return 9.8;
    }

    private static boolean basicOk(Stock s) {
        if (s.price <= 0) return false;
        double lim = limitPct(s);
        if (s.chgPct >= lim || s.chgPct <= -lim) return false;
        if (s.amount < 3e7) return false;
        return true;
    }

    /** 资金潜伏：越"不动"越高分，资金越大越高分 */
    private static int scoreStealth(Stock s) {
        double raw = 0;

        if (s.superRatio >= 5) raw += 17;
        else if (s.superRatio >= 2) raw += 12;
        else if (s.superRatio >= 0.5) raw += 6;
        else if (s.superRatio < 0) raw -= 8;

        double mr = s.mainRatio();
        if (mr >= 8) raw += 13;
        else if (mr >= 3) raw += 9;
        else if (mr > 0) raw += 4;
        else if (mr < -3) raw -= 8;

        if (s.chgPct >= -2.5 && s.chgPct <= 0.5) raw += 12;
        else if (s.chgPct > 0.5 && s.chgPct <= 2) raw += 6;
        else if (s.chgPct > 2) raw -= 3;

        if (s.volRatio >= 0.8 && s.volRatio <= 2) raw += 8;
        else if (s.volRatio > 3.5) raw -= 5;
        else if (s.volRatio < 0.6) raw -= 4;

        if (s.turnover >= 0.5 && s.turnover <= 5) raw += 6;
        else if (s.turnover > 15) raw -= 5;

        if (s.amount >= 3e8) raw += 8;
        else if (s.amount >= 1e8) raw += 4;

        if (s.pe <= 0) raw -= 4;

        int total = (int) Math.round(45 + raw * 0.75);
        if (s.pe <= 0 && total > 55) total = 55;
        if (total < 5) total = 5;
        if (total > 96) total = 96;
        return total;
    }

    /** 长线：周K/月K 趋势 + 日线多头 + 回撤与量能温和，全部来自真实日K 聚合 */
    private static int scoreLong(Stock s) {
        double raw = 0;
        if (s.kMa20 > s.kMa60 && s.kMa60 > 0) raw += 16;
        else raw -= 12;
        if (s.mChg >= 15) raw += 14;
        else if (s.mChg >= 5) raw += 10;
        else if (s.mChg >= 0) raw += 4;
        else if (s.mChg < -10) raw -= 10;
        if (s.wChg >= 6) raw += 10;
        else if (s.wChg >= 0) raw += 5;
        else if (s.wChg < -8) raw -= 8;
        if (s.mUpMonths >= 2) raw += 8;
        if (s.wUpWeeks >= 2) raw += 5;
        if (s.mDrawdown > -12) raw += 6;
        else if (s.mDrawdown < -30) raw -= 8;
        if (s.kVol5 >= 0.8 && s.kVol5 <= 1.8) raw += 5;
        else if (s.kVol5 > 3) raw -= 5;
        if (s.chg60 > 5 && s.chg60 < 45) raw += 4;
        else if (s.chg60 > 60) raw -= 6;   // 中期涨太多，长线不追
        if (s.pe > 0 && s.pe <= 35) raw += 5;
        else if (s.pe > 80) raw -= 6;
        if (s.turnover > 15) raw -= 5;
        return clamp(48 + raw * 0.8, 5, 96);
    }

    /** 早鱼身：越早启动、领先信号越干净越高；已走太久或乖离偏大扣分 */
    private static int scoreEarly(Stock s) {
        double raw = s.wvEarly * 0.45;
        if (s.wvEarlyDays <= 3) raw += 9;
        else if (s.wvEarlyDays <= 7) raw += 5;
        else if (s.wvEarlyDays > 15) raw -= 5;
        raw += clamp(10 + s.wvPull, 0, 8);
        raw -= Math.max(0, s.wvDev - 6) * 1.2;
        if (s.chgPct >= -2 && s.chgPct <= 4) raw += 4;
        else if (s.chgPct >= 7) raw -= 5;
        return clamp(40 + raw, 5, 96);
    }

    /** 波段鱼身：按「趋势持续性」打分，越像台阶式主升段越高，赶顶特征一律扣分 */
    private static int scoreWave(Stock s) {
        double raw = 0;
        raw += clamp(s.wvSlope * 1.6, 0, 16);       // MA20 上行斜率
        raw += s.wvAbove * 20;                       // 近 20 日在 MA20 上方占比
        raw += clamp(14 + s.wvPull, 0, 14);          // 回调浅
        raw += clamp(s.wvVolMatch * 5, 0, 11);       // 涨放量 / 跌缩量
        raw += Math.min(s.wvWeeks, 5) * 2.2;         // 周线连阳
        raw += clamp(s.wvRun / 3.5, 0, 12);          // 波段已走幅度
        if (s.wvDays >= 10 && s.wvDays <= 40) raw += 6;  // 主升段中段最优
        else if (s.wvDays > 50) raw -= 6;                // 走太久，后段风险
        raw -= Math.max(0, s.wvDev - 8) * 1.3;       // 乖离过大
        raw -= Math.max(0, s.wvAccel - 10) * 0.9;    // 短期加速
        if (s.kMa5 > s.kMa10 && s.kMa10 > s.kMa20) raw += 7;
        if (s.chgPct >= -2 && s.chgPct <= 4) raw += 5;   // 回踩/温和上涨更适合进场
        else if (s.chgPct >= 7) raw -= 6;
        if (s.kVol5 > 2.2) raw -= 5;
        return clamp(46 + raw * 0.85, 5, 96);
    }

    /** 尾盘确定性：按实测「3 日内净赚比例」相关的真实日K 形态打分 */
    private static int scoreCertain(Stock s) {
        double raw = 0;
        if (s.kClose > s.kOpen) raw += 10;
        else raw -= 6;
        if (s.kBody >= 2 && s.kBody <= 6) raw += 8;
        else if (s.kBody >= 1) raw += 4;
        if (s.kUpper <= 0.12) raw += 10;
        else if (s.kUpper <= 0.25) raw += 6;
        else raw -= 6;
        if (s.kMa5 > s.kMa10 && s.kMa10 > s.kMa20 && s.kMa20 > 0) raw += 12;
        else if (s.kMa5 > s.kMa20 && s.kMa20 > 0) raw += 6;
        else raw -= 8;
        double dev = s.kMa20 > 0 ? (s.kClose / s.kMa20 - 1) * 100 : -99;
        if (dev > -6 && dev < 12) raw += 8;
        else if (dev < -12) raw -= 8;
        if (s.kDayVR >= 0.8 && s.kDayVR <= 2.5) raw += 8;
        else if (s.kDayVR > 3.5) raw -= 6;
        if (s.chgPct >= 1 && s.chgPct <= 7) raw += 8;
        else if (s.chgPct >= -3 && s.chgPct <= 2) raw += 5;
        else raw -= 6;
        if (s.amount >= 3e8) raw += 5;
        if (s.pe > 0 && s.pe <= 40) raw += 4;
        else if (s.pe > 80) raw -= 5;
        if (s.turnover > 15) raw -= 5;
        return clamp(48 + raw * 0.8, 5, 96);
    }

    /**
     * 可执行方案：把「买了能不能赚钱」落到具体价格与动作。
     * 价位由 TradePlan 用本股真实日K 的 ATR14 / 近20日高低 / MA20 逐只算，
     * 不再用「尾盘 +2% 止盈 / -1% 止损」这类全市场统一百分比（那不是量化）。
     * Backtest 的实测结论仍作为背景如实写明，不承诺收益。
     */
    private static String execPlan(Stock s, int idx) {
        if (s.price <= 0) return "";
        if (idx == 10) {
            TradePlan.Plan p = TradePlan.plan(s, 1); // 按波段 10 日量级
            double ma20 = s.kMa20 > 0 ? s.kMa20 : s.price * 0.92;
            return "抢早鱼身：启动第 " + s.wvEarlyDays + " 日（领先信号 " + (int) s.wvEarly
                    + "/100），先小仓在 " + fmt(p.buy, 2) + " 附近试；"
                    + "收盘跌回 MA20 约 " + fmt(ma20, 2) + " 下方连续 2 日视为启动失败离场，"
                    + "或 " + fmt(p.stop, 2) + "(-" + fmt(p.stopPct, 1) + "%) 止损；"
                    + "日后确认鱼身再加，目标 " + fmt(p.target, 2) + "(+" + fmt(p.targetPct, 1)
                    + "%，盈亏比 " + fmt(p.rr, 1) + ":1)；"
                    + "提前介入的代价见回测页「鱼身启动」规则，胜率≠收益。";
        }
        if (idx == 9) {
            TradePlan.Plan p = TradePlan.plan(s, 1); // 鱼身按波段 10 日量级
            double ma5 = s.kMa5 > 0 ? s.kMa5 : s.price * 0.98;
            double ma20 = s.kMa20 > 0 ? s.kMa20 : s.price * 0.92;
            return "吃鱼身：不追单日 >7%，等回踩 MA5 约 " + fmt(ma5, 2) + " 附近进；"
                    + "跌破 MA20 约 " + fmt(ma20, 2) + " 或 " + fmt(p.stop, 2)
                    + "(-" + fmt(p.stopPct, 1) + "%，按本股 " + p.atrSource + " 算) 止损离场，"
                    + "目标 " + fmt(p.target, 2) + "(+" + fmt(p.targetPct, 1) + "%，盈亏比 "
                    + fmt(p.rr, 1) + ":1)；"
                    + "只要「收盘在 MA20 上方 + 回调不破前低」就持有波段；"
                    + "出现乖离 >13%、单日放量加速、周线收阴，按鱼尾处理不接最后一棒。"
                    + "历史鱼身延续率见回测页「鱼身延续」规则，胜率≠收益。";
        }
        TradePlan.Plan p = TradePlan.plan(s, 0); // 短线 3 日量级
        return "执行（价位按本股真实日K 波动逐只算）：尾盘约 " + fmt(p.buy, 2)
                + " 挂回踩单 → " + fmt(p.target, 2) + "(+" + fmt(p.targetPct, 1)
                + "%) 止盈 / " + fmt(p.stop, 2) + "(-" + fmt(p.stopPct, 1)
                + "%) 止损 / 最多 3 日；" + p.atrSource + " " + fmt(p.atr, 2)
                + "%，盈亏比 " + fmt(p.rr, 1) + ":1；胜率≠收益，历史净赚与均净见回测页";
    }

    private static int score(Stock s, int idx) {
        double raw = 0;

        double mr = s.mainRatio();
        if (mr > 8) raw += 14;
        else if (mr > 3) raw += 9;
        else if (mr > 0) raw += 5;
        else if (mr < -5) raw -= 8;

        if (s.volRatio >= 1.5 && s.volRatio <= 4) raw += 11;
        else if (s.volRatio > 4 && s.volRatio <= 8) raw += 6;
        else if (s.volRatio > 8) raw += 1;

        if (s.turnover >= 3 && s.turnover <= 10) raw += 9;
        else if (s.turnover > 10 && s.turnover <= 15) raw += 4;
        else if (s.turnover > 20) raw -= 7;

        if (s.chgPct >= 1 && s.chgPct <= 5) raw += 10;
        else if (s.chgPct > 5 && s.chgPct < 8) raw += 4;
        else if (s.chgPct < 0) raw -= 4;

        if (s.pe > 0 && s.pe <= 25) raw += 8;
        else if (s.pe > 25 && s.pe <= 45) raw += 3;
        else if (s.pe > 80) raw -= 5;
        else if (s.pe <= 0) raw -= 6;

        if (s.amount >= 1e9) raw += 7;
        else if (s.amount >= 3e8) raw += 4;

        if (s.totalCap >= 5e9 && s.totalCap <= 2e11) raw += 4;

        if (s.amplitude > 9) raw -= 4;

        double base = 48;
        if (idx == 4) base = 55;
        if (idx == 5) base = 50;

        int total = (int) Math.round(base + raw * 0.75);
        if (total < 5) total = 5;
        if (total > 96) total = 96;
        return total;
    }

    private static String reasons(Stock s, int idx) {
        if (!s.full) {
            String extra = s.fundOk ? " · 主力 " + signed(s.mainRatio()) + "%（真实资金流补齐）" : "";
            String kextra = s.kOk ? " · 量比 " + fmt(s.volRatio, 2) + "（日K推算）" : "";
            return "换手 " + fmt(s.turnover, 1) + "% · 涨跌 " + signed(s.chgPct) + "%"
                    + " · 振幅 " + fmt(s.amplitude, 1) + "% · PE "
                    + (s.pe > 0 ? fmt(s.pe, 1) : (s.pe < 0 ? "亏损" : "-"))
                    + " · 市值 " + s.capText() + extra + kextra;
        }
        StringBuilder sb = new StringBuilder();
        if (idx == 0) {
            sb.append("超大单 ").append(signed(s.superRatio)).append("%");
            sb.append(" · 主力 ").append(signed(s.mainRatio())).append("%");
            sb.append(" · 涨跌 ").append(signed(s.chgPct)).append("%");
            sb.append(" · 量比 ").append(fmt(s.volRatio, 2));
            sb.append(" · 换手 ").append(fmt(s.turnover, 1)).append("%");
            return sb.toString();
        }
        sb.append("量比 ").append(fmt(s.volRatio, 2));
        sb.append(" · 换手 ").append(fmt(s.turnover, 1)).append("%");
        sb.append(" · 主力 ").append(signed(s.mainRatio())).append("%");
        if (s.pe > 0) sb.append(" · PE ").append(fmt(s.pe, 1));
        else sb.append(" · PE 为负");
        sb.append(" · 市值 ").append(s.capText());
        if (s.chg60 != 0) sb.append(" · 60日 ").append(signed(s.chg60)).append("%");
        return sb.toString();
    }

    private static String advice(Stock s, int sc, int idx, double news, double event, double pulseBoost) {
        if (idx == 10) {
            String w = sc >= 72 ? "早鱼身·强启动" : (sc >= 58 ? "早鱼身·可小仓" : "早鱼身·观察");
            StringBuilder wb = new StringBuilder(w);
            if (s.wvEarlyDays <= 3) wb.append("；启动第 ").append(s.wvEarlyDays).append(" 日,最早一批");
            if (s.wvLead >= 0) wb.append("；实测提前 ").append(s.wvLead).append(" 日");
            if (news >= 4) wb.append("；消息面加分");
            else if (news <= -4) wb.append("；消息面拖累");
            return wb.toString();
        }
        if (idx == 9) {
            // 开头不带空格，让卡片 tag 直接显示「鱼身·…」作为阶段提示
            String w = sc >= 72 ? "鱼身·持续" : (sc >= 58 ? "鱼身·可进场" : "鱼身·观察");
            StringBuilder wb = new StringBuilder(w);
            if (s.wvDays >= 30) wb.append("；已走 ").append(s.wvDays).append(" 日,留意后段");
            if (s.wvDev > 9) wb.append("；乖离偏大,等回踩");
            if (s.wvPull < -10) wb.append("；近期回调略深");
            if (news >= 4) wb.append("；消息面加分");
            else if (news <= -4) wb.append("；消息面拖累");
            return wb.toString();
        }
        String dir;
        if (idx == 0) {
            if (s.pe <= 0) dir = "观望 · 亏损股,资金再好也不碰";
            else if (sc >= 72) dir = "异动 · 大单在进,股价没拉";
            else if (sc >= 58) dir = "疑似异动 · 资金偏强,价格平稳";
            else if (sc >= 45) dir = "中性 · 有资金痕迹,不明显";
            else dir = "观望 · 资金证据不足";
        } else if (s.pe < 0 || s.netProfit < 0) {
            dir = sc >= 60 ? "中性 · 资金面偏强,但公司亏损" : "偏空 · 亏损股,信号不充分";
        } else if (sc >= 72) {
            dir = "偏多 · 量能与资金同步,短线偏强";
        } else if (sc >= 58) {
            dir = "中性偏多 · 信号成立,强度一般";
        } else if (sc >= 45) {
            dir = "中性 · 只作观察";
        } else {
            dir = "偏空 · 信号不充分";
        }
        StringBuilder sb = new StringBuilder(dir);
        if (news >= 4) sb.append("；消息面加分");
        else if (news <= -4) sb.append("；消息面拖累");
        if (event > 0) sb.append("；主题因子通过检验");
        if (pulseBoost > 0) sb.append("；秒级异动捕捉");
        if (s.chgPct >= 7) sb.append("；已接近涨停,追高风险大");
        else if (s.full && s.volRatio > 8) sb.append("；量比过高,可能是情绪脉冲");
        else if (s.turnover > 20) sb.append("；换手过热,筹码不稳");
        else if (s.full && s.chg60 < -25) sb.append("；中期趋势仍在下跌");
        return sb.toString();
    }

    /** 列表旁边的一句话买入依据：赛道 + 量化证据 + 量价证据 */
    private static String basis(Stock s, int idx, NewsSignal.Signal sig,
                               FactorLab.Report rep, double event) {
        StringBuilder sb = new StringBuilder();
        // 鱼身提示放最前面，列表单行省略时也能第一眼看到阶段与持续度
        if (idx == 9) sb.append("【鱼身】已走 ").append(s.wvDays).append(" 日 · 持续度 ")
                .append((int) s.wvScore).append("/100 · 距低点 ").append(signed(s.wvRun))
                .append("% · 回撤 ").append(signed(s.wvPull)).append("% ｜ ");
        if (idx == 10) sb.append("【早鱼身】启动第 ").append(s.wvEarlyDays)
                .append(" 日 · 领先信号 ").append((int) s.wvEarly).append("/100")
                .append(s.wvLead >= 0 ? " · 比鱼身确认提前 " + s.wvLead + " 日" : " · 鱼身尚未确认")
                .append(" ｜ ");
        if (!s.pulseText.isEmpty()) sb.append("【异动】").append(s.pulseText).append(" · ");
        if (!s.sector.isEmpty()) sb.append(s.sector).append(" · ");
        if (sig != null && sig.count > 0 && !s.sector.isEmpty()) {
            double tv = sig.trackValue(s.sector);
            FactorLab.Factor f = rep == null ? null : rep.get(s.sector);
            if (f != null && f.passed) {
                String dir = tv >= 0.3 ? "消息偏多 " : (tv <= -0.3 ? "消息偏空 " : "消息中性 ");
                sb.append(dir).append(String.format(Locale.US, "%+.2f", tv))
                        .append(" · 检验5日胜率")
                        .append(String.format(Locale.US, "%.0f%%", f.win5 * 100))
                        .append("(").append(f.samples).append("次) · ");
            } else {
                sb.append("消息面未计入 · ");
            }
        } else {
            sb.append("消息面无数据 · ");
        }
        if (event > 0) sb.append("主题因子达标 · ");
        if (s.full) {
            sb.append("量比").append(fmt(s.volRatio, 1))
                    .append(" · 主力").append(signed(s.mainRatio())).append("%");
        } else {
            sb.append("换手").append(fmt(s.turnover, 1)).append("%")
                    .append(" · 振幅").append(fmt(s.amplitude, 1)).append("%");
            if (s.fundOk) sb.append(" · 主力").append(signed(s.mainRatio())).append("%(补齐)");
            if (s.kOk) sb.append(" · 60日").append(signed(s.chg60)).append("%(日K)");
        }
        if (idx == 6) sb.append(" · 消息驱动");
        if (idx == 7 && !s.longLine.isEmpty()) sb.append(" ｜ ").append(s.longLine);
        if (idx == 8) sb.append(" ｜ 日K：实体").append(signed(s.kBody)).append("%")
                .append(" · 上影").append(fmt(s.kUpper * 100, 0)).append("%")
                .append(" · MA5/MA20 ").append(s.kMa5 > s.kMa20 ? "多头" : "走平/空头")
                .append(" · 量能比").append(fmt(s.kDayVR, 2));
        return sb.toString();
    }

    private static int clamp(double v, int lo, int hi) {
        int n = (int) Math.round(v);
        return n < lo ? lo : (n > hi ? hi : n);
    }

    private static double clamp(double v, double lo, double hi) {
        return v < lo ? lo : (v > hi ? hi : v);
    }

    private static String fmt(double v, int dot) {
        return String.format(Locale.US, "%." + dot + "f", v);
    }

    private static String signed(double v) {
        return String.format(Locale.US, "%+.1f", v);
    }
}
