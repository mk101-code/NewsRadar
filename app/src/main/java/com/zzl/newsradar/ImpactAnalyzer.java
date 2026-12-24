package com.zzl.newsradar;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/** 赛道影响分析：把同一赛道的多条新闻聚合成一段可读的判断，全部基于规则统计 */
public final class ImpactAnalyzer {

    private ImpactAnalyzer() {
    }

    public static class Result {
        public String text = "";
        public int total = 0;
        public int policyCount = 0;
        public double avgSentiment = 0;
        public String verdict = "";
    }

    public static Result analyze(String industry, List<NewsItem> items, int windowDays) {
        Result r = new Result();
        long cutoff = System.currentTimeMillis() - windowDays * 86400000L;
        // 传入一级板块名时汇总它下面全部细分赛道，传入细分赛道名时只看该赛道，空串 = 全部总体情况
        List<String> subs = Sector.tracksOfParent(industry);
        boolean parentMode = !subs.isEmpty();
        java.util.Set<String> subSet = new java.util.HashSet<>(subs);
        List<NewsItem> hit = new ArrayList<>();
        for (NewsItem it : items) {
            if (it.tech) continue;   // 科技前沿分组不参与板块/赛道影响分析
            if (it.time > 0 && it.time < cutoff) continue;
            if (industry == null || industry.isEmpty()) {
                hit.add(it);
            } else if (parentMode) {
                for (String s : it.industries) {
                    if (subSet.contains(s)) {
                        hit.add(it);
                        break;
                    }
                }
            } else if (it.industries.contains(industry)) {
                hit.add(it);
            }
        }
        r.total = hit.size();
        if (hit.isEmpty()) {
            r.verdict = "暂无明显信号";
            r.text = "近 " + windowDays + " 天没有抓到与「" + industry + "」直接相关的报道。"
                    + "可能是关键词未覆盖，也可能是该赛道当期确实缺少政策与市场动作。建议点「刷新」联网更新，或延长统计窗口到 60/90 天。";
            return r;
        }

        int cn = 0, us = 0, fo = 0, mixed = 0, policy = 0, pred = 0, auth = 0;
        double sum = 0, weight = 0;

        List<NewsItem> negatives = new ArrayList<>();
        List<NewsItem> positives = new ArrayList<>();
        List<NewsItem> policies = new ArrayList<>();
        List<NewsItem> predictions = new ArrayList<>();

        for (NewsItem it : hit) {
            switch (it.cat) {
                case NewsItem.CAT_CHINA:
                    cn++;
                    break;
                case NewsItem.CAT_US:
                    us++;
                    break;
                case NewsItem.CAT_FOREIGN:
                    fo++;
                    break;
                case NewsItem.CAT_MIXED:
                    mixed++;
                    break;
                default:
                    break;
            }
            if (it.policy) {
                policy++;
                policies.add(it);
            }
            if (it.prediction) {
                pred++;
                predictions.add(it);
            }
            if (it.authority >= 4) auth++;

            double w = it.authority / 5.0 * (it.policy ? 1.5 : 1.0);
            sum += it.sentiment * w;
            weight += w;

            if (it.sentiment <= -1) negatives.add(it);
            if (it.sentiment >= 1) positives.add(it);
        }

        r.policyCount = policy;
        r.avgSentiment = weight > 0 ? sum / weight : 0;
        r.verdict = verdictOf(r.avgSentiment);

        StringBuilder sb = new StringBuilder();
        sb.append("统计窗口：近 ").append(windowDays).append(" 天 ｜ 命中 ").append(hit.size())
                .append(" 条 ｜ 权威源(≥4星) ").append(auth).append(" 条\n");
        sb.append("地域分布：中国 ").append(cn).append(" · 美国 ").append(us)
                .append(" · 中外结合 ").append(mixed + fo).append("\n");  // 国外并入中外结合
        sb.append("属性分布：政策/经济 ").append(policy).append(" 条 ｜ 机构预测 ").append(pred).append(" 条\n");
        sb.append("情绪加权：").append(String.format(Locale.US, "%+.2f", r.avgSentiment))
                .append("（区间 -2 ~ +2，正为利好、负为利空）\n\n");

        sb.append("【一、外部约束】\n");
        List<NewsItem> extList = new ArrayList<>();
        for (NewsItem it : hit) {
            if (it.sentiment <= -1 && (it.cat == NewsItem.CAT_US || it.cat == NewsItem.CAT_FOREIGN
                    || it.cat == NewsItem.CAT_MIXED)) {
                extList.add(it);
            }
        }
        List<NewsItem> cnNeg = new ArrayList<>();
        for (NewsItem it : hit) {
            if (it.sentiment <= -1 && it.cat == NewsItem.CAT_CHINA) cnNeg.add(it);
        }
        if (extList.isEmpty()) {
            sb.append("窗口内没有出现指向该赛道的明显外部负面信号。\n");
        } else {
            sb.append("与「").append(industry).append("」相关、来自境外且带负面含义的报道 ")
                    .append(extList.size()).append(" 条，集中在下列事件：\n");
            appendList(sb, top(extList, 3));
            sb.append("传导路径通常是：海外规则或需求变化 → 出口与供应链成本抬升 → 国内相关企业的订单、毛利承压。\n");
        }
        if (!cnNeg.isEmpty()) {
            sb.append("国内层面另有 ").append(cnNeg.size()).append(" 条负面报道，例如：")
                    .append(cnNeg.get(0).title).append("\n");
        }

        sb.append("\n【二、国内政策与经济面】\n");
        List<NewsItem> cnPolicy = new ArrayList<>();
        for (NewsItem it : policies) {
            if (it.cat == NewsItem.CAT_CHINA || it.cat == NewsItem.CAT_MIXED) cnPolicy.add(it);
        }
        if (cnPolicy.isEmpty()) {
            sb.append("窗口内未抓到直接指向该赛道的国内政策文件或经济数据。\n");
        } else {
            sb.append("政策/经济类报道 ").append(cnPolicy.size()).append(" 条，代表性口径：\n");
            appendList(sb, top(cnPolicy, 3));
            sb.append("关注点：财政与产业政策是否落到补贴、专项债、采购目录、准入放宽这些可执行环节。\n");
        }

        sb.append("\n【三、机构预测与预期】\n");
        if (predictions.isEmpty()) {
            sb.append("窗口内没有明显的机构预测类报道，市场预期尚未形成一致方向。\n");
        } else {
            appendList(sb, top(predictions, 3));
        }

        sb.append("\n【四、综合判断】\n");
        if (hit.size() < 5) {
            sb.append("（样本较少，仅 ").append(hit.size()).append(" 条，以下判断置信度低，仅供参考）\n");
        }
        sb.append(r.verdict).append("\n");
        if (!positives.isEmpty()) {
            sb.append("偏多线索 ").append(positives.size()).append(" 条，例如：")
                    .append(positives.get(0).title).append("\n");
        }
        // 板块级只给总体概览：细分赛道条数与情绪分布，不展开各自的完整分析（点细分才看详情）
        if (parentMode) appendTrackOverview(sb, industry, subs, hit);

        sb.append("\n说明：以上由本地关键词规则统计生成，不含大模型推理，仅做信息聚合与方向性提示，不构成投资建议。");

        r.text = sb.toString();
        return r;
    }

    private static String verdictOf(double s) {
        if (s <= -0.8) {
            return "外部约束明显占上风。该赛道短期景气与估值承压概率较大，重点观察国内对冲政策（补贴、国产替代、出口转内销）能否落地。";
        }
        if (s <= -0.2) {
            return "偏空信号居多。外部扰动仍在传导，但尚未形成系统性冲击，建议跟踪 1～2 个季度的高频数据（订单、出口额、价格）验证。";
        }
        if (s < 0.2) {
            return "多空交织、方向不明。政策面与外部压力大体对冲，此时更应看具体细分环节的订单与库存，而不是整体情绪。";
        }
        if (s < 0.8) {
            return "偏多信号增多。政策支持与需求修复同时出现，赛道处于边际改善阶段，但仍需确认盈利端是否跟上。";
        }
        return "利好相对集中。政策与需求共振，短期景气度上行概率较高，注意交易拥挤与预期透支风险。";
    }

    /** 板块汇总里的细分赛道分布：只给条数与平均情绪，详情要点上方细分赛道 */
    private static void appendTrackOverview(StringBuilder sb, String parent,
                                            List<String> subs, List<NewsItem> hit) {
        final java.util.Map<String, Integer> cnt = new java.util.HashMap<>();
        final java.util.Map<String, Double> sen = new java.util.HashMap<>();
        for (String s : subs) {
            cnt.put(s, 0);
            sen.put(s, 0.0);
        }
        for (NewsItem it : hit) {
            for (String s : it.industries) {
                if (!cnt.containsKey(s)) continue;
                cnt.put(s, cnt.get(s) + 1);
                sen.put(s, sen.get(s) + it.sentiment);
            }
        }
        List<String> order = new ArrayList<>(subs);
        java.util.Collections.sort(order, new java.util.Comparator<String>() {
            @Override
            public int compare(String a, String b) {
                int d = cnt.get(b) - cnt.get(a);
                return d != 0 ? d : a.compareTo(b);
            }
        });
        sb.append("\n\n【五、").append(parent).append(" · 细分赛道分布（总体概览）】\n");
        int shown = 0;
        for (String s : order) {
            int n = cnt.get(s);
            if (n > 0) {
                double avg = sen.get(s) / n;
                sb.append("· ").append(s).append("：").append(n).append(" 条 · 情绪 ")
                        .append(String.format(Locale.US, "%+.2f", avg)).append("\n");
                shown++;
            }
            if (shown >= 10) break;
        }
        if (shown == 0) sb.append("窗口内没有细分赛道命中，板块整体信号较弱。\n");
        sb.append("共 ").append(subs.size()).append(" 个细分赛道；点上方细分赛道，才展开该赛道的完整影响分析。\n");
    }

    private static List<NewsItem> top(List<NewsItem> src, int n) {
        List<NewsItem> out = new ArrayList<>();
        for (NewsItem it : src) {
            out.add(it);
            if (out.size() >= n) break;
        }
        return out;
    }

    private static void appendList(StringBuilder sb, List<NewsItem> items) {
        SimpleDateFormat f = new SimpleDateFormat("MM-dd", Locale.CHINA);
        for (NewsItem it : items) {
            sb.append("· ").append(it.time > 0 ? f.format(new Date(it.time)) : "日期未知")
                    .append("  [").append(it.source).append("]  ").append(it.title).append("\n");
        }
    }
}
