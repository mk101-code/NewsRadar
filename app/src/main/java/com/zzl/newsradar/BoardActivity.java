package com.zzl.newsradar;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** 连板梯队：涨停连板（红）、板块带动、跌停连跌（绿） */
public class BoardActivity extends Activity {

    private static final int TAB_RED = 0;
    private static final int TAB_SECTOR = 1;
    private static final int TAB_GREEN = 2;

    private final List<TextView> tabs = new ArrayList<>();
    private LinearLayout body;
    private TextView tvStatus, tvRefresh, dateChip, backToday;
    private ScrollView sc;

    private int tab = TAB_RED;
    private boolean loading = false;
    private String date = "";
    private String today = "";

    private List<LimitPool.Item> zt = new ArrayList<>();
    private List<LimitPool.Item> dt = new ArrayList<>();
    private List<LimitPool.Item> prevZt = new ArrayList<>();
    private Map<String, LimitPool.Sector> sectors = new LinkedHashMap<>();
    private boolean dtOk = true;      // 跌停池是否请求成功；失败不能当成“无跌停”
    private boolean prevOk = true;    // 昨日涨停池是否请求成功；失败不能当成“新热点”
    private long loadedAt = 0L;
    private String loadError = "";

    private final Handler ui = new Handler(Looper.getMainLooper());

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        today = new SimpleDateFormat("yyyyMMdd", Locale.CHINA).format(new Date());
        date = today;
        buildUi();
        load();
    }

    private void buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Ui.BG);
        Ui.applyInsets(root);

        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(d(14), d(14), d(16), d(4));

        TextView back = Ui.tv(this, "‹", 26f, Ui.TEXT, false);
        back.setPadding(d(4), 0, d(8), d(4));
        back.setOnClickListener(v -> finish());

        LinearLayout titleBox = new LinearLayout(this);
        titleBox.setOrientation(LinearLayout.VERTICAL);
        titleBox.setLayoutParams(new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView t1 = Ui.tv(this, "连板梯队", 20f, Ui.TEXT, true);
        TextView t2 = Ui.tv(this, "涨停池 · 板块带动 · 市场情绪", 10f, Ui.DIM, false);
        t2.setPadding(0, d(2), 0, 0);
        titleBox.addView(t1);
        titleBox.addView(t2);

        dateChip = Ui.chip(this, dateText() + " ‹", Ui.SUB, Ui.CARD, 10f);
        dateChip.setPadding(d(10), d(6), d(10), d(6));
        dateChip.setOnClickListener(v -> {
            if (loading) return;
            date = LimitPool.prevDate(date);
            load();
        });
        backToday = Ui.chip(this, "今天", Ui.ACCENT, 0xFF17243B, 10f);
        backToday.setPadding(d(8), d(6), d(8), d(6));
        backToday.setVisibility(View.GONE);
        backToday.setOnClickListener(v -> {
            if (loading) return;
            date = today;
            load();
        });

        header.addView(back);
        header.addView(titleBox);
        root.addView(header);

        // 工具行：刷新 + 日期回看，独立于标题，层级更清楚
        LinearLayout toolRow = new LinearLayout(this);
        toolRow.setOrientation(LinearLayout.HORIZONTAL);
        toolRow.setGravity(Gravity.CENTER_VERTICAL);
        toolRow.setPadding(d(16), 0, d(16), d(6));
        tvRefresh = Ui.chip(this, "刷新", Ui.ACCENT, Ui.SELECT, 10f);
        tvRefresh.setPadding(d(12), d(6), d(12), d(6));
        tvRefresh.setOnClickListener(v -> load());
        toolRow.addView(tvRefresh);
        toolRow.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1f));
        LinearLayout.LayoutParams dp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        dp.rightMargin = d(6);
        toolRow.addView(backToday, dp);
        toolRow.addView(dateChip);
        root.addView(toolRow);

        tvStatus = Ui.tv(this, "拉取中…", 11f, Ui.DIM, false);
        tvStatus.setPadding(d(16), 0, d(16), d(6));
        root.addView(tvStatus);

        LinearLayout tabRow = new LinearLayout(this);
        tabRow.setOrientation(LinearLayout.HORIZONTAL);
        tabRow.setPadding(d(16), 0, d(16), d(6));
        String[] names = {"涨停连板", "板块带动", "跌停连跌"};
        for (int i = 0; i < names.length; i++) {
            final int idx = i;
            TextView t = Ui.chip(this, names[i], i == 0 ? 0xFFFF8A8A : Ui.SUB,
                    i == 0 ? 0xFF331A1A : Ui.CARD, 12f);
            t.setPadding(d(12), d(7), d(12), d(7));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.rightMargin = d(6);
            t.setLayoutParams(lp);
            t.setOnClickListener(v -> {
                tab = idx;
                styleTabs();
                render();
            });
            tabs.add(t);
            tabRow.addView(t);
        }
        root.addView(tabRow);

        sc = new ScrollView(this);
        sc.setVerticalScrollBarEnabled(false);
        body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(d(16), 0, d(16), d(20));
        sc.addView(body);
        root.addView(sc, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        setContentView(root);
        styleTabs();
    }

    private String dateText() {
        if (date.length() != 8) return "";
        return date.substring(4, 6) + "-" + date.substring(6, 8);
    }

    private void styleTabs() {
        for (int i = 0; i < tabs.size(); i++) {
            boolean on = i == tab;
            TextView t = tabs.get(i);
            if (i == TAB_GREEN) {
                t.setTextColor(on ? 0xFF5FE0AC : Ui.SUB);
                t.setBackground(Ui.round(on ? 0xFF14301F : Ui.CARD, 12f, this));
            } else {
                t.setTextColor(on ? 0xFFFF8A8A : Ui.SUB);
                t.setBackground(Ui.round(on ? 0xFF331A1A : Ui.CARD, 12f, this));
            }
            t.setTypeface(null, on ? Typeface.BOLD : Typeface.NORMAL);
        }
    }

    // ------------------------------------------------------------- 数据

    private void load() {
        if (loading) return;
        if (!Util.isNetworkAvailable(this)) {
            tvStatus.setText(dateText() + " 无网络连接 · 点「刷新」重试");
            Toast.makeText(this, "没有网络连接", Toast.LENGTH_SHORT).show();
            return;
        }
        loading = true;
        tvRefresh.setText("刷新中…");
        tvStatus.setText("正在拉取涨停池、跌停池、板块行情…");
        new Thread(new Runnable() {
            @Override
            public void run() {
                final String requested = date;
                LimitPool.PoolResult zr = LimitPool.ztResult(requested);
                if (!zr.ok) {
                    showFailure("涨停池接口请求失败，未更新也未显示估算数据");
                    return;
                }
                List<LimitPool.Item> z = zr.items;
                final String loadDate;
                if (z.isEmpty()) {
                    // 周末/节假日/盘前，或回看的历史日恰逢休市：自动回退到最近有数据的交易日
                    LimitPool.Prev recent = LimitPool.prevTrade(requested);
                    if (!recent.ok) {
                        showFailure("昨日涨停池回溯失败（网络或接口异常），未显示替代数据");
                        return;
                    }
                    z = recent.zt;
                    loadDate = recent.date.isEmpty() ? requested : recent.date;
                } else {
                    loadDate = requested;
                }
                final LimitPool.Prev prev = LimitPool.prevTrade(loadDate);
                final LimitPool.PoolResult dr = LimitPool.dtResult(loadDate);
                List<LimitPool.Sector> s = new ArrayList<>();
                try {
                    s = LimitPool.sectors();
                } catch (Exception ignore) {
                }
                final Map<String, LimitPool.Sector> sm = LimitPool.sectorMap(s);
                final List<LimitPool.Item> zFinal = z;
                final List<LimitPool.Item> dFinal = dr.items;
                final long now = System.currentTimeMillis();
                ui.post(new Runnable() {
                    @Override
                    public void run() {
                        if (isFinishing()) return;
                        loading = false;
                        tvRefresh.setText("刷新");
                        date = loadDate;
                        dateChip.setText(dateText() + " ‹");
                        backToday.setVisibility(date.equals(today) ? View.GONE : View.VISIBLE);
                        zt = zFinal;
                        dt = dFinal;
                        dtOk = dr.ok;
                        prevOk = prev.ok;
                        prevZt = prev.zt;
                        sectors = sm;
                        loadedAt = now;
                        loadError = "";
                        updateStatus();
                        render();
                    }
                });
            }
        }).start();
    }

    /** 接口失败时不覆盖已有数据；没有旧数据就显示明确的失败提示 */
    private void showFailure(final String msg) {
        ui.post(new Runnable() {
            @Override
            public void run() {
                if (isFinishing()) return;
                loading = false;
                tvRefresh.setText("刷新");
                if (zt.isEmpty() && dt.isEmpty()) {
                    loadError = msg + "。\n请检查网络后点「刷新」重试。";
                    tvStatus.setText(msg + " · 暂无数据");
                    render();
                } else {
                    tvStatus.setText(msg + " · 保留 " + dateText() + " 的上次数据");
                }
                Toast.makeText(BoardActivity.this, msg, Toast.LENGTH_SHORT).show();
            }
        });
    }

    private void updateStatus() {
        String tm = loadedAt > 0
                ? new SimpleDateFormat("HH:mm:ss", Locale.CHINA).format(new Date(loadedAt))
                : "--:--:--";
        String head = dateText() + " · 联网 " + tm + " · ";
        if (zt.isEmpty() && dt.isEmpty() && dtOk) {
            tvStatus.setText(head + "涨停池与跌停池均为空（非交易日/盘前），点日期可回看前一日");
            return;
        }
        int above2 = 0;
        int maxBoard = 0;
        for (LimitPool.Item it : zt) {
            if (it.boards >= 2) above2++;
            maxBoard = Math.max(maxBoard, it.boards);
        }
        StringBuilder sb = new StringBuilder(head);
        sb.append("涨停 ").append(zt.size()).append(" · ");
        if (!dtOk) {
            sb.append("跌停 未取到 · 情绪暂无法判断");
        } else {
            sb.append("跌停 ").append(dt.size());
            String mood;
            if (dt.isEmpty()) mood = "无跌停，情绪强";
            else {
                double ratio = (double) zt.size() / dt.size();
                mood = ratio >= 2 ? "涨停远多于跌停，情绪偏强"
                        : (ratio >= 1 ? "多空接近" : "跌停多于涨停，情绪弱");
            }
            sb.append(" · ").append(mood);
        }
        sb.append(" · 2板以上 ").append(above2).append(" · 最高 ").append(maxBoard).append("板");
        if (!prevOk) sb.append(" · 昨日涨停池未取到，延续性暂无法判断");
        tvStatus.setText(sb.toString());
    }

    // ------------------------------------------------------------- 渲染

    private void render() {
        body.removeAllViews();
        if (loadError != null && !loadError.isEmpty()) {
            body.addView(emptyTip(loadError));
            return;
        }
        if (zt.isEmpty() && !dtOk) {
            body.addView(emptyTip(dateText() + " 涨停池暂无数据，且跌停池请求失败。\n未展示任何估算或替代数据，请稍后点「刷新」重试。"));
            return;
        }
        if (zt.isEmpty() && dt.isEmpty()) {
            body.addView(emptyTip(dateText() + " 没有抓到涨停/跌停数据。\n非交易日、盘前或接口临时异常都会这样，请以刷新后的结果为准。"));
            return;
        }
        if (tab == TAB_RED) renderRed();
        else if (tab == TAB_SECTOR) renderSector();
        else renderGreen();
    }

    private TextView emptyTip(String s) {
        TextView t = Ui.tv(this, s, 12.5f, Ui.DIM, false);
        t.setLineSpacing(d(5), 1f);
        t.setPadding(0, d(20), 0, 0);
        t.setGravity(Gravity.CENTER);
        return t;
    }

    /** 涨停连板梯队 */
    private void renderRed() {
        if (zt.isEmpty()) {
            body.addView(emptyTip(dateText() + " 没有涨停。"));
            return;
        }
        int curBoard = -1;
        for (LimitPool.Item it : zt) {
            if (it.boards < 2) continue;
            if (it.boards != curBoard) {
                body.addView(groupTitle(it.boards + " 连板", 0xFFFF8A8A));
                curBoard = it.boards;
            }
            body.addView(itemCard(it, false));
        }
        boolean firstDone = false;
        for (LimitPool.Item it : zt) {
            if (it.boards == 1) {
                if (!firstDone) {
                    body.addView(groupTitle("首板", 0xFF9AA6B8));
                    firstDone = true;
                }
                body.addView(itemCard(it, false));
            }
        }
    }

    private TextView groupTitle(String s, int color) {
        TextView t = Ui.tv(this, s, 12.5f, color, true);
        t.setPadding(0, d(14), 0, d(6));
        return t;
    }

    private View itemCard(final LimitPool.Item it, boolean down) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(Ui.round(Ui.CARD, 10f, this));
        card.setPadding(d(12), d(10), d(12), d(10));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = d(6);
        card.setLayoutParams(lp);

        LinearLayout row1 = new LinearLayout(this);
        row1.setOrientation(LinearLayout.HORIZONTAL);
        row1.setGravity(Gravity.CENTER_VERTICAL);

        TextView name = Ui.tv(this, it.name + "  " + it.code, 14f, Ui.TEXT, true);
        row1.addView(name, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView chg = Ui.tv(this, sign(it.chg) + "%", 12.5f,
                down ? 0xFF5FE0AC : 0xFFFF8A8A, true);
        row1.addView(chg);
        card.addView(row1);

        StringBuilder sb = new StringBuilder();
        sb.append(it.sector.isEmpty() ? "未分类" : it.sector);
        if (!down) {
            if (it.fund > 0) sb.append(" · 封单 ").append(money(it.fund));
            if (it.firstTime > 0) sb.append(" · 首封 ").append(LimitPool.timeText(it.firstTime));
            if (it.breakTimes > 0) sb.append(" · 炸板 ").append(it.breakTimes).append("次");
            if (it.statCt >= 2) sb.append(" · ").append(it.statDays).append("日").append(it.statCt).append("板");
        } else {
            if (it.breakTimes > 0) sb.append(" · 开板 ").append(it.breakTimes).append("次");
            sb.append(" · 连续 ").append(it.boards).append(" 跌停");
        }
        TextView sub = Ui.tv(this, sb.toString() + " · 点看近30日K线 ›", 10.5f, Ui.DIM, false);
        sub.setPadding(0, d(5), 0, 0);
        card.addView(sub);

        card.setOnClickListener(v -> showKLine(it));
        return card;
    }

    /** 点股票直接看近 30 日 K 线（真实日 K 多源回退），不用跳浏览器 */
    private void showKLine(final LimitPool.Item it) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(d(14), d(10), d(14), d(8));

        TextView title = Ui.tv(this, it.name + "  " + it.code + " · 近30日K线", 14f, Ui.TEXT, true);
        box.addView(title);
        final TextView stat = Ui.tv(this, "正在拉取日 K 线…", 10.5f, Ui.DIM, false);
        stat.setPadding(0, d(4), 0, d(6));
        box.addView(stat);

        final KChartView chart = new KChartView(this);
        box.addView(chart, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        final TextView detail = Ui.tv(this, "", 10.5f, Ui.BODY, false);
        detail.setLineSpacing(d(3), 1f);
        detail.setPadding(0, d(6), 0, 0);
        box.addView(detail);

        LinearLayout btns = new LinearLayout(this);
        btns.setOrientation(LinearLayout.HORIZONTAL);
        btns.setPadding(0, d(8), 0, 0);
        TextView open = Ui.chip(this, "打开行情页", Ui.ACCENT, Ui.SELECT, 10f);
        open.setPadding(d(10), d(6), d(10), d(6));
        open.setOnClickListener(v -> {
            try {
                String prefix = it.market == 1 ? "sh"
                        : (it.code.startsWith("8") || it.code.startsWith("4") || it.code.startsWith("92")
                        ? "bj" : "sz");
                startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(
                        "https://quote.eastmoney.com/" + prefix + it.code + ".html")));
            } catch (Exception e) {
                Toast.makeText(this, "打不开行情页", Toast.LENGTH_SHORT).show();
            }
        });
        btns.addView(open);
        box.addView(btns);

        ScrollView wrap = new ScrollView(this);
        wrap.setVerticalScrollBarEnabled(false);
        wrap.addView(box);
        new AlertDialog.Builder(this)
                .setView(wrap)
                .setPositiveButton("关闭", null)
                .show();

        new Thread(new Runnable() {
            @Override
            public void run() {
                final List<KBar> ks = StockApi.kline(it.secid(), 30);
                ui.post(new Runnable() {
                    @Override
                    public void run() {
                        if (isFinishing()) return;
                        if (ks.isEmpty()) {
                            stat.setText("日 K 拉取失败（第三方接口暂不可用），可稍后重试或点「打开行情页」");
                            return;
                        }
                        chart.setData(ks, it.name);
                        KBar f = ks.get(0), l = ks.get(ks.size() - 1);
                        double chg = f.close > 0 ? (l.close / f.close - 1) * 100 : 0;
                        double maxV = 0;
                        for (KBar b : ks) maxV = Math.max(maxV, b.volume);
                        stat.setText(ks.size() + " 根日K · " + f.date + " ~ " + l.date
                                + " · 区间 " + sign(chg) + "% · 现价 " + String.format(Locale.US, "%.2f", l.close));
                        StringBuilder sb = new StringBuilder();
                        // 开/高/低/收必须同属最新一根日K，不能混用区间首日的开盘价
                        sb.append("最新日K ").append(l.date).append(" · 开 ")
                                .append(String.format(Locale.US, "%.2f", l.open))
                                .append(" · 高 ").append(String.format(Locale.US, "%.2f", l.high))
                                .append(" · 低 ").append(String.format(Locale.US, "%.2f", l.low))
                                .append(" · 收 ").append(String.format(Locale.US, "%.2f", l.close))
                                .append(" · 当日 ")
                                .append(sign(l.open > 0 ? (l.close / l.open - 1) * 100 : 0)).append("%\n");
                        double ma5 = 0, ma10 = 0;
                        int n5 = Math.min(5, ks.size()), n10 = Math.min(10, ks.size());
                        for (int i = ks.size() - n5; i < ks.size(); i++) ma5 += ks.get(i).close;
                        for (int i = ks.size() - n10; i < ks.size(); i++) ma10 += ks.get(i).close;
                        ma5 /= Math.max(1, n5);
                        ma10 /= Math.max(1, n10);
                        sb.append("MA5 ").append(String.format(Locale.US, "%.2f", ma5))
                                .append(" · MA10 ").append(String.format(Locale.US, "%.2f", ma10))
                                .append(" · ").append(ma5 > ma10 ? "短均线在长均线之上" : "短均线在长均线之下")
                                .append("\n黄线 MA5 / 蓝线 MA10 · 红涨绿跌 · 下方为成交量");
                        detail.setText(sb.toString());
                    }
                });
            }
        }).start();
    }

    /** 板块带动 */
    private void renderSector() {
        Map<String, List<LimitPool.Item>> map = new LinkedHashMap<>();
        for (LimitPool.Item it : zt) {
            String k = it.sector.isEmpty() ? "未分类" : it.sector;
            List<LimitPool.Item> l = map.get(k);
            if (l == null) {
                l = new ArrayList<>();
                map.put(k, l);
            }
            l.add(it);
        }
        if (map.isEmpty()) {
            body.addView(emptyTip(dateText() + " 没有涨停，谈不上板块带动。"));
            return;
        }
        final List<Map.Entry<String, List<LimitPool.Item>>> list =
                new ArrayList<>(map.entrySet());
        list.sort((a, b) -> {
            int c = b.getValue().size() - a.getValue().size();
            if (c != 0) return c;
            return maxBoard(b.getValue()) - maxBoard(a.getValue());
        });

        TextView note = Ui.tv(this, "按涨停家数排序。带动 = 板块里有连板 + 板块整体也在涨；"
                + "延续看昨日同板块有几只涨停。板块绿着只有一两只涨停就是没带动。", 10.5f, Ui.DIM, false);
        note.setLineSpacing(d(4), 1f);
        note.setPadding(0, 0, 0, d(10));
        body.addView(note);

        for (Map.Entry<String, List<LimitPool.Item>> e : list) {
            String sectorName = e.getKey();
            List<LimitPool.Item> items = e.getValue();
            int maxB = maxBoard(items);
            LimitPool.Sector sec = LimitPool.find(sectors, sectorName);

            LinearLayout card = new LinearLayout(this);
            card.setOrientation(LinearLayout.VERTICAL);
            card.setBackground(Ui.round(Ui.CARD, 10f, this));
            card.setPadding(d(12), d(11), d(12), d(11));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.bottomMargin = d(6);
            card.setLayoutParams(lp);

            LinearLayout row1 = new LinearLayout(this);
            row1.setOrientation(LinearLayout.HORIZONTAL);
            row1.setGravity(Gravity.CENTER_VERTICAL);
            TextView nm = Ui.tv(this, sectorName, 14f, Ui.TEXT, true);
            row1.addView(nm, new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            TextView cnt = Ui.tv(this, "涨停 " + items.size() + " 只 · 最高 " + maxB + " 板",
                    11f, 0xFFFFB36B, false);
            row1.addView(cnt);
            card.addView(row1);

            int prevN = prevCount(sectorName);
            String drive = sec == null
                    ? "板块涨幅没取到（行情接口临时异常，只看涨停数）"
                    : LimitPool.driveText(sec, items.size(), maxB)
                    + " · 板块内上涨占比 " + sec.upRatioText();
            TextView dr = Ui.tv(this, drive, 11f,
                    sec == null ? Ui.DIM : (sec.chg > 0.5 ? 0xFF7DE2A8 : 0xFFFF9C9C), false);
            dr.setPadding(0, d(5), 0, 0);
            card.addView(dr);

            String cont;
            boolean good = false;
            if (!prevOk) {
                cont = "延续性：昨日涨停池未取到，暂无法判断（不按新热点处理）";
            } else {
                cont = "昨日同板块 " + (prevN > 0 ? prevN + " 只涨停 → " : "无涨停 → ")
                        + LimitPool.continuityText(items.size(), prevN);
                good = cont.contains("延续放大") || cont.contains("持平延续") || cont.contains("新热点");
            }
            TextView ct = Ui.tv(this, cont, 10.5f, good ? 0xFF7DE2A8 : Ui.SUB, false);
            ct.setPadding(0, d(3), 0, d(4));
            card.addView(ct);

            StringBuilder names = new StringBuilder();
            for (LimitPool.Item it : items) {
                if (names.length() > 0) names.append("　");
                names.append(it.name).append("(").append(it.boards).append("板)");
            }
            TextView nl = Ui.tv(this, names.toString(), 10.5f, Ui.SUB, false);
            nl.setLineSpacing(d(4), 1f);
            card.addView(nl);

            body.addView(card);
        }
    }

    private int prevCount(String sector) {
        int n = 0;
        for (LimitPool.Item it : prevZt) {
            String k = it.sector.isEmpty() ? "未分类" : it.sector;
            if (k.equals(sector)) n++;
        }
        return n;
    }

    private static int maxBoard(List<LimitPool.Item> items) {
        int m = 0;
        for (LimitPool.Item it : items) m = Math.max(m, it.boards);
        return m;
    }

    /** 跌停连跌（绿） */
    private void renderGreen() {
        if (!dtOk) {
            body.addView(emptyTip(dateText() + " 跌停池请求失败，无法判断是否有跌停。\n请点「刷新」重试，不会用空数据冒充“无跌停”。"));
            return;
        }
        if (dt.isEmpty()) {
            body.addView(emptyTip(dateText() + " 没有跌停。\n一般来说这是情绪不错的一天。"));
            return;
        }
        int lastBoard = -1;
        for (LimitPool.Item it : dt) {
            if (it.boards != lastBoard) {
                body.addView(groupTitle(it.boards + " 连跌停", 0xFF5FE0AC));
                lastBoard = it.boards;
            }
            body.addView(itemCard(it, true));
        }
        TextView note = Ui.tv(this, "\"跌停\"看的是封单和开板：开板次数多的，说明有资金在撬；"
                + "连续跌停天数多的，通常是有实质利空还没消化。", 10.5f, Ui.DIM, false);
        note.setLineSpacing(d(4), 1f);
        note.setPadding(0, d(12), 0, 0);
        body.addView(note);
    }

    // ------------------------------------------------------------- 工具

    private static String sign(double v) {
        return String.format(Locale.US, "%+.2f", v);
    }

    private static String money(double v) {
        double a = Math.abs(v);
        if (a >= 1e8) return String.format(Locale.US, "%.2f亿", v / 1e8);
        if (a >= 1e4) return String.format(Locale.US, "%.0f万", v / 1e4);
        return String.format(Locale.US, "%.0f", v);
    }

    private int d(float v) {
        return Ui.dp(this, v);
    }
}
