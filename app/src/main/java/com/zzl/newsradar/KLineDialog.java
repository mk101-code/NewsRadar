package com.zzl.newsradar;

import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.List;
import java.util.Locale;

/**
 * 近 30 日 K 线的公共入口：连板梯队、选股列表、实时页、阶段分类弹窗都走这里。
 * show() 给独立弹窗，block() 给可内嵌的块（例如个股详情弹窗里「点了就自动出来」）。
 * 数据源用 StockApi.kline 的真实日 K（东财 → 腾讯 → 新浪多源回退），不跳浏览器也能看。
 */
public final class KLineDialog {

    private KLineDialog() {
    }

    /** 点股票直接看近 30 日 K 线（真实日 K 多源回退） */
    public static void show(Context c, String name, String code, String secid, String quoteUrl) {
        LinearLayout box = new LinearLayout(c);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(Ui.dp(c, 14), Ui.dp(c, 10), Ui.dp(c, 14), Ui.dp(c, 8));

        box.addView(block(c, name + "  " + code, secid), new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        LinearLayout btns = new LinearLayout(c);
        btns.setOrientation(LinearLayout.HORIZONTAL);
        btns.setPadding(0, Ui.dp(c, 8), 0, 0);
        TextView open = Ui.chip(c, "打开行情页", Ui.ACCENT, Ui.SELECT, 10f);
        open.setPadding(Ui.dp(c, 10), Ui.dp(c, 6), Ui.dp(c, 10), Ui.dp(c, 6));
        open.setOnClickListener(v -> {
            try {
                c.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(quoteUrl)));
            } catch (Exception e) {
                Toast.makeText(c, "打不开行情页", Toast.LENGTH_SHORT).show();
            }
        });
        btns.addView(open);
        box.addView(btns);

        ScrollView wrap = new ScrollView(c);
        wrap.setVerticalScrollBarEnabled(false);
        wrap.addView(box);
        new AlertDialog.Builder(c)
                .setView(wrap)
                .setPositiveButton("关闭", null)
                .show();
    }

    /**
     * 可内嵌的 K 线块：返回后自己就会在后台拉真实日 K 并填充，不需要再点一次按钮。
     * 标题 / 状态 / 蜡烛+MA5·MA10+量能 / 最新一日 OHLC 与均线说明。
     */
    public static View block(Context c, String titleText, String secid) {
        LinearLayout box = new LinearLayout(c);
        box.setOrientation(LinearLayout.VERTICAL);

        TextView title = Ui.tv(c, titleText + " · 近30日K线", 14f, Ui.TEXT, true);
        box.addView(title);
        final TextView stat = Ui.tv(c, "正在拉取日 K 线…", 10.5f, Ui.DIM, false);
        stat.setPadding(0, Ui.dp(c, 4), 0, Ui.dp(c, 6));
        box.addView(stat);

        final KChartView chart = new KChartView(c);
        box.addView(chart, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        final TextView detail = Ui.tv(c, "", 10.5f, Ui.BODY, false);
        detail.setLineSpacing(Ui.dp(c, 3), 1f);
        detail.setPadding(0, Ui.dp(c, 6), 0, 0);
        box.addView(detail);

        final Handler h = new Handler(Looper.getMainLooper());
        new Thread(new Runnable() {
            @Override
            public void run() {
                final List<KBar> ks = StockApi.kline(secid, 30);
                h.post(new Runnable() {
                    @Override
                    public void run() {
                        if (ks.isEmpty()) {
                            stat.setText("日 K 拉取失败（第三方接口暂不可用），可稍后重试或点「打开行情页」");
                            return;
                        }
                        chart.setData(ks, titleText);
                        KBar f = ks.get(0), l = ks.get(ks.size() - 1);
                        double chg = f.close > 0 ? (l.close / f.close - 1) * 100 : 0;
                        stat.setText(ks.size() + " 根日K · " + f.date + " ~ " + l.date
                                + " · 区间 " + sign(chg) + "% · 现价 "
                                + String.format(Locale.US, "%.2f", l.close));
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
        return box;
    }

    private static String sign(double v) {
        return String.format(Locale.US, "%+.2f", v);
    }
}
