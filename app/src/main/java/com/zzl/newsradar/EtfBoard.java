package com.zzl.newsradar;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * 各板块 ETF 行情层。
 * 快照：新浪 hq.sinajs.cn 一次批量请求（GBK），给出当日涨跌、成交额、成交量；
 * 动量与量能：腾讯 web.ifzq.gtimg.cn 日 K（每只一条，6 并发），给出 5/20 日动量与量能比。
 * 这两个域名在本机与手机网络实测可用，不依赖常被断开的东财 push2 节点。
 * 板块名与 Sector.parents() 保持一致，便于和细分赛道、新闻信号、成分股对齐。
 */
public final class EtfBoard {

    public static final class Quote {
        public String code = "";
        public String name = "";
        public String parent = "";     // 一级板块名，"基准" 表示宽基
        public double price = 0;
        public double prev = 0;
        public double chgPct = 0;
        public double amount = 0;      // 当日成交额，元
        public double volume = 0;      // 当日成交量，股
        public double mom5 = 0;        // 5 日动量 %
        public double mom20 = 0;       // 20 日动量 %
        public double volRatio = 1;    // 当日量 / 过去 20 日均量
        public boolean hasK = false;
    }

    public static final class Board {
        public String parent = "";
        public final List<Quote> etfs = new ArrayList<>();
        public double chgPct = 0;
        public double mom5 = 0;
        public double mom20 = 0;
        public double volRatio = 1;
        public double amount = 0;
        public int n = 0;
        public int kOk = 0;        // 成功取到日 K 的 ETF 数，0 表示动量/量能维度不可用

        public String etfLine() {
            Collections.sort(etfs, new Comparator<Quote>() {
                @Override
                public int compare(Quote a, Quote b) {
                    return Double.compare(b.amount, a.amount);
                }
            });
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < Math.min(2, etfs.size()); i++) {
                Quote q = etfs.get(i);
                if (i > 0) sb.append(" / ");
                sb.append(q.name).append("(").append(q.code.substring(2)).append(") ")
                        .append(sign(q.chgPct)).append("%");
                if (q.hasK) sb.append(" · 5日").append(sign(q.mom5)).append("%");
            }
            return sb.toString();
        }
    }

    /** 宽基基准，用来算板块超额，避免把大盘普涨当成板块走强 */
    private static final String[] BENCH = {"sh510300", "sh510500", "sh512100", "sh588000"};
    private static final String SINA = "https://hq.sinajs.cn/list=";
    private static final String TX_KLINE = "https://web.ifzq.gtimg.cn/appstock/app/fqkline/get?param=";
    private static final String SINA_KLINE =
            "https://quotes.sina.cn/cn/api/json_v2.php/CN_MarketDataService.getKLineData?symbol=";
    private static final String UA = "Mozilla/5.0 (Linux; Android 13; Mobile) AppleWebKit/537.36 Chrome/122 Mobile Safari/537.36";

    private static final List<String[]> POOL = new ArrayList<>();
    private static final Map<String, String> PARENT = new LinkedHashMap<>();
    private static final Map<String, String> NAME = new LinkedHashMap<>();

    private static void add(String code, String name, String parent) {
        POOL.add(new String[]{code, name, parent});
        PARENT.put(code, parent);
        NAME.put(code, name);
    }

    static {
        // 半导体
        add("sh512480", "半导体ETF", "半导体");
        add("sh588200", "科创芯片ETF", "半导体");
        add("sz159995", "芯片ETF", "半导体");
        add("sz159516", "半导体设备ETF", "半导体");
        // 人工智能
        add("sh562500", "机器人ETF", "人工智能");
        add("sz159770", "机器人AI ETF", "人工智能");
        add("sh515980", "人工智能ETF", "人工智能");
        add("sz159819", "AI智能ETF", "人工智能");
        // 新能源
        add("sh515790", "光伏ETF", "新能源");
        add("sz159755", "电池ETF", "新能源");
        add("sh515700", "新能源车ETF", "新能源");
        // 医药
        add("sh512010", "医药ETF", "医药");
        add("sz159992", "创新药ETF", "医药");
        // 金融
        add("sh512000", "券商ETF", "金融");
        add("sh512880", "证券ETF", "金融");
        add("sh512800", "银行ETF", "金融");
        // 消费
        add("sh512690", "酒ETF", "消费");
        add("sz159928", "消费ETF", "消费");
        add("sh516110", "汽车ETF", "消费");
        // 军工
        add("sh512660", "军工ETF", "军工");
        add("sh512670", "国防ETF", "军工");
        // 资源
        add("sh515220", "煤炭ETF", "资源");
        add("sz159611", "电力ETF", "资源");
        add("sh512400", "有色金属ETF", "资源");
        add("sh516780", "稀土ETF", "资源");
        // 通信
        add("sh515880", "通信ETF", "通信");
        // 计算机
        add("sh512720", "计算机ETF", "计算机");
        // 传媒
        add("sz159869", "游戏ETF", "传媒");
        // 主题
        add("sz159865", "养殖ETF", "主题");
        add("sh512200", "房地产ETF", "主题");
        add("sh516950", "基建ETF", "主题");
        add("sh515210", "钢铁ETF", "主题");
        for (String b : BENCH) PARENT.put(b, "基准");
    }

    /** 一次请求拿全部 ETF + 宽基快照 */
    public static List<Quote> snapshot() {
        List<Quote> out = new ArrayList<>();
        StringBuilder sb = new StringBuilder(SINA);
        for (int i = 0; i < POOL.size(); i++) {
            if (i > 0) sb.append(',');
            sb.append(POOL.get(i)[0]);
        }
        for (String b : BENCH) sb.append(',').append(b);
        String body = get(sb.toString(), "GBK");
        if (body == null) return out;
        for (String line : body.split("\n")) {
            int eq = line.indexOf("=\"");
            int end = line.lastIndexOf("\";");
            if (eq < 0 || end <= eq) continue;
            String code = line.substring(0, eq).replace("var hq_str_", "").trim();
            String[] v = line.substring(eq + 2, end).split(",", -1);
            if (v.length < 10 || v[0].isEmpty()) continue;
            Quote q = new Quote();
            q.code = code;
            q.name = NAME.containsKey(code) ? NAME.get(code) : v[0];
            q.parent = PARENT.containsKey(code) ? PARENT.get(code) : "";
            q.prev = num(v[2]);
            q.price = num(v[3]);
            q.volume = num(v[8]);      // 股
            q.amount = num(v[9]);      // 元
            if (q.prev > 0 && q.price > 0) q.chgPct = (q.price - q.prev) / q.prev * 100;
            if (q.parent.isEmpty() || q.amount <= 0) continue;
            out.add(q);
        }
        return out;
    }

    /**
     * 并发补 5/20 日动量与量能比。
     * 新浪日 K 主用、腾讯日 K 兜底（腾讯连续请求会返回 501 反爬页），失败再重试一轮；
     * 单只失败只影响该 ETF，不会拖垮整个板块榜单。
     */
    public static void enrich(List<Quote> qs) {
        final double progress = dayProgress();
        ExecutorService pool = Executors.newFixedThreadPool(5);
        final CountDownLatch latch = new CountDownLatch(qs.size());
        for (final Quote q : qs) {
            pool.execute(new Runnable() {
                @Override
                public void run() {
                    try {
                        for (int attempt = 0; attempt < 2 && !q.hasK; attempt++) {
                            String sina = get(SINA_KLINE + q.code + "&scale=240&ma=no&datalen=30", "UTF-8");
                            if (sina != null && fillSina(q, sina, progress)) break;
                            String tx = get(TX_KLINE + q.code + ",day,,,30,qfq", "UTF-8");
                            if (tx != null) fillTencent(q, tx, progress);
                        }
                    } catch (Exception ignore) {
                    } finally {
                        latch.countDown();
                    }
                }
            });
        }
        try {
            latch.await(35, TimeUnit.SECONDS);
        } catch (InterruptedException ignore) {
        }
        pool.shutdownNow();
    }

    /** 新浪日 K：[{day,open,high,low,close,volume}]，成交量单位是股 */
    private static boolean fillSina(Quote q, String body, double progress) throws org.json.JSONException {
        JSONArray a = new JSONArray(body);
        int n = a.length();
        if (n < 7) return false;
        double[] close = new double[n];
        double[] vol = new double[n];
        for (int i = 0; i < n; i++) {
            JSONObject o = a.optJSONObject(i);
            if (o == null) return false;
            close[i] = num(o.optString("close", ""));
            vol[i] = num(o.optString("volume", ""));
        }
        return fill(q, close, vol, progress, 1);
    }

    /** 腾讯日 K：data.{code}.day = [[日期,开,收,高,低,量(手)]] */
    private static boolean fillTencent(Quote q, String body, double progress) throws org.json.JSONException {
        JSONObject root = new JSONObject(body);
        JSONObject data = root.optJSONObject("data");
        if (data == null) return false;
        JSONObject o = data.optJSONObject(q.code);
        if (o == null) return false;
        JSONArray arr = o.optJSONArray("day");
        if (arr == null) arr = o.optJSONArray("qfqday");
        if (arr == null || arr.length() < 7) return false;
        int n = arr.length();
        double[] close = new double[n];
        double[] vol = new double[n];
        for (int i = 0; i < n; i++) {
            JSONArray row = arr.optJSONArray(i);
            if (row == null) return false;
            close[i] = num(row.optString(2, ""));
            vol[i] = num(row.optString(5, ""));
        }
        return fill(q, close, vol, progress, 100);   // 手 → 股
    }

    private static boolean fill(Quote q, double[] close, double[] vol, double progress, double volScale) {
        int n = close.length;
        double last = close[n - 1];
        double c5 = close[Math.max(0, n - 6)];
        double c20 = close[Math.max(0, n - 21)];
        if (last <= 0 || c5 <= 0 || c20 <= 0) return false;
        q.mom5 = (last / c5 - 1) * 100;
        q.mom20 = (last / c20 - 1) * 100;
        double sum = 0;
        int cnt = 0;
        for (int i = Math.max(0, n - 21); i < n - 1; i++) {
            sum += vol[i] * volScale;
            cnt++;
        }
        double avg = cnt > 0 ? sum / cnt : 0;
        // 盘中快照量只累计到当前时刻，按交易时间进度折算成全天预估量
        if (avg > 0 && q.volume > 0) q.volRatio = (q.volume / progress) / avg;
        q.hasK = true;
        return true;
    }

    /** 按一级板块聚合，板块内按成交额加权 */
    public static Map<String, Board> boards(List<Quote> qs) {
        Map<String, Board> map = new LinkedHashMap<>();
        for (Quote q : qs) {
            if (q.parent.equals("基准") || q.parent.isEmpty()) continue;
            Board b = map.get(q.parent);
            if (b == null) {
                b = new Board();
                b.parent = q.parent;
                map.put(q.parent, b);
            }
            b.etfs.add(q);
            b.n++;
            if (q.hasK) b.kOk++;
            b.amount += q.amount;
        }
        for (Board b : map.values()) {
            double w = 0, c = 0, m5 = 0, m20 = 0, vr = 0;
            for (Quote q : b.etfs) {
                double x = Math.max(1, Math.log10(1 + q.amount / 1e7));  // 成交额越大权重越高，但避免巨无霸独占
                w += x;
                c += q.chgPct * x;
                m5 += q.mom5 * x;
                m20 += q.mom20 * x;
                vr += q.volRatio * x;
            }
            if (w > 0) {
                b.chgPct = c / w;
                b.mom5 = m5 / w;
                b.mom20 = m20 / w;
                b.volRatio = vr / w;
            }
        }
        return map;
    }

    /** 宽基平均涨跌，作为板块超额的比较基准 */
    public static double benchmark(List<Quote> qs) {
        double sum = 0;
        int n = 0;
        for (Quote q : qs) {
            if (q.parent.equals("基准")) {
                sum += q.chgPct;
                n++;
            }
        }
        return n > 0 ? sum / n : 0;
    }

    /**
     * 当日已交易时间 / 全天 240 分钟。盘中的累计成交量只到当前时刻，
     * 不折算的话量能比会系统性小于 1，把所有板块误判成「缩量」。
     */
    public static double dayProgress() {
        java.util.Calendar c = java.util.Calendar.getInstance(java.util.Locale.CHINA);
        int now = c.get(java.util.Calendar.HOUR_OF_DAY) * 60 + c.get(java.util.Calendar.MINUTE);
        int open = 9 * 60 + 30, noon = 11 * 60 + 30, pm = 13 * 60, close = 15 * 60;
        int mins;
        if (now <= open) mins = 15;
        else if (now <= noon) mins = now - open;
        else if (now < pm) mins = 120;
        else if (now < close) mins = 120 + (now - pm);
        else mins = 240;
        return Math.min(1.0, Math.max(0.25, mins / 240.0));
    }

    public static String sign(double v) {
        return String.format(java.util.Locale.US, "%+.2f", v);
    }

    private static double num(String s) {
        try {
            return Double.parseDouble(s.trim());
        } catch (Exception e) {
            return 0;
        }
    }

    private static String get(String url, String charset) {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(url).openConnection();
            c.setConnectTimeout(7000);
            c.setReadTimeout(9000);
            c.setRequestProperty("User-Agent", UA);
            c.setRequestProperty("Referer", "https://finance.sina.com.cn/");
            c.setRequestProperty("Accept", "*/*");
            if (c.getResponseCode() != 200) return null;
            InputStream in = c.getInputStream();
            BufferedReader r = new BufferedReader(new InputStreamReader(in, charset));
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = r.readLine()) != null) sb.append(line).append('\n');
            r.close();
            return sb.toString();
        } catch (Exception e) {
            return null;
        } finally {
            if (c != null) c.disconnect();
        }
    }

    private EtfBoard() {
    }
}
