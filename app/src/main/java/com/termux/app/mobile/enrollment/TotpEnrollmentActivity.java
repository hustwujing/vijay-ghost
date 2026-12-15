package com.termux.app.mobile.enrollment;

import android.annotation.SuppressLint;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.view.View;
import android.view.ViewStub;
import android.view.WindowManager;
import android.webkit.WebResourceRequest;
import android.webkit.CookieManager;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.TextView;
import android.view.inputmethod.InputMethodManager;
import android.content.Context;

import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;

import com.termux.R;
import com.termux.app.mobile.OnboardingState;
import com.termux.app.mobile.OnboardingStateRepository;
import com.termux.app.mobile.MobileRelayActivity;
import com.termux.app.mobile.ui.RelayUi;
import com.termux.app.mobile.ui.RelayScreens;
import com.termux.app.mobile.credential.AndroidKeystoreRelayCredentialStore;
import com.termux.app.mobile.credential.RelayCredentialStore;
import com.termux.app.mobile.totp.AndroidKeystoreTotpSecretStore;
import com.termux.app.mobile.totp.TotpConfiguration;
import com.termux.app.mobile.totp.TotpParser;
import com.termux.app.mobile.totp.TotpSecretStore;

import org.json.JSONArray;

import java.util.Arrays;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class TotpEnrollmentActivity extends AppCompatActivity {

    private static final String DASHBOARD_LOGIN_URL = "https://dashboard-mng.bilibili.co/login.html";
    private static final String DASHBOARD_LOGIN_CALLBACK =
        "https://dashboard-mng.biliapi.net/api/v4/user/dashboard_login_by_wechat";
    private static final String DASHBOARD_WECOM_LOGIN_URL =
        "https://open.work.weixin.qq.com/wwopen/sso/qrConnect?agentid=1000201&appid=" +
            "wx0833ac9926284fa5&redirect_uri=" + Uri.encode(DASHBOARD_LOGIN_CALLBACK);

    private static final String RESET_CALLBACK =
        "https://dashboard-mng.biliapi.net/api/v4/user/wechat_reset_token?redirect_uri=" +
            "http%3A%2F%2Fdashboard-mng.bilibili.co%2F";
    private static final String WECOM_RESET_URL =
        "https://open.work.weixin.qq.com/wwopen/sso/qrConnect?agentid=1000201&appid=" +
            "wx0833ac9926284fa5&redirect_uri=" + Uri.encode(RESET_CALLBACK);

    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private DashboardApi dashboardApi;
    private TotpSecretStore secretStore;
    private RelayCredentialStore credentialStore;
    private OnboardingStateRepository stateRepository;
    private EditText accountInput;
    private EditText passwordInput;
    private CheckBox savePassword;
    private TextView status;
    private Button actionButton;
    private WebView webView;
    private char[] pendingPassword;
    private EnrollmentWebFlow webFlow;
    private boolean dashboardQrOpened;

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        RelayUi.prepare(this);
        setContentView(RelayScreens.enrollment(this));
        dashboardApi = new DashboardApi();
        secretStore = new AndroidKeystoreTotpSecretStore(this);
        credentialStore = new AndroidKeystoreRelayCredentialStore(this);
        stateRepository = new OnboardingStateRepository(this);
        accountInput = findViewById(R.id.enrollment_account);
        passwordInput = findViewById(R.id.enrollment_password);
        savePassword = findViewById(R.id.enrollment_save_password);
        status = findViewById(R.id.enrollment_status);
        actionButton = findViewById(R.id.enrollment_action);
        actionButton.setOnClickListener(view -> beginEnrollment());
        OnboardingState existing = stateRepository.load();
        if (!existing.getAccount().isEmpty()) {
            accountInput.setText(existing.getAccount());
            char[] saved = credentialStore.get(existing.getAccount());
            savePassword.setChecked(saved != null);
            if (saved != null) Arrays.fill(saved, '\0');
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private WebView ensureWebView() {
        if (webView != null) return webView;
        ViewStub stub = findViewById(R.id.enrollment_webview_stub);
        webView = (WebView) stub.inflate();
        webView.getSettings().setJavaScriptEnabled(true);
        webView.getSettings().setDomStorageEnabled(true);
        CookieManager.getInstance().setAcceptCookie(true);
        CookieManager.getInstance().setAcceptThirdPartyCookies(webView, true);
        webView.setWebViewClient(new EnrollmentWebViewClient());
        return webView;
    }

    private void beginEnrollment() {
        String account = accountInput.getText().toString().trim();
        clearPendingPassword();
        pendingPassword = passwordInput.getText().toString().toCharArray();
        if (account.isEmpty() || pendingPassword.length == 0) {
            status.setText(R.string.enrollment_missing_credentials);
            return;
        }
        accountInput.clearFocus();
        passwordInput.clearFocus();
        getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN);
        InputMethodManager inputMethod = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
        inputMethod.hideSoftInputFromWindow(passwordInput.getWindowToken(), 0);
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
            findViewById(R.id.mr_form).setVisibility(View.GONE);
            findViewById(R.id.mr_enrollment_body).setLayoutParams(new android.widget.LinearLayout.LayoutParams(-1,-2));
            webFlow = new EnrollmentWebFlow();
            dashboardQrOpened = false;
            status.setText(R.string.enrollment_dashboard_login_required);
            WebView enrollmentWebView = ensureWebView();
            enrollmentWebView.setVisibility(View.VISIBLE);
            enrollmentWebView.loadUrl(DASHBOARD_LOGIN_URL);
            actionButton.setEnabled(false);
            actionButton.setText(R.string.enrollment_waiting_for_confirmation);
        } else {
            findViewById(R.id.mr_form).setVisibility(View.VISIBLE);
            findViewById(R.id.mr_enrollment_body).setLayoutParams(new android.widget.LinearLayout.LayoutParams(-1,0,1));
            status.setText(result.getMessage());
        }
    }

    private void saveEnrollment(String account, String otpauth) {
        try {
            TotpConfiguration configuration = TotpParser.parse(otpauth);
            secretStore.put(account, configuration);
            OnboardingState previous = stateRepository.load();
            OnboardingState.Step nextStep = previous.isComplete() ?
                OnboardingState.Step.COMPLETE : OnboardingState.Step.RELAY;
            stateRepository.save(new OnboardingState(nextStep, account,
                previous.getRelayPort(), true, previous.isRuntimeProvisioned()));
            if (savePassword.isChecked()) credentialStore.put(account, pendingPassword);
            else credentialStore.delete(account);
            passwordInput.setText("");
            clearPendingPassword();
            setResult(RESULT_OK);
            // Older builds or rapid taps may have stacked enrollment screens.
            // Return to the existing home screen and remove all stale forms.
            startActivity(new Intent(this, MobileRelayActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP));
            finish();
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

    private void inspectEnrollmentPage(String url) {
        webView.evaluateJavascript("(function(){return document.body?document.body.innerText:'';})()", value -> {
            if (webFlow == null) return;
            String bodyText = decodeJavascriptString(value);
            handleWebAction(webFlow.onPage(url, bodyText));
        });
    }

    private void handleWebAction(EnrollmentWebFlow.Action action) {
        if (action == EnrollmentWebFlow.Action.OPEN_RESET) {
            status.setText(R.string.enrollment_opening_wecom);
            webView.loadUrl(WECOM_RESET_URL);
        } else if (action == EnrollmentWebFlow.Action.READY_TO_RETRY) {
            status.setText(R.string.enrollment_confirmation_complete);
            actionButton.setText(R.string.enrollment_retry_after_confirmation);
            actionButton.setEnabled(true);
            webView.setVisibility(View.GONE);
        }
    }

    private static String decodeJavascriptString(String value) {
        if (value == null || "null".equals(value)) return "";
        try {
            return new JSONArray("[" + value + "]").getString(0);
        } catch (Exception invalid) {
            return "";
        }
    }

    private void clearPendingPassword() {
        if (pendingPassword != null) Arrays.fill(pendingPassword, '\0');
        pendingPassword = null;
    }

    @Override
    protected void onDestroy() {
        clearPendingPassword();
        executor.shutdownNow();
        if (webView != null) webView.destroy();
        super.onDestroy();
    }

    private final class EnrollmentWebViewClient extends WebViewClient {
        @Override
        public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
            String url = request.getUrl().toString();
            if (webFlow != null) {
                EnrollmentWebFlow.Action action = webFlow.onPage(url, "");
                if (action != EnrollmentWebFlow.Action.WAIT) {
                    handleWebAction(action);
                    return true;
                }
            }
            if (EnrollmentUrlPolicy.isAllowed(url)) return false;
            String secureDashboard = EnrollmentUrlPolicy.secureDashboardRedirect(url);
            if (secureDashboard != null) {
                view.loadUrl(secureDashboard);
                return true;
            }
            startActivity(new Intent(Intent.ACTION_VIEW, request.getUrl()));
            return true;
        }

        @Override
        public void onPageFinished(WebView view, String url) {
            super.onPageFinished(view, url);
            if (EnrollmentUrlPolicy.isAllowed(url)) {
                if (!dashboardQrOpened && url.startsWith(DASHBOARD_LOGIN_URL)) {
                    view.postDelayed(() -> {
                        String current = view.getUrl();
                        if (!dashboardQrOpened && current != null && current.startsWith(DASHBOARD_LOGIN_URL)) {
                            dashboardQrOpened = true;
                            view.loadUrl(DASHBOARD_WECOM_LOGIN_URL);
                        }
                    }, 800);
                }
                inspectPageForOtpauth();
                inspectEnrollmentPage(url);
            }
        }
    }
}
