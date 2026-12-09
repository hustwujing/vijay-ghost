package com.termux.app.mobile.enrollment;

import android.annotation.SuppressLint;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.view.View;
import android.view.WindowManager;
import android.webkit.WebResourceRequest;
import android.webkit.CookieManager;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.EditText;
import android.widget.TextView;
import android.view.inputmethod.InputMethodManager;
import android.content.Context;

import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;

import com.termux.R;
import com.termux.app.mobile.OnboardingState;
import com.termux.app.mobile.OnboardingStateRepository;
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
    private EnrollmentWebFlow webFlow;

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
        CookieManager.getInstance().setAcceptCookie(true);
        CookieManager.getInstance().setAcceptThirdPartyCookies(webView, true);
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
            webFlow = new EnrollmentWebFlow();
            status.setText(R.string.enrollment_dashboard_login_required);
            webView.setVisibility(View.VISIBLE);
            webView.loadUrl(DASHBOARD_LOGIN_URL);
            actionButton.setEnabled(false);
            actionButton.setText(R.string.enrollment_waiting_for_confirmation);
        } else {
            status.setText(result.getMessage());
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

    private void inspectEnrollmentPage(String url) {
        webView.evaluateJavascript("(function(){return document.body?document.body.innerText:'';})()", value -> {
            if (webFlow == null) return;
            String bodyText = decodeJavascriptString(value);
            EnrollmentWebFlow.Action action = webFlow.onPage(url, bodyText);
            if (action == EnrollmentWebFlow.Action.OPEN_RESET) {
                status.setText(R.string.enrollment_opening_wecom);
                webView.loadUrl(WECOM_RESET_URL);
            } else if (action == EnrollmentWebFlow.Action.READY_TO_RETRY) {
                status.setText(R.string.enrollment_confirmation_complete);
                actionButton.setText(R.string.enrollment_retry_after_confirmation);
                actionButton.setEnabled(true);
            }
        });
    }

    private void presentDashboardQrOnly() {
        String script = "(function(){" +
            "if(location.pathname.indexOf('login')<0)return;" +
            "var id='mobile-relay-qr-style',s=document.getElementById(id);" +
            "if(!s){s=document.createElement('style');s.id=id;" +
            "s.textContent='html,body{margin:0!important;padding:0!important;width:100%!important;min-width:0!important;min-height:0!important;overflow:hidden!important;background:#fff!important}' +" +
            "'.loading-wrapper,.login-title,.btns,.bulletin-board,#account-content{display:none!important}' +" +
            "'.login-content{position:static!important;margin:0!important;width:100%!important;height:430px!important;min-height:0!important;background:none!important;z-index:0!important}' +" +
            "'#qrcode-content{display:block!important;position:static!important;width:100%!important;height:430px!important;margin:0!important;padding:0!important}' +" +
            "'#qrcode-content>div{position:relative!important;height:430px!important}' +" +
            "'#qrcode{position:relative!important;width:320px!important;height:420px!important;margin:0 auto!important;overflow:hidden!important}' +" +
            "'#qrcode iframe{position:absolute!important;top:-370px!important;max-width:none!important}' +" +
            "'#qrcode-timeout{left:50%!important;margin-left:-140px!important;top:60px!important}';" +
            "document.head.appendChild(s);}" +
            "var q=document.getElementById('qrcode'),f=q&&q.querySelector('iframe');" +
            "if(f){var w=Math.max(f.offsetWidth,parseFloat(f.getAttribute('width'))||0,parseFloat(getComputedStyle(f).width)||0);" +
            "f.style.left=(w>340?-(w-320):0)+'px';}" +
            "})()";
        webView.evaluateJavascript(script, null);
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
            if (EnrollmentUrlPolicy.isAllowed(url)) {
                presentDashboardQrOnly();
                view.postDelayed(TotpEnrollmentActivity.this::presentDashboardQrOnly, 400);
                view.postDelayed(TotpEnrollmentActivity.this::presentDashboardQrOnly, 1200);
                inspectPageForOtpauth();
                inspectEnrollmentPage(url);
            }
        }
    }
}
