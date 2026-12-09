package com.termux.app.mobile;

import android.app.AlertDialog;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.text.InputType;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.Spinner;
import android.widget.TextView;

import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;

import com.termux.R;
import com.termux.app.TermuxActivity;
import com.termux.app.TermuxService;
import com.termux.app.mobile.enrollment.TotpEnrollmentActivity;
import com.termux.app.mobile.phonekey.PhoneKeyManagerActivity;
import com.termux.app.mobile.runtime.RuntimeProvisioner;
import com.termux.app.mobile.runtime.PhoneSshAuthorizer;
import com.termux.app.mobile.shortcut.ConnectionShortcut;
import com.termux.app.mobile.shortcut.ConnectionShortcutRepository;
import com.termux.app.mobile.totp.AndroidKeystoreTotpSecretStore;
import com.termux.app.mobile.totp.TotpCodeWindow;
import com.termux.app.mobile.totp.TotpConfiguration;
import com.termux.shared.termux.TermuxConstants;

import java.io.File;
import java.util.List;
import java.util.UUID;

import static com.termux.shared.termux.TermuxConstants.TERMUX_APP.TERMUX_SERVICE;

public final class MobileRelayActivity extends AppCompatActivity {

    private OnboardingStateRepository stateRepository;
    private ConnectionShortcutRepository shortcutRepository;
    private TextView statusView;
    private Spinner shortcutSpinner;

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_mobile_relay);
        stateRepository = new OnboardingStateRepository(this);
        shortcutRepository = new ConnectionShortcutRepository(this);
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
        renderState(stateRepository.load());
        renderShortcuts();
    }

    private void renderState(OnboardingState state) {
        Button setupButton = findViewById(R.id.mobile_relay_setup_button);
        findViewById(R.id.mobile_relay_authorize_key_button).setEnabled(state.isComplete());
        if (state.isComplete()) {
            statusView.setText(R.string.mobile_relay_status_ready);
            setupButton.setText(R.string.mobile_relay_reconfigure);
            new Thread(() -> {
                RuntimeProvisioner.Status runtimeStatus = new RuntimeProvisioner(this).status();
                runOnUiThread(() -> statusView.setText(runtimeStatus == RuntimeProvisioner.Status.RUNNING ?
                    R.string.mobile_relay_status_running : R.string.mobile_relay_status_stopped));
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
        boolean canConnect = stateRepository.isComplete() && selected != null;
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
        EditText host = shortcutField(R.string.mobile_relay_shortcut_host,
            existing == null ? "" : existing.getHost());
        EditText user = shortcutField(R.string.mobile_relay_shortcut_user,
            existing == null ? "" : existing.getUser());
        form.addView(name);
        form.addView(host);
        form.addView(user);
        new AlertDialog.Builder(this)
            .setTitle(existing == null ? R.string.mobile_relay_add_shortcut : R.string.mobile_relay_edit_shortcut)
            .setView(form)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.mobile_relay_shortcut_save, (dialog, which) -> {
                try {
                    String id = existing == null ? UUID.randomUUID().toString() : existing.getId();
                    ConnectionShortcut shortcut = new ConnectionShortcut(id, name.getText().toString(),
                        host.getText().toString(), user.getText().toString());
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
        statusView.setText(R.string.mobile_relay_connecting);
        new Thread(() -> {
            try {
                OnboardingState state = stateRepository.load();
                RuntimeProvisioner provisioner = new RuntimeProvisioner(this);
                provisioner.provision();
                provisioner.configureConnection(state.getAccount(), shortcut);
                TotpConfiguration totp = new AndroidKeystoreTotpSecretStore(this).get(state.getAccount());
                if (totp == null) throw new IllegalStateException("Missing TOTP configuration");
                provisioner.writeEphemeralTotpCodes(
                    TotpCodeWindow.create(totp, System.currentTimeMillis() / 1000L));
                File command = new File(TermuxConstants.TERMUX_HOME_DIR, ".local/bin/connect-target");
                Uri commandUri = new Uri.Builder()
                    .scheme(TERMUX_SERVICE.URI_SCHEME_SERVICE_EXECUTE)
                    .path(command.getAbsolutePath()).build();
                Intent execute = new Intent(TERMUX_SERVICE.ACTION_SERVICE_EXECUTE, commandUri);
                execute.setClass(this, TermuxService.class);
                execute.putExtra(TERMUX_SERVICE.EXTRA_SHELL_NAME, "relay-" + shortcut.getId());
                execute.putExtra(TERMUX_SERVICE.EXTRA_SHELL_CREATE_MODE, "no-shell-with-name");
                execute.putExtra(TERMUX_SERVICE.EXTRA_COMMAND_LABEL, shortcut.getName());
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(execute);
                else startService(execute);
            } catch (RuntimeException error) {
                runOnUiThread(() -> statusView.setText(R.string.mobile_relay_connect_failed));
            }
        }, "mobile-relay-connect").start();
    }

    private void continueSetup() {
        OnboardingState state = stateRepository.load();
        if (!state.isTotpConfigured()) {
            startActivity(new Intent(this, TotpEnrollmentActivity.class));
            return;
        }
        EditText input = new EditText(this);
        input.setInputType(InputType.TYPE_CLASS_NUMBER);
        if (state.getRelayPort() > 0) input.setText(String.valueOf(state.getRelayPort()));
        new AlertDialog.Builder(this)
            .setTitle(R.string.mobile_relay_relay_port_title)
            .setView(input)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.mobile_relay_apply, (dialog, which) -> {
                try {
                    int relayPort = Integer.parseInt(input.getText().toString());
                    configureRuntime(state, relayPort);
                } catch (NumberFormatException invalid) {
                    statusView.setText(R.string.mobile_relay_invalid_port);
                }
            }).show();
    }

    private void configureRuntime(OnboardingState state, int relayPort) {
        statusView.setText(R.string.mobile_relay_provisioning);
        new Thread(() -> {
            try {
                RuntimeProvisioner provisioner = new RuntimeProvisioner(this);
                provisioner.provision();
                new PhoneSshAuthorizer().ensurePolicy();
                provisioner.configure(state.getAccount(), relayPort);
                stateRepository.save(new OnboardingState(OnboardingState.Step.COMPLETE,
                    state.getAccount(), relayPort, true, true));
                provisioner.start();
                runOnUiThread(() -> renderState(stateRepository.load()));
            } catch (RuntimeException error) {
                runOnUiThread(() -> statusView.setText(R.string.mobile_relay_provision_failed));
            }
        }, "mobile-relay-provision").start();
    }
}
