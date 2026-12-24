package com.zzl.newsradar;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.Charset;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * 自己的选股记录 + 到期复盘。
 * 每次刷新把当前策略前 8 只按"策略+周期+日期"记一笔（只记一次），
 * 之后用日 K 检验到期那天是涨还是跌，攒出这个 App 自己的胜率。
 */
public final class TrackStore {

    public static final String[] CYCLE_NAMES = {"短线 3日", "波段 10日", "中线 20日"};
    public static final int[] CYCLE_DAYS = {3, 10, 20};
    public static final double[] STOP = {3, 6, 10};      // 建议止损 %
    public static final double[] TARGET = {5, 10, 20};   // 建议目标 %

    private static final String FILE = "track.json";
    private static final int MAX_RECORDS = 1500;

    private TrackStore() {
    }

    public static class Rec {
        public String code = "";
        public String name = "";
        public String strategy = "";
        public String cycle = "";
        public String date = "";
        public int market = 0;
        public double price = 0;
        public long ts = 0;

        public String secid() {
            return market == 1 ? "1." + code : "0." + code;
        }
    }

    public static class Eval {
        public Rec rec;
        public boolean matured = false;
        public double ret = Double.NaN;      // 到期收益（按记录价买入）
        public double nowRet = Double.NaN;   // 至今收益
        public double now = 0;
    }

    public static class Stat {
        public int total = 0;
        public int matured = 0;
        public int win = 0;

        public double rate() {
            return matured > 0 ? win * 100.0 / matured : 0;
        }
    }

    // ------------------------------------------------------------ 存取

    private static File file(Context c) {
        return new File(c.getFilesDir(), FILE);
    }

    public static List<Rec> load(Context c) {
        List<Rec> out = new ArrayList<>();
        File f = file(c);
        if (!f.exists()) return out;
        try {
            byte[] buf;
            try (FileInputStream in = new FileInputStream(f)) {
                java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
                byte[] chunk = new byte[8192];
                int n;
                while ((n = in.read(chunk)) > 0) bos.write(chunk, 0, n);
                buf = bos.toByteArray();
            }
            if (buf.length == 0) return out;
            JSONArray arr = new JSONArray(new String(buf, Charset.forName("UTF-8")));
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                Rec r = new Rec();
                r.code = o.optString("c", "");
                r.name = o.optString("n", "");
                r.strategy = o.optString("s", "");
                r.cycle = o.optString("y", "");
                r.date = o.optString("d", "");
                r.market = o.optInt("m", 0);
                r.price = o.optDouble("p", 0);
                r.ts = o.optLong("t", 0);
                if (!r.code.isEmpty()) out.add(r);
            }
        } catch (Exception ignore) {
        }
        return out;
    }

    public static void save(Context c, List<Rec> list) {
        try {
            JSONArray arr = new JSONArray();
            for (Rec r : list) {
                JSONObject o = new JSONObject();
                o.put("c", r.code);
                o.put("n", r.name);
                o.put("s", r.strategy);
                o.put("y", r.cycle);
                o.put("d", r.date);
                o.put("m", r.market);
                o.put("p", r.price);
                o.put("t", r.ts);
                arr.put(o);
            }
            Util.atomicWrite(file(c), arr.toString().getBytes(Charset.forName("UTF-8")));
        } catch (Exception ignore) {
        }
    }

    /** 把当前策略的前 8 只记一笔（同一策略+周期+日期不重复） */
    public static int record(Context c, List<Stock> picks, int strategyIdx, int cycleIdx) {
        if (picks == null || picks.isEmpty()) return 0;
        List<Rec> all = load(c);
        String today = new SimpleDateFormat("yyyy-MM-dd", Locale.CHINA).format(new Date());
        String sname = StockStrategy.NAMES[strategyIdx];
        String cname = CYCLE_NAMES[cycleIdx];
        Set<String> keys = new HashSet<>();
        for (Rec r : all) keys.add(r.code + "|" + r.strategy + "|" + r.cycle + "|" + r.date);

        int added = 0;
        for (Stock s : picks) {
            if (added >= 8) break;
            String k = s.code + "|" + sname + "|" + cname + "|" + today;
            if (keys.contains(k)) continue;
            Rec r = new Rec();
            r.code = s.code;
            r.name = s.name;
            r.market = s.market;
            r.strategy = sname;
            r.cycle = cname;
            r.price = s.price;
            r.ts = System.currentTimeMillis();
            r.date = today;
            all.add(r);
            keys.add(k);
            added++;
        }
        if (added > 0) {
            while (all.size() > MAX_RECORDS) all.remove(0);
            save(c, all);
        }
        return added;
    }

    // ------------------------------------------------------------ 复盘

    public static int cycleDays(String cycle) {
        for (int i = 0; i < CYCLE_NAMES.length; i++) {
            if (CYCLE_NAMES[i].equals(cycle)) return CYCLE_DAYS[i];
        }
        return 3;
    }

    public static int cycleIndex(String cycle) {
        for (int i = 0; i < CYCLE_NAMES.length; i++) {
            if (CYCLE_NAMES[i].equals(cycle)) return i;
        }
        return 0;
    }

    /** 用日 K 判断这一笔到期后是涨还是跌 */
    public static Eval eval(Rec r, List<KBar> bars) {
        Eval e = new Eval();
        e.rec = r;
        if (bars == null || bars.isEmpty() || r.price <= 0) return e;
        e.now = bars.get(bars.size() - 1).close;
        e.nowRet = e.now / r.price - 1;

        // 记录日可能落在周末/节假日，或当天 K 线尚未生成，对齐到之后第一个交易日
        if (bars.get(0).date.compareTo(r.date) > 0) return e;  // 记录早于 K 线覆盖范围，不误判
        int idx = -1;
        for (int i = 0; i < bars.size(); i++) {
            if (bars.get(i).date.compareTo(r.date) >= 0) {
                idx = i;
                break;
            }
        }
        if (idx < 0) return e;
        int days = cycleDays(r.cycle);
        if (idx + days < bars.size()) {
            e.matured = true;
            e.ret = bars.get(idx + days).close / r.price - 1;
        }
        return e;
    }

    public static Stat stat(List<Eval> evals, String strategy, String cycle) {
        Stat st = new Stat();
        for (Eval e : evals) {
            if (strategy != null && !strategy.equals(e.rec.strategy)) continue;
            if (cycle != null && !cycle.equals(e.rec.cycle)) continue;
            st.total++;
            if (e.matured) {
                st.matured++;
                if (e.ret > 0) st.win++;
            }
        }
        return st;
    }

    /** 根据已有统计给两句优化建议 */
    public static String adviceLine(List<Eval> evals) {
        Stat all = stat(evals, null, null);
        if (all.matured < 5) {
            return "复盘样本还不够（到期 " + all.matured + " 笔）。先让它每天记录，攒到 20 笔以上再看胜率。";
        }
        String bestS = null, bestC = null;
        double best = -1;
        int bestN = 0;
        for (String s : StockStrategy.NAMES) {
            for (String cy : CYCLE_NAMES) {
                Stat st = stat(evals, s, cy);
                if (st.matured < 10) continue;  // 少于 10 笔到期，胜率波动太大，不排名
                if (st.rate() > best) {
                    best = st.rate();
                    bestS = s;
                    bestC = cy;
                    bestN = st.matured;
                }
            }
        }
        StringBuilder sb = new StringBuilder();
        if (bestS != null) {
            sb.append("目前最稳的组合：").append(bestS).append(" + ").append(bestC)
                    .append("，").append(String.format(Locale.US, "%.0f%%", best))
                    .append("（").append(bestN).append(" 笔）。\n");
        } else {
            sb.append("各组合到期样本还不足 10 笔，暂不评「最稳组合」，继续攒样本。\n");
        }
        sb.append("总体胜率 ").append(String.format(Locale.US, "%.0f%%", all.rate()))
                .append("（").append(all.win).append("/").append(all.matured).append("）。");
        if (all.rate() < 50) {
            sb.append("低于一半，说明现在的规则在这个行情里没优势，优先做两件事："
                    + "一是把到期判定从 3 日挪到 10/20 日再比一次；二是加上负面过滤（亏损、有减持计划）后再统计。");
        } else {
            sb.append("短期有效，但样本还小，别因为几笔连对就加仓；把止损按周期设死，比猜方向重要。");
        }
        return sb.toString();
    }
}
