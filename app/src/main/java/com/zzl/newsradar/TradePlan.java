package com.zzl.newsradar;

import java.util.Locale;

/**
 * 逐股买卖点：用「本股真实日K 的波动与结构位」算买点 / 止损 / 目标，不再用
 * 全市场统一的「下方 1% 进、-3% 止损、+5% 目标」这类固定模板。
 *
 * 数据来源全部是 MarketLab 用 250 根真实日K 预先算好的字段：
 *   kAtr14  近14日真实波幅 ATR / 收盘价（%）
 *   kAmp20  近20日平均日振幅（%）
 *   kLow20 / kHigh20  近20日最低 / 最高价（结构支撑与压力）
 *   kMa5 / kMa20      5 / 20 日均线
 * 周期（短线3日 / 波段10日 / 中线20日）只给「止损上限」和「目标量级」，
 * 具体百分比由本股波动决定，所以同周期不同票数值不同。
 *
 * 这是波动率自适应的规则计算，不是预测模型，也不承诺收益；限价挂单不保证成交。
 */
public final class TradePlan {

    public static final class Plan {
        public double price;       // 现价
        public double buy;         // 买点（限价挂单参考）
        public double stop;        // 止损价
        public double target;      // 目标价
        public double pullPct;     // 买点相对现价的回踩幅度 %（正数）
        public double stopPct;     // 止损相对买点的幅度 %
        public double targetPct;   // 目标相对买点的幅度 %
        public double rr;          // 盈亏比 = targetPct / stopPct
        public double rawStopPct;  // 被周期上限截断前的止损（由波动+结构位算出）
        public double rawTargetPct;// 被周期量级限幅前的目标（2:1 基准）
        public double atr;         // 采用的波动度量 %
        public String atrSource = "";  // ATR14 / 20日均振幅 / 当日振幅 / 默认假设
        public boolean realK = false;  // 是否用了真实日K 序列
        public String basis = "";      // 计算依据（逐项可解释）
        public String headline = "";   // 一行摘要
    }

    private TradePlan() {
    }

    public static Plan plan(Stock s, int cycleIdx) {
        Plan p = new Plan();
        if (s == null) return p;
        int ci = cycleIdx < 0 || cycleIdx >= TrackStore.STOP.length ? 0 : cycleIdx;
        double maxStop = TrackStore.STOP[ci];       // 周期给出的止损上限（不是固定值）
        double scaleTarget = TrackStore.TARGET[ci]; // 周期给出的目标量级（不是固定值）
        double price = s.price;
        p.price = price;
        if (price <= 0) return p;

        // 1) 波动度量：优先 ATR14（真实日K 序列），逐级降级并如实标注
        double atr;
        if (s.kOk && s.kAtr14 > 0) {
            atr = s.kAtr14;
            p.atrSource = "近14日真实波幅 ATR14（250 根日K）";
            p.realK = true;
        } else if (s.kOk && s.kAmp20 > 0) {
            atr = s.kAmp20;
            p.atrSource = "近20日平均日振幅（真实日K）";
            p.realK = true;
        } else if (s.amplitude > 0) {
            atr = s.amplitude;
            p.atrSource = "当日振幅（未取到本股日K序列，仅近似）";
        } else {
            atr = 2.0;
            p.atrSource = "默认 2.0%（本股无波动数据，仅供参考）";
        }
        atr = clamp(atr, 0.8, 8.0); // A股涨跌停约束下合理区间，避免极端值
        p.atr = atr;

        // 2) 买点：按 ATR 比例回踩，乖离过大时稍深；与 MA5 支撑取更保守（更低）的挂单位，
        //    保留不同票的波动差异，不再一律「下方 1%」，也不把买点抬到贴近现价
        double devAdj = s.wvDev > 9 ? 0.6 : (s.wvDev > 5 ? 0.3 : 0);
        double pull = clamp(0.35 * atr * (1 + devAdj), 0.4, 3.0);
        double buy = price * (1 - pull / 100);
        if (s.kOk && s.kMa5 > 0 && s.kMa5 < price) {
            buy = Math.min(buy, s.kMa5 * 0.995);
        }
        buy = Math.max(buy, price * 0.97); // 挂单最多等 3% 回踩
        p.buy = buy;
        p.pullPct = (price - buy) / price * 100;

        // 3) 止损：1.0×ATR 为主；「近20日低点 / MA20 结构位」只在与波动同量级时参与，
        //    避免结构位动不动就把止损顶到周期上限，又变成全市场统一百分比
        double atrStop = 1.0 * atr;
        double struct = 0;
        if (s.kOk) {
            double lo = Math.min(s.kLow20 > 0 ? s.kLow20 : Double.MAX_VALUE,
                    s.kMa20 > 0 ? s.kMa20 : Double.MAX_VALUE);
            if (lo > 0 && lo < buy) struct = (buy - lo) / buy * 100 * 0.95;
            // 短线按 1×ATR 止损，只有「紧支撑」才让结构位参与；
            // 波段/中线可给结构位更大权重。避免 20 日低点动不动把止损顶到周期上限
            double structCap = (ci == 0 ? 1.5 : 2.5) * atr;
            if (struct > structCap) struct = 0;
        }
        double rawStop = Math.max(atrStop, struct);
        p.rawStopPct = rawStop;
        double stopPct = clamp(rawStop, 0.8, maxStop);
        p.stopPct = stopPct;
        p.stop = buy * (1 - stopPct / 100);

        // 4) 目标：以 2:1 盈亏比为基准，周期量级只给上限、盈亏比给下限（不虚抬盈亏比）；
        //    压力位近则贴压力位但仍保 1.5:1
        double base = 2.0 * stopPct;
        p.rawTargetPct = base;
        double targetPct = clamp(base, 1.5 * stopPct, Math.max(1.5 * stopPct, 1.8 * scaleTarget));
        if (s.kOk && s.kHigh20 > buy) {
            double resist = (s.kHigh20 - buy) / buy * 100;
            if (resist >= 1.5 * stopPct && resist < targetPct * 1.3) {
                targetPct = Math.max(1.5 * stopPct, Math.min(targetPct, resist));
            }
        }
        p.targetPct = targetPct;
        p.target = buy * (1 + targetPct / 100);
        p.rr = stopPct > 0 ? targetPct / stopPct : 0;

        p.headline = String.format(Locale.US,
                "买点 %.2f（回踩 %.1f%%）· 止损 %.2f（-%.1f%%）· 目标 %.2f（+%.1f%%）· 盈亏比 %.1f:1",
                p.buy, p.pullPct, p.stop, p.stopPct, p.target, p.targetPct, p.rr);

        StringBuilder sb = new StringBuilder();
        sb.append("波动度量：").append(p.atrSource).append(" = ").append(String.format(Locale.US, "%.2f", atr)).append("%\n");
        if (s.kOk) {
            sb.append("结构位：近20日低 ").append(f(s.kLow20))
                    .append(" / 高 ").append(f(s.kHigh20))
                    .append(" · MA5 ").append(f(s.kMa5))
                    .append(" · MA20 ").append(f(s.kMa20))
                    .append(" · 20日区间 ").append(String.format(Locale.US, "%.1f", s.kRange20)).append("%\n");
        }
        sb.append("买点 = 现价 - ").append(String.format(Locale.US, "%.2f", p.pullPct)).append("%")
                .append("（0.35×波动").append(devAdj > 0 ? "，乖离偏大回踩加深" : "")
                .append(s.kOk && s.kMa5 > 0 ? "，与 MA5 支撑取更保守挂单位" : "").append("）\n");
        sb.append("止损原始值 = ").append(String.format(Locale.US, "%.2f", rawStop)).append("%")
                .append("（1.0×波动")
                .append(struct > 0 ? "，且不破近20日低/MA20 结构位" : "")
                .append("），").append(rawStop > maxStop + 0.01
                        ? "被本周期上限 " + String.format(Locale.US, "%.0f", maxStop) + "% 截断为 " : "取 ")
                .append(String.format(Locale.US, "%.2f", stopPct)).append("%\n");
        sb.append("目标 = ").append(String.format(Locale.US, "%.2f", targetPct)).append("%")
                .append("（2:1 基准 ").append(String.format(Locale.US, "%.2f", base)).append("%")
                .append("，盈亏比 ").append(String.format(Locale.US, "%.1f", p.rr)).append(":1")
                .append("；周期目标量级 ").append(String.format(Locale.US, "%.0f", scaleTarget))
                .append("% 只给上限，压力位近时贴前高）\n");
        sb.append("数值由本股真实日K 波动与结构位算出，同周期不同票不一样；周期只给上限与量级，不是全市场统一百分比。\n");
        sb.append("限价挂单不保证成交，止损/目标均为参考，不构成收益承诺。");
        p.basis = sb.toString();
        return p;
    }

    /** 详情页区块：标题 + 价位 + 依据 */
    public static String block(Stock s, int cycleIdx) {
        Plan p = plan(s, cycleIdx);
        if (p.price <= 0) return "";
        StringBuilder sb = new StringBuilder();
        sb.append("\n【").append(TrackStore.CYCLE_NAMES[clampIdx(cycleIdx)].trim())
                .append("买卖参考 · 按本股真实日K 波动计算】\n");
        sb.append("买点　　≤ ").append(f(p.buy)).append("（现价下方 ")
                .append(String.format(Locale.US, "%.1f", p.pullPct)).append("%，挂单等回踩）\n");
        sb.append("止损　　").append(f(p.stop)).append("（-")
                .append(String.format(Locale.US, "%.1f", p.stopPct)).append("%）\n");
        sb.append("目标　　").append(f(p.target)).append("（+")
                .append(String.format(Locale.US, "%.1f", p.targetPct)).append("%）\n");
        sb.append("盈亏比　").append(String.format(Locale.US, "%.1f", p.rr)).append(":1\n");
        sb.append("【计算依据】\n").append(p.basis).append("\n");
        return sb.toString();
    }

    /** 策略卡片/可执行方案用的一行摘要 */
    public static String brief(Stock s, int cycleIdx) {
        Plan p = plan(s, cycleIdx);
        return p.price <= 0 ? "" : p.headline;
    }

    private static int clampIdx(int i) {
        return i < 0 || i >= TrackStore.STOP.length ? 0 : i;
    }

    private static double clamp(double v, double lo, double hi) {
        return v < lo ? lo : (v > hi ? hi : v);
    }

    private static String f(double v) {
        return v > 0 ? String.format(Locale.US, "%.2f", v) : "-";
    }
}
