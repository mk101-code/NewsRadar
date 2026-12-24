package com.zzl.newsradar;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * A 股板块 / 细分赛道词典。
 * 一级板块下面细到具体赛道（半导体 → 半导体设备 / 半导体材料 / 先进封装 …），
 * 每个赛道带新闻关键词与 A 股代表股代码，用于：
 * 1) 新闻按赛道聚合偏多偏空；2) 从全市场里落具体到个股；3) 篮子做量化检验。
 * 全部是本地可解释规则，不联网、不调用大模型。
 */
public final class Sector {

    public static final class Track {
        public final String parent;
        public final String name;
        public final String[] kw;
        public final String[] codes;

        Track(String parent, String name, String kw, String codes) {
            this.parent = parent;
            this.name = name;
            this.kw = kw.split(",");
            this.codes = codes.isEmpty() ? new String[0] : codes.split(",");
        }
    }

    private static final List<Track> TRACKS = new ArrayList<>();

    private static void add(String parent, String name, String kw, String codes) {
        TRACKS.add(new Track(parent, name, kw, codes));
    }

    static {
        // ---------------- 半导体 ----------------
        add("半导体", "半导体设备", "半导体设备,光刻机,刻蚀机,薄膜沉积,量检测设备,晶圆设备,北方华创,中微公司,拓荆科技,芯源微,华海清科,长川科技",
                "002371,688012,688072,688037,688120,300604,300567,603690,600641");
        add("半导体", "半导体材料", "半导体材料,硅片,靶材,电子特气,光刻胶,CMP抛光,封装材料,沪硅产业,安集科技,鼎龙股份",
                "688126,688019,300054,002409,300666,300346,688268,605358");
        add("半导体", "芯片设计", "芯片设计,CPU,GPU,SoC,MCU,海光信息,寒武纪,龙芯中科,澜起科技,兆易创新,瑞芯微",
                "688041,688256,688047,688008,603986,300223,603893,300458,688521");
        add("半导体", "存储芯片", "存储芯片,内存,DRAM,NAND,HBM,存储器,江波龙,佰维存储,德明利",
                "603986,300223,301308,688525,001309,688008");
        add("半导体", "先进封装", "先进封装,Chiplet,封测,晶圆级封装,长电科技,通富微电,华天科技,甬矽电子",
                "600584,002156,002185,688362,603005,688216");
        add("半导体", "EDA与IP", "EDA,IP核,华大九天,概伦电子,广立微,芯原股份,集成电路设计工具",
                "301269,688206,301095,688521");
        add("半导体", "光模块与CPO", "光模块,CPO,光通信,硅光,800G,中际旭创,新易盛,天孚通信,光迅科技",
                "300308,300502,300394,002281,300570,603083,300394");
        add("半导体", "功率半导体", "IGBT,功率半导体,碳化硅,SiC,MOSFET,斯达半导,时代电气,士兰微,华润微,扬杰科技",
                "603290,688187,600460,688396,300373,605111");
        add("半导体", "晶圆代工", "晶圆代工,中芯国际,华虹公司,晶合集成,产能利用率,先进制程",
                "688981,688347,688249");

        // ---------------- 人工智能 ----------------
        add("人工智能", "AI算力与服务器", "算力,服务器,智算中心,AI芯片,液冷,浪潮信息,中科曙光,工业富联,紫光股份,拓维信息",
                "000977,603019,601138,000938,000034,002261,688041");
        add("人工智能", "大模型与应用", "大模型,AIGC,智能体,AI应用,科大讯飞,三六零,金山办公,昆仑万维,拓尔思",
                "002230,601360,688111,300418,300229,002362,300785");
        add("人工智能", "机器人与具身智能", "人形机器人,具身智能,减速器,伺服,机器人,汇川技术,绿的谐波,埃斯顿,三花智控,鸣志电器",
                "300124,688017,002747,002050,603728,002472,002896,300124");
        add("人工智能", "智能驾驶", "智能驾驶,自动驾驶,激光雷达,域控制器,车规芯片,德赛西威,华阳集团,经纬恒润,伯特利",
                "002920,002906,688326,603596,600699,002475");

        // ---------------- 新能源 ----------------
        add("新能源", "光伏设备", "光伏设备,迈为股份,捷佳伟创,晶盛机电,奥特维,帝尔激光,钙钛矿设备",
                "300751,300724,300316,688516,300776");
        add("新能源", "光伏组件与硅料", "光伏,组件,硅料,多晶硅,硅片,隆基绿能,通威股份,晶澳科技,天合光能,阳光电源",
                "601012,600438,002459,688599,300274,002129");
        add("新能源", "锂电池", "锂电池,固态电池,动力电池,电解液,隔膜,宁德时代,亿纬锂能,国轩高科,赣锋锂业,天齐锂业",
                "300750,300014,002074,688567,002460,002466,300073,002812");
        add("新能源", "储能与逆变器", "储能,逆变器,PCS,户储,德业股份,固德威,锦浪科技,派能科技,科士达",
                "300274,605117,688390,300763,688063,002518,300827");
        add("新能源", "风电与海缆", "风电,海缆,海上风电,塔筒,金风科技,明阳智能,东方电缆,大金重工,天顺风能",
                "002202,601615,603606,002487,002531,300129");
        add("新能源", "充电桩与快充", "充电桩,高压快充,换电,特锐德,盛弘股份,英可瑞,沃尔核材",
                "300001,300693,300713,002130,300491");

        // ---------------- 医药 ----------------
        add("医药", "创新药", "创新药,BD授权,临床试验,恒瑞医药,百济神州,荣昌生物,君实生物,复星医药,ADC",
                "600276,688235,688331,688180,600196,300759,688578");
        add("医药", "CXO与CRO", "CXO,CRO,CDMO,药明康德,康龙化成,泰格医药,凯莱英,昭衍新药",
                "603259,300759,300347,002821,603127,300363");
        add("医药", "医疗器械", "医疗器械,影像设备,迈瑞医疗,联影医疗,鱼跃医疗,乐普医疗,集采",
                "300760,688271,002223,300003,688617,300529");
        add("医药", "中药与疫苗", "中药,片仔癀,云南白药,同仁堂,疫苗,智飞生物,康泰生物,沃森生物",
                "600436,000538,600085,600332,300122,300601,300142,603392");

        // ---------------- 金融 ----------------
        add("金融", "券商", "券商,证券,IPO,并购重组,中信证券,东方财富,华泰证券,同花顺,两融",
                "600030,300059,601688,601211,600999,300033,601995");
        add("金融", "银行", "银行,降准,降息,净息差,信贷,招商银行,工商银行,宁波银行,兴业银行",
                "600036,601398,002142,601166,600919,601288,601939");
        add("金融", "保险", "保险,中国平安,中国人寿,新华保险,中国太保,保费收入",
                "601318,601628,601336,601601,601319");
        add("金融", "金融科技与数字货币", "金融科技,数字货币,数字人民币,跨境支付,恒生电子,拉卡拉,四方精创,翠微股份",
                "600570,300773,300468,603123,002177,300130");

        // ---------------- 消费 ----------------
        add("消费", "白酒", "白酒,茅台,五粮液,泸州老窖,山西汾酒,洋河股份,批价",
                "600519,000858,000568,600809,002304,603369");
        add("消费", "食品饮料", "食品饮料,零食,乳业,调味品,伊利股份,海天味业,三只松鼠,盐津铺子,东鹏饮料",
                "600887,603288,300783,002847,605499,603345,600872");
        add("消费", "家电与以旧换新", "家电,以旧换新,空调,扫地机,美的集团,格力电器,海尔智家,石头科技",
                "000333,000651,600690,000921,688169,002508");
        add("消费", "旅游与免税", "旅游,免税,酒店,景区,中国中免,宋城演艺,锦江酒店,首旅酒店",
                "601888,300144,600754,600258,002707,600138");

        // ---------------- 军工 / 资源 / 其他 ----------------
        add("军工", "航空装备", "航空装备,战斗机,军机,航发,中航沈飞,中航西飞,航发动力,中航光电",
                "600760,000768,600893,002179,600765,688297");
        add("军工", "军工电子与导弹", "军工电子,导弹,红外,振华科技,紫光国微,鸿远电子,高德红外",
                "000733,002049,603267,603678,002414,688002");
        add("军工", "船舶与海洋装备", "造船,船舶,航母,中国船舶,中船防务,亚星锚链, marine",
                "600150,600685,601890,600072,300065");
        add("资源", "石油石化", "石油,原油,炼化,油价,中国石油,中国石化,中海油服,荣盛石化",
                "601857,600028,601808,600346,002493,600938");
        add("资源", "煤炭与电力", "煤炭,动力煤,电力,核电,绿电,中国神华,陕西煤业,长江电力,中国核电,中国广核",
                "601088,601225,600188,601898,600900,601985,003816,600011");
        add("资源", "稀土与有色", "稀土,有色,铜价,黄金,锂矿,北方稀土,中国稀土,紫金矿业,洛阳钼业,山东黄金",
                "600111,000831,601899,603993,600547,002460,000630");
        add("通信", "通信与卫星互联网", "5G,6G,卫星互联网,低轨卫星,运营商,中兴通讯,中国卫通,中国卫星,海格通信",
                "600941,000063,601698,600118,001270,002465,688387");
        add("计算机", "信创与数据要素", "信创,数据要素,国产替代,操作系统,数据库,中国软件,太极股份,深信服,海量数据",
                "600536,002368,300454,688111,603138,300212,300474");
        add("传媒", "游戏与影视", "游戏,版号,影视,票房,短剧,三七互娱,吉比特,恺英网络,芒果超媒,光线传媒",
                "002555,603444,002517,300413,300251,002027");
        add("主题", "低空经济", "低空经济,eVTOL,无人机,通航,万丰奥威,中信海直,纵横股份,莱斯信息,宗申动力",
                "002085,000099,688070,688631,001696,000801");
        add("主题", "农业与种业", "种业,粮食,生猪,猪价,农业,隆平高科,登海种业,大北农,牧原股份,温氏股份",
                "000998,002041,002385,002714,300498,600598");
        add("主题", "地产与建材", "房地产,楼市,保交楼,建材,水泥,保利发展,万科,招商蛇口,东方雨虹,海螺水泥",
                "600048,000002,001979,002271,600585,001979");
        add("主题", "基建与工程机械", "基建,专项债,工程机械,挖掘机,中国建筑,中国中铁,三一重工,徐工机械",
                "601668,601390,601800,600031,000425,601186");
        // 玄学/日历主题：默认不参与打分，必须由 FactorLab 量化检验通过才启用
        add("主题", "生肖马年概念", "马年,丙午,生肖,马概念,马钢股份,万马股份,海马汽车,马应龙,金马游乐,三羊马",
                "600808,002276,000572,600993,300756,001317,300591,603668");
        add("主题", "春节消费", "春节,年货,春运,除夕,返乡,礼盒,旺季",
                "600519,000858,600887,601888,002707,300783,002847");
    }

    /** 日历 / 事件 / 玄学篮子：必须过量化检验才允许影响选股 */
    private static final String[] LORE_TRACKS = {"生肖马年概念", "春节消费"};

    private static final Map<String, String> CODE_TRACK = new HashMap<>();
    private static final Map<String, Track> NAME_TRACK = new HashMap<>();

    static {
        for (Track t : TRACKS) {
            NAME_TRACK.put(t.name, t);
            // 先出现的赛道优先，避免同代码重复落到不同赛道
            for (String c : t.codes) {
                if (!CODE_TRACK.containsKey(c)) CODE_TRACK.put(c, t.name);
            }
        }
    }

    private Sector() {
    }

    public static List<Track> tracks() {
        return TRACKS;
    }

    public static List<String> trackNames() {
        List<String> out = new ArrayList<>();
        for (Track t : TRACKS) out.add(t.name);
        return out;
    }

    public static List<String> parents() {
        Set<String> s = new LinkedHashSet<>();
        for (Track t : TRACKS) s.add(t.parent);
        return new ArrayList<>(s);
    }

    public static Track track(String name) {
        return NAME_TRACK.get(name);
    }

    public static String[] codesOf(String name) {
        Track t = NAME_TRACK.get(name);
        return t == null ? new String[0] : t.codes;
    }

    public static String parentOf(String name) {
        Track t = NAME_TRACK.get(name);
        return t == null ? "" : t.parent;
    }

    public static boolean isLore(String name) {
        for (String s : LORE_TRACKS) if (s.equals(name)) return true;
        return false;
    }

    public static String[] loreTracks() {
        return LORE_TRACKS;
    }

    /** 新闻文本命中的细分赛道，按关键词命中数降序，最多 3 个，避免一条新闻炸成十几个赛道 */
    public static List<String> matchNews(String text) {
        if (text == null) return new ArrayList<>();
        final Map<String, Integer> score = new HashMap<>();
        for (Track t : TRACKS) {
            int n = 0;
            for (String k : t.kw) {
                if (!k.trim().isEmpty() && text.contains(k.trim())) n++;
            }
            if (n > 0) score.put(t.name, n);
        }
        List<String> out = new ArrayList<>(score.keySet());
        Collections.sort(out, new Comparator<String>() {
            @Override
            public int compare(String a, String b) {
                int d = score.get(b) - score.get(a);
                return d != 0 ? d : a.compareTo(b);
            }
        });
        if (out.size() > 3) return new ArrayList<>(out.subList(0, 3));
        return out;
    }

    /** 具体到一只 A 股：代表股代码 → 名称关键词 → 东财行业名 → 行业归属兜底 */
    public static String sectorOf(Stock s) {
        if (s == null) return "";
        String byCode = CODE_TRACK.get(s.code);
        if (byCode != null) return byCode;
        String name = s.name == null ? "" : s.name;
        String industry = s.industry == null ? "" : s.industry;
        String best = bestKeyword(name + " " + industry);
        if (!best.isEmpty()) return best;
        return defaultTrack(industry);
    }

    private static String bestKeyword(String text) {
        int best = 0;
        String bestName = "";
        for (Track t : TRACKS) {
            int n = 0;
            for (String k : t.kw) {
                if (k.length() >= 2 && text.contains(k)) n += k.length();
            }
            if (n > best) {
                best = n;
                bestName = t.name;
            }
        }
        return best >= 2 ? bestName : "";
    }

    /** 东财一级行业名 → 该板块下的代表细分赛道，保证备用源/行业字段也能落到具体赛道 */
    private static String defaultTrack(String industry) {
        if (industry.isEmpty()) return "";
        String[] pairs = {
                "半导体,芯片设计", "集成电路,芯片设计", "元件,芯片设计", "光学光电子,光模块与CPO",
                "通信设备,通信与卫星互联网", "通信服务,通信与卫星互联网",
                "计算机设备,AI算力与服务器", "软件开发,大模型与应用", "IT服务,信创与数据要素",
                "证券,券商", "银行,银行", "保险,保险", "多元金融,金融科技与数字货币",
                "白酒,白酒", "饮料乳品,食品饮料", "食品加工,食品饮料", "家电,家电与以旧换新",
                "旅游及景区,旅游与免税", "酒店餐饮,旅游与免税", "商业百货,旅游与免税",
                "光伏设备,光伏设备", "电池,锂电池", "电网设备,储能与逆变器", "风电设备,风电与海缆",
                "电源设备,充电桩与快充", "汽车整车,智能驾驶", "汽车零部件,智能驾驶",
                "化学制药,创新药", "生物制品,创新药", "医疗服务,CXO与CRO", "医疗器械,医疗器械",
                "中药,中药与疫苗", "医药商业,中药与疫苗",
                "煤炭,煤炭与电力", "电力,煤炭与电力", "石油,石油石化", "炼化及贸易,石油石化",
                "贵金属,稀土与有色", "小金属,稀土与有色", "工业金属,稀土与有色", "能源金属,锂电池",
                "房地产开发,地产与建材", "水泥,地产与建材", "装修建材,地产与建材", "钢铁,基建与工程机械",
                "工程机械,基建与工程机械", "基础建设,基建与工程机械",
                "航天航空,航空装备", "军工电子,军工电子与导弹", "船舶制造,船舶与海洋装备",
                "游戏,游戏与影视", "影视院线,游戏与影视", "文化传媒,游戏与影视",
                "种植业,农业与种业", "养殖业,农业与种业", "饲料,农业与种业",
                "自动化设备,机器人与具身智能", "通用设备,机器人与具身智能",
                "电子化学品,半导体材料", "非金属材料,半导体材料", "橡胶,半导体材料"
        };
        for (String p : pairs) {
            String[] kv = p.split(",");
            if (industry.contains(kv[0])) return kv[1];
        }
        return "";
    }

    /** 该赛道在真实全市场里的成分股（代表股代码 + 名称/行业关键词兜底），落到具体个股 */
    public static List<Stock> basket(String name, List<Stock> all) {
        Set<String> codes = new LinkedHashSet<>(Arrays.asList(codesOf(name)));
        List<Stock> out = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        for (Stock s : all) {
            if (codes.contains(s.code) && seen.add(s.code)) out.add(s);
        }
        if (out.size() < 4) {
            Track t = track(name);
            if (t != null) {
                for (Stock s : all) {
                    if (seen.contains(s.code)) continue;
                    String text = (s.name == null ? "" : s.name) + " " + (s.industry == null ? "" : s.industry);
                    for (String k : t.kw) {
                        if (k.length() >= 2 && text.contains(k)) {
                            seen.add(s.code);
                            out.add(s);
                            break;
                        }
                    }
                    if (out.size() >= 24) break;
                }
            }
        }
        return out;
    }
}
