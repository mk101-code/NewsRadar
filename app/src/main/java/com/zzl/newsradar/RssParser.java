package com.zzl.newsradar;

import android.util.Xml;

import org.xmlpull.v1.XmlPullParser;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;

/** RSS / Atom 解析，只用系统自带的 XmlPullParser，不引入任何第三方库 */
public final class RssParser {

    private RssParser() {
    }

    public static List<NewsItem> parse(InputStream in, String sourceName) {
        return parse(in, sourceName, "UTF-8");
    }

    public static List<NewsItem> parse(InputStream in, String sourceName, String encoding) {
        List<NewsItem> out = new ArrayList<>();
        try {
            XmlPullParser p = Xml.newPullParser();
            p.setInput(in, encoding == null ? "UTF-8" : encoding);
            int ev;
            NewsItem cur = null;
            while ((ev = p.next()) != XmlPullParser.END_DOCUMENT) {
                if (ev == XmlPullParser.START_TAG) {
                    String name = p.getName();
                    if ("item".equalsIgnoreCase(name) || "entry".equalsIgnoreCase(name)) {
                        cur = new NewsItem();
                        cur.source = sourceName;
                    } else if (cur != null) {
                        if ("title".equalsIgnoreCase(name)) {
                            if (cur.title.isEmpty()) cur.title = clean(p);
                        } else if ("link".equalsIgnoreCase(name)) {
                            String href = p.getAttributeValue(null, "href");
                            if (href != null && href.startsWith("http")) {
                                cur.url = href.trim();
                                skip(p);
                            } else if (cur.url.isEmpty()) {
                                String t = clean(p);
                                if (t.startsWith("http")) cur.url = t;
                            }
                        } else if ("description".equalsIgnoreCase(name)
                                || "summary".equalsIgnoreCase(name)
                                || "content".equalsIgnoreCase(name)) {
                            if (cur.summary.isEmpty()) cur.summary = Util.strip(clean(p));
                        } else if ("pubDate".equalsIgnoreCase(name)
                                || "published".equalsIgnoreCase(name)
                                || "updated".equalsIgnoreCase(name)) {
                            if (cur.time == 0L) cur.time = Util.parseDate(clean(p));
                        }
                    }
                } else if (ev == XmlPullParser.END_TAG) {
                    String name = p.getName();
                    if (("item".equalsIgnoreCase(name) || "entry".equalsIgnoreCase(name)) && cur != null) {
                        if (cur.title != null && cur.title.length() >= 6) out.add(cur);
                        cur = null;
                    }
                }
            }
        } catch (Exception ignore) {
        }
        return out;
    }

    private static String clean(XmlPullParser p) {
        try {
            String t = p.nextText();
            return t == null ? "" : Util.strip(t);
        } catch (Exception e) {
            return "";
        }
    }

    private static void skip(XmlPullParser p) {
        try {
            if (p.isEmptyElementTag()) return;
            int depth = 1;
            while (depth > 0) {
                int ev = p.next();
                if (ev == XmlPullParser.START_TAG) depth++;
                else if (ev == XmlPullParser.END_TAG) depth--;
                else if (ev == XmlPullParser.END_DOCUMENT) break;
            }
        } catch (Exception ignore) {
        }
    }
}
