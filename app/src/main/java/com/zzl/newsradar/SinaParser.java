package com.zzl.newsradar;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/** 新浪滚动新闻接口解析（返回 JSON） */
public final class SinaParser {

    private SinaParser() {
    }

    public static List<NewsItem> parse(String json, String sourceName) {
        List<NewsItem> out = new ArrayList<>();
        try {
            JSONObject root = new JSONObject(json);
            JSONObject result = root.optJSONObject("result");
            if (result == null) return out;
            JSONArray data = result.optJSONArray("data");
            if (data == null) return out;
            for (int i = 0; i < data.length(); i++) {
                JSONObject o = data.optJSONObject(i);
                if (o == null) continue;
                NewsItem it = new NewsItem();
                it.title = Util.strip(o.optString("title", ""));
                it.url = o.optString("url", "");
                if (it.url.isEmpty()) it.url = o.optString("wapurl", "");
                String media = o.optString("media_name", "");
                it.source = media.isEmpty() ? sourceName : media;
                it.summary = Util.strip(o.optString("intro", o.optString("summary", "")));
                String ct = o.optString("ctime", "0");
                try {
                    long sec = Long.parseLong(ct);
                    if (sec > 0) it.time = sec * 1000L;
                } catch (Exception ignore) {
                }
                if (it.title.length() >= 6) out.add(it);
            }
        } catch (Exception ignore) {
        }
        return out;
    }
}
