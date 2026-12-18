package com.termux.app.mobile.desktop;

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

    private static final class Frame {
        final byte[] bytes;
        final Attempt response;

        Frame(byte[] bytes, Attempt response) {
            this.bytes = bytes;
            this.response = response;
        }
    }

    private volatile Attempt attempt;
    private final BlockingQueue<Frame> outgoing = new ArrayBlockingQueue<>(256);
    private volatile Process tunnel;
    private volatile boolean closed;
    private volatile String problem = "SSH";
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

    private void emit(Event event) {
        listener.onEvent(generation, event, null);
    }

    private void unavailable() {
        TextView message = new TextView(host);
        message.setGravity(Gravity.CENTER);
        message.setText("无法打开 VNC 查看器，请检查机器配置和系统 WebView。\n\n点按返回");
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
        viewer = new DesktopWebView(host);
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
        if (data == null || data.length() > 131072) return;
        if ("exit".equals(data)) {
            if (failed) host.finish(); // The session has closed. Only the error page is attached.
            else emit(Event.CLOSED);
            return;
        }
        if("retry".equals(data)){ if (failed) retry.run(); return; }
        if(data.startsWith("copy:") && COPY_CODE.matcher(data).matches()){
            android.content.ClipboardManager clipboard=host.getSystemService(android.content.ClipboardManager.class);
            clipboard.setPrimaryClip(android.content.ClipData.newPlainText("VNC 诊断",
                "Vijay Ghost · Android "+Build.VERSION.SDK_INT+" · "+data.substring(5)));
            port.postMessage(new WebMessage("copied"));
            return;
        }
        if(closed)return;
        switch(data) {
            case "start":
                if(started)return;
                started=true;
                port.postMessage(new WebMessage("pause-input"));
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
                if (data.startsWith("b:")) {
                    // The pinned viewer sends only a tagged auth-response between
                    // credential-request and its matching SecurityResult.
                    if (active != null) { error("PROTOCOL"); return; }
                    enqueue(data.substring(2), null);
                } else if (active != null && password != null) {
                    String prefix = "auth-response:" + active.id + ":";
                    if (data.startsWith(prefix) && !active.queued) {
                        active.queued = true;
                        enqueue(data.substring(prefix.length()), active);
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

    private void enqueue(String encoded, Attempt response) {
        try {
            byte[] bytes = Base64.decode(encoded, Base64.NO_WRAP);
            if (bytes.length == 0) { error("DATA"); return; }
            if (response != null && !valid(response)) {
                Arrays.fill(bytes, (byte) 0);
                return;
            }
            if (!outgoing.offer(new Frame(bytes, response))) {
                Arrays.fill(bytes, (byte)0);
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

    void writeNext(OutputStream out) throws IOException, InterruptedException {
        Frame frame = outgoing.take();
        try {
            if (closed || (frame.response != null && !valid(frame.response))) return;
            out.write(frame.bytes);
            if (frame.response != null && !valid(frame.response)) return;
            out.flush();
            if (frame.response != null && valid(frame.response)) {
                frame.response.flushed = true;
                ui.post(() -> acknowledge(frame.response));
            }
        } finally {
            Arrays.fill(frame.bytes, (byte)0);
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
            // Observe the flush before backpressure, encoding or UI scheduling can delay this batch.
            Attempt active = attempt;
            Attempt sent = active != null && active.flushed ? active : null;
            if (first) {
                first = false;
                connected.run();
            }
            window.acquire();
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

    private void error(String code) {
        ui.post(()->{
            if(closed)return;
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
        emit(Event.FAILED);
    }

    @Override public void setInputEnabled(boolean enabled) {
        if (viewer == null || closed || !live) return;
        viewer.acceptInput(enabled);
        if (port != null) port.postMessage(new WebMessage(enabled ? "resume-input" : "pause-input"));
    }

    @Override public void clearInputState() {
        if (port != null && !closed) port.postMessage(new WebMessage("clear-input"));
    }

    @Override public void close() {
        if (closed) return;
        closed = true;
        attempt = null;
        password = null;
        ui.removeCallbacksAndMessages(null);
        if (tunnel != null) tunnel.destroy();
        io.shutdownNow();
        for (Frame frame; (frame = outgoing.poll()) != null;) Arrays.fill(frame.bytes, (byte)0);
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
