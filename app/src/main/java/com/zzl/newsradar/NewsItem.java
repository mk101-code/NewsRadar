package com.zzl.newsradar;

import java.util.ArrayList;
import java.util.List;

/** 一条新闻及其分类结果 */
public class NewsItem {

    public static final int CAT_OTHER = 0;
    public static final int CAT_CHINA = 1;
    public static final int CAT_US = 2;
    public static final int CAT_FOREIGN = 3;
    public static final int CAT_MIXED = 4;

    public String title = "";
    public String url = "";
    public String source = "";
    public String summary = "";
    public long time = 0L;

    public int cat = CAT_OTHER;
    /** 科技前沿分组标记：只在资讯页第 4 个页签展示，不参与消息面信号与选股打分 */
    public boolean tech = false;
    public List<String> industries = new ArrayList<>();
    public int authority = 2;
    public boolean policy = false;
    public boolean prediction = false;
    public int sentiment = 0;
    public String impact = "";
    public String tag = "";

    public String catName() {
        switch (cat) {
            case CAT_CHINA:
                return "中国";
            case CAT_US:
                return "美国";
            case CAT_FOREIGN:
                return "中外结合";
            case CAT_MIXED:
                return "中外结合";
            default:
                return "其他";
        }
    }

    public String key() {
        StringBuilder sb = new StringBuilder(title.length());
        for (int i = 0; i < title.length(); i++) {
            char c = title.charAt(i);
            if (Character.isLetterOrDigit(c)) {
                sb.append(Character.toLowerCase(c));
            }
        }
        return sb.toString();
    }
}
