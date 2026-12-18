package com.termux.app.mobile.runtime;

import android.app.Activity;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Base64;
import android.view.*;
import android.webkit.*;
import android.widget.TextView;
import android.widget.Toast;
import com.termux.app.mobile.desktop.credential.DesktopCredentialController;
import com.termux.app.mobile.desktop.credential.DesktopCredentialLease;
import com.termux.app.mobile.desktop.credential.DesktopCredentialScope;
import com.termux.app.mobile.desktop.credential.DesktopCredentialScope.MacAuth;
import com.termux.app.mobile.desktop.credential.DesktopCredentialType;
import java.util.Arrays;
import com.termux.app.mobile.OnboardingState;
import com.termux.app.mobile.OnboardingStateRepository;
import com.termux.app.mobile.shortcut.ConnectionShortcut;
import com.termux.app.mobile.shortcut.ConnectionShortcutRepository;
import com.termux.app.mobile.sshkey.DeviceSshKeyManager;
import com.termux.shared.termux.TermuxConstants;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.*;
import java.util.regex.Pattern;

/** A local-only noVNC page. The binary stream travels over SSH stdio, with no listening port. */
public final class VncActivity extends Activity {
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
    private WebView viewer;
    private WebMessagePort port;
    private boolean started;
    private boolean draining;
    private DesktopCredentialController credentials;
    private DesktopCredentialPrompt prompt;
    private DesktopCredentialScope scope;
    private DesktopCredentialLease password;
    private boolean saveRequested;
    private boolean paused, authenticated;
    private final Runnable timeout = () -> error("TIMEOUT");

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE | WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        String id = getIntent().getStringExtra("shortcut");
        for (ConnectionShortcut machine : new ConnectionShortcutRepository(this).list()) {
            if (machine.getType()==ConnectionShortcut.Type.SSH && machine.getId().equals(id)) {
                load(machine);
                return;
            }
        }
        unavailable();
    }

    private void unavailable() {
        TextView message = new TextView(this);
        message.setGravity(Gravity.CENTER);
        message.setText("无法打开 VNC 查看器，请检查机器配置和系统 WebView。\n\n点按返回");
        message.setOnClickListener(v->finish());
        setContentView(message);
    }

    static String assetPath(String url) {
        if (!url.startsWith(ORIGIN)) return null;
        String path = url.substring(ORIGIN.length());
        if (path.isEmpty()) return "vnc/index.html";
        if (!path.matches("[a-zA-Z0-9_./-]+\\.(js|css)") || path.contains("..") || path.startsWith("/")) return null;
        return "vnc/" + path;
    }

    private void load(ConnectionShortcut machine) {
        credentials = new DesktopCredentialController(this,
            problem -> Toast.makeText(this, problem.message, Toast.LENGTH_LONG).show());
        viewer = new WebView(this);
        viewer.setBackgroundColor(0xff0b1018);
        viewer.setSaveEnabled(false);
        if (Build.VERSION.SDK_INT>=26) viewer.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
        WebSettings settings=viewer.getSettings();
        settings.setAllowFileAccess(false);
        settings.setAllowContentAccess(false);
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(false);
        settings.setSaveFormData(false);
        settings.setSavePassword(false);
        settings.setSupportMultipleWindows(false);
        viewer.setWebViewClient(new WebViewClient() {
            @Override public boolean shouldOverrideUrlLoading(WebView v,WebResourceRequest r){return true;}
            @Override public WebResourceResponse shouldInterceptRequest(WebView v,WebResourceRequest r) {
                String path=assetPath(r.getUrl().toString());
                if (path!=null) {
                    String mime=path.endsWith(".js") ? "text/javascript" : path.endsWith(".css") ? "text/css" : "text/html";
                    try {return new WebResourceResponse(mime,"utf-8",getAssets().open(path));}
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
                        if (p == port && !isFinishing() && !isDestroyed()) receive(machine,message.getData());
                    }
                });
                String mode=getIntent().getBooleanExtra("control",false)?"control":"view";
                v.postWebMessage(new WebMessage(mode,new WebMessagePort[]{pair[1]}),Uri.parse(ORIGIN));
            }
        });
        setContentView(viewer);
        ui.postDelayed(timeout,60000);
        viewer.loadUrl(ORIGIN);
    }

    private void receive(ConnectionShortcut machine,String data) {
        if(data==null)return;
        if("exit".equals(data)){ finish(); return; }
        if("retry".equals(data)){ recreate(); return; }
        if(data.startsWith("copy:") && COPY_CODE.matcher(data).matches()){
            android.content.ClipboardManager clipboard=getSystemService(android.content.ClipboardManager.class);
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
                ui.removeCallbacks(timeout);
                ui.postDelayed(timeout,35000);
                io.execute(()->connect(machine));
                break;
            case "ack":
                if (window.availablePermits() < 8) window.release();
                if (draining && window.availablePermits() == 8) shutdown();
                break;
            case "credential-request:ARD": request(machine, MacAuth.ARD); break;
            case "credential-request:VNC": request(machine, MacAuth.VNC); break;
            case "live": ui.removeCallbacks(timeout);break;
            case "stop": shutdown();break;
            default:
                if (!started || data.length() > 131072) return;
                Attempt active = attempt;
                if (data.startsWith("b:")) {
                    enqueue(data.substring(2), null);
                } else if (active != null && password != null) {
                    String prefix = "auth-response:" + active.id + ":";
                    if (data.startsWith(prefix) && !active.queued) {
                        active.queued = true;
                        enqueue(data.substring(prefix.length()), active);
                    } else if (active.acknowledged && data.equals("credential-accepted:" + active.id)) {
                        authenticated = true;
                        attempt = null;
                        credentials.authenticationSucceeded(scope, password, saveRequested);
                        password = null;
                    } else if (active.acknowledged && data.equals("credential-rejected:" + active.id)) {
                        attempt = null;
                        credentials.authenticationRejected(scope, password);
                        password = null;
                    }
                }
        }
    }

    private void enqueue(String encoded, Attempt response) {
        try {
            byte[] bytes = Base64.decode(encoded, Base64.NO_WRAP);
            if (bytes.length == 0) { error("DATA"); return; }
            if (!outgoing.offer(new Frame(bytes, response))) {
                Arrays.fill(bytes, (byte)0);
                error("QUEUE");
            }
        } catch (IllegalArgumentException malformed) { error("DATA"); }
    }

    private void request(ConnectionShortcut machine, MacAuth auth) {
        if (!started || scope != null) return;
        if (paused) { error("CANCELLED"); return; }
        ui.removeCallbacks(timeout);
        ui.postDelayed(timeout, 120000);
        scope = DesktopCredentialScope.from(machine, DesktopCredentialType.MAC_LOGIN, auth);
        boolean update = getIntent().getBooleanExtra("updateCredential", false);
        String expected = getIntent().getStringExtra("credentialAuth");
        boolean switched = update && expected != null && !auth.name().equals(expected);
        prompt = new DesktopCredentialPrompt(this, machine, getIntent().getBooleanExtra("control", false),
            auth, switched);
        WebMessagePort channel = port;
        attempt = new Attempt();
        credentials.request(scope, attempt.id,
            update || !prompt.secureDevice(), prompt,
            (lease, save, failure) -> {
                if (closed || port != channel) { credentials.close(); return; }
                if (failure != null) {
                    error(failure == DesktopCredentialController.Failure.INSECURE_DEVICE
                        ? "INSECURE" : failure.name());
                    return;
                }
                ui.removeCallbacks(timeout);
                ui.postDelayed(timeout, 40000);
                password = lease;
                saveRequested = save;
                sendCredential(channel, auth, lease);
            });
    }

    private void sendCredential(WebMessagePort channel, MacAuth auth, DesktopCredentialLease lease) {
        // WebMessage requires a string. Build only the final message, never a separate password string.
        String prefix = "credential:" + auth.name() + ":" + attempt.id + ":"
            + (auth == MacAuth.ARD ? prompt.username() + "\n" : "");
        char[] copy = null, payload = null;
        try {
            copy = lease.copy();
            payload = new char[prefix.length() + copy.length];
            prefix.getChars(0, prefix.length(), payload, 0);
            System.arraycopy(copy, 0, payload, prefix.length(), copy.length);
            channel.postMessage(new WebMessage(new String(payload)));
        } catch (RuntimeException unavailable) {
            credentials.close();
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
        DeviceSshKeyManager keys = new DeviceSshKeyManager(this);
        AtomicBoolean staged = new AtomicBoolean();
        try {
            synchronized(RelayConnectionLock.INSTANCE) {
                if(closed)return;
                OnboardingState state=new OnboardingStateRepository(this).load();
                if(!state.isComplete() || !RuntimeReadiness.isReady()){error("SETUP");return;}
                new RuntimeProvisioner(this).configureConnection(state.getAccount(),machine);
                if(!new RelayAuthenticator(this).isConnected()){error("RELAY");return;}
                post("relay");
                File config=new File(TermuxConstants.TERMUX_HOME_DIR,
                    ".local/config/mobile-relay/targets/"+machine.getId()+".conf");
                ProcessBuilder builder=command(config);
                builder.environment().putAll(RuntimeProvisioner.termuxCommandEnvironment());
                keys.prepareForConnection();
                staged.set(true);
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

    void writeNext(OutputStream out) throws IOException, InterruptedException {
        Frame frame = outgoing.take();
        try {
            if (closed || (frame.response != null && attempt != frame.response)) return;
            out.write(frame.bytes);
            out.flush();
            if (frame.response != null) {
                frame.response.flushed = true;
                ui.post(() -> acknowledge(frame.response));
            }
        } finally {
            Arrays.fill(frame.bytes, (byte)0);
        }
    }

    private void acknowledge(Attempt sent) {
        if (closed || sent != attempt || sent.acknowledged || !sent.flushed || port == null) return;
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

    static String classify(String line) {
        if(line.contains("Permission denied ("))return "KEY";
        if(line.contains("Host key verification failed") || line.contains("HOST IDENTIFICATION HAS CHANGED"))return "HOST";
        if(line.contains("administratively prohibited"))return "POLICY";
        if(line.contains("Connection refused") || line.contains("stdio forwarding failed"))return "SERVICE";
        return null;
    }

    private void readErrors(Process child) {
        try(BufferedReader err=new BufferedReader(new InputStreamReader(child.getErrorStream(),StandardCharsets.UTF_8))){
            for(String line; (line=err.readLine())!=null;) {
                String code=classify(line);
                if(code!=null && "SSH".equals(problem))problem=code;
            }
        } catch(IOException ignored) {}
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
            shutdown();
        });
    }

    private void shutdown() {
        closed=true;
        attempt = null;
        if (prompt != null) prompt.close();
        if (credentials != null) credentials.close();
        password = null;
        ui.removeCallbacks(timeout);
        if(tunnel!=null)tunnel.destroy();
        io.shutdownNow();
        for (Frame frame; (frame = outgoing.poll()) != null;) Arrays.fill(frame.bytes, (byte)0);
    }

    @Override protected void onPause() {
        paused = true;
        // The legacy system credential Activity must be able to return its result.
        // An already submitted credential never survives backgrounding.
        if (!closed && scope != null && !authenticated && !credentials.awaitingDeviceCredential()) {
            shutdown();
            if (port != null) {
                try { port.postMessage(new WebMessage("error:CANCELLED")); }
                catch (IllegalStateException disconnected) { /* Already closed. */ }
            }
        }
        super.onPause();
    }

    @Override protected void onResume() {
        paused = false;
        super.onResume();
    }

    @Override public void finish() {
        if (!closed) shutdown();
        super.finish();
    }

    @Override protected void onDestroy() {
        shutdown();
        if (port != null) {
            try { port.postMessage(new WebMessage("dispose")); }
            catch (IllegalStateException disconnected) { /* The page has already gone away. */ }
            port.close();
            port = null;
        }
        if(viewer!=null) {
            if(viewer.getParent() instanceof ViewGroup)((ViewGroup)viewer.getParent()).removeView(viewer);
            viewer.destroy();
        }
        super.onDestroy();
    }
}
