package com.zzl.newsradar;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 本地规则引擎：给新闻打上 地域分类 / 行业标签 / 权威度 / 政策属性 / 预测属性 / 影响倾向。
 * 全部为关键词规则，不联网、不调用大模型，结果可解释、可复现。
 */
public final class Classifier {

    // ---------- 地域关键词 ----------
    private static final String[] CN = {
            "中国", "我国", "国内", "国务院", "中央", "全国", "发改委", "工信部", "财政部",
            "央行", "人民银行", "证监会", "商务部", "海关总署", "国资委", "金融监管总局",
            "人民币", "沪指", "上证", "深证", "创业板", "科创板", "港股", "A股", "北交所",
            "央企", "国企", "地方政府", "两会", "十五五", "十四五", "中央经济工作会议",
            "政治局", "国常会", "国家统计局", "市场监管总局", "税务总局", "国常会议",
            "深圳", "上海", "北京", "广东", "江苏", "浙江", "山东", "四川", "河南", "湖北",
            "安徽", "福建", "湖南", "河北", "陕西", "重庆", "天津", "长三角", "粤港澳",
            "京津冀", "雄安", "海南自贸港", "一带一路", "全国统一大市场"
    };

    private static final String[] US = {
            "美国", "美方", "白宫", "特朗普", "拜登", "美联储", "鲍威尔", "国会", "参议院",
            "众议院", "五角大楼", "硅谷", "华尔街", "纳斯达克", "纳指", "道琼斯", "道指",
            "标普", "美元", "美股", "美债", "美元指数", "共和党", "民主党", "美国大选",
            "洛杉矶", "加州", "纽约", "华盛顿", "美国商务部", "美国财政部", "美国国会",
            "美国经济", "美国市场", "美国股市", "美国通胀", "美国就业", "美国联邦"
    };

    private static final String[] FOREIGN = {
            "欧盟", "欧洲", "欧元区", "德国", "法国", "英国", "意大利", "西班牙", "荷兰",
            "日本", "韩国", "俄罗斯", "乌克兰", "印度", "越南", "泰国", "印尼", "马来西亚",
            "新加坡", "菲律宾", "澳大利亚", "新西兰", "加拿大", "巴西", "阿根廷", "墨西哥",
            "沙特", "阿联酋", "伊朗", "以色列", "土耳其", "埃及", "南非", "东盟", "中东",
            "非洲", "拉美", "海外", "全球", "世界银行", "IMF", "国际货币基金组织",
            "OPEC", "欧佩克", "世贸组织", "WTO", "欧洲央行", "日本央行", "英国央行",
            "国际油价", "原油", "黄金", "大宗商品", "新兴市场", "日元", "英镑", "欧元",
            "跨国", "外资", "出口国"
    };

    /** 出现这些词基本可以判定为中外互动议题 */
    private static final String[] MIXED = {
            "中美", "中欧", "中日", "中俄", "中英", "中法", "中韩", "对华", "涉华",
            "中国与美国", "双边关系", "经贸磋商", "反制"
    };

    // 细分赛道词典统一放在 Sector（板块 → 具体赛道），新闻与选股共用一套口径

    // ---------- 政策 / 经济 / 预测 ----------
    private static final String[] POLICY = {
            "政策", "规划", "意见", "通知", "条例", "办法", "方案", "部署", "决定", "发文",
            "国务院", "发改委", "财政部", "央行", "工信部", "商务部", "海关总署", "证监会",
            "监管", "立法", "法案", "关税", "制裁", "出口管制", "实体清单", "补贴", "退税",
            "降准", "降息", "税收", "预算", "赤字", "专项债", "国债", "刺激", "十五五",
            "五年规划", "白宫", "美联储", "议息", "国会", "行政令", "备忘录", "清单"
    };

    private static final String[] ECON = {
            "GDP", "CPI", "PPI", "PMI", "社融", "信贷", "进出口", "外贸", "投资", "消费",
            "就业", "失业率", "通胀", "通缩", "汇率", "利率", "债市", "股市", "财政收入",
            "工业增加值", "零售总额", "固定资产投资", "贸易顺差", "逆差", "外汇储备",
            "经济增速", "经济数据", "市值", "融资", "营收", "利润"
    };

    private static final String[] PREDICT = {
            "预计", "预测", "有望", "预期", "或将", "分析师", "机构认为", "展望", "前瞻",
            "测算", "料将", "将会", "有望达到", "目标价", "评级", "研报", "判断"
    };

    private static final String[] IMPACT_NEG = {
            "制裁", "加征", "关税", "限制", "禁令", "封锁", "出口管制", "实体清单", "反倾销",
            "调查", "脱钩", "断供", "下滑", "亏损", "裁员", "减产", "违约", "暴雷", "暴跌",
            "下调", "风险", "冲击", "压力", "萎缩", "退市", "放缓", "低迷", "预警", "审查"
    };

    private static final String[] IMPACT_POS = {
            "增长", "回升", "突破", "获批", "签约", "合作", "扩产", "中标", "减税", "补贴",
            "支持", "利好", "创新高", "超预期", "回暖", "提振", "放宽", "降准",
            "降息", "上调", "扩容", "复苏", "投产", "落地", "加快"
    };

    private Classifier() {
    }

    public static void classify(NewsItem it) {
        String text = (it.title == null ? "" : it.title) + "。"
                + (it.summary == null ? "" : it.summary);

        int cn = hits(text, CN);
        int us = hits(text, US);
        int fo = hits(text, FOREIGN);

        if (hits(text, MIXED) > 0) {
            it.cat = NewsItem.CAT_MIXED;
        } else if (cn >= 2 && (us >= 2 || fo >= 2)) {
            // 仅当双方都有足够多的独立信号才判中外结合，避免并列提及被误判
            it.cat = NewsItem.CAT_MIXED;
        } else if (us >= 2 || (us == 1 && cn == 0)) {
            it.cat = NewsItem.CAT_US;
        } else if (fo >= 2 && cn == 0) {
            it.cat = NewsItem.CAT_FOREIGN;
        } else if (cn > 0) {
            it.cat = NewsItem.CAT_CHINA;
        } else {
            it.cat = NewsItem.CAT_OTHER;
        }

        // 兜底：按来源频道判断，避免大量新闻落进"其他"
        if (it.cat == NewsItem.CAT_OTHER) {
            String src = it.source == null ? "" : it.source;
            if (src.contains("环球") || src.contains("国际") || src.contains("海外")) {
                it.cat = NewsItem.CAT_FOREIGN;
            } else {
                it.cat = NewsItem.CAT_CHINA;
            }
        }

        // 细分赛道标签（板块下的具体赛道，例如 半导体 → 半导体设备）
        it.industries.clear();
        it.industries.addAll(Sector.matchNews(text));

        it.policy = hits(text, POLICY) > 0 || hits(text, ECON) > 0;
        it.prediction = hits(text, PREDICT) > 0;

        int neg = hits(text, IMPACT_NEG);
        int pos = hits(text, IMPACT_POS);
        int s = pos - neg;
        if (s > 2) s = 2;
        if (s < -2) s = -2;
        it.sentiment = s;

        it.authority = authorityOf(it.source, it.policy, hits(text, POLICY));

        it.tag = pickTag(it, text);
        it.impact = impactLine(it);
    }

    private static String pickTag(NewsItem it, String text) {
        if (it.prediction && it.policy) return "政策预判";
        if (it.policy) return "政策/经济";
        if (it.prediction) return "机构预测";
        return "";
    }

    private static String impactLine(NewsItem it) {
        String dir;
        if (it.sentiment <= -1) {
            dir = "利空偏空 · 相关行业短期承压";
        } else if (it.sentiment >= 1) {
            dir = "偏多 · 相关行业有望受益";
        } else {
            dir = "中性 · 需持续跟踪";
        }
        String scope;
        switch (it.cat) {
            case NewsItem.CAT_CHINA:
                scope = "国内政策/经济层面";
                break;
            case NewsItem.CAT_US:
                scope = "美方动向外溢";
                break;
            case NewsItem.CAT_FOREIGN:
                scope = "国际市场传导";
                break;
            case NewsItem.CAT_MIXED:
                scope = "中美/中外互动";
                break;
            default:
                scope = "行业自身";
        }
        return scope + "：" + dir;
    }

    /** 权威度 1~5：央媒、部委口径最高 */
    public static int authorityOf(String source, boolean policy, int policyHits) {
        int a = 2;
        if (source == null) source = "";
        if (source.contains("人民") || source.contains("新华") || source.contains("央视")
                || source.contains("中国政府") || source.contains("经济日报")
                || source.contains("求是") || source.contains("光明日报")) {
            a = 5;
        } else if (source.contains("中新") || source.contains("证券时报")
                || source.contains("上海证券报") || source.contains("中国证券报")
                || source.contains("第一财经") || source.contains("经济参考")
                || source.contains("环球时报") || source.contains("参考消息")) {
            a = 4;
        } else if (source.contains("新浪") || source.contains("财经")
                || source.contains("环球市场") || source.contains("界面")
                || source.contains("澎湃") || source.contains("证券日报")) {
            a = 3;
        }
        if (policy && policyHits >= 2) a = Math.min(5, a + 1);
        return a;
    }

    private static int hits(String text, String[] keys) {
        int n = 0;
        for (String k : keys) {
            if (containsKeyword(text, k)) n++;
        }
        return n;
    }

    /** 英文/数字关键词加词边界，避免 "AI" 命中 "AIR"、"IPO" 命中其它长词 */
    private static boolean containsKeyword(String text, String k) {
        boolean ascii = isAsciiKey(k);
        int from = 0;
        while (true) {
            int i = text.indexOf(k, from);
            if (i < 0) return false;
            int end = i + k.length();
            boolean leftOk = !ascii || i == 0 || !isWordChar(text.charAt(i - 1));
            boolean rightOk = !ascii || end == text.length() || !isWordChar(text.charAt(end));
            if (leftOk && rightOk) return true;
            from = i + 1;
        }
    }

    private static boolean isAsciiKey(String k) {
        for (int i = 0; i < k.length(); i++) {
            char c = k.charAt(i);
            if (!((c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9'))) {
                return false;
            }
        }
        return true;
    }

    private static boolean isWordChar(char c) {
        return (c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z')
                || (c >= '0' && c <= '9') || c == '_';
    }

    public static Set<String> allIndustries() {
        return new LinkedHashSet<>(Sector.trackNames());
    }

    /** 资讯页筛选用的细分赛道列表 */
    public static List<String> industryList() {
        return Sector.trackNames();
    }
}
