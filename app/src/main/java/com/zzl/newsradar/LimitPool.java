package com.zzl.newsradar;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** 涨停 / 跌停池 + 行业板块行情（用于看连板梯队和板块带动） */
public final class LimitPool {

    private static final String ZT_URL = "https://push2ex.eastmoney.com/getTopicZTPool";
    private static final String DT_URL = "https://push2ex.eastmoney.com/getTopicDTPool";
    private static final String UT = "ut=7eea3edcaed734bea9cbfc24409ed989&dpt=wz.ztzt";
    private static final String SECTOR_PATH = "/api/qt/clist/get"
            + "?" + UT + "&po=1&np=1&fltt=2&invt=2&fid=f3&fs=m:90+t:2"
            + "&fields=f12,f14,f3,f104,f105,f128,f136";
    /** 东财行情域名偶尔单个不通，按顺序兜底 */
    private static final String[] SECTOR_HOSTS = {
            "https://push2.eastmoney.com",
            "https://82.push2.eastmoney.com",
            "https://push2delay.eastmoney.com"
    };

    public static class Item {
        public String code = "";
        public String name = "";
        public String sector = "";
        public int market = 0;
        public int boards = 1;       // 涨停：连板数；跌停：连续跌停天数
        public int firstTime = 0;    // HHmmss
        public int lastTime = 0;
        public int breakTimes = 0;   // 炸板次数
        public double price = 0;
        public double chg = 0;
        public double fund = 0;      // 封单资金
        public double amount = 0;
        public double turnover = 0;
        public int statDays = 0;     // 近 N 天
        public int statCt = 0;       // N 个涨停
        public boolean down = false;

        public String secid() {
            return market == 1 ? "1." + code : "0." + code;
        }
    }

    public static class Sector {
        public String name = "";
        public double chg = 0;
        public int up = 0;
        public int down = 0;
        public String leader = "";
        public double leaderChg = 0;

        public String upRatioText() {
            int t = up + down;
            if (t <= 0) return "-";
            return String.format(Locale.US, "%.0f%%", up * 100.0 / t);
        }
    }

    private LimitPool() {
    }

    // -------------------------------------------------------------- 涨停/跌停池

    /** 接口调用结果：区分“请求失败”与“真实为空”，避免把断网误判成无跌停/无昨日涨停 */
    public static final class PoolResult {
        public final List<Item> items;
        public final boolean ok;
        PoolResult(List<Item> items, boolean ok) {
            this.items = items;
            this.ok = ok;
        }
    }

    public static List<Item> zt(String date) {
        return ztResult(date).items;
    }

    public static List<Item> dt(String date) {
        return dtResult(date).items;
    }

    public static PoolResult ztResult(String date) {
        return poolResult(ZT_URL, date, false);
    }

    public static PoolResult dtResult(String date) {
        return poolResult(DT_URL, date, true);
    }

    private static PoolResult poolResult(String base, String date, boolean down) {
        List<Item> out = new ArrayList<>();
        String url = base + "?" + UT + "&Pageindex=0&pagesize=500&sort=fund:desc&date=" + date;
        String body = get(url);
        if (body == null) return new PoolResult(out, false);
        try {
            JSONObject root = new JSONObject(body);
            if (root.optInt("rc", 0) != 0) return new PoolResult(out, false);
            JSONObject data = root.optJSONObject("data");
            if (data == null) return new PoolResult(out, true);  // 无该日数据（非交易日/盘前），不是网络错误
            JSONArray arr = data.optJSONArray("pool");
            if (arr == null) return new PoolResult(out, true);
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                Item it = new Item();
                it.down = down;
                it.code = o.optString("c", "");
                it.name = o.optString("n", "");
                it.sector = o.optString("hybk", "");
                it.market = o.optInt("m", 0);
                it.price = o.optDouble("p", 0) / 1000.0;
                it.chg = o.optDouble("zdp", 0);
                it.amount = o.optDouble("amount", 0);
                it.turnover = o.optDouble("hs", 0);
                it.fund = o.optDouble("fund", 0);
                if (down) {
                    it.boards = Math.max(1, o.optInt("days", 1));
                    it.breakTimes = o.optInt("oc", 0);
                    it.lastTime = o.optInt("lbt", 0);
                } else {
                    it.boards = Math.max(1, o.optInt("lbc", 1));
                    it.firstTime = o.optInt("fbt", 0);
                    it.lastTime = o.optInt("lbt", 0);
                    it.breakTimes = o.optInt("zbc", 0);
                    JSONObject st = o.optJSONObject("zttj");
                    if (st != null) {
                        it.statDays = st.optInt("days", 0);
                        it.statCt = st.optInt("ct", 0);
                    }
                }
                if (!it.code.isEmpty()) out.add(it);
            }
        } catch (Exception ignore) {
            return new PoolResult(out, false);
        }
        Collections.sort(out, new Comparator<Item>() {
            @Override
            public int compare(Item a, Item b) {
                if (b.boards != a.boards) return b.boards - a.boards;
                return Double.compare(b.fund, a.fund);
            }
        });
        return new PoolResult(out, true);
    }

    // -------------------------------------------------------------- 板块

    public static List<Sector> sectors() {
        for (String host : SECTOR_HOSTS) {
            List<Sector> out = sectorsFrom(host);
            if (!out.isEmpty()) return out;
        }
        return new ArrayList<>();
    }

    /** 单个域名必须完整翻完所有页，中途失败就返回空让下一个域名接管 */
    private static List<Sector> sectorsFrom(String host) {
        List<Sector> out = new ArrayList<>();
        int pages = 6;
        for (int pn = 1; pn <= 8; pn++) {
            String body = get(host + SECTOR_PATH + "&pn=" + pn + "&pz=100");
            if (body == null) return new ArrayList<>();
            int before = out.size();
            try {
                JSONObject root = new JSONObject(body);
                JSONObject data = root.optJSONObject("data");
                if (data == null) return new ArrayList<>();
                if (pn == 1) {
                    int total = data.optInt("total", 0);
                    pages = total > 0 ? Math.min(8, (total + 99) / 100) : 6;
                }
                JSONArray arr = data.optJSONArray("diff");
                if (arr == null) return new ArrayList<>();
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject o = arr.optJSONObject(i);
                    if (o == null) continue;
                    Sector s = new Sector();
                    s.name = o.optString("f14", "");
                    s.chg = o.optDouble("f3", 0);
                    s.up = o.optInt("f104", 0);
                    s.down = o.optInt("f105", 0);
                    s.leader = o.optString("f128", "");
                    s.leaderChg = o.optDouble("f136", 0);
                    if (!s.name.isEmpty()) out.add(s);
                }
            } catch (Exception ignore) {
                return new ArrayList<>();
            }
            if (out.size() == before) return new ArrayList<>();
            if (pn >= pages) break;
        }
        return out;
    }

    public static Map<String, Sector> sectorMap(List<Sector> list) {
        Map<String, Sector> m = new HashMap<>();
        for (Sector s : list) m.put(s.name, s);
        return m;
    }

    /** 名称不完全一致，先精确再互相包含，兜底返回 null */
    public static Sector find(Map<String, Sector> m, String name) {
        if (name == null || name.isEmpty()) return null;
        Sector s = m.get(name);
        if (s != null) return s;
        for (Map.Entry<String, Sector> e : m.entrySet()) {
            String k = e.getKey();
            if (k.contains(name) || name.contains(k)) return e.getValue();
        }
        return null;
    }

    /** 板块带动判定：涨停多、板块也涨，才算真的带动 */
    public static String driveText(Sector sec, int limitCount, int maxBoard) {
        if (sec == null) return "板块数据缺失";
        String height = maxBoard >= 2 ? " · 最高 " + maxBoard + " 板" : "";
        if (sec.chg >= 2 && limitCount >= 2) return "带动强 · 板块 +" + fmt(sec.chg) + "%" + height;
        if (sec.chg > 0.5 && limitCount >= 1) return "有跟随 · 板块 +" + fmt(sec.chg) + "%" + height;
        if (sec.chg > 0) return "略跟随 · 板块 +" + fmt(sec.chg) + "%";
        if (limitCount >= 3) return "独苗抱团 · 板块 " + fmt(sec.chg) + "%";
        return "没带动 · 板块 " + fmt(sec.chg) + "%";
    }

    /** 用昨日同板块涨停数判断延续性（不依赖板块行情接口） */
    public static String continuityText(int today, int yesterday) {
        if (yesterday <= 0) {
            return today >= 2 ? "新热点（昨日该板块无涨停）" : "首日启动";
        }
        if (today > yesterday) return "延续放大（昨 " + yesterday + " → 今 " + today + "）";
        if (today == yesterday) return "持平延续（昨 " + yesterday + " → 今 " + today + "）";
        if (today >= 2) return "仍在但退潮（昨 " + yesterday + " → 今 " + today + "）";
        return "明显退潮（昨 " + yesterday + " → 今 " + today + "）";
    }

    /** 上一交易日及其涨停池：连续向前回溯，自动跳过周末和法定节假日 */
    public static class Prev {
        public String date = "";
        public List<Item> zt = new ArrayList<>();
        /** false = 回溯途中接口请求失败，不能把空列表当成“昨日无涨停” */
        public boolean ok = true;
    }

    public static Prev prevTrade(String ymd) {
        Prev p = new Prev();
        String cur = ymd;
        // 春节/国庆长假加上前后周末可能连续十几天无交易，留足回溯次数
        for (int i = 0; i < 20; i++) {
            cur = prevWeekday(cur);
            PoolResult r = ztResult(cur);
            if (!r.ok) {
                p.ok = false;
                p.date = cur;
                return p;
            }
            if (!r.items.isEmpty()) {
                p.date = cur;
                p.zt = r.items;
                return p;
            }
        }
        // 连续 20 个工作日都为空不符合 A 股实际，按接口异常处理，避免误判成“昨日无涨停”
        p.ok = false;
        p.date = prevWeekday(ymd);
        return p;
    }

    /** yyyymmdd 的上一个工作日（只跳周末） */
    public static String prevDate(String ymd) {
        return prevWeekday(ymd);
    }

    private static String prevWeekday(String ymd) {
        try {
            java.text.SimpleDateFormat f = new java.text.SimpleDateFormat("yyyyMMdd", Locale.US);
            f.setLenient(false);
            java.util.Calendar c = java.util.Calendar.getInstance();
            c.setTime(f.parse(ymd));
            do {
                c.add(java.util.Calendar.DAY_OF_MONTH, -1);
            } while (c.get(java.util.Calendar.DAY_OF_WEEK) == java.util.Calendar.SATURDAY
                    || c.get(java.util.Calendar.DAY_OF_WEEK) == java.util.Calendar.SUNDAY);
            return f.format(c.getTime());
        } catch (Exception e) {
            return ymd;
        }
    }

    private static String fmt(double v) {
        return String.format(Locale.US, "%.2f", v);
    }

    /** 92500 → 09:25 */
    public static String timeText(int t) {
        if (t <= 0) return "-";
        int h = t / 10000;
        int m = (t / 100) % 100;
        return String.format(Locale.US, "%02d:%02d", h, m);
    }

    private static String get(String urlStr) {
        for (int attempt = 0; attempt < 2; attempt++) {
            String body = getOnce(urlStr);
            if (body != null) return body;
            if (attempt == 0) {
                try { Thread.sleep(250); } catch (InterruptedException ignore) { return null; }
            }
        }
        return null;
    }

    private static String getOnce(String urlStr) {
        HttpURLConnection conn = null;
        try {
            URL url = new URL(urlStr);
            conn = (HttpURLConnection) url.openConnection();
            conn.setConnectTimeout(10000);
            conn.setReadTimeout(15000);
            conn.setRequestProperty("User-Agent",
                    "Mozilla/5.0 (Linux; Android 13; Mobile) AppleWebKit/537.36 Chrome/122 Mobile Safari/537.36");
            conn.setRequestProperty("Referer", "https://quote.eastmoney.com/");
            if (conn.getResponseCode() != 200) return null;
            try (InputStream in = conn.getInputStream()) {
                ByteArrayOutputStream bos = new ByteArrayOutputStream();
                byte[] buf = new byte[16384];
                int n;
                while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
                return new String(bos.toByteArray(), Charset.forName("UTF-8"));
            }
        } catch (Exception e) {
            return null;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }
}
