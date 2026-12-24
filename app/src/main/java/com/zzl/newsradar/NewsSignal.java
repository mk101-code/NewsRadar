package com.zzl.newsradar;

import android.content.Context;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 把资讯页已经抓到的真实新闻，转成选股算法能用的"消息面信号"。
 * 时间衰减 + 权威度 + 政策权重，按细分赛道聚合偏多偏空；不联网、不编造新闻。
 */
public final class NewsSignal {

    public static final class TrackSignal {
        public String name = "";
        public double value = 0;      // 加权情绪 -2 ~ +2
        public int count = 0;         // 命中新闻条数
        public long newest = 0;
        public String sample = "";    // 一条代表性标题
    }

    public static final class Signal {
        public double overall = 0;                 // 全市场消息面 -2 ~ +2
        public int count = 0;                     // 采用的新闻条数
        public long newest = 0;                   // 最新一条新闻时间
        public int windowDays = 3;
        public final Map<String, Double> track = new HashMap<>();
        public final Map<String, Integer> trackCount = new HashMap<>();
        public final List<TrackSignal> tracks = new ArrayList<>();

        public double trackValue(String name) {
            Double v = track.get(name);
            return v == null ? 0 : v;
        }

        public int trackCountOf(String name) {
            Integer n = trackCount.get(name);
            return n == null ? 0 : n;
        }

        public String verdict() {
            if (count == 0) return "无消息面数据";
            if (overall <= -0.6) return "明显偏空";
            if (overall <= -0.15) return "偏空";
            if (overall < 0.15) return "中性";
            if (overall < 0.6) return "偏多";
            return "明显偏多";
        }

        public String brief() {
            if (count == 0) return "消息面：暂无可用新闻（去资讯页刷新）";
            StringBuilder sb = new StringBuilder();
            sb.append("消息面 ").append(verdict())
                    .append(String.format(Locale.US, "(%+.2f)", overall))
                    .append(" · 近").append(windowDays).append("天 ").append(count).append(" 条");
            if (!tracks.isEmpty()) {
                TrackSignal t = tracks.get(0);
                sb.append(" · 最强赛道 ").append(t.name)
                        .append(String.format(Locale.US, "(%+.2f/%d条)", t.value, t.count));
            }
            return sb.toString();
        }
    }

    private NewsSignal() {
    }

    /** 从本地新闻缓存构建信号；缓存不存在时返回 count=0 的空信号 */
    public static Signal build(Context ctx, int windowDays) {
        List<NewsItem> items = NewsRepository.loadCache(ctx);
        for (NewsItem it : items) Classifier.classify(it);
        return from(items, windowDays);
    }

    public static Signal from(List<NewsItem> items, int windowDays) {
        Signal sig = new Signal();
        sig.windowDays = windowDays;
        long now = System.currentTimeMillis();
        long cutoff = now - windowDays * 86400000L;
        long maxTime = now + 3600000L;

        final Map<String, double[]> acc = new HashMap<>();   // name -> [sum, weight, newest]
        final Map<String, Integer> realCount = new HashMap<>();
        final Map<String, String> sample = new HashMap<>();
        double totalSum = 0, totalWeight = 0;

        for (NewsItem it : items) {
            // 科技前沿分组只用于浏览：纯研究/极客内容不进入消息面信号，不参与选股打分
            if (it.tech) continue;
            if (it.time <= 0 || it.time < cutoff || it.time > maxTime) continue;
            double ageDays = (now - it.time) / 86400000.0;
            double decay = Math.pow(0.5, ageDays / 2.0);    // 半衰期 2 天
            double w = it.authority / 5.0 * (it.policy ? 1.5 : 1.0) * decay;
            if (w <= 0) continue;
            sig.count++;
            if (it.time > sig.newest) sig.newest = it.time;
            totalSum += it.sentiment * w;
            totalWeight += w;

            List<String> names = it.industries;
            if (names == null || names.isEmpty()) continue;
            // 一条新闻命中多个赛道时按命中数分摊，避免反复放大同一条消息
            double share = 1.0 / names.size();
            for (String n : names) {
                double[] a = acc.get(n);
                if (a == null) {
                    a = new double[]{0, 0, 0};
                    acc.put(n, a);
                }
                a[0] += it.sentiment * w * share;
                a[1] += w * share;
                if (it.time > a[2]) a[2] = it.time;
                Integer rc = realCount.get(n);
                realCount.put(n, rc == null ? 1 : rc + 1);
                if (!sample.containsKey(n)) sample.put(n, it.title);
            }
        }

        sig.overall = totalWeight > 0 ? clamp(totalSum / totalWeight, -2, 2) : 0;
        for (Map.Entry<String, double[]> e : acc.entrySet()) {
            double[] a = e.getValue();
            if (a[1] <= 0) continue;
            TrackSignal t = new TrackSignal();
            t.name = e.getKey();
            t.value = clamp(a[0] / a[1], -2, 2);
            t.count = realCount.get(e.getKey()) == null ? 1 : realCount.get(e.getKey());
            t.newest = (long) a[2];
            t.sample = sample.get(t.name) == null ? "" : sample.get(t.name);
            sig.tracks.add(t);
            sig.track.put(t.name, t.value);
            sig.trackCount.put(t.name, t.count);
        }
        Collections.sort(sig.tracks, new Comparator<TrackSignal>() {
            @Override
            public int compare(TrackSignal a, TrackSignal b) {
                double ka = Math.abs(a.value) * Math.log(1 + a.count);
                double kb = Math.abs(b.value) * Math.log(1 + b.count);
                return Double.compare(kb, ka);
            }
        });
        return sig;
    }

    /** 供详情页展示：信号窗口与最新新闻时间 */
    public static String detail(Signal sig) {
        StringBuilder sb = new StringBuilder();
        sb.append("统计窗口 近 ").append(sig.windowDays).append(" 天 · 采用 ").append(sig.count)
                .append(" 条联网新闻\n");
        if (sig.newest > 0) {
            sb.append("最新一条 ").append(new SimpleDateFormat("MM-dd HH:mm", Locale.CHINA)
                    .format(new Date(sig.newest))).append("\n");
        }
        if (sig.count == 0) {
            sb.append("没有可用于选股的消息面数据，新闻因子不会参与打分。\n");
            return sb.toString();
        }
        sb.append("全市场加权情绪 ").append(String.format(Locale.US, "%+.2f", sig.overall))
                .append("（-2 最空 ~ +2 最多）\n\n【细分赛道信号】\n");
        int n = 0;
        for (TrackSignal t : sig.tracks) {
            if (n++ >= 10) break;
            sb.append("· ").append(t.name).append(" ")
                    .append(String.format(Locale.US, "%+.2f", t.value))
                    .append("（").append(t.count).append(" 条）")
                    .append(t.value >= 0.3 ? " 偏多" : (t.value <= -0.3 ? " 偏空" : " 中性"))
                    .append("\n");
            if (!t.sample.isEmpty()) sb.append("    ").append(cut(t.sample)).append("\n");
        }
        return sb.toString();
    }

    private static String cut(String s) {
        return s.length() > 34 ? s.substring(0, 34) + "…" : s;
    }

    private static double clamp(double v, double lo, double hi) {
        return v < lo ? lo : (v > hi ? hi : v);
    }
}
