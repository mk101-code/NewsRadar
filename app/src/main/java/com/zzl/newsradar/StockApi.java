package com.zzl.newsradar;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/** 行情接口：主源东方财富公开行情，整源备用新浪财经全市场（部分网络会直接断开东财节点） */
public final class StockApi {

    private static final String UA =
            "Mozilla/5.0 (Linux; Android 13; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/122 Mobile Safari/537.36";
    private static final String[] LIST_HOSTS = {
            "https://push2.eastmoney.com",
            "https://82.push2.eastmoney.com",
            "https://push2delay.eastmoney.com"
    };
    private static final String KLINE_HOST = "https://push2his.eastmoney.com";
    private static final String LIST_PATH = "/api/qt/clist/get";
    private static final String KLINE_PATH = "/api/qt/stock/kline/get";
    /** 东财公开列表接口要求携带的公开令牌，缺失时节点可能直接断开连接 */
    private static final String UT = "ut=bd1d9ddb04089700cf9c27f6f7426281";
    // 沪深京 A 股：深主板 / 创业板 / 沪主板 / 科创板 / 北交所
    private static final String FS = "m:0+t:6,m:0+t:80,m:1+t:2,m:1+t:23,m:0+t:81+s:2048";
    private static final String FIELDS =
            "f2,f3,f5,f6,f7,f8,f9,f10,f12,f13,f14,f20,f21,f23,f24,f25,f37,f45,f46,f62,f66,f69,f100";
    private static final int PAGE_SIZE = 100;

    // 新浪财经全市场列表：东财节点不可达时整源切换，字段较少但足以完成基础选股
    private static final String SINA_HOST = "https://vip.stock.finance.sina.com.cn";
    private static final String SINA_COUNT =
            SINA_HOST + "/quotes_service/api/json_v2.php/Market_Center.getHQNodeStockCount?node=hs_a";
    private static final String SINA_LIST =
            SINA_HOST + "/quotes_service/api/json_v2.php/Market_Center.getHQNodeData?page=";
    private static final String SINA_TAIL = "&num=100&sort=symbol&asc=1&node=hs_a";
    private static final String TX_KLINE = "https://web.ifzq.gtimg.cn/appstock/app/fqkline/get?param=";
    private static final String SINA_KLINE =
            "https://quotes.sina.cn/cn/api/json_v2.php/CN_MarketDataService.getKLineData?symbol=";

    public interface Progress {
        void onProgress(int done, int total);
    }

    /** 上一次全市场拉取中失败的页数（0 表示完整） */
    public static volatile int lastFailedPages = 0;
    /** 接口声明的全市场总数，用于日志/排查 */
    public static volatile int lastTotal = 0;
    /** 本次成功使用的数据源 */
    public static volatile String lastSource = "";
    /** 0 = 东财完整字段（含资金/量比/行业），1 = 新浪基础字段 */
    public static volatile int lastMode = 0;
    /** 排查用：主源失败原因，切源后保留 */
    public static volatile String lastNote = "";

    private StockApi() {
    }

    /**
     * 全市场快照。主源不完整或失败时整源切换到新浪，避免出现"一直拉取失败"。
     * 两个源都拿不全时返回空列表，由调用方保留上次完整数据，不展示半份行情。
     */
    public static List<Stock> fetchAll(Progress cb) {
        lastFailedPages = 0;
        lastTotal = 0;
        lastSource = "";
        lastMode = 0;
        lastNote = "";

        List<Stock> em = fetchEastmoney(cb);
        if (!em.isEmpty() && lastFailedPages == 0) {
            lastSource = "东方财富";
            return em;
        }
        lastNote = em.isEmpty() ? "东方财富节点连接失败" : "东方财富缺 " + lastFailedPages + " 页";

        List<Stock> sina = fetchSina(cb);
        if (!sina.isEmpty() && lastFailedPages == 0) {
            lastSource = "新浪财经（备用）";
            lastMode = 1;
            lastNote += " → 已切换备用源";
            return sina;
        }
        lastNote += sina.isEmpty() ? "；备用源也失败" : "；备用源缺 " + lastFailedPages + " 页";
        lastSource = "";
        return new ArrayList<>();
    }

    // ------------------------------------------------------------ 主源：东方财富

    private static List<Stock> fetchEastmoney(Progress cb) {
        List<Stock> out = new ArrayList<>();
        final List<List<Stock>> buckets = new ArrayList<>();
        String first = null;
        String firstHost = null;
        // 首页用短超时快速探测：节点被对端断开时不要让用户等满 3 个域名 × 2 次重试
        for (String host : LIST_HOSTS) {
            first = getOnce(listUrl(host, 1), 5000, 8000);
            if (first != null) {
                firstHost = host;
                break;
            }
        }
        if (first == null) {
            lastFailedPages = 1;
            return out;
        }
        int total = 0;
        try {
            JSONObject root = new JSONObject(first);
            JSONObject data = root.optJSONObject("data");
            if (data != null) {
                total = data.optInt("total", 0);
                List<Stock> one = new ArrayList<>();
                parseList(data.optJSONArray("diff"), one);
                buckets.add(one);
            }
        } catch (Exception ignore) {
        }
        if (buckets.isEmpty()) buckets.add(null);
        if (total <= 0) {
            lastFailedPages = 1;
            return out;
        }
        lastTotal = total;
        int pages = (total + PAGE_SIZE - 1) / PAGE_SIZE;
        if (pages > 80) pages = 80;
        if (cb != null) cb.onProgress(1, pages);
        while (buckets.size() < pages) buckets.add(null);

        final int pageTotal = pages;
        ExecutorService pool = Executors.newFixedThreadPool(4);
        final CountDownLatch latch = new CountDownLatch(pages - 1);
        final int[] done = {1};
        final String chosenHost = firstHost;
        for (int p = 2; p <= pages; p++) {
            final int pn = p;
            final int idx = p - 1;
            pool.execute(new Runnable() {
                @Override
                public void run() {
                    try {
                        String body = getListPage(chosenHost, pn);
                        if (body != null) {
                            JSONObject root = new JSONObject(body);
                            JSONObject data = root.optJSONObject("data");
                            if (data != null) {
                                List<Stock> one = new ArrayList<>();
                                parseList(data.optJSONArray("diff"), one);
                                buckets.set(idx, one);
                            }
                        }
                    } catch (Exception ignore) {
                    } finally {
                        synchronized (done) {
                            done[0]++;
                        }
                        if (cb != null) cb.onProgress(done[0], pageTotal);
                        latch.countDown();
                    }
                }
            });
        }
        await(pool, latch, 45);
        lastFailedPages = mergeBuckets(buckets, out);
        return out;
    }

    private static int mergeBuckets(List<List<Stock>> buckets, List<Stock> out) {
        int failed = 0;
        Set<String> seen = new HashSet<>();
        for (List<Stock> l : buckets) {
            if (l == null) {
                failed++;
                continue;
            }
            for (Stock s : l) {
                // 分批翻页时动态排序可能导致跨页重复，按代码去重避免重复计数
                if (seen.add(s.code)) out.add(s);
            }
        }
        return failed;
    }

    private static void await(ExecutorService pool, CountDownLatch latch, int seconds) {
        try {
            latch.await(seconds, TimeUnit.SECONDS);
        } catch (InterruptedException ignore) {
        }
        pool.shutdownNow();
    }

    private static String listUrl(String host, int pn) {
        // 按代码稳定排序（fid=f12, po=0），避免盘中涨跌幅变化导致翻页错位、漏股或重复
        return host + LIST_PATH + "?" + UT + "&pn=" + pn + "&pz=" + PAGE_SIZE
                + "&po=0&np=1&fltt=2&invt=2&fid=f12"
                + "&fs=" + FS + "&fields=" + FIELDS;
    }

    /** 单页失败时先重试当前节点，再依次换备用节点，降低个别节点抽风造成的缺页 */
    private static String getListPage(String host, int pn) {
        String body = get(listUrl(host, pn));
        if (body != null) return body;
        for (String alt : LIST_HOSTS) {
            if (alt.equals(host)) continue;
            body = get(listUrl(alt, pn));
            if (body != null) return body;
        }
        return null;
    }

    private static void parseList(JSONArray arr, List<Stock> out) {
        if (arr == null) return;
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o == null) continue;
            Stock s = new Stock();
            s.code = o.optString("f12", "");
            s.name = o.optString("f14", "");
            s.industry = o.optString("f100", "");
            s.market = o.optInt("f13", 0);
            s.price = num(o, "f2");
            s.chgPct = num(o, "f3");
            s.amount = num(o, "f6");
            s.amplitude = num(o, "f7");
            s.turnover = num(o, "f8");
            s.pe = num(o, "f9");
            s.volRatio = num(o, "f10");
            s.totalCap = num(o, "f20");
            s.floatCap = num(o, "f21");
            s.pb = num(o, "f23");
            s.chg60 = num(o, "f24");
            s.chgYtd = num(o, "f25");
            s.mainNet = num(o, "f62");
            s.superNet = num(o, "f66");
            s.superRatio = num(o, "f69");
            s.roe = num(o, "f37");
            s.netProfit = num(o, "f45");
            s.profitYoy = num(o, "f46");
            s.full = true;
            if (!valid(s)) continue;
            out.add(s);
        }
    }

    private static boolean valid(Stock s) {
        if (s.code.isEmpty() || s.name.isEmpty()) return false;
        if (Double.isNaN(s.price) || s.price <= 0) return false;
        return !(s.name.contains("ST") || s.name.contains("退"));
    }

    private static double num(JSONObject o, String key) {
        double v = o.optDouble(key, Double.NaN);
        return Double.isNaN(v) ? 0 : v;
    }

    // ------------------------------------------------------------ 备用源：新浪财经

    /**
     * 新浪沪深京 A 股列表。按 symbol 稳定排序分页，字段少于东财，
     * 缺失的资金/量比/行业等一律留 0 并打上 full=false，策略不会把 0 当成"没有资金流入"来误判。
     */
    private static List<Stock> fetchSina(Progress cb) {
        List<Stock> out = new ArrayList<>();
        String countBody = get(SINA_COUNT);
        int total = 0;
        if (countBody != null) {
            try {
                total = Integer.parseInt(countBody.trim().replace("\"", "").trim());
            } catch (Exception ignore) {
            }
        }
        if (total <= 0) {
            lastFailedPages = 1;
            return out;
        }
        lastTotal = total;
        int pages = (total + 99) / 100;
        if (pages > 80) pages = 80;
        final List<List<Stock>> buckets = new ArrayList<>();
        for (int i = 0; i < pages; i++) buckets.add(null);

        final int pageTotal = pages;
        ExecutorService pool = Executors.newFixedThreadPool(4);
        final CountDownLatch latch = new CountDownLatch(pages);
        final int[] done = {0};
        for (int p = 1; p <= pages; p++) {
            final int idx = p - 1;
            final int pn = p;
            pool.execute(new Runnable() {
                @Override
                public void run() {
                    try {
                        String body = get(SINA_LIST + pn + SINA_TAIL);
                        if (body != null) {
                            List<Stock> one = new ArrayList<>();
                            parseSina(body, one);
                            buckets.set(idx, one);
                        }
                    } catch (Exception ignore) {
                    } finally {
                        synchronized (done) {
                            done[0]++;
                        }
                        if (cb != null) cb.onProgress(done[0], pageTotal);
                        latch.countDown();
                    }
                }
            });
        }
        await(pool, latch, 45);
        lastFailedPages = mergeBuckets(buckets, out);
        return out;
    }

    private static void parseSina(String body, List<Stock> out) {
        try {
            JSONArray arr = new JSONArray(body);
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                Stock s = new Stock();
                String symbol = o.optString("symbol", "");
                s.code = o.optString("code", "");
                s.name = o.optString("name", "");
                s.market = symbol.startsWith("sh") ? 1 : 0;
                s.price = o.optDouble("trade", 0);
                s.chgPct = o.optDouble("changepercent", 0);
                s.amount = o.optDouble("amount", 0);
                s.turnover = o.optDouble("turnoverratio", 0);
                s.pe = o.optDouble("per", 0);
                s.pb = o.optDouble("pb", 0);
                s.totalCap = o.optDouble("mktcap", 0) * 1e4;      // 万元 → 元
                s.floatCap = o.optDouble("nmc", 0) * 1e4;         // 万元 → 元
                double pre = o.optDouble("settlement", 0);
                double hi = o.optDouble("high", 0);
                double lo = o.optDouble("low", 0);
                s.amplitude = pre > 0 ? (hi - lo) / pre * 100 : 0;
                s.full = false;
                if (!valid(s)) continue;
                out.add(s);
            }
        } catch (Exception ignore) {
        }
    }

    // ------------------------------------------------------------ 轻量增量快照（异动捕捉）

    private static final String SINA_HOT =
            SINA_HOST + "/quotes_service/api/json_v2.php/Market_Center.getHQNodeData?page=";
    private static final String SINA_HOT_TAIL = "&num=100&sort=changepercent&asc=0&node=hs_a";

    /** 本次增量快照使用的源，仅用于状态行 */
    public static volatile String lastPulseSource = "";

    /**
     * 只拉活跃榜前 200~300 只（涨幅降序 + 主力净流入降序），3 个请求即可完成一次秒级差分，
     * 不重扫 56 页全市场；东财不可达时退回新浪涨幅榜。
     */
    public static List<Stock> fetchPulse() {
        lastPulseSource = "";
        List<Stock> out = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        String[] urls = new String[0];
        for (String host : LIST_HOSTS) {
            urls = new String[]{
                    host + LIST_PATH + "?" + UT + "&pn=1&pz=100&po=1&np=1&fltt=2&invt=2&fid=f3"
                            + "&fs=" + FS + "&fields=" + FIELDS,
                    host + LIST_PATH + "?" + UT + "&pn=2&pz=100&po=1&np=1&fltt=2&invt=2&fid=f3"
                            + "&fs=" + FS + "&fields=" + FIELDS,
                    host + LIST_PATH + "?" + UT + "&pn=1&pz=100&po=1&np=1&fltt=2&invt=2&fid=f62"
                            + "&fs=" + FS + "&fields=" + FIELDS
            };
            boolean ok = false;
            for (String u : urls) {
                String body = getOnce(u, 5000, 8000);
                if (body == null) continue;
                ok = true;
                try {
                    JSONObject root = new JSONObject(body);
                    JSONObject data = root.optJSONObject("data");
                    if (data == null) continue;
                    List<Stock> one = new ArrayList<>();
                    parseList(data.optJSONArray("diff"), one);
                    for (Stock s : one) if (seen.add(s.code)) out.add(s);
                } catch (Exception ignore) {
                }
            }
            if (ok && !out.isEmpty()) {
                lastPulseSource = "东方财富";
                return out;
            }
        }
        for (int p = 1; p <= 2; p++) {
            String body = get(SINA_HOT + p + SINA_HOT_TAIL);
            if (body == null) continue;
            List<Stock> one = new ArrayList<>();
            parseSina(body, one);
            for (Stock s : one) if (seen.add(s.code)) out.add(s);
        }
        if (!out.isEmpty()) lastPulseSource = "新浪财经（备用）";
        return out;
    }

    // ------------------------------------------------------------ 日 K

    /** 日 K 线（前复权），升序返回 */
    public static List<KBar> kline(String secid, int limit) {
        return kline(secid, limit, 1);
    }

    /** 日 K 线，升序返回；fqt=1 前复权，fqt=0 不复权。东财不可达时依次退回腾讯、新浪 */
    public static List<KBar> kline(String secid, int limit, int fqt) {
        List<KBar> out = klineEastmoney(secid, limit, fqt);
        if (!out.isEmpty()) return out;
        out = klineTencent(secid, limit, fqt);
        if (!out.isEmpty()) return out;
        return klineSina(secid, limit);
    }

    private static List<KBar> klineEastmoney(String secid, int limit, int fqt) {
        List<KBar> out = new ArrayList<>();
        String url = KLINE_HOST + KLINE_PATH + "?" + UT + "&secid=" + secid
                + "&fields1=f1,f2,f3,f4,f5,f6&fields2=f51,f52,f53,f54,f55,f56,f57,f58"
                + "&klt=101&fqt=" + fqt + "&end=20500101&lmt=" + limit;
        String body = get(url);
        if (body == null) return out;
        try {
            JSONObject root = new JSONObject(body);
            JSONObject data = root.optJSONObject("data");
            if (data == null) return out;
            JSONArray arr = data.optJSONArray("klines");
            if (arr == null) return out;
            for (int i = 0; i < arr.length(); i++) {
                String line = arr.optString(i, "");
                String[] p = line.split(",");
                if (p.length < 8) continue;
                KBar b = new KBar();
                b.date = p[0];
                b.open = parse(p[1]);
                b.close = parse(p[2]);
                b.high = parse(p[3]);
                b.low = parse(p[4]);
                b.volume = parse(p[5]);
                b.amount = parse(p[6]);
                b.amplitude = parse(p[7]);
                if (b.close > 0) out.add(b);
            }
        } catch (Exception ignore) {
        }
        return out;
    }

    /** 腾讯日 K：qfq 前复权 / 空参数不复权 */
    private static List<KBar> klineTencent(String secid, int limit, int fqt) {
        List<KBar> out = new ArrayList<>();
        String sym = symbolOf(secid);
        if (sym.isEmpty()) return out;
        String url = TX_KLINE + sym + ",day,,," + limit + "," + (fqt == 1 ? "qfq" : "");
        String body = get(url);
        if (body == null) return out;
        try {
            JSONObject root = new JSONObject(body);
            JSONObject data = root.optJSONObject("data");
            if (data == null) return out;
            JSONObject one = data.optJSONObject(sym);
            if (one == null) return out;
            JSONArray arr = fqt == 1 ? one.optJSONArray("qfqday") : one.optJSONArray("day");
            if (arr == null) arr = one.optJSONArray("day");
            if (arr == null) return out;
            for (int i = 0; i < arr.length(); i++) {
                JSONArray p = arr.optJSONArray(i);
                if (p == null || p.length() < 6) continue;
                KBar b = new KBar();
                b.date = p.optString(0, "");
                b.open = parse(p.optString(1, "0"));
                b.close = parse(p.optString(2, "0"));
                b.high = parse(p.optString(3, "0"));
                b.low = parse(p.optString(4, "0"));
                b.volume = parse(p.optString(5, "0"));
                b.amplitude = b.close > 0 ? (b.high - b.low) / b.close * 100 : 0;
                if (b.close > 0 && !b.date.isEmpty()) out.add(b);
            }
        } catch (Exception ignore) {
        }
        return out;
    }

    /** 新浪日 K（不复权），作为最后的兜底 */
    private static List<KBar> klineSina(String secid, int limit) {
        List<KBar> out = new ArrayList<>();
        String sym = symbolOf(secid);
        if (sym.isEmpty()) return out;
        String body = get(SINA_KLINE + sym + "&scale=240&ma=no&datalen=" + limit);
        if (body == null) return out;
        try {
            JSONArray arr = new JSONArray(body);
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                KBar b = new KBar();
                b.date = o.optString("day", "");
                b.open = o.optDouble("open", 0);
                b.high = o.optDouble("high", 0);
                b.low = o.optDouble("low", 0);
                b.close = o.optDouble("close", 0);
                b.volume = o.optDouble("volume", 0);
                b.amplitude = b.close > 0 ? (b.high - b.low) / b.close * 100 : 0;
                if (b.close > 0 && b.date.length() >= 10) {
                    b.date = b.date.substring(0, 10);
                    out.add(b);
                }
            }
        } catch (Exception ignore) {
        }
        return out;
    }

    /** "1.600000" → sh600000；"0.920000" → bj920000 */
    private static String symbolOf(String secid) {
        if (secid == null || !secid.contains(".")) return "";
        String[] p = secid.split("\\.");
        if (p.length < 2) return "";
        String code = p[1];
        String pre = "1".equals(p[0]) ? "sh"
                : (code.startsWith("8") || code.startsWith("4") || code.startsWith("92") ? "bj" : "sz");
        return pre + code;
    }

    private static double parse(String s) {
        try {
            return Double.parseDouble(s.trim());
        } catch (Exception e) {
            return 0;
        }
    }

    // ------------------------------------------------------------ HTTP

    /** 带一次重试的 GET，网络抖动时避免静默丢页 */
    private static String get(String urlStr) {
        return get(urlStr, 10000, 15000);
    }

    private static String get(String urlStr, int connectMs, int readMs) {
        for (int attempt = 0; attempt < 2; attempt++) {
            String body = getOnce(urlStr, connectMs, readMs);
            if (body != null) return body;
            if (attempt == 0) {
                try { Thread.sleep(250); } catch (InterruptedException ignore) { return null; }
            }
        }
        return null;
    }

    private static String getOnce(String urlStr, int connectMs, int readMs) {
        HttpURLConnection conn = null;
        try {
            URL url = new URL(urlStr);
            conn = (HttpURLConnection) url.openConnection();
            conn.setConnectTimeout(connectMs);
            conn.setReadTimeout(readMs);
            conn.setRequestProperty("User-Agent", UA);
            conn.setRequestProperty("Referer", urlStr.contains("sina.com.cn")
                    ? "https://finance.sina.com.cn/" : "https://quote.eastmoney.com/");
            conn.setRequestProperty("Accept", "*/*");
            conn.setInstanceFollowRedirects(true);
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
