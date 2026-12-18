package com.termux.app.mobile.runtime;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.KeyguardManager;
import android.os.Build;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.View;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;

import com.termux.app.mobile.desktop.credential.DesktopCredentialController;
import com.termux.app.mobile.desktop.credential.DesktopCredentialStatus;
import com.termux.app.mobile.desktop.credential.DesktopCredentialScope.MacAuth;
import com.termux.app.mobile.shortcut.ConnectionShortcut;

import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/** Passwords are collected in a secure native dialog, never a WebView form. */
final class DesktopCredentialPrompt implements DesktopCredentialController.Prompt, AutoCloseable {
    private final Activity owner;
    private final ConnectionShortcut machine;
    private final boolean control;
    private final MacAuth auth;
    private final boolean switched;
    private AlertDialog dialog;
    private EditText input, account;
    private TextWatcher accountWatcher;
    private String username;

    DesktopCredentialPrompt(Activity owner, ConnectionShortcut machine, boolean control, MacAuth auth) {
        this(owner, machine, control, auth, false);
    }

    DesktopCredentialPrompt(Activity owner, ConnectionShortcut machine, boolean control, MacAuth auth,
                            boolean switched) {
        this.switched = switched;
        this.owner = owner;
        this.machine = machine;
        this.control = control;
        this.auth = auth;
        username = machine.getUser();
    }

    boolean secureDevice() {
        KeyguardManager keyguard = owner.getSystemService(KeyguardManager.class);
        return Build.VERSION.SDK_INT >= 24 && keyguard != null && keyguard.isDeviceSecure();
    }

    String username() { return username; }

    private EditText field(String tag, String hint, boolean password) {
        EditText field = new EditText(owner);
        field.setHint(hint);
        field.setTag(tag);
        field.setSingleLine(true);
        field.setImeOptions((password ? EditorInfo.IME_ACTION_GO : EditorInfo.IME_ACTION_NEXT)
            | EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        field.setInputType(InputType.TYPE_CLASS_TEXT |
            (password ? InputType.TYPE_TEXT_VARIATION_PASSWORD : InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS));
        field.setSaveEnabled(false);
        if (Build.VERSION.SDK_INT >= 26) field.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        return field;
    }

    @Override public void show(DesktopCredentialStatus state, DesktopCredentialController.Entry entry) {
        boolean update = state == DesktopCredentialStatus.NEEDS_UPDATE || state == DesktopCredentialStatus.VALID;
        boolean ard = auth == MacAuth.ARD;
        String label = ard ? "Mac 登录密码" : auth == MacAuth.VNC ? "独立 VNC 密码" : "桌面连接密码";
        LinearLayout box = new LinearLayout(owner);
        box.setOrientation(LinearLayout.VERTICAL);
        int pad = (int) (22 * owner.getResources().getDisplayMetrics().density);
        box.setPadding(pad, 0, pad, 0);
        input = field("desktop_password", label, true);
        CheckBox save = new CheckBox(owner);
        save.setTag("desktop_save");
        save.setSaveEnabled(false);
        save.setText(update ? "验证成功后更新并安全保存密码" : "验证成功后安全保存" + label);
        boolean canSave = auth == null || (!switched && secureDevice());
        if (Build.VERSION.SDK_INT >= 26) box.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
        save.setEnabled(canSave);
        save.setChecked(update && canSave);
        if (ard) {
            account = field("desktop_user", "Mac 用户名", false);
            account.setText(username);
            accountWatcher = new TextWatcher() {
                @Override public void beforeTextChanged(CharSequence text, int start, int count, int after) {}
                @Override public void onTextChanged(CharSequence text, int start, int before, int count) {}
                @Override public void afterTextChanged(Editable text) {
                    save.setEnabled(canSave && machine.getUser().contentEquals(text));
                    if (!save.isEnabled()) save.setChecked(false);
                }
            };
            account.addTextChangedListener(accountWatcher);
            box.addView(account);
        }
        box.addView(input);
        box.addView(save);

        String reason = state == DesktopCredentialStatus.NEEDS_UPDATE ? "保存的密码已失效，请重新输入。" :
            "请输入新密码，验证成功后才能更新。";
        String message = (update && canSave ? reason + "\n" : "") + "连接 " + machine.getName()
            + "，请输入" + label + "。";
        if (ard) message += "其他账号仅用于本次连接。";
        if (auth == MacAuth.VNC) message += "请勿使用 Mac 登录密码或 Relay 密码。";
        if (switched) message += "\n服务器认证方式已变化，密码仅用于本次连接。";
        if (auth != null) message += secureDevice() ? "\n安全保存或使用已保存的密码前，需要先解锁手机。"
            : "\n请先设置手机锁屏才能安全保存密码。本次可直接连接。";
        dialog = new AlertDialog.Builder(owner)
            .setTitle(control ? "验证密码 · 申请控制" : "验证密码 · 仅查看")
            .setMessage(message).setView(box)
            .setNegativeButton("取消", null)
            .setOnCancelListener(d -> { close(); entry.submit(null, false); })
            .setPositiveButton("连接", null).create();
        dialog.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        dialog.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE);
        dialog.setOnDismissListener(d -> releaseFields());
        dialog.show();
        dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener(v -> dialog.cancel());
        input.setOnEditorActionListener((view, action, event) -> action == EditorInfo.IME_ACTION_GO &&
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick());
        input.requestFocus();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            if (ard) {
                if (!validArd(account.getText()) || account.getText().toString().trim().isEmpty()) {
                    account.setError("请输入 Mac 用户名，最多 63 个 UTF-8 字节。");
                    return;
                }
                username = account.getText().toString().trim();
            }
            if (auth == MacAuth.VNC && !validVnc(input.getText())) {
                input.setError("独立 VNC 密码限 1 至 8 个可打印 ASCII 字符。");
                return;
            }
            if (ard && !validArd(input.getText())) {
                input.setError("请输入 Mac 登录密码，最多 63 个 UTF-8 字节。");
                return;
            }
            if (input.length() == 0 || input.length() > 128) {
                input.setError("请输入连接密码，最多 128 个字符。");
                return;
            }
            boolean requested = save.isEnabled() && save.isChecked() && machine.getUser().equals(username);
            char[] entered = new char[input.length()];
            try {
                input.getText().getChars(0, entered.length, entered, 0);
                close();
                entry.submit(entered, requested);
                entered = null;
            } finally {
                if (entered != null) Arrays.fill(entered, '\0');
            }
        });
    }

    private static boolean validVnc(CharSequence text) {
        if (text.length() == 0 || text.length() > 8) return false;
        for (int i = 0; i < text.length(); i++) {
            if (text.charAt(i) < 32 || text.charAt(i) > 126) return false;
        }
        return true;
    }

    private static boolean validArd(CharSequence text) {
        if (text.length() == 0 || text.length() > 63) return false;
        for (int i = 0; i < text.length(); i++) {
            if (text.charAt(i) == '\0' || text.charAt(i) == '\n' || text.charAt(i) == '\r') return false;
        }
        byte[] bytes = new byte[63];
        try {
            return StandardCharsets.UTF_8.newEncoder().encode(CharBuffer.wrap(text), ByteBuffer.wrap(bytes), true)
                .isUnderflow();
        } finally {
            Arrays.fill(bytes, (byte) 0);
        }
    }

    private void releaseFields() {
        // Replace the editable so neither its backing array nor its undo history
        // remains attached to the dialog after submission or cancellation.
        if (input != null) {
            input.setOnEditorActionListener(null);
            input.setText(null);
            input = null;
        }
        if (account != null) {
            account.removeTextChangedListener(accountWatcher);
            accountWatcher = null;
            account.setText(null);
            account = null;
        }
        if (dialog != null) {
            dialog.setOnCancelListener(null);
            dialog.setOnDismissListener(null);
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(null);
            dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener(null);
            dialog = null;
        }
    }

    @Override public void close() {
        AlertDialog current = dialog;
        releaseFields();
        if (current != null) current.dismiss();
    }
}
