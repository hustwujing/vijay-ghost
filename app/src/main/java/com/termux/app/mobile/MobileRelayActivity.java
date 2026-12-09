package com.termux.app.mobile;

import android.content.Intent;
import android.os.Bundle;
import android.widget.Button;
import android.widget.TextView;

import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;

import com.termux.R;
import com.termux.app.TermuxActivity;
import com.termux.app.mobile.enrollment.TotpEnrollmentActivity;

public final class MobileRelayActivity extends AppCompatActivity {

    private OnboardingStateRepository stateRepository;

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_mobile_relay);
        stateRepository = new OnboardingStateRepository(this);

        Button setupButton = findViewById(R.id.mobile_relay_setup_button);
        Button terminalButton = findViewById(R.id.mobile_relay_terminal_button);
        setupButton.setOnClickListener(view ->
            startActivity(new Intent(this, TotpEnrollmentActivity.class)));
        terminalButton.setOnClickListener(view ->
            startActivity(new Intent(this, TermuxActivity.class)));
    }

    @Override
    protected void onResume() {
        super.onResume();
        renderState(stateRepository.load());
    }

    private void renderState(OnboardingState state) {
        TextView status = findViewById(R.id.mobile_relay_status);
        Button setupButton = findViewById(R.id.mobile_relay_setup_button);
        if (state.isComplete()) {
            status.setText(R.string.mobile_relay_status_ready);
            setupButton.setText(R.string.mobile_relay_reconfigure);
        } else {
            status.setText(R.string.mobile_relay_status_setup_required);
            setupButton.setText(R.string.mobile_relay_begin_setup);
        }
    }
}
