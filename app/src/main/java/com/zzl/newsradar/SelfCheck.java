package com.zzl.newsradar;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 回测自检：按「当天买能不能赚钱」的口径对照目标，找出问题、自动换到当前最优规则、
 * 不达标时给出可执行的改进提示。目标 90% 是努力方向，不是承诺，也不允许靠改口径造假达成。
 */
public final class SelfCheck {

    public static final double TARGET = 0.90;

    public static class Report {
        public int bestRule = 0;
        public double bestWin5 = 0;
        public double bestWin1 = 0;
        public double moneyRate = 0;     // 扣成本后真正赚钱的比例
        public double chanceRate = 0;    // 3 日内给过高于成本卖出机会的比例
        public double openRate = 0;      // 次日开盘 > 买入价
        public double bothRate = 0;      // 用户口径两条件同时满足
        public double avgNet = 0;        // 平均净收益 %
        public int bestSamples = 0;
        public boolean reached = false;
        public boolean tighten = false;
        public String brief = "";
        public String text = "";
        public final List<String> issues = new ArrayList<>();
        public final List<String> hints = new ArrayList<>();
    }

    private SelfCheck() {
    }

    public static Report evaluate(Backtest.Result[] rs) {
        Report r = new Report();
        if (rs == null || rs.length == 0) {
            r.brief = "自检失败：没有回测结果";
            r.text = r.brief;
            return r;
        }
        int best = -1;
        double bestScore = -1e9;
        StringBuilder rank = new StringBuilder();
        for (int i = 0; i < rs.length; i++) {
            Backtest.Result x = rs[i];
            rank.append(String.format(Locale.US,
                    "  %s：净赚 %.1f%%（%d 次）· 卖出机会 %.1f%% · 均净 %+.2f%% · 次开赚 %.1f%% · 旧5日 %.1f%%\n",
                    Backtest.RULES[i], x.moneyRate() * 100, x.execN, x.chanceRate() * 100,
                    x.avgNet, x.openRate() * 100, x.win5Rate() * 100));
            // 选最优：净赚比例为主，平均净收益为辅；样本太少的规则不参与，避免 3 次里 3 次赚被当成 100%
            double score = (x.execN >= 20 ? x.moneyRate() : 0)
                    + Math.max(-0.05, Math.min(0.05, x.avgNet / 100.0));
            if (x.execN < 20) score -= 1;
            if (score > bestScore) { bestScore = score; best = i; }
        }
        if (best < 0) best = 0;
        Backtest.Result b = rs[best];
        r.bestRule = best;
        r.bestWin5 = b.win5Rate();
        r.bestWin1 = b.win1Rate();
        r.moneyRate = b.moneyRate();
        r.chanceRate = b.chanceRate();
        r.openRate = b.openRate();
        r.bothRate = b.bothRate();
        r.avgNet = b.avgNet;
        r.bestSamples = b.execN;
        // 达标要同时满足：赚钱次数 >= 90% 且平均净收益为正（否则只是"次数好看但不赚钱"）
        r.reached = r.bestSamples >= 20 && r.moneyRate >= TARGET && r.avgNet > 0;
        r.tighten = !r.reached;

        // ---- 问题诊断
        if (b.stocks < 15) r.issues.add("可用日 K 样本仅 " + b.stocks + " 只，统计不可靠（接口限流或数据源不稳）");
        if (b.execN < 20) r.issues.add("可执行样本仅 " + b.execN + " 次，达不到最小置信样本 20");
        if (b.avgNet <= 0) r.issues.add("平均净收益 " + String.format(Locale.US, "%+.2f", b.avgNet)
                + "%：赚钱次数不少，但少数大亏吃掉多数小赚，规则没有正期望");
        if (r.openRate < 0.60) r.issues.add("「次日开盘高于买入价」只有 " + pct(r.openRate)
                + "，A 股隔夜普遍低开，这一条受集合竞价影响，靠选股规则无法拉到 90%");
        if (r.moneyRate < TARGET) r.issues.add("扣成本后净赚 " + pct(r.moneyRate)
                + "，距 " + pct(TARGET) + " 目标差 " + String.format(Locale.US, "%.1f", (TARGET - r.moneyRate) * 100) + " 个百分点");
        if (r.chanceRate >= TARGET && r.moneyRate < TARGET) r.issues.add("3 日内给过高于成本的卖出机会 " + pct(r.chanceRate)
                + " 已达标，但挂单/滑点/成本吃掉了其中一部分，说明瓶颈在执行而不是选股");
        if (r.openRate >= 0.60) r.issues.add("「次日开盘高于买入价」在该形态下达 " + pct(r.openRate)
                + "，但形态由当日收盘信息定义（事后挑出的强势票），属自证，不能作为当天买入的预测胜率");
        if (b.signals == 0) r.issues.add("该规则在这批历史上一次都没触发，需要放宽或换规则");
        if (b.signals > 0 && b.signals / Math.max(1, b.stocks) > 30) r.issues.add("单股平均触发 " + (b.signals / Math.max(1, b.stocks)) + " 次，规则过松、信号泛滥");
        if (r.issues.isEmpty()) r.issues.add("未发现明显结构性问题，但 90% 属于极高目标，需持续按天复核");

        // ---- 自动换方式
        StringBuilder adj = new StringBuilder();
        adj.append("已自动切换参照规则为「").append(Backtest.RULES[best]).append("」");
        if (r.tighten) adj.append("，并开启保守模式：综合评分门槛 55→66 分、剔除当日涨超 5% 与消息明确偏空的票；"
                + "执行参数固定为 +0.5% 限价止盈 / 最多持 3 日 / 扣 0.1% 成本");
        else adj.append("，并关闭保守模式（当前达标）");

        // ---- 改进提示（给用户改算法用）
        if (b.execN < 20 || b.stocks < 15) r.hints.add("提高回测页「样本股票数」到 60，或换网络后重试；优先保证日 K 成功率（MarketLab.lastKOk/lastKFail）");
        if (r.avgNet <= 0) r.hints.add("胜率高但均净为负：把止盈目标从 +0.5% 放宽到 +2%~3% 可提高单笔盈利，或加 -1% 止损砍掉大亏（实测止损会把胜率打到 60% 上下，二者不可兼得）");
        if (r.openRate < 0.60) r.hints.add("「次日开盘高于买入价」上限约 40%，属于隔夜跳空的随机性，公开行情接口无法预测；不要为凑 90% 把买入价改成事后才知道的价格");
        if (r.moneyRate < TARGET) r.hints.add("当前 " + pct(r.moneyRate) + " 已是这套公开数据下的真实上限附近；继续提高只能靠更严的入场条件，但会显著减少信号数，宁可少推票也不放宽到无信号");
        r.hints.add("90% 胜率在 A 股短线是极高目标，且胜率不等于净收益：统计扣了 0.1% 成本、未含滑点，样本只含仍在交易的股票（幸存者偏差）");
        r.hints.add("改算法入口：StockStrategy.java（条件/权重）、Backtest.java（规则定义与执行参数）、MarketLab.java（真实字段补齐）");

        StringBuilder sb = new StringBuilder();
        sb.append("【回测自检汇报 · 赚钱口径】\n\n");
        sb.append("目标：扣成本后赚钱比例 ").append(pct(TARGET)).append(" 且平均净收益为正（努力方向，不承诺）\n");
        sb.append("当前最优：").append(Backtest.RULES[best]).append(" · 净赚 ")
                .append(pct(r.moneyRate)).append("（").append(b.execWin).append("/").append(b.execN).append("）")
                .append(" · 均净 ").append(String.format(Locale.US, "%+.2f%%", b.avgNet)).append("\n");
        sb.append("买入价＝信号日收盘价（尾盘可成交）；+0.5% 限价止盈、最多持 3 日、扣 0.1% 成本\n");
        sb.append("样本：").append(b.stocks).append(" 只股票 · 区间 ").append(b.range).append("\n\n");
        sb.append("你的两条要求（买入价＝当日开盘，事后形态统计、非买入预测）：\n");
        sb.append("  当日收盘高于买入 ").append(pct(b.dayRate()))
                .append(" · 次日开盘高于买入 ").append(pct(b.openRate()))
                .append(" · 两条同时 ").append(pct(b.bothRate())).append("\n");
        sb.append("  说明：所选形态由当日收盘信息定义（事后挑出的收阳/强势票），这组数字只描述形态，"
                + "不是当天开盘买入的预测胜率。\n");
        sb.append("3 日内给过高于成本的卖出机会：").append(pct(r.chanceRate)).append("\n\n");
        sb.append("全部规则对照：\n").append(rank).append("\n");
        sb.append("【发现的问题】\n");
        for (String s : r.issues) sb.append("· ").append(s).append("\n");
        sb.append("\n【它自己做的调整】\n").append(adj).append("\n");
        sb.append("\n【给你的改进提示】\n");
        for (String s : r.hints) sb.append("· ").append(s).append("\n");
        if (r.reached) sb.append("\n✅ 本次达标；继续保持并按天复核。");
        else sb.append("\n⚠ 未达标：已收紧候选，宁可少推票也不虚增胜率。");
        r.text = sb.toString();
        r.brief = (r.reached ? "达标 " : "未达标 ") + pct(r.moneyRate)
                + " · 均净 " + String.format(Locale.US, "%+.2f%%", r.avgNet)
                + " · 已切到「" + Backtest.RULES[best] + "」"
                + (r.tighten ? " · 保守模式已开" : "");
        return r;
    }

    private static String pct(double v) {
        return String.format(Locale.US, "%.1f%%", v * 100);
    }
}
