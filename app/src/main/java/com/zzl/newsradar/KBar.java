package com.zzl.newsradar;

/** 一根日 K 线 */
public class KBar {
    public String date = "";
    public double open, close, high, low;
    public double volume;   // 手
    public double amount;   // 元
    public double amplitude;

    public boolean up() {
        return close > open;
    }

    public double chgPct() {
        return open > 0 ? (close - open) / open * 100.0 : 0;
    }
}
