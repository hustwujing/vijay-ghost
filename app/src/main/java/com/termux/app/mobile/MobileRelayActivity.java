package com.termux.app.mobile;

import com.termux.app.mobile.ui.RelaySheet;

import android.app.AlertDialog;
import android.content.Intent;
import android.os.Bundle;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.Spinner;
import android.widget.TextView;

import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;

import com.termux.R;
import com.termux.app.mobile.desktop.credential.DesktopCredentialEdit;
import com.termux.app.mobile.desktop.credential.DesktopCredentialRepository;
import com.termux.app.mobile.desktop.credential.DesktopCredentialUnlock;
import com.termux.app.mobile.desktop.RemoteDesktopActivity;
import com.termux.app.mobile.desktop.credential.DesktopCredentialSettingsActivity;
import com.termux.app.TermuxActivity;
import com.termux.app.mobile.enrollment.TotpEnrollmentActivity;
import com.termux.app.mobile.credential.AndroidKeystoreRelayCredentialStore;
import com.termux.app.mobile.credential.RelayCredentialStore;
import com.termux.app.mobile.runtime.RelayAuthenticator;
import com.termux.app.mobile.runtime.BastionSessions;
import com.termux.app.mobile.runtime.RelayConnectionController;
import com.termux.app.mobile.phonekey.PhoneKeyManagerActivity;
import com.termux.app.mobile.runtime.RuntimeProvisioner;
import com.termux.app.mobile.runtime.PhoneSshAuthorizer;
import com.termux.app.mobile.runtime.RuntimeReadiness;
import com.termux.app.mobile.runtime.RuntimeSetup;
import com.termux.app.mobile.runtime.RelayTunnelService;
import com.termux.app.mobile.runtime.RelayConnectionLock;
import com.termux.app.mobile.shortcut.ConnectionShortcut;
import com.termux.app.mobile.shortcut.ConnectionShortcutRepository;
import com.termux.app.mobile.sshkey.DeviceKeyRecoveryRequiredException;
import com.termux.app.mobile.sshkey.DeviceSshKeyManager;
import com.termux.app.mobile.totp.AndroidKeystoreTotpSecretStore;
import com.termux.app.mobile.totp.TotpCodeWindow;
import com.termux.app.mobile.totp.TotpConfiguration;
import java.util.List;
import java.util.UUID;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import com.termux.app.mobile.ui.RelayUi;
import com.termux.app.mobile.ui.RelayScreens;
import com.termux.app.mobile.ui.RelayIconView;
import com.termux.app.mobile.ui.TunnelStatusView;
import com.termux.app.mobile.totp.TotpExport;
import com.termux.app.mobile.totp.SensitiveClipboard;


public final class MobileRelayActivity extends AppCompatActivity {
    private com.termux.app.mobile.files.UpdateController updates;
    private final com.termux.app.mobile.ui.MachineStatusMonitor machines =
        new com.termux.app.mobile.ui.MachineStatusMonitor();

    private android.content.SharedPreferences favorites() {
        return getSharedPreferences("machine_home", MODE_PRIVATE);
    }

    private void refreshMachines() {
        if (homeResumed && !showingSettings && !CONNECTING.get() && !provisioning &&
                stateRepository.isComplete() && RuntimeReadiness.isReady()) machines.start(this);
        else machines.stop();
    }
    public static final String ACTION_ENROLLMENT_FINISHED = "com.vghost.ENROLLMENT_FINISHED";

    static boolean duplicateLauncher(boolean root, Intent intent) {
        return !root && intent != null && Intent.ACTION_MAIN.equals(intent.getAction())
            && intent.hasCategory(Intent.CATEGORY_LAUNCHER);
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        if (ACTION_ENROLLMENT_FINISHED.equals(intent.getAction())) showSettings(false);
    }

    private OnboardingStateRepository stateRepository;
    private ConnectionShortcutRepository shortcutRepository;
    private DesktopCredentialRepository desktopVault;
    private DesktopCredentialEdit pendingEdit;
    private final DesktopCredentialUnlock editGate = new DesktopCredentialUnlock();
    private TextView statusView;
    private LinearLayout machineList;
    private HomeTools tools;
    private boolean showingSettings;
    private boolean homeResumed;
    private com.termux.app.mobile.ui.HomeTotpCard homeTotpCard;
    private String activeShortcutId;
    private boolean provisioning;
    private RelayCredentialStore credentialStore;
    private static final AtomicBoolean CONNECTING = new AtomicBoolean();
    ConnectionOperation connectionOperation;

    // Retained across Activity recreation, with results delivered only to a resumed UI.
    // All methods run on the main thread; passwords never enter this object.
    static final class ConnectionOperation {
        private MobileRelayActivity owner;
        private Consumer<MobileRelayActivity> result;
        private Runnable discard;
        private boolean abandoned;

        boolean begin() { return CONNECTING.compareAndSet(false, true); }

        void attach(MobileRelayActivity activity) {
            owner = activity;
            deliver();
        }

        void detach() { owner = null; }

        void complete(Consumer<MobileRelayActivity> result, Runnable discard) {
            CONNECTING.set(false);
            this.result = result;
            this.discard = discard;
            if (abandoned) abandon();
            else deliver();
        }

        private void deliver() {
            if (owner == null || result == null) return;
            Consumer<MobileRelayActivity> ready = result;
            result = null;
            discard = null;
            owner.renderShortcuts();
            owner.setConnectionControlsEnabled(true);
            ready.accept(owner);
        }

        void abandon() {
            abandoned = true;
            owner = null;
            result = null;
            if (discard != null) { discard.run(); discard = null; }
        }
    }

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        // A launcher intent can create a second home above an active desktop
        // when the task originally came from another entry point.
        if (savedInstanceState == null && duplicateLauncher(isTaskRoot(), getIntent())) {
            finish();
            return;
        }
        connectionOperation = (ConnectionOperation) getLastCustomNonConfigurationInstance();
        boolean fresh = connectionOperation == null;
        if (fresh) connectionOperation = new ConnectionOperation();
        RelayUi.prepare(this);
        tools=new HomeTools(this);
        setContentView(RelayScreens.home(this, () -> showShortcutDialog(null),
            () -> showSettings(true), () -> showSettings(false), this::continueSetup));
        homeTotpCard=getWindow().getDecorView().findViewWithTag("home_totp_card");
        stateRepository = new OnboardingStateRepository(this);
        shortcutRepository = new ConnectionShortcutRepository(this);
        desktopVault = new DesktopCredentialRepository(this);
        credentialStore = new AndroidKeystoreRelayCredentialStore(this);
        if (fresh && !CONNECTING.get()) new DeviceSshKeyManager(this).clearStagedPrivateKey();
        statusView = findViewById(R.id.mobile_relay_status);
        statusView.addTextChangedListener(new android.text.TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s,int start,int count,int after) { }
            @Override public void onTextChanged(CharSequence s,int start,int before,int count) {
                TextView feedback = getWindow().getDecorView().findViewWithTag("settings_feedback");
                if (feedback != null) feedback.setText(s);
                TextView cardFeedback = activeShortcutId == null ? null :
                    getWindow().getDecorView().findViewWithTag("connection_feedback_" + activeShortcutId);
                if (cardFeedback != null) {
                    cardFeedback.setText(s);
                    cardFeedback.setVisibility(s.length() == 0 ? View.GONE : View.VISIBLE);
                }
                statusView.setVisibility(cardFeedback == null && s.length() > 0 ? View.VISIBLE : View.GONE);
            }
            @Override public void afterTextChanged(android.text.Editable s) { }
        });
        machineList = findViewById(R.id.mr_machine_list);
        getWindow().getDecorView().findViewWithTag("global_search").setOnClickListener(v->tools.search());
        getWindow().getDecorView().findViewWithTag("manage_machines").setOnClickListener(v->tools.organize());
        if (savedInstanceState != null) {
            showSettings(savedInstanceState.getBoolean("relay_settings", false));
            activeShortcutId = savedInstanceState.getString("relay_active_shortcut");
        }

        Button setupButton = findViewById(R.id.mobile_relay_setup_button);
        Button authorizeKeyButton = findViewById(R.id.mobile_relay_authorize_key_button);
        Button terminalButton = findViewById(R.id.mobile_relay_terminal_button);
        setupButton.setOnClickListener(view -> continueSetup());
        findViewById(R.id.mobile_relay_credentials_button).setOnClickListener(view ->
            showCredentialActions());
        findViewById(R.id.mr_totp_export).setOnClickListener(view -> showTotpExport());
        authorizeKeyButton.setOnClickListener(view ->
            startActivity(new Intent(this, PhoneKeyManagerActivity.class)));
        terminalButton.setOnClickListener(view ->
            startActivity(new Intent(this, TermuxActivity.class)));
        wireSettings("diagnostics",com.termux.app.mobile.diagnostics.ConnectionDiagnosticsActivity.class);
        wireSettings("background",com.termux.app.mobile.background.BackgroundSettingsActivity.class);
        wireSettings("terminal_preferences",com.termux.app.mobile.terminal.TerminalSettingsActivity.class);
        wireSettings("backup",com.termux.app.mobile.backup.BackupActivity.class);
        updates = new com.termux.app.mobile.files.UpdateController(this);
        getWindow().getDecorView().findViewWithTag("updates").setOnClickListener(v -> updates.settings());
    }

    private void wireSettings(String tag,Class<?> activity) {
        getWindow().getDecorView().findViewWithTag(tag).setOnClickListener(v->startActivity(new Intent(this,activity)));
    }

    @Override
    protected void onResume() {
        super.onResume();
        homeResumed=true;
        updates.resume();
        SensitiveClipboard.clearExpired(this);
        OnboardingState state = stateRepository.load();
        renderState(state);
        renderShortcuts();
        setConnectionControlsEnabled(!CONNECTING.get());
        if (CONNECTING.get()) statusView.setText(R.string.mobile_relay_connecting);
        connectionOperation.attach(this);
        if (state.isTotpConfigured() && !state.getAccount().isEmpty() && !provisioning &&
                (state.needsRuntimeProvisioning() || !RuntimeReadiness.isReady())) configureRuntime(state);
        else if (state.isComplete()) RelayTunnelService.ensureStarted(this, false);
        ((TunnelStatusView) findViewById(R.id.mr_tunnel)).start();
        if(!showingSettings)homeTotpCard.start();
        tools.launch(getIntent());
    }

    private void showSettings(boolean show) {
        showingSettings = show;
        if (homeResumed) refreshMachines();
        findViewById(R.id.mr_home).setVisibility(show ? View.GONE : View.VISIBLE);
        findViewById(R.id.mr_settings).setVisibility(show ? View.VISIBLE : View.GONE);
        if(homeTotpCard!=null){if(show||!homeResumed)homeTotpCard.stop();else homeTotpCard.start();}
    }

    @Override public void onBackPressed() {
        if (showingSettings) showSettings(false); else super.onBackPressed();
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        state.putBoolean("relay_settings", showingSettings);
        state.putString("relay_active_shortcut", activeShortcutId);
        super.onSaveInstanceState(state);
    }

    @Override public Object onRetainCustomNonConfigurationInstance() { return connectionOperation; }

    @Override public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) SensitiveClipboard.clearExpired(this);
    }

    @Override protected void onPause() {
        homeResumed=false;
        machines.stop();
        updates.pause();
        if (pendingEdit != null) pendingEdit.pause();
        homeTotpCard.stop();
        ((TunnelStatusView) findViewById(R.id.mr_tunnel)).stop();
        connectionOperation.detach();
        super.onPause();
    }

    @Override protected void onDestroy() {
        machines.close();
        cancelEdit();
        editGate.close();
        if (connectionOperation != null && !isChangingConfigurations()) connectionOperation.abandon();
        super.onDestroy();
    }

    private void setConnectionControlsEnabled(boolean enabled) {
        findViewById(R.id.mobile_relay_credentials_button).setEnabled(enabled && stateRepository.isComplete());
        findViewById(R.id.mobile_relay_setup_button).setEnabled(enabled);
        findViewById(R.id.mr_setup_primary).setEnabled(enabled);
        findViewById(R.id.mobile_relay_setup_button).setAlpha(enabled ? 1f : .4f);
        findViewById(R.id.mobile_relay_credentials_button).setAlpha(enabled && stateRepository.isComplete() ? 1f : .4f);
    }

    private void renderState(OnboardingState state) {
        Button setupButton = findViewById(R.id.mobile_relay_setup_button);
        findViewById(R.id.mobile_relay_authorize_key_button).setEnabled(state.isComplete());
        findViewById(R.id.mobile_relay_credentials_button).setEnabled(state.isComplete());
        findViewById(R.id.mr_totp_export).setEnabled(state.isTotpConfigured());
        findViewById(R.id.mr_totp_export).setAlpha(state.isTotpConfigured() ? 1f : .4f);
        findViewById(R.id.mobile_relay_authorize_key_button).setAlpha(state.isComplete() ? 1f : .4f);
        boolean ready = state.isComplete();
        findViewById(R.id.mr_setup_card).setVisibility(ready ? View.GONE : View.VISIBLE);
        getWindow().getDecorView().findViewWithTag("relay_card").setVisibility(ready ? View.VISIBLE : View.GONE);
        ((TextView) findViewById(R.id.mr_account)).setText(ready ?
            state.getAccount() + "  ·  已配置" : "完成账号设置，开始远程连接");
        ((TextView) findViewById(R.id.mr_settings_account)).setText(ready ?
            state.getAccount() : "账号尚未配置");
        ((TextView) getWindow().getDecorView().findViewWithTag("account_configuration")).setText(
            ready ? "已配置 · 动态口令已绑定" : "完成设置后即可连接你的机器");
        setupButton.setText(ready ? "重新配置账号" : state.isTotpConfigured() ? "重试准备环境" : "连接公司账号");
        ((Button) findViewById(R.id.mr_setup_primary)).setText(
            state.isTotpConfigured() && !ready ? "重试准备环境" : "连接公司账号");
        statusView.setText("");
    }

    void launchPinned(ConnectionShortcut m,int mode){
        if(!stateRepository.isComplete()||CONNECTING.get())return;
        showSettings(false);
        if(mode==0){
            if(tools.live(m))tools.resume(m);else connect(m,null,false);
        } else if(m.getType()==ConnectionShortcut.Type.SSH)openDesktop(m,mode==2);
    }

    void renderShortcuts() {
        machines.clear();
        android.content.SharedPreferences home = favorites();
        String recent = home.getString("recent", "");
        String account = stateRepository.load().getAccount();
        List<ConnectionShortcut> shortcuts = new java.util.ArrayList<>(shortcutRepository.list());
        shortcuts.sort(java.util.Comparator.comparingInt(m ->
            (home.getBoolean("pin." + m.getId(),false) ? 0 : 2) + (recent.equals(m.getId()) ? 0 : 1)));
        shortcuts.sort(java.util.Comparator.comparing((ConnectionShortcut m)->tools.group(m).isEmpty()?"\uffff":tools.group(m))
                .thenComparingInt(m->home.getBoolean("pin."+m.getId(),false)?0:1)
                .thenComparingInt(m->home.getInt("order."+m.getId(),100)));
        machineList.removeAllViews();
        boolean grouped=shortcuts.stream().anyMatch(m->!tools.group(m).isEmpty());
        String previousGroup=null;
        for(ConnectionShortcut m:shortcuts)if(tools.live(m)){
            Button back=RelayUi.button(this,"返回终端 · "+m.getName(),false);
            back.setTag("session_"+m.getId());back.setOnClickListener(v->tools.resume(m));
            machineList.addView(back);RelayUi.space(machineList,10);
        }
        findViewById(R.id.mr_empty).setVisibility(shortcuts.isEmpty() ? View.VISIBLE : View.GONE);
        ((TextView) findViewById(R.id.mr_count)).setText(shortcuts.size() + " 台");
        for (ConnectionShortcut shortcut : shortcuts) {
            String groupName=tools.group(shortcut);
            if(grouped&&!groupName.equals(previousGroup)){
                machineList.addView(RelayUi.text(this,groupName.isEmpty()?"未分组":groupName,14,R.color.mr_secondary,true));
                RelayUi.space(machineList,8);previousGroup=groupName;
            }
            LinearLayout card = RelayUi.card(this);
            card.setTag("machine_" + shortcut.getId());
            LinearLayout heading = RelayUi.row(this);
            RelayIconView icon = new RelayIconView(this, "server", RelayUi.color(this, R.color.mr_blue));
            icon.setBackground(RelayUi.surface(this, R.color.mr_blue_soft, 14, false));
            heading.addView(icon, new LinearLayout.LayoutParams(RelayUi.dp(this, 44), RelayUi.dp(this, 44)));
            LinearLayout info = RelayUi.column(this);
            info.setPaddingRelative(RelayUi.dp(this,12),0,RelayUi.dp(this,4),0);
            TextView name = RelayUi.text(this, shortcut.getName(), 18, R.color.mr_text, true);
            info.addView(name);
            RelayUi.space(info,4);
            String address = shortcut.getType() == ConnectionShortcut.Type.SSH
                    ? shortcut.getUser()+"@"+shortcut.getHost()+(shortcut.isDirect() ? " · 直连" : "") : shortcut.getHost();
            TextView host = RelayUi.text(this, address, 13, R.color.mr_secondary, false);
            host.setMaxLines(2);
            host.setEllipsize(android.text.TextUtils.TruncateAt.END);
            host.setContentDescription(address);
            host.setTextIsSelectable(true);
            info.addView(host);
            heading.addView(info,new LinearLayout.LayoutParams(0,-2,1));
            View edit = RelayUi.iconButton(this, "more", "编辑 " + shortcut.getName());
            edit.setOnClickListener(v -> showShortcutDialog(shortcut));heading.addView(edit);card.addView(heading);
            String id = shortcut.getId();
            boolean pinned = home.getBoolean("pin." + id, false);
            LinearLayout meta = RelayUi.row(this);
            TextView availability = RelayUi.text(this, shortcut.getType() == ConnectionShortcut.Type.BASTION ?
                "公司堡垒机" : "Linux / Mac · 检查状态", 13, R.color.mr_secondary, true);
            availability.setTag("availability_" + id);
            meta.addView(availability,new LinearLayout.LayoutParams(0,-2,1));
            TextView pin = RelayUi.text(this,pinned ? "★ 已置顶" : "☆ 置顶",14,R.color.mr_blue,true);
            pin.setTag("pin_" + id);
            pin.setGravity(android.view.Gravity.END | android.view.Gravity.CENTER_VERTICAL);
            pin.setOnClickListener(v -> {
                home.edit().putBoolean("pin." + id, !pinned).apply();
                renderShortcuts();
            });
            pin.setMinHeight(RelayUi.dp(this,48));
            pin.setPaddingRelative(RelayUi.dp(this,8),0,0,0);
            meta.addView(pin, -2,-2);
            card.addView(meta);
            if (shortcut.getType()==ConnectionShortcut.Type.SSH) {
                availability.setMinHeight(RelayUi.dp(this,48));
                availability.setGravity(android.view.Gravity.CENTER_VERTICAL);
                machines.bind(shortcut, availability);
            } else {
                machines.bindBastion(shortcut,BastionSessions.identity(account,shortcut),availability);
            }
            RelayUi.space(card, 4);
            boolean connecting = CONNECTING.get() && id.equals(activeShortcutId);
            String action = shortcut.getType() == ConnectionShortcut.Type.BASTION ? "连接终端" : "终端";
            Button connect = RelayUi.button(this, connecting ? "正在连接…" : action, true);
            connect.setId(R.id.mobile_relay_connect_button);
            connect.setEnabled(stateRepository.isComplete() && !CONNECTING.get());
            connect.setAlpha(connect.isEnabled() ? 1f : .5f);
            connect.setOnClickListener(v -> { shortcutRepository.select(shortcut.getId()); connect(shortcut, null, false); });
            if (shortcut.getType() == ConnectionShortcut.Type.SSH) {
                Button desktop = RelayUi.button(this, "远程桌面", false);
                desktop.setTag("desktop_" + shortcut.getId());
                desktop.setEnabled(connect.isEnabled());
                desktop.setAlpha(connect.getAlpha());
                desktop.setOnClickListener(v -> com.termux.app.mobile.ui.DesktopSheet.show(
                    this, shortcut.getName(), control -> openDesktop(shortcut, control),
                    () -> startActivity(new Intent(this, DesktopCredentialSettingsActivity.class)
                        .putExtra("shortcut", shortcut.getId()))));
                Button files = RelayUi.button(this, "文件", false);
                files.setTag("files_" + shortcut.getId());
                files.setEnabled(connect.isEnabled());
                files.setOnClickListener(v -> startActivity(new Intent(this,
                    com.termux.app.mobile.files.RemoteFilesActivity.class).putExtra("shortcut", shortcut.getId())));
                files.setAlpha(connect.getAlpha());
                // Keep the full labels on narrow screens; normal phones get a single action row.
                if (RelayUi.fitsRow(this,connect,desktop,files)) {
                    card.addView(RelayUi.actionRow(this,connect,desktop,files));
                } else {
                    card.addView(RelayUi.actionRow(this,connect,desktop));
                    RelayUi.space(card,10);
                    card.addView(files);
                }
                if (recent.equals(id) && home.getBoolean("desktopRecent",false)) {
                    boolean control = home.getBoolean("control",false);
                    Button resume = RelayUi.button(this,control ? "最近使用 · 控制桌面" : "最近使用 · 仅查看",true);
                    resume.setEnabled(connect.isEnabled());
                    resume.setAlpha(connect.getAlpha());
                    resume.setTag("recent_" + id);
                    resume.setOnClickListener(v -> openDesktop(shortcut,control));
                    RelayUi.space(card, 10);
                    card.addView(resume);
                }
            } else {
                card.addView(connect);
            }
            TextView feedback = RelayUi.text(this, shortcut.getId().equals(activeShortcutId) ?
                statusView.getText().toString() : "", 13, R.color.mr_secondary, false);
            feedback.setTag("connection_feedback_" + shortcut.getId());
            feedback.setVisibility(feedback.length() == 0 ? View.GONE : View.VISIBLE);
            feedback.setPadding(0, RelayUi.dp(this,12),0,0);card.addView(feedback);
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);params.bottomMargin = RelayUi.dp(this, 16);
            machineList.addView(card, params);
        }
        refreshMachines();
    }

    private void openDesktop(ConnectionShortcut shortcut, boolean control) {
        favorites().edit().putString("recent",shortcut.getId()).putBoolean("desktopRecent",true)
            .putBoolean("control",control).apply();
        startActivity(RemoteDesktopActivity.intent(this, shortcut.getId(), control));
    }

    private void cancelEdit() {
        if (pendingEdit != null) pendingEdit.cancel();
        pendingEdit = null;
    }

    private void showShortcutDialog(ConnectionShortcut existing) {
        cancelEdit();
        LinearLayout form = new LinearLayout(this);
        form.setOrientation(LinearLayout.VERTICAL);
        EditText name = shortcutField(R.string.mobile_relay_shortcut_name,
            existing == null ? "" : existing.getName());
        Spinner type = new Spinner(this);
        type.setTag("shortcut_type");
        type.setAdapter(new ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item,
            new String[]{getString(R.string.mobile_relay_shortcut_type_bastion),
                getString(R.string.mobile_relay_shortcut_type_ssh), "局域网直连（SSH）"}));
        EditText host = shortcutField(R.string.mobile_relay_shortcut_host,
            existing == null ? "" : existing.getHost());
        EditText user = shortcutField(R.string.mobile_relay_shortcut_user,
            existing == null ? "" : existing.getUser());
        name.setTag("shortcut_name");
        host.setTag("shortcut_host");
        user.setTag("shortcut_user");
        RelayUi.label(form, "名称", name);
        type.setMinimumHeight(RelayUi.dp(this,48));
        RelayUi.label(form, "连接方式", type);
        TextView bastionHint = RelayUi.text(this, "堡垒机仅支持终端连接，不支持远程桌面。", 13, R.color.mr_secondary, false);
        bastionHint.setVisibility(existing == null || existing.getType() == ConnectionShortcut.Type.BASTION ? View.VISIBLE : View.GONE);
        form.addView(bastionHint);
        TextView directHint = RelayUi.text(this, "填写电脑的局域网 IPv4 地址，支持私有地址、共享地址和当前同网段地址。手机直接访问电脑的 SSH 端口，手机回连仍使用 Relay。首次请从终端核对主机指纹。", 13, R.color.mr_secondary, false);
        directHint.setVisibility(View.GONE);
        form.addView(directHint);
        RelayUi.label(form, "地址", host);
        TextView userLabel = RelayUi.text(this, "登录账号", 13, R.color.mr_secondary, true);
        RelayUi.space(form, 16);form.addView(userLabel);form.addView(user);
        if(existing!=null){
            RelayUi.space(form,12);
            Button manage=RelayUi.button(this,"分组、命令和桌面快捷方式",false);
            manage.setOnClickListener(v->tools.organize(existing));form.addView(manage);
        }
        AlertDialog dialog = new RelaySheet(this)
            .setTitle(existing == null ? "添加机器" : "编辑机器")
            .setView(RelayUi.formScroll(this,form))
            .setNegativeButton(R.string.mobile_relay_cancel, null)
            .setPositiveButton(R.string.mobile_relay_shortcut_save, null).create();
        Runnable formChanged = () -> {
            if (pendingEdit != null && pendingEdit.owns(dialog)) cancelEdit();
        };
        android.text.TextWatcher changed = new android.text.TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) { formChanged.run(); }
            @Override public void afterTextChanged(android.text.Editable s) {}
        };
        for (EditText input : new EditText[]{name, host, user}) input.addTextChangedListener(changed);
        int initialType = existing == null || existing.getType() == ConnectionShortcut.Type.BASTION
            ? 0 : existing.isDirect() ? 2 : 1;
        type.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            private int previous = initialType;
            @Override public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                if (position != previous) formChanged.run();
                previous = position;
                boolean bastion = position == 0;
                directHint.setVisibility(position == 2 ? View.VISIBLE : View.GONE);
                bastionHint.setVisibility(bastion ? View.VISIBLE : View.GONE);
                host.setHint(bastion ? R.string.mobile_relay_shortcut_bastion :
                    R.string.mobile_relay_shortcut_host);
                user.setVisibility(bastion ? View.GONE : View.VISIBLE);
                userLabel.setVisibility(bastion ? View.GONE : View.VISIBLE);
                if (bastion && user.length() > 0) user.setText("");
            }
            @Override public void onNothingSelected(AdapterView<?> parent) { }
        });
        type.setSelection(initialType);
        RelayUi.sheet(dialog);
        dialog.setOnDismissListener(ignored -> formChanged.run());
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
                try {
                    String id = existing == null ? UUID.randomUUID().toString() : existing.getId();
                    ConnectionShortcut.Type shortcutType = type.getSelectedItemPosition() == 0 ?
                        ConnectionShortcut.Type.BASTION : ConnectionShortcut.Type.SSH;
                    ConnectionShortcut shortcut = new ConnectionShortcut(id, name.getText().toString(),
                        shortcutType, host.getText().toString(), user.getText().toString(), type.getSelectedItemPosition() == 2);
                    cancelEdit();
                    pendingEdit = new DesktopCredentialEdit(this, editGate, desktopVault, shortcutRepository,
                        dialog, this::renderShortcuts);
                    pendingEdit.save(existing, shortcut);
                } catch (IllegalArgumentException invalid) {
                    String field = invalid instanceof ConnectionShortcut.InvalidField
                        ? ((ConnectionShortcut.InvalidField) invalid).field : "host";
                    if ("name".equals(field)) {
                        name.setError("请填写 1 至 64 个字符的机器名称");
                        name.requestFocus();
                    } else if ("user".equals(field)) {
                        user.setError("请检查登录账号");
                        user.requestFocus();
                    } else {
                        host.setError(type.getSelectedItemPosition() == 2
                            ? "请填写局域网 IPv4 地址，例如 192.168.1.10 或 100.64.1.10"
                            : "请检查目标地址");
                        host.requestFocus();
                    }
                }
            });
    }

    private EditText shortcutField(int hint, String value) {
        return RelayUi.field(this, getString(hint), value);
    }

    private void launchConnection() {
        ConnectionShortcut shortcut = shortcutRepository.selected();
        if (shortcut == null) return;
        connect(shortcut, null, false);
    }

    private void connect(@Nullable ConnectionShortcut shortcut, @Nullable char[] password, boolean save) {
        if (!RuntimeReadiness.isReady()) {
            if (password != null) Arrays.fill(password, '\0');
            configureRuntime(stateRepository.load());
            return;
        }
        if (!connectionOperation.begin()) {
            if (password != null) Arrays.fill(password, '\0');
            return;
        }
        String bastion = shortcut!=null && shortcut.getType()==ConnectionShortcut.Type.BASTION
            ? BastionSessions.identity(stateRepository.load().getAccount(),shortcut) : null;
        if(bastion!=null)BastionSessions.starting(bastion);
        activeShortcutId = shortcut == null ? null : shortcut.getId();
        if (shortcut != null) favorites().edit().putString("recent",shortcut.getId())
            .putBoolean("desktopRecent",false).apply();
        renderShortcuts();
        setConnectionControlsEnabled(false);
        statusView.setText(R.string.mobile_relay_connecting);
        new Thread(() -> {
            boolean launching=false;
            Consumer<MobileRelayActivity> result = activity ->
                activity.statusView.setText(R.string.mobile_relay_connect_failed);
            try {
                synchronized (RelayConnectionLock.INSTANCE) {
                OnboardingState state = stateRepository.load();
                RuntimeProvisioner provisioner = new RuntimeProvisioner(this);
                provisioner.provision();
                if (shortcut == null) provisioner.configureRelay(state.getAccount());
                else provisioner.configureConnection(state.getAccount(), shortcut);
                RelayConnectionController controller = new RelayConnectionController(
                    credentialStore, new RelayAuthenticator(this));
                RelayConnectionController.Outcome outcome = password == null ?
                    controller.connectSaved(state.getAccount(),new com.termux.app.mobile.runtime.ChannelControls(this).isAuthBlocked()) :
                    controller.connectProvided(state.getAccount(), password, save);
                if (outcome != RelayConnectionController.Outcome.CONNECTED) {
                    if(password==null && outcome!=RelayConnectionController.Outcome.ERROR)
                        new com.termux.app.mobile.runtime.ChannelControls(this).blockAuth(controller.failureReason());
                    result = activity -> {
                        if (outcome == RelayConnectionController.Outcome.NEEDS_CREDENTIAL)
                            activity.showRelayCredentialDialog(shortcut);
                        else if(outcome==RelayConnectionController.Outcome.NEEDS_VERIFICATION)
                            activity.statusView.setText("动态口令未通过，请检查手机自动时间和口令配置，再更新登录凭证。");
                        else if(outcome==RelayConnectionController.Outcome.AUTH_REJECTED)
                            activity.statusView.setText("Relay 认证未通过，不能确定是密码错误。已保留凭据，请到连接诊断查看认证阶段。");
                        else activity.statusView.setText(com.termux.app.mobile.diagnostics.ConnectionDiagnosis.message(controller.failureReason()));
                    };
                    return;
                }
                if (shortcut == null) {
                    result = activity -> {
                        if ("password_not_checked".equals(controller.failureReason()))
                            activity.statusView.setText("Relay 已连接，但本次未验证 AD 密码，已保留原凭据。");
                        else activity.statusView.setText(R.string.mobile_relay_credential_verified);
                        RelayTunnelService.ensureStarted(activity, password!=null);
                    };
                    return;
                }
                if (shortcut.getType() == ConnectionShortcut.Type.SSH)
                    new DeviceSshKeyManager(this).prepareForConnection();
                Intent terminal = new Intent(this, TermuxActivity.class);
                terminal.putExtra(TermuxActivity.EXTRA_MOBILE_RELAY_SHOW_KEYBOARD, true);
                terminal.putExtra(TermuxActivity.EXTRA_MOBILE_RELAY_COMMAND,
                    provisioner.getConnectionCommand(shortcut));
                terminal.putExtra(TermuxActivity.EXTRA_MOBILE_RELAY_ARGUMENTS,
                    provisioner.getConnectionArguments(shortcut));
                terminal.putExtra(TermuxActivity.EXTRA_MOBILE_RELAY_SESSION_NAME,
                    "relay-" + shortcut.getId());
                terminal.putExtra(TermuxActivity.EXTRA_MOBILE_RELAY_CONNECTION_ID,
                    BastionSessions.identity(state.getAccount(),shortcut));
                launching=true;
                result = activity -> {
                    RelayTunnelService.ensureStarted(activity, password!=null);
                    activity.startActivity(terminal);
                };
                }
            } catch (DeviceKeyRecoveryRequiredException recoveryRequired) {
                result = MobileRelayActivity::showDeviceKeyRecoveryDialog;
            } catch (RuntimeException error) {
                // Keep the generic failure result; never expose credential-bearing errors.
            } finally {
                if (password != null) Arrays.fill(password, '\0');
                if(bastion!=null && !launching)BastionSessions.failed(bastion);
                Consumer<MobileRelayActivity> completion = result;
                runOnUiThread(() -> connectionOperation.complete(completion, () -> {
                    if (shortcut != null && shortcut.getType() == ConnectionShortcut.Type.SSH)
                        new DeviceSshKeyManager(this).clearStagedPrivateKey();
                }));
            }
        }, "mobile-relay-connect").start();
    }

    private void showCredentialActions() {
        new RelaySheet(this).options(1,"验证成功后更新保存的密码","保留当前连接和动态口令","使用其他账号登录").setTitle(R.string.mobile_relay_credentials)
            .setItems(new String[]{getString(R.string.mobile_relay_credential_update),
                getString(R.string.mobile_relay_credential_delete),
                getString(R.string.mobile_relay_account_change)}, (dialog, which) -> {
                if (which == 0) showRelayCredentialDialog(null);
                else if (which == 1) {
                    String account = stateRepository.load().getAccount();
                    new RelaySheet(this).destructive()
                        .setTitle("删除已保存的 AD 密码？")
                        .setMessage("账号 " + account + " 下次登录时需要重新输入密码。当前连接和动态口令不受影响。")
                        .setNegativeButton("取消", null)
                        .setPositiveButton("确认删除", (d, i) -> {
                            if (!account.equals(stateRepository.load().getAccount())) return;
                            com.termux.app.mobile.runtime.PendingRelayPassword.clear();
                            try {
                                credentialStore.delete(account);
                                statusView.setText(R.string.mobile_relay_credential_deleted);
                            } catch (RuntimeException failed) {
                                statusView.setText("未能确认密码已删除，请检查设备存储后重试。");
                            }
                        }).show();
                } else startActivity(new Intent(this, TotpEnrollmentActivity.class));
            }).show();
    }

    private void showTotpExport() {
        String account=stateRepository.load().getAccount();
        new RelaySheet(this).setTitle("动态口令密钥")
            .setMessage("账号："+account+"\n\n用于在电脑端配置 bili-totp。请只粘贴到你信任的终端或密码管理器。\n\n“完整配置”同时包含算法、位数和时间间隔，可直接用于 bili-totp 手动导入。")
            .setNegativeButton("取消",null)
            .setNeutralButton("复制完整配置",(dialog,which)->copyTotp(account,true))
            .setPositiveButton("复制密钥",(dialog,which)->copyTotp(account,false)).show();
    }

    private void copyTotp(String account,boolean full) {
        try {
            TotpConfiguration configuration=new AndroidKeystoreTotpSecretStore(this).get(account);
            if(configuration==null)throw new IllegalStateException("Missing TOTP configuration");
            SensitiveClipboard.copy(this,full?TotpExport.uri(account,configuration):TotpExport.secret(configuration));
            statusView.setText(full?"完整配置已复制，可粘贴到电脑端 bili-totp。":"密钥已复制，请妥善保管剪贴板内容。");
            android.widget.Toast.makeText(this,full?"已复制动态口令完整配置":"已复制动态口令密钥",android.widget.Toast.LENGTH_SHORT).show();
        } catch(RuntimeException unavailable) {
            statusView.setText("暂时无法读取动态口令密钥，请检查账号配置。");
            android.widget.Toast.makeText(this,"复制失败，请检查账号配置后重试",android.widget.Toast.LENGTH_LONG).show();
        }
    }

    public void showRelayCredentialDialog(@Nullable ConnectionShortcut shortcut) {
        LinearLayout form = new LinearLayout(this);
        form.setOrientation(LinearLayout.VERTICAL);
        TextView account = new TextView(this);
        account.setText(getString(R.string.mobile_relay_credential_account, stateRepository.load().getAccount()));
        EditText password = shortcutField(R.string.enrollment_password_hint, "");
        password.setInputType(android.text.InputType.TYPE_CLASS_TEXT |
            android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD);
        password.setSaveEnabled(false);
        CheckBox save = new CheckBox(this);
        save.setText(R.string.enrollment_save_password);
        form.addView(account);
        form.addView(password);
        RelayUi.checkbox(save);
        form.addView(save);
        AlertDialog dialog = new RelaySheet(this)
            .setTitle(R.string.mobile_relay_credential_update)
            .setMessage(R.string.mobile_relay_credential_prompt)
            .setView(RelayUi.formScroll(this,form))
            .setNegativeButton(R.string.mobile_relay_cancel, null)
            .setPositiveButton(R.string.mobile_relay_credential_continue, null).create();
        dialog.setOnDismissListener(ignored -> password.setText(""));
        RelayUi.sheet(dialog);
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
            if (password.length() == 0) { password.setError(getString(R.string.enrollment_missing_credentials)); return; }
            char[] value = new char[password.length()];
            password.getText().getChars(0, password.length(), value, 0);
            boolean remember = save.isChecked();
            password.setText("");
            dialog.dismiss();
            connect(shortcut, value, remember);
        });
    }

    private void showDeviceKeyRecoveryDialog() {
        new RelaySheet(this).destructive()
            .setTitle(R.string.mobile_relay_device_key_recovery_title)
            .setMessage(R.string.mobile_relay_device_key_recovery_message)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.mobile_relay_device_key_reset, (dialog, which) -> {
                desktopVault.resetDeviceKeyAsync(
                    () -> new DeviceSshKeyManager(getApplicationContext()).resetAfterConfirmation(),
                    success -> runOnUiThread(() -> {
                        if (!isFinishing() && !isDestroyed()) statusView.setText(success
                            ? R.string.mobile_relay_device_key_reset_done : R.string.mobile_relay_device_key_reset_failed);
                    }));
            })
            .show();
    }

    private void continueSetup() {
        OnboardingState state = stateRepository.load();
        if (!state.isTotpConfigured() || state.isComplete()) {
            startActivity(new Intent(this, TotpEnrollmentActivity.class));
            return;
        }
        configureRuntime(state);
    }

    private void configureRuntime(OnboardingState state) {
        if (provisioning) return;
        provisioning = true;
        // Migrate older false COMPLETE records without changing credentials or shortcuts.
        stateRepository.save(new OnboardingState(OnboardingState.Step.RUNTIME,
            state.getAccount(), state.getRelayPort(), state.isTotpConfigured(), false));
        renderState(stateRepository.load());
        renderShortcuts();
        setConnectionControlsEnabled(false);
        statusView.setText(R.string.mobile_relay_provisioning);
        findViewById(R.id.mobile_relay_terminal_button).setEnabled(false);
        new Thread(() -> {
            try {
                new RuntimeSetup(this).prepare(state.getAccount());
                stateRepository.save(new OnboardingState(OnboardingState.Step.COMPLETE,
                    state.getAccount(), state.getRelayPort(), true, true));
                runOnUiThread(() -> {
                    provisioning = false;
                    if (isFinishing() || isDestroyed()) return;
                    renderState(stateRepository.load());
                    renderShortcuts();
                    setConnectionControlsEnabled(!CONNECTING.get());
                    findViewById(R.id.mobile_relay_terminal_button).setEnabled(true);
                    statusView.setText("连接环境已就绪，可以连接机器。");
                    RelayTunnelService.ensureStarted(this, true);
                });
            } catch (RuntimeException error) {
                runOnUiThread(() -> {
                    provisioning = false;
                    if (isFinishing() || isDestroyed()) return;
                    setConnectionControlsEnabled(!CONNECTING.get());
                    findViewById(R.id.mobile_relay_terminal_button).setEnabled(true);
                    statusView.setText(R.string.mobile_relay_provision_failed);
                });
            }
        }, "mobile-relay-provision").start();
    }
}
