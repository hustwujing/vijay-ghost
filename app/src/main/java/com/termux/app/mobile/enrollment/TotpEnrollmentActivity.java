package com.termux.app.mobile.enrollment;

import com.termux.app.mobile.ui.RelaySheet;

import android.annotation.SuppressLint;
import android.app.AlertDialog;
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
import com.termux.app.mobile.runtime.PendingRelayPassword;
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
    private Button migrate, reset;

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
        View root = getWindow().getDecorView();
        migrate = root.findViewWithTag("import_totp");
        reset = root.findViewWithTag("reset_totp");
        migrate.setOnClickListener(view -> showImport());
        reset.setOnClickListener(view -> confirmReset());
        OnboardingState existing = stateRepository.load();
        accountInput.setText(existing.getAccount());
        if (!existing.getAccount().isEmpty()) {
            try {
                char[] saved = credentialStore.get(existing.getAccount());
                savePassword.setChecked(saved != null);
                if (saved != null) Arrays.fill(saved, '\0');
            } catch (RuntimeException unavailable) {
                savePassword.setChecked(false);
            }
        }
        updateAction();
        accountInput.addTextChangedListener(new android.text.TextWatcher() {
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            public void afterTextChanged(android.text.Editable s) {}
            public void onTextChanged(CharSequence s, int start, int before, int count) {
                passwordInput.setText("");
                savePassword.setChecked(false);
                updateAction();
            }
        });
    }

    private boolean currentBinding() {
        OnboardingState state = stateRepository.load();
        return state.isTotpConfigured() && state.getAccount().equals(accountInput.getText().toString().trim());
    }

    private void updateAction() {
        boolean local = currentBinding();
        actionButton.setText(local ? "沿用本机动态口令" : "首次绑定");
        status.setText(local ? "已有动态口令，沿用时无需填写密码。修改密码请到设置中的“登录凭证”。"
            : "首次绑定请填写账号和密码。换手机可直接导入已有配置，无需重置。");
    }

    private String selectedAccount() {
        String account = accountInput.getText().toString().trim();
        if (account.matches("[A-Za-z0-9._-]{1,64}")) return account;
        accountInput.setError("请填写正确的 AD 账号");
        accountInput.requestFocus();
        return null;
    }

    private void reuseLocal() {
        String account = selectedAccount();
        if (account == null) return;
        try {
            OnboardingState existing = stateRepository.load();
            if (existing.isTotpConfigured() && account.equals(existing.getAccount()) && secretStore.get(account) != null) {
                returnHome();
                return;
            }
        } catch (RuntimeException unavailable) {
            status.setText("无法读取本机配置，请解锁设备后重试。");
            return;
        }
        status.setText("此账号没有可沿用的本机配置，请导入已有配置或首次绑定。");
    }

    private void showImport() {
        String account = selectedAccount();
        if (account == null) return;
        android.widget.LinearLayout body = RelayUi.column(this);
        int pad = RelayUi.dp(this, 20);
        body.setPadding(pad, 0, pad, pad);
        body.addView(RelayUi.text(this, "将已有的动态口令配置保存到 " + account +
            "。优先使用原设备导出的完整配置，或输入 Base32 密钥（默认 6 位、30 秒、SHA1）。请勿输入一次性验证码。", 14, R.color.mr_secondary, false));
        EditText input = RelayUi.field(this, "otpauth:// 或 Base32 密钥", "");
        input.setTag("totp_import_value");
        input.setInputType(android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD);
        input.setSaveEnabled(false);
        input.setFilters(new android.text.InputFilter[]{new android.text.InputFilter.LengthFilter(4097)});
        if (android.os.Build.VERSION.SDK_INT >= 26)
            input.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
        body.addView(input);
        RelayUi.space(body, 12);
        body.addView(RelayUi.text(this, "只更新本机口令配置，保留已存密码。需要设置密码时请使用“登录凭证”。", 13, R.color.mr_secondary, false));
        AlertDialog dialog = new RelaySheet(this).setTitle("导入已有动态口令")
            .setView(RelayUi.formScroll(this,body)).setNegativeButton("取消", null).setPositiveButton("下一步", null).create();
        dialog.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        dialog.setOnDismissListener(d -> input.setText(""));
        RelayUi.sheet(dialog);
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            TotpConfiguration config;
            try { config = LocalEnrollment.parse(account, input.getText().toString()); }
            catch (IllegalArgumentException invalid) {
                input.setError("配置格式无效或账号不匹配，请检查完整配置或密钥。");
                return;
            }
            dialog.dismiss();
            String summary = account + " · " + config.getDigits() + " 位 · " + config.getPeriodSeconds() + " 秒\n\n" +
                "确认后会替换该账号在本机的动态口令配置。不会重置其他设备的口令。";
            new RelaySheet(this).setTitle("确认导入").setMessage(summary)
                .setNegativeButton("取消", null).setPositiveButton("确认导入", (d, w) -> {
                    try {
                        secretStore.put(account, config);
                        OnboardingState prior=stateRepository.load();
                        int preferredPort=account.equals(prior.getAccount()) ? prior.getRelayPort() : 0;
                        stateRepository.save(new OnboardingState(OnboardingState.Step.RUNTIME, account, preferredPort, true, false));
                        returnHome();
                    } catch (RuntimeException unavailable) {
                        status.setText("保存失败，请检查设备安全存储后重试。");
                    }
                }).show();
        });
    }

    private void confirmReset() {
        String account = selectedAccount();
        if (account == null) return;
        if (passwordInput.length() == 0) {
            passwordInput.setError("请填写 AD 密码，以便企微确认后继续绑定");
            return;
        }
        new RelaySheet(this).setTitle("确认重置动态口令？")
            .setMessage("请在企业微信中确认使用账号 " + account + "。重置后，其他设备上的旧口令可能失效。已有配置时建议直接导入。")
            .setNegativeButton("取消", null).setPositiveButton("前往企微确认", (d, w) -> openReset()).show();
    }

    private void setBusy(boolean busy) {
        for (View view : new View[]{actionButton, accountInput, passwordInput, savePassword, migrate, reset})
            view.setEnabled(!busy);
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
        String account = selectedAccount();
        if (account == null) return;
        if (webFlow == null && currentBinding()) {
            reuseLocal();
            return;
        }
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
        setBusy(true);
        status.setText(R.string.enrollment_contacting_dashboard);
        char[] requestPassword = pendingPassword.clone();
        executor.execute(() -> {
            EnrollmentResult result = dashboardApi.beginEnrollment(account, requestPassword);
            runOnUiThread(() -> handleResult(account, result));
        });
    }

    private void handleResult(String account, EnrollmentResult result) {
        if (isFinishing() || isDestroyed()) return;
        setBusy(false);
        webFlow = null;
        findViewById(R.id.mr_form).setVisibility(View.VISIBLE);
        findViewById(R.id.mr_enrollment_body).setLayoutParams(new android.widget.LinearLayout.LayoutParams(-1,0,1));
        updateAction();
        if (result.getStatus() == EnrollmentResult.Status.SUCCESS) {
            saveEnrollment(account, result.getOtpauth());
        } else {
            clearPendingPassword();
            status.setText(result.getMessage());
        }
    }

    private void openReset() {
        InputMethodManager keyboard = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
        keyboard.hideSoftInputFromWindow(passwordInput.getWindowToken(), 0);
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
    }

    private void saveEnrollment(String account, String otpauth) {
        try {
            TotpConfiguration configuration = TotpParser.parse(otpauth);
            secretStore.put(account, configuration);
            OnboardingState previous = stateRepository.load();
            OnboardingState.Step nextStep = previous.isComplete() ?
                OnboardingState.Step.COMPLETE : OnboardingState.Step.RELAY;
            stateRepository.save(new OnboardingState(nextStep, account,
                account.equals(previous.getAccount()) ? previous.getRelayPort() : 0, true, previous.isRuntimeProvisioned()));
            PendingRelayPassword.stage(account, savePassword.isChecked() ? pendingPassword : null);
            returnHome();
        } catch (RuntimeException invalidSecret) {
            status.setText(R.string.enrollment_invalid_seed);
        }
    }

    private void returnHome() {
        passwordInput.setText("");
        clearPendingPassword();
        setResult(RESULT_OK);
        // Older builds or rapid taps may have stacked enrollment screens.
        // Return to the existing home screen and remove all stale forms.
        startActivity(new Intent(this, MobileRelayActivity.class)
            .setAction(MobileRelayActivity.ACTION_ENROLLMENT_FINISHED)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP));
        finish();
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
                if (webFlow == null || isFinishing() || isDestroyed()) return;
                if (!dashboardQrOpened && url.startsWith(DASHBOARD_LOGIN_URL)) {
                    view.postDelayed(() -> {
                        String current = view.getUrl();
                        if (webFlow != null && !dashboardQrOpened && current != null && current.startsWith(DASHBOARD_LOGIN_URL)) {
                            dashboardQrOpened = true;
                            view.loadUrl(DASHBOARD_WECOM_LOGIN_URL);
                        }
                    }, 800);
                }
                inspectEnrollmentPage(url);
            }
        }
    }
}
