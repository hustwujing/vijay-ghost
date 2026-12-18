package com.termux.app.mobile.desktop;

import android.app.Activity;
import android.app.AlertDialog;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

import com.termux.app.mobile.desktop.DesktopRoutePlanner.ProbeResult;
import com.termux.app.mobile.desktop.DesktopRoutePlanner.Route;
import com.termux.app.mobile.desktop.RemoteDesktopTransport.Event;

/** Native controls above the viewer, also available before a page or a frame exists. */
final class DesktopConnectionOverlay extends FrameLayout {
    final ConnectionTipView tip;
    private final LinearLayout panel;
    private final TextView status, retry, details;
    private final ProgressBar spinner;
    private AlertDialog dialog;

    DesktopConnectionOverlay(Activity host, Runnable showDetails) {
        super(host);
        panel = new LinearLayout(host);
        panel.setGravity(Gravity.CENTER);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setBackground(surface(0xf0151f2d));
        panel.setPadding(dp(16), dp(16), dp(16), dp(8));
        LayoutParams card = new LayoutParams(-2, -2, Gravity.CENTER);
        card.setMargins(dp(16), dp(16), dp(16), dp(16));
        addView(panel, card);
        spinner = new ProgressBar(host);
        panel.addView(spinner, dp(28), dp(28));
        status = label("desktop_loading", "");
        status.setTextColor(0xffeff5ff);
        panel.addView(status);
        LinearLayout actions = new LinearLayout(host);
        retry = label("desktop_retry", "重新连接");
        actions.addView(retry);
        TextView stop = label("desktop_stop", "取消连接");
        stop.setOnClickListener(v -> host.finish());
        actions.addView(stop);
        panel.addView(actions);
        panel.setVisibility(GONE);

        details = label("desktop_details", "连接详情");
        details.setBackground(surface(0xe0151f2d));
        details.setOnClickListener(v -> showDetails.run());
        addView(details, new LayoutParams(-2, -2, Gravity.TOP | Gravity.END));
        tip = new ConnectionTipView(host);
        LayoutParams toast = new LayoutParams(-2, -2, Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        toast.topMargin = dp(56);
        addView(tip, toast);
    }

    private int dp(int n) { return Math.round(n * getResources().getDisplayMetrics().density); }

    private GradientDrawable surface(int color) {
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(color);
        bg.setCornerRadius(dp(14));
        return bg;
    }

    private TextView label(String tag, String value) {
        TextView text = new TextView(getContext());
        text.setTag(tag);
        text.setText(value);
        text.setTextColor(0xff86c1ff);
        text.setTextSize(15);
        text.setGravity(Gravity.CENTER);
        text.setPadding(dp(12), dp(8), dp(12), dp(8));
        text.setMinHeight(dp(48));
        return text;
    }

    void show(String message, Runnable reconnect) {
        status.setText(message);
        spinner.setVisibility(reconnect == null ? VISIBLE : GONE);
        retry.setVisibility(reconnect == null ? GONE : VISIBLE);
        retry.setOnClickListener(reconnect == null ? null : v -> reconnect.run());
        panel.setVisibility(VISIBLE);
        details.setVisibility(VISIBLE);
    }

    void hide(boolean pageHasDetails) {
        panel.setVisibility(GONE);
        retry.setOnClickListener(null);
        details.setVisibility(pageHasDetails ? GONE : VISIBLE);
    }

    void showDetails(Route route, ProbeResult probe, Event stage, String code, Runnable diagnostics) {
        if (dialog != null && dialog.isShowing()) return;
        String method = route == Route.VNC ? "VNC" : route == Route.WEBRTC ? "WebRTC" : "—";
        String report = "连接方式  " + method + "\n预检  " + (probe == null ? "—" : probe.name())
            + "\n阶段  " + (stage == null ? "SELECTING" : stage.name())
            + "\n错误码  " + (code == null ? "—" : code);
        dialog = new AlertDialog.Builder(getContext()).setTitle("连接详情").setMessage(report)
            .setNeutralButton("诊断日志", (d, i) -> diagnostics.run())
            .setPositiveButton("关闭", null).create();
        dialog.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        dialog.show();
    }

    void close() {
        tip.dismiss();
        if (dialog != null) dialog.dismiss();
        dialog = null;
    }
}
