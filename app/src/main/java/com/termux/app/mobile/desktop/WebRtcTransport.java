package com.termux.app.mobile.desktop;

import com.termux.app.mobile.desktop.log.*;
import com.termux.app.mobile.desktop.log.DesktopLogEvent.Component;
import com.termux.app.mobile.desktop.log.DesktopLogEvent.Level;

import android.app.Activity;
import android.os.Handler;
import android.os.Looper;
import android.util.Base64;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.*;
import android.widget.FrameLayout;

import com.termux.app.mobile.OnboardingState;
import com.termux.app.mobile.OnboardingStateRepository;
import com.termux.app.mobile.desktop.DesktopProgress.Step;
import com.termux.app.mobile.desktop.credential.DesktopCredentialController;
import com.termux.app.mobile.desktop.credential.DesktopCredentialLease;
import com.termux.app.mobile.runtime.DesktopStatusProtocol;
import com.termux.app.mobile.runtime.DesktopStatusProtocol.Failure;
import com.termux.app.mobile.runtime.DesktopStatusProtocol.Stage;
import com.termux.app.mobile.runtime.RelayAuthenticator;
import com.termux.app.mobile.runtime.RelayConnectionLock;
import com.termux.app.mobile.runtime.RuntimeProvisioner;
import com.termux.app.mobile.shortcut.ConnectionShortcut;
import com.termux.app.mobile.sshkey.DeviceSshKeyManager;
import com.termux.shared.termux.TermuxConstants;

import org.json.JSONObject;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.function.Consumer;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.FutureTask;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/** Receives only SDP from an existing SSH session. The viewer always comes from the APK. */
final class WebRtcTransport implements RemoteDesktopTransport {
    private static final String ORIGIN = "https://desktop.invalid/";
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService signals = Executors.newSingleThreadExecutor();
    private final Activity host;
    private final ConnectionShortcut machine;
    private final boolean control;
    private final long generation;
    private Listener listener;
    private volatile DesktopCredentialLease password;
    // One volatile publication after SSH flush. The lease identity is the attempt generation.
    private volatile DesktopCredentialLease submittedProof;
    private boolean verified;
    private boolean waitingForChallenge;
    private boolean proofStarted;

    @Override public boolean beforeAuthenticationProof() {
        return !closed && !proofStarted && !macAuthenticated;
    }
    private boolean macAuthenticated;
    private boolean deviceEnrolled;
    private volatile Process ssh;
    private volatile DesktopSshDiagnostic sshProblem;
    private volatile boolean closed;
    private DesktopWebView viewer;
    private final DesktopProgress progress;
    private final FrameLayout root;
    private boolean answered;
    private volatile boolean answerFlushed;
    private final Runnable waitingHint = this::showWaitingHint;

    private void showWaitingHint() {
        if (!closed && waitingForChallenge)
            progress.hint("Mac 仍在准备验证。请检查 Mac 上是否有钥匙串授权提示，无需再次输入连接密码。");
    }
    private final Runnable timeout = () -> fail("TIMEOUT", timeoutAdvice());

    private String timeoutAdvice() {
        if (progress.current != Step.AUTH) return "连接超时，请检查 Mac 和网络后重试。";
        if (deviceEnrolled) return "等待 Mac 完成屏幕采集准备超时，请检查 Mac 后重试。";
        if (verified || macAuthenticated) return "等待 Mac 完成设备授权和屏幕采集准备超时，请检查 Mac 后重试。";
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
            if (listener != null) listener.onPreparationStep(generation, current);
            if (!closed) ui.postDelayed(timeout, DesktopHandoff.stepBudget(current));
        }
    }

    WebRtcTransport(Activity host, ConnectionShortcut machine, boolean control, long generation, DesktopProgress progress) {
        this.host = host;
        this.machine = machine;
        this.control = control;
        this.generation = generation;
        this.progress = progress;
        root = new FrameLayout(host);
    }

    @Override public View view() { return root; }
    @Override public boolean hasDetailsAction() { return true; }

    private void emit(Event event) {
        listener.onEvent(generation, event, null);
    }

    @Override public void start(Listener listener) {
        if (this.listener != null || closed) return;
        this.listener = listener;
        emit(Event.CONNECTING);
        requestPassword();
    }

    static String launchCommand(boolean control, String id) {
        String env = DesktopLogPolicy.isSessionId(id) ? "VG_SESSION_ID=" + id + " " : "";
        return "echo VG-SSH && " + env + "exec ~/.local/bin/vijay-desktop --password-" + (control ? "control" : "view");
    }

    private void connect(ConnectionShortcut machine, boolean control) {
        String identity;
        DeviceSshKeyManager keys = new DeviceSshKeyManager(host.getApplicationContext());
        AtomicBoolean staged = new AtomicBoolean();
        try {
            synchronized (RelayConnectionLock.INSTANCE) {
                if (closed) return;
                OnboardingState state = new OnboardingStateRepository(host.getApplicationContext()).load();
                if (!state.isComplete()) throw new IOException();
                identity = state.getAccount()+"|"+machine.getUser()+"@"+machine.endpoint();
                new RuntimeProvisioner(host.getApplicationContext()).configureConnection(state.getAccount(), machine);
                if (!new RelayAuthenticator(host.getApplicationContext()).isConnected()) {
                    ui.post(() -> {
                        if (!closed) listener.onLocalFailure(generation, LocalFailure.RELAY);
                    });
                    return;
                }
                if (!valid(password)) return;
                keys.prepareForConnection();
                staged.set(true);
            }
            File config = new File(TermuxConstants.TERMUX_HOME_DIR,
                ".local/config/mobile-relay/targets/" + machine.getId() + ".conf");
            // OpenSSH reuses a live target master, otherwise the machine config selects Relay or direct SSH.
            ProcessBuilder builder = new ProcessBuilder(new File(TermuxConstants.TERMUX_BIN_PREFIX_DIR_PATH,"ssh").getPath(),
                "-T", "-F", config.getPath(), "-o", "BatchMode=yes", "-o", "ConnectTimeout=12", "-o", "IdentitiesOnly=yes",
                "-o", "StrictHostKeyChecking=yes", "-o", "ControlMaster=no", "target",
                launchCommand(control, listener.diagnostics() == null ? null : listener.diagnostics().sessionId));
            builder.environment().putAll(RuntimeProvisioner.termuxCommandEnvironment());
            if (!valid(password)) return;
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
        // A clean remote exit is terminal. Only an SSH transport error can
        // participate in network-change recovery, never a normal stop.
        boolean tunnelLost = sshTransportLost(ssh);
        ui.post(() -> {
            if (closed) return;
            if (sshProblem == DesktopSshDiagnostic.HOST) fail(Failure.HOST_KEY_REJECTED);
            else if (sshProblem == DesktopSshDiagnostic.KEY) fail("KEY", "Mac 尚未接受此手机的登录密钥。请在终端登录一次并完成公钥授权。");
            else if (viewer != null && tunnelLost) listener.onLocalFailure(generation, LocalFailure.CLOSED);
            else if (viewer != null) fail("ENDED", "Mac 已结束共享，请在手机上重新连接。");
            else if (progress.current == Step.SSH) fail(Failure.SSH_UNAVAILABLE);
            else fail("SESSION", waitingForChallenge ? "Mac 未完成验证准备，请检查钥匙串授权后再试。"
                : "共享会话意外结束，请检查 Mac 后重试。");
        });
    }

    static boolean sshTransportLost(Process process) {
        if (process == null) return false;
        // EOF can race the process reaper. Process.waitFor(timeout) requires API 26.
        for (int i = 0; i <= 10; i++) {
            try { return process.exitValue() == 255; }
            catch (IllegalThreadStateException running) {
                try { Thread.sleep(20); }
                catch (InterruptedException e) { Thread.currentThread().interrupt(); return false; }
            }
        }
        return false;
    }

    private void drainDiagnostics(InputStream input) {
        DesktopSshDiagnostic.drain(input, code -> {
            if (code == DesktopSshDiagnostic.HOST || code == DesktopSshDiagnostic.KEY) sshProblem = code;
        });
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
                    if (listener != null && listener.diagnostics() != null)
                        listener.diagnostics().record(Level.INFO, Component.SSH, DesktopLogEvent.Event.READY, b -> {});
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
        DesktopStatusProtocol.Event event = DesktopStatusProtocol.parse(line);
        switch (event.kind) {
            case STAGE:
                host.runOnUiThread(() -> {
                    if (event.stage == Stage.AUTHENTICATED && !proofResult(submitted, true)) return;
                    showMacStage(event.stage);
                });
                return false;
            case FAILURE:
                host.runOnUiThread(() -> {
                    if (event.failure == Failure.PASSWORD_REJECTED && !proofResult(submitted, false)) return;
                    fail(event.failure);
                });
                return true;
            case UNSUPPORTED:
                host.runOnUiThread(() -> {
                    if (closed) return;
                    progress.unsupported(host);
                    emit(Event.FAILED);
                });
                return true;
            case OFFER:
                if (submitted == null) {
                    host.runOnUiThread(() -> fail("VERSION", "Mac 端需要更新，请安装支持连接密码的版本。"));
                    return true;
                }
                String page = buildPage(event.offer, control);
                host.runOnUiThread(() -> {
                    if (closed || viewer != null) return;
                    if (!macAuthenticated || submitted != submittedProof) {
                        progress.unsupported(host);
                        emit(Event.FAILED);
                        return;
                    }
                    if (listener != null && listener.diagnostics() != null) {
                        int length = event.offer.getBytes(StandardCharsets.UTF_8).length;
                        listener.diagnostics().record(Level.INFO, Component.BRIDGE,
                            DesktopLogEvent.Event.OFFER, b -> b.bytesIn(length));
                    }
                    emit(Event.DESKTOP_READY);
                    advance(Step.MEDIA);
                    showViewer(page);
                });
                return false;
            default:
                if ("VG-SSH".equals(line)) {
                    host.runOnUiThread(() -> advance(Step.AUTH));
                    return false;
                }
                return handleHandshakeLine(line, submitted != null);
        }
    }

    private boolean proofResult(DesktopCredentialLease submitted, boolean accepted) {
        if (closed) return false;
        if (submitted == null || password == null) {
            fail("PROTOCOL", "Mac 在密码证明发送完成前返回了验证结果，请重新连接。");
            return false;
        }
        if (submitted != password || submitted != submittedProof) return false;
        if (!listener.credentialResult(generation, submitted, accepted)) {
            fail("CANCELLED", "密码记录已变化，请重新连接。");
            return false;
        }
        password = null;
        return true;
    }

    private void showMacStage(Stage stage) {
        if (closed) return;
        if (listener != null && listener.diagnostics() != null)
            listener.diagnostics().record(Level.INFO, Component.BRIDGE, DesktopLogEvent.Event.STATUS,
                b -> b.stage(DesktopLogEvent.Stage.valueOf(stage.name())));
        if (stage == Stage.AUTHENTICATED) {
            macAuthenticated = true;
            emit(Event.AUTHENTICATED);
        }
        if (stage == Stage.DEVICE_ENROLLED) deviceEnrolled = true;
        Step previous = progress.current;
        progress.showStage(stage);
        if (progress.current != previous || (stage == Stage.AUTHENTICATED && previous == Step.AUTH)) {
            waitingForChallenge = false;
            ui.removeCallbacks(waitingHint);
            scheduleTimeout();
        }
    }

    private boolean handleHandshakeLine(String line, boolean proofSent) {
        // The Mac and its SSH bridge also emit these handshake markers and fixed error codes.
        if ("VG-WAIT".equals(line)) {
            host.runOnUiThread(() -> {
                if (closed || progress.current.ordinal() > Step.AUTH.ordinal() || proofSent || waitingForChallenge) return;
                waitingForChallenge=true;
                advance(Step.AUTH);
                ui.postDelayed(waitingHint,4000);
            });
        } else if ("VG-VERIFIED".equals(line)) {
            host.runOnUiThread(() -> {
                if (closed || !proofSent || progress.current != Step.AUTH) return;
                verified = true;
                advance(Step.AUTH);
                progress.hint("密码正确 · 配对码 " + pairingCode + "\n如 Mac 弹出授权框，请核对配对码。无需授权时会自动继续。");
            });
        } else if (line.startsWith("ERROR ")) {
            String error = line.substring(6).trim();
            host.runOnUiThread(() -> macError(error));
            return true;
        }
        return false;
    }

    private String pairingCode;

    private void requestPassword() {
        progress.hint("正在准备密码验证…");
        emit(Event.AUTH_REQUIRED);
        String id = java.util.UUID.randomUUID().toString().replace("-", "");
        listener.requestCredential(generation, id, null, (lease, username, failure) -> {
            if (closed) {
                if (lease != null) lease.close();
                return;
            }
            if (failure == DesktopCredentialController.Failure.CANCELLED) { emit(Event.CLOSED); return; }
            if (failure != null) { fail(failure.name(), failure.message); return; }
            password = lease;
            progress.setVisibility(View.VISIBLE);
            advance(Step.SSH);
            new Thread(() -> connect(machine, control), "desktop-session").start();
        });
    }

    private boolean valid(DesktopCredentialLease lease) {
        if (closed || lease != password) return false;
        if (lease != null && lease.isCurrent()) return true;
        ui.post(() -> fail("CANCELLED", "密码记录已变化，请重新连接。"));
        return false;
    }

    private void verifyPassword(String identity, String challenge, boolean control) {
        if (closed) return;
        waitingForChallenge = false;
        ui.removeCallbacks(waitingHint);
        DesktopCredentialLease lease = password;
        if (!valid(lease)) return;
        // Set on the same UI thread that retires sessions on a network change.
        // Once signing starts, the old request must not be replayed.
        proofStarted = true;
        advance(Step.AUTH);
        signals.execute(() -> {
            char[] copy = null;
            try {
                copy = lease.copy();
                DesktopIdentity.Proof proof = DesktopIdentity.sign(identity, challenge, control, copy);
                ui.post(() -> {
                    if (closed || lease != password) return;
                    pairingCode = proof.code;
                    progress.hint("正在等待 Mac 返回密码验证结果…");
                });
                writeSignal(proof.response, lease);
            } catch (Exception invalid) {
                ui.post(() -> fail("SIGN", "本机无法生成验证信息，请检查系统密钥库。"));
            } finally {
                if (copy != null) Arrays.fill(copy, '\0');
            }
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
        if (control && pairingCode != null) config.put("pairingCode",pairingCode);
        String payload = Base64.encodeToString(config.toString().getBytes(StandardCharsets.UTF_8),Base64.NO_WRAP);
        return asset("desktop/index.html").replace("/*__CONTROLS__*/", asset("vnc/controls.js"))
            .replace("__CONFIG__",
                "JSON.parse(new TextDecoder().decode(Uint8Array.from(atob('" + payload + "'),c=>c.charCodeAt(0))))");
    }

    private String asset(String path) throws IOException {
        try (InputStream in = host.getAssets().open(path)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[4096];
            for (int n; (n = in.read(buffer)) != -1;) out.write(buffer,0,n);
            return out.toString("UTF-8");
        }
    }

    private void showViewer(String page) {
        if (closed) return;
        viewer = new DesktopWebView(host, machine);
        viewer.getSettings().setMediaPlaybackRequiresUserGesture(false);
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
            if ("show-keyboard".equals(type)) {
                if (control && macAuthenticated && answered && progress.current == Step.LIVE &&
                        viewer != null && data.length() == 1) viewer.showFocusedKeyboard();
                return true;
            }
            if ("clipboard".equals(type) || "clipboard-menu".equals(type)) {
                if (control && answered && macAuthenticated && listener != null && !closed)
                    listener.onClipboard(generation, "clipboard-menu".equals(type) ? null : data.optString("value"));
                return true;
            }
            if ("input-counts".equals(type)) {
                // Optional telemetry cannot affect connection or authentication.
                if (!control || !answered || !macAuthenticated || listener == null || data.length() != 4) return true;
                DesktopSessionLog log = listener.diagnostics();
                if (log != null && data.opt("taps") instanceof Integer && data.opt("keys") instanceof Integer
                        && data.opt("scrolls") instanceof Integer) {
                    log.input(DesktopLogEvent.Event.TAP_COUNT, data.optInt("taps"));
                    log.input(DesktopLogEvent.Event.KEY_COUNT, data.optInt("keys"));
                    log.input(DesktopLogEvent.Event.SCROLL_COUNT, data.optInt("scrolls"));
                }
                return true;
            }
            if (answered && progress.current == Step.LIVE && "recovered-frame".equals(type)) {
                listener.recoveredFrame(generation);
                return true;
            }
            if (answered && progress.current == Step.LIVE &&
                    ("connected".equals(type) || "disconnected".equals(type))) {
                listener.connectivity(generation, "connected".equals(type));
                return true;
            }
            if ("connected".equals(type) && answered) { advance(Step.FRAME); return true; }
            if ("playing".equals(type) && answered) {
                advance(Step.FRAME);
                if (progress.current != Step.LIVE) {
                    advance(Step.LIVE);
                    emit(Event.FIRST_FRAME);
                    emit(Event.LIVE);
                }
                return true;
            }
            if ("ice-failed".equals(type)) {
                if (!macAuthenticated || viewer == null || !answered || !answerFlushed || data.length() != 1)
                    return false;
                ui.post(() -> fail(Failure.ICE_DIRECT_FAILED));
                return true;
            }
            if ("details".equals(type)) { listener.onDetails(generation); return true; }
            if ("stop".equals(type)) {
                if (data.optBoolean("failed"))
                    ui.post(() -> fail("MEDIA", "低延迟连接未能继续，请在手机上重新连接。"));
                else ui.post(() -> { if (!closed) emit(Event.CLOSED); });
                return true;
            }
            if (answered || !"answer".equals(type) || !(data.opt("sdp") instanceof String)
                    || data.getString("sdp").trim().isEmpty()) return false;
            String answer = new JSONObject().put("type","answer").put("sdp",data.getString("sdp")).toString();
            answered = true;
            byte[] wire = (answer + "\n").getBytes(StandardCharsets.UTF_8);
            int length = wire.length - 1;
            if (listener != null && listener.diagnostics() != null)
                listener.diagnostics().record(Level.INFO, Component.BRIDGE,
                    DesktopLogEvent.Event.ANSWER, b -> b.bytesOut(length));
            writeSignal(wire, null);
            return true;
        } catch (Exception invalid) { return false; }
    }

    /** A null proof identifies an SDP answer. Take ownership even if enqueue races shutdown. */
    void writeSignal(byte[] bytes, DesktopCredentialLease proof) {
        if (closed || (proof != null && !valid(proof))) {
            Arrays.fill(bytes, (byte) 0);
            return;
        }
        PendingSignal signal = new PendingSignal(bytes, proof, ssh);
        try { signals.execute(signal); }
        catch (RejectedExecutionException cancelled) { signal.wipe(); }
    }

    private final class PendingSignal implements Runnable {
        private final byte[] bytes;
        private final DesktopCredentialLease proof;
        private final Process connection;

        PendingSignal(byte[] bytes, DesktopCredentialLease proof, Process connection) {
            this.bytes = bytes;
            this.proof = proof;
            this.connection = connection;
        }

        void wipe() { Arrays.fill(bytes, (byte) 0); }

        private boolean current() {
            return !closed && connection != null && connection == ssh && (proof == null || valid(proof));
        }

        @Override public void run() {
            try {
                if (!current()) return;
                OutputStream out = connection.getOutputStream();
                if (!current()) return;
                out.write(bytes);
                if (!current()) return;
                out.flush();
                if (!current()) return;
                if (proof != null) submittedProof = proof;
                else {
                    answerFlushed = true;
                    ui.post(() -> {
                        if (!closed && progress.current == Step.MEDIA) scheduleTimeout();
                    });
                }
            } catch (IOException error) {
                ui.post(() -> fail("WRITE","连接信息未能发送到 Mac，请重试。"));
            } finally { wipe(); }
        }
    }

    private void fail(String code, String message) {
        if (closed) return;
        progress.failure(host, code, message);
        emit(Event.FAILED);
    }

    private void fail(Failure failure) {
        if (!closed) listener.onEvent(generation, Event.FAILED, failure);
    }

    private boolean pageResumed;

    void clipboardSynced(boolean toMac) {
        if (viewer != null && !closed && macAuthenticated && control)
            viewer.evaluateJavascript("desktopSyncNotice(" + toMac + ")", null);
    }

    @Override public void clipboard(String value) {
        if (viewer != null && !closed && macAuthenticated && control)
            viewer.evaluateJavascript("desktopClipboard(" + JSONObject.quote(value) + ")", null);
    }

    @Override public void restoreKeyboard() {
        if(viewer!=null && !closed)viewer.restoreKeyboard();
    }

    @Override public void setInputEnabled(boolean enabled) {
        if (viewer == null || closed) return;
        viewer.acceptInput(enabled);
        if (pageResumed && enabled) {
            pageResumed = false;
            return;
        }
        viewer.evaluateJavascript(enabled ? "desktopInput('resume-input')" : "desktopInput('pause-input')", null);
    }

    @Override public void clearForHandoff(Consumer<DesktopViewport> result) {
        if (viewer == null || closed) { result.accept(null); return; }
        viewer.evaluateJavascript("desktopControls.snapshot()", value -> result.accept(DesktopViewport.parse(value)));
    }

    @Override public void resumeForHandoff(DesktopViewport viewport, Consumer<Boolean> ready) {
        if (viewer == null || closed || !macAuthenticated) { ready.accept(false); return; }
        viewer.evaluateJavascript("desktopInput('resume-input'," + (viewport == null ? "desktopControls.snapshot()" : viewport.json()) + ")",
            value -> {
                pageResumed = !closed && "true".equals(value);
                ready.accept(pageResumed);
            });
    }

    @Override public void clearInputState() {
        if (viewer != null && !closed) viewer.evaluateJavascript("desktopInput('clear-input')", null);
    }

    private void stopSession() {
        if (closed) return;
        closed = true;
        submittedProof = null;
        password = null;
        ui.removeCallbacksAndMessages(null);
        for (Runnable task : signals.shutdownNow()) {
            if (task instanceof PendingSignal) ((PendingSignal) task).wipe();
        }
        if (ssh != null) ssh.destroy();
        ssh = null;
        pairingCode = null;
    }

    @Override public void freezeFrame(Consumer<Boolean> result) {
        stopSession();
        if (viewer == null) {
            result.accept(false);
            return;
        }
        viewer.acceptInput(false);
        viewer.evaluateJavascript("desktopInput('freeze-frame')", value -> result.accept("true".equals(value)));
    }

    @Override public void close() {
        stopSession();
        if (viewer != null) {
            if (viewer.getParent() instanceof ViewGroup)
                ((ViewGroup)viewer.getParent()).removeView(viewer);
            viewer.stopLoading();
            viewer.destroy();
            viewer = null;
        }
    }
}
