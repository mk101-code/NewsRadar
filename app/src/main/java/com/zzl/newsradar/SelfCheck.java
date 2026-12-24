package com.zzl.newsradar;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 回测自检：把「它自己」的规则胜率对照目标，找出问题、自动换到当前最优规则、
 * 不达标时给出可执行的改进提示。目标 90% 是努力方向，不是承诺，也不允许靠造假达成。
 */
public final class SelfCheck {

    public static final double TARGET = 0.90;

    public static class Report {
        public int bestRule = 0;
        public double bestWin5 = 0;
        public double bestWin1 = 0;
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
            double rate = x.win5Rate();
            rank.append(String.format(Locale.US, "  %s：5日 %.1f%%（%d 次）· 次日 %.1f%% · 均收 %+.2f%%\n",
                    Backtest.RULES[i], rate * 100, x.n5, x.win1Rate() * 100, x.avg5));
            // 样本太少的规则不参与「最优」评选，避免 3 次里 3 次上涨被当成 100%
            double score = (x.n5 >= 20 ? rate : 0) + Math.max(-0.05, Math.min(0.05, x.avg5 / 100.0));
            if (x.n5 < 20) score -= 1;
            if (score > bestScore) {
                bestScore = score;
                best = i;
            }
        }
        if (best < 0) best = 0;
        Backtest.Result b = rs[best];
        r.bestRule = best;
        r.bestWin5 = b.win5Rate();
        r.bestWin1 = b.win1Rate();
        r.bestSamples = b.n5;
        r.reached = r.bestSamples >= 20 && r.bestWin5 >= TARGET;
        r.tighten = !r.reached;

        // ---- 问题诊断
        if (b.stocks < 15) r.issues.add("可用日 K 样本仅 " + b.stocks + " 只，统计不可靠（接口限流或数据源不稳）");
        if (b.n5 < 20) r.issues.add("5 日样本仅 " + b.n5 + " 次，达不到最小置信样本 20");
        if (b.n5 >= 20 && b.avg5 <= 0) r.issues.add("平均 5 日收益 " + String.format(Locale.US, "%+.2f", b.avg5) + "%，规则没有正期望");
        if (b.n5 >= 20 && b.win1Rate() < 0.45) r.issues.add("次日胜率 " + pct(b.win1Rate()) + " 偏低，入场点偏追高");
        if (b.signals > 0 && b.signals / Math.max(1, b.stocks) > 30) r.issues.add("单股平均触发 " + (b.signals / Math.max(1, b.stocks)) + " 次，规则过松、信号泛滥");
        if (b.signals == 0) r.issues.add("该规则在这批历史上一次都没触发，需要放宽或换规则");
        if (r.bestWin5 < TARGET) r.issues.add("最优规则 5 日胜率 " + pct(r.bestWin5)
                + "，距 " + pct(TARGET) + " 目标差 " + String.format(Locale.US, "%.1f", (TARGET - r.bestWin5) * 100) + " 个百分点");
        if (r.issues.isEmpty()) r.issues.add("未发现明显结构性问题，但 90% 属于极高目标，需持续跟踪");

        // ---- 自动换方式
        StringBuilder adj = new StringBuilder();
        adj.append("已自动切换参照规则为「").append(Backtest.RULES[best]).append("」");
        if (r.tighten) adj.append("，并开启保守模式：综合评分门槛 55→66 分、剔除当日涨超 5% 与消息明确偏空的票");
        else adj.append("，并关闭保守模式（当前达标）");

        // ---- 改进提示（给用户改算法用）
        if (b.n5 < 20 || b.stocks < 15) r.hints.add("提高回测页的「样本股票数」到 60，或换网络后重试；优先保证日 K 成功率（MarketLab.lastKOk/lastKFail）");
        if (b.avg5 <= 0) r.hints.add("检查 Backtest.hit 的规则定义与 StockStrategy.score 的权重，考虑在入场条件里加「MA20>MA60」「主力净额为正」");
        if (b.win1Rate() < 0.45) r.hints.add("收紧 StockStrategy.basicOk 的涨跌停过滤与追高阈值，参考 FocusLab 的追高扣分");
        if (r.bestWin5 < 0.7) r.hints.add("当前最优规则本身偏弱：建议把消息面/赛道因子（NewsSignal + FactorLab）纳入入场，而不是只靠量价");
        if (r.bestWin5 < TARGET) r.hints.add("90% 胜率在 A 股短线里属于极高目标：统计口径是「上涨概率」而非净收益，且未扣成本、含幸存者偏差；不要为凑数字放宽到无信号");
        r.hints.add("改算法入口：StockStrategy.java（条件/权重）、Backtest.java（规则定义）、MarketLab.java（真实字段补齐）");

        StringBuilder sb = new StringBuilder();
        sb.append("【回测自检汇报】\n\n");
        sb.append("目标：选股后胜率 ").append(pct(TARGET)).append("（努力方向，不承诺）\n");
        sb.append("当前最优：").append(Backtest.RULES[best]).append(" · 5 日 ")
                .append(pct(r.bestWin5)).append("（").append(b.win5).append("/").append(b.n5).append("）")
                .append(" · 次日 ").append(pct(r.bestWin1)).append(" · 平均 5 日 ")
                .append(String.format(Locale.US, "%+.2f%%", b.avg5)).append("\n");
        sb.append("样本：").append(b.stocks).append(" 只股票 · 区间 ").append(b.range).append("\n\n");
        sb.append("四条规则对照：\n").append(rank).append("\n");
        sb.append("【发现的问题】\n");
        for (String s : r.issues) sb.append("· ").append(s).append("\n");
        sb.append("\n【它自己做的调整】\n").append(adj).append("\n");
        sb.append("\n【给你的改进提示】\n");
        for (String s : r.hints) sb.append("· ").append(s).append("\n");
        if (r.reached) sb.append("\n✅ 本次达标；继续保持并按天复核。");
        else sb.append("\n⚠ 未达标：已收紧候选，宁可少推票也不虚增胜率。");

        r.text = sb.toString();
        r.brief = (r.reached ? "达标 " : "未达标 ") + pct(r.bestWin5)
                + " · 已切到「" + Backtest.RULES[best] + "」"
                + (r.tighten ? " · 保守模式已开" : "");
        return r;
    }

    private static String pct(double v) {
        return String.format(Locale.US, "%.1f%%", v * 100);
    }
}
