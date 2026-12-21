package com.termux.app.mobile.desktop;

import android.content.Context;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.SystemClock;
import android.widget.TextView;

/** A transient status label. The desktop underneath always owns focus and touch. */
final class ConnectionTipView extends TextView {
    enum Tip {
        SELECTING("正在选择最佳连接方式…"), LOW_LATENCY("已使用低延迟连接"),
        LOGIN_HELD("已切换至低延迟连接，保留 VNC 登录"),
        UPGRADED("已切换至低延迟连接"), COMPATIBLE("已使用兼容连接"), OPTIMIZING("桌面已登录，正在优化连接…");

        final String text;
        Tip(String text) { this.text = text; }
    }

    static final long DURATION = 2500;
    private final Runnable hide = () -> setVisibility(GONE);
    private Tip last;
    private long expires;

    ConnectionTipView(Context context) {
        super(context);
        setTag("desktop_tip");
        setSaveEnabled(false);
        setClickable(false);
        setFocusable(false);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        setVisibility(GONE);
        setTextSize(14);
        setTextColor(0xffeff5ff);
        int pad = Math.round(10 * getResources().getDisplayMetrics().density);
        setPadding(2 * pad, pad, 2 * pad, pad);
        GradientDrawable background = new GradientDrawable();
        background.setColor(0xf023344a);
        background.setCornerRadius(2 * pad);
        setBackground(background);
    }

    void show(Tip tip, long durationMillis) {
        removeCallbacks(hide);
        last = tip;
        expires = SystemClock.uptimeMillis() + durationMillis;
        setText(tip.text);
        setVisibility(VISIBLE);
        postDelayed(hide, durationMillis);
    }

    void dismiss() {
        removeCallbacks(hide);
        last = null;
        setVisibility(GONE);
    }

    void save(Bundle state) {
        if (last != null) {
            state.putString("desktopTip", last.name());
            state.putLong("desktopTipExpiry", expires);
        }
    }

    void restore(Bundle state) {
        long remaining = state.getLong("desktopTipExpiry") - SystemClock.uptimeMillis();
        for (Tip tip : Tip.values()) {
            if (tip.name().equals(state.getString("desktopTip")) && remaining > 0 && remaining <= DURATION)
                show(tip, remaining);
        }
    }
}
