package com.termux.app.mobile.desktop;

import com.termux.app.mobile.ui.RelaySheet;

import android.app.Activity;
import android.app.AlertDialog;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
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
        // MATCH_PARENT children do not contribute to a vertical wrap-content
        // panel's intrinsic width. Otherwise the spinner alone sets it to 28dp.
        panel.addView(status, LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
        LinearLayout actions = new LinearLayout(host);
        retry = label("desktop_retry", "重新连接");
        actions.addView(retry);
        TextView stop = label("desktop_stop", "取消连接");
        stop.setOnClickListener(v -> host.finish());
        actions.addView(stop);
        panel.addView(actions, LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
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

    @Override protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
        super.onLayout(changed, left, top, right, bottom);
        // On a short landscape screen the optional route tip can cover the card.
        if (panel.getVisibility() == VISIBLE && tip.getVisibility() == VISIBLE &&
                tip.getBottom() + dp(8) > panel.getTop()) tip.dismiss();
    }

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

    static String reason(ProbeResult probe) {
        if (probe == null) return "";
        switch (probe) {
            case LOCKED: case LOGIN_WINDOW: return "请先解锁 Mac，再检查低延迟连接。";
            case PERMISSION_UNAVAILABLE: return "请检查 Mac 录屏、辅助功能和控制权限。";
            case CLIENT_UNAVAILABLE: case RUNTIME_UNAVAILABLE: return "请在 Mac 启动或更新远程桌面客户端。";
            case TIMEOUT: return "低延迟连接预检超时。";
            case UNAVAILABLE: return "未能新建到 Mac 的检查连接。";
            case SSH_KEY_REJECTED: return "请检查手机登录密钥的授权。";
            case HOST_KEY_REJECTED: return "请核对 Mac 主机身份。";
            case UPDATE_REQUIRED: return "请更新手机和 Mac 客户端。";
            case CANCELLED: return "已取消预检。";
            default: return "";
        }
    }

    private CharSequence diagnosticText(String advice, String report) {
        android.text.SpannableStringBuilder result = new android.text.SpannableStringBuilder();
        if (!advice.trim().isEmpty()) result.append(advice.trim()).append("\n\n");
        for (String line : report.split("\n")) {
            int start = result.length();
            result.append(line).append("\n");
            int split = line.indexOf("  ");
            if (split > 0) {
                result.setSpan(new android.text.style.StyleSpan(android.graphics.Typeface.BOLD),
                    start, start + split, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            }
        }
        return result;
    }

    void showDetails(Route route, ProbeResult probe, String timings, Event stage, String code, boolean keepingLogin, Runnable diagnostics, Runnable upgrade) {
        if (dialog != null && dialog.isShowing()) return;
        String method = route == Route.VNC ? "VNC" : route == Route.WEBRTC ? "WebRTC" : "—";
        String report = "连接方式  " + method + "\n预检  " + (probe == null ? "—" : probe.name())
            + (timings == null ? "" : "\n" + timings)
            + "\n阶段  " + (stage == null ? "SELECTING" : stage.name())
            + (route == Route.VNC && stage == Event.LIVE && code != null
                ? "\n上次低延迟连接错误  " + code
                : "\n错误码  " + (code == null ? "—" : code));
        if(getContext() instanceof RemoteDesktopActivity)
            report+="\n\n"+((RemoteDesktopActivity)getContext()).healthReport();
        String advice = reason(probe);
        if (keepingLogin) advice = "画面与操作均使用 WebRTC。为避免切换时 Mac 自动锁屏，本次会话保留 VNC 登录连接。退出时同时关闭，Mac 可能自动锁屏。";
        if (code != null && code.startsWith("PREPARE_")) {
            for (DesktopProgress.Step step : DesktopProgress.Step.values()) {
                if (code.equals("PREPARE_" + step.name() + "_TIMEOUT"))
                    advice = "低延迟连接在「" + step.label + "」阶段超时，仍可使用当前桌面。";
            }
        }
        if ("INPUT_TRANSFER_TIMEOUT".equals(code)) advice="输入交接超时，已恢复兼容连接。";
        if (route == Route.VNC && stage == Event.LIVE &&
                ("HANDOFF_MEDIA_FAILED".equals(code) || "MEDIA".equals(code) || "ICE_DIRECT_FAILED".equals(code)))
            advice = "兼容连接仍可使用。低延迟媒体连接未建立，请检查手机与 Mac 所在网络是否允许两端直接通信。";
        if ("DEVICE_PROOF_REJECTED".equals(code)) advice="设备验证未完成，请检查设备授权和连接记录。";
        if (route == Route.VNC && stage == Event.LIVE &&
                (probe == ProbeResult.UNAVAILABLE || probe == ProbeResult.TIMEOUT))
            advice += upgrade == null ? "\n当前桌面仍可使用。" : "\n当前桌面仍可使用，可点「检查低延迟连接」重试。";
        if (route == Route.VNC) advice += "\n兼容连接无法确认隐私遮罩，现场可能看到桌面。";
        AlertDialog.Builder builder = new RelaySheet(getContext()).setTitle("连接详情")
            .setMessage(diagnosticText(advice, report))
            .setNeutralButton("诊断日志", (d, i) -> diagnostics.run())
            .setPositiveButton("关闭", null);
        if (upgrade != null) builder.setNegativeButton("检查低延迟连接", (d,i)->upgrade.run());
        dialog = builder.create();
        com.termux.app.mobile.ui.RelayUi.sheet(dialog);
    }

    void close() {
        tip.dismiss();
        if (dialog != null) dialog.dismiss();
        dialog = null;
    }
}
