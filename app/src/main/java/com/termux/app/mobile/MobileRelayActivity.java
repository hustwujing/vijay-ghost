package com.termux.app.mobile;

import android.app.AlertDialog;
import android.content.Intent;
import android.os.Bundle;
import android.text.InputType;
import android.widget.Button;
import android.widget.EditText;
import android.widget.TextView;

import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;

import com.termux.R;
import com.termux.app.TermuxActivity;
import com.termux.app.mobile.enrollment.TotpEnrollmentActivity;
import com.termux.app.mobile.runtime.RuntimeProvisioner;

public final class MobileRelayActivity extends AppCompatActivity {

    private OnboardingStateRepository stateRepository;
    private TextView statusView;

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_mobile_relay);
        stateRepository = new OnboardingStateRepository(this);
        statusView = findViewById(R.id.mobile_relay_status);

        Button setupButton = findViewById(R.id.mobile_relay_setup_button);
        Button terminalButton = findViewById(R.id.mobile_relay_terminal_button);
        setupButton.setOnClickListener(view -> continueSetup());
        terminalButton.setOnClickListener(view ->
            startActivity(new Intent(this, TermuxActivity.class)));
    }

    @Override
    protected void onResume() {
        super.onResume();
        renderState(stateRepository.load());
    }

    private void renderState(OnboardingState state) {
        Button setupButton = findViewById(R.id.mobile_relay_setup_button);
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
