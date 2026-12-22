package com.termux.app.mobile.desktop.credential;

import com.termux.app.mobile.ui.RelaySheet;

import android.app.Activity;
import android.app.AlertDialog;
import android.view.WindowManager;
import android.widget.Toast;

import com.termux.app.mobile.desktop.credential.DesktopCredentialRepository.Diagnosis;
import com.termux.app.mobile.shortcut.ConnectionShortcut;
import com.termux.app.mobile.shortcut.ConnectionShortcutRepository;

import java.util.List;
import java.util.UUID;

/** One machine edit. The warning covers the original scopes, each with its own unlock. */
public final class DesktopCredentialEdit {
    private final Activity owner;
    private final DesktopCredentialUnlock gate;
    private final ConnectionShortcutRepository machines;
    private final DesktopCredentialRepository vault;
    private final AlertDialog form;
    private final Runnable saved;
    private ConnectionShortcut before, after;
    private List<Diagnosis> resets;
    private int completed;
    private AlertDialog warningDialog;
    // Each submit owns a distinct generation. The UI revokes it when the form changes.
    private volatile boolean cancelled;

    public DesktopCredentialEdit(Activity owner, DesktopCredentialUnlock gate, DesktopCredentialRepository vault,
                                 ConnectionShortcutRepository machines, AlertDialog form, Runnable saved) {
        this.owner = owner;
        this.gate = gate;
        this.machines = machines;
        this.form = form;
        this.saved = saved;
        this.vault = vault;
    }

    public void save(ConnectionShortcut old, ConnectionShortcut updated) {
        before = old;
        after = updated;
        form.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(false);
        DesktopCredentialController.IO.execute(() -> {
            if (cancelled) return;
            try {
                List<Diagnosis> changes = vault.protectedChanges(old, updated);
                owner.runOnUiThread(() -> preflight(changes));
            } catch (RuntimeException unavailable) {
                owner.runOnUiThread(() -> abort("密码状态无法读取，机器未保存。"));
            }
        });
    }

    public boolean owns(AlertDialog dialog) { return dialog == form; }

    public void pause() {
        if (!gate.awaitingDeviceCredential()) cancel();
    }

    public void cancel() {
        if (cancelled) return;
        cancelled = true;
        if (warningDialog != null) warningDialog.dismiss();
        gate.close();
        if (form.isShowing()) form.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(true);
    }

    private void preflight(List<Diagnosis> changes) {
        if (!active()) return;
        resets = changes;
        if (resets.isEmpty()) {
            commit();
            return;
        }
        if (!DesktopCredentialUnlock.secure(owner)) {
            abort("请先设置手机锁屏，再验证身份并清理密码。机器未保存。");
            return;
        }
        StringBuilder warning = new StringBuilder("修改机器前需重置以下密码。此操作无法撤销。");
        for (Diagnosis state : resets) {
            boolean shared = state.recovery == DesktopCredentialRepository.Recovery.SHARED_KEY;
            warning.append(shared ? "\n清除所有机器的" : "\n删除这台机器的")
                .append(state.scope.type() == DesktopCredentialType.WEBRTC ? "低延迟连接密码" : "Mac 登录 / 屏幕共享密码")
                .append(shared ? "和共享密钥。" : "记录。");
        }
        warning.append("\n每项都需解锁手机。即使之后取消或保存失败，已重置的密码仍需重新输入。");
        warningDialog = new RelaySheet(owner).destructive().setTitle("重置密码后修改机器")
            .setMessage(warning).setNegativeButton("取消", (d, which) -> cancel()).setOnCancelListener(d -> cancel())
            .setPositiveButton("继续重置", (d, which) -> {
                if (!active()) return;
                warningDialog = null;
                authorizeNext();
            }).create();
        warningDialog.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        com.termux.app.mobile.ui.RelayUi.sheet(warningDialog);
    }

    private boolean active() {
        return !cancelled && form.isShowing() && !owner.isFinishing() && !owner.isDestroyed();
    }

    private void authorizeNext() {
        if (!active()) return;
        if (completed == resets.size()) {
            commit();
            return;
        }
        Diagnosis current = resets.get(completed);
        String id = UUID.randomUUID().toString().replace("-", "");
        gate.begin(owner, id, (session, failure) -> {
            if (!active()) return;
            if (failure != null) {
                abort("未完成身份验证，机器未保存。");
                return;
            }
            DesktopCredentialController.IO.execute(() -> {
                boolean success;
                try {
                    success = !cancelled && vault.reset(owner, id, session, current);
                } catch (RuntimeException unavailable) {
                    success = false;
                }
                boolean reset = success;
                owner.runOnUiThread(() -> {
                    if (!active()) return;
                    if (!reset) {
                        abort("密码重置未完成，机器未保存。请在管理桌面密码中检查恢复状态。");
                        return;
                    }
                    completed++;
                    authorizeNext();
                });
            });
        });
    }

    private void commit() {
        DesktopCredentialController.IO.execute(() -> {
            if (cancelled) return;
            try {
                boolean cleaned = vault.commitEdit(machines, before, after, () -> !cancelled);
                owner.runOnUiThread(() -> {
                    if (!active()) return;
                    if (!cleaned) toast("机器已保存，旧桌面密码清理失败，请检查存储空间。");
                    saved.run();
                    form.dismiss();
                });
            } catch (RuntimeException unavailable) {
                owner.runOnUiThread(() -> abort("机器未保存，请检查机器信息、密码状态和存储空间。"));
            }
        });
    }

    private void abort(String reason) {
        if (!active()) return;
        cancel();
        toast(reason + (completed == 0 ? "" : "已重置的密码无法恢复，下次连接时请重新输入。"));
    }

    private void toast(String message) {
        Toast.makeText(owner, message, Toast.LENGTH_LONG).show();
    }
}
