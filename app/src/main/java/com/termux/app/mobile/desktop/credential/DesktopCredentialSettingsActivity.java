package com.termux.app.mobile.desktop.credential;

import com.termux.app.mobile.ui.RelaySheet;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.os.Bundle;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.Toast;

import com.termux.R;
import com.termux.app.mobile.desktop.credential.DesktopCredentialRepository.Diagnosis;
import com.termux.app.mobile.desktop.credential.DesktopCredentialRepository.Recovery;
import com.termux.app.mobile.desktop.credential.DesktopCredentialScope.MacAuth;
import com.termux.app.mobile.desktop.RemoteDesktopActivity;
import com.termux.app.mobile.desktop.DesktopRoutePlanner.Route;
import com.termux.app.mobile.shortcut.ConnectionShortcut;
import com.termux.app.mobile.shortcut.ConnectionShortcutRepository;

import java.util.UUID;
import java.util.function.BooleanSupplier;

import static com.termux.app.mobile.desktop.credential.DesktopCredentialStatus.*;
import static com.termux.app.mobile.desktop.credential.DesktopCredentialType.*;
import static com.termux.app.mobile.ui.RelayUi.*;

/** Metadata only. Password entry and verification belong to the connection Activities. */
public final class DesktopCredentialSettingsActivity extends Activity {
    private DesktopCredentialRepository vault;
    private DesktopCredentialUnlock gate = new DesktopCredentialUnlock();
    private ConnectionShortcut machine;
    private boolean busy;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        prepare(this);
        vault = new DesktopCredentialRepository(this);
    }

    @Override protected void onResume() {
        super.onResume();
        if (busy) return;
        String id = getIntent().getStringExtra("shortcut");
        for (ConnectionShortcut target : new ConnectionShortcutRepository(this).list()) {
            if (target.getType() == ConnectionShortcut.Type.SSH && target.getId().equals(id)) {
                machine = target;
                refresh(() -> true);
                return;
            }
        }
        finish();
    }

    @Override protected void onDestroy() {
        gate.close();
        super.onDestroy();
    }

    private void refresh(BooleanSupplier operation) {
        busy = true;
        DesktopCredentialController.IO.execute(() -> {
            try {
                boolean success = operation.getAsBoolean();
                Diagnosis web = vault.diagnose(DesktopCredentialScope.from(machine, WEBRTC, null));
                Diagnosis ard = vault.diagnose(DesktopCredentialScope.from(machine, MAC_LOGIN, MacAuth.ARD));
                Diagnosis vnc = vault.diagnose(DesktopCredentialScope.from(machine, MAC_LOGIN, MacAuth.VNC));
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    busy = false;
                    if (!success) toast(web.resuming || ard.resuming
                        ? "重置中断，请检查存储空间和手机密钥库，重新认证后继续。"
                        : "操作未完成，请确认密码状态和存储空间后重试。");
                    boolean independent = ard.status == MISSING && vnc.status != MISSING;
                    render(web, independent ? vnc : ard, independent ? MacAuth.VNC : MacAuth.ARD);
                });
            } catch (RuntimeException unavailable) {
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    toast(DesktopCredentialController.Failure.STORAGE.message);
                    finish();
                });
            }
        });
    }

    private void render(Diagnosis web, Diagnosis mac, MacAuth auth) {
        LinearLayout body = column(this);
        body.addView(pageHeader(this, "桌面密码", this::finish));
        space(body, 6);
        body.addView(text(this, machine.getName(), 16, R.color.mr_secondary, false));
        addRow(body, web, null, "低延迟连接密码");
        addRow(body, mac, auth, "Mac 登录 / 屏幕共享密码");
        setContentView(scroll(this, body));
    }

    private void addRow(LinearLayout body, Diagnosis state, MacAuth auth, String label) {
        boolean mac = auth != null;
        boolean secure = DesktopCredentialUnlock.secure(this);
        boolean reset = state.recovery != Recovery.NONE;
        boolean missing = state.status == MISSING;
        String type = state.scope.type().name();
        String status;
        switch (state.status) {
            case VALID: status = "已保存"; break;
            case NEEDS_UPDATE: status = "需要更新"; break;
            case RECOVERY_REQUIRED: status = "需要恢复"; break;
            default: status = "未保存";
        }
        space(body, 16);
        LinearLayout row = card(this);
        row.setTag(type);
        body.addView(row);
        row.addView(text(this, label, 18, R.color.mr_text, true));
        space(row, 8);
        String method = !mac ? "低延迟连接" : missing || reset ? "屏幕共享" :
            auth == MacAuth.VNC ? "独立屏幕共享密码" : "Mac 登录密码";
        int tone = state.unavailable || reset || state.status == NEEDS_UPDATE ? R.color.mr_orange
                : state.status == VALID ? R.color.mr_green : R.color.mr_secondary;
        row.addView(text(this, status + " · " + method, 14, tone, true));
        String hint = missing ? "连接时可选择安全保存密码。" :
            (reset ? "请先重置，再连接并勾选安全保存。" : "连接时输入新密码。") + "验证成功后更新保存的密码。";
        if (state.unavailable) hint = "手机密钥库暂不可用，请稍后重试连接。";
        if (state.recovery == Recovery.SHARED_KEY) {
            hint = (state.resuming ? "重置中断，需重新认证后继续。" : "共享密钥丢失或已失效。")
                + "重置会清除所有机器的此类密码。重新连接并验证成功后可安全保存。";
        }
        if (mac) hint += secure ? "使用前需要解锁手机。" : "请先设置手机锁屏才能保存。仍可手动输入，仅用于本次连接。";
        else if (reset && !secure) hint += "重置前请先设置手机锁屏。";
        space(row, 8);
        row.addView(text(this, hint, 14, R.color.mr_secondary, false));
        space(row, 16);
        if (state.unavailable) {
            Button retry = button(this, "重试连接", true);
            retry.setTag("retry_" + type);
            retry.setOnClickListener(v -> {
                if (!busy) startActivity(RemoteDesktopActivity.intent(this, machine.getId(), false));
            });
            row.addView(retry);
            space(row, 10);
        }
        Button action = button(this, state.resuming ? "继续重置" : reset ? "重置密码记录" : missing ? "连接并设置" : "连接并更新", !state.unavailable);
        action.setTag((reset ? "reset_" : "update_") + type);
        action.setEnabled(secure || (!mac && !reset));
        action.setAlpha(action.isEnabled() ? 1f : .5f);
        action.setOnClickListener(v -> {
            if (busy || !action.isEnabled()) return;
            if (reset) confirmReset(state, label, false);
            else {
                Intent intent = RemoteDesktopActivity.credentialIntent(this, machine.getId(),
                    mac ? Route.VNC : Route.WEBRTC)
                    .putExtra("updateCredential", true);
                if (mac && !missing) intent.putExtra("credentialAuth", auth.name());
                startActivity(intent);
            }
        });
        row.addView(action);
        if (!missing && !reset) {
            space(row, 10);
            Button delete = button(this, "删除", false);
            delete.setTag("delete_" + type);
            delete.setTextColor(color(this,R.color.mr_danger));
            delete.setContentDescription("删除" + label);
            delete.setOnClickListener(v -> {
                if (busy) return;
                Runnable remove = () -> refresh(() -> vault.delete(state));
                if (mac) confirm("删除密码", "删除这台机器的" + method + "？下次连接时需要重新输入。", "删除", remove);
                else remove.run();
            });
            row.addView(delete);
        }
        if (state.advancedReset && secure) {
            space(row, 10);
            Button advanced = button(this, "高级重置此类已保存密码…", false);
            advanced.setTag("advanced_" + type);
            advanced.setOnClickListener(v -> {
                if (!busy) confirmReset(state, label, true);
            });
            row.addView(advanced);
        }
    }

    private void confirmReset(Diagnosis state, String label, boolean advanced) {
        String warning = advanced
            ? "密钥可能只是暂时无法读取，请优先重试连接。继续将清除所有机器的" + label + "及其共享密钥。"
            : state.recovery == Recovery.SHARED_KEY
            ? "共享密钥不可用。将清除所有机器的" + label + "及其共享密钥。"
            : "将删除这台机器的" + label + "记录。";
        confirm("重置密码记录", warning + "此操作无法撤销。需要解锁手机确认。", "继续重置", () -> {
            busy = true;
            String id = UUID.randomUUID().toString().replace("-", "");
            gate.begin(this, id, (session, failure) -> {
                if (failure != null) {
                    busy = false;
                    if (failure != DesktopCredentialUnlock.Failure.CANCELLED) toast("手机认证失败，未重置密码。");
                    return;
                }
                refresh(() -> vault.reset(this, id, session, state, advanced));
            });
        });
    }

    private void confirm(String title, String warning, String action, Runnable operation) {
        AlertDialog dialog = new RelaySheet(this).destructive().setTitle(title).setMessage(warning)
            .setNegativeButton("取消", null).setPositiveButton(action, (d, which) -> operation.run()).create();
        dialog.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        com.termux.app.mobile.ui.RelayUi.sheet(dialog);
    }

    private void toast(String message) {
        Toast.makeText(this, message, Toast.LENGTH_LONG).show();
    }
}
