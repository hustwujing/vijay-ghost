package com.termux.app.mobile.runtime;

import android.app.Activity;
import android.os.Bundle;
import android.widget.Toast;
import com.termux.app.mobile.desktop.credential.DesktopCredentialController;
import com.termux.app.mobile.desktop.credential.DesktopCredentialLease;
import com.termux.app.mobile.desktop.credential.DesktopCredentialScope;
import com.termux.app.mobile.desktop.credential.DesktopCredentialType;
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
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

/** Receives only SDP from an existing SSH session. The viewer always comes from the APK. */
public final class DesktopActivity extends Activity {
    private static final String ORIGIN = "https://desktop.invalid/";
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService signals = Executors.newSingleThreadExecutor();
    private DesktopCredentialController credentials;
    private DesktopCredentialPrompt prompt;
    private DesktopCredentialScope scope;
    private volatile DesktopCredentialLease password;
    // One volatile publication after SSH flush. The lease identity is the attempt generation.
    private volatile DesktopCredentialLease submittedProof;
    private boolean saveRequested;
    private boolean waitingForChallenge;
    private boolean macAuthenticated;
    private boolean deviceEnrolled;
    private volatile Process ssh;
    private volatile Diagnostic sshProblem;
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
        AtomicBoolean staged = new AtomicBoolean();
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
                staged.set(true);
            }
            File config = new File(TermuxConstants.TERMUX_HOME_DIR,
                ".local/config/mobile-relay/targets/" + machine.getId() + ".conf");
            // OpenSSH reuses a live target master, otherwise the target config routes via relay-proxy.
            ProcessBuilder builder = new ProcessBuilder(new File(TermuxConstants.TERMUX_BIN_PREFIX_DIR_PATH,"ssh").getPath(),
                "-T", "-F", config.getPath(), "-o", "BatchMode=yes", "-o", "ConnectTimeout=12", "-o", "IdentitiesOnly=yes",
                "-o", "StrictHostKeyChecking=yes", "-o", "ControlMaster=no", "target",
                "echo VG-SSH && exec ~/.local/bin/vijay-desktop --" + "password-" + (control ? "control" : "view"));
            builder.environment().putAll(RuntimeProvisioner.termuxCommandEnvironment());
            Process child = builder.start();
            ssh = child;
            if (closed) { child.destroy(); return; }
            if (readServer(child, identity, control, () -> {
                keys.clearStagedPrivateKey();
                staged.set(false);
            })) return;
        } catch (Exception unavailable) {
            // Never display SSH diagnostics or the remote SDP in the UI.
        } finally {
            if (staged.get()) keys.clearStagedPrivateKey();
        }
        ui.post(() -> {
            if (viewer != null) fail("ENDED", "Mac 已结束共享，请在手机上重新连接。");
            else if (sshProblem == Diagnostic.HOST) fail(Failure.HOST_KEY_REJECTED);
            else if (sshProblem == Diagnostic.KEY) fail("KEY", "Mac 尚未接受此手机的登录密钥。请在终端登录一次并完成公钥授权。");
            else if (progress.current == Step.SSH) fail(Failure.SSH_UNAVAILABLE);
            else fail("SESSION", waitingForChallenge ? "Mac 未完成验证准备，请检查钥匙串授权后再试。"
                : "共享会话意外结束，请检查 Mac 后重试。");
        });
    }

    enum Diagnostic { HOST, KEY }

    static Diagnostic diagnostic(String line) {
        if (line.contains("Host key verification failed") ||
                line.contains("REMOTE HOST IDENTIFICATION HAS CHANGED")) return Diagnostic.HOST;
        if (line.contains("Permission denied (")) return Diagnostic.KEY;
        return null;
    }

    private void drainDiagnostics(InputStream input) {
        try (InputStream err = input) {
            // Bound arbitrary stderr lines and never post raw diagnostics to the UI.
            byte[] chunk = new byte[4096];
            StringBuilder line = new StringBuilder();
            for (int n; (n = err.read(chunk)) >= 0;) {
                for (int i = 0; i < n; i++) {
                    if (chunk[i] == '\n') {
                        if (sshProblem == null) sshProblem = diagnostic(line.toString());
                        line.setLength(0);
                    } else if (line.length() < 4096) line.append((char)chunk[i]);
                }
            }
            if (sshProblem == null) sshProblem = diagnostic(line.toString());
        } catch (IOException ignored) { }
    }

    boolean readServer(Process child, String identity, boolean control, Runnable connected) throws Exception {
        FutureTask<Void> diagnostics = new FutureTask<>(() -> drainDiagnostics(child.getErrorStream()), null);
        new Thread(diagnostics, "desktop-ssh-diagnostics").start();
        try (InputStream input = child.getInputStream()) {
            SignalReader reader = new SignalReader(input);
            boolean challenged = false, staged = true;
            for (Signal signal; (signal = reader.next()) != null; ) {
                String line = signal.line;
                if (!challenged && line.startsWith("VG-CHALLENGE ")) {
                    challenged = true;
                    String challenge = line.substring("VG-CHALLENGE ".length());
                    ui.post(() -> verifyPassword(identity, challenge, control));
                    continue;
                }
                if (staged && "VG-SSH".equals(line)) {
                    connected.run();
                    staged = false;
                }
                if (handleMacLine(signal, control)) return true;
            }
        }
        try { diagnostics.get(1, TimeUnit.SECONDS); }
        catch (java.util.concurrent.ExecutionException | java.util.concurrent.TimeoutException ignored) { }
        return false;
    }

    /** Dispatch a signaling record. True stops the SSH read loop after a terminal response. */
    boolean handleMacLine(Signal signal, boolean control) throws Exception {
        String line = signal.line;
        DesktopCredentialLease submitted = signal.submitted;
        Event event = DesktopStatusProtocol.parse(line);
        switch (event.kind) {
            case STAGE:
                runOnUiThread(() -> {
                    if (event.stage == Stage.AUTHENTICATED && !proofResult(submitted, true)) return;
                    showMacStage(event.stage);
                });
                return false;
            case FAILURE:
                runOnUiThread(() -> {
                    if (event.failure == Failure.PASSWORD_REJECTED && !proofResult(submitted, false)) return;
                    fail(event.failure);
                });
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
                if (submitted == null) {
                    runOnUiThread(() -> fail("VERSION", "Mac 端需要更新，请安装支持连接密码的版本。"));
                    return true;
                }
                String page = buildPage(event.offer, control);
                runOnUiThread(() -> {
                    if (closed || viewer != null) return;
                    // A legacy offer does not authorize saving. Release any outstanding value.
                    if (password != null) {
                        credentials.close();
                        password = null;
                    }
                    advance(Step.MEDIA);
                    showViewer(page);
                });
                return false;
            default:
                if ("VG-SSH".equals(line)) {
                    runOnUiThread(() -> advance(Step.AUTH));
                    return false;
                }
                return handleLegacyMacLine(line, submitted != null);
        }
    }

    private boolean proofResult(DesktopCredentialLease submitted, boolean accepted) {
        if (closed) return false;
        if (password == null) return true;
        if (submitted == null) {
            fail("PROTOCOL", "Mac 在密码证明发送完成前返回了验证结果，请重新连接。");
            return false;
        }
        if (submitted != password || submitted != submittedProof) return false;
        if (accepted) credentials.authenticationSucceeded(scope, submitted, saveRequested);
        else credentials.authenticationRejected(scope, submitted);
        password = null;
        return true;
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

    private boolean handleLegacyMacLine(String line, boolean proofSent) {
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

    private String pairingCode;

    private void requestPassword(ConnectionShortcut machine, boolean control) {
        progress.setVisibility(View.INVISIBLE);
        scope = DesktopCredentialScope.from(machine, DesktopCredentialType.WEBRTC, null);
        credentials = new DesktopCredentialController(this,
            problem -> Toast.makeText(this, problem.message, Toast.LENGTH_LONG).show());
        prompt = new DesktopCredentialPrompt(this, machine, control, null);
        credentials.request(scope, java.util.UUID.randomUUID().toString().replace("-", ""),
            getIntent().getBooleanExtra("updateCredential", false), prompt,
            (lease, save, failure) -> {
                if (failure == DesktopCredentialController.Failure.CANCELLED) { finish(); return; }
                if (failure != null) { fail(failure.name(), failure.message); return; }
                password = lease;
                saveRequested = save;
                progress.setVisibility(View.VISIBLE);
                advance(Step.SSH);
                new Thread(() -> connect(machine, control), "desktop-session").start();
            });
    }

    private void verifyPassword(String identity, String challenge, boolean control) {
        if(closed)return;
        waitingForChallenge=false;
        ui.removeCallbacks(waitingHint);
        DesktopCredentialLease lease = password;
        if(lease==null){fail("AUTH","请重新连接并输入桌面连接密码。");return;}
        advance(Step.AUTH);
        signals.execute(()->{
            char[] copy = null;
            try {
                copy = lease.copy();
                DesktopIdentity.Proof proof=DesktopIdentity.sign(identity,challenge,control,copy);
                ui.post(()->{
                    if (closed || lease != password) return;
                    pairingCode=proof.code;
                    progress.hint("正在等待 Mac 返回密码验证结果…");
                    writeSignal(proof.response);
                });
            } catch(Exception invalid){
                ui.post(()->fail("SIGN","本机无法生成验证信息，请检查系统密钥库。"));
            } finally { if (copy != null) java.util.Arrays.fill(copy,'\0'); }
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

    static final class Signal {
        final String line;
        final DesktopCredentialLease submitted;

        Signal(String line, DesktopCredentialLease submitted) {
            this.line = line;
            this.submitted = submitted;
        }
    }

    /** Preserve the proof generation from the first chunk of each bounded SSH record. */
    final class SignalReader {
        private final InputStream input;
        private final byte[] chunk = new byte[8192];
        private int offset, limit;
        private DesktopCredentialLease chunkProof;

        SignalReader(InputStream input) { this.input = input; }

        Signal next() throws IOException {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            DesktopCredentialLease firstProof = null;
            while (true) {
                if (offset == limit) {
                    // Read the volatile publication immediately after the blocking read.
                    // Every line starting in this batch shares that immutable observation.
                    int count = input.read(chunk);
                    chunkProof = submittedProof;
                    if (count < 0) return null;
                    if (count == 0) continue;
                    offset = 0;
                    limit = count;
                }
                if (bytes.size() == 0) firstProof = chunkProof;
                int start = offset;
                while (offset < limit && chunk[offset] != '\n') offset++;
                int size = offset - start;
                if (bytes.size() + size > 65536) throw new IOException();
                bytes.write(chunk, start, size);
                if (offset < limit) {
                    offset++;
                    return new Signal(bytes.toString("UTF-8"), firstProof);
                }
            }
        }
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
        Process connection = ssh;
        DesktopCredentialLease proof = mediaAnswer ? null : password;
        signals.execute(() -> {
            if (closed || connection != ssh || (!mediaAnswer && proof != password)) return;
            try {
                OutputStream out = connection.getOutputStream();
                out.write((line + "\n").getBytes(StandardCharsets.UTF_8));
                out.flush();
                if (!mediaAnswer) {
                    if (!closed && connection == ssh && proof == password) submittedProof = proof;
                } else ui.post(() -> {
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
        submittedProof = null;
        if (prompt != null) prompt.close();
        if (credentials != null) credentials.close();
        password = null;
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

    @Override protected void onPause() {
        // A legacy offer can start media without the typed authentication status.
        if (!closed && viewer == null && (!macAuthenticated || password != null)) {
            progress.setVisibility(View.VISIBLE);
            fail("CANCELLED", "已取消密码验证，请重新连接。");
        }
        super.onPause();
    }

    @Override public void finish() {
        if (!closed) closeSession();
        super.finish();
    }

    @Override protected void onDestroy() {
        if (!closed) closeSession();
        super.onDestroy();
    }
}
