package com.zzl.newsradar;

import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.widget.TextView;

/** 纯代码 UI 工具：统一的颜色、间距、圆角、标签与选中态 */
public final class Ui {

    public static final int BG = 0xFF0B0E14;
    public static final int CARD = 0xFF151A23;
    public static final int CARD_HL = 0xFF1C2431;
    public static final int TEXT = 0xFFE6EBF2;
    public static final int SUB = 0xFF8A94A6;
    public static final int DIM = 0xFF5E6A7D;
    public static final int ACCENT = 0xFF4C8DFF;

    // 语义色：涨红跌绿（A 股习惯）
    public static final int UP = 0xFFFF6B6B;
    public static final int DOWN = 0xFF3ED598;
    public static final int WARN = 0xFFFF9C9C;
    public static final int GOOD = 0xFF7DE2A8;
    public static final int BODY = 0xFFC3CBD9;
    public static final int MUTED = 0xFFB9C6DA;
    public static final int SELECT = 0xFF17243B;
    public static final int NAV_BG = 0xFF10141C;
    public static final int LINE = 0xFF202632;

    // 统一间距（dp）
    public static final int PAD = 16;
    public static final int GAP = 8;
    public static final int RADIUS = 12;

    private Ui() {
    }

    public static int dp(Context c, float v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, c.getResources().getDisplayMetrics());
    }

    public static GradientDrawable round(int fill, float radiusDp, Context c) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(fill);
        d.setCornerRadius(dp(c, radiusDp));
        return d;
    }

    public static GradientDrawable roundStroke(int fill, int stroke, float radiusDp, Context c) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(fill);
        d.setCornerRadius(dp(c, radiusDp));
        d.setStroke(Math.max(1, dp(c, 1)), stroke);
        return d;
    }

    public static TextView tv(Context c, CharSequence text, float sp, int color, boolean bold) {
        TextView t = new TextView(c);
        t.setText(text);
        t.setTextSize(sp);
        t.setTextColor(color);
        if (bold) t.setTypeface(t.getTypeface(), Typeface.BOLD);
        return t;
    }

    public static TextView chip(Context c, CharSequence text, int fg, int bg, float radiusDp) {
        TextView t = tv(c, text, 11f, fg, false);
        t.setBackground(round(bg, radiusDp, c));
        t.setPadding(dp(c, 7), dp(c, 3), dp(c, 7), dp(c, 3));
        return t;
    }

    /** 选项 chip 的统一选中/未选中样式 */
    public static void select(TextView t, boolean on, int radiusDp, Context c) {
        t.setTextColor(on ? ACCENT : SUB);
        t.setBackground(round(on ? SELECT : CARD, radiusDp, c));
    }

    /** 底部导航项，统一字号与对齐 */
    public static TextView navItem(Context c, String s) {
        TextView t = tv(c, s, 13f, SUB, false);
        t.setGravity(Gravity.CENTER);
        return t;
    }

    /** 小节标签，用于给密集的筛选区加层级 */
    public static TextView section(Context c, String s) {
        TextView t = tv(c, s, 11f, DIM, true);
        t.setLetterSpacing(0.06f);
        return t;
    }

    /** 统一处理状态栏/导航栏安全区内边距 */
    public static void applyInsets(View v) {
        v.setOnApplyWindowInsetsListener(new View.OnApplyWindowInsetsListener() {
            @Override
            public WindowInsets onApplyWindowInsets(View view, WindowInsets insets) {
                view.setPadding(0, insets.getSystemWindowInsetTop(), 0, insets.getSystemWindowInsetBottom());
                return insets;
            }
        });
    }

    public static int catFg(int cat) {
        switch (cat) {
            case NewsItem.CAT_CHINA:
                return 0xFF7DE2A8;
            case NewsItem.CAT_US:
                return 0xFF8FB8FF;
            case NewsItem.CAT_FOREIGN:  // 与 CAT_MIXED 同显示名「中外结合」，颜色也统一
            case NewsItem.CAT_MIXED:
                return 0xFFFFC978;
            default:
                return 0xFF9AA6B8;
        }
    }

    public static int catBg(int cat) {
        switch (cat) {
            case NewsItem.CAT_CHINA:
                return 0xFF14301F;
            case NewsItem.CAT_US:
                return 0xFF16233D;
            case NewsItem.CAT_FOREIGN:  // 与 CAT_MIXED 同显示名「中外结合」，颜色也统一
            case NewsItem.CAT_MIXED:
                return 0xFF33270F;
            default:
                return 0xFF202632;
        }
    }

    public static TextView catChip(Context c, NewsItem it) {
        return chip(c, it.catName(), catFg(it.cat), catBg(it.cat), 4f);
    }

    public static TextView line(Context c, int color) {
        TextView v = new TextView(c);
        v.setHeight(dp(c, 1));
        v.setBackgroundColor(color);
        return v;
    }

    public static int mix(int a, int b, float t) {
        int ar = Color.red(a), ag = Color.green(a), ab = Color.blue(a);
        int br = Color.red(b), bg = Color.green(b), bb = Color.blue(b);
        return Color.rgb((int) (ar + (br - ar) * t), (int) (ag + (bg - ag) * t), (int) (ab + (bb - ab) * t));
    }

    public static void center(TextView v) {
        v.setGravity(Gravity.CENTER);
    }
}
