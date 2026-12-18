package com.termux.app.mobile.runtime;

import android.app.Activity;
import android.os.Bundle;
import android.os.Build;
import android.app.AlertDialog;
import android.widget.EditText;
import android.text.InputType;
import com.termux.app.mobile.sshkey.DeviceSshKeyManager;
import android.os.Handler;
import android.os.Looper;
import android.util.Base64;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.webkit.*;
import android.widget.FrameLayout;
import com.termux.app.mobile.runtime.DesktopProgress.Step;
import com.termux.app.mobile.runtime.DesktopStatusProtocol.Event;
import com.termux.app.mobile.runtime.DesktopStatusProtocol.Failure;
import com.termux.app.mobile.runtime.DesktopStatusProtocol.Stage;

import com.termux.app.mobile.OnboardingState;
import com.termux.app.mobile.OnboardingStateRepository;
import com.termux.app.mobile.shortcut.ConnectionShortcut;
import com.termux.app.mobile.shortcut.ConnectionShortcutRepository;
import com.termux.shared.termux.TermuxConstants;

import org.json.JSONObject;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Receives only SDP from an existing SSH session. The viewer always comes from the APK. */
public final class DesktopActivity extends Activity {
    private static final String ORIGIN = "https://desktop.invalid/";
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService signals = Executors.newSingleThreadExecutor();
    private AlertDialog passwordDialog;
    private char[] pendingPassword;
    private boolean waitingForChallenge;
    private boolean macAuthenticated;
    private boolean deviceEnrolled;
    private volatile Process ssh;
    private volatile boolean closed;
    private WebView viewer;
    private DesktopProgress progress;
    private FrameLayout root;
    private boolean answered;
    private final Runnable waitingHint = () -> {
        if (!closed && waitingForChallenge)
            progress.hint("Mac 仍在准备验证。请检查 Mac 上是否有钥匙串授权提示，无需再次输入连接密码。");
    };
    private final Runnable timeout = () -> fail("TIMEOUT", timeoutAdvice());

    private String timeoutAdvice() {
        if (progress.current != Step.AUTH) return "连接超时，请检查 Mac 和网络后重试。";
        if (deviceEnrolled) return "等待 Mac 完成屏幕采集准备超时，请检查 Mac 后重试。";
        if (macAuthenticated) return "等待 Mac 完成设备授权和屏幕采集准备超时，请检查 Mac 后重试。";
        if (waitingForChallenge) return "Mac 未返回验证请求，请检查 Mac 上的钥匙串授权提示后重试。";
        return "等待 Mac 完成验证超时，请重试。";
    }

    private void advance(Step step) {
        if (closed || step.ordinal() < progress.current.ordinal()) return;
        progress.advance(step);
        scheduleTimeout();
    }

    private void scheduleTimeout() {
        ui.removeCallbacks(timeout);
        Step current = progress.current;
        if (current==Step.LIVE) {
            ui.postDelayed(() -> { if(!closed) progress.setVisibility(View.GONE); },350);
        } else {
            boolean waitingForMac = current==Step.AUTH || current==Step.WAKE || current==Step.CAPTURE;
            ui.postDelayed(timeout, waitingForMac ? 130000 : 30000);
        }
    }

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE | WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        boolean control = getIntent().getBooleanExtra("control", false);
        root = new FrameLayout(this);
        progress = new DesktopProgress(this, control);
        root.addView(progress);
        setContentView(root);
        String id = getIntent().getStringExtra("shortcut");
        for (ConnectionShortcut machine : new ConnectionShortcutRepository(this).list()) {
            if (machine.getType() != ConnectionShortcut.Type.SSH || !machine.getId().equals(id)) continue;
            requestPassword(machine, control);
            return;
        }
        fail("CONFIG","机器配置不可用");
    }

    private void connect(ConnectionShortcut machine, boolean control) {
        String identity;
        DeviceSshKeyManager keys = new DeviceSshKeyManager(this);
        boolean staged = false;
        try {
            synchronized (RelayConnectionLock.INSTANCE) {
                if (closed) return;
                OnboardingState state = new OnboardingStateRepository(this).load();
                if (!state.isComplete()) throw new IOException();
                identity = state.getAccount()+"|"+machine.getUser()+"@"+machine.getHost();
                new RuntimeProvisioner(this).configureConnection(state.getAccount(), machine);
                if (!new RelayAuthenticator(this).isConnected()) {
                    ui.post(() -> fail("RELAY","手机 Relay 暂未连接，请回到首页检查通道状态。"));
                    return;
                }
                keys.prepareForConnection();
                staged = true;
            }
            File config = new File(TermuxConstants.TERMUX_HOME_DIR,
                ".local/config/mobile-relay/targets/" + machine.getId() + ".conf");
            // OpenSSH reuses a live target master, otherwise the target config routes via relay-proxy.
            ProcessBuilder builder = new ProcessBuilder(new File(TermuxConstants.TERMUX_BIN_PREFIX_DIR_PATH,"ssh").getPath(),
                "-T", "-F", config.getPath(), "-o", "BatchMode=yes", "-o", "ConnectTimeout=12", "-o", "IdentitiesOnly=yes",
                "-o", "StrictHostKeyChecking=yes", "-o", "ControlMaster=no", "target",
                "echo VG-SSH && exec ~/.local/bin/vijay-desktop --" + "password-" + (control ? "control" : "view"));
            builder.environment().putAll(RuntimeProvisioner.termuxCommandEnvironment());
            Process child = builder.redirectErrorStream(true).start();
            ssh = child;
            if (closed) { child.destroy(); return; }
            try (InputStream input = new BufferedInputStream(child.getInputStream())) {
                String line;
                boolean challenged=false;
                while ((line = readLine(input)) != null) {
                    if (!challenged && line.startsWith("VG-CHALLENGE ")) {
                        challenged=true;
                        String challenge=line.substring("VG-CHALLENGE ".length());
                        ui.post(() -> verifyPassword(identity, challenge, control));
                        continue;
                    }
                    if (staged && "VG-SSH".equals(line)) {
                        keys.clearStagedPrivateKey();
                        staged=false;
                    }
                    if (handleMacLine(line, control)) return;
                }
            }
        } catch (Exception unavailable) {
            // Never display SSH diagnostics or the remote SDP in the UI.
        } finally {
            if(staged)keys.clearStagedPrivateKey();
        }
        ui.post(() -> {
            if (viewer != null) fail("ENDED", "Mac 已结束共享，请在手机上重新连接。");
            else if (progress.current == Step.SSH) fail(Failure.SSH_UNAVAILABLE);
            else fail("SESSION", waitingForChallenge ? "Mac 未完成验证准备，请检查钥匙串授权后再试。"
                : "共享会话意外结束，请检查 Mac 后重试。");
        });
    }

    /** Dispatch a signaling record. True stops the SSH read loop after a terminal response. */
    boolean handleMacLine(String line, boolean control) throws Exception {
        Event event = DesktopStatusProtocol.parse(line);
        switch (event.kind) {
            case STAGE:
                runOnUiThread(() -> showMacStage(event.stage));
                return false;
            case FAILURE:
                runOnUiThread(() -> fail(event.failure));
                return true;
            case UNSUPPORTED:
                runOnUiThread(() -> {
                    if (closed) return;
                    closeSession();
                    progress.unsupported(this);
                });
                return true;
            case OFFER:
                // VG1 is the retained offer format for the compatibility release.
                if (!proofSent) {
                    runOnUiThread(() -> fail("VERSION", "Mac 端需要更新，请安装支持连接密码的版本。"));
                    return true;
                }
                String page = buildPage(event.offer, control);
                runOnUiThread(() -> {
                    if (closed || viewer != null) return;
                    advance(Step.MEDIA);
                    showViewer(page);
                });
                return false;
            default:
                if ("VG-SSH".equals(line)) {
                    runOnUiThread(() -> advance(Step.AUTH));
                    return false;
                }
                // Malformed protocol records must not trigger the SSH diagnostic heuristics.
                if (line.startsWith("VG-") || line.startsWith("ERROR ")) return handleLegacyMacLine(line);
                if (line.contains("Host key verification failed") || line.contains("REMOTE HOST IDENTIFICATION HAS CHANGED")) {
                    runOnUiThread(() -> fail(Failure.HOST_KEY_REJECTED));
                    return true;
                }
                if (line.contains("Permission denied (")) {
                    runOnUiThread(() -> fail("KEY", "Mac 尚未接受此手机的登录密钥。请在终端登录一次并完成公钥授权。"));
                    return true;
                }
                return false;
        }
    }

    private void showMacStage(Stage stage) {
        if (closed) return;
        if (stage == Stage.AUTHENTICATED) macAuthenticated = true;
        if (stage == Stage.DEVICE_ENROLLED) deviceEnrolled = true;
        Step previous = progress.current;
        progress.showStage(stage);
        if (progress.current != previous || (stage == Stage.AUTHENTICATED && previous == Step.AUTH)) {
            waitingForChallenge = false;
            ui.removeCallbacks(waitingHint);
            scheduleTimeout();
        }
    }

    private boolean handleLegacyMacLine(String line) {
        // Preserve pre-status records for one release. Legacy errors have their own diagnostic codes.
        if ("VG-WAIT".equals(line)) {
            runOnUiThread(() -> {
                if (closed || progress.current.ordinal() > Step.AUTH.ordinal() || proofSent || waitingForChallenge) return;
                waitingForChallenge=true;
                advance(Step.AUTH);
                ui.postDelayed(waitingHint,4000);
            });
        } else if ("VG-VERIFIED".equals(line)) {
            runOnUiThread(() -> {
                if (closed || !proofSent || progress.current != Step.AUTH) return;
                macAuthenticated = true;
                advance(Step.AUTH);
                progress.hint("密码正确 · 配对码 " + pairingCode + "\n如 Mac 弹出授权框，请核对配对码。无需授权时会自动继续。");
            });
        } else if (line.startsWith("ERROR ")) {
            String error = line.substring(6).trim();
            runOnUiThread(() -> macError(error));
            return true;
        }
        return false;
    }

    private volatile boolean proofSent;
    private String pairingCode;

    private void requestPassword(ConnectionShortcut machine, boolean control) {
        progress.setVisibility(View.INVISIBLE);
        EditText input=new EditText(this);
        input.setHint("桌面连接密码");
        input.setTag("desktop_password");
        input.setSingleLine(true);
        input.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_GO |
            android.view.inputmethod.EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        input.setSaveEnabled(false);
        if(Build.VERSION.SDK_INT>=26) input.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        FrameLayout box=new FrameLayout(this);
        int pad=(int)(22*getResources().getDisplayMetrics().density);
        box.setPadding(pad,0,pad,0);
        box.addView(input);
        passwordDialog=new AlertDialog.Builder(this)
            .setTitle(control?"验证密码 · 申请控制":"验证密码 · 仅查看")
            .setMessage("连接 "+machine.getName()+"，请输入 Mac 上设置的桌面连接密码。手机不会保存密码。")
            .setView(box).setNegativeButton("取消",(d,w)->finish())
            .setOnCancelListener(d->finish()).setPositiveButton("连接",null).create();
        passwordDialog.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        passwordDialog.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE);
        passwordDialog.setOnDismissListener(d -> input.getText().clear());
        passwordDialog.show();
        input.setOnEditorActionListener((view, action, event) -> {
            if(action!=android.view.inputmethod.EditorInfo.IME_ACTION_GO)return false;
            return passwordDialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        });
        input.requestFocus();
        passwordDialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{
            if(input.length()==0 || input.length()>128){input.setError("请输入连接密码");return;}
            pendingPassword=new char[input.length()];
            input.getText().getChars(0,pendingPassword.length,pendingPassword,0);
            input.getText().clear();
            passwordDialog.dismiss();
            progress.setVisibility(View.VISIBLE);
            advance(Step.SSH);
            new Thread(() -> connect(machine, control), "desktop-session").start();
        });
    }

    private void verifyPassword(String identity, String challenge, boolean control) {
        if(closed)return;
        waitingForChallenge=false;
        ui.removeCallbacks(waitingHint);
        if(pendingPassword==null){fail("AUTH","请重新连接并输入桌面连接密码。");return;}
        advance(Step.AUTH);
        char[] password=pendingPassword;
        pendingPassword=null;
        signals.execute(()->{
            try {
                DesktopIdentity.Proof proof=DesktopIdentity.sign(identity,challenge,control,password);
                ui.post(()->{
                    if(closed)return;
                    pairingCode=proof.code;
                    progress.hint("正在等待 Mac 返回密码验证结果…");
                    proofSent=true;
                    writeSignal(proof.response);
                });
            } catch(Exception invalid){
                ui.post(()->fail("SIGN","本机无法生成验证信息，请检查系统密钥库。"));
            } finally { java.util.Arrays.fill(password,'\0'); }
        });
    }

    private void macError(String reason) {
        switch (reason) {
            case "expired": fail("TIMEOUT","本次请求已过期，请在手机上重新连接。"); break;
            case "proof": fail("PASSWORD","连接密码不正确或验证已过期，请重新输入。"); break;
            case "keychain": fail("KEYCHAIN","Mac 钥匙串未放行。请在 Mac 菜单栏选择「授权读取连接密码」后重试。"); break;
            case "unset": fail("UNSET","请先从 Mac 菜单栏设置桌面连接密码。"); break;
            case "locked": fail("LIMIT","验证失败次数过多，请一分钟后重试。"); break;
            case "version": fail("VERSION","请更新手机和 Mac 的远程桌面版本。"); break;
            case "controller-busy": fail("OCCUPIED","已有一台手机正在控制。可以改为仅查看，或等待对方断开后重新申请。"); break;
            case "busy": fail("BUSY","Mac 正在共享，请先断开之前的会话。"); break;
            case "screen": fail("SCREEN","请在 Mac 上授予录屏权限。"); break;
            case "accessibility": fail("INPUT","请授予辅助功能权限，或改用仅查看模式。"); break;
            case "control-disabled": fail("CONTROL","请在 Mac 菜单栏允许手机申请控制。"); break;
            case "cancelled": fail("CANCEL","本次共享未获确认，请在手机上重新连接。"); break;
            default: fail("CAPTURE","Mac 无法采集屏幕，请检查显示器和录屏权限。");
        }
    }

    private static String readLine(InputStream in) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        for (int ch; (ch = in.read()) != -1; ) {
            if (ch == '\n') return bytes.toString("UTF-8");
            if (bytes.size() >= 65536) throw new IOException();
            bytes.write(ch);
        }
        return null;
    }

    String buildPage(String data, boolean control) throws Exception {
        JSONObject source = new JSONObject(data);
        JSONObject offer = source.getJSONObject("offer");
        if (!"offer".equals(offer.getString("type")) || source.getBoolean("control") != control)
            throw new IOException();
        JSONObject config = new JSONObject().put("embedded", true).put("control",control)
            .put("offer", new JSONObject().put("type","offer").put("sdp", offer.getString("sdp")));
        String payload = Base64.encodeToString(config.toString().getBytes(StandardCharsets.UTF_8),Base64.NO_WRAP);
        try (InputStream in = getAssets().open("desktop/index.html")) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[4096];
            for (int n; (n = in.read(buffer)) != -1;) out.write(buffer,0,n);
            return out.toString("UTF-8").replace("__CONFIG__",
                "JSON.parse(new TextDecoder().decode(Uint8Array.from(atob('" + payload + "'),c=>c.charCodeAt(0))))");
        }
    }

    private void showViewer(String page) {
        if (closed) return;
        viewer = new WebView(this);
        WebSettings settings = viewer.getSettings();
        settings.setAllowFileAccess(false);
        settings.setAllowContentAccess(false);
        settings.setMediaPlaybackRequiresUserGesture(false);
        settings.setJavaScriptEnabled(true);
        viewer.setWebViewClient(new WebViewClient() {
            @Override public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                return true;
            }
            @Override public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
                if (request.isForMainFrame() && ORIGIN.equals(request.getUrl().toString())) {
                    return new WebResourceResponse("text/html", "utf-8",
                        new ByteArrayInputStream(page.getBytes(StandardCharsets.UTF_8)));
                }
                return new WebResourceResponse("text/plain", "utf-8", new ByteArrayInputStream(new byte[0]));
            }
        });
        viewer.setWebChromeClient(new WebChromeClient() {
            @Override public boolean onJsPrompt(WebView view, String url, String message, String value, JsPromptResult result) {
                if (ORIGIN.equals(url) && "vghost-signal".equals(message) && handleMessage(value))
                    result.confirm("ok");
                else {
                    result.cancel();
                    ui.post(() -> fail("BRIDGE","手机未能提交连接信息，请检查应用和 WebView 版本。"));
                }
                return true;
            }
        });
        root.addView(viewer, 0);
        viewer.loadUrl(ORIGIN);
    }

    private boolean handleMessage(String value) {
        if (closed || value == null || value.length() > 65536) return false;
        try {
            JSONObject data = new JSONObject(value);
            String type = data.getString("type");
            if ("connected".equals(type) && answered) { advance(Step.FRAME); return true; }
            if ("playing".equals(type) && answered) {
                advance(Step.FRAME);
                advance(Step.LIVE);
                return true;
            }
            if ("stop".equals(type)) {
                if (data.optBoolean("failed"))
                    ui.post(() -> fail("MEDIA", "WebRTC 会话未能继续，请在手机上重新连接。"));
                else ui.post(this::finish);
                return true;
            }
            if (answered || !"answer".equals(type)) return false;
            String answer = new JSONObject().put("type","answer").put("sdp",data.getString("sdp")).toString();
            answered = true;
            writeSignal(answer);
            return true;
        } catch (Exception invalid) { return false; }
    }

    private void writeSignal(String line) {
        boolean mediaAnswer = answered;
        signals.execute(() -> {
            try {
                OutputStream out = ssh.getOutputStream();
                out.write((line + "\n").getBytes(StandardCharsets.UTF_8));
                out.flush();
                if (mediaAnswer) ui.post(() -> {
                    if (!closed && progress.current == Step.MEDIA) scheduleTimeout();
                });
            } catch (IOException error) { ui.post(() -> fail("WRITE","连接信息未能发送到 Mac，请重试。")); }
        });
    }

    private void fail(String code,String message) {
        if (closed) return;
        closeSession();
        progress.failure(this,code,message);
    }

    private void fail(Failure failure) {
        if (closed) return;
        closeSession();
        progress.failure(this, failure);
    }

    private void closeSession() {
        closed = true;
        if(passwordDialog!=null)passwordDialog.dismiss();
        if(pendingPassword!=null) {
            java.util.Arrays.fill(pendingPassword,'\0');
            pendingPassword=null;
        }
        ui.removeCallbacks(waitingHint);
        ui.removeCallbacks(timeout);
        signals.shutdownNow();
        if (ssh != null) ssh.destroy();
        if (viewer != null) {
            if (viewer.getParent() instanceof ViewGroup)
                ((ViewGroup)viewer.getParent()).removeView(viewer);
            viewer.stopLoading();
            viewer.destroy();
        }
    }

    @Override protected void onDestroy() {
        if (!closed) closeSession();
        super.onDestroy();
    }
}
