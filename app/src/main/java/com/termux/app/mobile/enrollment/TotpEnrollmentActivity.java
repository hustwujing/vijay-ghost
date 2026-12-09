package com.termux.app.mobile.enrollment;

import android.annotation.SuppressLint;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.view.View;
import android.webkit.WebResourceRequest;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.EditText;
import android.widget.TextView;

import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;

import com.termux.R;
import com.termux.app.mobile.OnboardingState;
import com.termux.app.mobile.OnboardingStateRepository;
import com.termux.app.mobile.totp.AndroidKeystoreTotpSecretStore;
import com.termux.app.mobile.totp.TotpConfiguration;
import com.termux.app.mobile.totp.TotpParser;
import com.termux.app.mobile.totp.TotpSecretStore;

import java.util.Arrays;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class TotpEnrollmentActivity extends AppCompatActivity {

    private static final String RESET_CALLBACK =
        "https://dashboard-mng.biliapi.net/api/v4/user/wechat_reset_token?redirect_uri=" +
            "http%3A%2F%2Fdashboard-mng.bilibili.co%2F";
    private static final String WECOM_RESET_URL =
        "https://open.work.weixin.qq.com/wwopen/sso/qrConnect?agentid=1000201&appid=" +
            "wx0833ac9926284fa5&redirect_uri=" + Uri.encode(RESET_CALLBACK);

    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private DashboardApi dashboardApi;
    private TotpSecretStore secretStore;
    private OnboardingStateRepository stateRepository;
    private EditText accountInput;
    private EditText passwordInput;
    private TextView status;
    private Button actionButton;
    private WebView webView;
    private char[] pendingPassword;

    @SuppressLint("SetJavaScriptEnabled")
    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_totp_enrollment);
        dashboardApi = new DashboardApi();
        secretStore = new AndroidKeystoreTotpSecretStore(this);
        stateRepository = new OnboardingStateRepository(this);
        accountInput = findViewById(R.id.enrollment_account);
        passwordInput = findViewById(R.id.enrollment_password);
        status = findViewById(R.id.enrollment_status);
        actionButton = findViewById(R.id.enrollment_action);
        webView = findViewById(R.id.enrollment_webview);
        webView.getSettings().setJavaScriptEnabled(true);
        webView.getSettings().setDomStorageEnabled(true);
        webView.setWebViewClient(new EnrollmentWebViewClient());
        actionButton.setOnClickListener(view -> beginEnrollment());
    }

    private void beginEnrollment() {
        String account = accountInput.getText().toString().trim();
        clearPendingPassword();
        pendingPassword = passwordInput.getText().toString().toCharArray();
        if (account.isEmpty() || pendingPassword.length == 0) {
            status.setText(R.string.enrollment_missing_credentials);
            return;
        }
        actionButton.setEnabled(false);
        status.setText(R.string.enrollment_contacting_dashboard);
        char[] requestPassword = pendingPassword.clone();
        executor.execute(() -> {
            EnrollmentResult result = dashboardApi.beginEnrollment(account, requestPassword);
            runOnUiThread(() -> handleResult(account, result));
        });
    }

    private void handleResult(String account, EnrollmentResult result) {
        actionButton.setEnabled(true);
        if (result.getStatus() == EnrollmentResult.Status.SUCCESS) {
            saveEnrollment(account, result.getOtpauth());
        } else if (result.getStatus() == EnrollmentResult.Status.RESET_REQUIRED) {
            status.setText(R.string.enrollment_reset_required);
            webView.setVisibility(View.VISIBLE);
            webView.loadUrl(WECOM_RESET_URL);
            actionButton.setText(R.string.enrollment_retry_after_confirmation);
        } else {
            status.setText(R.string.enrollment_failed);
        }
    }

    private void saveEnrollment(String account, String otpauth) {
        try {
            TotpConfiguration configuration = TotpParser.parse(otpauth);
            secretStore.put(account, configuration);
            OnboardingState previous = stateRepository.load();
            stateRepository.save(new OnboardingState(OnboardingState.Step.RELAY, account,
                previous.getRelayPort(), true, previous.isRuntimeProvisioned()));
            passwordInput.setText("");
            clearPendingPassword();
            status.setText(R.string.enrollment_success);
            setResult(RESULT_OK);
            actionButton.setText(R.string.enrollment_done);
            actionButton.setOnClickListener(view -> finish());
        } catch (RuntimeException invalidSecret) {
            status.setText(R.string.enrollment_invalid_seed);
        }
    }

    private void inspectPageForOtpauth() {
        String script = "(function(){const s=document.documentElement.innerHTML.match(/otpauth:\\/\\/[^\\s\\\"'<>]+/i);" +
            "return s?s[0].replace(/&amp;/g,'&'):null;})()";
        webView.evaluateJavascript(script, value -> {
            if (value == null || "null".equals(value)) return;
            String unquoted = value.replaceFirst("^\\\"", "").replaceFirst("\\\"$", "")
                .replace("\\u0026", "&").replace("\\/", "/");
            saveEnrollment(accountInput.getText().toString().trim(), unquoted);
        });
    }

    private void clearPendingPassword() {
        if (pendingPassword != null) Arrays.fill(pendingPassword, '\0');
        pendingPassword = null;
    }

    @Override
    protected void onDestroy() {
        clearPendingPassword();
        executor.shutdownNow();
        webView.destroy();
        super.onDestroy();
    }

    private final class EnrollmentWebViewClient extends WebViewClient {
        @Override
        public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
            String url = request.getUrl().toString();
            if (EnrollmentUrlPolicy.isAllowed(url)) return false;
            startActivity(new Intent(Intent.ACTION_VIEW, request.getUrl()));
            return true;
        }

        @Override
        public void onPageFinished(WebView view, String url) {
            super.onPageFinished(view, url);
            if (EnrollmentUrlPolicy.isAllowed(url)) inspectPageForOtpauth();
        }
    }
}
