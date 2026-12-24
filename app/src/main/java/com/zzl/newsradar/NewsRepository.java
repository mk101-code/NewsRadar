package com.zzl.newsradar;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.Charset;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/** 数据仓库：联网多源抓取 + 本地缓存。App 不内置任何示例新闻，展示内容必须来自联网或最近一次成功缓存 */
public final class NewsRepository {

    private static final String CACHE_FILE = "news_cache.json";
    private static final int MAX_CACHE = 4000;
    /** 缓存始终保留最大 90 天，避免切短窗口时永久删掉长窗口历史 */
    public static final int MAX_WINDOW = 90;
    private static final String UA =
            "Mozilla/5.0 (Linux; Android 13; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/122 Mobile Safari/537.36";

    public static final class Feed {
        /** FLAG_TECH：只进「科技前沿」分组，不参与消息面信号与选股打分；
         *  FLAG_GMT_FIX：源把北京时间误标成 GMT，解析前把 pubDate 后缀改回 +0800 */
        public static final int FLAG_TECH = 1;
        public static final int FLAG_GMT_FIX = 2;

        public final String name;
        public final String baseUrl;
        public final int type;   // 1 = RSS, 2 = 新浪 JSON
        public final int pages;  // 新浪接口分页数，RSS 固定 1
        public final int flags;

        Feed(String name, String baseUrl, int type, int pages) {
            this(name, baseUrl, type, pages, 0);
        }

        Feed(String name, String baseUrl, int type, int pages, int flags) {
            this.name = name;
            this.baseUrl = baseUrl;
            this.type = type;
            this.pages = pages;
            this.flags = flags;
        }

        public boolean tech() {
            return (flags & FLAG_TECH) != 0;
        }

        public boolean gmtFix() {
            return (flags & FLAG_GMT_FIX) != 0;
        }

        String url(int page) {
            if (pages <= 1 || page <= 1) return baseUrl;
            return baseUrl + "&page=" + page;
        }
    }

    /** 按来源名判断是否为科技前沿源；缓存里的旧条目也能据此重新归类 */
    public static boolean isTechSource(String source) {
        if (source == null) return false;
        for (Feed f : FEEDS) if (f.tech() && f.name.equals(source)) return true;
        return false;
    }

    /**
     * 只保留实测当前持续更新的源（2026-12-24 全部实测：当天有更新、有时间、有原文链接）。
     * 已剔除：人民网 RSS（停在 2025-06）、新浪 lid=2510/2511/2514（停在数月前）、
     * 36氪 /feed（返回 HTML 而非 RSS）、第一财经 / 上海证券报 / 经济观察报（404/403）、虎嗅（单次 2MB 过大）。
     */
    public static final Feed[] FEEDS = {
            // 中新网 RSS：时政、财经、国际、滚动、要闻、社会、文化、健康、教育（每源约 20~30 条，UTF-8）
            new Feed("中新网·国内", "https://www.chinanews.com.cn/rss/china.xml", 1, 1),
            new Feed("中新网·滚动", "https://www.chinanews.com.cn/rss/scroll-news.xml", 1, 1),
            new Feed("中新网·要闻", "https://www.chinanews.com.cn/rss/importnews.xml", 1, 1),
            new Feed("中新网·财经", "https://www.chinanews.com.cn/rss/finance.xml", 1, 1),
            new Feed("中新网·国际", "https://www.chinanews.com.cn/rss/world.xml", 1, 1),
            new Feed("中新网·社会", "https://www.chinanews.com.cn/rss/society.xml", 1, 1),
            new Feed("中新网·文化", "https://www.chinanews.com.cn/rss/culture.xml", 1, 1),
            new Feed("中新网·健康", "https://www.chinanews.com.cn/rss/health.xml", 1, 1),
            new Feed("中新网·教育", "https://www.chinanews.com.cn/rss/edu.xml", 1, 1),
            // 新浪滚动新闻接口 JSON：要闻 / 财经 / 证券 / 科技 / 环球市场（每页 50 条，多页扩大覆盖）
            new Feed("新浪要闻", "https://feed.mix.sina.com.cn/api/roll/get?pageid=153&lid=2509&num=50", 2, 2),
            new Feed("新浪财经", "https://feed.mix.sina.com.cn/api/roll/get?pageid=153&lid=2516&num=50", 2, 3),
            new Feed("新浪证券", "https://feed.mix.sina.com.cn/api/roll/get?pageid=153&lid=2517&num=50", 2, 3),
            new Feed("新浪科技", "https://feed.mix.sina.com.cn/api/roll/get?pageid=153&lid=2515&num=50", 2, 2),
            new Feed("新浪环球市场", "https://feed.mix.sina.com.cn/api/roll/get?pageid=153&lid=2518&num=50", 2, 2),
            // 财经/科技媒体 RSS（均实测当天更新、带发布时间与原文链接）
            new Feed("华尔街见闻", "https://dedicated.wallstreetcn.com/rss.xml", 1, 1),
            new Feed("界面新闻", "https://a.jiemian.com/index.php?m=article&a=rss", 1, 1),
            new Feed("IT之家", "https://www.ithome.com/rss/", 1, 1),
            new Feed("少数派", "https://sspai.com/feed", 1, 1),
            // 科技前沿分组：2026-12-24 逐个实测可用（当天更新、带 pubDate 与原文链接、体积合理）。
            // 这一组只用于浏览，明确不进入 NewsSignal / ImpactAnalyzer / 选股打分，避免把
            // 纯研究进展（如 JEPA 真机演示）当成 A 股可交易的利好信号。
            // 剔除：36氪 不带 www 的 /feed 与快讯（返回 HTML）、机器之心与品玩（HTML）、
            // 极客公园（403）、虎嗅（WAF 拦截 / 单次 3MB 截断）、雷锋网（772KB，单条描述过长）。
            // 36氪正确的 RSS 在 www.36kr.com/feed，pubDate 为 "yyyy-MM-dd HH:mm:ss  +0800"，
            // 已由 Util.parseDate 规整空格后支持。
            new Feed("科技前沿·InfoQ", "https://www.infoq.cn/feed", 1, 1,
                    Feed.FLAG_TECH | Feed.FLAG_GMT_FIX),
            new Feed("科技前沿·量子位", "https://www.qbitai.com/feed", 1, 1, Feed.FLAG_TECH),
            new Feed("科技前沿·36氪", "https://www.36kr.com/feed", 1, 1, Feed.FLAG_TECH),
            new Feed("科技前沿·Solidot", "https://www.solidot.org/index.rss", 1, 1, Feed.FLAG_TECH),
            new Feed("科技前沿·开源中国", "https://www.oschina.net/news/rss", 1, 1, Feed.FLAG_TECH),
            new Feed("科技前沿·钛媒体", "https://www.tmtpost.com/feed", 1, 1, Feed.FLAG_TECH)
    };

    public static final class Result {
        public final List<NewsItem> items = new ArrayList<>();
        public final List<String> log = new ArrayList<>();
        public int fresh = 0;        // 本轮联网取到且时间可用的条数（近 90 天，非未来时间）
        public int added = 0;        // 相对本地缓存新增的条数
        public int sourceOk = 0;     // 返回有效内容的新闻源数
        public long fetchedAt = 0L;  // 本轮抓取完成时间
    }

    private NewsRepository() {
    }

    /** 联网抓取全部分组，只接受有可信发布时间且在 90 天内的内容；与本地缓存合并、去重、分类。
     *  只有至少一个有效源时才写回缓存，全部失败不会覆盖上次成功缓存。 */
    public static Result refresh(Context ctx) {
        final Result res = new Result();
        final long now = System.currentTimeMillis();
        final long minTime = now - MAX_WINDOW * 86400000L;
        final long maxTime = now + 60 * 60 * 1000L;  // 容忍媒体与手机之间最多 1 小时时钟偏差
        final List<List<NewsItem>> bucket = new ArrayList<>();
        for (int i = 0; i < FEEDS.length; i++) bucket.add(null);

        // 24 个源并发 6 路：比 4 路更快拉完，单源失败不影响其它源
        ExecutorService pool = Executors.newFixedThreadPool(6);
        final CountDownLatch latch = new CountDownLatch(FEEDS.length);
        for (int i = 0; i < FEEDS.length; i++) {
            final int idx = i;
            pool.execute(new Runnable() {
                @Override
                public void run() {
                    try {
                        bucket.set(idx, fetchOne(FEEDS[idx]));
                    } catch (Exception ignore) {
                        bucket.set(idx, new ArrayList<NewsItem>());
                    } finally {
                        latch.countDown();
                    }
                }
            });
        }
        try {
            latch.await(40, TimeUnit.SECONDS);
        } catch (InterruptedException ignore) {
        }
        pool.shutdownNow();
        res.fetchedAt = System.currentTimeMillis();  // 以网络抓取完成时刻作为“更新于”，不是发起时刻

        Map<String, NewsItem> map = new LinkedHashMap<>();
        Set<String> freshKeys = new HashSet<>();
        int fresh = 0;
        for (int i = 0; i < FEEDS.length; i++) {
            List<NewsItem> list = bucket.get(i);
            int rawN = list == null ? 0 : list.size();
            long newestRaw = 0L;
            List<NewsItem> valid = new ArrayList<>();
            if (list != null) {
                for (NewsItem it : list) {
                    if (it.time > newestRaw) newestRaw = it.time;
                    // 没有发布时间、超出 90 天或来自未来的条目一律不采用，避免旧闻冒充实时
                    if (it.time > minTime && it.time <= maxTime) valid.add(it);
                }
            }
            fresh += valid.size();
            if (!valid.isEmpty()) {
                res.sourceOk++;
                putAll(map, valid);
                for (NewsItem it : valid) freshKeys.add(it.key());
                long newest = 0L;
                for (NewsItem it : valid) if (it.time > newest) newest = it.time;
                res.log.add(FEEDS[i].name + "：" + valid.size() + " 条（最新 "
                        + new SimpleDateFormat("MM-dd HH:mm", Locale.CHINA).format(new Date(newest)) + "）");
            } else if (rawN > 0 && newestRaw > 0) {
                res.log.add(FEEDS[i].name + "：0 条可用（源最新 "
                        + new SimpleDateFormat("yyyy-MM-dd", Locale.CHINA).format(new Date(newestRaw))
                        + "，已超出 90 天或时间异常）");
            } else if (rawN > 0) {
                res.log.add(FEEDS[i].name + "：" + rawN + " 条但都缺发布时间，未采用");
            } else {
                res.log.add(FEEDS[i].name + "：联网失败/无返回");
            }
        }
        res.fresh = fresh;

        // 与缓存合并：只保留时间可信且在 90 天内的旧条目
        List<NewsItem> cache = loadCache(ctx);
        Set<String> cacheKeys = new HashSet<>();
        if (cache != null) {
            for (NewsItem it : cache) {
                if (it.time > minTime && it.time <= maxTime) {
                    cacheKeys.add(it.key());
                    putAll(map, java.util.Collections.singletonList(it));
                }
            }
        }
        for (String k : freshKeys) {
            if (!cacheKeys.contains(k)) res.added++;
        }

        List<NewsItem> merged = new ArrayList<>(map.values());
        List<NewsItem> keep = new ArrayList<>();
        for (NewsItem it : merged) {
            if (it.time > minTime && it.time <= maxTime) {
                // 去重后按最终保留的来源重新判定分组，避免同标题被转载源覆盖时标记错乱
                it.tech = isTechSource(it.source);
                Classifier.classify(it);
                keep.add(it);
            }
        }
        sortDesc(keep);
        // 上限保护：缓存不超过 4000 条，避免长期使用后占用膨胀、列表变慢
        if (keep.size() > MAX_CACHE) {
            keep = new ArrayList<>(keep.subList(0, MAX_CACHE));
        }
        // 全部源都失败时不写缓存、不改变“最后成功联网时间”
        if (res.fresh > 0) saveCache(ctx, keep);
        res.items.addAll(keep);
        return res;
    }

    /** 只读本地缓存（启动时先显示，避免白屏） */
    public static List<NewsItem> loadCache(Context ctx) {
        List<NewsItem> out = new ArrayList<>();
        try {
            File f = new File(ctx.getFilesDir(), CACHE_FILE);
            if (!f.exists()) return out;
            String json = new String(readAll(new java.io.FileInputStream(f)), Charset.forName("UTF-8"));
            out.addAll(parseJson(json));
        } catch (Exception ignore) {
        }
        return out;
    }

    public static List<NewsItem> parseJson(String json) {
        List<NewsItem> out = new ArrayList<>();
        try {
            JSONArray arr = new JSONArray(json);
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                NewsItem it = new NewsItem();
                it.title = o.optString("t", "");
                it.url = o.optString("u", "");
                it.source = o.optString("s", "");
                it.summary = o.optString("m", "");
                it.time = o.optLong("d", 0L);
                it.tech = o.optInt("x", 0) == 1 || isTechSource(it.source);
                if (it.title.length() >= 6) out.add(it);
            }
        } catch (Exception ignore) {
        }
        return out;
    }

    public static void saveCache(Context ctx, List<NewsItem> items) {
        try {
            JSONArray arr = new JSONArray();
            for (NewsItem it : items) {
                JSONObject o = new JSONObject();
                o.put("t", it.title);
                o.put("u", it.url);
                o.put("s", it.source);
                o.put("m", it.summary);
                o.put("d", it.time);
                if (it.tech) o.put("x", 1);
                arr.put(o);
            }
            Util.atomicWrite(new File(ctx.getFilesDir(), CACHE_FILE),
                    arr.toString().getBytes(Charset.forName("UTF-8")));
        } catch (Exception ignore) {
        }
    }

    private static void putAll(Map<String, NewsItem> map, List<NewsItem> list) {
        if (list == null) return;
        for (NewsItem it : list) {
            String k = it.key();
            if (k.isEmpty()) continue;
            NewsItem old = map.get(k);
            if (old == null) {
                map.put(k, it);
            } else if (it.authority > old.authority || (it.authority == old.authority && it.time > old.time)) {
                map.put(k, it);
            }
        }
    }

    public static void sortDesc(List<NewsItem> list) {
        java.util.Collections.sort(list, new java.util.Comparator<NewsItem>() {
            @Override
            public int compare(NewsItem a, NewsItem b) {
                if (a.time == b.time) return 0;
                return a.time > b.time ? -1 : 1;
            }
        });
    }

    private static List<NewsItem> fetchOne(Feed feed) {
        List<NewsItem> out = new ArrayList<>();
        for (int page = 1; page <= Math.max(1, feed.pages); page++) {
            try {
                Raw raw = httpGetRaw(feed.url(page));
                if (raw == null || raw.data.length == 0) continue;
                List<NewsItem> batch;
                if (feed.type == 2) {
                    batch = SinaParser.parse(raw.text, feed.name);
                } else {
                    byte[] data = raw.data;
                    if (feed.gmtFix()) {
                        // InfoQ 把北京时间误标成 GMT，直接解析会整体偏移 8 小时落到「未来」而被丢弃
                        data = raw.text.replace("GMT</pubDate>", "+0800</pubDate>")
                                .getBytes(Charset.forName(raw.charset));
                    }
                    // 把原始字节和探测到的编码一起交给 XML 解析器，避免 GBK 源乱码
                    batch = RssParser.parse(new java.io.ByteArrayInputStream(data),
                            feed.name, raw.charset);
                }
                for (NewsItem it : batch) it.tech = feed.tech();
                out.addAll(batch);
            } catch (Exception ignore) {
            }
        }
        return out;
    }

    /** 原始响应 + 探测到的编码 + 解码后的文本 */
    private static final class Raw {
        final byte[] data;
        final String charset;
        final String text;
        Raw(byte[] data, String charset, String text) {
            this.data = data;
            this.charset = charset;
            this.text = text;
        }
    }

    private static Raw httpGetRaw(String urlStr) {
        HttpURLConnection conn = null;
        try {
            URL url = new URL(urlStr);
            conn = (HttpURLConnection) url.openConnection();
            conn.setConnectTimeout(10000);
            conn.setReadTimeout(12000);
            conn.setRequestProperty("User-Agent", UA);
            conn.setRequestProperty("Accept", "*/*");
            conn.setInstanceFollowRedirects(true);
            int code = conn.getResponseCode();
            if (code != 200) return null;
            byte[] data;
            try (InputStream in = conn.getInputStream()) {
                data = readAll(in);
            }
            String enc = "UTF-8";
            String ct = conn.getContentType();
            if (ct != null) {
                String l = ct.toLowerCase(Locale.US);
                if (l.contains("gb2312") || l.contains("gbk")) enc = "GBK";
            }
            String body = new String(data, Charset.forName(enc));
            String probe = body.substring(0, Math.min(512, body.length())).toLowerCase(Locale.US);
            if (probe.contains("charset=gb2312") || probe.contains("charset=\"gb2312\"")
                    || probe.contains("charset=gbk") || probe.contains("charset=\"gbk\"")
                    || probe.contains("encoding=\"gb2312\"") || probe.contains("encoding=\"gbk\"")
                    || probe.contains("encoding='gb2312'") || probe.contains("encoding='gbk'")) {
                enc = "GBK";
                body = new String(data, Charset.forName("GBK"));
            }
            return new Raw(data, enc, body);
        } catch (Exception e) {
            return null;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private static byte[] readAll(InputStream in) throws Exception {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
        in.close();
        return bos.toByteArray();
    }
}
