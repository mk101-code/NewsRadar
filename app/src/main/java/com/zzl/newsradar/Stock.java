package com.zzl.newsradar;

/** 一只股票的实时快照 + 本地评分结果 */
public class Stock {

    public String code = "";
    public String name = "";
    public String industry = "";
    public int market = 0;      // 1 = 沪, 0 = 深/北

    public double price;
    public double chgPct;       // 涨跌幅 %
    public double amount;       // 成交额 元
    public double turnover;     // 换手率 %
    public double pe;           // 市盈率(动)
    public double pb;           // 市净率
    public double volRatio;     // 量比
    public double amplitude;    // 振幅 %
    public double totalCap;     // 总市值 元
    public double floatCap;     // 流通市值 元
    public double mainNet;      // 主力净流入 元
    public double superNet;     // 超大单净流入 元
    public double superRatio;   // 超大单净占比 %
    public double chg60;        // 60 日涨跌幅 %
    public double chgYtd;       // 年初至今 %

    // 财务（东财快照）
    public double netProfit;    // 净利润 元
    public double profitYoy;    // 净利润同比 %
    public double roe;          // 净资产收益率 %

    // 风险（本地扫描公告）
    public int reduceFlag = 0;  // 0 无, 1 近 120 天有减持公告, 2 有减持计划
    public String reduceTitle = "";

    public int score = 0;
    public String advice = "";
    public String reasons = "";

    /** true = 东财完整快照（含资金/量比/行业）；false = 新浪基础快照，缺失字段为 0，不可当利空解释 */
    public boolean full = true;
    /** 细分赛道（板块下的具体赛道），由本地赛道词典落到个股 */
    public String sector = "";
    /** 消息面因子对评分的净影响，+ 加分 / - 减分 */
    public double newsScore = 0;
    /** 一句话买入依据，列表旁边显示 */
    public String basis = "";
    /** 消息面依据的完整说明，详情页显示 */
    public String newsLine = "";
    /** 准实时异动捕捉描述（新晋拉升/加速/资金加速/跳水） */
    public String pulseText = "";

    /** 备用源下由真实接口补齐的资金流（新浪个股资金流 / 东财个股资金流） */
    public boolean fundOk = false;
    /** 由真实日 K 聚合出的中长线指标 */
    public boolean kOk = false;
    public double wChg;          // 近 4 周涨幅 %
    public double mChg;          // 近 3 月涨幅 %
    public int wUpWeeks;         // 连续周线收阳数
    public int mUpMonths;        // 连续月线收阳数
    public double mDrawdown;     // 距近 12 月高点回撤 %（负数）
    public double kMa20;         // 日线 20 日均线
    public double kMa60;         // 日线 60 日均线
    public double kVol5;         // 近 5 日均量 / 近 20 日均量
    public String longLine = ""; // 周K/月K 依据文字
    // 最新一根日K 的当日形态（由 MarketLab 用真实日K 补齐，kOk 为真才有效）
    public double kOpen, kClose, kHigh, kLow, kBody, kUpper, kMa5, kMa10, kDayVR;
    /** 逐股真实波动（由 MarketLab 用 250 根日K 算出，kOk 为真才有效），单位 % */
    public double kAtr14;        // 近 14 日真实波幅 ATR / 收盘价
    public double kLow20, kHigh20; // 近 20 日最低 / 最高价（结构支撑压力）
    public double kRange20;      // 近 20 日高低区间幅度 %
    public double kAmp20;        // 近 20 日平均日振幅 %
    public String execLine = ""; // 可执行方案：买入价 / 止盈 / 止损 / 历史赚钱概率

    /** 波段（鱼身）识别：由 MarketLab 用真实日K 序列算出，kOk 为真才有效 */
    public int wvPhase = 0;      // 0 无明显波段 / 1 鱼头 / 2 鱼身 / 3 鱼尾
    public double wvScore;       // 持续度 0~100
    public double wvRun;         // 距近 60 日阶段低点涨幅 %
    public double wvPos;         // 在 60 日高低区间的位置 0~1
    public double wvSlope;       // MA20 相对 20 日前斜率 %
    public double wvAbove;       // 近 20 日收盘在 MA20 上方占比
    public double wvPull;        // 近 10 日最大回撤 %（负）
    public double wvVolMatch;    // 上涨日均量 / 下跌日均量
    public double wvDev;         // 收盘对 MA20 乖离 %
    public double wvAccel;       // 近 3 日涨幅 %
    public int wvDays;           // 从阶段低点已走交易日数
    public int wvWeeks;          // 近 8 周连阳数
    public String wvLine = "";   // 波段阶段与持续度依据
    public String waveLine = ""; // 所属赛道的板块级持续波段提示
    /** v3.1 早期启动：更早发现鱼身 + 四组阶段归属（kOk 为真才有效） */
    public int wvStage = 0;      // 0 无明显 / 1 早鱼身 / 2 鱼头 / 3 鱼身 / 4 鱼尾
    public double wvEarly;       // 领先信号分 0~100
    public double wvGain5;       // 近 5 日涨幅 %（早期启动力度）
    public int wvEarlyDays;      // 启动至今交易日数
    public int wvLead = -1;      // 回溯实测：比旧口径鱼身确认提前几日，-1 未确认
    public String wvEarlyLine = ""; // 早期信号与提前量依据

    public String secid() {
        return market == 1 ? "1." + code : "0." + code;
    }

    /** 北交所代码以 8/4 开头，行情页域名是 bj */
    public String quoteUrl() {
        String prefix = market == 1 ? "sh"
                : (code.startsWith("8") || code.startsWith("4") || code.startsWith("92") ? "bj" : "sz");
        return "https://quote.eastmoney.com/" + prefix + code + ".html";
    }

    /** 主力净流入占成交额的比例，用来判断资金介入强度 */
    public double mainRatio() {
        if (amount <= 0) return 0;
        return mainNet / amount * 100;
    }

    /** 方向标签，取 advice 的第一段（偏多/中性/偏空） */
    public String tag() {
        if (advice == null || advice.isEmpty()) return "";
        int i = advice.indexOf(' ');
        return i > 0 ? advice.substring(0, i) : advice;
    }

    /** 卡片上要标出来的负面提示，空字符串表示没有 */
    public String riskText() {
        StringBuilder sb = new StringBuilder();
        if (netProfit < 0 || pe < 0) sb.append("亏损");
        else if (pe == 0 && netProfit == 0) sb.append("PE/净利缺失");
        if (profitYoy <= -30) {
            if (sb.length() > 0) sb.append(" · ");
            sb.append("净利").append((int) profitYoy).append("%");
        }
        if (reduceFlag == 2) {
            if (sb.length() > 0) sb.append(" · ");
            sb.append("有减持计划");
        } else if (reduceFlag == 1) {
            if (sb.length() > 0) sb.append(" · ");
            sb.append("近期减持");
        }
        return sb.toString();
    }

    public boolean hasRisk() {
        return riskText().length() > 0;
    }

    public String capText() {
        if (totalCap <= 0) return "-";
        double yi = totalCap / 1e8;
        return yi >= 10000
                ? String.format(java.util.Locale.US, "%.2f万亿", yi / 10000)
                : String.format(java.util.Locale.US, "%.0f亿", yi);
    }
}
