package com.termux.app.mobile.desktop;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.Toast;

import com.termux.app.mobile.desktop.ConnectionTipView.Tip;
import com.termux.app.mobile.desktop.DesktopRoutePlanner.Action;
import com.termux.app.mobile.desktop.DesktopRoutePlanner.CredentialAvailability;
import com.termux.app.mobile.desktop.DesktopRoutePlanner.ProbeResult;
import com.termux.app.mobile.desktop.DesktopRoutePlanner.Route;
import com.termux.app.mobile.desktop.DesktopRoutePlanner.RouteDecision;
import com.termux.app.mobile.desktop.RemoteDesktopTransport.CredentialReady;
import com.termux.app.mobile.desktop.RemoteDesktopTransport.Event;
import com.termux.app.mobile.desktop.RemoteDesktopTransport.LocalFailure;
import com.termux.app.mobile.desktop.credential.DesktopCredentialController;
import com.termux.app.mobile.desktop.credential.DesktopCredentialLease;
import com.termux.app.mobile.desktop.credential.DesktopCredentialScope;
import com.termux.app.mobile.desktop.credential.DesktopCredentialScope.MacAuth;
import com.termux.app.mobile.desktop.credential.DesktopCredentialType;
import com.termux.app.mobile.runtime.DesktopStatusProtocol.Failure;
import com.termux.app.mobile.shortcut.ConnectionShortcut;
import com.termux.app.mobile.shortcut.ConnectionShortcutRepository;

import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BiFunction;

/** One Activity owns routing, prompts and input. Views and credentials never survive recreation. */
public final class RemoteDesktopActivity extends Activity {
    interface TransportFactory {
        RemoteDesktopTransport create(Route route, long generation);
    }

    private static final String PROCESS = java.util.UUID.randomUUID().toString();
    private static final String LAUNCH_PROCESS = "desktopProcess";
    private static final String STATE_ROUTE = "desktopRoute";
    private static final String STATE_CONTROL = "desktopControl";
    private static final String STATE_SPENT = "desktopFallbackSpent";
    private static final String STATE_PROBE = "desktopProbe";
    private static final AtomicLong GENERATIONS = new AtomicLong();

    public static Intent intent(Context context, String shortcut, boolean control) {
        return new Intent(context, RemoteDesktopActivity.class).putExtra("shortcut", shortcut)
            .putExtra("control", control).putExtra(LAUNCH_PROCESS, PROCESS);
    }

    // Updating a specific credential must exercise the corresponding authentication scheme.
    public static Intent credentialIntent(Context context, String shortcut, Route route) {
        return intent(context, shortcut, false, route);
    }

    static Intent intent(Context context, String shortcut, boolean control, Route route) {
        return intent(context, shortcut, control).putExtra("transport", route.name());
    }

    TransportFactory factory = this::createTransport;
    BiFunction<ConnectionShortcut, Boolean, ProbeResult> probe = (target, requestControl) -> {
        try (DesktopProbeClient client = new DesktopProbeClient(this, target)) {
            return client.probe(requestControl);
        }
    };
    private final Handler ui = new Handler(Looper.getMainLooper());
    private FrameLayout content;
    private DesktopConnectionOverlay overlay;
    private ConnectionShortcut machine;
    private boolean control, resumed, fallbackPending, restoringSelection;
    private Route route;
    private DesktopRoutePlanner planner;
    private Thread selection;
    private ProbeResult probeResult;
    private Event stage;
    private String error;
    private DesktopProgress progress;
    private RemoteDesktopTransport transport, cover;
    private View shield;
    private Session current;
    private final Runnable freezeTimeout = this::discardCover;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE | WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        FrameLayout root = new FrameLayout(this);
        root.setSaveFromParentEnabled(false);
        root.setBackgroundColor(0xff0b1018);
        content = new FrameLayout(this);
        overlay = new DesktopConnectionOverlay(this, this::showDetails);
        root.addView(content);
        root.addView(overlay);
        setContentView(root);

        Intent launch = getIntent();
        boolean sameProcess = PROCESS.equals(launch.getStringExtra(LAUNCH_PROCESS))
            && (state == null ? (launch.getFlags() & Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) == 0
                : PROCESS.equals(state.getString(LAUNCH_PROCESS)));
        String initial = launch.getStringExtra("transport");
        String selected = state == null ? initial : state.getString(STATE_ROUTE);
        if (sameProcess) {
            for (Route value : Route.values()) if (value.name().equals(selected)) route = value;
            if (state != null) {
                for (ProbeResult value : ProbeResult.values())
                    if (value.name().equals(state.getString(STATE_PROBE))) probeResult = value;
                restoringSelection = "SELECTING".equals(selected);
                overlay.tip.restore(state);
            }
        }
        control = sameProcess && launch.getBooleanExtra("control", false)
            && (state == null || (routeName().equals(selected) &&
                (PROCESS + routeName()).equals(state.getString(STATE_CONTROL))));
        launch.putExtra("control", control);
        if (route == null || !route.name().equals(initial)) clearCredentialOverride();
        planner = new DesktopRoutePlanner(state != null && state.getBoolean(STATE_SPENT));
    }

    private String routeName() { return route == null ? "SELECTING" : route.name(); }

    @Override protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        state.putString(LAUNCH_PROCESS, PROCESS);
        state.putString(STATE_ROUTE, routeName());
        state.putString(STATE_CONTROL, control ? PROCESS + routeName() : "VIEW");
        state.putBoolean(STATE_SPENT, fallbackPending || planner.spent());
        if (probeResult != null) state.putString(STATE_PROBE, probeResult.name());
        overlay.tip.save(state);
    }

    private void clearCredentialOverride() {
        getIntent().removeExtra("updateCredential");
        getIntent().removeExtra("credentialAuth");
        getIntent().removeExtra("transport");
    }

    private void showDetails() {
        if (resumed && !isFinishing() && !isDestroyed()) overlay.showDetails(route, probeResult, stage, error);
    }

    private boolean loadMachine() {
        String id = getIntent().getStringExtra("shortcut");
        for (ConnectionShortcut candidate : new ConnectionShortcutRepository(this).list()) {
            if (candidate.getType() == ConnectionShortcut.Type.SSH && candidate.getId().equals(id)) {
                machine = candidate;
                return true;
            }
        }
        error = "CONFIG";
        stage = Event.FAILED;
        overlay.show("机器配置不可用", this::start);
        return false;
    }

    private void start() {
        if (!resumed || isFinishing() || isDestroyed() || !loadMachine()) return;
        if (route == null) select();
        else startSelected();
    }

    private void select() {
        route = null;
        stage = null;
        error = null;
        probeResult = null;
        overlay.show("正在检查 Mac 的连接状态…", null);
        if (!restoringSelection) overlay.tip.show(Tip.SELECTING, ConnectionTipView.DURATION);
        restoringSelection = false;
        ConnectionShortcut target = machine;
        boolean requested = control;
        selection = new Thread(() -> {
            Thread worker = Thread.currentThread();
            ProbeResult result;
            try { result = probe.apply(target, requested); }
            catch (RuntimeException unavailable) { result = ProbeResult.CANCELLED; }
            ProbeResult selected = result;
            ui.post(() -> {
                if (selection != worker || !resumed || isFinishing() || isDestroyed()) return;
                selection = null;
                probeResult = selected;
                route = DesktopRoutePlanner.initial(selected);
                startSelected();
            });
        }, "desktop-route");
        selection.start();
    }

    private void cancelSelection() {
        if (selection != null) {
            // DesktopProbeClient retires SSH and clears its staged key off the main thread.
            selection.interrupt();
            selection = null;
        }
    }

    private void startSelected() {
        if (route == Route.WEBRTC || route == Route.VNC) {
            startSession(null);
            return;
        }
        overlay.tip.dismiss();
        stage = Event.FAILED;
        error = probeResult == null ? "CANCELLED" : probeResult.name();
        String advice = "已取消连接。";
        if (route == Route.UPDATE_REQUIRED) advice = "请更新手机和 Mac 客户端。";
        else if (probeResult == ProbeResult.HOST_KEY_REJECTED) advice = "请先在终端核实 Mac 主机身份。";
        else if (probeResult == ProbeResult.SSH_KEY_REJECTED) advice = "请检查手机登录密钥和 Mac 公钥授权。";
        overlay.show(advice, () -> {
            if (resumed && current == null && selection == null) select();
        });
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
        if (!resumed || isFinishing() || isDestroyed() || fallbackPending) return;
        cancelSelection();
        removeSession();
        if (selected != route) clearCredentialOverride();
        route = selected;
        control = control && requestControl;
        getIntent().putExtra("control", control);
        start();
    }

    private void startSession(Action fallback) {
        Session session = new Session();
        current = session;
        stage = Event.CONNECTING;
        if (!session.replacing) error = null;
        progress = new DesktopProgress(this, control, action -> {
            if (session != current || !resumed) return;
            restart(route, control && action != DesktopProgress.Recovery.VIEW_ONLY);
        });
        content.addView(progress);
        if (route == Route.VNC) {
            progress.setVisibility(View.GONE);
            String message = fallback == Action.START_VNC ? "正在连接 Mac，使用已保存的密码前需要验证身份。"
                : session.replacing ? "正在确认 Mac 登录方式…" : "正在连接 Mac…";
            overlay.show(message, null);
        } else overlay.hide(false);
        transport = factory.create(route, session.generation);
        content.addView(transport.view(), 0);
        if (session.replacing) {
            // INVISIBLE can suspend requestAnimationFrame. Render underneath an opaque input
            // shield and, when available, the frozen desktop until the new page has a frame.
            shield = new View(this);
            shield.setClickable(true);
            shield.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            shield.setBackgroundColor(0xff0b1018);
            content.addView(shield, 1);
            transport.view().setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        }
        transport.setInputEnabled(false);
        transport.start(session);
    }

    private void beginFallback(Session failed, Failure reason) {
        failed.retire();
        fallbackPending = true;
        route = Route.VNC;
        clearCredentialOverride();
        content.removeView(progress);
        progress = null;
        overlay.show("正在准备兼容连接…", null);
        RemoteDesktopTransport previous = transport;
        transport = null;
        if (failed.firstFrame) {
            cover = previous;
            previous.view().setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
            ui.postDelayed(freezeTimeout, 750);
            previous.freezeFrame(success -> {
                if (cover != previous) return;
                ui.removeCallbacks(freezeTimeout);
                if (!success) discardCover();
            });
        } else dispose(previous);

        DesktopCredentialController.hasSavedMacPassword(this, machine, saved -> {
            if (current != failed || !fallbackPending || isFinishing() || isDestroyed()) return;
            RouteDecision decision = planner.fallback(Route.WEBRTC, reason,
                saved ? CredentialAvailability.READY_SAVED_MAC : CredentialAvailability.PROMPT_NEEDED);
            planner = decision.next;
            fallbackPending = false;
            current = null;
            if (resumed) startSession(decision.action);
        });
    }

    private void removeShield() {
        if (shield != null) content.removeView(shield);
        shield = null;
    }

    private void discardCover() {
        ui.removeCallbacks(freezeTimeout);
        if (cover == null) return;
        RemoteDesktopTransport old = cover;
        cover = null;
        dispose(old);
    }

    private void dispose(RemoteDesktopTransport previous) {
        content.removeView(previous.view());
        previous.close();
        previous.detach();
    }

    private final class Session implements RemoteDesktopTransport.Listener {
        final long generation = GENERATIONS.incrementAndGet();
        final boolean replacing = route == Route.VNC && planner.spent();
        private boolean stopped, authenticated, firstFrame, live, inputEnabled, pageReady;
        private boolean saveRequested, verified, rejected;
        private DesktopCredentialScope scope;
        private DesktopCredentialPrompt prompt;
        private DesktopCredentialController.Failure problem;
        private DesktopCredentialController credentials = new DesktopCredentialController(RemoteDesktopActivity.this,
            failure -> {
                if (this == current && !isFinishing() && !isDestroyed())
                    Toast.makeText(RemoteDesktopActivity.this, failure.message, Toast.LENGTH_LONG).show();
            });
        private DesktopCredentialLease active;

        private boolean accepts(long token) {
            return this == current && generation == token && !stopped && !isFinishing() && !isDestroyed();
        }

        @Override public void onEvent(long token, Event event, Failure failure) {
            if (!accepts(token)) return;
            switch (event) {
                case AUTHENTICATED:
                    if (scope != null && !verified) return;
                    authenticated = true;
                    break;
                case FIRST_FRAME:
                    if (!authenticated || firstFrame) return;
                    firstFrame = true;
                    if (replacing) {
                        removeShield();
                        transport.view().setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_AUTO);
                    }
                    discardCover();
                    overlay.hide(transport.hasDetailsAction());
                    break;
                case LIVE:
                    if (!firstFrame || live) return;
                    live = true;
                    overlay.tip.show(route == Route.VNC ? Tip.COMPATIBLE : Tip.LOW_LATENCY, ConnectionTipView.DURATION);
                    updateInput();
                    break;
                case FAILED:
                    fail(failure, null);
                    return;
                case CLOSED:
                    finish();
                    return;
                default:
                    break;
            }
            stage = event;
        }

        @Override public void onLocalFailure(long token, LocalFailure failure) {
            if (accepts(token)) fail(null, failure);
        }

        private void fail(Failure failure, LocalFailure localFailure) {
            overlay.tip.dismiss();
            stage = Event.FAILED;
            if (rejected) failure = Failure.PASSWORD_REJECTED;
            if (failure != null) error = failure.name();
            else if (problem != null) error = problem.name();
            else error = localFailure == null ? "FAILED" : localFailure.name();
            if (problem == null && planner.canFallback(route, failure)) {
                beginFallback(this, failure);
                return;
            }
            stop();
            if (route == Route.VNC && !firstFrame && (replacing || !pageReady)) {
                if (rejected) showRetry("Mac 登录验证未通过，请核对账号和密码后重试。");
                else if (problem != null) showRetry(problem.message);
                else if (localFailure != null) showRetry(localFailure.advice);
                else showRetry("兼容连接未完成，请检查 Mac 屏幕共享和登录信息。");
            } else if (route == Route.WEBRTC) {
                overlay.hide(false);
                if (failure != null) progress.failure(RemoteDesktopActivity.this, failure);
                else progress.failure(RemoteDesktopActivity.this, error, "连接已结束，请重新连接。");
            }
        }

        private void showRetry(String message) {
            overlay.show(message, () -> {
                if (current == this) restart(route, control);
            });
        }

        @Override public void onDetails(long token) {
            if (current == this && generation == token) showDetails();
        }

        @Override public void onViewerReady(long token) {
            if (!accepts(token) || route != Route.VNC) return;
            pageReady = true;
            if (!replacing) overlay.hide(true);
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
                    if (!accepts(token)) {
                        if (lease != null) lease.close();
                        credentials.close();
                        return;
                    }
                    if (!resumed) {
                        problem = failure == null ? DesktopCredentialController.Failure.CANCELLED : failure;
                        stop();
                        if (replacing) showRetry(problem.message);
                        else {
                            overlay.hide(false);
                            progress.failure(RemoteDesktopActivity.this, problem.name(), problem.message);
                        }
                        return;
                    }
                    problem = failure;
                    active = lease;
                    saveRequested = save;
                    callback.ready(lease, prompt.username(), failure);
                });
        }

        @Override public boolean credentialResult(long token, DesktopCredentialLease lease, boolean accepted) {
            if (!accepts(token) || lease == null || lease != active || !lease.isCurrent()) return false;
            boolean consumed = accepted ? credentials.authenticationSucceeded(scope, lease, saveRequested)
                : credentials.authenticationRejected(scope, lease);
            active = null;
            verified = accepted && consumed;
            rejected = !accepted && consumed;
            if (!consumed) problem = DesktopCredentialController.Failure.CANCELLED;
            return consumed;
        }

        void updateInput() {
            boolean enabled = resumed && live && !stopped;
            if (inputEnabled == enabled) return;
            inputEnabled = enabled;
            transport.setInputEnabled(enabled);
            if (!enabled) transport.clearInputState();
        }

        void retire() {
            stopped = true;
            updateInput();
            if (prompt != null) prompt.close();
            credentials.close();
            active = null;
        }

        void stop() {
            if (stopped) return;
            retire();
            if (transport != null) transport.close();
        }
    }

    @Override protected void onPause() {
        resumed = false;
        cancelSelection();
        if (current != null && !current.stopped) {
            current.updateInput();
            // API 24–29 launches a separate Activity for device credential confirmation.
            if ((!current.authenticated || current.active != null) && !current.credentials.awaitingDeviceCredential()) {
                current.stop();
                current.showRetry("已取消密码验证，请重新连接。");
            }
        }
        super.onPause();
    }

    @Override protected void onResume() {
        resumed = true;
        super.onResume();
        if (isFinishing()) return;
        if (current == null) start();
        else current.updateInput();
    }

    private void removeSession() {
        removeShield();
        if (current != null) current.stop();
        current = null;
        if (transport != null) {
            content.removeView(transport.view());
            transport.detach();
            transport = null;
        }
        if (progress != null) content.removeView(progress);
        progress = null;
    }

    private void release() {
        cancelSelection();
        discardCover();
        removeSession();
        overlay.close();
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
