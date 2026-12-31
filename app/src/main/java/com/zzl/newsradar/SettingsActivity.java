package com.zzl.newsradar;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.Typeface;
import android.os.Bundle;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/** 设置 / 关于 / 更新日志 */
public class SettingsActivity extends Activity {

    private static final String VERSION = "3.2";
    private static final int BUILD = 23;

    private TextView cacheValue;
    private final TextView[] winChips = new TextView[3];
    private final int[] winValues = {30, 60, 90};
    private EditText repoEdit;
    private TextView updateState;
    private boolean checking = false;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(build());
    }

    @Override
    protected void onResume() {
        super.onResume();
        // 从「允许安装未知应用」页面返回后，若之前已下载并校验好更新包，自动继续安装
        Updater.resumePending(this);
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (repoEdit != null) {
            Prefs.setUpdateRepo(this, Updater.normalizeRepo(repoEdit.getText().toString()));
        }
    }

    private View build() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Ui.BG);
        Ui.applyInsets(root);

        // 顶部栏
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(d(14), d(12), d(16), d(8));
        TextView back = Ui.tv(this, "‹", 26f, Ui.TEXT, false);
        back.setPadding(d(6), 0, d(12), d(4));
        back.setOnClickListener(v -> finish());
        TextView t = Ui.tv(this, "设置", 19f, Ui.TEXT, true);
        bar.addView(back);
        bar.addView(t);
        root.addView(bar);

        ScrollView sc = new ScrollView(this);
        sc.setVerticalScrollBarEnabled(false);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(d(16), 0, d(16), d(28));

        // ---------------- 存储与缓存
        box.addView(sectionTitle("存储与缓存"));
        LinearLayout s1 = card();
        cacheValue = row(s1, "本地缓存", cacheSummary());
        row(s1, "安装包大小", apkSize());
        row(s1, "数据存放位置", "应用内部存储,不写入相册和文档目录");
        LinearLayout btnRow = new LinearLayout(this);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);
        btnRow.setPadding(0, d(10), 0, 0);
        TextView clear = btn("清空新闻缓存");
        clear.setOnClickListener(v -> confirmClear());
        TextView clearTrack = btn("清空复盘记录");
        clearTrack.setPadding(d(14), d(9), d(14), d(9));
        LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tp.leftMargin = d(10);
        clearTrack.setLayoutParams(tp);
        clearTrack.setOnClickListener(v -> confirmClearTrack());
        btnRow.addView(clear);
        btnRow.addView(clearTrack);
        s1.addView(btnRow);
        box.addView(s1);

        // ---------------- 抓取设置
        box.addView(sectionTitle("抓取设置"));
        LinearLayout s2 = card();
        TextView wLabel = Ui.tv(this, "时间窗口", 14f, Ui.TEXT, false);
        s2.addView(wLabel);
        LinearLayout chips = new LinearLayout(this);
        chips.setOrientation(LinearLayout.HORIZONTAL);
        chips.setPadding(0, d(10), 0, d(4));
        for (int i = 0; i < winValues.length; i++) {
            final int idx = i;
            TextView c = Ui.chip(this, "近 " + winValues[i] + " 天",
                    0xFFB9C6DA, Ui.CARD, 12f);
            c.setPadding(d(12), d(7), d(12), d(7));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.rightMargin = d(8);
            c.setLayoutParams(lp);
            c.setOnClickListener(v -> {
                Prefs.setWindow(this, winValues[idx]);
                styleWindows();
                Toast.makeText(this, "已设为近 " + winValues[idx] + " 天,返回后生效", Toast.LENGTH_SHORT).show();
            });
            winChips[i] = c;
            chips.addView(c);
        }
        s2.addView(chips);
        styleWindows();

        LinearLayout autoRow = new LinearLayout(this);
        autoRow.setOrientation(LinearLayout.HORIZONTAL);
        autoRow.setGravity(Gravity.CENTER_VERTICAL);
        autoRow.setPadding(0, d(12), 0, 0);
        TextView aLabel = Ui.tv(this, "打开时自动刷新", 14f, Ui.TEXT, false);
        autoRow.addView(aLabel, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        Switch sw = new Switch(this);
        sw.setChecked(Prefs.autoRefresh(this));
        sw.setOnCheckedChangeListener((b, checked) -> Prefs.setAutoRefresh(this, checked));
        autoRow.addView(sw);
        s2.addView(autoRow);

        TextView hint = Ui.tv(this, "关闭后只在点「刷新」时联网,可省流量。", 11f, Ui.DIM, false);
        hint.setPadding(0, d(6), 0, 0);
        s2.addView(hint);
        box.addView(s2);

        // ---------------- 应用更新
        box.addView(sectionTitle("应用更新（GitHub Releases）"));
        LinearLayout sUp = card();
        row(sUp, "当前版本", VERSION + " (build " + BUILD + ")");
        TextView repoLabel = Ui.tv(this, "发布仓库：GitHub 用户名/仓库名", 12f, Ui.SUB, false);
        repoLabel.setPadding(0, d(10), 0, d(6));
        sUp.addView(repoLabel);
        repoEdit = new EditText(this);
        repoEdit.setSingleLine(true);
        repoEdit.setTextSize(13f);
        repoEdit.setTextColor(Ui.TEXT);
        repoEdit.setHintTextColor(Ui.DIM);
        repoEdit.setHint("例如 yourname/NewsRadar");
        repoEdit.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        repoEdit.setBackground(Ui.roundStroke(0xFF0F141D, Ui.LINE, 10f, this));
        repoEdit.setPadding(d(12), d(9), d(12), d(9));
        repoEdit.setText(Prefs.updateRepo(this));
        sUp.addView(repoEdit);

        LinearLayout upBtns = new LinearLayout(this);
        upBtns.setOrientation(LinearLayout.HORIZONTAL);
        upBtns.setPadding(0, d(10), 0, 0);
        TextView btnCheck = accentBtn("检查更新");
        btnCheck.setOnClickListener(v -> startCheck());
        upBtns.addView(btnCheck);
        TextView btnPage = plainBtn("Release 页");
        LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        plp.leftMargin = d(10);
        btnPage.setLayoutParams(plp);
        btnPage.setOnClickListener(v -> {
            String repo = saveRepo();
            if (repo.isEmpty()) {
                Toast.makeText(this, "请先填写 GitHub 仓库，例如 yourname/NewsRadar", Toast.LENGTH_SHORT).show();
                return;
            }
            Updater.openUrl(this, "https://github.com/" + repo + "/releases");
        });
        upBtns.addView(btnPage);
        sUp.addView(upBtns);

        updateState = Ui.tv(this, "填好仓库后点「检查更新」。以后每次打开 App 最多约 12 小时自动检查一次，"
                + "有新版会弹窗，点「立即更新」下载并校验，再交给系统安装器覆盖安装（最后一步要在系统弹窗点「安装」，普通应用不能静默安装）。",
                11f, Ui.DIM, false);
        updateState.setLineSpacing(d(3), 1f);
        updateState.setPadding(0, d(10), 0, 0);
        sUp.addView(updateState);
        box.addView(sUp);

        // ---------------- 关于
        box.addView(sectionTitle("关于"));
        LinearLayout s3 = card();
        row(s3, "版本", VERSION + " (build " + BUILD + ")");
        row(s3, "包名", "com.zzl.newsradar");
        row(s3, "适用系统", "Android 7.0 及以上");
        row(s3, "新闻来源", "中新网 RSS 9 个频道 + 新浪滚动 5 个频道 + 华尔街见闻/界面/IT之家/少数派，共 18 个源联网实时抓取（非内置）");
        row(s3, "行情来源", "东方财富 / 新浪财经全市场、腾讯·新浪日K、新浪板块 ETF 快照与日K");
        row(s3, "分类方式", "板块→细分赛道本地词典 + 关键词规则，不上传数据");
        TextView dis = Ui.tv(this, "本应用只做公开新闻的聚合与方向性提示,不提供交易建议,"
                + "不构成投资建议。选股评分、实时买点与历史回测都是本地规则对公开快照的统计与差分,"
                + "不代表未来收益;行情为公开快照(约 3~6 秒刷新),App 侧最快为 10 秒级捕捉,"
                + "实时页 3 分钟买点窗口会过期消失,不是交易所毫秒级行情,不保证成交、封板或大涨,"
                + "也不提供交易建议。交易前请自行到券商客户端核对。"
                + "新闻版权归原媒体所有,点击卡片可跳转原文。", 11f, Ui.DIM, false);
        dis.setLineSpacing(d(4), 1f);
        dis.setPadding(0, d(10), 0, 0);
        s3.addView(dis);
        box.addView(s3);

        // ---------------- 更新日志
        box.addView(sectionTitle("更新日志"));
        LinearLayout s4 = card();
        s4.addView(logTitle("v3.2  build " + BUILD));
        s4.addView(logBody("· 选股页「回测」页签整体替换为「实时」页：不再有 90% 自检汇报、不再弹未达标弹窗、不再自动收紧候选。参照胜率入口也改成实时页跳转；Backtest / SelfCheck 源码保留但不再有 UI 入口\n"
                + "· 新增 LiveSignal 实时短线买点内核：10 秒拉一次真实活跃榜快照（东财涨幅榜/主力榜，整源备用新浪），与上一帧差算出涨速、主力净占比变化、量比、距涨停幅度、成交额，按「抢板 / 加速拉升 / 资金抢筹 / 放量突破」四类硬条件 + 固定阈值打分，给买点、封板目标价或 +3% 大涨目标与完整计算依据\n"
                + "· 每个买点只活 3 分钟：倒计时归零或已封板立即消失，后续轮询只刷新行情不续命；每帧最多新出 12 只、同时在窗 40 只，按分数择优、超额如实记「挤出」，不把整张涨幅榜搬过来。备用源缺量比/主力/成交额时收紧涨速门槛并标注置信度低、分数封顶 72\n"
                + "· 全部个股点开即自动出现近 30 日 K 线：把连板梯队的 K 线弹窗抽成公共 KLineDialog，筛选列表、实时页候选、波段阶段分类、连板梯队共用同一组件；蜡烛 + MA5/MA10 + 量能 + 最新一日 OHLC，真实日K 多源回退\n"
                + "· 如实边界：公开行情是秒级快照，App 侧 10 秒轮询 + 本地差分，不是交易所毫秒级 Level-2；这是动量/资金规则不是预测，不保证成交、封板或大涨；非交易时段暂停自动轮询、保留最后一帧，可点「刷一帧」"));
        s4.addView(logTitle("v3.1  build 22"));
        s4.addView(logBody("· 更快发现鱼身：旧口径要等 MA20 斜率 >1%、距低点涨 ≥12%、已走 ≥8 日才确认，属于右侧确认必然滞后。新增 WavePhase 领先信号（MA5 上穿 MA10 / 近3日创20日新高 / MA20 刚抬头 / 连续站稳 MA20 / 温和放量 / 涨幅未赶顶），在鱼身正式确认前报「早鱼身·启动」，并回溯最近 30 个交易日算出「比鱼身确认提前几日」的真实提前量\n"
                + "· 鱼头 / 鱼身 / 鱼尾 / 早鱼身分成 4 个互斥组，单独列进选股页「波段阶段分类」弹窗：分组 chips 切换、按启动日数或持续度排序、点任一行看个股详情；列表卡片与详情弹窗同步标注阶段\n"
                + "· 新增第 11 个选股策略「早鱼身·抢先」：只收领先信号已出现、鱼身未确认、未赶顶的票，按「启动第几日」优先排序，执行方案给「小仓试、跌回 MA20 连续 2 日视为启动失败、确认鱼身再加」\n"
                + "· 回测新增第 8 条规则「鱼身启动」，用真实历史日K 检验提前介入的 5/10 日延续率与扣成本净赚，和「鱼身延续」规则对照；提前发现≠更赚钱，不为求早虚增胜率。领先信号全部只用信号日及之前的日K，无未来函数"));
        s4.addView(logTitle("v3.0  build 21"));
        s4.addView(logBody("· 修复「3 日短线买卖点全市场一个样」：原先是买点=现价下方 1%、止损 -3%、目标 +5% 的固定模板，不是量化。现改为按每只票的真实日K 波动逐只算，同周期不同票数值不同，详情页给【计算依据】\n"
                + "· 新增 TradePlan：用近14日真实波幅 ATR14、近20日最高/最低、MA5/MA20、20日平均振幅（由 250 根真实日K 算出），回踩买点=0.35×波动并贴 MA5 支撑，止损=1.3×波动且不破近20日低/MA20，目标按 2:1 盈亏比并贴前高压力；周期只给止损上限与目标量级\n"
                + "· 第 9/10 策略的可执行方案里固定 +2% 止盈 / -1% 止损 / -6% 离场也改为按本股 ATR 生成；复盘页不再写「下方 1%、-3%、+5%」\n"
                + "· 如实说明：这是波动率自适应规则计算，不是预测模型，也不是毫秒级量化；限价挂单不保证成交、不承诺收益。Backtest 实测结论不变（3 日内给过机会约 91.6%、净赚约 86%、均净为负），没有为改买卖点虚增胜率"));
        s4.addView(logTitle("v2.9  build 20"));
        s4.addView(logBody("· 新增「波段鱼身」识别：用真实日K 序列判断一只票处在鱼头（趋势未确立）/ 鱼身（持续主升段）/ 鱼尾（赶顶衰竭）/ 无明显波段，依据 MA20 斜率、距阶段低点涨幅与已走天数、近20日在 MA20 上方占比、10日回撤、涨放量跌缩量、乖离与短期加速、周线连阳算出 0~100 持续度\n"
                + "· 新增第 10 个选股策略「波段鱼身」：只吃已确立且未赶顶的中段，买入依据写明鱼身第几日/持续度/回撤，执行方案给「回踩 MA5 进、破 MA20 或 -6% 离场、不追单日 >7%、出现乖离>13% 或放量加速按鱼尾处理」\n"
                + "· 新增板块级「持续波段」提示与榜单：按细分赛道汇总鱼身只数/占比/平均持续度/代表股，≥3 只鱼身且占日K覆盖 ≥30% 判为板块级持续行情（类似机器人那种整条赛道一起走），点赛道可直接切到该赛道的鱼身股；所有策略下列表卡片都对鱼身股标「鱼身」、鱼尾股标「鱼尾慎入」\n"
                + "· 日K 补齐名单改为「成交额 + 87 赛道轮转配额」，上限 160→300 只，两种行情源都补齐；回测新增第 7 条「鱼身延续」规则，用真实历史日K 给出鱼身信号后的 5/10 日延续率与扣成本净赚，不把形态统计当预测胜率"));
        s4.addView(logTitle("v2.8  build 19"));
        s4.addView(logBody("· 回测口径改成你关心的「当天买能不能赚钱」：买入价=当日开盘时看当日收盘/次日开盘是否高于买入价；买入价=当日收盘（尾盘可成交）时按 +0.5% 限价止盈、最多持 3 日、扣 0.1% 成本算真正净赚比例与平均净收益，旧 5 日上涨概率只作对照\n"
                + "· 自检达标改为「净赚≥90% 且平均净收益为正」，不再用 5 日上涨概率凑数；汇报里明确「次日开盘高于买入价」上限约 40%（隔夜跳空随机性），以及「胜率高但均净为负」的陷阱\n"
                + "· 真实日K 网格实测新增两条规则「强势回踩」「尾盘收阳」（共 6 条），并新增第 9 个选股策略「尾盘确定性」：用真实日K 的实体/上影/MA5·MA20/量能比选票，买入依据与详情页给出可执行方案（尾盘买 → 次日 +2% 止盈 / -1% 止损 / 最多 3 日）\n"
                + "· 实测结论如实写入：3 日内给过高于成本卖出机会约 91.6%、扣成本净赚约 86%、平均净收益 -0.13%，90% 胜率与正收益不可靠调参同时达成；不为达标放宽到无信号或改口径"));
        s4.addView(logTitle("v2.7  build 18"));
        s4.addView(logBody("· 资讯页新增第 4 个页签「科技前沿」：接入 InfoQ、量子位、36氪、Solidot、开源中国、钛媒体 6 个实测当天更新、带发布时间与原文链接的科技/AI 垂直源，新闻源 18 → 24 个\n"
                + "· 该分组与国内/美国/全球互斥，只作浏览；明确不进入消息面信号（NewsSignal）、赛道影响分析（ImpactAnalyzer）与选股打分，避免把 JEPA 真机演示这类纯研究进展当成 A 股可交易利好\n"
                + "· 修正 InfoQ 把北京时间误标成 GMT 的 pubDate（解析前归一为 +0800），否则整源会被判成「未来时间」丢弃；并支持 36氪 www.feed 的 \"yyyy-MM-dd HH:mm:ss +0800\" 时间格式\n"
                + "· 已实测排除：36氪 不带 www 的 /feed 与快讯、机器之心、品玩（返回 HTML）、极客公园（403）、虎嗅（WAF/3MB 截断）、雷锋网（772KB 过重）"));
        s4.addView(logTitle("v2.6  build 17"));
        s4.addView(logBody("· 按同花顺 / 申万主流口径把细分赛道从 46 个扩到 87 个，12 个总体板块全都有细分；资源板块新增动力煤、焦煤与焦炭、煤化工、火电、水电核电、铜铝、黄金、稀土磁材、锂钴镍等细分\n"
                + "· 资讯流与赛道分析改成两级：默认给全部板块的总体情况，点总体板块才展开该板块细分赛道；板块汇总只给细分赛道条数分布，点细分才看完整影响分析\n"
                + "· 资讯筛选支持按总体板块过滤；选股页两级赛道栏共用同一套词典，行业映射与代表股代码同步更新，关键词落位加缓存避免刷新变慢\n"
                + "· 修正设置页更新日志里 v2.4 段落重复显示两次的问题"));
        s4.addView(logTitle("v2.5  build 16"));
        s4.addView(logBody("· 修复备用行情源下「资金潜伏 / 主力抢筹 / 超跌待反弹」一个都选不出：新增真实个股资金流与日K 补齐（5 分钟缓存），三套策略重新可用\n"
                + "· 选股新增排序：默认 / 正序 / 倒序，维度为现价或今日涨幅，本地重排不重复联网\n"
                + "· 新增「长线趋势」策略：用真实日K 聚合周K / 月K，看日线 MA20>MA60、周月连阳、近3月动量与年内回撤，买入依据里逐项列出\n"
                + "· 赛道改两级：先选总体板块（12 个），再选该板块下细分赛道；板块筛选与赛道筛选可叠加\n"
                + "· 回测自检：一次拉日K 评估全部 4 条规则，自动切到最优规则、不达标自动开保守模式（门槛 55→66、剔除追高与消息偏空），并弹汇报列出问题与改进提示；目标胜率 90% 是方向不是承诺\n"
                + "· 连板梯队点股票直接看近 30 日 K 线（蜡烛 + MA5/MA10 + 成交量 + 区间涨跌），不再只跳网页行情\n"
                + "· 全量复查修复：连板K线详情的开/高/低/收统一取最新一根日K"));
        s4.addView(logTitle("v2.4  build 15"));
        s4.addView(logBody("· 首个 GitHub 发布版：仓库 mk101-code/NewsRadar 已公开，版本号提到 2.4 用于验证应用内更新链路\n"
                + "· 打开 App 约每 12 小时自动读 GitHub 最新 Release（带 APK 附件），版本更高即弹窗；下载后校验包名、签名证书与版本号再交系统安装器\n"
                + "· 设置页「应用更新」已预填 mk101-code/NewsRadar，可直接点「检查更新」"));
        s4.addView(logTitle("v2.3  build 14"));
        s4.addView(logBody("· 新增应用内检查更新：设置页填 GitHub「用户名/仓库名」后点「检查更新」，读取最新 Release 的 APK 附件，"
                + "比较版本号，有新版就弹窗提示；每次打开 App 最多约每 12 小时静默检查一次（只提示，不打扰）\n"
                + "· 下载走直连 GitHub 优先，失败自动依次切 3 条公开镜像；下载完成先校验包名、签名证书与版本号"
                + "（签名必须与当前应用一致才放行），再交给系统安装器覆盖安装；首次安装会引导打开「允许安装未知应用」，授权返回后自动继续\n"
                + "· 说明：Android 不支持普通应用静默安装，最后一步仍需在系统弹窗点「安装」；也无需把 APK 传到应用商店\n"
                + "· 新闻源从 7 个扩充到 18 个：中新网 RSS 增开滚动/要闻/社会/文化/健康/教育（国内、财经、国际保留），"
                + "新浪滚动增开科技频道并修正「新浪科技」指向（原指向环球市场），新增华尔街见闻、界面新闻、IT之家、少数派\n"
                + "· 新增源均已实测当天有更新、带发布时间与原文链接；返回 HTML、停更或单次 2MB 的源已排除；抓取并发 4→6 路"));
        s4.addView(logTitle("v2.2  build 13"));
        s4.addView(logBody("· 复盘页新增「盘后 · 明日高看一眼」：收盘后首次打开自动生成，给出 4 个板块及其依据、"
                + "代表 ETF 与代表个股，按自然日缓存，点「生成/刷新」可重算\n"
                + "· 建立 12 个板块 / 32 只行业主题 ETF 池：新浪快照取当日涨跌与成交额，新浪·腾讯日K 取 5/20 日动量与量能比，"
                + "盘中量能按交易时间进度折算，避免把未走完的量误判成缩量\n"
                + "· 板块综合评分五要素：ETF 动能(相对宽基超额/动量)、量能、赛道新闻情绪、成分股表现、量化检验通过赛道；"
                + "再扣追高、过热、缩量上涨、消息偏空等风险分，每张卡片列出分项得分\n"
                + "· 不硬凑：分数按实际可用维度归一化，要素完整度、日K 成功数、达标数量全部写明；"
                + "低于门槛的板块标注「仅相对占优」，基础行情源缺失资金字段时标注「字段缺失」而不当利空\n"
                + "· 数据源优先走实测稳定的新浪/腾讯节点，日K 主备双源加一轮重试，单只 ETF 失败不影响榜单"));
        s4.addView(logTitle("v2.1  build 12"));
        s4.addView(logBody("· 选股拉取失败修复：东财节点不可达时整源切换新浪财经全市场（5583 只沪深京 A 股），"
                + "日 K 依次回退腾讯/新浪；状态行标明数据源与完整/基础字段模式\n"
                + "· 分类从 16 个行业升级为板块→细分赛道（半导体→半导体设备/材料/先进封装/光模块等 48 个赛道），"
                + "资讯筛选、赛道分析、选股共用一套词典，结果落到具体 A 股个股\n"
                + "· 消息面真正进入选股算法：新闻按赛道聚合偏多偏空，参与打分、过滤与排序；新增「消息驱动」策略\n"
                + "· 新增因子量化检验：赛道/事件/生肖年主题必须用真实日 K 跑事件研究，样本≥20、5日胜率≥52%、"
                + "平均收益>0.4% 才准影响选股；未通过或样本不足只展示不加分，不硬凑\n"
                + "· 每张卡片旁边给出一句话买入依据（赛道、消息强度、检验胜率、量价证据），详情页展示完整依据\n"
                + "· 选股页新增赛道筛选栏与「检验因子」按钮，每天首次进入自动检验一次并缓存\n"
                + "· 新增「捕捉」开关：交易时段 10 秒轮询轻量活跃榜并与上次快照差分，识别新晋拉升/加速/资金加速/跳水，"
                + "跳水的票剔除、其余异动加分并写入买入依据；公开行情为几秒级快照，非交易所毫秒级行情"));
        s4.addView(logTitle("v2.0  build 11"));
        s4.addView(logBody("· 彻底移除安装包内置示例新闻：所有新闻、行情、涨停池、日K、公告均联网实时获取，不再有离线种子充数\n"
                + "· 新闻只采用有发布时间且 90 天内的内容，未来时间/过期源自动剔除；逐源显示抓取条数与最新时间\n"
                + "· 移除已停更的人民网 RSS（最新内容停在 2025-06），换成持续更新的中新网国内/财经/国际、新浪要闻/财经/证券/科技\n"
                + "· 状态行明确标注「已联网 / 缓存于 / 尚未联网成功」及最后成功时间；全部源失败时不覆盖缓存、不刷新更新时间\n"
                + "· 首页前台每 10 分钟自动联网更新，离开页面立即停止；网络失败保留上次真实缓存并提示\n"
                + "· 全市场行情改用按代码稳定排序翻页并去重，避免盘中涨跌幅变化导致漏股/重复；补齐接口公开令牌\n"
                + "· 行情分页失败时不展示不完整结果，保留上次完整数据；行情节点支持多域名回退\n"
                + "· 连板页区分「接口失败」与「真实为空」：跌停池/昨日涨停池失败不再误判为无跌停、新热点，状态行显示拉取时间"));
        s4.addView(logTitle("v1.9  build 10"));
        s4.addView(logBody("· 卡片「国外」标签统一为「中外结合」,行业分析页地域分布合并,标签颜色一致\n"
                + "· 修复「关闭自动刷新后冷启动仍联网」:关闭后只显示本地缓存,点「刷新」才联网\n"
                + "· 切换时间窗口(30/60/90 天)不再强制重新抓取,缓存固定保留 90 天\n"
                + "· 复盘页空记录不再写入缓存,避免当天新增记录后仍显示空态\n"
                + "· 个股详情市盈率缺失显示「-」不再误标「亏损」,与卡片标注一致\n"
                + "· 点「参照胜率」跳到回测页并自动开始回测,少点一次\n"
                + "· 连板页回看历史日期遇休市自动回退到有数据的交易日;空态显示具体日期而非「今天」\n"
                + "· 空态提示「下拉刷新」改为「点刷新」(列表本无下拉手势)"));
        s4.addView(logTitle("v1.8  build 9"));
        s4.addView(logBody("· 资讯分类页签简化为三个:国内 / 美国 / 全球\n"
                + "· 「国内」只看中国新闻,「美国」只看美国新闻,「全球」= 不过滤、全部新闻都显示(默认)\n"
                + "· 原「国外·美国」「中外结合」不再单独设页签,国外与中外结合新闻并入「全球」,卡片上仍保留地域标签"));
        s4.addView(logTitle("v1.7  build 8"));
        s4.addView(logBody("· 修正行情「失败页」误报:第一页不再被算成丢失,数据完整时不会误弹提示\n"
                + "· 复盘结果按天缓存,反复切换复盘页不再重复拉几百只日 K;「重新复盘」可强制重算\n"
                + "· 连板页「刷新」改为真正可点的按钮,日期回看移到独立工具行\n"
                + "· 界面整理:切到行业分析/回测/复盘页时隐藏无关控件,资讯卡片属性合并成一行,统一导航与间距\n"
                + "· 无网络时直接给出提示不再空转;拉取前用已声明的网络状态权限做判断\n"
                + "· 假期回溯放宽到 20 个工作日;原子写降级路径不再先删原文件;清理缓存时一并删除临时文件\n"
                + "· 公告扫描结果集合改为线程安全,公告接口补一次重试;关闭明文流量"));
        s4.addView(logTitle("v1.6  build 7"));
        s4.addView(logBody("· 复盘改用不复权日 K 核对,与记录价口径一致;周末/节假日记录也能对齐交易日\n"
                + "· 复盘覆盖全部记录涉及的股票(最多 300 只),不再只算前 40 只\n"
                + "· 减持公告校验 120 天发布日期并翻 2 页,避免把多年前公告标成「近期减持」\n"
                + "· 板块延续性自动回溯节假日,取到最近真实交易日;连板页自动回退并支持查看前一日\n"
                + "· 回测盈亏比改为逐笔真实「均盈/均亏」;复盘「最稳组合」要求至少 10 笔到期\n"
                + "· 新闻缓存固定保留 90 天,切换 30 天窗口不再永久删掉长窗口历史\n"
                + "· 涨跌停过滤按主板/双创/北交所区分,亏损与 PE 缺失分别标注\n"
                + "· 支持北交所行情链接;自动刷新改为交易时段每 60 秒一次;设置页可清空复盘记录\n"
                + "· 本地文件改为原子写入;行情与板块接口加重试和域名整批切换;RSS 按源编码解析"));
        s4.addView(logTitle("v1.5  build 6"));
        s4.addView(logBody("· 新增「连板」页:底部导航第四项,进去就是当天的涨停连板梯队\n"
                + "· 红榜按 5板以上 / 4板 / 3板 / 2板 / 首板 分组,每只显示封单金额、首封时间、炸板次数、所属板块、"
                + "近几日涨停统计,点卡片直接跳东财行情页\n"
                + "· 板块带动:按涨停股所属行业聚合,看每个板块几只涨停、最高几板、板块涨跌幅与上涨家数占比,"
                + "自动判定 带动强 / 有跟随 / 略跟随 / 独苗 / 没带动\n"
                + "· 绿榜(跌停连跌):按连续跌停天数分组,显示开板次数,看有没有资金在撬\n"
                + "· 顶部一行情绪指标:涨停数、跌停数、2板以上只数、最高板、多空情绪判断\n"
                + "· 数据来自东方财富涨停池/跌停池公开接口,打开即刷新"));
        s4.addView(logTitle("v1.4  build 5"));
        s4.addView(logBody("· 新增「复盘」页:每次刷新自动记录当前策略前 8 只,到期用日 K 核对涨跌,算它自己的胜率\n"
                + "· 复盘支持按策略、按持有周期分别统计,并给出优化建议\n"
                + "· 选股增加持有周期:短线 3日 / 波段 10日 / 中线 20日,影响排序与买卖参考\n"
                + "· 个股详情给出买点、止损、目标价位\n"
                + "· 增加基本面与公告风险:亏损、净利润同比大幅下滑、近 120 天减持公告 / 减持计划\n"
                + "· 卡片上直接用红字标出负面提示\n"
                + "· 行情字段补充净利润、净利润同比、ROE(f45/f46/f37)"));
        s4.addView(logTitle("v1.3  build 4"));
        s4.addView(logBody("· 新增「资金潜伏」策略:超大单/主力净流入为正、股价横着不动,找偷偷进场的资金\n"
                + "· 行情字段增加超大单净流入与净占比(f66/f69),评分用得更细\n"
                + "· 选股页顶部直接显示当前策略参照规则的历史胜率(5日/次日,按天缓存)\n"
                + "· 列表卡片精简为两行:名称价格 + 评分/方向/资金,详细指标收进点开页\n"
                + "· 亏损股评分封顶 55,不给看多结论\n"
                + "· 无需注册登录,不采集任何账号与设备信息"));
        s4.addView(logTitle("v1.2  build 3"));
        s4.addView(logBody("· 新增「选股」页:全市场实时快照(约 5500 只),本地评分排序\n"
                + "· 五套策略:综合评分、主力抢筹、放量领涨、低估值蓝筹、超跌待反弹\n"
                + "· 每只股票给出评分、判定依据和方向提示(偏多/中性/偏空),点开看完整指标\n"
                + "· 新增回测页:四条量价规则在历史 K 线上的次日/5日/10日上涨概率与平均收益\n"
                + "· 支持 15 秒自动刷新与手动刷新,行情来自东方财富公开接口\n"
                + "· 设置页补充行情来源与选股免责说明"));
        s4.addView(logTitle("v1.1  build 2"));
        s4.addView(logBody("· 新增设置页:缓存管理、时间窗口、自动刷新开关\n"
                + "· 新增本页更新日志与免责声明\n"
                + "· 移除失效的新浪「国内」频道(返回的是 2024 年旧稿)\n"
                + "· 新浪财经与证券改为每源抓 3 页,单次可多拿约 12 小时新闻\n"
                + "· 列表改为视图复用,长列表滚动更省内存\n"
                + "· 时间窗口与刷新偏好改为本地保存,重启不再重置\n"
                + "· 修复详情弹窗内容过长时被裁切的问题"));
        s4.addView(logTitle("v1.0  build 1"));
        s4.addView(logBody("· 首个版本:多源抓取、中国/美国/中外结合分类、16 个行业标签、"
                + "政策·经济·预测标记、行业影响分析；当时含离线种子数据（v2.0 已移除）"));
        box.addView(s4);

        sc.addView(box);
        root.addView(sc, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        return root;
    }

    // ---------- 应用更新

    private String saveRepo() {
        String raw = repoEdit == null ? "" : repoEdit.getText().toString();
        String repo = Updater.normalizeRepo(raw);
        if (!repo.isEmpty()) Prefs.setUpdateRepo(this, repo);
        return repo;
    }

    private void setUpdateState(String s, boolean warn) {
        if (updateState == null) return;
        updateState.setText(s);
        updateState.setTextColor(warn ? Ui.WARN : Ui.BODY);
    }

    private void startCheck() {
        if (checking) return;
        final String repo = saveRepo();
        if (repo.isEmpty()) {
            setUpdateState("请先填写 GitHub 仓库，格式：用户名/仓库名（例如 yourname/NewsRadar）。"
                    + "仓库可以是公开的，Release 里把 APK 作为附件上传即可被检测到。", true);
            return;
        }
        if (repoEdit != null && !repo.equals(repoEdit.getText().toString())) repoEdit.setText(repo);
        if (!Util.isNetworkAvailable(this)) {
            setUpdateState("当前没有可用网络，检查更新需要联网访问 api.github.com。", true);
            return;
        }
        checking = true;
        setUpdateState("正在向 api.github.com 检查最新 Release…", false);
        final String cur = VERSION;
        new Thread(new Runnable() {
            @Override
            public void run() {
                final Updater.Release r = Updater.check(repo, cur);
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        checking = false;
                        if (isFinishing()) return;
                        if (!r.ok) {
                            setUpdateState("检查失败：" + r.error
                                    + "\n若当前网络访问不了 GitHub，可点「Release 页」用浏览器或代理打开后手动下载安装。", true);
                            return;
                        }
                        Prefs.setUpdateLastCheck(SettingsActivity.this, System.currentTimeMillis());
                        if (r.newer) {
                            setUpdateState("发现新版本 " + r.tag + "（当前 v" + cur
                                    + (r.size > 0 ? "，新版 APK " + Updater.human(r.size) : "") + "）", false);
                            Updater.showUpdateDialog(SettingsActivity.this, r);
                        } else {
                            setUpdateState("已是最新版本 v" + cur + "（GitHub 最新 Release："
                                    + r.tag + (r.size > 0 ? "，" + Updater.human(r.size) : "") + "）", false);
                        }
                    }
                });
            }
        }, "update-check-manual").start();
    }

    private TextView accentBtn(String s) {
        TextView t = Ui.tv(this, s, 13f, 0xFFFFFFFF, true);
        t.setBackground(Ui.round(Ui.ACCENT, 10f, this));
        t.setPadding(d(16), d(9), d(16), d(9));
        return t;
    }

    private TextView plainBtn(String s) {
        TextView t = Ui.tv(this, s, 13f, Ui.MUTED, false);
        t.setBackground(Ui.roundStroke(Ui.CARD, Ui.LINE, 10f, this));
        t.setPadding(d(14), d(9), d(14), d(9));
        return t;
    }

    private void styleWindows() {        int cur = Prefs.window(this);
        for (int i = 0; i < winChips.length; i++) {
            if (winChips[i] == null) continue;
            boolean on = winValues[i] == cur;
            winChips[i].setTextColor(on ? Ui.ACCENT : 0xFFB9C6DA);
            winChips[i].setBackground(Ui.round(on ? 0xFF17243B : Ui.CARD, 12f, this));
        }
    }

    private String apkSize() {
        try {
            File apk = new File(getApplicationInfo().sourceDir);
            return String.format(Locale.US, "%.0f KB", apk.length() / 1024.0);
        } catch (Exception e) {
            return "约 0.1 MB";
        }
    }

    private String cacheSummary() {
        File f = new File(getFilesDir(), "news_cache.json");
        if (!f.exists()) {
            return "空（尚未联网缓存）";
        }
        long kb = Math.max(1, f.length() / 1024);
        String tm = new SimpleDateFormat("MM-dd HH:mm", Locale.CHINA)
                .format(new Date(f.lastModified()));
        return kb + " KB · " + tm + " 更新";
    }

    private void confirmClear() {
        new AlertDialog.Builder(this)
                .setTitle("清空本地缓存?")
                .setMessage("只删除本机缓存的历史新闻,不影响设置与复盘记录。清空后回到首页会重新联网抓取。")
                .setPositiveButton("清空", (d, w) -> {
                    File f = new File(getFilesDir(), "news_cache.json");
                    boolean ok = !f.exists() || f.delete();
                    new File(getFilesDir(), "news_cache.json.tmp").delete();  // 原子写残留
                    Prefs.setLastUpdate(this, 0L);
                    if (cacheValue != null) cacheValue.setText(cacheSummary());
                    Toast.makeText(this, ok ? "已清空" : "删除失败,请稍后重试", Toast.LENGTH_SHORT).show();
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void confirmClearTrack() {
        new AlertDialog.Builder(this)
                .setTitle("清空复盘记录?")
                .setMessage("会删除本机全部选股复盘记录(track.json)、参照胜率缓存和当天复盘结果,此操作不可恢复。")
                .setPositiveButton("清空", (d, w) -> {
                    File f = new File(getFilesDir(), "track.json");
                    boolean ok = !f.exists() || f.delete();
                    new File(getFilesDir(), "track.json.tmp").delete();
                    new File(getFilesDir(), "review_cache.txt").delete();
                    android.content.SharedPreferences.Editor ed =
                            getSharedPreferences(Prefs.fileName(), MODE_PRIVATE).edit();
                    java.util.Map<String, ?> all = getSharedPreferences(
                            Prefs.fileName(), MODE_PRIVATE).getAll();
                    for (String k : all.keySet()) {
                        if (k.startsWith("win_")) ed.remove(k);
                    }
                    ed.apply();
                    Toast.makeText(this, ok ? "复盘记录已清空" : "删除失败,请稍后重试",
                            Toast.LENGTH_SHORT).show();
                })
                .setNegativeButton("取消", null)
                .show();
    }

    // ---------- 小部件 ----------

    private TextView sectionTitle(String s) {
        TextView t = Ui.tv(this, s, 12f, Ui.DIM, true);
        t.setPadding(d(4), d(18), 0, d(8));
        t.setLetterSpacing(0.06f);
        return t;
    }

    private LinearLayout card() {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        l.setBackground(Ui.round(Ui.CARD, 12f, this));
        l.setPadding(d(14), d(14), d(14), d(14));
        return l;
    }

    private TextView row(LinearLayout parent, String label, String value) {
        LinearLayout r = new LinearLayout(this);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setPadding(0, d(5), 0, d(5));
        TextView l = Ui.tv(this, label, 13f, Ui.SUB, false);
        r.addView(l, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView v = Ui.tv(this, value, 13f, Ui.TEXT, false);
        v.setGravity(Gravity.END);
        r.addView(v);
        parent.addView(r);
        return v;
    }

    private TextView btn(String s) {
        TextView t = Ui.tv(this, s, 13f, 0xFFFF9C9C, true);
        t.setBackground(Ui.roundStroke(0xFF2A1A1A, 0xFF5A2A2A, 10f, this));
        t.setPadding(d(14), d(9), d(14), d(9));
        return t;
    }

    private TextView logTitle(String s) {
        TextView t = Ui.tv(this, s, 13f, Ui.ACCENT, true);
        t.setPadding(0, d(4), 0, d(6));
        t.setTypeface(t.getTypeface(), Typeface.BOLD);
        return t;
    }

    private TextView logBody(String s) {
        TextView t = Ui.tv(this, s, 12f, 0xFFB9C6DA, false);
        t.setLineSpacing(d(5), 1f);
        t.setPadding(0, 0, 0, d(14));
        return t;
    }

    private int d(float v) {
        return Ui.dp(this, v);
    }
}
