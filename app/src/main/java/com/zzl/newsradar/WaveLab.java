package com.zzl.newsradar;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 板块级「持续波段」聚合：把 MarketLab 用真实日 K 算出的个股鱼身阶段，
 * 按细分赛道汇总，找出像「机器人」那种整个赛道一起走出持续行情的情况。
 * 只统计已补齐真实日K 的个股（kOk），不额外联网、不用未来数据。
 */
public final class WaveLab {

    /** 板块持续行情门槛：≥3 只鱼身、鱼身/日K覆盖 ≥30%、平均持续度 ≥55 */
    public static final int MIN_BODIES = 3;
    public static final double MIN_RATIO = 0.30;
    public static final double MIN_SCORE = 55;

    public static final class Band {
        public String track = "";
        public String parent = "";
        public int covered;      // 该赛道有真实日K 的个股数
        public int bodies;       // 其中处于鱼身阶段的只数
        public int tails;        // 已进入鱼尾（赶顶/衰竭）的只数
        public double ratio;     // bodies / covered
        public double avgScore;  // 鱼身股平均持续度
        public double avgRun;    // 鱼身股平均距阶段低点涨幅 %
        public double avgDays;   // 鱼身股平均已走交易日数
        public String leaders = "";   // 持续度最高的 3 只
        public boolean sustained;     // 是否板块级持续行情

        public String line() {
            return bodies + " 只鱼身 / 日K覆盖 " + covered + " 只 · 占比 "
                    + String.format(Locale.US, "%.0f%%", ratio * 100)
                    + " · 平均持续度 " + (int) avgScore + "/100"
                    + " · 平均已走 " + (int) avgDays + " 日 · 平均距低点 "
                    + String.format(Locale.US, "%+.1f", avgRun) + "%"
                    + (tails > 0 ? " · 鱼尾 " + tails + " 只" : "");
        }
    }

    private WaveLab() {
    }

    public static List<Band> scan(List<Stock> all) {
        Map<String, Band> map = new LinkedHashMap<>();
        if (all == null) return new ArrayList<>();
        for (Stock s : all) {
            if (!s.kOk) continue;
            String t = Sector.sectorOf(s);
            if (t.isEmpty()) continue;
            Band b = map.get(t);
            if (b == null) {
                b = new Band();
                b.track = t;
                b.parent = Sector.parentOf(t);
                map.put(t, b);
            }
            b.covered++;
            if (s.wvPhase == 2) {
                b.bodies++;
                b.avgScore += s.wvScore;
                b.avgRun += s.wvRun;
                b.avgDays += s.wvDays;
            } else if (s.wvPhase == 3) b.tails++;
        }
        // 代表股：每个赛道按持续度取鱼身股前 3
        Map<String, List<Stock>> byTrack = new LinkedHashMap<>();
        for (Stock s : all) {
            if (!s.kOk || s.wvPhase != 2) continue;
            String t = Sector.sectorOf(s);
            if (t.isEmpty()) continue;
            byTrack.computeIfAbsent(t, x -> new ArrayList<>()).add(s);
        }
        List<Band> out = new ArrayList<>();
        for (Band b : map.values()) {
            if (b.bodies > 0) {
                b.avgScore /= b.bodies;
                b.avgRun /= b.bodies;
                b.avgDays /= b.bodies;
            }
            b.ratio = b.covered > 0 ? (double) b.bodies / b.covered : 0;
            b.sustained = b.bodies >= MIN_BODIES && b.ratio >= MIN_RATIO && b.avgScore >= MIN_SCORE;
            List<Stock> l = byTrack.get(b.track);
            if (l != null) {
                Collections.sort(l, new Comparator<Stock>() {
                    @Override
                    public int compare(Stock a, Stock c) {
                        return Double.compare(c.wvScore, a.wvScore);
                    }
                });
                StringBuilder sb = new StringBuilder();
                for (int i = 0; i < Math.min(3, l.size()); i++) {
                    if (i > 0) sb.append(" · ");
                    sb.append(l.get(i).name).append("(").append((int) l.get(i).wvScore).append(")");
                }
                b.leaders = sb.toString();
            }
            out.add(b);
        }
        Collections.sort(out, new Comparator<Band>() {
            @Override
            public int compare(Band a, Band c) {
                if (a.sustained != c.sustained) return a.sustained ? -1 : 1;
                if (a.bodies != c.bodies) return c.bodies - a.bodies;
                return Double.compare(c.avgScore, a.avgScore);
            }
        });
        return out;
    }

    /** 状态行一行提示：优先展示板块级持续行情 */
    public static String hint(List<Band> bands) {
        if (bands == null || bands.isEmpty()) return "持续波段：等待日K 补齐…";
        int sustained = 0, bodies = 0, covered = 0;
        List<String> names = new ArrayList<>();
        for (Band b : bands) {
            bodies += b.bodies;
            covered += b.covered;
            if (b.sustained) {
                sustained++;
                if (names.size() < 2) names.add(b.track);
            }
        }
        if (sustained == 0) {
            return "持续波段：全市场 " + bodies + " 只鱼身 / 日K覆盖 " + covered
                    + " 只，暂无板块级持续行情 · 点开看赛道分布";
        }
        StringBuilder sb = new StringBuilder("持续波段：").append(sustained).append(" 个赛道走出持续行情（");
        for (int i = 0; i < names.size(); i++) {
            if (i > 0) sb.append("、");
            sb.append(names.get(i));
        }
        sb.append("）· 共 ").append(bodies).append(" 只鱼身 · 点开看榜 / 吃鱼身");
        return sb.toString();
    }

    /** 判据说明，放在榜单头部 */
    public static String intro() {
        return "鱼身 = 用真实日K 判出的「持续波段主升段」：中期均线多头且 MA20 上行、"
                + "从阶段低点已涨 12%~75%、走了 8~60 个交易日、近 20 日多在 MA20 上方、"
                + "回调浅、涨放量跌缩量，且乖离/加速/量能都还没到赶顶（鱼尾）。\n"
                + "板块持续行情门槛：同赛道 ≥3 只鱼身、占日K覆盖 ≥30%、平均持续度 ≥55。\n"
                + "点某个赛道 = 直接切到「波段鱼身」策略看该赛道的鱼身股；鱼头/鱼尾不选。\n"
                + "注意：鱼身是「持有波段」而非 3 日短线。回测页「鱼身延续」用真实历史日 K 给出后续 5/10 日延续率与扣成本净赚，"
                + "不要把 3 日止盈口径的净赚比例当成鱼身胜率，也不要把板块持续行情误解为预测。";
    }

    /** 给个股写板块级提示，供详情弹窗显示 */
    public static Map<String, String> trackHints(List<Band> bands) {
        Map<String, String> m = new LinkedHashMap<>();
        for (Band b : bands) {
            if (b.sustained) m.put(b.track, "所属赛道处于板块级持续波段：" + b.line());
        }
        return m;
    }
}
