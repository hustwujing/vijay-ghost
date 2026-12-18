package com.termux.app.mobile.desktop;

import android.app.Activity;
import android.os.Bundle;
import android.view.View;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.Toast;

import com.termux.app.mobile.desktop.DesktopRoutePlanner.Route;
import com.termux.app.mobile.desktop.RemoteDesktopTransport.CredentialReady;
import com.termux.app.mobile.desktop.RemoteDesktopTransport.Event;
import com.termux.app.mobile.desktop.credential.DesktopCredentialController;
import com.termux.app.mobile.desktop.credential.DesktopCredentialLease;
import com.termux.app.mobile.desktop.credential.DesktopCredentialScope;
import com.termux.app.mobile.desktop.credential.DesktopCredentialScope.MacAuth;
import com.termux.app.mobile.desktop.credential.DesktopCredentialType;
import com.termux.app.mobile.runtime.DesktopStatusProtocol.Failure;
import com.termux.app.mobile.shortcut.ConnectionShortcut;
import com.termux.app.mobile.shortcut.ConnectionShortcutRepository;

import java.util.concurrent.atomic.AtomicLong;

/** One Activity owns the session, prompts and input. No state or views are retained across recreation. */
public final class RemoteDesktopActivity extends Activity {
    interface TransportFactory {
        RemoteDesktopTransport create(Route route, long generation);
    }

    private static final AtomicLong GENERATIONS = new AtomicLong();
    TransportFactory factory = this::createTransport;
    private FrameLayout root;
    private ConnectionShortcut machine;
    private boolean control, resumed;
    private Route route;
    private DesktopProgress progress;
    private RemoteDesktopTransport transport;
    private Session current;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE | WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        root = new FrameLayout(this);
        root.setSaveFromParentEnabled(false);
        root.setBackgroundColor(0xff0b1018);
        setContentView(root);
        control = getIntent().getBooleanExtra("control", false);
        route = "VNC".equals(getIntent().getStringExtra("transport")) ? Route.VNC : Route.WEBRTC;
    }

    private RemoteDesktopTransport createTransport(Route selected, long generation) {
        if (selected == Route.VNC) {
            return new VncTransport(this, machine, control, generation, () -> {
                if (current != null && current.generation == generation) restart(Route.VNC, control);
            });
        }
        return new WebRtcTransport(this, machine, control, generation, progress);
    }

    void restart(Route selected, boolean requestControl) {
        if (!resumed || isFinishing() || isDestroyed()) return;
        release();
        route = selected;
        control = requestControl;
        getIntent().putExtra("transport", route.name()).putExtra("control", control);
        startSession();
    }

    private void startSession() {
        Session session = new Session();
        current = session;
        progress = new DesktopProgress(this, control, action -> {
            if (session != current || !resumed) return;
            if (action == DesktopProgress.Recovery.COMPATIBLE || action == DesktopProgress.Recovery.VNC_LOGIN) {
                getIntent().removeExtra("updateCredential");
                getIntent().removeExtra("credentialAuth");
                restart(Route.VNC, control);
            } else restart(route, control && action != DesktopProgress.Recovery.VIEW_ONLY);
        });
        root.addView(progress);
        String id = getIntent().getStringExtra("shortcut");
        machine = null;
        for (ConnectionShortcut candidate : new ConnectionShortcutRepository(this).list()) {
            if (candidate.getType() == ConnectionShortcut.Type.SSH && candidate.getId().equals(id)) {
                machine = candidate;
                break;
            }
        }
        if (machine == null) {
            current.stop();
            progress.failure(this, "CONFIG", "机器配置不可用");
            return;
        }
        if (route == Route.VNC) progress.setVisibility(View.GONE);
        transport = factory.create(route, current.generation);
        root.addView(transport.view(), 0);
        transport.setInputEnabled(false);
        transport.start(current);
    }

    private final class Session implements RemoteDesktopTransport.Listener {
        final long generation = GENERATIONS.incrementAndGet();
        private boolean stopped, authenticated, firstFrame, live, inputEnabled, saveRequested;
        private DesktopCredentialScope scope;
        private DesktopCredentialPrompt prompt;
        private DesktopCredentialController credentials = new DesktopCredentialController(RemoteDesktopActivity.this,
            problem -> {
                if (this == current && !isFinishing() && !isDestroyed())
                    Toast.makeText(RemoteDesktopActivity.this, problem.message, Toast.LENGTH_LONG).show();
            });
        private DesktopCredentialLease active;

        private boolean accepts(long token) {
            return this == current && generation == token && !stopped && !isFinishing() && !isDestroyed();
        }

        @Override public void onEvent(long token, Event event, Failure failure) {
            if (!accepts(token)) return;
            switch (event) {
                case AUTHENTICATED:
                    if (active == null) authenticated = true;
                    break;
                case FIRST_FRAME:
                    if (authenticated) firstFrame = true;
                    break;
                case LIVE:
                    if (!firstFrame) return;
                    live = true;
                    updateInput();
                    break;
                case FAILED:
                    stop();
                    if (failure != null) progress.failure(RemoteDesktopActivity.this, failure);
                    break;
                case CLOSED:
                    finish();
                    break;
                default:
                    break;
            }
        }

        @Override public void requestCredential(long token, String attempt, MacAuth auth, CredentialReady callback) {
            if (!accepts(token) || scope != null) return;
            if (!resumed || (route == Route.VNC) != (auth != null)) {
                callback.ready(null, null, DesktopCredentialController.Failure.CANCELLED);
                return;
            }
            boolean update = getIntent().getBooleanExtra("updateCredential", false);
            String expected = getIntent().getStringExtra("credentialAuth");
            boolean switched = update && auth != null && expected != null && !auth.name().equals(expected);
            scope = DesktopCredentialScope.from(machine,
                auth == null ? DesktopCredentialType.WEBRTC : DesktopCredentialType.MAC_LOGIN, auth);
            prompt = new DesktopCredentialPrompt(RemoteDesktopActivity.this, machine, control, auth, switched);
            credentials.request(scope, attempt, update || (auth != null && !prompt.secureDevice()), prompt,
                (lease, save, failure) -> {
                    if (!accepts(token) || !resumed) {
                        if (lease != null) lease.close();
                        credentials.close();
                        return;
                    }
                    active = lease;
                    saveRequested = save;
                    callback.ready(lease, prompt.username(), failure);
                });
        }

        @Override public boolean credentialResult(long token, DesktopCredentialLease lease, boolean accepted) {
            if (!accepts(token) || lease == null || lease != active || !lease.isCurrent()) return false;
            if (accepted) credentials.authenticationSucceeded(scope, lease, saveRequested);
            else credentials.authenticationRejected(scope, lease);
            active = null;
            return true;
        }

        void updateInput() {
            boolean enabled = resumed && live && !stopped;
            if (inputEnabled == enabled) return;
            inputEnabled = enabled;
            transport.setInputEnabled(enabled);
            if (!enabled) transport.clearInputState();
        }

        void stop() {
            if (stopped) return;
            stopped = true;
            updateInput();
            if (prompt != null) prompt.close();
            credentials.close();
            active = null;
            if (transport != null) transport.close();
        }
    }

    @Override protected void onPause() {
        resumed = false;
        if (current != null && !current.stopped) {
            current.updateInput();
            // API 24–29 opens the system credential Activity. Its Fragment delivers only on resume.
            if ((!current.authenticated || current.active != null) && !current.credentials.awaitingDeviceCredential()) {
                current.stop();
                progress.failure(this, "CANCELLED", "已取消密码验证，请重新连接。");
            }
        }
        super.onPause();
    }

    @Override protected void onResume() {
        resumed = true;
        super.onResume();
        if (isFinishing()) return;
        if (current == null) startSession();
        else current.updateInput();
    }

    private void release() {
        if (current == null) return;
        current.stop();
        current = null;
        if (transport != null) transport.detach();
        transport = null;
        root.removeAllViews();
    }

    @Override public void finish() {
        release();
        super.finish();
    }

    @Override protected void onDestroy() {
        release();
        super.onDestroy();
    }
}
