package com.zzl.newsradar;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 实时短线买点（「实时」页的量化内核）：
 * 用 StockApi.fetchPulse 的轻量快照（东财涨幅榜/主力榜、备用新浪活跃榜）与上一次快照做差分，
 * 算出涨速、主力占比变化、量比、距涨停幅度、成交额等真实字段，按硬条件 + 固定阈值打分，
 * 产出「几分钟内可买、目标封板或大涨」的候选，每只票自带独立的有效期。
 *
 * 三个硬约束，是本页区别于「筛选」页的地方：
 * 1) 只用当前与上一次快照，绝不用未来数据；第一帧只建基线不报信号。
 * 2) 每个信号从首次出现起只活 TTL_MS，后续轮询只刷新行情不续命 —— 错过买点就消失。
 * 3) 已经涨停（买不进）或回落失效的票立即移除，不留在列表里充数。
 *
 * 诚实边界：公开行情接口是几秒级快照，App 侧只能 10 秒轮询 + 本地差分，
 * 不是交易所毫秒级 Level-2；本页是动量/资金/量比规则，不是预测模型，不保证封板或大涨。
 */
public final class LiveSignal {

    /** 买点窗口：3 分钟，过期自动消失 */
    public static final long TTL_MS = 180000L;
    /** 轮询间隔，与 Pulse 的轻量快照一致 */
    public static final long INTERVAL_MS = 10000L;
    /** 同时在窗的信号上限（可以有很多，但不把整张涨幅榜搬过来） */
    public static final int MAX_ALIVE = 40;
    /** 每帧最多新增多少只，避免一帧塞满屏 */
    public static final int MAX_FRESH = 12;
    /** 单屏显示上限，与在窗上限一致 */
    public static final int MAX_PICKS = 40;

    public static final String INTRO =
            "量化规则：10 秒拉一次真实活跃榜快照并与上一帧差分，算涨速、主力占比变化、量比、"
                    + "距涨停幅度与成交额；命中「抢板 / 加速拉升 / 资金抢筹 / 放量突破」才给买点。\n"
                    + "每只票的买点只活 3 分钟，倒计时归零或已封板就自动消失（错过买点不补票）。\n"
                    + "公开行情是秒级快照、不是毫秒级 Level-2；这是动量与资金规则，不是预测，不保证封板或大涨。点任一行看近 30 日 K 线。";

    public static final class Pick {
        public String code = "";
        public String name = "";
        public String kind = "";       // 抢板 / 加速拉升 / 资金抢筹 / 放量突破
        public String goal = "";       // 目标：封板 X.XX 或 大涨 +3%
        public String basis = "";      // 可解释的量化依据
        public double price;
        public double chgPct;
        public double score;           // 0~100
        public double buy;             // 现价附近即时挂单价
        public double target;          // 目标价
        public double limitPrice;      // 涨停价
        public double gapToLimit;      // 距涨停还有 %
        public double speed10;         // 折算成 10 秒的涨幅变化 %
        public double dMain;           // 主力净占比变化（百分点）
        public double volRatio;
        public double mainRatio;
        public double amount;
        public long bornAt;
        public long expireAt;
        public Stock stock;

        public long leftMs(long now) {
            return Math.max(0, expireAt - now);
        }

        public String leftText(long now) {
            long s = leftMs(now) / 1000;
            return String.format(Locale.US, "%d:%02d", s / 60, s % 60);
        }

        /** 窗口剩余比例 0~1，供 UI 画进度条 */
        public double leftRatio(long now) {
            return Math.max(0, Math.min(1, leftMs(now) / (double) TTL_MS));
        }
    }

    public static final class Result {
        public long ts = System.currentTimeMillis();
        public int scanned;
        public int fresh;              // 本轮新出现的信号数
        public int expired;            // 本轮过期/失效移除数
        public int crowded;            // 本轮被更高分挤出的数
        public final List<Pick> picks = new ArrayList<>();

        public String timeText() {
            return new SimpleDateFormat("HH:mm:ss", Locale.CHINA).format(new Date(ts));
        }

        public String brief() {
            int alive = LiveSignal.aliveCount();
            return "实时 " + timeText() + " · 快照 " + scanned + " 只 · 在窗 " + alive
                    + (alive > picks.size() ? "（显示前 " + picks.size() + "）" : "")
                    + " · 新出 " + fresh + " · 消失 " + expired
                    + (crowded > 0 ? " · 挤出 " + crowded : "");
        }
    }

    private static final Map<String, Stock> PREV = new HashMap<>();
    private static final Map<String, Pick> ALIVE = new LinkedHashMap<>();
    private static long prevTs = 0;

    private LiveSignal() {
    }

    public static void clear() {
        synchronized (ALIVE) {
            PREV.clear();
            ALIVE.clear();
            prevTs = 0;
        }
    }

    public static long lastTs() {
        return prevTs;
    }

    public static int aliveCount() {
        synchronized (ALIVE) {
            return ALIVE.size();
        }
    }

    /** 一次轮询：清过期 → 差分打分 → 刷新存活信号 → 输出按分数降序的候选 */
    public static Result tick(List<Stock> snap) {
        Result r = new Result();
        r.scanned = snap == null ? 0 : snap.size();
        long now = r.ts;
        List<Pick> candidates = new ArrayList<>();
        synchronized (ALIVE) {
            // 1) 过期 / 已失效的直接消失，不续命
            List<String> drop = new ArrayList<>();
            for (Map.Entry<String, Pick> e : ALIVE.entrySet()) {
                if (now >= e.getValue().expireAt) drop.add(e.getKey());
            }
            for (String k : drop) ALIVE.remove(k);
            r.expired = drop.size();

            boolean first = PREV.isEmpty() || prevTs <= 0;
            double dtSec = Math.max(8.0, (now - prevTs) / 1000.0);
            Map<String, Stock> cur = new HashMap<>();

            if (snap != null) {
                for (Stock s : snap) {
                    if (s == null || s.code == null || s.code.isEmpty()) continue;
                    cur.put(s.code, s);
                    if (s.price <= 0 || s.chgPct <= -99) continue;

                    double limit = limitRate(s.code, s.name);
                    double preClose = s.price / (1 + s.chgPct / 100);
                    double limitPrice = round2(preClose * (1 + limit));
                    double gap = limitPrice > 0 ? (limitPrice / s.price - 1) * 100 : 99;

                    // 已封板买不进 → 买点过期，直接消失
                    if (gap <= 0.15) {
                        if (ALIVE.remove(s.code) != null) r.expired++;
                        continue;
                    }
                    if (first || s.chgPct <= 0.5) continue;   // 首帧只建基线；不推下跌/平盘票

                    Stock p = PREV.get(s.code);
                    double rawSpeed = p != null ? s.chgPct - p.chgPct : 0;
                    double speed10 = rawSpeed * (10.0 / dtSec);       // 折算到 10 秒口径
                    double dMain = p != null && s.full ? s.mainRatio() - p.mainRatio() : 0;
                    boolean hasVol = s.full && s.volRatio > 0;
                    boolean hasFund = s.full && s.amount > 0;
                    boolean rich = hasVol && hasFund;   // 东财完整快照才有全部量化维度
                    double vr = hasVol ? s.volRatio : 0;
                    double mr = hasFund ? s.mainRatio() : 0;

                    String kind = "";
                    double best = 0;
                    // A 抢板：距涨停近、涨速或资金在加速、量能不过冷
                    double a = score(s, "抢板", speed10, dMain, vr, mr, gap, limitPrice);
                    double needSpeed = rich ? 0.25 : 0.55;
                    if (gap <= 3.2 && (rich || gap >= 0.5) && s.chgPct >= 4.5
                            && speed10 >= needSpeed
                            && (!hasVol || vr >= 1.0)
                            && (!hasFund || s.amount >= 3e7)) {
                        kind = "抢板";
                        best = a;
                    }
                    // B 加速拉升：10 秒口径涨速明显，且未贴近涨停（还有空间）
                    if (speed10 >= (rich ? 0.7 : 1.0) && s.chgPct >= 1.5 && gap >= 0.6
                            && (!hasFund || s.amount >= 5e7)) {
                        double b = score(s, "加速拉升", speed10, dMain, vr, mr, gap, limitPrice);
                        if (b > best) { kind = "加速拉升"; best = b; }
                    }
                    // C 资金抢筹：主力净占比抬升且为正、量比配合
                    if (hasFund && dMain >= 1.2 && mr >= 2.5 && s.chgPct >= 1.2
                            && (!hasVol || vr >= 1.05)) {
                        double c = score(s, "资金抢筹", speed10, dMain, vr, mr, gap, limitPrice);
                        if (c > best) { kind = "资金抢筹"; best = c; }
                    }
                    // D 放量突破：量比高、成交额够、主力不流出
                    if (hasVol && vr >= 1.8 && s.chgPct >= 2.5
                            && (!hasFund || s.amount >= 8e7) && mr >= -1) {
                        double dd = score(s, "放量突破", speed10, dMain, vr, mr, gap, limitPrice);
                        if (dd > best) { kind = "放量突破"; best = dd; }
                    }
                    if (kind.isEmpty()) {
                        // 本帧不再满足任何条件：不立刻抹掉（还在窗口内），但也不刷新行情
                        continue;
                    }
                    // 实时页只报「本帧新出现的异动」：静态高量比/高涨幅不能反复推同一批票
                    boolean moving = speed10 >= 0.15 || dMain >= 0.3 || p == null;
                    if (!moving) continue;
                    // 备用源缺少量比/主力/成交额，量化维度少，分数封顶，避免和完整快照混排
                    if (!rich) best = Math.min(best, 72);

                    boolean isNew = !ALIVE.containsKey(s.code);
                    Pick pk = isNew ? new Pick() : ALIVE.get(s.code);
                    if (isNew) {
                        pk.bornAt = now;
                        pk.expireAt = now + TTL_MS;   // 只设一次，后续不续命
                    }
                    pk.code = s.code;
                    pk.name = s.name;
                    pk.kind = kind;
                    pk.price = s.price;
                    pk.chgPct = s.chgPct;
                    pk.score = best;
                    pk.limitPrice = limitPrice;
                    pk.gapToLimit = gap;
                    pk.speed10 = speed10;
                    pk.dMain = dMain;
                    pk.volRatio = vr;
                    pk.mainRatio = mr;
                    pk.amount = s.amount;
                    pk.stock = s;
                    // 现价附近即时挂单（短线抢时间窗口，不做回踩），不追到涨停价
                    pk.buy = round2(Math.min(limitPrice * 0.997, s.price * 1.004));
                    if ("抢板".equals(kind)) {
                        pk.target = limitPrice;
                        pk.goal = "封板 " + f2(limitPrice) + "（距涨停 " + f1(gap) + "%）";
                    } else {
                        pk.target = round2(s.price * 1.03);
                        pk.goal = "短线大涨 +3%（" + f2(pk.target) + "）";
                    }
                    pk.basis = basis(s, p, first, dtSec, kind, best, limit, preClose,
                            limitPrice, gap, speed10, dMain, vr, mr, hasVol, hasFund, rich, pk);
                    if (isNew) candidates.add(pk);   // 新命中先攒着，按分数择优
                }
            }

            // 2) 新命中按分数择优：每帧最多放 MAX_FRESH 只，在窗满时淘汰最低分（如实记「挤出」）
            Collections.sort(candidates, new Comparator<Pick>() {
                @Override
                public int compare(Pick a, Pick b) {
                    return Double.compare(b.score, a.score);
                }
            });
            for (Pick c : candidates) {
                if (r.fresh >= MAX_FRESH) break;
                if (ALIVE.size() >= MAX_ALIVE) {
                    String low = null;
                    double lo = Double.MAX_VALUE;
                    for (Map.Entry<String, Pick> e : ALIVE.entrySet()) {
                        if (e.getValue().score < lo) { lo = e.getValue().score; low = e.getKey(); }
                    }
                    if (low == null || lo >= c.score) break;
                    ALIVE.remove(low);
                    r.crowded++;
                }
                ALIVE.put(c.code, c);
                r.fresh++;
            }

            // 3) 掉出活跃榜的旧信号不续命，但也不立即删（等 TTL 自然过期）
            // 4) 输出：按分数降序，同分按剩余窗口长的在前
            r.picks.addAll(ALIVE.values());
            Collections.sort(r.picks, new Comparator<Pick>() {
                @Override
                public int compare(Pick a, Pick b) {
                    if (b.score != a.score) return Double.compare(b.score, a.score);
                    return Long.compare(b.expireAt, a.expireAt);
                }
            });
            if (r.picks.size() > MAX_PICKS) {
                r.picks.subList(MAX_PICKS, r.picks.size()).clear();
            }

            PREV.clear();
            PREV.putAll(cur);
            prevTs = now;
        }
        return r;
    }

    /** 固定阈值打分：只由真实字段算出，不含策略权重或人工偏好 */
    private static double score(Stock s, String kind, double speed10, double dMain,
                                double vr, double mr, double gap, double limitPrice) {
        double sc = 20;
        sc += clamp(speed10 * 5, 0, 14);                 // 涨速
        sc += clamp((vr - 1) * 3, 0, 10);                // 量比
        sc += clamp(mr * 0.8, 0, 12);                    // 主力净占比
        sc += clamp((3.2 - gap) * 3, 0, 12);             // 越接近涨停越高
        if (s.amount > 0) sc += clamp(Math.log10(s.amount / 1e7) * 4, 0, 10);
        sc += clamp(dMain * 1.5, 0, 8);
        if ("抢板".equals(kind)) sc += 6;
        return clamp(sc, 0, 100);
    }

    private static String basis(Stock s, Stock p, boolean first, double dtSec, String kind,
                                double sc, double limitRate, double preClose, double limitPrice,
                                double gap, double speed10, double dMain, double vr, double mr,
                                boolean hasVol, boolean hasFund, boolean rich, Pick pk) {
        StringBuilder sb = new StringBuilder();
        sb.append("命中「").append(kind).append("」· 量化分 ").append((int) sc).append("/100\n");
        sb.append("涨速 ").append(sign1(speed10)).append("%/10s（本帧间隔 ")
                .append(String.format(Locale.US, "%.0f", dtSec)).append("s 折算，")
                .append(p == null ? "新进活跃榜" : "与上一帧差分").append("）\n");
        sb.append(hasVol ? "量比 " + f2(vr) : "量比 缺失")
                .append(" · 主力净占比 ").append(hasFund ? sign1(mr) + "%（Δ" + sign1(dMain) + "）" : "缺失")
                .append(" · 成交额 ").append(hasFund ? money(s.amount) : "缺失").append("\n");
        if (!rich) sb.append("⚠ 备用源字段缺失：本帧只按涨速 + 距涨停 + 涨幅判定，量化维度少、置信度低（分数封顶 72）\n");
        sb.append("现价 ").append(f2(s.price)).append(" · 昨收 ").append(f2(preClose))
                .append(" · 涨停 ").append(f2(limitPrice)).append("（")
                .append((int) (limitRate * 100)).append("%）· 距涨停 ").append(f1(gap)).append("%\n");
        sb.append("买点 ").append(f2(pk.buy)).append(" 现价附近即时挂单 · 目标 ").append(pk.goal).append("\n");
        sb.append("判据：");
        if ("抢板".equals(kind)) {
            sb.append("距涨停≤3.2% 且 必须有真实涨速≥0.25%/10s（备用源≥0.55%）、量比≥1.0、额≥3000万");
        } else if ("加速拉升".equals(kind)) {
            sb.append("涨速≥0.7%/10s（备用源≥1.0%）、涨幅≥1.5%、距涨停≥0.6%、额≥5000万");
        } else if ("资金抢筹".equals(kind)) {
            sb.append("主力占比Δ≥1.2 且 净占比≥2.5%、涨幅≥1.2%、量比≥1.05");
        } else {
            sb.append("量比≥1.8、涨幅≥2.5%、额≥8000万、主力不流出");
        }
        sb.append("\n窗口 ").append(f2(TTL_MS / 60000.0)).append(" 分钟内有效，倒计时归零/已封板自动消失；"
                + "秒级快照 + 本地差分，不是毫秒级行情，不保证成交或封板");
        return sb.toString();
    }

    /** 涨停幅度：北交所 30%、创业板/科创板 20%、主板 10%、ST 5% */
    public static double limitRate(String code, String name) {
        if (name != null && (name.contains("ST") || name.contains("退"))) return 0.05;
        if (code == null) return 0.10;
        if (code.startsWith("8") || code.startsWith("4") || code.startsWith("92")) return 0.30;
        if (code.startsWith("30") || code.startsWith("688")) return 0.20;
        return 0.10;
    }

    private static double round2(double v) {
        return Math.round(v * 100.0) / 100.0;
    }

    private static double clamp(double v, double lo, double hi) {
        return v < lo ? lo : (v > hi ? hi : v);
    }

    private static String f1(double v) {
        return String.format(Locale.US, "%.1f", v);
    }

    private static String f2(double v) {
        return String.format(Locale.US, "%.2f", v);
    }

    private static String sign1(double v) {
        return String.format(Locale.US, "%+.1f", v);
    }

    private static String money(double v) {
        double a = Math.abs(v);
        if (a >= 1e8) return String.format(Locale.US, "%.2f亿", v / 1e8);
        if (a >= 1e4) return String.format(Locale.US, "%.0f万", v / 1e4);
        return String.format(Locale.US, "%.0f", v);
    }
}
