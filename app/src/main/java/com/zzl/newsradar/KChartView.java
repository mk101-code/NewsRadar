package com.zzl.newsradar;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.view.View;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** 近 30 日 K 线图：蜡烛 + MA5/MA10 + 成交量 + 高低价与日期标注，涨红跌绿 */
public class KChartView extends View {

    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private List<KBar> bars = new ArrayList<>();
    private String title = "";

    public KChartView(Context c) {
        super(c);
        setBackgroundColor(Ui.CARD);
    }

    public void setData(List<KBar> b, String name) {
        bars = b == null ? new ArrayList<KBar>() : new ArrayList<>(b);
        title = name == null ? "" : name;
        invalidate();
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        int w = MeasureSpec.getSize(widthMeasureSpec);
        setMeasuredDimension(w, (int) (w * 0.72f));
    }

    @Override
    protected void onDraw(Canvas c) {
        super.onDraw(c);
        int W = getWidth(), H = getHeight();
        float left = dp(36), right = W - dp(8), top = dp(16), bottom = H - dp(20);
        float volTop = bottom - (bottom - top) * 0.26f;
        float priceBottom = volTop - dp(8);

        p.setColor(Ui.LINE);
        p.setStrokeWidth(1);
        for (int i = 0; i <= 3; i++) {
            float y = top + (priceBottom - top) * i / 3f;
            c.drawLine(left, y, right, y, p);
        }
        c.drawLine(left, volTop, right, volTop, p);

        if (bars.isEmpty()) {
            p.setColor(Ui.DIM);
            p.setTextSize(dp(12));
            p.setTextAlign(Paint.Align.CENTER);
            c.drawText("暂无 K 线数据", W / 2f, H / 2f, p);
            return;
        }
        double hi = -1e18, lo = 1e18, maxVol = 0;
        for (KBar b : bars) {
            hi = Math.max(hi, b.high);
            lo = Math.min(lo, b.low);
            maxVol = Math.max(maxVol, b.volume);
        }
        if (hi <= lo) hi = lo + 1;
        double pad = (hi - lo) * 0.06;
        hi += pad;
        lo -= pad;
        float n = bars.size();
        float step = (right - left) / n;
        float bw = Math.max(dp(2), step * 0.62f);

        // 价格 → y
        float[] ys = new float[bars.size()];
        for (int i = 0; i < bars.size(); i++) {
            ys[i] = (float) (priceBottom - (bars.get(i).close - lo) / (hi - lo) * (priceBottom - top));
        }

        // 成交量
        for (int i = 0; i < bars.size(); i++) {
            KBar b = bars.get(i);
            float x = left + step * (i + 0.5f);
            float h = maxVol > 0 ? (float) (b.volume / maxVol * (bottom - volTop - dp(4))) : 0;
            p.setColor(b.close >= b.open ? Ui.UP : Ui.DOWN);
            p.setAlpha(110);
            c.drawRect(x - bw / 2, bottom - h, x + bw / 2, bottom, p);
            p.setAlpha(255);
        }

        // 蜡烛
        for (int i = 0; i < bars.size(); i++) {
            KBar b = bars.get(i);
            boolean up = b.close >= b.open;
            p.setColor(up ? Ui.UP : Ui.DOWN);
            p.setStrokeWidth(dp(1));
            float x = left + step * (i + 0.5f);
            float yh = (float) (priceBottom - (b.high - lo) / (hi - lo) * (priceBottom - top));
            float yl = (float) (priceBottom - (b.low - lo) / (hi - lo) * (priceBottom - top));
            c.drawLine(x, yh, x, yl, p);
            float yo = (float) (priceBottom - (b.open - lo) / (hi - lo) * (priceBottom - top));
            float yc = ys[i];
            float t = Math.min(yo, yc);
            float bh = Math.max(dp(1), Math.abs(yc - yo));
            c.drawRect(x - bw / 2, t, x + bw / 2, t + bh, p);
        }

        // MA5 / MA10
        drawMa(c, 5, left, step, top, priceBottom, lo, hi, 0xFFFFD27A);
        drawMa(c, 10, left, step, top, priceBottom, lo, hi, 0xFF7DB4FF);

        // 文字标注
        p.setTextSize(dp(9));
        p.setTextAlign(Paint.Align.RIGHT);
        p.setColor(Ui.SUB);
        c.drawText(String.format(Locale.US, "%.2f", hi), left - dp(3), top + dp(9), p);
        c.drawText(String.format(Locale.US, "%.2f", lo), left - dp(3), priceBottom, p);
        p.setTextAlign(Paint.Align.LEFT);
        p.setColor(Ui.TEXT);
        double last = bars.get(bars.size() - 1).close;
        double first = bars.get(0).close;
        double chg = first > 0 ? (last / first - 1) * 100 : 0;
        p.setColor(chg >= 0 ? Ui.UP : Ui.DOWN);
        c.drawText(String.format(Locale.US, "%s  近%d日 %+.2f%%", title, bars.size(), chg),
                left + dp(2), top - dp(3), p);
        p.setColor(Ui.DIM);
        p.setTextAlign(Paint.Align.LEFT);
        if (!bars.get(0).date.isEmpty()) c.drawText(bars.get(0).date.substring(5), left, H - dp(6), p);
        p.setTextAlign(Paint.Align.RIGHT);
        c.drawText(bars.get(bars.size() - 1).date.substring(5), right, H - dp(6), p);
        p.setTextAlign(Paint.Align.CENTER);
        c.drawText("MA5 ─  MA10 ─  量", W / 2f, H - dp(6), p);
        p.setColor(Color.TRANSPARENT);
    }

    private void drawMa(Canvas c, int len, float left, float step, float top, float bottom,
                        double lo, double hi, int color) {
        if (bars.size() < len) return;
        p.setColor(color);
        p.setStrokeWidth(dp(1.3f));
        p.setStyle(Paint.Style.STROKE);
        float prevX = 0, prevY = 0;
        boolean first = true;
        for (int i = 0; i < bars.size(); i++) {
            if (i + 1 < len) continue;
            double s = 0;
            for (int k = i - len + 1; k <= i; k++) s += bars.get(k).close;
            double v = s / len;
            float x = left + step * (i + 0.5f);
            float y = (float) (bottom - (v - lo) / (hi - lo) * (bottom - top));
            if (!first) c.drawLine(prevX, prevY, x, y, p);
            prevX = x;
            prevY = y;
            first = false;
        }
        p.setStyle(Paint.Style.FILL);
    }

    private float dp(float v) {
        return Ui.dp(getContext(), v);
    }
}
