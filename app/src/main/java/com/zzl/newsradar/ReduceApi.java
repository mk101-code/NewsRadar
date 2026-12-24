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
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * 公告扫描：只查选出来的前若干只，看有没有减持公告 / 减持计划。
 * 全市场逐只查不现实，所以只给"你正要看的票"补这一层信息。
 */
public final class ReduceApi {

    private static final String URL_TMPL =
            "https://np-anotice-stock.eastmoney.com/api/security/ann?sr=-1&page_size=50"
                    + "&ann_type=A&client_source=web&stock_list=";
    /** 只认最近 120 天内的减持公告，与说明口径一致 */
    private static final int MAX_DAYS = 120;

    private ReduceApi() {
    }

    /** 给前 max 只补充减持标记，原地修改；返回成功查到公告数据的股票代码 */
    public static Set<String> enrich(List<Stock> stocks, int max) {
        final Set<String> ok = Collections.synchronizedSet(new HashSet<String>());
        if (stocks == null || stocks.isEmpty()) return ok;
        List<Stock> target = new ArrayList<>(stocks.subList(0, Math.min(max, stocks.size())));
        final CountDownLatch latch = new CountDownLatch(target.size());
        ExecutorService es = Executors.newFixedThreadPool(4);
        for (final Stock s : target) {
            es.execute(new Runnable() {
                @Override
                public void run() {
                    try {
                        if (scan(s)) ok.add(s.code);
                    } catch (Exception ignore) {
                    } finally {
                        latch.countDown();
                    }
                }
            });
        }
        try {
            latch.await(30, TimeUnit.SECONDS);
        } catch (InterruptedException ignore) {
        }
        es.shutdownNow();
        return ok;
    }

    private static boolean scan(Stock s) {
        // 翻 2 页（最多 100 条公告），覆盖近 120 天
        boolean gotData = false;
        for (int page = 1; page <= 2; page++) {
            String body = get(URL_TMPL + s.code + "&page_index=" + page);
            if (body == null) return gotData;
            try {
                JSONObject root = new JSONObject(body);
                JSONObject data = root.optJSONObject("data");
                if (data == null) return gotData;
                JSONArray list = data.optJSONArray("list");
                if (list == null || list.length() == 0) return gotData;
                gotData = true;
                for (int i = 0; i < list.length(); i++) {
                    JSONObject o = list.optJSONObject(i);
                    if (o == null) continue;
                    // 公告按时间倒序：遇到超过 120 天的即可停止
                    String nd = o.optString("notice_date", "");
                    if (!nd.isEmpty() && !Util.withinDays(nd, MAX_DAYS)) return true;
                    String title = o.optString("title", "");
                    if (title.isEmpty() || !title.contains("减持")) continue;
                    boolean plan = title.contains("计划") || title.contains("拟减持")
                            || title.contains("预披露") || title.contains("减持股份的预");
                    if (plan) {
                        s.reduceFlag = 2;
                        s.reduceTitle = title;
                        return true;
                    }
                    if (s.reduceFlag < 1) {
                        s.reduceFlag = 1;
                        s.reduceTitle = title;
                    }
                }
            } catch (Exception ignore) {
                return gotData;
            }
        }
        return gotData;
    }

    /** 带一次重试的 GET，公告接口偶发超时时不至于白查一只票 */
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
            conn.setConnectTimeout(8000);
            conn.setReadTimeout(10000);
            conn.setRequestProperty("User-Agent",
                    "Mozilla/5.0 (Linux; Android 13; Mobile) AppleWebKit/537.36 Chrome/122 Mobile Safari/537.36");
            conn.setRequestProperty("Referer", "https://data.eastmoney.com/");
            if (conn.getResponseCode() != 200) return null;
            try (InputStream in = conn.getInputStream()) {
                ByteArrayOutputStream bos = new ByteArrayOutputStream();
                byte[] buf = new byte[8192];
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
