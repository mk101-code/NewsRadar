package com.zzl.newsradar;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.FileInputStream;
import java.nio.charset.Charset;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/** 选股：实时筛选 / 回测 / 复盘 */
public class StockActivity extends Activity {

    private static final int PAGE_LIST = 0;
    private static final int PAGE_LIVE = 1;
    private static final int PAGE_REVIEW = 2;

    private final List<Stock> all = new ArrayList<>();
    private final List<Stock> shown = new ArrayList<>();
    private final List<TextView> strategyChips = new ArrayList<>();
    private final List<TextView> cycleChips = new ArrayList<>();
    private final List<TextView> ruleChips = new ArrayList<>();
    private final List<TextView> sizeChips = new ArrayList<>();
    private final List<TextView> trackChips = new ArrayList<>();
    private final List<TextView> parentChips = new ArrayList<>();
    private final List<TextView> sortChips = new ArrayList<>();
    private final List<TextView> keyChips = new ArrayList<>();
    private final Set<String> enriched = new HashSet<>();
    private final List<String> trackNames = new ArrayList<>();

    private ListView list;
    private Adapter adapter;
    private TextView tvStatus, tvEmpty, tvRefresh, tvAuto, tvWin, tvWave, tvPhase, tvReview, tvResult, tvNews;
    private TextView navSel, navLive, navRev;
    private View pageList, pageLive, pageReview;
    private LinearLayout trackBoxRef, parentBoxRef;
    private View newsRow;
    private NewsSignal.Signal signal = new NewsSignal.Signal();
    private FactorLab.Report report = new FactorLab.Report();
    private String trackFilter = "";
    private String parentFilter = "";

    private int strategyIdx = 0;
    private int cycleIdx = 0;
    private int ruleIdx = 0;
    private int sampleSize = 40;
    private int sortIdx = 0;      // 0 默认 / 1 正序 / 2 倒序
    private int sortKey = 0;      // 0 现价 / 1 今日涨幅
    private int page = PAGE_LIST;
    private boolean loading = false;
    private boolean auto = false;
    private boolean backtesting = false;
    private boolean reviewing = false;
    private boolean winLoading = false;
    private boolean verifying = false;
    private boolean pulseOn = false;
    private boolean pulsing = false;
    private boolean focusing = false;
    private final Map<String, String> pulseMap = new HashMap<>();
    private Pulse.Result pulseResult = null;
    private TextView tvPulse;
    private TextView tvFocusMeta;
    private LinearLayout focusBox;
    private final List<WaveLab.Band> bands = new ArrayList<>();
    private long lastUpdate = 0;

    // ---------------- 实时短线买点页 ----------------
    private boolean liveOn = false;
    private boolean liveRunning = false;
    private LiveSignal.Result liveResult = null;
    private TextView tvLiveStatus, tvLiveSwitch;
    private LinearLayout liveBox;

    private final Handler ui = new Handler(Looper.getMainLooper());

    private static final long AUTO_INTERVAL = 60000L;  // 60 秒，减少流量与被限流概率
    private static final String REVIEW_CACHE = "review_cache.txt";

    private final Runnable autoTask = new Runnable() {
        @Override
        public void run() {
            if (!auto) return;
            // 仅在 A 股交易时段自动拉全市场，非交易时段不空转
            if (Util.isTradingTime() && page == PAGE_LIST && !loading) startLoad(true);
            ui.postDelayed(this, AUTO_INTERVAL);
        }
    };

    /** 秒级异动捕捉：轻量增量快照 + 本地差分，10 秒一次，只在交易时段与筛选页运行 */
    private final Runnable pulseTask = new Runnable() {
        @Override
        public void run() {
            if (!pulseOn) return;
            if (Util.isTradingTime() && page == PAGE_LIST && !loading && !pulsing) runPulse();
            ui.postDelayed(this, Pulse.INTERVAL_MS);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        buildUi();
        startLoad(false);
    }

    @Override
    protected void onResume() {
        super.onResume();
        ui.removeCallbacks(autoTask);  // 先清掉旧调度，避免自动刷新叠加
        ui.removeCallbacks(pulseTask);
        if (auto) ui.postDelayed(autoTask, AUTO_INTERVAL);
        if (pulseOn) ui.postDelayed(pulseTask, Pulse.INTERVAL_MS);
        if (liveOn && page == PAGE_LIVE) {
            ui.removeCallbacks(liveTask);
            ui.removeCallbacks(liveClock);
            ui.postDelayed(liveTask, 800L);
            ui.postDelayed(liveClock, 1000L);
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        ui.removeCallbacks(autoTask);
        ui.removeCallbacks(pulseTask);
        ui.removeCallbacks(liveTask);
        ui.removeCallbacks(liveClock);
    }

    /** 实时页：10 秒一帧轻量快照 + 本地差分，只在实时页与交易时段运行 */
    private final Runnable liveTask = new Runnable() {
        @Override
        public void run() {
            if (!liveOn) return;
            if (page == PAGE_LIVE && !liveRunning && Util.isTradingTime()) runLive();
            ui.postDelayed(this, LiveSignal.INTERVAL_MS);
        }
    };

    /** 倒计时每秒刷新一次，纯本地，不联网 */
    private final Runnable liveClock = new Runnable() {
        @Override
        public void run() {
            if (!liveOn || page != PAGE_LIVE) return;
            renderLiveClock();
            ui.postDelayed(this, 1000L);
        }
    };

    // ---------------------------------------------------------------- UI

    private void buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Ui.BG);
        Ui.applyInsets(root);

        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(d(14), d(14), d(16), d(6));

        TextView back = Ui.tv(this, "‹", 26f, Ui.TEXT, false);
        back.setPadding(d(4), 0, d(8), d(4));
        back.setOnClickListener(v -> finish());

        LinearLayout titleBox = new LinearLayout(this);
        titleBox.setOrientation(LinearLayout.VERTICAL);
        titleBox.setLayoutParams(new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView t1 = Ui.tv(this, "选股", 20f, Ui.TEXT, true);
        TextView t2 = Ui.tv(this, "A股实时快照 · 细分赛道 + 量化因子 · 无登录", 10f, Ui.DIM, false);
        t2.setPadding(0, d(2), 0, 0);
        titleBox.addView(t1);
        titleBox.addView(t2);

        tvAuto = Ui.chip(this, "自动刷新 关", Ui.SUB, Ui.CARD, 12f);
        tvAuto.setPadding(d(10), d(7), d(10), d(7));
        tvAuto.setOnClickListener(v -> {
            auto = !auto;
            tvAuto.setText(auto ? "自动刷新 开" : "自动刷新 关");
            tvAuto.setTextColor(auto ? Ui.ACCENT : Ui.SUB);
            tvAuto.setBackground(Ui.round(auto ? 0xFF17243B : Ui.CARD, 12f, this));
            ui.removeCallbacks(autoTask);
            if (auto) ui.postDelayed(autoTask, AUTO_INTERVAL);
        });

        tvRefresh = Ui.chip(this, "刷新", Ui.ACCENT, 0xFF17243B, 12f);
        tvRefresh.setPadding(d(12), d(7), d(12), d(7));
        tvRefresh.setOnClickListener(v -> startLoad(false));

        LinearLayout.LayoutParams m1 = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        m1.rightMargin = d(6);
        header.addView(back);
        header.addView(titleBox);
        header.addView(tvAuto, m1);
        header.addView(tvRefresh);
        root.addView(header);

        tvStatus = Ui.tv(this, "准备中…", 11f, Ui.DIM, false);
        tvStatus.setPadding(d(16), 0, d(16), d(4));
        root.addView(tvStatus);

        // 消息面 + 因子检验状态，点开看信号与检验明细
        LinearLayout newsRow = new LinearLayout(this);
        newsRow.setOrientation(LinearLayout.HORIZONTAL);
        newsRow.setGravity(Gravity.CENTER_VERTICAL);
        newsRow.setPadding(d(16), 0, d(12), d(6));
        tvNews = Ui.tv(this, "消息面：读取本机新闻缓存…", 10.5f, 0xFF8FA6C8, false);
        tvNews.setSingleLine(true);
        tvNews.setEllipsize(android.text.TextUtils.TruncateAt.END);
        tvNews.setOnClickListener(v -> showSignalDetail());
        newsRow.addView(tvNews, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView verify = Ui.chip(this, "检验因子", Ui.ACCENT, 0xFF17243B, 10f);
        verify.setPadding(d(9), d(5), d(9), d(5));
        verify.setOnClickListener(v -> startVerify());
        newsRow.addView(verify);
        tvPulse = Ui.chip(this, "捕捉 关", Ui.SUB, Ui.CARD, 10f);
        tvPulse.setPadding(d(9), d(5), d(9), d(5));
        tvPulse.setOnClickListener(v -> togglePulse());
        LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        plp.leftMargin = d(6);
        newsRow.addView(tvPulse, plp);
        root.addView(newsRow);
        this.newsRow = newsRow;

        tvWin = Ui.tv(this, "", 10.5f, 0xFF6E7C92, false);
        tvWin.setPadding(d(16), 0, d(16), d(8));
        tvWin.setOnClickListener(v -> switchPage(PAGE_LIVE));
        tvWin.setText("实时买点页 › 3 分钟窗口，错过自动消失");
        root.addView(tvWin);

        // 板块级持续波段（鱼身）提示：点开看赛道榜，可直接切到该赛道吃鱼身
        tvWave = Ui.tv(this, "持续波段：等待日K 补齐…", 10.5f, 0xFFE8B96A, false);
        tvWave.setPadding(d(16), 0, d(16), d(8));
        tvWave.setSingleLine(true);
        tvWave.setEllipsize(android.text.TextUtils.TruncateAt.END);
        tvWave.setOnClickListener(v -> showWaveDialog());
        root.addView(tvWave);

        // v3.1 波段阶段分类：鱼头 / 鱼身 / 鱼尾 + 更早的「早鱼身」，分开单独列
        tvPhase = Ui.tv(this, "波段阶段分类：等待日K 补齐…", 10.5f, 0xFF7DE2A8, false);
        tvPhase.setPadding(d(16), 0, d(16), d(8));
        tvPhase.setSingleLine(true);
        tvPhase.setEllipsize(android.text.TextUtils.TruncateAt.END);
        tvPhase.setOnClickListener(v -> showPhaseDialog());
        root.addView(tvPhase);

        FrameLayout content = new FrameLayout(this);
        content.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        pageList = buildListPage();
        pageLive = buildLivePage();
        pageReview = buildReviewPage();
        content.addView(pageList);
        content.addView(pageLive);
        content.addView(pageReview);
        pageLive.setVisibility(View.GONE);
        pageReview.setVisibility(View.GONE);
        root.addView(content);

        LinearLayout nav = new LinearLayout(this);
        nav.setOrientation(LinearLayout.HORIZONTAL);
        nav.setBackgroundColor(0xFF10141C);
        navSel = navItem("筛选");
        navLive = navItem("实时");
        navRev = navItem("复盘");
        nav.addView(navSel, new LinearLayout.LayoutParams(0, d(50), 1f));
        nav.addView(navLive, new LinearLayout.LayoutParams(0, d(50), 1f));
        nav.addView(navRev, new LinearLayout.LayoutParams(0, d(50), 1f));
        navSel.setOnClickListener(v -> switchPage(PAGE_LIST));
        navLive.setOnClickListener(v -> switchPage(PAGE_LIVE));
        navRev.setOnClickListener(v -> switchPage(PAGE_REVIEW));
        root.addView(Ui.line(this, Ui.LINE));
        root.addView(nav);

        setContentView(root);
        switchPage(PAGE_LIST);
    }

    private TextView navItem(String s) {
        return Ui.navItem(this, s);
    }

    private View buildListPage() {
        LinearLayout pageBox = new LinearLayout(this);
        pageBox.setOrientation(LinearLayout.VERTICAL);

        // 小节标签固定在左侧，策略 chip 单独横滚，和下面的「持有周期」行对齐
        LinearLayout chipRow = new LinearLayout(this);
        chipRow.setOrientation(LinearLayout.HORIZONTAL);
        chipRow.setGravity(Gravity.CENTER_VERTICAL);
        chipRow.setPadding(d(16), 0, d(16), d(6));
        TextView sl = Ui.tv(this, "策略", 10.5f, Ui.DIM, false);
        sl.setPadding(0, d(6), d(8), 0);
        chipRow.addView(sl);

        LinearLayout chips = new LinearLayout(this);
        chips.setOrientation(LinearLayout.HORIZONTAL);
        for (int i = 0; i < StockStrategy.NAMES.length; i++) {
            final int idx = i;
            TextView c = Ui.chip(this, StockStrategy.NAMES[i],
                    i == 0 ? Ui.ACCENT : Ui.SUB, i == 0 ? 0xFF17243B : Ui.CARD, 12f);
            c.setPadding(d(11), d(7), d(11), d(7));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.rightMargin = d(6);
            c.setLayoutParams(lp);
            c.setOnClickListener(v -> {
                strategyIdx = idx;
                styleStrategies();
                applyStrategy();
            });
            strategyChips.add(c);
            chips.addView(c);
        }
        HorizontalScrollView hs = new HorizontalScrollView(this);
        hs.setHorizontalScrollBarEnabled(false);
        hs.addView(chips);
        chipRow.addView(hs, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        pageBox.addView(chipRow);

        // 两级赛道：先选大的总体板块，再选该板块下的细分赛道
        LinearLayout parentRow = new LinearLayout(this);
        parentRow.setOrientation(LinearLayout.HORIZONTAL);
        parentRow.setGravity(Gravity.CENTER_VERTICAL);
        parentRow.setPadding(d(16), 0, d(16), d(6));
        TextView pl = Ui.tv(this, "板块", 10.5f, Ui.DIM, false);
        pl.setPadding(0, d(6), d(8), 0);
        parentRow.addView(pl);
        final LinearLayout parentBox = new LinearLayout(this);
        parentBox.setOrientation(LinearLayout.HORIZONTAL);
        HorizontalScrollView phs = new HorizontalScrollView(this);
        phs.setHorizontalScrollBarEnabled(false);
        phs.addView(parentBox);
        parentRow.addView(phs, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        pageBox.addView(parentRow);
        parentBoxRef = parentBox;

        // 细分赛道筛选：选完仍落到具体 A 股个股
        LinearLayout trackRow = new LinearLayout(this);
        trackRow.setOrientation(LinearLayout.HORIZONTAL);
        trackRow.setGravity(Gravity.CENTER_VERTICAL);
        trackRow.setPadding(d(16), 0, d(16), d(6));
        TextView tl = Ui.tv(this, "赛道", 10.5f, Ui.DIM, false);
        tl.setPadding(0, d(6), d(8), 0);
        trackRow.addView(tl);
        final LinearLayout trackBox = new LinearLayout(this);
        trackBox.setOrientation(LinearLayout.HORIZONTAL);
        HorizontalScrollView ths = new HorizontalScrollView(this);
        ths.setHorizontalScrollBarEnabled(false);
        ths.addView(trackBox);
        trackRow.addView(ths, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        pageBox.addView(trackRow);
        trackBoxRef = trackBox;

        LinearLayout cycles = new LinearLayout(this);
        cycles.setOrientation(LinearLayout.HORIZONTAL);
        cycles.setPadding(d(16), 0, d(16), d(6));
        TextView cl = Ui.tv(this, "周期", 10.5f, Ui.DIM, false);
        cl.setPadding(0, d(6), d(8), 0);
        cycles.addView(cl);
        for (int i = 0; i < TrackStore.CYCLE_NAMES.length; i++) {
            final int idx = i;
            TextView c = Ui.chip(this, TrackStore.CYCLE_NAMES[i],
                    i == 0 ? 0xFF7DE2A8 : Ui.SUB, i == 0 ? 0xFF14301F : Ui.CARD, 10f);
            c.setPadding(d(9), d(5), d(9), d(5));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.rightMargin = d(6);
            c.setLayoutParams(lp);
            c.setOnClickListener(v -> {
                cycleIdx = idx;
                styleCycles();
                applyStrategy();
            });
            cycleChips.add(c);
            cycles.addView(c);
        }
        pageBox.addView(cycles);

        // 排序：默认（评分降序）/ 正序 / 倒序，维度为现价或今日涨幅
        LinearLayout sortRow = new LinearLayout(this);
        sortRow.setOrientation(LinearLayout.HORIZONTAL);
        sortRow.setGravity(Gravity.CENTER_VERTICAL);
        sortRow.setPadding(d(16), 0, d(16), d(6));
        TextView sl2 = Ui.tv(this, "排序", 10.5f, Ui.DIM, false);
        sl2.setPadding(0, d(6), d(8), 0);
        sortRow.addView(sl2);
        String[] sortNames = {"默认", "正序", "倒序"};
        for (int i = 0; i < sortNames.length; i++) {
            final int idx = i;
            TextView c = Ui.chip(this, sortNames[i], i == 0 ? Ui.ACCENT : Ui.SUB,
                    i == 0 ? 0xFF17243B : Ui.CARD, 10f);
            c.setPadding(d(9), d(5), d(9), d(5));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.rightMargin = d(5);
            c.setLayoutParams(lp);
            c.setOnClickListener(v -> {
                sortIdx = idx;
                styleSorts();
                applyStrategy();
            });
            sortChips.add(c);
            sortRow.addView(c);
        }
        String[] keyNames = {"按现价", "按今日涨幅"};
        for (int i = 0; i < keyNames.length; i++) {
            final int idx = i;
            TextView c = Ui.chip(this, keyNames[i], i == 0 ? 0xFF7DE2A8 : Ui.SUB,
                    i == 0 ? 0xFF14301F : Ui.CARD, 10f);
            c.setPadding(d(9), d(5), d(9), d(5));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.rightMargin = d(5);
            c.setLayoutParams(lp);
            c.setOnClickListener(v -> {
                sortKey = idx;
                styleSorts();
                applyStrategy();
            });
            keyChips.add(c);
            sortRow.addView(c);
        }
        pageBox.addView(sortRow);

        FrameLayout holder = new FrameLayout(this);
        list = new ListView(this);
        list.setDivider(null);
        list.setDividerHeight(0);
        list.setSelector(new android.graphics.drawable.ColorDrawable(0));
        list.setCacheColorHint(0);
        list.setVerticalScrollBarEnabled(false);
        adapter = new Adapter();
        list.setAdapter(adapter);
        holder.addView(list, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        tvEmpty = Ui.tv(this, "点「刷新」拉取行情\n或换一个策略 / 赛道", 13f, Ui.DIM, false);
        tvEmpty.setGravity(Gravity.CENTER);
        tvEmpty.setLineSpacing(d(6), 1f);
        holder.addView(tvEmpty, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        pageBox.addView(holder, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        return pageBox;
    }

    /** 「实时」页：3 分钟短线买点窗口，10 秒一帧持续更新，错过买点自动消失 */
    private View buildLivePage() {
        LinearLayout pageBox = new LinearLayout(this);
        pageBox.setOrientation(LinearLayout.VERTICAL);
        pageBox.setPadding(d(16), 0, d(16), d(12));

        TextView intro = Ui.tv(this, LiveSignal.INTRO, 11f, Ui.DIM, false);
        intro.setLineSpacing(d(4), 1f);
        intro.setPadding(0, d(10), 0, d(8));
        pageBox.addView(intro);

        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        tvLiveStatus = Ui.tv(this, "实时未启动 · 进入本页自动开始", 11f, Ui.GOOD, false);
        head.addView(tvLiveStatus, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        tvLiveSwitch = Ui.chip(this, "实时 开", Ui.ACCENT, 0xFF17243B, 10f);
        tvLiveSwitch.setPadding(d(10), d(5), d(10), d(5));
        tvLiveSwitch.setOnClickListener(v -> toggleLive());
        head.addView(tvLiveSwitch);
        TextView once = Ui.chip(this, "刷一帧", Ui.SUB, Ui.CARD, 10f);
        once.setPadding(d(10), d(5), d(10), d(5));
        once.setOnClickListener(v -> runLive());
        LinearLayout.LayoutParams olp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        olp.leftMargin = d(6);
        head.addView(once, olp);
        pageBox.addView(head);

        ScrollView sc = new ScrollView(this);
        sc.setVerticalScrollBarEnabled(false);
        liveBox = new LinearLayout(this);
        liveBox.setOrientation(LinearLayout.VERTICAL);
        sc.addView(liveBox);
        pageBox.addView(sc, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        return pageBox;
    }

    private View liveCard(final LiveSignal.Pick pk, long now) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(Ui.round(Ui.CARD, 12f, this));
        card.setPadding(d(12), d(10), d(12), d(10));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = d(8);
        card.setLayoutParams(lp);
        card.setTag("live_card:" + pk.code);

        TextView t = Ui.tv(this, pk.name + "  " + pk.code + "   " + pk.kind
                + " · " + (int) pk.score + "分", 13f, Ui.TEXT, true);
        card.addView(t);
        TextView p = Ui.tv(this, "现价 " + fmt(pk.price) + "（" + sign(pk.chgPct) + "%）"
                + " · 买点 " + fmt(pk.buy) + " · 目标 " + pk.goal, 11.5f, Ui.UP, false);
        p.setPadding(0, d(4), 0, 0);
        card.addView(p);
        TextView b = Ui.tv(this, pk.basis, 10.5f, Ui.BODY, false);
        b.setLineSpacing(d(3), 1f);
        b.setPadding(0, d(5), 0, 0);
        card.addView(b);
        TextView left = Ui.tv(this, "窗口剩余 " + pk.leftText(now) + " · 点看近30日K线 ›",
                10.5f, 0xFFE8B96A, false);
        left.setPadding(0, d(6), 0, 0);
        left.setTag("live_left:" + pk.code);
        card.addView(left);
        card.setOnClickListener(v -> {
            if (pk.stock != null) showDetail(pk.stock);
        });
        return card;
    }

    /** 一次实时帧：轻量活跃榜快照 → 差分打分 → 输出在窗候选 */
    private void runLive() {
        if (liveRunning) return;
        if (!Util.isNetworkAvailable(this)) {
            if (tvLiveStatus != null) tvLiveStatus.setText("无网络连接 · 保留上一帧快照，联网后点「刷一帧」");
            return;
        }
        liveRunning = true;
        if (tvLiveStatus != null) tvLiveStatus.setText("正在拉实时快照…");
        new Thread(new Runnable() {
            @Override
            public void run() {
                final List<Stock> snap = StockApi.fetchPulse();
                final LiveSignal.Result r = LiveSignal.tick(snap);
                ui.post(new Runnable() {
                    @Override
                    public void run() {
                        if (isFinishing()) return;
                        liveRunning = false;
                        liveResult = r;
                        renderLive(r);
                    }
                });
            }
        }).start();
    }

    private void renderLive(LiveSignal.Result r) {
        if (tvLiveStatus != null) {
            String src = StockApi.lastPulseSource.isEmpty() ? "-" : StockApi.lastPulseSource;
            tvLiveStatus.setText(r.brief() + " · 源 " + src
                    + (Util.isTradingTime() ? "" : "\n非交易时段：暂停自动轮询，可点「刷一帧」看最新快照"));
        }
        if (liveBox == null) return;
        liveBox.removeAllViews();
        if (r.picks.isEmpty()) {
            TextView e = Ui.tv(this, "当前窗口内没有命中的短线买点。\n\n"
                    + "10 秒一帧持续扫描活跃榜；只有命中「抢板 / 加速拉升 / 资金抢筹 / 放量突破」"
                    + "四类量化条件才出现，每只票只活 3 分钟，过期或已封板立即消失，不会留旧票充数。",
                    12f, Ui.DIM, false);
            e.setLineSpacing(d(5), 1f);
            e.setPadding(0, d(14), 0, d(10));
            liveBox.addView(e);
            return;
        }
        long now = System.currentTimeMillis();
        for (LiveSignal.Pick pk : r.picks) liveBox.addView(liveCard(pk, now));
    }

    /** 本地时钟：每秒刷倒计时并按 TTL 把过期卡片直接移除（不等下一帧网络） */
    private void renderLiveClock() {
        if (liveResult == null || liveBox == null) return;
        long now = System.currentTimeMillis();
        Map<String, LiveSignal.Pick> map = new HashMap<>();
        for (LiveSignal.Pick pk : liveResult.picks) map.put(pk.code, pk);
        for (int i = liveBox.getChildCount() - 1; i >= 0; i--) {
            View card = liveBox.getChildAt(i);
            Object ct = card.getTag();
            if (!(ct instanceof String) || !((String) ct).startsWith("live_card:")) continue;
            String code = ((String) ct).substring("live_card:".length());
            LiveSignal.Pick pk = map.get(code);
            if (pk == null || pk.leftMs(now) <= 0) {
                liveBox.removeViewAt(i);   // 错过买点就消失
                continue;
            }
            View v = card.findViewWithTag("live_left:" + code);
            if (v instanceof TextView) {
                ((TextView) v).setText("窗口剩余 " + pk.leftText(now) + " · 点看近30日K线 ›");
            }
        }
        if (liveBox.getChildCount() == 0 && liveResult != null && !liveResult.picks.isEmpty()) {
            TextView e = Ui.tv(this, "本轮买点窗口已全部过期，等待下一帧扫描…", 12f, Ui.DIM, false);
            e.setPadding(0, d(14), 0, d(10));
            liveBox.addView(e);
        }
    }

    private void startLive() {
        if (liveOn) return;
        liveOn = true;
        LiveSignal.clear();
        liveResult = null;
        if (tvLiveSwitch != null) {
            tvLiveSwitch.setText("实时 开");
            tvLiveSwitch.setTextColor(Ui.ACCENT);
            tvLiveSwitch.setBackground(Ui.round(0xFF17243B, 12f, this));
        }
        ui.removeCallbacks(liveTask);
        ui.removeCallbacks(liveClock);
        ui.postDelayed(liveTask, 500L);
        ui.postDelayed(liveClock, 1000L);
        runLive();   // 进页立刻来一帧，收盘后也能看最近一次真实快照
    }

    private void stopLive() {
        liveOn = false;
        ui.removeCallbacks(liveTask);
        ui.removeCallbacks(liveClock);
        if (tvLiveSwitch != null) {
            tvLiveSwitch.setText("实时 关");
            tvLiveSwitch.setTextColor(Ui.SUB);
            tvLiveSwitch.setBackground(Ui.round(Ui.CARD, 12f, this));
        }
    }

    private void toggleLive() {
        if (liveOn) stopLive();
        else startLive();
    }

    private View buildReviewPage() {
        LinearLayout pageBox = new LinearLayout(this);
        pageBox.setOrientation(LinearLayout.VERTICAL);
        pageBox.setPadding(d(16), 0, d(16), d(10));

        ScrollView sc = new ScrollView(this);
        sc.setVerticalScrollBarEnabled(false);
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);

        // ---- 盘后：明日高看一眼的 4 个板块 ----
        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        TextView ft = Ui.tv(this, "盘后 · 明日高看一眼", 13f, Ui.TEXT, true);
        head.addView(ft, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView gen = Ui.chip(this, "生成/刷新", Ui.ACCENT, 0xFF17243B, 10f);
        gen.setPadding(d(10), d(5), d(10), d(5));
        gen.setOnClickListener(v -> renderFocus(true));
        head.addView(gen);
        content.addView(head);

        tvFocusMeta = Ui.tv(this,
                "综合各板块 ETF、消息面、成分股与量化检验，按日缓存；收盘后（15:05 之后）首次打开自动生成。",
                10.5f, Ui.DIM, false);
        tvFocusMeta.setLineSpacing(d(4), 1f);
        tvFocusMeta.setPadding(0, d(6), 0, d(8));
        content.addView(tvFocusMeta);

        focusBox = new LinearLayout(this);
        focusBox.setOrientation(LinearLayout.VERTICAL);
        content.addView(focusBox);

        View sep = Ui.line(this, Ui.LINE);
        sep.setPadding(0, d(6), 0, d(6));
        content.addView(sep);

        // ---- 原有：它自己选的票，到期涨没涨 ----
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        TextView tip = Ui.tv(this, "它自己选的票，到期涨没涨", 11f, Ui.DIM, false);
        bar.addView(tip, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView reload = Ui.chip(this, "重新复盘", Ui.ACCENT, 0xFF17243B, 10f);
        reload.setPadding(d(10), d(5), d(10), d(5));
        reload.setOnClickListener(v -> renderReview(true));
        bar.addView(reload);
        content.addView(bar);

        tvReview = Ui.tv(this, "当天首次打开会按日 K 核对一次，之后直接显示结果；想重算点「重新复盘」。",
                12f, 0xFFC3CBD9, false);
        tvReview.setLineSpacing(d(6), 1f);
        tvReview.setTextIsSelectable(true);
        tvReview.setPadding(0, d(12), 0, d(12));
        content.addView(tvReview);

        sc.addView(content);
        pageBox.addView(sc, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        return pageBox;
    }

    private View focusCard(int idx, FocusLab.Pick p) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(Ui.round(Ui.CARD, 12f, this));
        card.setPadding(d(12), d(10), d(12), d(10));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = d(8);
        card.setLayoutParams(lp);

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        TextView rank = Ui.tv(this, String.valueOf(idx + 1), 16f, Ui.ACCENT, true);
        rank.setPadding(0, 0, d(9), 0);
        row.addView(rank);
        TextView name = Ui.tv(this, p.parent, 15f, Ui.TEXT, true);
        row.addView(name, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView level = Ui.chip(this, p.level,
                p.score >= 30 ? Ui.GOOD : Ui.DIM,
                p.score >= 30 ? 0xFF14301F : Ui.CARD, 6f);
        level.setPadding(d(7), d(3), d(7), d(3));
        row.addView(level);
        TextView score = Ui.tv(this, p.score + " 分", 13f,
                p.score >= 30 ? Ui.ACCENT : Ui.SUB, true);
        score.setPadding(d(9), 0, 0, 0);
        row.addView(score);
        card.addView(row);

        addFocusLine(card, p.etfLine, 11f, Ui.MUTED, 7);
        addFocusLine(card, p.basis, 10.5f, Ui.BODY, 4);
        addFocusLine(card, p.stocks, 10.5f, Ui.SUB, 4);
        addFocusLine(card, p.risk, 10f, p.risk.contains("追高") || p.risk.contains("偏空")
                ? Ui.WARN : Ui.DIM, 4);
        return card;
    }

    private void addFocusLine(LinearLayout card, String text, float sp, int color, int topPad) {
        TextView t = Ui.tv(this, text, sp, color, false);
        t.setLineSpacing(d(3), 1f);
        t.setPadding(0, d(topPad), 0, 0);
        card.addView(t);
    }

    private void styleStrategies() {
        for (int i = 0; i < strategyChips.size(); i++) {
            boolean on = i == strategyIdx;
            strategyChips.get(i).setTextColor(on ? Ui.ACCENT : Ui.SUB);
            strategyChips.get(i).setBackground(Ui.round(on ? 0xFF17243B : Ui.CARD, 12f, this));
        }
    }

    private void styleCycles() {
        for (int i = 0; i < cycleChips.size(); i++) {
            boolean on = i == cycleIdx;
            cycleChips.get(i).setTextColor(on ? 0xFF7DE2A8 : Ui.SUB);
            cycleChips.get(i).setBackground(Ui.round(on ? 0xFF14301F : Ui.CARD, 10f, this));
        }
    }

    private void styleRules() {
        for (int i = 0; i < ruleChips.size(); i++) {
            boolean on = i == ruleIdx;
            ruleChips.get(i).setTextColor(on ? Ui.ACCENT : Ui.SUB);
            ruleChips.get(i).setBackground(Ui.round(on ? 0xFF17243B : Ui.CARD, 12f, this));
        }
    }

    private void styleSorts() {
        for (int i = 0; i < sortChips.size(); i++) {
            boolean on = i == sortIdx;
            sortChips.get(i).setTextColor(on ? Ui.ACCENT : Ui.SUB);
            sortChips.get(i).setBackground(Ui.round(on ? 0xFF17243B : Ui.CARD, 10f, this));
        }
        for (int i = 0; i < keyChips.size(); i++) {
            boolean on = i == sortKey;
            keyChips.get(i).setTextColor(on ? 0xFF7DE2A8 : Ui.SUB);
            keyChips.get(i).setBackground(Ui.round(on ? 0xFF14301F : Ui.CARD, 10f, this));
        }
    }

    private void styleSizes() {
        int[] sizes = {20, 40, 60};
        for (int i = 0; i < sizeChips.size(); i++) {
            boolean on = sizes[i] == sampleSize;
            sizeChips.get(i).setTextColor(on ? Ui.ACCENT : Ui.SUB);
            sizeChips.get(i).setBackground(Ui.round(on ? 0xFF17243B : Ui.CARD, 12f, this));
        }
    }

    // --------------------------------------------------- 细分赛道 / 消息面 / 因子检验

    /** 第一级：总体板块（12 个）+ 全部板块 */
    private void buildParentChips() {
        if (parentBoxRef == null) return;
        parentBoxRef.removeAllViews();
        parentChips.clear();
        final List<String> names = new ArrayList<>();
        names.add("全部板块");
        names.addAll(Sector.parents());
        for (final String name : names) {
            boolean on = name.equals("全部板块") ? parentFilter.isEmpty() : name.equals(parentFilter);
            TextView c = Ui.chip(this, name, on ? Ui.ACCENT : Ui.SUB,
                    on ? 0xFF17243B : Ui.CARD, 10f);
            c.setPadding(d(9), d(5), d(9), d(5));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.rightMargin = d(6);
            c.setLayoutParams(lp);
            c.setOnClickListener(v -> {
                parentFilter = name.equals("全部板块") ? "" : name;
                trackFilter = "";
                buildParentChips();
                buildTrackChips();
                applyStrategy();
            });
            parentChips.add(c);
            parentBoxRef.addView(c);
        }
    }

    /** 第二级：当前板块下的细分赛道；未选板块时只给「全部赛道」并提示先选板块 */
    private void buildTrackChips() {
        if (trackBoxRef == null) return;
        trackBoxRef.removeAllViews();
        trackChips.clear();
        trackNames.clear();
        trackNames.add("全部赛道");
        if (parentFilter.isEmpty()) {
            TextView hint = Ui.tv(this, "点上方总体板块，才展开该板块细分赛道", 10f, Ui.DIM, false);
            hint.setPadding(d(4), d(5), 0, 0);
            trackBoxRef.addView(hint);
        } else {
            for (Sector.Track t : Sector.tracks()) {
                if (parentFilter.equals(t.parent)) trackNames.add(t.name);
            }
        }
        boolean exists = trackFilter.isEmpty() || trackNames.contains(trackFilter);
        if (!exists) trackFilter = "";
        for (final String name : trackNames) {
            boolean on = name.equals("全部赛道") ? trackFilter.isEmpty() : name.equals(trackFilter);
            TextView c = Ui.chip(this, name, on ? 0xFF7DE2A8 : Ui.SUB,
                    on ? 0xFF14301F : Ui.CARD, 10f);
            c.setPadding(d(9), d(5), d(9), d(5));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.rightMargin = d(6);
            c.setLayoutParams(lp);
            c.setOnClickListener(v -> {
                trackFilter = name.equals("全部赛道") ? "" : name;
                styleTracks();
                applyStrategy();
            });
            trackChips.add(c);
            trackBoxRef.addView(c);
        }
    }

    private void styleTracks() {
        for (int i = 0; i < trackChips.size(); i++) {
            String name = i < trackNames.size() ? trackNames.get(i) : "";
            boolean on = name.equals("全部赛道") ? trackFilter.isEmpty() : name.equals(trackFilter);
            trackChips.get(i).setTextColor(on ? 0xFF7DE2A8 : Ui.SUB);
            trackChips.get(i).setBackground(Ui.round(on ? 0xFF14301F : Ui.CARD, 10f, this));
        }
    }

    /** 持续波段榜：板块级持续行情 + 一键切到该赛道的「波段鱼身」策略 */
    private void showWaveDialog() {
        final AlertDialog[] holder = new AlertDialog[1];
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(d(20), d(16), d(20), d(4));

        box.addView(Ui.tv(this, "持续波段 · 吃鱼身", 17f, Ui.TEXT, true));
        TextView intro = Ui.tv(this, WaveLab.intro(), 11f, Ui.DIM, false);
        intro.setLineSpacing(d(3), 1f);
        intro.setPadding(0, d(8), 0, d(10));
        box.addView(intro);

        LinearLayout listBox = new LinearLayout(this);
        listBox.setOrientation(LinearLayout.VERTICAL);
        TextView allBtn = Ui.chip(this, "看全市场鱼身（切到「波段鱼身」策略）", Ui.ACCENT, 0xFF17243B, 11f);
        allBtn.setPadding(d(10), d(7), d(10), d(7));
        allBtn.setOnClickListener(v -> {
            parentFilter = "";
            trackFilter = "";
            strategyIdx = 9;
            buildParentChips();
            buildTrackChips();
            styleStrategies();
            switchPage(PAGE_LIST);
            applyStrategy();
            if (holder[0] != null) holder[0].dismiss();
        });
        listBox.addView(allBtn);

        if (bands.isEmpty()) {
            TextView t = Ui.tv(this, "还没有真实日K 补齐结果，点「刷新」拉取行情后会自动补。",
                    11.5f, Ui.DIM, false);
            t.setPadding(0, d(10), 0, 0);
            listBox.addView(t);
        }
        int n = 0;
        for (final WaveLab.Band b : bands) {
            if (n++ >= 20 || (b.bodies == 0 && !b.sustained)) continue;
            TextView t = Ui.tv(this, (b.sustained ? "● " : "· ") + b.track + "（" + b.parent + "）\n"
                            + "   " + b.line() + (b.leaders.isEmpty() ? "" : "\n   代表：" + b.leaders),
                    11.5f, b.sustained ? 0xFFE8B96A : 0xFFC3CBD9, false);
            t.setLineSpacing(d(2), 1f);
            t.setPadding(0, d(10), 0, d(10));
            t.setOnClickListener(v -> {
                parentFilter = b.parent;
                trackFilter = b.track;
                strategyIdx = 9;
                buildParentChips();
                buildTrackChips();
                styleStrategies();
                switchPage(PAGE_LIST);
                applyStrategy();
                if (holder[0] != null) holder[0].dismiss();
            });
            listBox.addView(t);
            listBox.addView(Ui.line(this, Ui.LINE));
        }
        ScrollView sc = new ScrollView(this);
        sc.addView(listBox);
        int hh = getResources().getDisplayMetrics().heightPixels * 55 / 100;
        box.addView(sc, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, hh));
        holder[0] = new AlertDialog.Builder(this)
                .setView(box).setNegativeButton("关闭", null).show();
    }

    /** v3.1 波段阶段分类：4 个分组 chips 切换，鱼头/鱼身/鱼尾/早鱼身分开列，点行看详情 */
    private void showPhaseDialog() {
        final AlertDialog[] holder = new AlertDialog[1];
        final List<WaveLab.Group> gs = WaveLab.phaseGroups(all);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(d(20), d(16), d(20), d(4));

        box.addView(Ui.tv(this, "波段阶段分类", 17f, Ui.TEXT, true));
        TextView tip = Ui.tv(this, "鱼头 / 鱼身 / 鱼尾分开列，另加更早的「早鱼身·启动」。"
                + "全部由同一批真实日K 序列算出，只列已判出阶段的个股（无明显波段不列入）；点任一行看个股详情。",
                11f, Ui.DIM, false);
        tip.setLineSpacing(d(3), 1f);
        tip.setPadding(0, d(8), 0, d(8));
        box.addView(tip);

        HorizontalScrollView hs = new HorizontalScrollView(this);
        hs.setHorizontalScrollBarEnabled(false);
        LinearLayout chips = new LinearLayout(this);
        chips.setOrientation(LinearLayout.HORIZONTAL);
        final List<TextView> cs = new ArrayList<>();
        final int[] cur = {0};
        final TextView intro = Ui.tv(this, "", 11f, Ui.DIM, false);
        intro.setLineSpacing(d(3), 1f);
        intro.setPadding(0, d(10), 0, d(8));
        final LinearLayout listBox = new LinearLayout(this);
        listBox.setOrientation(LinearLayout.VERTICAL);

        for (int i = 0; i < gs.size(); i++) {
            final int idx = i;
            TextView c = Ui.chip(this, gs.get(i).countLine(),
                    i == 0 ? Ui.ACCENT : Ui.SUB, i == 0 ? Ui.SELECT : Ui.CARD, 11f);
            c.setPadding(d(10), d(6), d(10), d(6));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.setMargins(0, 0, d(6), 0);
            c.setLayoutParams(lp);
            c.setOnClickListener(v -> {
                cur[0] = idx;
                renderPhaseGroup(gs, cur[0], cs, intro, listBox, holder);
            });
            cs.add(c);
            chips.addView(c);
        }
        hs.addView(chips);
        box.addView(hs);
        box.addView(intro);
        renderPhaseGroup(gs, 0, cs, intro, listBox, holder);

        ScrollView sc = new ScrollView(this);
        sc.addView(listBox);
        int hh = getResources().getDisplayMetrics().heightPixels * 55 / 100;
        box.addView(sc, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, hh));
        holder[0] = new AlertDialog.Builder(this)
                .setView(box).setNegativeButton("关闭", null).show();
    }

    private void renderPhaseGroup(List<WaveLab.Group> gs, int idx, List<TextView> cs,
                                  TextView intro, LinearLayout listBox, AlertDialog[] holder) {
        for (int i = 0; i < cs.size(); i++) {
            boolean on = i == idx;
            cs.get(i).setTextColor(on ? Ui.ACCENT : Ui.SUB);
            cs.get(i).setBackground(Ui.round(on ? Ui.SELECT : Ui.CARD, 11f, this));
        }
        WaveLab.Group g = gs.get(idx);
        intro.setText(g.intro + "\n共 " + g.items.size() + " 只（只含已补齐真实日K 的个股）");
        listBox.removeAllViews();
        if (g.items.isEmpty()) {
            TextView t = Ui.tv(this, "这一组当前没有个股。点「刷新」拉行情并等日K 补齐后再看。",
                    11.5f, Ui.DIM, false);
            t.setPadding(0, d(8), 0, 0);
            listBox.addView(t);
            return;
        }
        int n = 0;
        for (final Stock s : g.items) {
            if (n++ >= 60) break;
            TextView t = Ui.tv(this, WaveLab.phaseItemLine(s), 11.5f,
                    g.stage == WavePhase.ST_EARLY ? 0xFFE8B96A
                            : (g.stage == WavePhase.ST_TAIL ? Ui.WARN : 0xFFC3CBD9), false);
            t.setLineSpacing(d(2), 1f);
            t.setPadding(0, d(9), 0, d(9));
            t.setOnClickListener(v -> {
                if (holder[0] != null) holder[0].dismiss();
                showDetail(s);
            });
            listBox.addView(t);
            listBox.addView(Ui.line(this, Ui.LINE));
        }
        TextView more = Ui.tv(this, "显示前 " + Math.min(60, g.items.size()) + " / " + g.items.size()
                + " 只 · 点任一行看买入依据与早期信号", 10.5f, Ui.DIM, false);
        more.setPadding(0, d(8), 0, d(4));
        listBox.addView(more);
    }

    private void updateNewsLine() {
        if (tvNews == null) return;
        String base = signal.brief();
        if (report.factors.isEmpty()) base += " · 因子未检验";
        else base += " · 因子 " + report.passedCount() + "/" + report.factors.size() + " 通过";
        if (verifying) base = "正在用真实日 K 检验因子…";
        if (pulseOn && pulseResult != null) base = pulseResult.brief() + " · " + base;
        tvNews.setText(base);
    }

    private void showSignalDetail() {
        StringBuilder sb = new StringBuilder();
        sb.append(NewsSignal.detail(signal));
        sb.append("\n【因子量化检验】\n").append(report.text());
        if (pulseOn && pulseResult != null) {
            sb.append("\n【准实时捕捉】\n").append(pulseResult.brief())
                    .append(" · 源 ").append(StockApi.lastPulseSource.isEmpty() ? "-" : StockApi.lastPulseSource)
                    .append("\n10 秒轮询轻量活跃榜并与上次快照差分，识别新晋拉升/加速/资金加速/跳水；"
                            + "跳水的票直接剔除，其余异动给候选加分并写进买入依据。\n");
            int n = 0;
            for (Pulse.Event e : pulseResult.events) {
                if (n++ >= 12) break;
                sb.append("· ").append(e.name).append(" ").append(e.code)
                        .append(" ").append(e.kind).append("：").append(e.text).append("\n");
            }
        }
        sb.append("\n\n说明：新闻只提供方向，赛道/主题能否进入选股打分，"
                + "由真实日 K 的胜率与平均收益决定；未通过检验的一律不加分。");
        TextView body = Ui.tv(this, sb.toString(), 12f, 0xFFC3CBD9, false);
        body.setLineSpacing(d(5), 1f);
        body.setTextIsSelectable(true);
        body.setPadding(d(20), d(12), d(20), d(8));
        ScrollView sc = new ScrollView(this);
        sc.addView(body);
        new AlertDialog.Builder(this)
                .setTitle("消息面与量化因子")
                .setView(sc)
                .setPositiveButton("知道了", null)
                .show();
    }

    /** 用真实日 K 检验赛道/事件/玄学因子，只有检验通过的才允许影响选股 */
    private void startVerify() {
        if (verifying || all.isEmpty()) {
            if (all.isEmpty()) Toast.makeText(this, "先刷新行情再检验因子", Toast.LENGTH_SHORT).show();
            return;
        }
        verifying = true;
        updateNewsLine();
        final List<Stock> pool = new ArrayList<>(all);
        final NewsSignal.Signal sig = signal;
        new Thread(new Runnable() {
            @Override
            public void run() {
                final FactorLab.Report r = FactorLab.verify(getApplicationContext(), pool, sig,
                        new FactorLab.Progress() {
                            @Override
                            public void onProgress(int done, int total) {
                                ui.post(() -> tvNews.setText("正在检验因子 " + done + "/" + total + " 只日 K…"));
                            }
                        });
                ui.post(new Runnable() {
                    @Override
                    public void run() {
                        if (isFinishing()) return;
                        verifying = false;
                        report = r;
                        buildTrackChips();
                        updateNewsLine();
                        applyStrategy();
                        Toast.makeText(StockActivity.this,
                                "检验完成：" + r.passedCount() + "/" + r.factors.size()
                                        + " 个因子通过，未通过的不参与打分", Toast.LENGTH_SHORT).show();
                    }
                });
            }
        }).start();
    }

    private void togglePulse() {
        pulseOn = !pulseOn;
        tvPulse.setText(pulseOn ? "捕捉 开" : "捕捉 关");
        tvPulse.setTextColor(pulseOn ? Ui.ACCENT : Ui.SUB);
        tvPulse.setBackground(Ui.round(pulseOn ? 0xFF17243B : Ui.CARD, 12f, this));
        ui.removeCallbacks(pulseTask);
        if (pulseOn) {
            Pulse.clear();
            pulseMap.clear();
            pulseResult = null;
            ui.postDelayed(pulseTask, 1200L);
            Toast.makeText(this, "已开启准实时捕捉：10 秒一次增量快照（公开行情约 3~6 秒刷新，非交易所毫秒级）",
                    Toast.LENGTH_LONG).show();
        } else {
            pulseMap.clear();
            applyStrategy();
        }
    }

    /** 一次轻量增量捕捉：只拉活跃榜，与上次快照差分，命中结果落到 A 股具体个股 */
    private void runPulse() {
        if (pulsing) return;
        pulsing = true;
        new Thread(new Runnable() {
            @Override
            public void run() {
                final List<Stock> snap = StockApi.fetchPulse();
                final Pulse.Result r = Pulse.diff(snap);
                ui.post(new Runnable() {
                    @Override
                    public void run() {
                        if (isFinishing()) return;
                        pulsing = false;
                        if (!pulseOn) return;
                        pulseResult = r;
                        pulseMap.clear();
                        pulseMap.putAll(r.map);
                        applyStrategy();
                    }
                });
            }
        }).start();
    }

    private void switchPage(int p) {
        page = p;
        pageList.setVisibility(p == PAGE_LIST ? View.VISIBLE : View.GONE);
        pageLive.setVisibility(p == PAGE_LIVE ? View.VISIBLE : View.GONE);
        pageReview.setVisibility(p == PAGE_REVIEW ? View.VISIBLE : View.GONE);
        navSel.setTextColor(p == PAGE_LIST ? Ui.ACCENT : Ui.SUB);
        navLive.setTextColor(p == PAGE_LIVE ? Ui.ACCENT : Ui.SUB);
        navRev.setTextColor(p == PAGE_REVIEW ? Ui.ACCENT : Ui.SUB);
        navSel.setTypeface(null, p == PAGE_LIST ? Typeface.BOLD : Typeface.NORMAL);
        navLive.setTypeface(null, p == PAGE_LIVE ? Typeface.BOLD : Typeface.NORMAL);
        navRev.setTypeface(null, p == PAGE_REVIEW ? Typeface.BOLD : Typeface.NORMAL);
        // 回测/复盘页不需要行情刷新与胜率提示，隐藏后页面更干净
        boolean onList = p == PAGE_LIST;
        if (tvAuto != null) tvAuto.setVisibility(onList ? View.VISIBLE : View.GONE);
        if (tvRefresh != null) tvRefresh.setVisibility(onList ? View.VISIBLE : View.GONE);
        if (tvWin != null) tvWin.setVisibility(onList ? View.VISIBLE : View.GONE);
        if (tvWave != null) tvWave.setVisibility(onList ? View.VISIBLE : View.GONE);
        if (tvPhase != null) tvPhase.setVisibility(onList ? View.VISIBLE : View.GONE);
        if (newsRow != null) newsRow.setVisibility(onList ? View.VISIBLE : View.GONE);
        if (p == PAGE_LIVE) startLive();
        else stopLive();
        if (p == PAGE_REVIEW) {
            renderReview();
            renderFocus(false);
        }
    }

    // ------------------------------------------------------------- 数据

    private void startLoad(boolean silent) {
        if (loading) return;
        if (!Util.isNetworkAvailable(this)) {
            if (all.isEmpty()) {
                tvStatus.setText("无网络连接 · 暂无行情数据，联网后点「刷新」");
            } else {
                tvStatus.setText("无网络连接 · 保留 " + fmtTime(lastUpdate) + " 拉取的上次数据");
            }
            if (!silent) Toast.makeText(this, "没有网络连接", Toast.LENGTH_SHORT).show();
            return;
        }
        loading = true;
        tvRefresh.setText("拉取中");
        tvStatus.setText("正在拉取全市场行情…");
        final boolean quiet = silent;
        new Thread(new Runnable() {
            @Override
            public void run() {
                final List<Stock> data = StockApi.fetchAll(new StockApi.Progress() {
                    @Override
                    public void onProgress(int done, int pageTotal) {
                        ui.post(() -> tvStatus.setText("正在拉取行情 " + done + "/" + pageTotal + " 页…"));
                    }
                });
                ui.post(new Runnable() {
                    @Override
                    public void run() {
                        if (isFinishing()) return;
                        loading = false;
                        tvRefresh.setText("刷新");
                        int failedPages = StockApi.lastFailedPages;
                        if (data.isEmpty() || failedPages > 0) {
                            // 不完整行情会漏掉部分股票、让命中结果偏差，宁可保留上一份完整数据也不展示半份
                            String why = data.isEmpty()
                                    ? "行情拉取失败"
                                    : "行情不完整（" + failedPages + " 页未取到）";
                            String keep = all.isEmpty() ? " · 暂无可用行情"
                                    : " · 保留 " + fmtTime(lastUpdate) + " 的完整数据";
                            tvStatus.setText(why + " · 未更新候选" + keep
                                    + (StockApi.lastNote.isEmpty() ? "" : "（" + StockApi.lastNote + "）"));
                            if (!quiet) Toast.makeText(StockActivity.this,
                                    why + "，本次不展示不完整结果", Toast.LENGTH_SHORT).show();
                            return;
                        }
                        all.clear();
                        all.addAll(data);
                        lastUpdate = System.currentTimeMillis();
                        signal = NewsSignal.build(getApplicationContext(), 3);
                        if (signal.count < 5) signal = NewsSignal.build(getApplicationContext(), 7);
                        report = FactorLab.load(getApplicationContext());
                        buildParentChips();
                        buildTrackChips();
                        updateNewsLine();
                        // 波段/长线/尾盘指标两种行情源都需要真实日K；5 分钟缓存，重复刷新不重复联网
                        enrichMarketAsync();
                        // 每天首次进入自动检验一次，保证"量化那个"真的参与打分
                        String day = new SimpleDateFormat("yyyyMMdd", Locale.CHINA).format(new Date());
                        if (!day.equals(report.day)) startVerify();
                    }
                });
            }
        }).start();
    }

    private boolean enriching = false;

    /** 后台补真实资金流与周/月K 指标，5 分钟内复用缓存，不阻塞界面 */
    private void enrichMarketAsync() {
        if (enriching) return;
        enriching = true;
        tvStatus.setText("正在补真实资金流与日 K 字段…");
        new Thread(new Runnable() {
            @Override
            public void run() {
                // 备用基础源才需要补资金流；日K 名单按成交额 + 赛道配额取 300 只
                MarketLab.enrich(new ArrayList<>(all), StockApi.lastMode == 1 ? 260 : 0, 300,
                        new MarketLab.Progress() {
                    @Override
                    public void onProgress(int done, int total) {
                        ui.post(() -> tvStatus.setText("补齐行情字段 " + done + "/" + total + "…"));
                    }
                });
                ui.post(new Runnable() {
                    @Override
                    public void run() {
                        if (isFinishing()) return;
                        enriching = false;
                        applyStrategy();
                    }
                });
            }
        }).start();
    }

    /** 出候选前本地汇总一次板块持续波段与四组阶段分类；纯本地计算，不联网 */
    private void refreshWave() {
        bands.clear();
        bands.addAll(WaveLab.scan(all));
        if (tvWave != null) tvWave.setText(WaveLab.hint(bands));
        if (tvPhase != null) tvPhase.setText(WaveLab.phaseHint(WaveLab.phaseGroups(all)));
        Map<String, String> hints = WaveLab.trackHints(bands);
        for (Stock s : all) {
            String h = hints.get(Sector.sectorOf(s));
            s.waveLine = h == null ? "" : h;
        }
    }

    private void applyStrategy() {
        refreshWave();
        List<Stock> pool = all;
        if (!parentFilter.isEmpty()) {
            pool = new ArrayList<>();
            for (Stock s : all) {
                if (parentFilter.equals(Sector.parentOf(Sector.sectorOf(s)))) pool.add(s);
            }
        }
        shown.clear();
        shown.addAll(StockStrategy.run(pool, strategyIdx, signal, report, trackFilter,
                pulseOn ? pulseMap : null));

        if (sortIdx > 0) {
            // 正序 / 倒序：按现价或今日涨幅，只做本地重排，不重复联网
            Collections.sort(shown, new Comparator<Stock>() {
                @Override
                public int compare(Stock a, Stock b) {
                    double x = sortKey == 0 ? a.price : a.chgPct;
                    double y = sortKey == 0 ? b.price : b.chgPct;
                    int c = Double.compare(x, y);
                    return sortIdx == 1 ? c : -c;
                }
            });
        } else {
            // 默认：评分降序，再叠加周期偏好微调
            if (cycleIdx == 0) {
                Collections.sort(shown, new Comparator<Stock>() {
                    @Override
                    public int compare(Stock a, Stock b) {
                        return Double.compare(keyB(b), keyB(a));
                    }
                });
            } else if (cycleIdx == 2) {
                Collections.sort(shown, new Comparator<Stock>() {
                    @Override
                    public int compare(Stock a, Stock b) {
                        return Double.compare(keyC(b), keyC(a));
                    }
                });
            }
        }

        if (adapter != null) adapter.notifyDataSetChanged();
        if (tvEmpty != null) tvEmpty.setVisibility(shown.isEmpty() ? View.VISIBLE : View.GONE);
        if (tvStatus != null) {
            String tm = lastUpdate > 0 ? " · 拉取 " + fmtTime(lastUpdate) : "";
            String src = StockApi.lastSource.isEmpty() ? "" : "源 " + StockApi.lastSource
                    + (StockApi.lastMode == 1 ? "(基础)" : "") + " · ";
            String tk = trackFilter.isEmpty()
                    ? (parentFilter.isEmpty() ? "" : "板块 " + parentFilter + " · ")
                    : "赛道 " + trackFilter + " · ";
            String st = sortIdx == 0 ? "默认排序"
                    : (sortIdx == 1 ? "正序·" : "倒序·") + (sortKey == 0 ? "现价" : "今日涨幅");
            String ex = (MarketLab.lastFundOk + MarketLab.lastKOk) > 0
                    ? " · 补资金" + MarketLab.lastFundOk + "/K" + MarketLab.lastKOk : "";
            tvStatus.setText(src + "扫描 " + pool.size() + " 只 · 命中 " + shown.size() + " 只 · "
                    + tk + StockStrategy.NAMES[strategyIdx] + " · " + st
                    + " · " + TrackStore.CYCLE_NAMES[cycleIdx] + tm + ex);
        }
        updateNewsLine();
        if (!all.isEmpty()) {
            TrackStore.record(this, shown, strategyIdx, cycleIdx);
            ensureWinRate();
            enrichRisk();
        }
    }

    private static String fmtTime(long ms) {
        return ms > 0 ? new SimpleDateFormat("HH:mm:ss", Locale.CHINA).format(new Date(ms)) : "--:--:--";
    }

    private static double keyB(Stock s) {
        return s.score + Math.min(s.volRatio, 4) * 3;
    }

    private static double keyC(Stock s) {
        return s.score + (s.chg60 < 0 ? 6 : 0) - Math.max(0, s.chgYtd) * 0.05;
    }

    /** 给列表前 12 只补减持标记；按「代码+日期」缓存，只缓存成功查询的，失败或隔天会重试 */
    private void enrichRisk() {
        final String day = new SimpleDateFormat("yyyy-MM-dd", Locale.CHINA).format(new Date());
        final List<Stock> todo = new ArrayList<>();
        for (Stock s : shown) {
            if (todo.size() >= 12) break;
            if (!enriched.contains(s.code + "|" + day)) todo.add(s);
        }
        if (todo.isEmpty()) return;
        new Thread(new Runnable() {
            @Override
            public void run() {
                final Set<String> ok = ReduceApi.enrich(todo, 12);
                ui.post(new Runnable() {
                    @Override
                    public void run() {
                        for (String code : ok) enriched.add(code + "|" + day);
                        if (!isFinishing() && adapter != null) adapter.notifyDataSetChanged();
                    }
                });
            }
        }).start();
    }

    private void ensureWinRate() {
        final int rule = Backtest.ruleForStrategy(strategyIdx);
        final String key = "r" + rule;
        final String today = new SimpleDateFormat("yyyyMMdd", Locale.CHINA).format(new Date());
        String cached = Prefs.win(this, key);
        if (cached.startsWith(today + "|")) {
            showWin(cached, rule);
            return;
        }
        if (all.isEmpty() || winLoading) return;
        winLoading = true;
        tvWin.setText("参照「" + Backtest.RULES[rule] + "」历史胜率统计中…（约几秒）");
        final List<Stock> pool = new ArrayList<>(all);
        new Thread(new Runnable() {
            @Override
            public void run() {
                final Backtest.Result r = Backtest.run(pool, rule, 25, 150, null);
                // 只缓存「赚钱口径」：净赚次数 / 样本 / 平均净收益(×1000 取整) / 区间
                final String v = today + "|" + r.execWin + "|" + r.execN
                        + "|" + Math.round(r.avgNet * 1000) + "|" + r.range;
                ui.post(new Runnable() {
                    @Override
                    public void run() {
                        if (isFinishing()) return;
                        winLoading = false;
                        Prefs.setWin(StockActivity.this, key, v);
                        showWin(v, rule);
                    }
                });
            }
        }).start();
    }

    private void showWin(String v, int rule) {
        String[] p = v.split("\\|");
        if (p.length < 4) {
            tvWin.setText("");
            return;
        }
        int w = pi(p[1]), n = pi(p[2]);
        double net = pi(p[3]) / 1000.0;
        String s = n > 0 ? String.format(Locale.US, "%.1f%%", w * 100.0 / n) : "-";
        tvWin.setText("参照「" + Backtest.RULES[rule] + "」历史净赚 " + s
                + "（" + n + "次）· 均净 " + String.format(Locale.US, "%+.2f", net)
                + "%　点开看回测 ›");
    }

    private static int pi(String s) {
        try {
            return Integer.parseInt(s.trim());
        } catch (Exception e) {
            return 0;
        }
    }

    // --------------------------------------------------- 盘后：明日高看一眼

    private boolean afterClose() {
        String hm = new SimpleDateFormat("HHmm", Locale.CHINA).format(new Date());
        try {
            return Integer.parseInt(hm) >= 1505;
        } catch (Exception e) {
            return false;
        }
    }

    /** 收盘后首次进入自动生成；盘中只提示，点「生成/刷新」才按盘中口径算一次 */
    private void renderFocus(boolean force) {
        if (focusing || focusBox == null) return;
        final String day = FocusLab.today();
        if (!force) {
            FocusLab.Result cached = FocusLab.load(getApplicationContext(), day);
            if (cached != null) {
                showFocus(cached);
                return;
            }
            if (!afterClose()) {
                tvFocusMeta.setText("收盘后（15:05 之后）首次打开复盘页，会自动汇总各板块 ETF、"
                        + "消息面、成分股与量化检验，给出 4 个板块。\n"
                        + "现在想提前看，点右上「生成/刷新」，会标注为盘中快照。");
                return;
            }
        }
        focusing = true;
        tvFocusMeta.setText("正在汇总各板块 ETF、新闻、成分股与量化检验…");
        focusBox.removeAllViews();
        new Thread(new Runnable() {
            @Override
            public void run() {
                List<Stock> snap;
                synchronized (all) {
                    snap = new ArrayList<>(all);
                }
                if (snap.isEmpty()) snap = StockApi.fetchAll(null);  // 一天最多一次全市场
                NewsSignal.Signal sig = NewsSignal.build(getApplicationContext(), 3);
                if (sig.count < 5) sig = NewsSignal.build(getApplicationContext(), 7);
                FactorLab.Report rep = FactorLab.load(getApplicationContext());
                final FocusLab.Result r = FocusLab.generate(getApplicationContext(), snap, sig, rep);
                if (!r.picks.isEmpty()) FocusLab.save(getApplicationContext(), r);  // 失败不覆盖缓存
                ui.post(new Runnable() {
                    @Override
                    public void run() {
                        if (isFinishing()) return;
                        focusing = false;
                        showFocus(r);
                    }
                });
            }
        }).start();
    }

    private void showFocus(FocusLab.Result r) {
        if (tvFocusMeta == null || focusBox == null) return;
        tvFocusMeta.setText(r.day + " " + r.time + " · " + r.mode + "\n" + r.meta);
        focusBox.removeAllViews();
        if (r.picks.isEmpty()) {
            TextView t = Ui.tv(this, "\n" + r.meta
                    + "\n\n本次没有生成板块榜单，也不会用上一份或假数据补位。",
                    11f, Ui.DIM, false);
            t.setLineSpacing(d(5), 1f);
            focusBox.addView(t);
            return;
        }
        for (int i = 0; i < r.picks.size(); i++) {
            focusBox.addView(focusCard(i, r.picks.get(i)));
        }
        TextView foot = Ui.tv(this,
                "只是观察名单，不是买入建议：ETF 与个股均为公开行情快照，"
                        + "历史强弱不代表次日收益，交易前请自行到券商客户端核对。",
                10f, Ui.DIM, false);
        foot.setLineSpacing(d(4), 1f);
        foot.setPadding(0, d(2), 0, d(6));
        focusBox.addView(foot);
    }

    // ------------------------------------------------------------- 复盘

    private void renderReview() {
        renderReview(false);
    }

    /** 复盘结果按自然日缓存：切页不再重复拉几百只日 K，只有「重新复盘」才强制重算 */
    private void renderReview(boolean force) {
        if (reviewing) return;
        final String day = new SimpleDateFormat("yyyyMMdd", Locale.CHINA).format(new Date());
        if (!force) {
            String cached = loadReviewCache(day);
            if (!cached.isEmpty()) {
                tvReview.setText(cached);
                return;
            }
        }
        final List<TrackStore.Rec> recs = TrackStore.load(this);
        if (recs.isEmpty()) {
            tvReview.setText("还没有记录。\n\n"
                    + "回到「筛选」页点一次刷新，它会自动把当前策略的前 8 只按日期记下来；"
                    + "之后每天打开一次，攒够几个交易日就能看到它自己的胜率了。");
            return;  // 空记录不写缓存，否则当天新增记录后仍显示空态
        }
        reviewing = true;
        tvReview.setText("正在用日 K 核对 " + recs.size() + " 笔记录的到期表现…");
        new Thread(new Runnable() {
            @Override
            public void run() {
                Set<String> codes = new HashSet<>();
                for (TrackStore.Rec r : recs) codes.add(r.secid());
                final List<String> secids = new ArrayList<>(codes);
                final int maxStocks = Math.min(secids.size(), 300);
                final Map<String, List<KBar>> bars = new HashMap<>();
                // 分批拉取，避免只核对前 40 只；用不复权日 K，与记录时的实时价同口径
                for (int from = 0; from < maxStocks; from += 50) {
                    final int start = from;
                    final int end = Math.min(maxStocks, from + 50);
                    ExecutorService es = Executors.newFixedThreadPool(5);
                    final CountDownLatch latch = new CountDownLatch(end - start);
                    for (int i = start; i < end; i++) {
                        final String secid = secids.get(i);
                        es.execute(new Runnable() {
                            @Override
                            public void run() {
                                try {
                                    List<KBar> b = StockApi.kline(secid, 250, 0);
                                    if (b != null && !b.isEmpty()) {
                                        synchronized (bars) {
                                            bars.put(secid, b);
                                        }
                                    }
                                } catch (Exception ignore) {
                                } finally {
                                    latch.countDown();
                                }
                            }
                        });
                    }
                    try {
                        latch.await(60, TimeUnit.SECONDS);
                    } catch (InterruptedException ignore) {
                    }
                    es.shutdownNow();
                }

                final List<TrackStore.Eval> evals = new ArrayList<>();
                for (TrackStore.Rec r : recs) {
                    evals.add(TrackStore.eval(r, bars.get(r.secid())));
                }
                final String text = buildReviewText(evals, codes.size(), maxStocks);
                saveReviewCache(day, text);
                ui.post(new Runnable() {
                    @Override
                    public void run() {
                        if (isFinishing()) return;
                        reviewing = false;
                        tvReview.setText(text);
                    }
                });
            }
        }).start();
    }

    private String loadReviewCache(String day) {
        try {
            File f = new File(getFilesDir(), REVIEW_CACHE);
            if (!f.exists()) return "";
            java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
            try (FileInputStream in = new FileInputStream(f)) {
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
            }
            String s = new String(bos.toByteArray(), Charset.forName("UTF-8"));
            int nl = s.indexOf('\n');
            if (nl <= 0) return "";
            return s.substring(0, nl).trim().equals(day) ? s.substring(nl + 1) : "";
        } catch (Exception ignore) {
            return "";
        }
    }

    private void saveReviewCache(String day, String text) {
        try {
            Util.atomicWrite(new File(getFilesDir(), REVIEW_CACHE),
                    (day + "\n" + text).getBytes(Charset.forName("UTF-8")));
        } catch (Exception ignore) {
        }
    }

    private String buildReviewText(List<TrackStore.Eval> evals, int uniqueStocks, int checkedStocks) {
        TrackStore.Stat all = TrackStore.stat(evals, null, null);
        StringBuilder sb = new StringBuilder();
        if (checkedStocks < uniqueStocks) {
            sb.append("（涉及 ").append(uniqueStocks).append(" 只股票，本次只核对前 ")
                    .append(checkedStocks).append(" 只）\n");
        }
        sb.append("共记录 ").append(all.total).append(" 笔 · 已到期 ").append(all.matured)
                .append(" 笔 · 判对 ").append(all.win).append(" 笔");
        if (all.matured > 0) {
            sb.append(" · 胜率 ").append(String.format(Locale.US, "%.0f%%", all.rate()));
        }
        sb.append("\n\n【按策略】\n");
        for (String s : StockStrategy.NAMES) {
            TrackStore.Stat st = TrackStore.stat(evals, s, null);
            if (st.total == 0) continue;
            sb.append(pad(s, 10)).append(st.win).append("/").append(st.matured)
                    .append("　").append(rateText(st)).append("\n");
        }
        sb.append("\n【按持有周期】\n");
        for (String c : TrackStore.CYCLE_NAMES) {
            TrackStore.Stat st = TrackStore.stat(evals, null, c);
            if (st.total == 0) continue;
            sb.append(pad(c, 10)).append(st.win).append("/").append(st.matured)
                    .append("　").append(rateText(st)).append("\n");
        }

        sb.append("\n【最近记录】\n");
        List<TrackStore.Eval> recent = new ArrayList<>(evals);
        Collections.sort(recent, new Comparator<TrackStore.Eval>() {
            @Override
            public int compare(TrackStore.Eval a, TrackStore.Eval b) {
                return Long.compare(b.rec.ts, a.rec.ts);
            }
        });
        int n = 0;
        for (TrackStore.Eval e : recent) {
            if (n++ >= 15) break;
            sb.append(e.rec.date.substring(5)).append("  ")
                    .append(pad(e.rec.name, 6))
                    .append(e.rec.strategy).append(" · ").append(e.rec.cycle).append("\n");
            sb.append("     记录 ").append(fmt(e.rec.price)).append(" → 现 ").append(fmt(e.now))
                    .append("（").append(pct(e.nowRet)).append("）");
            if (e.matured) {
                sb.append("　到期 ").append(pct(e.ret))
                        .append(e.ret > 0 ? " ✔对" : " ✘错");
            } else {
                sb.append("　未到期");
            }
            sb.append("\n");
        }

        sb.append("\n【怎么提高胜率】\n").append(TrackStore.adviceLine(evals)).append("\n");
        sb.append("\n买卖点不是全市场统一百分比：按每只票的真实日K 波动（ATR14 / 近20日高低 / MA20）"
                + "逐只算回踩买点、结构止损与盈亏比目标，周期只给止损上限与目标量级；"
                + "点开个股能看到具体价位与计算依据。");
        return sb.toString();
    }

    private static String rateText(TrackStore.Stat st) {
        if (st.matured == 0) return "待观察";
        return String.format(Locale.US, "%.0f%%", st.rate());
    }

    private static String pad(String s, int len) {
        StringBuilder sb = new StringBuilder(s);
        while (sb.length() < len) sb.append("　");
        return sb.toString();
    }

    private static String fmt(double v) {
        return String.format(Locale.US, "%.2f", v);
    }

    private static String pct(double v) {
        if (Double.isNaN(v)) return "-";
        return String.format(Locale.US, "%+.2f%%", v * 100);
    }

    private void startBacktest() {
        if (backtesting) return;
        if (all.isEmpty()) {
            Toast.makeText(this, "先刷新行情再回测", Toast.LENGTH_SHORT).show();
            return;
        }
        backtesting = true;
        tvResult.setText("正在自检：抽取 " + sampleSize + " 只股票，一次拉日 K 并评估全部规则…");
        final int size = sampleSize;
        new Thread(new Runnable() {
            @Override
            public void run() {
                final Backtest.Result[] rs = Backtest.runAll(new ArrayList<>(all), size,
                        new Backtest.Progress() {
                            @Override
                            public void onProgress(int done, int total) {
                                ui.post(() -> tvResult.setText("正在回测 " + done + "/" + total + " 只股票…"));
                            }
                        });
                final SelfCheck.Report rep = SelfCheck.evaluate(rs);
                ui.post(new Runnable() {
                    @Override
                    public void run() {
                        if (isFinishing()) return;
                        backtesting = false;
                        applySelfCheck(rep, false);
                        tvResult.setText(rep.text + "\n\n—— 当前参照规则完整统计 ——\n\n"
                                + rs[rep.bestRule].text);
                        showSelfCheckDialog(rep, true);
                    }
                });
            }
        }).start();
    }

    /** 自动换方式：切到最优规则、开/关保守模式、重跑筛选；汇报只在有问题或手动回测时弹 */
    private void applySelfCheck(SelfCheck.Report rep, boolean quiet) {
        ruleIdx = rep.bestRule;
        styleRules();
        StockStrategy.setTighten(rep.tighten);
        applyStrategy();
        String day = new SimpleDateFormat("yyyyMMdd", Locale.CHINA).format(new Date());
        Prefs.setWin(this, "selfcheck", day + "|" + rep.bestRule + "|" + (rep.tighten ? 1 : 0)
                + "|" + String.format(Locale.US, "%.4f", rep.moneyRate));
        if (tvNews != null && !quiet) tvNews.setText(rep.brief + " · " + signal.brief());
    }

    private void showSelfCheckDialog(SelfCheck.Report rep, boolean force) {
        if (!force && rep.reached) return;
        ScrollView sc = new ScrollView(this);
        TextView t = Ui.tv(this, rep.text, 11.5f, Ui.BODY, false);
        t.setLineSpacing(d(4), 1f);
        t.setTextIsSelectable(true);
        t.setPadding(d(18), d(12), d(18), d(12));
        sc.addView(t);
        new AlertDialog.Builder(this)
                .setTitle(rep.reached ? "回测自检汇报（达标）" : "回测自检汇报 · 胜率未达标")
                .setView(sc)
                .setPositiveButton("知道了", null)
                .setNeutralButton("去筛选页", (d2, w) -> switchPage(PAGE_LIST))
                .show();
    }

    /** 每天首次进入自动自检一次：不达标才弹汇报，达标只静默记录 */
    private void autoSelfCheck() {
        if (all.isEmpty()) return;
        String day = new SimpleDateFormat("yyyyMMdd", Locale.CHINA).format(new Date());
        String cached = Prefs.win(this, "selfcheck");
        if (cached.startsWith(day + "|")) {
            String[] p = cached.split("\\|");
            if (p.length >= 3) {
                try {
                    ruleIdx = Integer.parseInt(p[1]);
                    StockStrategy.setTighten("1".equals(p[2]));
                    styleRules();
                    applyStrategy();
                } catch (Exception ignore) {
                }
            }
            return;
        }
        new Thread(new Runnable() {
            @Override
            public void run() {
                final Backtest.Result[] rs = Backtest.runAll(new ArrayList<>(all), 20, null);
                final SelfCheck.Report rep = SelfCheck.evaluate(rs);
                ui.post(new Runnable() {
                    @Override
                    public void run() {
                        if (isFinishing()) return;
                        applySelfCheck(rep, true);
                        if (!rep.reached) showSelfCheckDialog(rep, false);
                    }
                });
            }
        }).start();
    }

    // ------------------------------------------------------------- 列表

    private static class Holder {
        View root;
        TextView score, name, code, price, chg, tag, risk, money, basis;
    }

    private class Adapter extends BaseAdapter {

        @Override
        public int getCount() {
            return shown.size();
        }

        @Override
        public Object getItem(int position) {
            return shown.get(position);
        }

        @Override
        public long getItemId(int position) {
            return position;
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            Holder h;
            if (convertView == null) {
                h = build();
                convertView = h.root;
                convertView.setTag(h);
            } else {
                h = (Holder) convertView.getTag();
            }
            bind(h, shown.get(position));
            return convertView;
        }

        private Holder build() {
            Holder h = new Holder();
            LinearLayout outer = new LinearLayout(StockActivity.this);
            outer.setOrientation(LinearLayout.VERTICAL);
            outer.setPadding(d(16), 0, d(16), d(8));

            LinearLayout card = new LinearLayout(StockActivity.this);
            card.setOrientation(LinearLayout.VERTICAL);
            card.setBackground(Ui.round(Ui.CARD, 12f, StockActivity.this));
            card.setPadding(d(13), d(11), d(13), d(11));

            LinearLayout row1 = new LinearLayout(StockActivity.this);
            row1.setOrientation(LinearLayout.HORIZONTAL);
            row1.setGravity(Gravity.CENTER_VERTICAL);

            h.score = Ui.chip(StockActivity.this, "0", 0xFF0B0E14, 0xFF4C8DFF, 6f);
            h.score.setGravity(Gravity.CENTER);
            h.score.setMinWidth(d(30));
            h.score.setTypeface(null, Typeface.BOLD);
            LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            slp.rightMargin = d(9);
            row1.addView(h.score, slp);

            LinearLayout nameBox = new LinearLayout(StockActivity.this);
            nameBox.setOrientation(LinearLayout.VERTICAL);
            h.name = Ui.tv(StockActivity.this, "", 15f, Ui.TEXT, true);
            h.code = Ui.tv(StockActivity.this, "", 10f, Ui.DIM, false);
            h.code.setPadding(0, d(1), 0, 0);
            nameBox.addView(h.name);
            nameBox.addView(h.code);
            row1.addView(nameBox, new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            h.price = Ui.tv(StockActivity.this, "", 15f, Ui.TEXT, true);
            h.price.setGravity(Gravity.END);
            h.chg = Ui.tv(StockActivity.this, "", 12f, Ui.SUB, false);
            h.chg.setGravity(Gravity.END);
            LinearLayout priceBox = new LinearLayout(StockActivity.this);
            priceBox.setOrientation(LinearLayout.VERTICAL);
            priceBox.addView(h.price);
            priceBox.addView(h.chg);
            row1.addView(priceBox);
            card.addView(row1);

            LinearLayout row2 = new LinearLayout(StockActivity.this);
            row2.setOrientation(LinearLayout.HORIZONTAL);
            row2.setGravity(Gravity.CENTER_VERTICAL);
            row2.setPadding(0, d(9), 0, 0);

            h.tag = Ui.tv(StockActivity.this, "", 11.5f, Ui.SUB, false);
            row2.addView(h.tag);

            h.risk = Ui.tv(StockActivity.this, "", 10f, Ui.WARN, false);
            h.risk.setPadding(d(6), 0, 0, 0);
            row2.addView(h.risk);

            View spacer2 = new View(StockActivity.this);
            row2.addView(spacer2, new LinearLayout.LayoutParams(0, 1, 1f));

            h.money = Ui.tv(StockActivity.this, "", 10.5f, Ui.DIM, false);
            h.money.setGravity(Gravity.END);
            row2.addView(h.money);
            card.addView(row2);

            // 买入依据：卡片旁边一行小字，说明这只票为什么进候选
            h.basis = Ui.tv(StockActivity.this, "", 10f, 0xFF8FA6C8, false);
            h.basis.setSingleLine(true);
            h.basis.setEllipsize(android.text.TextUtils.TruncateAt.END);
            h.basis.setPadding(0, d(7), 0, 0);
            card.addView(h.basis);

            outer.addView(card);
            h.root = outer;
            return h;
        }

        private void bind(Holder h, final Stock s) {
            h.score.setText(String.valueOf(s.score));
            int scoreBg;
            if (s.score >= 72) scoreBg = 0xFF4C8DFF;
            else if (s.score >= 58) scoreBg = 0xFF2E7D5B;
            else scoreBg = 0xFF3A4150;
            h.score.setBackground(Ui.round(scoreBg, 6f, StockActivity.this));

            h.name.setText(s.name);
            h.code.setText(s.code + " · " + (s.industry == null ? "" : s.industry));
            h.price.setText(fmt(s.price));
            h.chg.setText(sign(s.chgPct) + "%");
            h.chg.setTextColor(s.chgPct > 0 ? Ui.UP
                    : (s.chgPct < 0 ? Ui.DOWN : Ui.SUB));
            h.price.setTextColor(s.chgPct > 0 ? 0xFFFF8A8A
                    : (s.chgPct < 0 ? 0xFF5FE0AC : Ui.TEXT));
            String waveTag = !s.kOk ? ""
                    : (s.wvStage == WavePhase.ST_EARLY ? " · 早鱼身"
                    : (s.wvStage == WavePhase.ST_HEAD ? " · 鱼头"
                    : (s.wvStage == WavePhase.ST_BODY ? " · 鱼身"
                    : (s.wvStage == WavePhase.ST_TAIL ? " · 鱼尾慎入" : ""))));
            h.tag.setText(s.tag() + (s.sector.isEmpty() ? "" : " · " + s.sector) + waveTag);
            h.tag.setTextColor(s.score >= 72 ? Ui.GOOD
                    : (s.score >= 58 ? Ui.MUTED : Ui.DIM));

            String risk = s.riskText();
            if (risk.isEmpty()) {
                h.risk.setVisibility(View.GONE);
            } else {
                h.risk.setVisibility(View.VISIBLE);
                h.risk.setText(risk);
            }

            String extra = strategyIdx == 0 ? "超大单 " + sign(s.superRatio) + "% · " : "";
            h.money.setText(s.full ? (extra + "主力 " + money(s.mainNet)) : "备用源·基础字段");
            h.basis.setText(s.basis.isEmpty() ? "依据：" + s.reasons : "依据：" + s.basis);
            h.root.setOnClickListener(v -> showDetail(s));
        }
    }

    private void showDetail(final Stock s) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(d(20), d(16), d(20), d(4));

        TextView title = Ui.tv(this, s.name + "  " + s.code, 18f, Ui.TEXT, true);
        box.addView(title);

        String risk = s.riskText();
        TextView sub = Ui.tv(this, (s.sector.isEmpty() ? (s.industry == null ? "" : s.industry) : s.sector)
                        + " · 评分 " + s.score + " · " + s.advice
                + (risk.isEmpty() ? "" : "\n⚠ " + risk + (s.reduceTitle.isEmpty() ? "" : "：" + s.reduceTitle)),
                11f, risk.isEmpty() ? Ui.SUB : 0xFFFF9C9C, false);
        sub.setPadding(0, d(6), 0, d(10));
        sub.setLineSpacing(d(3), 1f);
        box.addView(sub);

        // 点开个股即自动拉真实日K 并画出近 30 日 K 线，不用再点第二下
        box.addView(KLineDialog.block(this, s.name + "  " + s.code, s.secid()),
                new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT));

        StringBuilder sb = new StringBuilder();
        sb.append("现价　　").append(fmt(s.price)).append("　　").append(sign(s.chgPct)).append("%\n");
        sb.append("量比　　").append(fmt2(s.volRatio)).append("\n");
        sb.append("换手率　").append(fmt2(s.turnover)).append("%\n");
        sb.append("振幅　　").append(fmt2(s.amplitude)).append("%\n");
        sb.append("成交额　").append(money(s.amount)).append("\n");
        sb.append("市盈率　").append(s.pe > 0 ? fmt2(s.pe) : (s.pe < 0 ? "亏损" : "-")).append("\n");
        sb.append("市净率　").append(fmt2(s.pb)).append("\n");
        sb.append("总市值　").append(s.capText()).append("\n");
        sb.append("净利润　").append(money(s.netProfit)).append("　同比 ")
                .append(sign1(s.profitYoy)).append("%\n");
        sb.append("ROE　　").append(sign1(s.roe)).append("%\n");
        sb.append("主力净流入　").append(money(s.mainNet))
                .append("（").append(sign1(s.mainRatio())).append("%）\n");
        sb.append("超大单净流入　").append(money(s.superNet))
                .append("（").append(sign1(s.superRatio)).append("%）\n");
        sb.append("60 日涨跌　").append(sign2(s.chg60)).append("%\n");
        sb.append("年初至今　").append(sign2(s.chgYtd)).append("%\n");
        sb.append(TradePlan.block(s, cycleIdx));
        sb.append("\n【买入依据】\n").append(s.basis.isEmpty() ? s.reasons : s.basis).append("\n");
        if (!s.execLine.isEmpty()) sb.append("\n【可执行方案】\n").append(s.execLine).append("\n");
        sb.append("\n判定依据：").append(s.reasons).append("\n");
        if (!s.newsLine.isEmpty()) {
            sb.append("\n【消息面与量化检验】\n").append(s.newsLine).append("\n");
        }
        if (!s.pulseText.isEmpty()) {
            sb.append("\n【准实时异动】\n").append(s.pulseText).append("\n");
        }
        if (!s.wvLine.isEmpty()) {
            sb.append("\n【波段阶段 · 鱼身识别】\n").append(s.wvLine).append("\n");
            sb.append("早鱼身=鱼身确认前的领先信号（更早发现），鱼头=趋势刚启动，"
                    + "鱼身=可吃的主升段，鱼尾=赶顶衰竭不选；"
                    + "四组已在选股页「波段阶段分类」分开列，均来自真实日K 序列，不含未来数据。\n");
        }
        if (!s.waveLine.isEmpty()) {
            sb.append("\n【板块持续波段】\n").append(s.waveLine)
                    .append("\n可在选股页点「持续波段」看赛道榜，或切到「波段鱼身」策略。\n");
        }
        if (s.reduceFlag > 0) {
            sb.append("\n公告提示：").append(s.reduceTitle).append("\n");
        }

        TextView body = Ui.tv(this, sb.toString(), 12.5f, 0xFFC3CBD9, false);
        body.setLineSpacing(d(5), 1f);
        body.setTextIsSelectable(true);
        ScrollView sc = new ScrollView(this);
        sc.addView(body);
        int hh = getResources().getDisplayMetrics().heightPixels * 25 / 100;
        box.addView(sc, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, hh));

        new AlertDialog.Builder(this)
                .setView(box)
                .setPositiveButton("行情页", (d2, w) -> {
                    try {
                        startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(s.quoteUrl())));
                    } catch (Exception ignore) {
                    }
                })
                .setNeutralButton("复制代码", (d2, w) -> {
                    ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                    cm.setPrimaryClip(ClipData.newPlainText("code", s.code));
                    Toast.makeText(this, "已复制 " + s.code, Toast.LENGTH_SHORT).show();
                })
                .setNegativeButton("关闭", null)
                .show();
    }

    private static String fmt2(double v) {
        return String.format(Locale.US, "%.2f", v);
    }

    private static String sign(double v) {
        return String.format(Locale.US, "%+.2f", v);
    }

    private static String sign1(double v) {
        return String.format(Locale.US, "%+.1f", v);
    }

    private static String sign2(double v) {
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
