package com.termux.app.mobile.desktop;

import com.termux.app.mobile.desktop.log.*;
import com.termux.app.mobile.desktop.log.DesktopLogEvent.Component;

import android.app.Activity;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.Base64;
import android.view.*;
import android.webkit.*;
import android.widget.FrameLayout;
import android.widget.TextView;

import com.termux.app.mobile.OnboardingState;
import com.termux.app.mobile.OnboardingStateRepository;
import com.termux.app.mobile.desktop.credential.DesktopCredentialController;
import com.termux.app.mobile.desktop.credential.DesktopCredentialLease;
import com.termux.app.mobile.desktop.credential.DesktopCredentialScope.MacAuth;
import com.termux.app.mobile.runtime.RelayAuthenticator;
import com.termux.app.mobile.runtime.RelayConnectionLock;
import com.termux.app.mobile.runtime.RuntimeProvisioner;
import com.termux.app.mobile.runtime.RuntimeReadiness;
import com.termux.app.mobile.shortcut.ConnectionShortcut;
import com.termux.app.mobile.sshkey.DeviceSshKeyManager;
import com.termux.shared.termux.TermuxConstants;

import java.io.*;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Pattern;

/** A local-only noVNC page. The binary stream travels over SSH stdio, with no listening port. */
final class VncTransport implements RemoteDesktopTransport {
    static final String ORIGIN = "https://vnc.invalid/";
    private static final Pattern COPY_CODE = Pattern.compile("copy:VNC-[1-5]-(?:"
        + "SETUP|RELAY|SSH|KEY|HOST|POLICY|SERVICE|AUTH|ACCOUNT|CANCELLED|INSECURE|EXPIRED|LOCKED|"
        + "UNAVAILABLE|RECOVERY|STORAGE|SCHEME|PROTOCOL|CLOSED|CLIENT|DATA|QUEUE|TIMEOUT)");
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newFixedThreadPool(3);
    private final Semaphore window = new Semaphore(8);
    private static final class Attempt {
        final String id = java.util.UUID.randomUUID().toString().replace("-", "");
        volatile boolean flushed;
        boolean queued, acknowledged;
    }

    private enum Traffic { PROTOCOL, AUTH, INPUT, RELEASE, FENCE, HOLD }

    private static final class Frame {
        final byte[] bytes;
        final Attempt response;
        final Traffic traffic;
        final long epoch;

        final DesktopViewport viewport;

        Frame(byte[] bytes, Attempt response, Traffic traffic, long epoch) {
            this(bytes, response, traffic, epoch, null);
        }

        Frame(byte[] bytes, Attempt response, Traffic traffic, long epoch, DesktopViewport viewport) {
            this.viewport = viewport;
            this.bytes = bytes;
            this.response = response;
            this.traffic = traffic;
            this.epoch = epoch;
        }

        int type() { return bytes[0] & 0xff; }
        boolean inputType() { return type() == 4 || type() == 5 || type() == 255; }

        // The pinned noVNC writer flushes exactly one RFB key, pointer or QEMU key per event.
        boolean validInput() {
            boolean release = traffic == Traffic.RELEASE;
            switch (type()) {
                case 4:
                    return bytes.length == 8 && bytes[1] == (release ? 0 : 1);
                case 255:
                    return bytes.length == 12 && bytes[1] == 0 && bytes[2] == 0 && bytes[3] == (release ? 0 : 1);
                case 5:
                    if (bytes.length == 6 && bytes[1] >= 0) return !release || bytes[1] == 0;
                    return !release && bytes.length == 7 && bytes[1] < 0 && (bytes[6] & 0xfc) == 0;
                default: return false;
            }
        }

        long key() {
            // Distinguish ordinary keysyms from QEMU scancodes.
            long id = type();
            for (int i = bytes.length - 4; i < bytes.length; i++) id = (id << 8) | (bytes[i] & 0xff);
            return id;
        }

        void wipe() { Arrays.fill(bytes, (byte) 0); }
    }

    // Only the UI thread changes this gate. A writer which already dequeued an input
    // checks the epoch again, even if the Activity has since resumed.
    private java.util.function.Consumer<DesktopViewport> pendingClear;
    private volatile long inputEpoch;
    private volatile boolean inputEnabled;
    // Writer-owned state. A release for an input dropped on pause must not move
    // the pointer or release a key belonging to a later foreground session.
    private final Map<Long, Long> pressed = new HashMap<>();
    private long pointerEpoch;
    private final byte[] pointerPosition = new byte[4];

    private volatile Attempt attempt;
    private final BlockingQueue<Frame> outgoing = new ArrayBlockingQueue<>(256);
    private volatile Process tunnel;
    private volatile boolean closed;
    private volatile boolean held;
    // Writer-owned copy of the last EnableContinuousUpdates rectangle, never credentials.
    private byte[] continuous;
    private volatile String problem = "SSH";
    private LocalFailure localFailure;
    private DesktopWebView viewer;
    private WebMessagePort port;
    private boolean started;
    private boolean draining;
    private volatile DesktopCredentialLease password;
    private boolean requested, authenticated, live, failed;
    private final Runnable timeout = () -> error("TIMEOUT");
    private final Activity host;
    private final FrameLayout root;
    private final ConnectionShortcut machine;
    private final boolean control;
    private final long generation;
    private final Runnable retry;
    private Listener listener;

    VncTransport(Activity host, ConnectionShortcut machine, boolean control, long generation, Runnable retry) {
        this.host = host;
        this.machine = machine;
        this.control = control;
        this.generation = generation;
        this.retry = retry;
        root = new FrameLayout(host);
    }

    @Override public View view() { return root; }
    @Override public boolean hasDetailsAction() { return true; }

    private void emit(Event event) {
        listener.onEvent(generation, event, null);
    }

    private void unavailable() {
        TextView message = new TextView(host);
        message.setGravity(Gravity.CENTER);
        message.setText("无法打开桌面查看器，请检查机器配置和系统 WebView。\n\n点按返回");
        message.setOnClickListener(v -> host.finish());
        root.addView(message);
    }

    static String assetPath(String url) {
        if (!url.startsWith(ORIGIN)) return null;
        String path = url.substring(ORIGIN.length());
        if (path.isEmpty()) return "vnc/index.html";
        if (!path.matches("[a-zA-Z0-9_./-]+\\.(js|css)") || path.contains("..") || path.startsWith("/")) return null;
        return "vnc/" + path;
    }

    @Override public void start(Listener listener) {
        if (this.listener != null || closed) return;
        this.listener = listener;
        emit(Event.CONNECTING);
        viewer = new DesktopWebView(host, machine);
        viewer.setBackgroundColor(0xff0b1018);
        // The connection panel offers Exit before the desktop is live.
        viewer.acceptInput(true);
        viewer.setWebViewClient(new WebViewClient() {
            @Override public boolean shouldOverrideUrlLoading(WebView v,WebResourceRequest r){return true;}
            @Override public WebResourceResponse shouldInterceptRequest(WebView v,WebResourceRequest r) {
                String path=assetPath(r.getUrl().toString());
                if (path!=null) {
                    String mime=path.endsWith(".js") ? "text/javascript" : path.endsWith(".css") ? "text/css" : "text/html";
                    try {return new WebResourceResponse(mime,"utf-8",host.getAssets().open(path));}
                    catch(IOException ignored) {}
                }
                return new WebResourceResponse("text/plain","utf-8",403,"Forbidden",null,new ByteArrayInputStream(new byte[0]));
            }
            @Override public void onPageFinished(WebView v, String url) {
                if(closed || port!=null || !ORIGIN.equals(url))return;
                WebMessagePort[] pair=v.createWebMessageChannel();
                port=pair[0];
                port.setWebMessageCallback(new WebMessagePort.WebMessageCallback(){
                    @Override public void onMessage(WebMessagePort p, WebMessage message) {
                        if (p == port && !host.isFinishing() && !host.isDestroyed()) receive(message.getData());
                    }
                });
                String mode=control?"control":"view";
                v.postWebMessage(new WebMessage(mode,new WebMessagePort[]{pair[1]}),Uri.parse(ORIGIN));
            }
        });
        root.addView(viewer);
        ui.postDelayed(timeout,60000);
        viewer.loadUrl(ORIGIN);
    }

    private void receive(String data) {
        if (held || data == null || data.length() > 131072) return;
        if ("details".equals(data)) { listener.onDetails(generation); return; }
        if ("exit".equals(data)) {
            if (failed) host.finish(); // The session has closed. Only the error page is attached.
            else emit(Event.CLOSED);
            return;
        }
        if("retry".equals(data)){ if (failed) retry.run(); return; }
        if(data.startsWith("copy:") && COPY_CODE.matcher(data).matches()){
            android.content.ClipboardManager clipboard=host.getSystemService(android.content.ClipboardManager.class);
            clipboard.setPrimaryClip(android.content.ClipData.newPlainText("远程桌面诊断",
                "Vijay Ghost · Android "+Build.VERSION.SDK_INT+" · "+data.substring(5)));
            port.postMessage(new WebMessage("copied"));
            return;
        }
        if(closed)return;
        if (pendingClear != null && data.startsWith("cleared:")) {
            String prefix = "cleared:" + inputEpoch + ":";
            if (!data.startsWith(prefix)) return;
            DesktopViewport viewport = data.length() <= prefix.length() + 96
                ? DesktopViewport.parse(data.substring(prefix.length())) : null;
            // Port delivery follows releases. Drain the SSH writer before disposal.
            if (viewport == null || !outgoing.offer(new Frame(new byte[0], null, Traffic.FENCE, inputEpoch, viewport)))
                completeClear(null);
            return;
        }
        switch(data) {
            case "start":
                if(started)return;
                started=true;
                listener.onViewerReady(generation);
                port.postMessage(new WebMessage("pause-input:0"));
                ui.removeCallbacks(timeout);
                ui.postDelayed(timeout,35000);
                io.execute(()->connect(machine));
                break;
            case "ack":
                if (window.availablePermits() < 8) window.release();
                if (draining && window.availablePermits() == 8) fail();
                break;
            case "credential-request:ARD": request(MacAuth.ARD); break;
            case "credential-request:VNC": request(MacAuth.VNC); break;
            case "live":
                if (!authenticated || live) return;
                live = true;
                ui.removeCallbacks(timeout);
                emit(Event.FIRST_FRAME);
                emit(Event.LIVE);
                break;
            case "stop": fail();break;
            default:
                if (!started) return;
                Attempt active = attempt;
                if (data.startsWith("protocol:") || data.startsWith("input:") || data.startsWith("release:")) {
                    if (active != null) { error("PROTOCOL"); return; }
                    receiveFrame(data);
                } else if (active != null && password != null) {
                    String prefix = "auth-response:" + active.id + ":";
                    if (data.startsWith(prefix) && !active.queued) {
                        active.queued = true;
                        enqueue(data.substring(prefix.length()), active, Traffic.AUTH, 0);
                    } else if (active.acknowledged) {
                        boolean accepted = data.equals("credential-accepted:" + active.id);
                        if (!accepted && !data.equals("credential-rejected:" + active.id)) return;
                        attempt = null;
                        if (!listener.credentialResult(generation, password, accepted)) {
                            error("CANCELLED");
                            return;
                        }
                        password = null;
                        if (accepted) {
                            authenticated = true;
                            emit(Event.AUTHENTICATED);
                            emit(Event.DESKTOP_READY);
                        }
                    }
                }
        }
    }

    private void receiveFrame(String data) {
        int start = data.indexOf(':') + 1;
        int end = data.indexOf(':', start);
        if (end <= start || end - start > 18) { error("PROTOCOL"); return; }
        long epoch;
        try { epoch = Long.parseLong(data.substring(start, end)); }
        catch (NumberFormatException invalid) { error("PROTOCOL"); return; }
        if (epoch < 0 || epoch > inputEpoch) { error("PROTOCOL"); return; }
        Traffic traffic = data.startsWith("protocol:") ? Traffic.PROTOCOL
            : data.startsWith("release:") ? Traffic.RELEASE : Traffic.INPUT;
        if (traffic != Traffic.PROTOCOL && (!control || !live || epoch == 0)) return;
        if (traffic == Traffic.INPUT && (!inputEnabled || epoch != inputEpoch)) return;
        enqueue(data.substring(end + 1), null, traffic, epoch);
    }

    private void enqueue(String encoded, Attempt response, Traffic traffic, long epoch) {
        try {
            byte[] bytes = Base64.decode(encoded, Base64.NO_WRAP);
            if (bytes.length == 0) { error("DATA"); return; }
            Frame frame = new Frame(bytes, response, traffic, epoch);
            if ((traffic == Traffic.PROTOCOL && authenticated && frame.inputType()) ||
                    ((traffic == Traffic.INPUT || traffic == Traffic.RELEASE) && !frame.validInput())) {
                frame.wipe();
                error("PROTOCOL");
                return;
            }
            if (response != null && !valid(response)) { frame.wipe(); return; }
            if (!outgoing.offer(frame)) {
                frame.wipe();
                error("QUEUE");
            }
        } catch (IllegalArgumentException malformed) { error("DATA"); }
    }

    private void request(MacAuth auth) {
        if (!started || requested) return;
        requested = true;
        emit(Event.AUTH_REQUIRED);
        ui.removeCallbacks(timeout);
        ui.postDelayed(timeout, 120000);
        WebMessagePort channel = port;
        Attempt pending = new Attempt();
        attempt = pending;
        listener.requestCredential(generation, pending.id, auth, (lease, username, failure) -> {
            if (closed || port != channel || attempt != pending) {
                if (lease != null) lease.close();
                return;
            }
            if (failure != null) {
                error(failure == DesktopCredentialController.Failure.INSECURE_DEVICE
                    ? "INSECURE" : failure.name());
                return;
            }
            ui.removeCallbacks(timeout);
            ui.postDelayed(timeout, 40000);
            password = lease;
            sendCredential(channel, auth, username, lease);
        });
    }

    private void sendCredential(WebMessagePort channel, MacAuth auth, String username, DesktopCredentialLease lease) {
        // WebMessage requires a string. Build only the final message, never a separate password string.
        String prefix = "credential:" + auth.name() + ":" + attempt.id + ":"
            + (auth == MacAuth.ARD ? username + "\n" : "");
        char[] copy = null, payload = null;
        try {
            copy = lease.copy();
            payload = new char[prefix.length() + copy.length];
            prefix.getChars(0, prefix.length(), payload, 0);
            System.arraycopy(copy, 0, payload, prefix.length(), copy.length);
            WebMessage transfer = new WebMessage(new String(payload));
            if (valid(attempt)) channel.postMessage(transfer);
        } catch (RuntimeException unavailable) {
            lease.close();
            password = null;
            error("CLIENT");
        } finally {
            if (copy != null) Arrays.fill(copy, '\0');
            if (payload != null) Arrays.fill(payload, '\0');
        }
    }

    @Override public void prioritizeHandshake(boolean active) {
        if (live && !closed && port != null)
            port.postMessage(new WebMessage(active ? "handshake:on" : "handshake:off"));
    }

    private void post(String data) {
        ui.post(()->{if(!closed && port!=null)port.postMessage(new WebMessage(data));});
    }

    static ProcessBuilder command(File config) {
        return new ProcessBuilder(new File(TermuxConstants.TERMUX_BIN_PREFIX_DIR_PATH,"ssh").getPath(),
            "-T","-F",config.getAbsolutePath(),"-o","BatchMode=yes","-o","IdentitiesOnly=yes",
            "-o","StrictHostKeyChecking=yes","-o","ConnectTimeout=12","-o","ControlMaster=no",
            "-o","ExitOnForwardFailure=yes","-W","127.0.0.1:5900","target");
    }

    private void connect(ConnectionShortcut machine) {
        DeviceSshKeyManager keys = new DeviceSshKeyManager(host.getApplicationContext());
        AtomicBoolean staged = new AtomicBoolean();
        try {
            synchronized(RelayConnectionLock.INSTANCE) {
                if(closed)return;
                OnboardingState state=new OnboardingStateRepository(host.getApplicationContext()).load();
                if(!state.isComplete() || !RuntimeReadiness.isReady()){error("SETUP");return;}
                new RuntimeProvisioner(host.getApplicationContext()).configureConnection(state.getAccount(),machine);
                if(!new RelayAuthenticator(host.getApplicationContext()).isConnected()){error("RELAY");return;}
                post("relay");
                File config=new File(TermuxConstants.TERMUX_HOME_DIR,
                    ".local/config/mobile-relay/targets/"+machine.getId()+".conf");
                ProcessBuilder builder=command(config);
                builder.environment().putAll(RuntimeProvisioner.termuxCommandEnvironment());
                if (closed) return;
                keys.prepareForConnection();
                staged.set(true);
                if (closed) return;
                Process child=builder.start();
                tunnel=child;
                if(closed){child.destroy();return;}
            }
            Process child=tunnel;
            Future<?> diagnostic=io.submit(()->readErrors(child));
            io.execute(()->write(child));
            try (InputStream in = child.getInputStream()) {
                readFrames(in, () -> {
                    keys.clearStagedPrivateKey();
                    staged.set(false);
                    problem = "CLOSED";
                    post("server");
                });
            }
            try { diagnostic.get(1,TimeUnit.SECONDS); } catch(Exception ignored) {}
            error(problem);
        } catch(InterruptedException cancelled) { Thread.currentThread().interrupt(); }
        catch(Exception e){error(problem);}
        finally { if (staged.get()) keys.clearStagedPrivateKey(); }
    }

    private void write(Process child) {
        try (OutputStream out=child.getOutputStream()) {
            while (!closed) writeNext(out);
        } catch(InterruptedException cancelled){Thread.currentThread().interrupt();}
        catch(IOException e){error(problem);}
    }

    private boolean valid(Attempt response) {
        DesktopCredentialLease lease = password;
        if (closed || response == null || attempt != response) return false;
        if (lease != null && lease.isCurrent()) return true;
        error("CANCELLED");
        return false;
    }

    private boolean requiredRelease(Frame frame) {
        if (frame.type() != 5) {
            Long down = pressed.get(frame.key());
            return down != null && down <= frame.epoch;
        }
        if (pointerEpoch == 0 || pointerEpoch > frame.epoch) return false;
        if (!inputEnabled || frame.epoch != inputEpoch || frame.epoch != pointerEpoch) {
            System.arraycopy(pointerPosition, 0, frame.bytes, 2, 4);
        }
        return true;
    }

    private void recordInput(Frame frame) {
        if (frame.type() == 5) {
            pointerEpoch = frame.bytes[1] == 0 ? 0 : frame.epoch;
            System.arraycopy(frame.bytes, 2, pointerPosition, 0, 4);
        } else if (frame.traffic == Traffic.INPUT) {
            pressed.put(frame.key(), frame.epoch);
        } else pressed.remove(frame.key());
    }

    void writeNext(OutputStream out) throws IOException, InterruptedException {
        Frame frame = outgoing.take();
        try {
            if (closed || (frame.response != null && !valid(frame.response))) return;
            if (frame.traffic == Traffic.HOLD) {
                if (continuous != null) {
                    continuous[1] = 0;
                    out.write(continuous);
                    out.flush();
                    continuous = null;
                }
                return;
            }
            if (held) return;
            if (frame.traffic == Traffic.FENCE) {
                ui.post(() -> {
                    if (!closed && frame.epoch == inputEpoch) completeClear(frame.viewport);
                });
                return;
            }
            if (frame.traffic == Traffic.RELEASE && !requiredRelease(frame)) return;
            if (frame.traffic == Traffic.INPUT && (!inputEnabled || frame.epoch != inputEpoch)) return;
            if (frame.traffic == Traffic.PROTOCOL && authenticated && frame.bytes.length == 10 && frame.type() == 150)
                continuous = frame.bytes[1] == 1 ? frame.bytes.clone() : null;
            out.write(frame.bytes);
            DesktopSessionLog log = listener == null ? null : listener.diagnostics();
            if (log != null) {
                log.media(Component.VNC, 0, frame.bytes.length, 0);
                if (frame.traffic == Traffic.INPUT) {
                    if (frame.type() == 4) log.input(DesktopLogEvent.Event.KEY_COUNT);
                    if (frame.type() == 5 && pointerEpoch == 0 && frame.bytes[1] != 0)
                        log.input((frame.bytes[1] & 24) != 0 ? DesktopLogEvent.Event.SCROLL_COUNT : DesktopLogEvent.Event.TAP_COUNT);
                }
            }
            if (frame.response != null && !valid(frame.response)) return;
            out.flush();
            if (frame.traffic == Traffic.INPUT || frame.traffic == Traffic.RELEASE) recordInput(frame);
            if (frame.response != null && valid(frame.response)) {
                frame.response.flushed = true;
                ui.post(() -> acknowledge(frame.response));
            }
        } finally {
            frame.wipe();
        }
    }

    private void acknowledge(Attempt sent) {
        if (closed || sent != attempt || sent.acknowledged || !sent.flushed || port == null) return;
        if (!valid(sent)) return;
        port.postMessage(new WebMessage("auth-sent:" + sent.id));
        sent.acknowledged = true;
    }

    void readFrames(InputStream input, Runnable connected) throws IOException, InterruptedException {
        byte[] buffer = new byte[32768];
        boolean first = true;
        for (int n; !closed && (n = input.read(buffer)) != -1;) {
            if (held) continue;
            // Observe the flush before backpressure, encoding or UI scheduling can delay this batch.
            Attempt active = attempt;
            Attempt sent = active != null && active.flushed ? active : null;
            DesktopSessionLog log = listener == null ? null : listener.diagnostics();
            if (log != null) log.media(Component.VNC, n, 0, 0);
            if (first) {
                first = false;
                if (log != null) log.record(DesktopLogEvent.Level.INFO, Component.SSH, DesktopLogEvent.Event.READY, b -> {});
                connected.run();
            }
            window.acquire();
            if (held) continue;
            String prefix = sent == null ? "b:" : "b:" + sent.id + ":";
            String data = prefix + Base64.encodeToString(buffer, 0, n, Base64.NO_WRAP);
            ui.post(() -> {
                if (closed || port == null) return;
                // The reader may race the writer's UI post immediately after a successful flush.
                if (sent != null) acknowledge(sent);
                port.postMessage(new WebMessage(data));
            });
        }
    }

    private void readErrors(Process child) {
        DesktopSshDiagnostic.drain(child.getErrorStream(), code -> {
            if ("SSH".equals(problem)) problem = code.name();
        });
    }

    private static LocalFailure tunnelFailure(String code) {
        switch (code) {
            case "HOST": return LocalFailure.HOST_KEY_REJECTED;
            case "KEY": return LocalFailure.SSH_KEY_REJECTED;
            case "POLICY": return LocalFailure.SSH_POLICY;
            case "RELAY": return LocalFailure.RELAY;
            case "SSH": return LocalFailure.SSH_UNAVAILABLE;
            case "SERVICE": return LocalFailure.VNC_SERVICE;
            case "CLOSED": return LocalFailure.CLOSED;
            default: return null;
        }
    }

    private void error(String code) {
        ui.post(()->{
            if(closed)return;
            if (held) { stopTunnel(); return; }
            localFailure = tunnelFailure(code);
            if (port != null && started) {
                port.postMessage(new WebMessage("error:" + code));
                // SSH may reach EOF before the WebView decodes the last SecurityResult.
                // Messages on this port are ordered. Drain up to the final ack or stop,
                // still bounded by the authentication timeout.
                if ("CLOSED".equals(code) && password != null && window.availablePermits() < 8) {
                    draining = true;
                    return;
                }
            } else unavailable();
            fail();
        });
    }

    private void fail() {
        if (closed) return;
        failed = true;
        if (localFailure != null) listener.onLocalFailure(generation, localFailure);
        else emit(Event.FAILED);
    }

    @Override public boolean holdLogin() {
        // macOS can lock the login session as soon as the last VNC viewer disconnects.
        // After the release fence, retire the renderer permanently, not the SSH socket.
        if (closed || failed || !authenticated || !live || inputEnabled || pendingClear != null) return false;
        if (held) return true;
        held = true;
        ui.removeCallbacks(timeout);
        for (Frame frame; (frame = outgoing.poll()) != null;) frame.wipe();
        outgoing.add(new Frame(new byte[0], null, Traffic.HOLD, inputEpoch));
        window.release(); // Wake a reader waiting for an acknowledgement from the retired page.
        detach();
        return true;
    }

    @Override public boolean holdingLogin() { return held && !closed; }

    @Override public void restoreKeyboard() {
        if(viewer!=null && !closed)viewer.restoreKeyboard();
    }

    @Override public void setInputEnabled(boolean enabled) {
        if (held) return;
        if (viewer == null || closed || !live) return;
        if (!enabled) inputEnabled = false;
        pendingClear = null;
        long epoch = ++inputEpoch;
        if (!enabled) {
            for (Frame frame : outgoing) {
                if (frame.traffic == Traffic.INPUT && outgoing.remove(frame)) frame.wipe();
            }
        } else inputEnabled = control;
        viewer.acceptInput(enabled);
        if (port != null) port.postMessage(new WebMessage((enabled ? "resume-input:" : "pause-input:") + epoch));
    }

    @Override public void resumeForHandoff(DesktopViewport viewport, java.util.function.Consumer<Boolean> ready) {
        if (viewer == null || closed || !live) { ready.accept(false); return; }
        viewer.evaluateJavascript("desktopControls.restore(" + (viewport == null ? "desktopControls.snapshot()" : viewport.json()) + ")",
            result -> ready.accept(!closed && "true".equals(result)));
    }

    @Override public void clearForHandoff(java.util.function.Consumer<DesktopViewport> viewport) {
        pendingClear = viewport;
        clearInputState();
    }

    private void completeClear(DesktopViewport viewport) {
        java.util.function.Consumer<DesktopViewport> callback = pendingClear;
        pendingClear = null;
        if (callback != null) callback.accept(viewport);
    }

    @Override public void clearInputState() {
        if (port != null && !closed) port.postMessage(new WebMessage("clear-input:" + inputEpoch));
    }

    @Override public void freezeFrame(java.util.function.Consumer<Boolean> result) {
        if (closed || viewer == null || !live) { result.accept(false); return; }
        stopTunnel();
        viewer.acceptInput(false);
        if (port != null) {
            port.close();
            port = null;
        }
        result.accept(true);
    }

    private void stopTunnel() {
        if (closed) return;
        closed = true;
        attempt = null;
        password = null;
        ui.removeCallbacksAndMessages(null);
        if (tunnel != null) tunnel.destroy();
        io.shutdownNow();
        for (Frame frame; (frame = outgoing.poll()) != null;) frame.wipe();
    }

    @Override public void close() {
        if (closed) return;
        stopTunnel();
        if (failed && viewer != null) viewer.acceptInput(true); // error page only
        else detach();
    }

    @Override public void detach() {
        if (port != null) {
            try { port.postMessage(new WebMessage("dispose")); }
            catch (IllegalStateException disconnected) { /* The page has already gone away. */ }
            port.close();
            port = null;
        }
        if(viewer!=null) {
            if(viewer.getParent() instanceof ViewGroup)((ViewGroup)viewer.getParent()).removeView(viewer);
            viewer.destroy();
            viewer = null;
        }
    }
}
