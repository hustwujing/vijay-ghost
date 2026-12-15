package com.termux.app.mobile;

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
import com.termux.app.TermuxActivity;
import com.termux.app.mobile.enrollment.TotpEnrollmentActivity;
import com.termux.app.mobile.credential.AndroidKeystoreRelayCredentialStore;
import com.termux.app.mobile.credential.RelayCredentialStore;
import com.termux.app.mobile.runtime.RelayAuthenticator;
import com.termux.app.mobile.runtime.RelayConnectionController;
import com.termux.app.mobile.phonekey.PhoneKeyManagerActivity;
import com.termux.app.mobile.runtime.RuntimeProvisioner;
import com.termux.app.mobile.runtime.PhoneSshAuthorizer;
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


public final class MobileRelayActivity extends AppCompatActivity {

    private OnboardingStateRepository stateRepository;
    private ConnectionShortcutRepository shortcutRepository;
    private TextView statusView;
    private Spinner shortcutSpinner;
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
        connectionOperation = (ConnectionOperation) getLastCustomNonConfigurationInstance();
        boolean fresh = connectionOperation == null;
        if (fresh) connectionOperation = new ConnectionOperation();
        setContentView(R.layout.activity_mobile_relay);
        stateRepository = new OnboardingStateRepository(this);
        shortcutRepository = new ConnectionShortcutRepository(this);
        credentialStore = new AndroidKeystoreRelayCredentialStore(this);
        if (fresh && !CONNECTING.get()) new DeviceSshKeyManager(this).clearStagedPrivateKey();
        statusView = findViewById(R.id.mobile_relay_status);
        shortcutSpinner = findViewById(R.id.mobile_relay_shortcut_spinner);

        Button setupButton = findViewById(R.id.mobile_relay_setup_button);
        Button connectButton = findViewById(R.id.mobile_relay_connect_button);
        Button addShortcutButton = findViewById(R.id.mobile_relay_add_shortcut_button);
        Button editShortcutButton = findViewById(R.id.mobile_relay_edit_shortcut_button);
        Button authorizeKeyButton = findViewById(R.id.mobile_relay_authorize_key_button);
        Button terminalButton = findViewById(R.id.mobile_relay_terminal_button);
        setupButton.setOnClickListener(view -> continueSetup());
        connectButton.setOnClickListener(view -> launchConnection());
        findViewById(R.id.mobile_relay_credentials_button).setOnClickListener(view ->
            showCredentialActions());
        addShortcutButton.setOnClickListener(view -> showShortcutDialog(null));
        editShortcutButton.setOnClickListener(view -> showShortcutDialog(shortcutRepository.selected()));
        authorizeKeyButton.setOnClickListener(view ->
            startActivity(new Intent(this, PhoneKeyManagerActivity.class)));
        shortcutSpinner.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(AdapterView<?> parent, android.view.View view, int position, long id) {
                Object selected = parent.getItemAtPosition(position);
                if (selected instanceof ConnectionShortcut) shortcutRepository.select(((ConnectionShortcut) selected).getId());
            }
            @Override public void onNothingSelected(AdapterView<?> parent) { }
        });
        terminalButton.setOnClickListener(view ->
            startActivity(new Intent(this, TermuxActivity.class)));
    }

    @Override
    protected void onResume() {
        super.onResume();
        OnboardingState state = stateRepository.load();
        renderState(state);
        renderShortcuts();
        setConnectionControlsEnabled(!CONNECTING.get());
        if (CONNECTING.get()) statusView.setText(R.string.mobile_relay_connecting);
        connectionOperation.attach(this);
        if (state.needsRuntimeProvisioning() && !provisioning) configureRuntime(state);
    }

    @Override public Object onRetainCustomNonConfigurationInstance() { return connectionOperation; }

    @Override protected void onPause() {
        connectionOperation.detach();
        super.onPause();
    }

    @Override protected void onDestroy() {
        if (!isChangingConfigurations()) connectionOperation.abandon();
        super.onDestroy();
    }

    private void setConnectionControlsEnabled(boolean enabled) {
        findViewById(R.id.mobile_relay_credentials_button).setEnabled(enabled && stateRepository.isComplete());
        findViewById(R.id.mobile_relay_setup_button).setEnabled(enabled);
    }

    private void renderState(OnboardingState state) {
        Button setupButton = findViewById(R.id.mobile_relay_setup_button);
        findViewById(R.id.mobile_relay_authorize_key_button).setEnabled(state.isComplete());
        findViewById(R.id.mobile_relay_credentials_button).setEnabled(state.isComplete());
        if (state.isComplete()) {
            statusView.setText(R.string.mobile_relay_status_ready);
            setupButton.setText(R.string.mobile_relay_reconfigure);
            new Thread(() -> {
                RuntimeProvisioner provisioner = new RuntimeProvisioner(this);
                int allocatedPort = provisioner.getAllocatedPort();
                RuntimeProvisioner.Status runtimeStatus = allocatedPort == 0 ?
                    RuntimeProvisioner.Status.STOPPED : provisioner.status();
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed() || CONNECTING.get()) return;
                    if (allocatedPort == 0) statusView.setText(R.string.mobile_relay_status_waiting_connection);
                    else statusView.setText(runtimeStatus == RuntimeProvisioner.Status.RUNNING ?
                        R.string.mobile_relay_status_running : R.string.mobile_relay_status_stopped);
                });
            }, "mobile-relay-status").start();
        } else {
            statusView.setText(R.string.mobile_relay_status_setup_required);
            setupButton.setText(state.isTotpConfigured() ?
                R.string.mobile_relay_configure_relay : R.string.mobile_relay_begin_setup);
        }
    }

    private void renderShortcuts() {
        List<ConnectionShortcut> shortcuts = shortcutRepository.list();
        ArrayAdapter<ConnectionShortcut> adapter = new ArrayAdapter<>(this,
            android.R.layout.simple_spinner_item, shortcuts);
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        shortcutSpinner.setAdapter(adapter);
        ConnectionShortcut selected = shortcutRepository.selected();
        if (selected != null) {
            for (int index = 0; index < shortcuts.size(); index++) {
                if (shortcuts.get(index).getId().equals(selected.getId())) {
                    shortcutSpinner.setSelection(index, false);
                    break;
                }
            }
        }
        boolean canConnect = stateRepository.isComplete() && selected != null && !CONNECTING.get();
        findViewById(R.id.mobile_relay_connect_button).setEnabled(canConnect);
        findViewById(R.id.mobile_relay_edit_shortcut_button).setEnabled(selected != null);
    }

    private void showShortcutDialog(ConnectionShortcut existing) {
        LinearLayout form = new LinearLayout(this);
        form.setOrientation(LinearLayout.VERTICAL);
        int padding = (int) (20 * getResources().getDisplayMetrics().density);
        form.setPadding(padding, 0, padding, 0);
        EditText name = shortcutField(R.string.mobile_relay_shortcut_name,
            existing == null ? "" : existing.getName());
        Spinner type = new Spinner(this);
        type.setAdapter(new ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item,
            new String[]{getString(R.string.mobile_relay_shortcut_type_bastion),
                getString(R.string.mobile_relay_shortcut_type_ssh)}));
        EditText host = shortcutField(R.string.mobile_relay_shortcut_host,
            existing == null ? "" : existing.getHost());
        EditText user = shortcutField(R.string.mobile_relay_shortcut_user,
            existing == null ? "" : existing.getUser());
        form.addView(name);
        form.addView(type);
        form.addView(host);
        form.addView(user);
        type.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                boolean bastion = position == 0;
                host.setHint(bastion ? R.string.mobile_relay_shortcut_bastion :
                    R.string.mobile_relay_shortcut_host);
                user.setVisibility(bastion ? View.GONE : View.VISIBLE);
                if (bastion) user.setText("");
            }
            @Override public void onNothingSelected(AdapterView<?> parent) { }
        });
        type.setSelection(existing != null && existing.getType() == ConnectionShortcut.Type.SSH ? 1 : 0);
        new AlertDialog.Builder(this)
            .setTitle(existing == null ? R.string.mobile_relay_add_shortcut : R.string.mobile_relay_edit_shortcut)
            .setView(form)
            .setNegativeButton(R.string.mobile_relay_cancel, null)
            .setPositiveButton(R.string.mobile_relay_shortcut_save, (dialog, which) -> {
                try {
                    String id = existing == null ? UUID.randomUUID().toString() : existing.getId();
                    ConnectionShortcut.Type shortcutType = type.getSelectedItemPosition() == 0 ?
                        ConnectionShortcut.Type.BASTION : ConnectionShortcut.Type.SSH;
                    ConnectionShortcut shortcut = new ConnectionShortcut(id, name.getText().toString(),
                        shortcutType, host.getText().toString(), user.getText().toString());
                    shortcutRepository.save(shortcut);
                    shortcutRepository.select(shortcut.getId());
                    renderShortcuts();
                } catch (IllegalArgumentException invalid) {
                    statusView.setText(R.string.mobile_relay_shortcut_invalid);
                }
            }).show();
    }

    private EditText shortcutField(int hint, String value) {
        EditText input = new EditText(this);
        input.setHint(hint);
        input.setSingleLine(true);
        input.setText(value);
        input.setLayoutParams(new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return input;
    }

    private void launchConnection() {
        ConnectionShortcut shortcut = shortcutRepository.selected();
        if (shortcut == null) return;
        connect(shortcut, null, false);
    }

    private void connect(@Nullable ConnectionShortcut shortcut, @Nullable char[] password, boolean save) {
        if (!connectionOperation.begin()) {
            if (password != null) Arrays.fill(password, '\0');
            return;
        }
        findViewById(R.id.mobile_relay_connect_button).setEnabled(false);
        setConnectionControlsEnabled(false);
        statusView.setText(R.string.mobile_relay_connecting);
        new Thread(() -> {
            Consumer<MobileRelayActivity> result = activity ->
                activity.statusView.setText(R.string.mobile_relay_connect_failed);
            try {
                OnboardingState state = stateRepository.load();
                RuntimeProvisioner provisioner = new RuntimeProvisioner(this);
                provisioner.provision();
                if (shortcut == null) provisioner.configureRelay(state.getAccount());
                else provisioner.configureConnection(state.getAccount(), shortcut);
                TotpConfiguration totp = new AndroidKeystoreTotpSecretStore(this).get(state.getAccount());
                if (totp == null) throw new IllegalStateException("Missing TOTP configuration");
                provisioner.writeEphemeralTotpCodes(
                    TotpCodeWindow.create(totp, System.currentTimeMillis() / 1000L));
                RelayConnectionController controller = new RelayConnectionController(
                    credentialStore, new RelayAuthenticator());
                RelayConnectionController.Outcome outcome = password == null ?
                    controller.connectSaved(state.getAccount()) :
                    controller.connectProvided(state.getAccount(), password, save);
                if (outcome != RelayConnectionController.Outcome.CONNECTED) {
                    result = activity -> {
                        if (outcome == RelayConnectionController.Outcome.NEEDS_CREDENTIAL)
                            activity.showRelayCredentialDialog(shortcut);
                        else activity.statusView.setText(R.string.mobile_relay_auth_unavailable);
                    };
                    return;
                }
                if (shortcut == null) {
                    result = activity -> activity.statusView.setText(R.string.mobile_relay_credential_verified);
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
                result = activity -> activity.startActivity(terminal);
            } catch (DeviceKeyRecoveryRequiredException recoveryRequired) {
                result = MobileRelayActivity::showDeviceKeyRecoveryDialog;
            } catch (RuntimeException error) {
                // Keep the generic failure result; never expose credential-bearing errors.
            } finally {
                if (password != null) Arrays.fill(password, '\0');
                Consumer<MobileRelayActivity> completion = result;
                runOnUiThread(() -> connectionOperation.complete(completion, () -> {
                    if (shortcut != null && shortcut.getType() == ConnectionShortcut.Type.SSH)
                        new DeviceSshKeyManager(this).clearStagedPrivateKey();
                }));
            }
        }, "mobile-relay-connect").start();
    }

    private void showCredentialActions() {
        new AlertDialog.Builder(this).setTitle(R.string.mobile_relay_credentials)
            .setItems(new String[]{getString(R.string.mobile_relay_credential_update),
                getString(R.string.mobile_relay_credential_delete),
                getString(R.string.mobile_relay_account_change)}, (dialog, which) -> {
                if (which == 0) showRelayCredentialDialog(null);
                else if (which == 1) {
                    credentialStore.delete(stateRepository.load().getAccount());
                    statusView.setText(R.string.mobile_relay_credential_deleted);
                } else startActivity(new Intent(this, TotpEnrollmentActivity.class));
            }).show();
    }

    private void showRelayCredentialDialog(@Nullable ConnectionShortcut shortcut) {
        LinearLayout form = new LinearLayout(this);
        form.setOrientation(LinearLayout.VERTICAL);
        int padding = (int) (20 * getResources().getDisplayMetrics().density);
        form.setPadding(padding, 0, padding, 0);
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
        form.addView(save);
        AlertDialog dialog = new AlertDialog.Builder(this)
            .setTitle(R.string.mobile_relay_credential_update)
            .setMessage(R.string.mobile_relay_credential_prompt)
            .setView(form)
            .setNegativeButton(R.string.mobile_relay_cancel, null)
            .setPositiveButton(R.string.mobile_relay_credential_continue, null).create();
        dialog.setOnDismissListener(ignored -> password.setText(""));
        dialog.show();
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
        new AlertDialog.Builder(this)
            .setTitle(R.string.mobile_relay_device_key_recovery_title)
            .setMessage(R.string.mobile_relay_device_key_recovery_message)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.mobile_relay_device_key_reset, (dialog, which) -> {
                new DeviceSshKeyManager(this).resetAfterConfirmation();
                statusView.setText(R.string.mobile_relay_device_key_reset_done);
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
        statusView.setText(R.string.mobile_relay_provisioning);
        new Thread(() -> {
            try {
                RuntimeProvisioner provisioner = new RuntimeProvisioner(this);
                provisioner.provision();
                new PhoneSshAuthorizer().ensurePolicy();
                provisioner.configure(state.getAccount(), 0);
                stateRepository.save(new OnboardingState(OnboardingState.Step.COMPLETE,
                    state.getAccount(), 0, true, true));
                runOnUiThread(() -> {
                    provisioning = false;
                    renderState(stateRepository.load());
                    renderShortcuts();
                });
            } catch (RuntimeException error) {
                runOnUiThread(() -> {
                    provisioning = false;
                    statusView.setText(R.string.mobile_relay_provision_failed);
                });
            }
        }, "mobile-relay-provision").start();
    }
}
