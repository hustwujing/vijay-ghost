package com.termux.app.mobile.phonekey;

import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.os.Bundle;
import android.os.Process;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;

import com.termux.R;
import com.termux.app.mobile.OnboardingState;
import com.termux.app.mobile.OnboardingStateRepository;
import com.termux.app.mobile.runtime.PhoneSshAuthorizer;
import com.termux.app.mobile.runtime.RelayHealthProbe;
import com.termux.shared.termux.TermuxConstants;
import com.termux.shared.android.UserUtils;
import com.termux.app.mobile.ui.RelayUi;
import com.termux.app.mobile.ui.StatusCard;
import java.io.File;
import java.io.FileInputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import java.util.List;
import java.util.UUID;

public final class PhoneKeyManagerActivity extends AppCompatActivity {

    private ManagedPhoneKeyRepository repository;
    private PhoneSshAuthorizer authorizer;
    private Spinner spinner;
    private TextView status;
    private StatusCard channelCard;
    private TextView commandPreview;
    private TextView loginInformation;
    private TextView devices;
    private TextView accessRecords;
    private TextView accessSummary;
    private Button copyInstaller;
    private Spinner computerSystem;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private boolean resumed;
    private boolean hasHealthResult;
    private int generation;
    private final Runnable refresh = () -> checkChannel(false);

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        RelayUi.prepare(this);
        setContentView(buildScreen());
        repository = new ManagedPhoneKeyRepository(this);
        authorizer = new PhoneSshAuthorizer();
        spinner = findViewById(R.id.phone_key_spinner);
        status = findViewById(R.id.phone_key_status);
        findViewById(R.id.phone_key_add).setOnClickListener(view -> showKeyDialog(null));
        findViewById(R.id.phone_key_edit).setOnClickListener(view -> showKeyDialog(repository.selected()));
        findViewById(R.id.phone_key_delete).setOnClickListener(view -> confirmDelete());
        findViewById(R.id.phone_key_copy_command).setOnClickListener(view -> copyLoginCommand());
        spinner.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(AdapterView<?> parent, android.view.View view, int position, long id) {
                Object selected = parent.getItemAtPosition(position);
                if (selected instanceof ManagedPhoneKey) repository.select(((ManagedPhoneKey) selected).getId());
            }
            @Override public void onNothingSelected(AdapterView<?> parent) { }
        });
        render();
    }

    private android.view.View buildScreen() {
        LinearLayout page = RelayUi.column(this);
        page.setBackgroundColor(RelayUi.color(this, R.color.mr_background));
        LinearLayout toolbar = RelayUi.row(this);
        toolbar.setTag("phone_toolbar");
        android.view.View back = RelayUi.iconButton(this, "back", "返回");
        back.setTag("phone_back");
        back.setOnClickListener(view -> finish());
        toolbar.addView(back);
        TextView title = RelayUi.text(this, "访问这台手机", 28, R.color.mr_text, true);
        title.setTag("phone_title");
        toolbar.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
        page.addView(toolbar);
        RelayUi.space(page, 20);

        channelCard = new StatusCard(this, "phone", "手机连接");
        channelCard.setStatus("正在检查连接…", StatusCard.Tone.CHECKING);
        page.addView(channelCard);
        LinearLayout details = RelayUi.card(this);
        details.setTag("phone_login_details");
        loginInformation = RelayUi.text(this, "连接验证后显示登录参数", 14, R.color.mr_text, false);
        loginInformation.setTextIsSelectable(true);
        details.addView(loginInformation);
        disclosure(page, "查看登录参数", "phone_toggle_login_details", details);
        RelayUi.space(page, 16);

        LinearLayout setup = RelayUi.card(this);
        setup.addView(RelayUi.text(this, "电脑端配置", 20, R.color.mr_text, true));
        RelayUi.space(setup, 12);
        setup.addView(RelayUi.text(this, "电脑系统", 13, R.color.mr_secondary, true));
        computerSystem = new Spinner(this);
        computerSystem.setTag("phone_computer_system");
        computerSystem.setContentDescription("选择电脑系统");
        ArrayAdapter<String> systemAdapter = new ArrayAdapter<>(this, android.R.layout.simple_spinner_item,
            new String[]{"macOS / Linux", "Windows PowerShell"});
        systemAdapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        computerSystem.setAdapter(systemAdapter);
        computerSystem.setSelection("windows".equals(getSharedPreferences("phone_access_computer", MODE_PRIVATE)
            .getString("system", "unix")) ? 1 : 0, false);
        computerSystem.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(AdapterView<?> parent, android.view.View view, int position, long id) {
                getSharedPreferences("phone_access_computer", MODE_PRIVATE).edit()
                    .putString("system", position == 1 ? "windows" : "unix").apply();
            }
            @Override public void onNothingSelected(AdapterView<?> parent) { }
        });
        setup.addView(computerSystem, new LinearLayout.LayoutParams(-1, RelayUi.dp(this, 52)));
        RelayUi.space(setup, 8);
        setup.addView(RelayUi.text(this,
            "1. 复制安装脚本，在电脑终端执行。\n2. 将脚本输出的公钥添加到下方授权设备。\n3. 在电脑运行 myphone，完成 Relay 认证。",
            15, R.color.mr_text, false));
        RelayUi.space(setup, 16);
        copyInstaller = RelayUi.button(this, "复制 myphone 安装脚本", true);
        copyInstaller.setTag("phone_copy_installer");
        copyInstaller.setEnabled(false);
        copyInstaller.setOnClickListener(view -> checkChannel(false, true));
        setup.addView(copyInstaller);
        RelayUi.space(setup, 12);
        setup.addView(RelayUi.text(this,
            "电脑需连接公司网络或 VPN。端口变化时，myphone 会提示输入本页的新回连端口，保存后无需重装。",
            13, R.color.mr_secondary, false));

        LinearLayout manual = RelayUi.column(this);
        manual.setTag("phone_manual_config");
        RelayUi.space(manual, 12);
        manual.addView(RelayUi.text(this,
            "不安装 myphone 时，可准备公钥并手动连接。命令跟随上方电脑系统选择；已有匹配密钥会复用，没有则创建专用密钥。",
            14, R.color.mr_secondary, false));
        RelayUi.space(manual, 12);
        Button publicKey = RelayUi.button(this, "复制公钥准备命令", false);
        publicKey.setTag("phone_copy_public_key");
        publicKey.setOnClickListener(view -> {
            boolean windows = computerSystem.getSelectedItemPosition() == 1;
            String name = windows ? "Windows PowerShell" : "macOS / Linux";
            copyToClipboard(name + " 公钥准备命令",
                windows ? PhonePublicKeyHelper.windowsCommand() : PhonePublicKeyHelper.unixCommand(),
                "已复制 " + name + " 公钥准备命令");
        });
        manual.addView(publicKey);
        RelayUi.space(manual, 12);
        commandPreview = RelayUi.text(this, "连接验证成功后显示登录命令", 14, R.color.mr_text, false);
        commandPreview.setTextIsSelectable(true);
        manual.addView(commandPreview);
        RelayUi.space(manual, 12);
        Button copy = RelayUi.button(this, "复制登录命令", false);
        copy.setId(R.id.phone_key_copy_command);
        copy.setEnabled(false);
        manual.addView(copy);
        RelayUi.space(manual, 12);
        manual.addView(RelayUi.text(this,
            "若新建了手动连接密钥，在 SSH 命令中加入 -i ~/.ssh/id_vijay_phone。已有加密密钥会要求口令；不会输出私钥或覆盖文件。\n\n安装 myphone 会准备自己的密钥，无需重复执行这里的命令。手机采用公钥认证；Relay 仍需本人完成账号、密码及动态口令认证。原始 SSH 命令适用于已安装 OpenSSH 的上述系统。",
            13, R.color.mr_secondary, false));
        RelayUi.space(setup, 12);
        disclosure(setup, "手动配置", "phone_toggle_manual", manual);
        page.addView(setup);
        RelayUi.space(page, 16);

        LinearLayout keys = RelayUi.card(this);
        keys.addView(RelayUi.text(this, "已授权设备", 20, R.color.mr_text, true));
        RelayUi.space(keys, 12);
        devices = RelayUi.text(this, "", 14, R.color.mr_secondary, false);
        keys.addView(devices);
        RelayUi.space(keys, 12);
        Button add = RelayUi.button(this, "添加设备公钥", true);
        add.setId(R.id.phone_key_add);
        keys.addView(add);
        LinearLayout manage = RelayUi.column(this);
        manage.setTag("phone_key_management");
        Spinner chooser = new Spinner(this);
        chooser.setId(R.id.phone_key_spinner);
        chooser.setContentDescription("选择已授权设备");
        manage.addView(chooser, new LinearLayout.LayoutParams(-1, RelayUi.dp(this, 52)));
        LinearLayout actions = RelayUi.row(this);
        Button edit = RelayUi.button(this, "编辑", false);
        edit.setId(R.id.phone_key_edit);
        LinearLayout.LayoutParams editParams = new LinearLayout.LayoutParams(0, RelayUi.dp(this, 52), 1);
        editParams.rightMargin = RelayUi.dp(this, 8);
        actions.addView(edit, editParams);
        Button delete = RelayUi.button(this, "删除授权", false);
        delete.setId(R.id.phone_key_delete);
        actions.addView(delete, new LinearLayout.LayoutParams(0, RelayUi.dp(this, 52), 1));
        manage.addView(actions);
        RelayUi.space(keys, 8);
        disclosure(keys, "管理已授权设备", "phone_toggle_key_management", manage);
        TextView feedback = RelayUi.text(this, "", 14, R.color.mr_secondary, false);
        feedback.setId(R.id.phone_key_status);
        feedback.setAccessibilityLiveRegion(android.view.View.ACCESSIBILITY_LIVE_REGION_POLITE);
        RelayUi.space(keys, 8);
        keys.addView(feedback);
        page.addView(keys);
        RelayUi.space(page, 16);

        LinearLayout recent = RelayUi.card(this);
        recent.addView(RelayUi.text(this, "最近访问", 18, R.color.mr_text, true));
        RelayUi.space(recent, 10);
        accessSummary = RelayUi.text(this, "暂无成功访问记录", 14, R.color.mr_secondary, false);
        recent.addView(accessSummary);
        LinearLayout history = RelayUi.column(this);
        history.setTag("phone_recent_details");
        RelayUi.space(history, 12);
        history.addView(RelayUi.text(this,
            "最多 20 条成功公钥认证记录，时间为 UTC。经 Relay 转发时来源通常是回环地址，不能据此识别设备。记录不含执行命令。",
            13, R.color.mr_secondary, false));
        RelayUi.space(history, 12);
        accessRecords = RelayUi.text(this, "暂无记录", 14, R.color.mr_text, false);
        history.addView(accessRecords);
        RelayUi.space(recent, 8);
        disclosure(recent, "查看访问记录", "phone_toggle_recent", history);
        page.addView(recent);
        return RelayUi.scroll(this, page);
    }

    private void disclosure(LinearLayout parent, String label, String tag, LinearLayout content) {
        content.setVisibility(android.view.View.GONE);
        Button toggle = RelayUi.button(this, label + "  ▾", false);
        toggle.setTag(tag);
        toggle.setContentDescription("展开" + label);
        toggle.setOnClickListener(view -> {
            boolean expand = content.getVisibility() != android.view.View.VISIBLE;
            content.setVisibility(expand ? android.view.View.VISIBLE : android.view.View.GONE);
            toggle.setText(label + (expand ? "  ▴" : "  ▾"));
            toggle.setContentDescription((expand ? "收起" : "展开") + label);
        });
        parent.addView(toggle);
        parent.addView(content);
    }

    @Override protected void onResume() {
        super.onResume();
        resumed = true;
        checkChannel(false);
    }

    @Override protected void onPause() {
        resumed = false;
        generation++;
        handler.removeCallbacks(refresh);
        super.onPause();
    }

    @Override protected void onDestroy() {
        worker.shutdownNow();
        super.onDestroy();
    }

    private void checkChannel(boolean copy) {
        checkChannel(copy, false);
    }

    private void checkChannel(boolean copy, boolean installer) {
        if (!resumed) return;
        final boolean requestedWindows = computerSystem.getSelectedItemPosition() == 1;
        handler.removeCallbacks(refresh);
        int request = ++generation;
        if (!hasHealthResult || copy || installer) {
            findViewById(R.id.phone_key_copy_command).setEnabled(false);
            copyInstaller.setEnabled(false);
            channelCard.setStatus("正在验证反向访问通道…", StatusCard.Tone.CHECKING);
        }
        worker.execute(() -> {
            RelayHealthProbe.Snapshot snapshot = new RelayHealthProbe().check();
            String hostPublicKey = snapshot.state == RelayHealthProbe.State.HEALTHY ? readHostPublicKey() : "";
            List<String> entries = PhoneAccessLog.read(new File(TermuxConstants.TERMUX_HOME_DIR, ".local/state/mobile-relay"));
            handler.post(() -> {
                if (!resumed || request != generation) return;
                boolean healthy = snapshot.state == RelayHealthProbe.State.HEALTHY;
                hasHealthResult = true;
                String connectionDetail = healthy ? "已连接 · 回连端口 " + snapshot.port :
                    snapshot.state == RelayHealthProbe.State.RUNTIME_UNAVAILABLE ? "运行环境尚未就绪，请返回首页完成准备" :
                    "listener_start_failed".equals(snapshot.reason) ? "手机 SSH 监听无法启动，请在首页查看诊断" :
                    "连接尚未验证，请返回首页检查连接";
                channelCard.setStatus(connectionDetail, healthy ? StatusCard.Tone.PASS :
                    snapshot.state == RelayHealthProbe.State.OFFLINE ? StatusCard.Tone.FAIL : StatusCard.Tone.WARNING);
                String command = null;
                String relayAccount=new OnboardingStateRepository(this).load().getAccount();
                loginInformation.setText("Relay 地址：relay.bilibili.co\nRelay 账号："+(relayAccount.isEmpty()?"尚未配置":relayAccount)+
                    "\n手机 SSH 用户："+phoneUser()+"\n回连地址：localhost（从 Relay 访问）\n回连端口："+(healthy?String.valueOf(snapshot.port):"尚未验证")+"\n认证方式：已授权的 SSH 公钥");
                try { command = PhoneLoginCommand.createVerified(healthy,
                    new OnboardingStateRepository(this).load().getAccount(), snapshot.port, phoneUser()); }
                catch (IllegalArgumentException | IllegalStateException unavailable) { }
                commandPreview.setText(command == null ? "连接验证成功后显示登录命令" : command);
                boolean canCopy = command != null && repository.selected() != null;
                findViewById(R.id.phone_key_copy_command).setEnabled(canCopy);
                String installScript = null;
                if (healthy) {
                    try { installScript = requestedWindows
                        ? PhoneLoginPowerShellInstaller.create(relayAccount, snapshot.port, phoneUser(), hostPublicKey)
                        : PhoneLoginInstaller.create(relayAccount, snapshot.port, phoneUser(), hostPublicKey); }
                    catch (IllegalArgumentException | IllegalStateException invalid) { }
                }
                copyInstaller.setEnabled(installScript != null);
                copyInstaller.setText(healthy && installScript == null ? "手机主机公钥尚不可用" : "复制 myphone 安装脚本");
                accessRecords.setText(entries.isEmpty() ? "暂无成功访问记录。新连接会在此显示。" : String.join("\n\n", entries));
                accessSummary.setText(entries.isEmpty() ? "暂无成功访问记录" :
                    "已记录 " + entries.size() + " 次 · 最近 " + entries.get(0).split(" · ", 2)[0]);
                if (copy && canCopy) {
                    copyToClipboard("访问这台手机", command, "已复制登录命令");
                } else if (copy) {
                    Toast.makeText(this, healthy ? "请先添加电脑公钥授权，再复制登录命令" : "通道验证未通过，请检查连接后重试", Toast.LENGTH_LONG).show();
                }
                if (installer && installScript != null) {
                    String systemName = requestedWindows ? "Windows PowerShell" : "macOS / Linux";
                    copyToClipboard(systemName + " myphone 安装脚本", installScript, "已复制 " + systemName + " myphone 安装脚本");
                } else if (installer) {
                    Toast.makeText(this, healthy ? "无法验证手机 SSH 主机公钥，暂不能生成安装脚本" : "通道验证未通过，请检查连接后重试", Toast.LENGTH_LONG).show();
                }
                handler.postDelayed(refresh, 5000);
            });
        });
    }

    private void copyToClipboard(String label, String value, String feedback) {
        try {
            ClipboardManager clipboard = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            if (clipboard == null) throw new IllegalStateException("Clipboard unavailable");
            clipboard.setPrimaryClip(ClipData.newPlainText(label, value));
            status.setText(feedback);
            Toast.makeText(this, feedback, Toast.LENGTH_SHORT).show();
        } catch (RuntimeException unavailable) {
            Toast.makeText(this, "复制失败，请重试", Toast.LENGTH_LONG).show();
        }
    }

    private String readHostPublicKey() {
        File file = new File(TermuxConstants.TERMUX_PREFIX_DIR, "etc/ssh/ssh_host_ed25519_key.pub");
        if (!file.isFile() || file.length() > 4096) return "";
        try (FileInputStream input = new FileInputStream(file)) {
            byte[] bytes = new byte[4097];
            int size = 0, read;
            while (size < bytes.length && (read = input.read(bytes, size, bytes.length - size)) != -1) size += read;
            return size > 4096 ? "" : new String(bytes, 0, size, StandardCharsets.US_ASCII).trim();
        } catch (Exception unavailable) { return ""; }
    }

    private void render() {
        List<ManagedPhoneKey> keys = repository.list();
        ArrayAdapter<ManagedPhoneKey> adapter = new ArrayAdapter<>(this,
            android.R.layout.simple_spinner_item, keys);
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        spinner.setAdapter(adapter);
        ManagedPhoneKey selected = repository.selected();
        if (selected != null) {
            for (int index = 0; index < keys.size(); index++) {
                if (keys.get(index).getId().equals(selected.getId())) {
                    spinner.setSelection(index, false);
                    break;
                }
            }
        }
        boolean hasKey = selected != null;
        devices.setText(keys.isEmpty() ? "尚未授权设备" : "已授权 " + keys.size() + " 台设备");
        if (!hasKey) status.setText("添加电脑公钥后，即可访问此手机。");
        findViewById(R.id.phone_key_edit).setEnabled(hasKey);
        findViewById(R.id.phone_key_delete).setEnabled(hasKey);
        findViewById(R.id.phone_key_copy_command).setEnabled(false);
        if (resumed) checkChannel(false);
    }

    private void showKeyDialog(ManagedPhoneKey existing) {
        LinearLayout form = new LinearLayout(this);
        form.setOrientation(LinearLayout.VERTICAL);
        int padding = (int) (20 * getResources().getDisplayMetrics().density);
        form.setPadding(padding, 0, padding, 0);
        EditText name = RelayUi.field(this, "例如 工作电脑", existing == null ? "" : existing.getName());
        EditText publicKey = RelayUi.field(this, getString(R.string.mobile_relay_public_key_hint), existing == null ? "" : existing.getPublicKey());
        publicKey.setSingleLine(false);
        publicKey.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        publicKey.setMinLines(4);
        publicKey.setText(existing == null ? "" : existing.getPublicKey());
        name.setLayoutParams(new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        publicKey.setLayoutParams(new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        RelayUi.label(form, "设备名称", name);
        RelayUi.label(form, "SSH 公钥", publicKey);
        AlertDialog dialog = new AlertDialog.Builder(this)
            .setTitle(existing == null ? R.string.mobile_relay_phone_key_add : R.string.mobile_relay_phone_key_edit)
            .setView(form)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.mobile_relay_shortcut_save, null).create();
        RelayUi.sheet(dialog);
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
                try {
                    String id = existing == null ? UUID.randomUUID().toString() : existing.getId();
                    ManagedPhoneKey key = new ManagedPhoneKey(id, name.getText().toString(), publicKey.getText().toString());
                    repository.save(key);
                    repository.select(key.getId());
                    authorizer.sync(repository.list());
                    status.setText(R.string.mobile_relay_key_authorized);
                    render();
                    dialog.dismiss();
                } catch (RuntimeException invalid) {
                    publicKey.setError(getString(R.string.mobile_relay_key_invalid));
                }
            });
    }

    private void confirmDelete() {
        ManagedPhoneKey selected = repository.selected();
        if (selected == null) return;
        new AlertDialog.Builder(this)
            .setMessage(getString(R.string.mobile_relay_phone_key_delete_confirm, selected.getName()))
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.mobile_relay_phone_key_delete, (dialog, which) -> {
                repository.delete(selected.getId());
                authorizer.sync(repository.list());
                status.setText(R.string.mobile_relay_phone_key_deleted);
                render();
            }).show();
    }

    private void copyLoginCommand() {
        checkChannel(true);
    }

    private String phoneUser() {
        int uid = Process.myUid();
        String phoneUser = UserUtils.getNameForUidFromLibcore(uid);
        if (phoneUser == null) {
            int appId = uid % 100000;
            phoneUser = appId >= 10000 ? "u0_a" + (appId - 10000) : String.valueOf(uid);
        }
        return phoneUser;
    }
}
