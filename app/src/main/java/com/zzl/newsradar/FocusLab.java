package com.zzl.newsradar;

import android.content.Context;

import java.io.File;
import java.io.FileInputStream;
import java.nio.charset.Charset;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 盘后复盘：从各板块 ETF 出发，综合多个真实要素，选出「明日值得高看一眼」的板块。
 *
 * 要素与权重（全部可解释、可回溯）：
 *  1) ETF 动能 35：相对宽基的超额 + 5 日 / 20 日动量
 *  2) 量能    15：当日量 / 过去 20 日均量、成交额是否够大
 *  3) 消息面  20：该板块下细分赛道的加权新闻情绪（NewsSignal），按命中条数打折
 *  4) 成分股  20：赛道代表股的平均涨跌 / 上涨占比 / 主力净流入（真实全市场快照）
 *  5) 量化检验 10：通过真实日 K 事件研究的赛道（FactorLab）
 *  再扣过热、背离、消息偏空、样本不足等风险分。
 *
 * 达不到的板块不硬凑：低于观察门槛就不输出，宁可只给 2~3 个。
 * 结果按自然日缓存，一天只算一次，「重新生成」可强制重算。
 */
public final class FocusLab {

    public static final String FILE = "focus_cache.txt";
    private static final int MIN_SCORE = 30;      // 相对优势门槛
    private static final int MAX_PICK = 4;

    public static final class Pick {
        public String parent = "";
        public int score = 0;
        public String level = "";
        public String etfLine = "";
        public String basis = "";
        public String stocks = "";
        public String risk = "";

        public String line() {
            return (score + "分 " + parent + " · " + level + "\n"
                    + etfLine + "\n" + basis + "\n" + stocks + "\n" + risk);
        }
    }

    public static final class Result {
        public String day = "";
        public String time = "";
        public String mode = "";
        public String meta = "";
        public final List<Pick> picks = new ArrayList<>();

        public String text() {
            StringBuilder sb = new StringBuilder();
            sb.append("【盘后 · 明日高看一眼】").append(day).append(" ").append(time)
                    .append(" · ").append(mode).append("\n");
            sb.append(meta).append("\n\n");
            if (picks.isEmpty()) {
                sb.append("本次没有生成板块榜单（ETF 行情不可达或数据不足），不会用假数据补位。\n");
            }
            for (int i = 0; i < picks.size(); i++) {
                sb.append(i + 1).append(". ").append(picks.get(i).line()).append("\n\n");
            }
            sb.append("只是观察名单，不是买入建议：ETF 与个股均为公开行情快照，"
                    + "历史强弱不代表次日收益，交易前请自行到券商客户端核对。");
            return sb.toString();
        }
    }

    private FocusLab() {
    }

    public static String today() {
        return new SimpleDateFormat("yyyyMMdd", Locale.CHINA).format(new Date());
    }

    private static String clock() {
        return new SimpleDateFormat("HH:mm", Locale.CHINA).format(new Date());
    }

    /** 15:05 之后算收盘后口径；盘中生成会明确标注，不冒充收盘结论 */
    private static String mode() {
        String hm = new SimpleDateFormat("HHmm", Locale.CHINA).format(new Date());
        try {
            return Integer.parseInt(hm) >= 1505 ? "收盘后" : "盘中快照（非收盘结论）";
        } catch (Exception e) {
            return "盘中快照（非收盘结论）";
        }
    }

    /**
     * 生成结论。all 可为空（此时不纳入成分股维度并明确标注）；
     * sig / rep 传空对象也可以，消息面与检验维度会显示为「无数据」而不编造。
     */
    public static Result generate(Context ctx, List<Stock> all,
                                  NewsSignal.Signal sig, FactorLab.Report rep) {
        Result r = new Result();
        r.day = today();
        r.time = clock();
        r.mode = mode();
        if (sig == null) sig = new NewsSignal.Signal();
        if (rep == null) rep = new FactorLab.Report();

        List<EtfBoard.Quote> qs = EtfBoard.snapshot();
        if (qs.isEmpty()) {
            r.meta = "ETF 行情拉取失败（新浪快照不可达），本次没有生成结论，也没有覆盖上一份缓存。";
            return r;
        }
        EtfBoard.enrich(qs);
        Map<String, EtfBoard.Board> boards = EtfBoard.boards(qs);
        double bench = EtfBoard.benchmark(qs);

        Map<String, Stock> byCode = new HashMap<>();
        if (all != null) {
            for (Stock s : all) if (s.code != null) byCode.put(s.code, s);
        }
        boolean hasStocks = !byCode.isEmpty();
        boolean hasFund = false;   // 基础行情源没有主力资金字段，不能把 0 当利空
        for (Stock s : byCode.values()) {
            if (s.mainNet != 0) { hasFund = true; break; }
        }

        int etfCount = 0;
        for (EtfBoard.Board b : boards.values()) etfCount += b.n;

        List<Pick> scored = new ArrayList<>();
        for (EtfBoard.Board b : boards.values()) {
            scored.add(score(b, bench, sig, rep, byCode, hasStocks, hasFund));
        }
        Collections.sort(scored, new Comparator<Pick>() {
            @Override
            public int compare(Pick a, Pick b) {
                return b.score - a.score;
            }
        });
        // 用户要的是「4 个行业」，所以始终给出前 4 名；
        // 不硬凑体现在：分数不虚增，低于门槛的明确标成「仅相对占优」并写清弱项。
        for (Pick p : scored) {
            if (r.picks.size() >= MAX_PICK) break;
            if (p.score < MIN_SCORE) p.level = "仅相对占优";
            r.picks.add(p);
        }
        int strong = 0;
        for (Pick p : r.picks) if (p.score >= MIN_SCORE) strong++;
        int kOk = 0;
        for (EtfBoard.Quote q : qs) if (q.hasK) kOk++;

        StringBuilder meta = new StringBuilder();
        meta.append("板块 ").append(boards.size()).append(" 个 · ETF ").append(etfCount)
                .append(" 只 · 宽基基准 ").append(sign(bench)).append("%");
        meta.append(" · 成分股 ").append(hasStocks ? byCode.size() + " 只" : "未纳入（行情未刷新）");
        meta.append("\n数据源：新浪 ETF 快照 + 新浪/腾讯 ETF 日K（盘中量能按时间进度折算）");
        meta.append(" · 消息面 ").append(sig.count > 0 ? sig.count + " 条" : "无缓存新闻");
        meta.append(" · 因子检验 ").append(rep.passedCount()).append(" 个通过");
        meta.append("\n要素完整度 ").append(dimensions(sig, rep, hasStocks)).append("/5");
        meta.append(" · 日K ").append(kOk).append("/").append(qs.size()).append(" 只");
        meta.append(" · 前 ").append(r.picks.size()).append(" 名中 ").append(strong)
                .append(" 个达到 ").append(MIN_SCORE).append(" 分门槛，其余仅相对占优；分项见每个板块的依据。");
        r.meta = meta.toString();
        return r;
    }

    private static Pick score(EtfBoard.Board b, double bench,
                              NewsSignal.Signal sig, FactorLab.Report rep,
                              Map<String, Stock> byCode, boolean hasStocks, boolean hasFund) {
        Pick p = new Pick();
        p.parent = b.parent;
        p.etfLine = "代表 ETF：" + b.etfLine();

        // 1) ETF 动能
        double excess = b.chgPct - bench;
        double trend = clamp(excess * 4.0 + b.mom5 * 1.2 + b.mom20 * 0.45, -12, 35);
        // 2) 量能
        double vol = clamp((b.volRatio - 1) * 10
                + (b.amount > 3e8 ? 4 : b.amount > 8e7 ? 2 : 0), -8, 15);

        // 3) 消息面：该板块下所有细分赛道，按命中条数加权
        double nSum = 0, nW = 0;
        int newsN = 0;
        for (Sector.Track t : Sector.tracks()) {
            if (!t.parent.equals(b.parent)) continue;
            double v = sig.trackValue(t.name);
            int c = sig.trackCountOf(t.name);
            double w = 0.3 + Math.min(2, c * 0.35);
            nSum += v * w;
            nW += w;
            newsN += c;
        }
        double news = nW > 0 ? nSum / nW : 0;
        double newsScore = clamp(news * 9, -12, 18) * Math.min(1, 0.35 + newsN * 0.12);

        // 4) 成分股：板块下赛道的 A 股代表股
        Set<String> codes = new LinkedHashSet<>();
        for (Sector.Track t : Sector.tracks()) {
            if (t.parent.equals(b.parent)) {
                for (String c : t.codes) codes.add(c);
            }
        }
        double cSum = 0, mainNet = 0;
        int cn = 0, up = 0;
        List<Stock> members = new ArrayList<>();
        for (String c : codes) {
            Stock s = byCode.get(c);
            if (s == null) continue;
            members.add(s);
            cSum += s.chgPct;
            if (s.chgPct > 0) up++;
            mainNet += s.mainNet;
            cn++;
        }
        double avg = cn > 0 ? cSum / cn : 0;
        double upRatio = cn > 0 ? (double) up / cn : 0.5;
        double stockScore = hasStocks && cn >= 3
                ? clamp(avg * 1.8 + (upRatio - 0.5) * 22
                + Math.max(-4, Math.min(6, mainNet / 1e8 * 0.6)), -10, 20)
                : 0;

        // 5) 通过量化检验的赛道
        double fw = 0;
        int passed = 0;
        String passedNames = "";
        for (Sector.Track t : Sector.tracks()) {
            if (!t.parent.equals(b.parent)) continue;
            FactorLab.Factor f = rep.get(t.name);
            if (f != null && f.passed) {
                fw += f.weight;
                passed++;
                if (passedNames.length() < 26) passedNames += (passedNames.isEmpty() ? "" : "、") + t.name;
            }
        }
        double factorScore = clamp(fw * 1.2, 0, 10);

        // 风险扣分：过热、量价背离、消息偏空、样本太小
        double penalty = 0;
        List<String> risks = new ArrayList<>();
        if (b.chgPct > 3) { penalty += 6; risks.add("当日已涨 " + sign(b.chgPct) + "%，追高"); }
        if (b.mom20 > 20) { penalty += 5; risks.add("20日 " + sign(b.mom20) + "%，偏热"); }
        if (news < -0.4) { penalty += 5; risks.add("赛道消息偏空"); }
        if (b.volRatio < 0.8 && b.chgPct > 0) { penalty += 3; risks.add("缩量上涨"); }
        if (sig.overall <= -0.6) { penalty += 4; risks.add("全市场消息明显偏空"); }
        if (b.amount < 5e7) { penalty += 3; risks.add("ETF 成交额偏小"); }

        // 维度是否可用：缺的维度不占权重而不是按 0 分计入，避免整体分数被压低
        boolean hasNewsDim = newsN > 0;
        boolean hasStockDim = hasStocks && cn >= 3;
        boolean hasFactorDim = !rep.factors.isEmpty();
        double avail = 35 + 15 + (hasNewsDim ? 20 : 0)
                + (hasStockDim ? 20 : 0) + (hasFactorDim ? 10 : 0);
        double raw = trend + vol + (hasNewsDim ? newsScore : 0)
                + (hasStockDim ? stockScore : 0) + (hasFactorDim ? factorScore : 0) - penalty;
        p.score = (int) Math.round(clamp(raw * 100 / avail, 0, 100));
        p.level = p.score >= 65 ? "重点观察" : p.score >= 50 ? "值得高看" : "留意";

        StringBuilder basis = new StringBuilder();
        basis.append("依据：ETF 当日 ").append(sign(b.chgPct)).append("%（超额 ")
                .append(sign(excess)).append("%）");
        if (b.kOk > 0) {
            basis.append(" · 5日 ").append(sign(b.mom5)).append("% / 20日 ").append(sign(b.mom20))
                    .append("% · 量能 ").append(String.format(Locale.US, "%.2f", b.volRatio)).append("×");
        } else {
            basis.append(" · 动量/量能：日K 未取到，本次不计分");
        }
        basis.append("\n消息 ").append(newsN > 0
                ? "偏" + (news >= 0 ? "多" : "空") + "(" + sign(news) + "/" + newsN + "条)"
                : "无命中新闻");
        basis.append(" · 成分股 ").append(hasStocks && cn >= 3
                ? "均" + sign(avg) + "%、上涨 " + up + "/" + cn
                + "、主力 " + (hasFund ? sign(mainNet / 1e8) + "亿" : "字段缺失")
                : (hasStocks ? "样本不足(" + cn + "只)" : "未纳入"));
        basis.append(" · 检验 ").append(passed > 0 ? passed + " 个赛道通过(" + passedNames + ")" : "无通过赛道");
        basis.append("\n分项(归一化前)：动能 ").append(i(trend)).append(" + 量能 ").append(i(vol))
                .append(" + 消息 ").append(i(hasNewsDim ? newsScore : 0))
                .append(" + 个股 ").append(i(hasStockDim ? stockScore : 0))
                .append(" + 检验 ").append(i(hasFactorDim ? factorScore : 0))
                .append(" - 风险 ").append(i(penalty));
        p.basis = basis.toString();

        // 代表个股：优先当日强势 / 有主力净流入的
        Collections.sort(members, new Comparator<Stock>() {
            @Override
            public int compare(Stock a, Stock b) {
                return Double.compare(b.chgPct * 100 + b.mainNet / 1e8,
                        a.chgPct * 100 + a.mainNet / 1e8);
            }
        });
        StringBuilder st = new StringBuilder("板块代表股：");
        if (members.isEmpty()) {
            st.append(hasStocks ? "本次行情快照中未匹配到" : "行情未刷新，未纳入");
        } else {
            for (int i = 0; i < Math.min(3, members.size()); i++) {
                Stock s = members.get(i);
                if (i > 0) st.append(" / ");
                st.append(s.name).append("(").append(s.code).append(") ").append(sign(s.chgPct)).append("%");
            }
        }
        p.stocks = st.toString();
        p.risk = "风险：" + (risks.isEmpty()
                ? "暂无明显过热/背离信号；仅为观察名单，非买入建议"
                : join(risks));
        return p;
    }

    // ------------------------------------------------------------ 按日缓存

    public static void save(Context ctx, Result r) {
        try {
            Util.atomicWrite(new File(ctx.getFilesDir(), FILE),
                    serialize(r).getBytes(Charset.forName("UTF-8")));
        } catch (Exception ignore) {
        }
    }

    /** 只读当天的缓存；过期或格式不对返回 null（调用方自行决定是否重算） */
    public static Result load(Context ctx, String day) {
        try {
            File f = new File(ctx.getFilesDir(), FILE);
            if (!f.exists()) return null;
            java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
            try (FileInputStream in = new FileInputStream(f)) {
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
            }
            String s = new String(bos.toByteArray(), Charset.forName("UTF-8"));
            Result r = parse(s);
            return (r != null && day.equals(r.day)) ? r : null;
        } catch (Exception e) {
            return null;
        }
    }

    private static String serialize(Result r) {
        StringBuilder sb = new StringBuilder();
        sb.append("FOCUS2\n");
        sb.append("M|").append(r.day).append('|').append(r.time).append('|')
                .append(r.mode).append('|').append(flat(r.meta)).append('\n');
        for (Pick p : r.picks) {
            sb.append("P|").append(p.parent).append('|').append(p.score).append('|')
                    .append(p.level).append('|').append(flat(p.etfLine)).append('|')
                    .append(flat(p.basis)).append('|').append(flat(p.stocks)).append('|')
                    .append(flat(p.risk)).append('\n');
        }
        return sb.toString();
    }

    private static Result parse(String s) {
        if (s == null || !s.startsWith("FOCUS2\n")) return null;
        Result r = new Result();
        for (String line : s.substring(7).split("\n")) {
            if (line.isEmpty()) continue;
            String[] v = line.split("\\|", -1);
            if (v[0].equals("M") && v.length >= 5) {
                r.day = v[1];
                r.time = v[2];
                r.mode = v[3];
                r.meta = unflat(v[4]);
            } else if (v[0].equals("P") && v.length >= 8) {
                Pick p = new Pick();
                p.parent = v[1];
                try { p.score = Integer.parseInt(v[2]); } catch (Exception ignore) { }
                p.level = v[3];
                p.etfLine = unflat(v[4]);
                p.basis = unflat(v[5]);
                p.stocks = unflat(v[6]);
                p.risk = unflat(v[7]);
                r.picks.add(p);
            }
        }
        return r.day.isEmpty() ? null : r;
    }

    /** 字段内的分隔符与换行用可逆占位符，保证读回后逐行依据不丢 */
    private static String flat(String s) {
        return s == null ? "" : s.replace('|', '\u0001').replace('\n', '\u0002').replace('\r', ' ');
    }

    private static String unflat(String s) {
        return s.replace('\u0001', '|').replace('\u0002', '\n');
    }

    private static int dimensions(NewsSignal.Signal sig, FactorLab.Report rep, boolean hasStocks) {
        int n = 2;   // ETF 动能、量能恒定可用
        if (sig.count > 0) n++;
        if (hasStocks) n++;
        if (!rep.factors.isEmpty()) n++;
        return n;
    }

    private static String join(List<String> xs) {
        StringBuilder sb = new StringBuilder();
        for (String x : xs) {
            if (sb.length() > 0) sb.append(" · ");
            sb.append(x);
        }
        return sb.toString();
    }

    private static String sign(double v) {
        return String.format(Locale.US, "%+.2f", v);
    }

    private static int i(double v) {
        return (int) Math.round(v);
    }

    private static double clamp(double v, double lo, double hi) {
        return v < lo ? lo : v > hi ? hi : v;
    }
}
