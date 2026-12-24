package com.zzl.newsradar;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 准实时异动捕捉：用轻量增量快照（只拉活跃榜前几百只，不重扫全市场）与上一次快照做差分，
 * 识别"新晋拉升 / 加速 / 资金加速 / 跳水"，把结果落到具体 A 股代码上。
 * 公开行情接口本身是几秒级快照，App 侧只能做到秒级轮询 + 本地差分，不是交易所毫秒级行情。
 */
public final class Pulse {

    public static final long INTERVAL_MS = 10000L;   // 10 秒轮询，兼顾限流与时效

    public static final class Event {
        public String code = "";
        public String name = "";
        public String kind = "";
        public String text = "";
        public double delta = 0;
    }

    public static final class Result {
        public long ts = System.currentTimeMillis();
        public int scanned = 0;
        public final List<Event> events = new ArrayList<>();
        /** code → 异动描述，交给选股算法加分与写买入依据 */
        public final Map<String, String> map = new HashMap<>();

        public String timeText() {
            return new SimpleDateFormat("HH:mm:ss", Locale.CHINA).format(new Date(ts));
        }

        public String brief() {
            return "捕捉 " + timeText() + " · 活跃 " + scanned + " 只 · 异动 " + events.size() + " 只";
        }
    }

    private static final Map<String, Stock> LAST = new HashMap<>();
    private static long lastTs = 0;

    private Pulse() {
    }

    public static void clear() {
        synchronized (LAST) {
            LAST.clear();
            lastTs = 0;
        }
    }

    public static long lastTs() {
        return lastTs;
    }

    /** 与上一次轻量快照做差分；第一次调用只建基线、不报异动 */
    public static Result diff(List<Stock> snap) {
        Result r = new Result();
        r.scanned = snap.size();
        synchronized (LAST) {
            boolean first = LAST.isEmpty() || lastTs <= 0;
            for (Stock s : snap) {
                Stock p = LAST.get(s.code);
                if (p == null) {
                    if (!first && s.chgPct >= 3) {
                        add(r, s, "新晋拉升", "新进活跃榜，现涨 " + one(s.chgPct) + "%", s.chgPct);
                    }
                } else {
                    double dc = s.chgPct - p.chgPct;
                    double dm = s.mainRatio() - p.mainRatio();
                    if (dc >= 1.2 && s.chgPct > 0) {
                        add(r, s, "加速拉升", "10秒内涨幅 " + one(dc) + "% → " + one(s.chgPct) + "%", dc);
                    } else if (s.full && dm >= 3 && s.mainRatio() > 2) {
                        add(r, s, "资金加速", "主力占比 +" + one(dm) + "% → " + one(s.mainRatio()) + "%", dm);
                    } else if (dc <= -1.5) {
                        add(r, s, "快速跳水", "10秒内涨幅 " + one(dc) + "% → " + one(s.chgPct) + "%", dc);
                    }
                }
                LAST.put(s.code, s);
            }
            // 清掉已跌出活跃榜的旧记录，避免基线无限膨胀
            if (LAST.size() > 1200) {
                List<String> keep = new ArrayList<>();
                for (Stock s : snap) keep.add(s.code);
                LAST.keySet().retainAll(keep);
            }
            lastTs = r.ts;
        }
        return r;
    }

    private static void add(Result r, Stock s, String kind, String text, double delta) {
        Event e = new Event();
        e.code = s.code;
        e.name = s.name;
        e.kind = kind;
        e.text = text;
        e.delta = delta;
        r.events.add(e);
        if (r.events.size() <= 40) r.map.put(s.code, kind + "：" + text);
    }

    private static String one(double v) {
        return String.format(Locale.US, "%+.1f", v);
    }
}
