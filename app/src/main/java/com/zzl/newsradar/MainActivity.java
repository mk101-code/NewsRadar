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
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.AlphaAnimation;
import android.widget.BaseAdapter;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

public class MainActivity extends Activity {

    private final List<NewsItem> all = new ArrayList<>();
    private final List<NewsItem> shown = new ArrayList<>();
    private final List<TextView> catTabs = new ArrayList<>();
    private final List<TextView> parentChips = new ArrayList<>();   // 资讯页：总体板块
    private final List<TextView> subChips = new ArrayList<>();      // 资讯页：细分赛道（点板块后才出现）
    private final List<TextView> anaParentChips = new ArrayList<>();
    private final List<TextView> anaChips = new ArrayList<>();

    private ListView list;
    private NewsAdapter adapter;
    private TextView tvStatus, tvEmpty, tvRefresh, navFeed, navAna, navStock, navBoard, winChip, techHint;
    private TextView tvAnaTitle, tvAnaBody;
    private FrameLayout content;
    private View pageFeed, pageAnalysis;
    private LinearLayout parentRow, subRow, anaParentRow, anaRow, filterBox, condRow;
    private View subScroll, anaSubScroll;
    private HorizontalScrollView parentScroll;

    /** 页签：国内 / 美国 / 全球 / 科技前沿。全球 = 不过滤（值为 -1），常规新闻全都显示 */
    private int catFilter = -1;
    private boolean techFilter = false;   // 第 4 个页签：只看科技前沿分组，且与常规三个页签互斥
    private String parentFilter = "";          // 资讯页选中的总体板块，空 = 全部板块（总体情况优先）
    private String industryFilter = "";        // 细分赛道，只有点了板块之后才可能非空
    private String anaParent = "";             // 赛道分析页选中的总体板块
    private String analysisIndustry = "";      // 空 = 看总体/板块汇总，不默认钻进某个细分赛道
    private int windowDays = 30;
    private boolean onlyPolicy = false;
    private boolean onlyPredict = false;
    private boolean refreshing = false;
    private boolean updateChecked = false;
    private long lastUpdate = 0L;
    private String sourceLog = "";
    /** 状态行补充说明：例如“源 6/7”“联网失败，保留上次缓存” */
    private String fetchNote = "";
    private static final long AUTO_NEWS_INTERVAL = 10 * 60 * 1000L;  // 前台每 10 分钟自动联网更新一次

    private final Handler ui = new Handler(Looper.getMainLooper());

    /** 前台自动刷新：只在页面可见时运行，离开页面立即取消 */
    private final Runnable autoNewsTask = new Runnable() {
        @Override
        public void run() {
            if (!Prefs.autoRefresh(MainActivity.this)) return;
            startRefresh();
            ui.postDelayed(this, AUTO_NEWS_INTERVAL);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        windowDays = Prefs.window(this);
        lastUpdate = Prefs.lastUpdate(this);
        buildUi();
        loadLocal();
        if (Prefs.autoRefresh(this)) {
            ui.postDelayed(this::startRefresh, 400);
        } else {
            // 尊重「打开时自动刷新」开关：关闭后冷启动只显示上次真实缓存，不再自动联网
            fetchNote = "自动刷新已关闭";
            updateStatus();
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        // 应用内更新：从「允许安装未知应用」返回后继续安装；首次回到前台静默检查 GitHub 新版
        Updater.resumePending(this);
        if (!updateChecked) {
            updateChecked = true;
            ui.postDelayed(() -> Updater.autoCheck(this), 2500);
        }
        ui.removeCallbacks(autoNewsTask);
        int w = Prefs.window(this);
        if (w != windowDays) {
            windowDays = w;
            if (winChip != null) winChip.setText("近 " + windowDays + " 天");
            applyFilters();
            renderAnalysis();
        }
        long stored = Prefs.lastUpdate(this);
        // 在设置里清空新闻缓存后，首页也要立即丢掉内存里的旧列表，并重新联网
        if (stored == 0L && lastUpdate > 0L) {
            lastUpdate = 0L;
            sourceLog = "";
            all.clear();
            fetchNote = "本地缓存已清空";
            applyFilters();
        }
        if (Prefs.autoRefresh(this)) {
            long last = Math.max(lastUpdate, stored);
            if (last <= 0 || System.currentTimeMillis() - last > AUTO_NEWS_INTERVAL) {
                startRefresh();
            }
            ui.postDelayed(autoNewsTask, AUTO_NEWS_INTERVAL);
        } else {
            fetchNote = "自动刷新已关闭";
            updateStatus();
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        ui.removeCallbacks(autoNewsTask);
    }

    // ------------------------------------------------------------------ UI

    private void buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Ui.BG);
        Ui.applyInsets(root);

        // 头部
        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(d(16), d(14), d(16), d(6));

        LinearLayout titleBox = new LinearLayout(this);
        titleBox.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        titleBox.setLayoutParams(tlp);
        TextView title = Ui.tv(this, "新闻雷达", 22f, Ui.TEXT, true);
        title.setLetterSpacing(0.04f);
        TextView sub = Ui.tv(this, "联网实时新闻 · 政策 · 经济 · 赛道影响", 11f, Ui.DIM, false);
        sub.setPadding(0, d(3), 0, 0);
        titleBox.addView(title);
        titleBox.addView(sub);

        tvRefresh = Ui.chip(this, "刷新", Ui.ACCENT, 0xFF17243B, 14f);
        tvRefresh.setPadding(d(16), d(8), d(16), d(8));
        tvRefresh.setTextSize(12f);
        tvRefresh.setOnClickListener(v -> startRefresh());

        TextView tvSet = Ui.chip(this, "设置", Ui.SUB, Ui.CARD, 14f);
        tvSet.setPadding(d(14), d(8), d(14), d(8));
        tvSet.setTextSize(12f);
        tvSet.setOnClickListener(v -> startActivity(new android.content.Intent(
                MainActivity.this, SettingsActivity.class)));
        LinearLayout.LayoutParams setLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        setLp.rightMargin = d(8);

        header.addView(titleBox);
        header.addView(tvSet, setLp);
        header.addView(tvRefresh);
        root.addView(header);

        // 状态行
        tvStatus = Ui.tv(this, "准备就绪", 11f, Ui.DIM, false);
        tvStatus.setPadding(d(16), 0, d(16), d(8));
        tvStatus.setOnClickListener(v -> showSources());
        root.addView(tvStatus);

        // 只在资讯流页显示的一整块筛选区（赛道分析页不需要）
        filterBox = new LinearLayout(this);
        filterBox.setOrientation(LinearLayout.VERTICAL);

        // 分类页签
        LinearLayout tabRow = new LinearLayout(this);
        tabRow.setOrientation(LinearLayout.HORIZONTAL);
        tabRow.setPadding(d(16), 0, d(8), d(8));
        String[] names = {"国内", "美国", "全球", "科技前沿"};
        for (int i = 0; i < names.length; i++) {
            final int idx = i;
            TextView t = Ui.tv(this, names[i], 13f, Ui.SUB, false);
            t.setPadding(d(10), d(6), d(10), d(6));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.rightMargin = d(6);
            t.setLayoutParams(lp);
            t.setOnClickListener(v -> setCatFilter(idx));
            catTabs.add(t);
            tabRow.addView(t);
        }
        HorizontalScrollView tabScroll = new HorizontalScrollView(this);
        tabScroll.setHorizontalScrollBarEnabled(false);
        tabScroll.addView(tabRow);
        filterBox.addView(tabScroll);

        techHint = Ui.tv(this, "科技前沿：AI / 物理世界 / 开源与极客资讯，仅作浏览，"
                + "不参与消息面信号、赛道分析与选股打分", 10.5f, Ui.DIM, false);
        techHint.setPadding(d(16), 0, d(16), d(6));
        techHint.setLineSpacing(d(3), 1f);
        techHint.setVisibility(View.GONE);
        filterBox.addView(techHint);

        // 板块 / 赛道两级：先给总体板块，点板块才展开该板块的细分赛道
        parentRow = new LinearLayout(this);
        parentRow.setOrientation(LinearLayout.HORIZONTAL);
        parentRow.setPadding(d(16), 0, d(16), d(6));
        parentScroll = new HorizontalScrollView(this);
        parentScroll.setHorizontalScrollBarEnabled(false);
        parentScroll.addView(parentRow);
        filterBox.addView(parentScroll);

        subRow = new LinearLayout(this);
        subRow.setOrientation(LinearLayout.HORIZONTAL);
        subRow.setPadding(d(16), 0, d(16), d(6));
        HorizontalScrollView hs = new HorizontalScrollView(this);
        hs.setHorizontalScrollBarEnabled(false);
        hs.addView(subRow);
        subScroll = hs;
        subScroll.setVisibility(View.GONE);
        filterBox.addView(subScroll);

        fillChips(parentRow, parentChips, Sector.parents(), "板块", parentFilter, name -> {
            parentFilter = name;
            industryFilter = "";
            rebuildSubChips();
            applyFilters();
        });
        rebuildSubChips();

        // 条件开关
        condRow = new LinearLayout(this);
        condRow.setOrientation(LinearLayout.HORIZONTAL);
        condRow.setPadding(d(16), 0, d(16), d(8));
        TextView win = Ui.chip(this, "近 " + windowDays + " 天", 0xFFB9C6DA, Ui.CARD, 10f);
        win.setPadding(d(10), d(5), d(10), d(5));
        winChip = win;
        win.setOnClickListener(v -> {
            windowDays = windowDays == 30 ? 60 : (windowDays == 60 ? 90 : 30);
            Prefs.setWindow(this, windowDays);
            win.setText("近 " + windowDays + " 天");
            applyFilters();
            renderAnalysis();  // 缓存已含 90 天，切窗口不必重新抓取
        });
        TextView pol = Ui.chip(this, "只看政策·经济", 0xFFB9C6DA, Ui.CARD, 10f);
        pol.setPadding(d(10), d(5), d(10), d(5));
        pol.setOnClickListener(v -> {
            onlyPolicy = !onlyPolicy;
            styleToggle(pol, onlyPolicy);
            applyFilters();
        });
        TextView pre = Ui.chip(this, "只看预测", 0xFFB9C6DA, Ui.CARD, 10f);
        pre.setPadding(d(10), d(5), d(10), d(5));
        pre.setOnClickListener(v -> {
            onlyPredict = !onlyPredict;
            styleToggle(pre, onlyPredict);
            applyFilters();
        });
        LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cp.rightMargin = d(8);
        condRow.addView(win, cp);
        condRow.addView(pol, new LinearLayout.LayoutParams(cp));
        condRow.addView(pre, new LinearLayout.LayoutParams(cp));
        filterBox.addView(condRow);
        root.addView(filterBox);

        // 内容区
        content = new FrameLayout(this);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        content.setLayoutParams(clp);

        pageFeed = buildFeedPage();
        pageAnalysis = buildAnalysisPage();
        content.addView(pageFeed);
        content.addView(pageAnalysis);
        pageAnalysis.setVisibility(View.GONE);
        root.addView(content);

        // 底部导航
        LinearLayout nav = new LinearLayout(this);
        nav.setOrientation(LinearLayout.HORIZONTAL);
        nav.setBackgroundColor(0xFF10141C);
        navFeed = navItem("资讯流");
        navAna = navItem("赛道分析");
        navStock = navItem("选股");
        navBoard = navItem("连板");
        nav.addView(navFeed, new LinearLayout.LayoutParams(0, d(52), 1f));
        nav.addView(navAna, new LinearLayout.LayoutParams(0, d(52), 1f));
        nav.addView(navStock, new LinearLayout.LayoutParams(0, d(52), 1f));
        nav.addView(navBoard, new LinearLayout.LayoutParams(0, d(52), 1f));
        navFeed.setOnClickListener(v -> switchPage(false));
        navAna.setOnClickListener(v -> switchPage(true));
        navStock.setOnClickListener(v -> startActivity(
                new android.content.Intent(MainActivity.this, StockActivity.class)));
        navBoard.setOnClickListener(v -> startActivity(
                new android.content.Intent(MainActivity.this, BoardActivity.class)));
        root.addView(Ui.line(this, Ui.LINE));
        root.addView(nav);

        setContentView(root);
        setCatFilter(2);  // 默认「全球」= 全部新闻
        switchPage(false);
    }

    private TextView navItem(String s) {
        return Ui.navItem(this, s);
    }

    private View buildFeedPage() {
        FrameLayout page = new FrameLayout(this);
        list = new ListView(this);
        list.setDivider(null);
        list.setDividerHeight(0);
        list.setSelector(new android.graphics.drawable.ColorDrawable(0));
        list.setCacheColorHint(0);
        list.setVerticalScrollBarEnabled(false);
        adapter = new NewsAdapter();
        list.setAdapter(adapter);
        page.addView(list, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        tvEmpty = Ui.tv(this, "暂无符合条件的内容\n点右上「刷新」联网获取，或放宽筛选条件", 13f, Ui.DIM, false);
        tvEmpty.setGravity(Gravity.CENTER);
        tvEmpty.setLineSpacing(d(6), 1f);
        page.addView(tvEmpty, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        return page;
    }

    private View buildAnalysisPage() {
        ScrollView sc = new ScrollView(this);
        sc.setVerticalScrollBarEnabled(false);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(d(16), d(4), d(16), d(24));

        TextView hint = Ui.tv(this, "默认给全部板块的总体情况；点总体板块看板块汇总，再点细分赛道看详情\n基于最近联网获取、窗口内的真实新闻统计", 11f, Ui.DIM, false);
        hint.setLineSpacing(d(3), 1f);
        hint.setPadding(0, 0, 0, d(8));
        box.addView(hint);

        anaParentRow = new LinearLayout(this);
        anaParentRow.setOrientation(LinearLayout.HORIZONTAL);
        HorizontalScrollView phs = new HorizontalScrollView(this);
        phs.setHorizontalScrollBarEnabled(false);
        phs.addView(anaParentRow);
        box.addView(phs);

        anaRow = new LinearLayout(this);
        anaRow.setOrientation(LinearLayout.HORIZONTAL);
        HorizontalScrollView hs = new HorizontalScrollView(this);
        hs.setHorizontalScrollBarEnabled(false);
        hs.addView(anaRow);
        anaSubScroll = hs;
        anaSubScroll.setVisibility(View.GONE);
        box.addView(anaSubScroll);

        fillChips(anaParentRow, anaParentChips, Sector.parents(), "板块", anaParent, name -> {
            anaParent = name;
            analysisIndustry = "";
            rebuildAnaSubChips();
            renderAnalysis();
        });
        rebuildAnaSubChips();

        tvAnaTitle = Ui.tv(this, "", 18f, Ui.TEXT, true);
        tvAnaTitle.setPadding(0, d(16), 0, d(6));
        box.addView(tvAnaTitle);

        tvAnaBody = Ui.tv(this, "", 13f, 0xFFC3CBD9, false);
        tvAnaBody.setLineSpacing(d(7), 1f);
        tvAnaBody.setTextIsSelectable(true);
        box.addView(tvAnaBody);

        TextView copy = Ui.chip(this, "复制这段分析", Ui.ACCENT, 0xFF17243B, 12f);
        copy.setPadding(d(14), d(9), d(14), d(9));
        copy.setOnClickListener(v -> {
            ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            cm.setPrimaryClip(ClipData.newPlainText("analysis", tvAnaBody.getText()));
            Toast.makeText(this, "已复制", Toast.LENGTH_SHORT).show();
        });
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        clp.topMargin = d(16);
        box.addView(copy, clp);

        sc.addView(box);
        return sc;
    }

    private interface ChipClick {
        void onPick(String name);   // "" 表示「全部」
    }

    /** 一行 chips：第一项固定「全部」，其余为传入名称；选中态本地切换，不联网 */
    private void fillChips(LinearLayout row, List<TextView> store, List<String> names,
                           String label, String selected, ChipClick cb) {
        row.removeAllViews();
        store.clear();
        if (label != null && !label.isEmpty()) {
            TextView lb = Ui.tv(this, label, 10.5f, Ui.DIM, false);
            lb.setPadding(0, d(6), d(8), 0);
            row.addView(lb);
        }
        List<String> items = new ArrayList<>();
        items.add("全部");
        items.addAll(names);
        for (String name : items) {
            final String n = name;
            boolean on = name.equals("全部") ? selected.isEmpty() : name.equals(selected);
            final TextView t = Ui.chip(this, name, on ? Ui.ACCENT : Ui.SUB,
                    on ? 0xFF17243B : Ui.CARD, 12f);
            t.setPadding(d(11), d(6), d(11), d(6));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.rightMargin = d(8);
            t.setLayoutParams(lp);
            t.setTag(name);
            t.setOnClickListener(v -> {
                for (TextView c : store) {
                    boolean s = c.getTag().equals(n);
                    c.setTextColor(s ? Ui.ACCENT : Ui.SUB);
                    c.setBackground(Ui.round(s ? 0xFF17243B : Ui.CARD, 12f, this));
                }
                cb.onPick(name.equals("全部") ? "" : name);
            });
            store.add(t);
            row.addView(t);
        }
    }

    /** 只有点了总体板块，才显示这个板块下的细分赛道；没点就只给总体情况 */
    private void rebuildSubChips() {
        if (subRow == null) return;
        if (parentFilter.isEmpty()) {
            subScroll.setVisibility(View.GONE);
            return;
        }
        subScroll.setVisibility(View.VISIBLE);
        fillChips(subRow, subChips, Sector.tracksOfParent(parentFilter), "细分", "", name -> {
            industryFilter = name;
            applyFilters();
        });
    }

    private void rebuildAnaSubChips() {
        if (anaRow == null) return;
        if (anaParent.isEmpty()) {
            anaSubScroll.setVisibility(View.GONE);
            return;
        }
        anaSubScroll.setVisibility(View.VISIBLE);
        fillChips(anaRow, anaChips, Sector.tracksOfParent(anaParent), "细分", "", name -> {
            analysisIndustry = name;
            renderAnalysis();
        });
    }

    /** 一条新闻是否属于某个总体板块（它的细分赛道标签里有一个归属该板块即可） */
    private static boolean belongsToParent(List<String> inds, String parent) {
        for (String s : inds) if (parent.equals(Sector.parentOf(s))) return true;
        return false;
    }

    private void styleToggle(TextView t, boolean on) {
        t.setTextColor(on ? Ui.ACCENT : 0xFFB9C6DA);
        t.setBackground(Ui.round(on ? 0xFF17243B : Ui.CARD, 10f, this));
    }

    private void setCatFilter(int idx) {
        techFilter = idx == 3;
        catFilter = techFilter ? -1 : (idx == 0 ? NewsItem.CAT_CHINA : (idx == 1 ? NewsItem.CAT_US : -1));
        for (int i = 0; i < catTabs.size(); i++) {
            TextView t = catTabs.get(i);
            boolean on = i == idx;
            t.setTextColor(on ? Ui.TEXT : Ui.SUB);
            t.setTypeface(null, on ? Typeface.BOLD : Typeface.NORMAL);
            t.setBackground(on ? Ui.round(Ui.CARD_HL, 12f, this) : null);
        }
        // 科技前沿只做浏览：板块/赛道/条件开关在这一页签下不适用，隐藏避免误以为能筛
        int vis = techFilter ? View.GONE : View.VISIBLE;
        if (parentScroll != null) parentScroll.setVisibility(vis);
        if (condRow != null) condRow.setVisibility(vis);
        if (techHint != null) techHint.setVisibility(techFilter ? View.VISIBLE : View.GONE);
        if (techFilter) {
            if (subScroll != null) subScroll.setVisibility(View.GONE);
        } else {
            rebuildSubChips();
        }
        applyFilters();
    }

    private void switchPage(boolean analysis) {
        pageFeed.setVisibility(analysis ? View.GONE : View.VISIBLE);
        pageAnalysis.setVisibility(analysis ? View.VISIBLE : View.GONE);
        // 分析页只留头部与结论，隐藏资讯流专属的筛选区
        if (filterBox != null) filterBox.setVisibility(analysis ? View.GONE : View.VISIBLE);
        navFeed.setTextColor(analysis ? Ui.SUB : Ui.ACCENT);
        navAna.setTextColor(analysis ? Ui.ACCENT : Ui.SUB);
        navFeed.setTypeface(null, analysis ? Typeface.NORMAL : Typeface.BOLD);
        navAna.setTypeface(null, analysis ? Typeface.BOLD : Typeface.NORMAL);
        if (navStock != null) {
            navStock.setTextColor(Ui.SUB);
            navStock.setTypeface(null, Typeface.NORMAL);
        }
        if (navBoard != null) {
            navBoard.setTextColor(Ui.SUB);
            navBoard.setTypeface(null, Typeface.NORMAL);
        }
        if (analysis) renderAnalysis();
    }

    // ------------------------------------------------------------- 数据

    private void loadLocal() {
        // 只读上次联网成功留下的真实缓存；没有缓存就保持空态，不拿任何内置示例新闻充数
        List<NewsItem> local = NewsRepository.loadCache(this);
        for (NewsItem it : local) Classifier.classify(it);
        NewsRepository.sortDesc(local);
        all.clear();
        all.addAll(local);
        fetchNote = local.isEmpty() ? "暂无本地缓存" : "上次缓存";
        applyFilters();
    }

    private void startRefresh() {
        if (refreshing) return;
        if (!Util.isNetworkAvailable(this)) {
            fetchNote = "无网络连接";
            updateStatus();
            return;
        }
        refreshing = true;
        tvRefresh.setText("抓取中");
        AlphaAnimation anim = new AlphaAnimation(1f, 0.4f);
        anim.setDuration(500);
        anim.setRepeatCount(AlphaAnimation.INFINITE);
        anim.setRepeatMode(AlphaAnimation.REVERSE);
        tvRefresh.startAnimation(anim);
        tvStatus.setText("正在联网抓取 " + NewsRepository.FEEDS.length + " 个新闻源…");

        new Thread(new Runnable() {
            @Override
            public void run() {
                final NewsRepository.Result r = NewsRepository.refresh(getApplicationContext());
                ui.post(new Runnable() {
                    @Override
                    public void run() {
                        if (isFinishing()) return;
                        refreshing = false;
                        tvRefresh.clearAnimation();
                        tvRefresh.setText("刷新");
                        sourceLog = TextUtils.join("\n", r.log);
                        if (r.fresh > 0) {
                            // 至少一个源返回了可信的最新内容：更新列表与“最后成功联网时间”
                            all.clear();
                            all.addAll(r.items);
                            lastUpdate = r.fetchedAt;
                            Prefs.setLastUpdate(MainActivity.this, lastUpdate);
                            fetchNote = "有效源 " + r.sourceOk + "/" + NewsRepository.FEEDS.length
                                    + " · 新增 " + r.added;
                        } else {
                            // 全部失败/全部过旧：保留原缓存与原联网时间，避免把旧闻标成刚更新
                            fetchNote = "全部源无有效更新，保留上次数据";
                            Toast.makeText(MainActivity.this,
                                    "没有获取到有效的最新新闻，保留上次真实缓存", Toast.LENGTH_SHORT).show();
                        }
                        applyFilters();
                        renderAnalysis();
                    }
                });
            }
        }).start();
    }

    private void applyFilters() {
        if (adapter == null) return;
        shown.clear();
        long now = System.currentTimeMillis();
        long cutoff = now - windowDays * 86400000L;
        for (NewsItem it : all) {
            // 只展示有可信发布时间、非未来、且在所选窗口内的新闻
            if (it.time <= 0L || it.time < cutoff || it.time > now + 30 * 60 * 1000L) continue;
            if (techFilter) {
                // 第 4 个页签：只看科技前沿分组，板块/赛道/政策等筛选不适用
                if (it.tech) shown.add(it);
                continue;
            }
            if (it.tech) continue;   // 常规三个页签不混入科技前沿分组
            if (catFilter != -1 && it.cat != catFilter) continue;  // 全球(-1)不过滤
            if (!parentFilter.isEmpty() && !belongsToParent(it.industries, parentFilter)) continue;
            if (!industryFilter.isEmpty() && !it.industries.contains(industryFilter)) continue;
            if (onlyPolicy && !it.policy) continue;
            if (onlyPredict && !it.prediction) continue;
            shown.add(it);
        }
        adapter.notifyDataSetChanged();
        if (tvEmpty != null) tvEmpty.setVisibility(shown.isEmpty() ? View.VISIBLE : View.GONE);
        updateStatus();
    }

    private void updateStatus() {
        StringBuilder sb = new StringBuilder();
        sb.append("共 ").append(all.size()).append(" 条 · 当前 ").append(shown.size()).append(" 条");
        long now = System.currentTimeMillis();
        if (lastUpdate > 0) {
            long age = Math.max(0L, now - lastUpdate);
            java.text.SimpleDateFormat same = new java.text.SimpleDateFormat("yyyyMMdd", Locale.CHINA);
            boolean today = same.format(new Date(lastUpdate)).equals(same.format(new Date(now)));
            String tm = today
                    ? new SimpleDateFormat("HH:mm", Locale.CHINA).format(new Date(lastUpdate))
                    : new SimpleDateFormat("MM-dd HH:mm", Locale.CHINA).format(new Date(lastUpdate));
            // 超过 6 小时没成功联网就明确标成“缓存”，不冒充实时
            sb.append(age > 6 * 3600 * 1000L ? " · 缓存于 " : " · 已联网 ").append(tm);
        } else {
            sb.append(" · 尚未联网成功");
        }
        if (fetchNote != null && !fetchNote.isEmpty()) sb.append(" · ").append(fetchNote);
        sb.append(" · 近 ").append(windowDays).append(" 天");
        tvStatus.setText(sb.toString());
    }

    private void showSources() {
        if (sourceLog.isEmpty()) {
            Toast.makeText(this, "还没有本次联网抓取记录，点右上「刷新」联网获取", Toast.LENGTH_SHORT).show();
            return;
        }
        String when = lastUpdate > 0
                ? new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.CHINA).format(new Date(lastUpdate))
                : "未知";
        new AlertDialog.Builder(this)
                .setTitle("本次联网抓取结果")
                .setMessage("最后成功联网：" + when + "\n\n" + sourceLog
                        + "\n\n数据来源：中国新闻网、新浪(滚动新闻接口)。"
                        + "仅采用有发布时间且 90 天内的内容；某个源过旧或失败时会在这里列出，不会用旧闻或模拟数据冒充。"
                        + "断网时仅显示最近一次成功联网留下的本机缓存。")
                .setPositiveButton("知道了", null)
                .show();
    }

    private void renderAnalysis() {
        if (tvAnaBody == null) return;
        // 优先总体：没选细分赛道时看「全部板块」或「某个板块」的汇总，点细分才看细分详情
        String target = !analysisIndustry.isEmpty() ? analysisIndustry : anaParent;
        String label = target.isEmpty() ? "全部板块（总体）" : target;
        ImpactAnalyzer.Result r = ImpactAnalyzer.analyze(target, all, windowDays);
        tvAnaTitle.setText(label + " · 近 " + windowDays + " 天影响分析");
        tvAnaBody.setText(r.text);
    }

    // ------------------------------------------------------------- 列表

    private static class Holder {
        View root;
        TextView cat, ind1, ind2, time, title, src, bMeta, bSent, impact;
    }

    private class NewsAdapter extends BaseAdapter {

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
                h = buildHolder();
                convertView = h.root;
                convertView.setTag(h);
            } else {
                h = (Holder) convertView.getTag();
            }
            bind(h, shown.get(position));
            return convertView;
        }

        private Holder buildHolder() {
            Holder h = new Holder();
            LinearLayout outer = new LinearLayout(MainActivity.this);
            outer.setOrientation(LinearLayout.VERTICAL);
            outer.setPadding(d(16), 0, d(16), d(10));

            LinearLayout card = new LinearLayout(MainActivity.this);
            card.setOrientation(LinearLayout.VERTICAL);
            card.setBackground(Ui.round(Ui.CARD, 12f, MainActivity.this));
            card.setPadding(d(14), d(13), d(14), d(13));

            LinearLayout row1 = new LinearLayout(MainActivity.this);
            row1.setOrientation(LinearLayout.HORIZONTAL);
            row1.setGravity(Gravity.CENTER_VERTICAL);

            h.cat = Ui.chip(MainActivity.this, "", Ui.SUB, Ui.CARD, 4f);
            row1.addView(h.cat);

            h.ind1 = marginChip();
            h.ind2 = marginChip();
            row1.addView(h.ind1);
            row1.addView(h.ind2);

            View spacer = new View(MainActivity.this);
            row1.addView(spacer, new LinearLayout.LayoutParams(0, 1, 1f));

            h.time = Ui.tv(MainActivity.this, "", 10f, Ui.DIM, false);
            row1.addView(h.time);
            card.addView(row1);

            h.title = Ui.tv(MainActivity.this, "", 15f, Ui.TEXT, true);
            h.title.setLineSpacing(d(3), 1f);
            h.title.setPadding(0, d(9), 0, 0);
            card.addView(h.title);

            LinearLayout row2 = new LinearLayout(MainActivity.this);
            row2.setOrientation(LinearLayout.HORIZONTAL);
            row2.setGravity(Gravity.CENTER_VERTICAL);
            row2.setPadding(0, d(9), 0, 0);
            h.src = Ui.tv(MainActivity.this, "", 11f, Ui.DIM, false);
            row2.addView(h.src);

            // 属性合并成一行灰字，不再堆五个彩色小方块
            h.bMeta = Ui.tv(MainActivity.this, "", 10.5f, Ui.DIM, false);
            LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            mlp.leftMargin = d(8);
            h.bMeta.setLayoutParams(mlp);
            row2.addView(h.bMeta);

            h.bSent = marginChip();
            row2.addView(h.bSent);
            card.addView(row2);

            h.impact = Ui.tv(MainActivity.this, "", 11f, Ui.DIM, false);
            h.impact.setPadding(0, d(8), 0, 0);
            h.impact.setLineSpacing(d(2), 1f);
            card.addView(h.impact);

            outer.addView(card);
            h.root = outer;
            return h;
        }

        private TextView marginChip() {
            TextView c = Ui.chip(MainActivity.this, "", 0xFF9FB8D8, 0xFF1B2431, 4f);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.leftMargin = d(6);
            c.setLayoutParams(lp);
            return c;
        }

        private void bind(Holder h, final NewsItem it) {
            h.cat.setText(it.catName());
            h.cat.setTextColor(Ui.catFg(it.cat));
            h.cat.setBackground(Ui.round(Ui.catBg(it.cat), 4f, MainActivity.this));

            if (it.industries.size() > 0) {
                h.ind1.setVisibility(View.VISIBLE);
                h.ind1.setText(it.industries.get(0));
            } else {
                h.ind1.setVisibility(View.GONE);
            }
            if (it.industries.size() > 1) {
                h.ind2.setVisibility(View.VISIBLE);
                h.ind2.setText(it.industries.get(1));
            } else {
                h.ind2.setVisibility(View.GONE);
            }

            h.time.setText(Util.shortTime(it.time));
            h.title.setText(it.title);
            h.src.setText(it.source);

            StringBuilder meta = new StringBuilder();
            if (it.authority >= 4) meta.append("权威 ★");
            if (it.policy) {
                if (meta.length() > 0) meta.append(" · ");
                meta.append("政策·经济");
            }
            if (it.prediction) {
                if (meta.length() > 0) meta.append(" · ");
                meta.append("预测");
            }
            h.bMeta.setText(meta.toString());
            h.bMeta.setVisibility(meta.length() > 0 ? View.VISIBLE : View.GONE);

            if (it.sentiment != 0) {
                h.bSent.setVisibility(View.VISIBLE);
                h.bSent.setText(it.sentiment > 0 ? "偏多" : "偏空");
                h.bSent.setTextColor(it.sentiment > 0 ? 0xFF7DE2A8 : 0xFFFF9C9C);
                h.bSent.setBackground(Ui.round(it.sentiment > 0 ? 0xFF14301F : 0xFF331A1A,
                        4f, MainActivity.this));
            } else {
                h.bSent.setVisibility(View.GONE);
            }

            if (it.impact == null || it.impact.isEmpty()) {
                h.impact.setVisibility(View.GONE);
            } else {
                h.impact.setVisibility(View.VISIBLE);
                h.impact.setText("▸ " + it.impact);
                h.impact.setTextColor(it.sentiment > 0 ? 0xFF7DE2A8
                        : (it.sentiment < 0 ? 0xFFFF9C9C : Ui.DIM));
            }

            h.root.setOnClickListener(v -> showDetail(it));
        }
    }

    private void showDetail(final NewsItem it) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(d(20), d(16), d(20), d(4));

        TextView title = Ui.tv(this, it.title, 17f, Ui.TEXT, true);
        title.setLineSpacing(d(4), 1f);
        box.addView(title);

        TextView meta = Ui.tv(this, it.source + " · " + it.catName()
                + " · 权威度 " + star(it.authority) + " · " + Util.shortTime(it.time), 11f, Ui.SUB, false);
        meta.setPadding(0, d(10), 0, d(10));
        meta.setLineSpacing(d(2), 1f);
        box.addView(meta);

        StringBuilder sb = new StringBuilder();
        if (!it.industries.isEmpty()) {
            sb.append("影响赛道：").append(TextUtils.join("、", it.industries)).append("\n\n");
        }
        sb.append("影响判断：").append(it.impact).append("\n\n");
        if (!it.summary.isEmpty()) {
            sb.append("摘要：").append(it.summary).append("\n\n");
        }
        if (it.policy) sb.append("属性：涉及政策或经济数据\n");
        if (it.prediction) sb.append("属性：包含预测/机构判断口径\n");
        TextView body = Ui.tv(this, sb.toString().trim(), 13f, 0xFFC3CBD9, false);
        body.setLineSpacing(d(6), 1f);
        body.setTextIsSelectable(true);
        ScrollView sc = new ScrollView(this);
        sc.addView(body);
        int hh = getResources().getDisplayMetrics().heightPixels * 45 / 100;
        box.addView(sc, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, hh));

        AlertDialog.Builder b = new AlertDialog.Builder(this)
                .setView(box)
                .setPositiveButton("打开原文", (dialog, which) -> openUrl(it.url))
                .setNeutralButton("复制标题", (dialog, which) -> {
                    ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                    cm.setPrimaryClip(ClipData.newPlainText("title", it.title));
                    Toast.makeText(this, "已复制", Toast.LENGTH_SHORT).show();
                })
                .setNegativeButton("关闭", null);
        b.show();
    }

    private String star(int a) {
        StringBuilder s = new StringBuilder();
        for (int i = 0; i < 5; i++) s.append(i < a ? "★" : "☆");
        return s.toString();
    }

    private void openUrl(String url) {
        if (url == null || url.isEmpty()) {
            Toast.makeText(this, "这条没有原文链接", Toast.LENGTH_SHORT).show();
            return;
        }
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
        } catch (Exception e) {
            Toast.makeText(this, "打不开链接：" + url, Toast.LENGTH_SHORT).show();
        }
    }

    private int d(float v) {
        return Ui.dp(this, v);
    }
}
