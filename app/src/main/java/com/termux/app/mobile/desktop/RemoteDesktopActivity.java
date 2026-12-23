package com.termux.app.mobile.desktop;

import com.termux.app.mobile.ui.RelaySheet;

import com.termux.app.mobile.desktop.log.*;
import com.termux.app.mobile.desktop.log.DesktopLogEvent.Component;
import com.termux.app.mobile.desktop.log.DesktopLogEvent.Level;

import android.app.Activity;
import android.net.Network;
import android.net.ConnectivityManager;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import static com.termux.app.mobile.ui.RelayUi.dp;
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
import com.termux.app.mobile.runtime.RelayTunnelService;
import com.termux.app.mobile.shortcut.ConnectionShortcut;
import com.termux.app.mobile.shortcut.ConnectionShortcutRepository;

import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BiFunction;

/** One Activity owns routing, prompts and input. Views and credentials never survive recreation. */
public final class RemoteDesktopActivity extends Activity {
    // Shared by both WebViews only for this session, never saved to machine preferences.
    volatile boolean slideControls, manualSlideControls;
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
    BiFunction<ConnectionShortcut, Boolean, ProbeResult> probe;
    private ProbeResult probeMachine(ConnectionShortcut target, boolean requestControl, boolean upgrading) {
        if (probe != null) return probe.apply(target, requestControl);
        try (DesktopProbeClient client = new DesktopProbeClient(this, target, upgrading)) {
            ProbeResult result = client.probe(requestControl);
            client.recordTimings(log);
            String times = client.timings();
            Thread worker = Thread.currentThread();
            ui.post(() -> { if (selection == worker) probeTimings = times; });
            return result;
        }
    }
    private final Handler ui = new Handler(Looper.getMainLooper());
    private FrameLayout content;
    private DesktopConnectionOverlay overlay;
    private ConnectionShortcut machine;
    private boolean control, resumed, fallbackPending, restoringSelection;
    private Route route;
    private DesktopRoutePlanner planner;
    private Thread selection;
    private volatile ProbeResult probeResult;
    private volatile String upgradeMessage;
    String routeReason() {
        if (upgradeMessage != null) return upgradeMessage;
        ProbeResult last = probeResult;
        if (last == ProbeResult.READY) return "上次预检通过，可在详情中检查低延迟连接。";
        return DesktopConnectionOverlay.reason(last);
    }
    private String probeTimings;
    private int transientChecks;
    private boolean retryPreparation, preparationRetryUsed;
    private Event stage;
    private String error;
    private DesktopProgress progress;
    private RemoteDesktopTransport transport, cover;
    private View shield;
    private Session current;
    private final Runnable freezeTimeout = this::discardCover;

    private DesktopReconnect recovery;
    private DesktopViewport savedView;
    private boolean recovering;
    private ConnectivityManager networks;
    private Network network;
    private int vpnBearer;
    private long bearerChangedUntil;

    // Android can retain a VPN Network while its underlying radio changes.
    private void observeBearer(android.net.NetworkCapabilities caps) {
        if (caps == null || !caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_VPN)) return;
        boolean wifi = caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI);
        boolean cell = caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_CELLULAR);
        if (wifi == cell) return;
        int next = wifi ? 1 : 2;
        if (vpnBearer != 0 && vpnBearer != next) {
            bearerChangedUntil = now() + DesktopReconnect.GRACE;
            if (current != null && current.stopped && current.closedNetworkDeadline > now())
                recoverClosedTunnel();
        }
        vpnBearer = next;
    }
    private boolean vpn, observing;
    private final Runnable expiry = this::finish;
    private final Runnable remind = this::showRenewal;
    private LinearLayout desktopLayout;
    private View renewal;
    private boolean waiting;

    private void showRenewal() {
        if (!resumed || isFinishing() || renewal != null || current == null || !current.live) return;
        android.widget.Button button = new android.widget.Button(this);
        button.setTag("desktop_renew");
        button.setText("会话将在 1 分钟内结束 · 重新连接");
        button.setTextSize(15);
        button.setTextColor(0xff10243a);
        button.setBackgroundTintList(android.content.res.ColorStateList.valueOf(0xff88e5c8));
        button.setMinimumHeight(dp(this,48));
        button.setMinHeight(dp(this,48));
        button.setSingleLine(false);
        button.setPadding(dp(this,12),dp(this,6),dp(this,12),dp(this,6));
        button.setOnClickListener(v -> {
            if (!resumed || isFinishing() || machine == null) return;
            ConnectionShortcut previous = machine;
            if (!loadMachine() || !previous.equals(machine)) { finish(); return; }
            Intent next = intent(this, machine.getId(), control);
            finish();
            startActivity(next);
        });
        renewal = button;
        // Keep the renewal action out of the remote input surface and shortcut bar.
        desktopLayout.addView(button, 0, new LinearLayout.LayoutParams(-1,-2));
    }
    private final Runnable grace = this::interrupted;
    private final Runnable handoffTimeout = () -> { if (current != null && current.restoring) finish(); };
    private final ConnectivityManager.NetworkCallback observer = new ConnectivityManager.NetworkCallback() {
        @Override public void onAvailable(Network n) { ui.post(() -> changed(n)); }
        @Override public void onCapabilitiesChanged(Network n,android.net.NetworkCapabilities caps) {
            ui.post(()->{
                if (resumed && n.equals(network) && n.equals(networks.getActiveNetwork())) observeBearer(caps);
                if(resumed && recovering && waiting && current==null && n.equals(networks.getActiveNetwork())
                        && (!vpn || isVpn(n)))waitForNetwork();
            });
        }
        @Override public void onLost(Network n) {
            ui.post(() -> { if (n.equals(network)) changed(null); });
        }
    };

    private static long now() { return android.os.SystemClock.elapsedRealtime(); }

    private boolean isVpn(Network n) {
        android.net.NetworkCapabilities caps = n == null ? null : networks.getNetworkCapabilities(n);
        return caps != null && caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_VPN);
    }

    private void changed(Network next) {
        if (!resumed || java.util.Objects.equals(network, next)) return;
        Network before = network;
        network = next;
        vpnBearer = 0;
        bearerChangedUntil = 0;
        if (next != null) observeBearer(networks.getNetworkCapabilities(next));
        if (before != null && current != null && current.stopped
                && current.closedNetworkDeadline > now()) {
            recoverClosedTunnel();
            return;
        }
        if (recovering && waiting && current == null && next != null && (!vpn || isVpn(next))) {
            waitForNetwork();
            return;
        }
        if (before != null && current != null && !current.stopped) {
            if (current.live) interrupted();
            else if (recovering) {
                // A second network change may arrive while Relay is coming back.
                // Retire the old lease before restarting. Never replay a proof.
                boolean preparing = route == Route.WEBRTC && !current.authenticated &&
                    transport != null && transport.beforeAuthenticationProof();
                if (current.rejected || current.problem != null ||
                        (!preparing && (current.active != null ||
                            (current.scope != null && !current.authenticated)))) { finish(); return; }
                ui.removeCallbacks(handoffTimeout);
                removeSession();
                waitForNetwork();
                return;
            }
        }
        if (recovering && current != null && vpn && !isVpn(next)) { finish(); return; }
        if (!recovering) vpn = isVpn(next);
    }

    private void recoverClosedTunnel() {
        recovering = true;
        cancelUpgrade();
        cancelSelection();
        ui.removeCallbacks(grace);
        ui.removeCallbacks(handoffTimeout);
        overlay.tip.dismiss();
        removeSession();
        discardCover();
        waitForNetwork();
    }

    private void interrupted() {
        if (!resumed || current == null || current.stopped || !current.live) return;
        ui.removeCallbacks(grace);
        cancelUpgrade();
        cancelSelection();
        recovering = true;
        ui.removeCallbacks(handoffTimeout);
        current.retire();
        overlay.tip.dismiss();
        content.removeView(progress);
        progress = null;
        RemoteDesktopTransport old = transport;
        transport = null;
        current = null;
        cover = old;
        old.view().setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        ui.postDelayed(freezeTimeout, 750);
        old.clearForHandoff(view -> {
            if (cover != old) return;
            savedView = view;
            old.freezeFrame(ok -> {
                if (cover != old) return;
                ui.removeCallbacks(freezeTimeout);
                if (!ok) discardCover();
            });
        });
        waitForNetwork();
    }

    private void waitForNetwork() {
        if (!resumed) return;
        waiting = false;
        long delay = recovery.next(now());
        if (delay < 0) {
            if (now() >= recovery.deadline) { finish(); return; }
            overlay.show("重连未成功，请检查 Mac 电源和 Relay 连接。", () -> {
                if (!resumed || !recovering || current != null) return;
                recovery.attempts = 0;
                waitForNetwork();
            });
            return;
        }
        overlay.show("网络已断开，正在重连 " + recovery.attempts + "/5", null);
        long ticket = recovery.generation;
        ui.postDelayed(() -> {
            if (!resumed || !recovering || ticket != recovery.generation || current != null) return;
            if (now() >= recovery.deadline) { finish(); return; }
            network = networks.getActiveNetwork();
            if (network == null || (vpn && !isVpn(network))) {
                waiting = true;
                recovery.attempts--;
                // Some devices restore a VPN on the same Network without onAvailable.
                ui.postDelayed(()->{
                    if(!resumed || !waiting || !recovering || current!=null || ticket!=recovery.generation)return;
                    waitForNetwork();
                },3000);
                overlay.show(vpn ? "等待 VPN 恢复后自动重连…" : "等待网络恢复后自动重连…", null);
                return;
            }
            vpn = isVpn(network);
            ConnectionShortcut previous = machine;
            if (!loadMachine() || !previous.equals(machine)) { finish(); return; }
            clearCredentialOverride();
            startSession(null);
        }, delay);
    }

    private DesktopSessionLog log;
    DesktopInsights insights;
    volatile boolean keyboardOpen;
    volatile String sceneChoice="auto";
    String healthReport(){
        com.termux.app.mobile.runtime.RelayProgress relay=com.termux.app.mobile.runtime.RelayTunnelService.progress();
        boolean live = stage == Event.LIVE && !recovering;
        boolean sshFailed = stage == Event.FAILED && "SSH_UNAVAILABLE".equals(error);
        String ssh = live ? "会话已建立" : sshFailed ? "连接失败" : "等待会话确认";
        String network=networks.getActiveNetwork()==null?"无可用网络，请检查 Wi-Fi 或移动数据":
            isVpn(networks.getActiveNetwork())?"VPN 已连接":"未检测到 VPN";
        String suggestion="";
        if(networks.getActiveNetwork()==null)suggestion="联网后会自动重试。";
        else if(recovering)suggestion="正在恢复连接，请保持当前网络。";
        else if(sshFailed && machine != null && machine.isDirect())
            suggestion="请确认手机能直连电脑的局域网地址，检查热点分配的 IP 和 Mac 远程登录。";
        else if(sshFailed)
            suggestion="未能连接 Mac。请核对主机地址、VPN 和远程登录，再从终端检查 SSH 连接。";
        else if(live && route==Route.VNC && (probeResult==ProbeResult.TIMEOUT||probeResult==ProbeResult.UNAVAILABLE))
            suggestion="兼容画面可用。请检查手机与 Mac 的网络连接。";
        else if(route==Route.WEBRTC && stage==Event.LIVE && relay!=null && !relay.running()
                && relay.state!=com.termux.app.mobile.runtime.RelayMaintenance.State.CONNECTED)
            suggestion="当前桌面可用。其他设备访问手机前，请在连接与诊断中修复回连。";
        String mode=route==Route.VNC?"兼容连接":route==Route.WEBRTC?"低延迟连接":"等待选择";
        String back=com.termux.app.mobile.runtime.RelayTunnelService.isPaused(this)?"已暂停":
            relay==null?"待确认":relay.running()?"正在检查":relay.state==com.termux.app.mobile.runtime.RelayMaintenance.State.CONNECTED?"已验证":"未验证";
        return (suggestion.isEmpty()?"":suggestion+"\n")+"网络 · "+network+"\n手机回连 · "+back+"\nSSH · "+(machine != null && machine.isDirect() ? "局域网直连 · " : "")+ssh+"\n桌面 · "+mode+"\n"+(insights==null?"":insights.report());
    }
    private static final int EXPORT_SESSION = 842, EXPORT_DAY = 843;

    private void diagnostics() {
        new RelaySheet(this).options(3).setTitle("远程桌面诊断")
            .setItems(new String[]{insights!=null&&insights.events!=null?"导出本次双端诊断":"导出本次连接日志", "导出最近 24 小时日志", "本次连接开启详细日志（30 分钟）", "清空诊断日志"}, (dialog, index) -> {
                if (index <= 1) {
                    try {
                        startActivityForResult(new Intent(Intent.ACTION_CREATE_DOCUMENT)
                            .addCategory(Intent.CATEGORY_OPENABLE).setType("application/zip")
                            .putExtra(Intent.EXTRA_TITLE, "desktop-diagnostics.zip"),
                            index == 0 ? EXPORT_SESSION : EXPORT_DAY);
                    } catch (android.content.ActivityNotFoundException unavailable) {
                        Toast.makeText(this, "无法打开文件选择器", Toast.LENGTH_SHORT).show();
                    }
                } else if (index == 2) {
                    log.enableDetail();
                    Toast.makeText(this, "已开启详细日志", Toast.LENGTH_SHORT).show();
                } else new RelaySheet(this).destructive().setTitle("清空诊断日志？").setMessage("将删除这台手机上的全部远程桌面诊断日志。此操作无法撤销。")
                    .setNegativeButton("取消", null).setPositiveButton("清空", (d, i) -> manageLogs(null, false)).show();
            }).show();
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if ((request == EXPORT_SESSION || request == EXPORT_DAY) && result == RESULT_OK && data != null && data.getData() != null
                && "content".equals(data.getData().getScheme())) manageLogs(data.getData(), request == EXPORT_DAY);
    }

    private void manageLogs(android.net.Uri destination, boolean day) {
        String session = day ? null : log.sessionId;
        long now = System.currentTimeMillis();
        Context app = getApplicationContext();
        final org.json.JSONArray peer=day||insights==null?null:insights.events;
        new Thread(() -> {
            DesktopLogStore store = DesktopLogStore.get(app);
            boolean ok;
            if (destination == null) {ok = store.clearAll(true); if(ok&&insights!=null)insights.events=null;}
            else try (java.io.OutputStream out = app.getContentResolver().openOutputStream(destination)) {
                DesktopLogExporter.export(store, out, day ? Math.max(0L, now - 86_400_000L) : 0L,
                    day ? now : Long.MAX_VALUE, session,peer);
                ok = true;
            } catch (Exception unavailable) { ok = false; }
            String message = ok ? (destination == null ? "日志已清空" : peer!=null?"已导出手机日志和 Mac 事件摘要":"已导出手机日志") : "日志操作失败";
            ui.post(() -> Toast.makeText(app, message, Toast.LENGTH_SHORT).show());
        }, "desktop-log-management").start();
    }

    private final android.content.BroadcastReceiver screenOff = new android.content.BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            if (Intent.ACTION_SCREEN_OFF.equals(intent.getAction()) && current != null) current.stopClipboard();
        }
    };

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        registerReceiver(screenOff, new android.content.IntentFilter(Intent.ACTION_SCREEN_OFF));
        networks = getSystemService(ConnectivityManager.class);
        recovery = new DesktopReconnect(state == null ? now() : state.getLong("desktopStart", now()));
        if (state != null) recovery.attempts = state.getInt("desktopAttempts");
        log = DesktopSessionLog.start(DesktopLogStore.get(this), getIntent().getStringExtra("shortcut"));
        insights=new DesktopInsights(this,getIntent().getStringExtra("shortcut"),log.sessionId);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        // Allow manual screenshots. Credential dialogs protect their own windows.
        if (android.os.Build.VERSION.SDK_INT >= 33) setRecentsScreenshotEnabled(false);
        FrameLayout root = new FrameLayout(this);
        root.setSaveFromParentEnabled(false);
        root.setBackgroundColor(0xff0b1018);
        content = new FrameLayout(this);
        overlay = new DesktopConnectionOverlay(this, this::showDetails);
        root.addView(content);
        root.addView(overlay);
        desktopLayout = new LinearLayout(this);
        desktopLayout.setOrientation(LinearLayout.VERTICAL);
        desktopLayout.setBackgroundColor(0xff0b1018);
        desktopLayout.addView(root, new LinearLayout.LayoutParams(-1,0,1));
        setContentView(desktopLayout);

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
        state.putLong("desktopStart", recovery.deadline - 1200000);
        state.putInt("desktopAttempts", recovery.attempts);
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
        if (!resumed || isFinishing() || isDestroyed()) return;
        boolean canUpgrade = upgradeAllowed();
        boolean keepingLogin = current != null && current.login != null && current.login.holdingLogin();
        overlay.showDetails(route, probeResult, probeTimings, stage, error, keepingLogin, this::diagnostics, !canUpgrade ? null : () -> {
            if (!resumed || upgrade != null || current == null || current.stopped || route != Route.VNC) return;
            cancelSelection();
            ui.removeCallbacks(poll);
            probeLogin(true);
        });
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
        upgradeMessage = null;
        probeTimings = null;
        transientChecks = 0;
        retryPreparation = preparationRetryUsed = false;
        overlay.show("正在检查 Mac 的连接状态…", null);
        if (!restoringSelection) overlay.tip.show(Tip.SELECTING, ConnectionTipView.DURATION);
        restoringSelection = false;
        ConnectionShortcut target = machine;
        boolean requested = control;
        selection = new Thread(() -> {
            Thread worker = Thread.currentThread();
            ProbeResult result;
            try { result = probeMachine(target, requested, false); }
            catch (RuntimeException unavailable) { result = ProbeResult.CANCELLED; }
            ProbeResult selected = result;
            ui.post(() -> {
                if (selection != worker || !resumed || isFinishing() || isDestroyed()) return;
                selection = null;
                recordProbe(selected);
                probeResult = selected;
                route = DesktopRoutePlanner.initial(selected);
                startSelected();
            });
        }, "desktop-route");
        selection.start();
    }

    private void recordProbe(ProbeResult result) {
        log.record(Level.INFO, Component.ROUTER, DesktopLogEvent.Event.CLASSIFICATION, b -> {
            b.stage(DesktopLogEvent.Stage.ROUTING);
            switch (result) {
                case READY: b.outcome(DesktopLogEvent.Outcome.SUCCESS); return;
                case TIMEOUT: b.outcome(DesktopLogEvent.Outcome.TIMEOUT); return;
                case CANCELLED: b.outcome(DesktopLogEvent.Outcome.CANCELLED); return;
                case SSH_KEY_REJECTED: b.code(DesktopLogEvent.Code.SSH_KEY_REJECTED); break;
                case HOST_KEY_REJECTED: b.code(DesktopLogEvent.Code.HOST_KEY_REJECTED); break;
                case LOCKED: b.code(DesktopLogEvent.Code.USER_SESSION_LOCKED); break;
                case RUNTIME_UNAVAILABLE: b.code(DesktopLogEvent.Code.RUNTIME_UNAVAILABLE); break;
                case UNAVAILABLE: b.code(DesktopLogEvent.Code.SSH_UNAVAILABLE); break;
                default: break;
            }
            b.outcome(DesktopLogEvent.Outcome.FAILURE);
        });
    }

    private void cancelSelection() {
        if (selection != null) {
            if (transport != null) transport.prioritizeHandshake(false);
            // DesktopProbeClient retires SSH and clears its staged key off the main thread.
            recordProbe(ProbeResult.CANCELLED);
            selection.interrupt();
            selection = null;
        }
    }

    private void startSelected() {
        if (route == Route.WEBRTC || route == Route.VNC) {
            startSession(null);
            return;
        }
        log.record(Level.INFO, Component.ROUTER, DesktopLogEvent.Event.STOP,
            b -> {
                if (probeResult == ProbeResult.SSH_KEY_REJECTED) b.code(DesktopLogEvent.Code.SSH_KEY_REJECTED);
                if (probeResult == ProbeResult.HOST_KEY_REJECTED) b.code(DesktopLogEvent.Code.HOST_KEY_REJECTED);
                b.outcome(probeResult == ProbeResult.CANCELLED ? DesktopLogEvent.Outcome.CANCELLED
                    : DesktopLogEvent.Outcome.FAILURE);
            });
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
        return new WebRtcTransport(this, machine, control, generation,
            upgrade != null && upgrade.next.generation == generation ? upgrade.panel : progress);
    }

    void restart(Route selected, boolean requestControl) {
        if (!resumed || isFinishing() || isDestroyed() || fallbackPending || recovering) return;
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
        if (session.replacing || recovering) {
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
        log.record(Level.INFO, route == Route.VNC ? Component.VNC : Component.WEBRTC,
            DesktopLogEvent.Event.ROUTE, b -> b.stage(DesktopLogEvent.Stage.ROUTING));
        if (recovering) overlay.show("网络已断开，正在重连 " + recovery.attempts + "/5", null);
        transport.start(session);
    }

    private void beginFallback(Session failed, Failure reason) {
        log.record(Level.INFO, Component.ROUTER, DesktopLogEvent.Event.FALLBACK, b -> {});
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
            discardCover();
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

    private Upgrade upgrade;
    private long nextPoll, relayRevision;
    private final Runnable poll = new Runnable() {
        @Override public void run() {
            if (!canPoll() || selection != null) return;
            long remaining = nextPoll - now();
            if (remaining > 0 && relayRevision == RelayTunnelService.recoveryRevision()) {
                ui.postDelayed(this, Math.min(5000,remaining));
                return;
            }
            probeLogin(false);
        }
    };

    private boolean upgradeAllowed() {
        return resumed && !isFinishing() && !isDestroyed() && route == Route.VNC
            && current != null && current.live && !current.disconnected && !current.stopped
            && upgrade == null
            && !getIntent().hasExtra("transport") && !getIntent().getBooleanExtra("updateCredential", false);
    }

    private boolean canPoll() {
        // After fallback, allow an explicit check without starting a VNC/WebRTC retry loop.
        return !planner.spent() && upgradeAllowed() && now() < recovery.deadline &&
            (retryPreparation || probeResult == ProbeResult.LOCKED || probeResult == ProbeResult.LOGIN_WINDOW
            || probeResult == ProbeResult.TIMEOUT || probeResult == ProbeResult.UNAVAILABLE);
    }

    private void schedulePoll() {
        ui.removeCallbacks(poll);
        if (!canPoll() || selection != null) return;
        relayRevision = RelayTunnelService.recoveryRevision();
        nextPoll = now() + (transientChecks >= 3 ? 30000 : 5000);
        ui.postDelayed(poll, 5000);
    }

    private void probeLogin(boolean manual) {
        if (!upgradeAllowed() || selection != null || (!manual && !canPoll())) return;
        retryPreparation = false;
        if (manual) preparationRetryUsed = false;
        if (manual) Toast.makeText(this,"正在检查低延迟连接…",Toast.LENGTH_SHORT).show();
        transport.prioritizeHandshake(true);
        upgradeMessage = "正在检查低延迟连接。";
        ConnectionShortcut target = machine;
        boolean requested = control;
        selection = new Thread(() -> {
            Thread worker = Thread.currentThread();
            ProbeResult result;
            try { result = probeMachine(target, requested, true); }
            catch (RuntimeException unavailable) { result = ProbeResult.CANCELLED; }
            ProbeResult selected = result;
            ui.post(() -> {
                if (selection != worker) return;
                selection = null;
                if (transport != null) transport.prioritizeHandshake(false);
                if (!upgradeAllowed()) return;
                recordProbe(selected);
                probeResult = selected;
                upgradeMessage = null;
                if (selected == ProbeResult.TIMEOUT || selected == ProbeResult.UNAVAILABLE)
                    transientChecks++;
                else transientChecks = 0;
                if (manual && selected != ProbeResult.READY)
                    Toast.makeText(this, DesktopConnectionOverlay.reason(selected) + " 已保留当前连接。",Toast.LENGTH_LONG).show();
                if (selected == ProbeResult.READY) {
                    upgrade = new Upgrade();
                    upgrade.acquire(manual);
                } else schedulePoll();
            });
        }, "desktop-login");
        selection.start();
    }

    private void cancelUpgrade() {
        ui.removeCallbacks(poll);
        upgradeMessage = null;
        if (upgrade != null) {
            upgrade.paused = false; // lifecycle teardown or old-session failure must not resume input
            upgrade.abort();
        }
    }

    /** Until both pages acknowledge, all ordinary lifecycle operations still own VNC. */
    private final class Upgrade {
        final Session next = new Session();
        final DesktopHandoff handoff = new DesktopHandoff();
        final DesktopProgress panel = new DesktopProgress(RemoteDesktopActivity.this, control, action -> {
            if (current == next && resumed) restart(route, control && action != DesktopProgress.Recovery.VIEW_ONLY);
        });
        final Runnable timeout = this::timedOut;
        RemoteDesktopTransport candidate;
        View offer;
        long deadline, started;
        boolean paused;
        DesktopProgress.Step preparing = DesktopProgress.Step.SSH;

        void advancePreparation(DesktopProgress.Step step) {
            if (paused || step == DesktopProgress.Step.LIVE || step.ordinal() <= preparing.ordinal() || !valid()) return;
            preparing = step;
            upgradeMessage = "低延迟连接 · " + step.label + "，当前桌面仍可操作。";
            ui.removeCallbacks(timeout);
            deadline = android.os.SystemClock.uptimeMillis() + DesktopHandoff.stepBudget(step);
            ui.postAtTime(timeout, deadline);
        }

        void timedOut() {
            if (upgrade != this) return;
            handoff.onTimeout(next.generation);
            boolean retry = !paused && !preparationRetryUsed &&
                (preparing == DesktopProgress.Step.SSH || preparing == DesktopProgress.Step.MEDIA ||
                 preparing == DesktopProgress.Step.FRAME);
            failed(paused ? "INPUT_TRANSFER_TIMEOUT" : "PREPARE_" + preparing.name() + "_TIMEOUT",
                paused ? "输入交接超时" : "低延迟连接准备超时 · " + preparing.label, DesktopLogEvent.Outcome.TIMEOUT);
            // Do not retry an authentication timeout or input handoff on a timer.
            if (retry && !planner.spent() && upgradeAllowed()) {
                preparationRetryUsed = true;
                retryPreparation = true;
                schedulePoll();
            }
        }

        DesktopLogEvent.Stage failureStage() {
            if (paused) return DesktopLogEvent.Stage.SWITCHING;
            switch (preparing) {
                case SSH: return DesktopLogEvent.Stage.SSH_CONNECTING;
                case AUTH: return DesktopLogEvent.Stage.AUTHENTICATING;
                case WAKE: return DesktopLogEvent.Stage.POWER_WAKING;
                case CAPTURE: return DesktopLogEvent.Stage.CAPTURE_STARTING;
                case MEDIA: return DesktopLogEvent.Stage.MEDIA_CONNECTING;
                default: return DesktopLogEvent.Stage.CONNECTED;
            }
        }

        void failed(String code, String message, DesktopLogEvent.Outcome outcome) {
            if (upgrade != this) return;
            error = code;
            upgradeMessage = message + "，已保留兼容连接。";
            log.record(Level.WARN, Component.ROUTER, DesktopLogEvent.Event.HANDOFF, b ->
                b.stage(failureStage()).outcome(outcome).durationMs(now()-started));
            abort();
            if (resumed && !isFinishing())
                Toast.makeText(RemoteDesktopActivity.this, upgradeMessage, Toast.LENGTH_LONG).show();
        }

        void acquire(boolean manual) {
            next.scope = DesktopCredentialScope.from(machine, DesktopCredentialType.WEBRTC, null);
            next.prompt = new DesktopCredentialPrompt(RemoteDesktopActivity.this, machine, control, null, false);
            String attempt = java.util.UUID.randomUUID().toString().replace("-", "");
            next.credentials.request(next.scope, attempt, (status, entry) -> {
                if (upgrade != this || !resumed) return;
                if (manual) { next.prompt.show(status, entry); return; }
                android.widget.Button button = new android.widget.Button(RemoteDesktopActivity.this);
                button.setText("切换到低延迟连接");
                button.setTag("desktop_upgrade");
                button.setOnClickListener(v -> {
                    if (upgrade != this || !resumed || offer != v) return;
                    removeOffer();
                    next.prompt.show(status, entry);
                });
                offer = button;
                content.addView(button, new FrameLayout.LayoutParams(-2, -2,
                    android.view.Gravity.TOP | android.view.Gravity.CENTER_HORIZONTAL));
                ui.postDelayed(expireOffer, 15000);
            }, (lease, save, failure) -> {
                if (upgrade != this || !resumed || lease == null || !handoff.begin(next.generation, lease)) {
                    if (lease != null) lease.close();
                    abort();
                    return;
                }
                next.credentialSource();
                next.active = lease;
                next.saveRequested = save;
                started = now();
                error = null;
                upgradeMessage = "正在准备低延迟连接，当前桌面仍可操作。";
                deadline = android.os.SystemClock.uptimeMillis() + DesktopHandoff.PREPARE_MS;
                ui.postAtTime(timeout, deadline);
                overlay.tip.show(Tip.OPTIMIZING, ConnectionTipView.DURATION);
                candidate = factory.create(Route.WEBRTC, next.generation);
                candidate.view().setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
                content.addView(candidate.view(), 0);
                shield = new View(RemoteDesktopActivity.this);
                shield.setBackgroundColor(0xff0b1018);
                shield.setClickable(true);
                content.addView(shield, 1);
                candidate.setInputEnabled(false);
                log.record(Level.INFO, Component.ROUTER, DesktopLogEvent.Event.HANDOFF, b -> b.outcome(DesktopLogEvent.Outcome.STARTED));
                transport.prioritizeHandshake(true);
                candidate.start(next);
            });
        }

        final Runnable expireOffer = this::abort;
        void removeOffer() {
            ui.removeCallbacks(expireOffer);
            if (offer != null) content.removeView(offer);
            offer = null;
        }

        boolean valid() {
            if (upgrade != this) return false;
            if (!resumed || isFinishing() || isDestroyed() || !next.credentials.attemptCurrent()) {
                abort();
                return false;
            }
            if (android.os.SystemClock.uptimeMillis() >= deadline) { timedOut(); return false; }
            return true;
        }

        void event(Event event, Failure failure) {
            if (!valid()) return;
            if (event == Event.FAILED || event == Event.CLOSED) {
                // A peer can close the signaling stream before WebView reports an ICE failure.
                // Preserve the observed stage without guessing why the connection ended.
                if (failure == null && preparing == DesktopProgress.Step.MEDIA && !paused) {
                    failed("HANDOFF_MEDIA_FAILED", "建立低延迟媒体连接时中断", DesktopLogEvent.Outcome.FAILURE);
                    return;
                }
                String message = failure == Failure.DEVICE_PROOF_REJECTED ? "设备验证未完成" :
                    failure == Failure.PASSWORD_REJECTED ? "桌面连接密码未通过" :
                    failure == Failure.ICE_DIRECT_FAILED ? "低延迟媒体连接未建立" : "低延迟连接未能建立";
                failed(failure == null ? "HANDOFF_FAILED" : failure.name(),message,DesktopLogEvent.Outcome.FAILURE);
                return;
            }
            if (event == Event.AUTHENTICATED && next.verified) next.authenticated = true;
            if (event == Event.FIRST_FRAME && next.authenticated) next.firstFrame = true;
            long token = next.generation;
            if (event != Event.LIVE || !next.firstFrame || !handoff.onFirstFrame(token)) return;
            ui.removeCallbacks(timeout);
            deadline = android.os.SystemClock.uptimeMillis() + DesktopHandoff.INPUT_TRANSFER_MS;
            ui.postAtTime(timeout,deadline);
            paused = true;
            current.inputEnabled = false;
            transport.setInputEnabled(false);
            transport.clearForHandoff(viewport -> {
                if (!valid()) return;
                if (viewport == null) { abort(); return; }
                if (!handoff.cleared(token)) return;
                candidate.resumeForHandoff(viewport, ready -> {
                    if (!valid()) return;
                    if (!ready) { abort(); return; }
                    if (handoff.resumeAcknowledged(token)) commit();
                });
            });
        }

        void commit() {
            log.record(Level.INFO, Component.ROUTER, DesktopLogEvent.Event.HANDOFF, b ->
                b.outcome(DesktopLogEvent.Outcome.SUCCESS).durationMs(now()-started));
            upgradeMessage = null;
            error = null;
            upgrade = null;
            ui.removeCallbacks(timeout);
            current.retire();
            RemoteDesktopTransport old = transport;
            current = next;
            transport = candidate;
            route = Route.WEBRTC;
            stage = Event.LIVE;
            next.live = true;
            recovery.live(now());
            content.removeView(progress);
            progress = panel;
            progress.setVisibility(View.GONE);
            content.addView(progress);
            removeShield();
            candidate.view().setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_AUTO);
            overlay.hide(candidate.hasDetailsAction());
            // Both pages acknowledged the handoff. Tie the input-free VNC socket to this
            // WebRTC session only, including its original deadline and revocation paths.
            content.removeView(old.view());
            if (old.holdLogin()) next.login = old;
            else dispose(old);
            overlay.tip.show(next.login == null ? Tip.UPGRADED : Tip.LOGIN_HELD, ConnectionTipView.DURATION);
            next.updateInput();
            if(keyboardOpen)candidate.restoreKeyboard();
        }

        void abort() {
            if (upgrade != this) return;
            if (error == null) upgradeMessage = null;
            upgrade = null;
            handoff.cancel();
            ui.removeCallbacks(timeout);
            removeOffer();
            next.retire();
            if (candidate != null) {
                if (transport != null) transport.prioritizeHandshake(false);
                dispose(candidate);
                removeShield();
                overlay.tip.dismiss();
            }
            if (paused && !isFinishing() && !isDestroyed() && current!=null) {
                current.updateInput();
                if(keyboardOpen && resumed && transport!=null)transport.restoreKeyboard();
            }
        }
    }

    private final class Session implements RemoteDesktopTransport.Listener {
        final long generation = GENERATIONS.incrementAndGet();
        final boolean replacing = route == Route.VNC && planner.spent();
        private boolean stopped, authenticated, firstFrame, live, inputEnabled, pageReady;
        private RemoteDesktopTransport login;
        private boolean disconnected, awaitingFrame, restoring;
        private long closedNetworkDeadline;

        @Override public void connectivity(long token, boolean connected) {
            if (!accepts(token) || this != current || !live) return;
            if (!resumed) {
                if (!connected) disconnected = true;
                return;
            }
            if (connected) {
                awaitingFrame = disconnected && !restoring;
                return;
            }
            awaitingFrame = false;
            if (restoring) { interrupted(); return; }
            if (disconnected) return;
            disconnected = true;
            updateInput();
            cancelUpgrade();
            cancelSelection();
            overlay.show("网络暂时中断…", null);
            ui.postDelayed(grace, DesktopReconnect.GRACE);
        }

        @Override public void recoveredFrame(long token) {
            if (!accepts(token) || this != current || !awaitingFrame || !disconnected) return;
            awaitingFrame = false;
            ui.removeCallbacks(grace);
            restoreInput(token);
        }

        private void restoreInput(long token) {
            restoring = true;
            ui.postDelayed(handoffTimeout, 2000);
            transport.resumeForHandoff(savedView, ok -> {
                if (current != this || !accepts(token) || !restoring) return;
                ui.removeCallbacks(handoffTimeout);
                if (!ok || !resumed || now() >= recovery.deadline) { finish(); return; }
                savedView = null;
                restoring = false;
                recovering = false;
                if (disconnected) {
                    disconnected = false;
                    recovery.live(now());
                    overlay.hide(transport.hasDetailsAction());
                    updateInput();
                    schedulePoll();
                } else onEvent(token, Event.LIVE, null);
                if(keyboardOpen && transport!=null && resumed)transport.restoreKeyboard();
            });
        }

        private boolean delivered;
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
            return (this == current || (upgrade != null && upgrade.next == this))
                && generation == token && !stopped && !isFinishing() && !isDestroyed();
        }

        void credentialSource() {
            log.record(Level.INFO, Component.CREDENTIALS, prompt.manual ? DesktopLogEvent.Event.CREDENTIAL_MANUAL
                : DesktopLogEvent.Event.CREDENTIAL_SAVED, b -> {});
        }

        @Override public DesktopSessionLog diagnostics() { return log; }
        private final long started = android.os.SystemClock.elapsedRealtime();

        @Override public void onPreparationStep(long token, DesktopProgress.Step step) {
            if (this != current && accepts(token)) upgrade.advancePreparation(step);
        }

        @Override public void onEvent(long token, Event event, Failure failure) {
            if (!accepts(token)) return;
            Component component = this != current || route == Route.WEBRTC ? Component.WEBRTC : Component.VNC;
            if (event == Event.AUTHENTICATED || event == Event.FIRST_FRAME || event == Event.LIVE)
                log.record(Level.INFO, component, event == Event.FIRST_FRAME ? DesktopLogEvent.Event.FIRST_FRAME :
                    event == Event.LIVE ? DesktopLogEvent.Event.READY : DesktopLogEvent.Event.AUTHENTICATION,
                    b -> b.durationMs(android.os.SystemClock.elapsedRealtime() - started));
            if (event == Event.FAILED || event == Event.CLOSED)
                log.record(Level.WARN, component, DesktopLogEvent.Event.DISCONNECT, b -> {
                    if (failure != null) b.code(DesktopLogEvent.Code.valueOf(failure.name()));
                });
            if (this != current) { upgrade.event(event,failure); return; }
            switch (event) {
                case AUTHENTICATED:
                    if (scope != null && !verified) return;
                    authenticated = true;
                    break;
                case FIRST_FRAME:
                    if (!authenticated || firstFrame) return;
                    firstFrame = true;
                    if (replacing || recovering) {
                        removeShield();
                        transport.view().setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_AUTO);
                    }
                    discardCover();
                    overlay.hide(transport.hasDetailsAction());
                    break;
                case LIVE:
                    if (!firstFrame || live || restoring) return;
                    if (recovering) {
                        restoreInput(token);
                        return;
                    }
                    recovery.live(now());
                    live = true;
                    schedulePoll();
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
            if (event == Event.CONNECTING || event == Event.AUTH_REQUIRED || event == Event.DESKTOP_READY)
                log.record(Level.DEBUG, component, DesktopLogEvent.Event.STATUS, b -> b.stage(
                    event == Event.CONNECTING ? DesktopLogEvent.Stage.SSH_CONNECTING :
                    event == Event.AUTH_REQUIRED ? DesktopLogEvent.Stage.AUTHENTICATING : DesktopLogEvent.Stage.MEDIA_CONNECTING));
            stage = event;
        }

        @Override public void onLocalFailure(long token, LocalFailure failure) {
            if (!accepts(token)) return;
            log.record(Level.WARN, Component.SSH, DesktopLogEvent.Event.DISCONNECT, b -> {
                b.outcome(DesktopLogEvent.Outcome.FAILURE);
                if (failure == LocalFailure.HOST_KEY_REJECTED) b.code(DesktopLogEvent.Code.HOST_KEY_REJECTED);
                if (failure == LocalFailure.SSH_UNAVAILABLE) b.code(DesktopLogEvent.Code.SSH_UNAVAILABLE);
            });
            // SSH may observe EOF before the default-network callback, especially
            // while paused. The closed viewer cannot provide a handoff snapshot.
            // Keep the original VPN requirement and wait for foreground recovery.
            if (this == current && live && !recovering
                    && failure == LocalFailure.CLOSED && !rejected && problem == null
                    && network != null) {
                if (!network.equals(networks.getActiveNetwork()) || bearerChangedUntil > now()) {
                    recoverClosedTunnel();
                    return;
                }
                // Do not retry an unexplained EOF by itself. A network loss may
                // arrive just after EOF, before onResume registers the observer.
                closedNetworkDeadline = now() + DesktopReconnect.GRACE;
            }
            if (this != current) upgrade.failed(failure.name(),"新连接失败",DesktopLogEvent.Outcome.FAILURE);
            else fail(null, failure);
        }

        private void fail(Failure failure, LocalFailure localFailure) {
            cancelSelection();
            cancelUpgrade();
            overlay.tip.dismiss();
            stage = Event.FAILED;
            if (rejected) failure = Failure.PASSWORD_REJECTED;
            if (failure != null) error = failure.name();
            else if (problem != null) error = problem.name();
            else error = localFailure == null ? "FAILED" : localFailure.name();
            ui.removeCallbacks(grace);
            ui.removeCallbacks(handoffTimeout);
            // A failed SSH dial during recovery has not submitted a password.
            // Keep the original retry budget; never retry authentication denials.
            // WebRTC acquires a lease before checking the Relay master. RELAY
            // is emitted before launching target SSH, so no proof was sent.
            boolean beforeDial = localFailure == LocalFailure.RELAY && !authenticated;
            if (recovering && resumed && !delivered && !rejected && problem == null &&
                    (beforeDial || (active == null && localFailure == LocalFailure.SSH_UNAVAILABLE))) {
                removeSession();
                waitForNetwork();
                return;
            }
            boolean revoked = failure == Failure.SCREEN_PERMISSION_REVOKED ||
                failure == Failure.ACCESSIBILITY_PERMISSION_REVOKED;
            if ((!recovering || failure == Failure.ICE_DIRECT_FAILED) && !(live && revoked)
                    && problem == null && planner.canFallback(route, failure)) {
                beginFallback(this, failure);
                return;
            }
            if (recovering) {
                discardCover();
                removeShield();
                overlay.hide(false);
                transport.view().setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_AUTO);
            }
            recovering = false;
            savedView = null;
            stop();
            if (route == Route.VNC && !firstFrame && (replacing || !pageReady)) {
                if (rejected) showRetry("Mac 登录验证未通过，请核对账号和密码后重试。");
                else if (problem != null) showRetry(problem.message);
                else if (localFailure != null) showRetry(localFailure.advice);
                else showRetry("兼容连接未完成，请检查 Mac 屏幕共享和登录信息。");
            } else if (route == Route.WEBRTC) {
                overlay.hide(false);
                if (failure != null) progress.failure(RemoteDesktopActivity.this, failure);
                else progress.failure(RemoteDesktopActivity.this, error,
                    localFailure == null ? "连接已结束，请重新连接。" : localFailure.advice);
                if (failure == null && localFailure == null && problem == null && authenticated
                        && !firstFrame && !planner.spent() && progress.current == DesktopProgress.Step.MEDIA
                        && !getIntent().getBooleanExtra("updateCredential", false)) {
                    progress.offerCompatible(() -> {
                        if (current != this || !resumed || isFinishing() || isDestroyed()
                                || recovering || fallbackPending || planner.spent()) return;
                        planner = new DesktopRoutePlanner(true);
                        error = "MEDIA";
                        log.record(Level.INFO, Component.ROUTER, DesktopLogEvent.Event.FALLBACK, b -> {});
                        restart(Route.VNC, control);
                    });
                }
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
            if (!replacing && !recovering) overlay.hide(true);
        }

        @Override public void requestCredential(long token, String attempt, MacAuth auth, CredentialReady callback) {
            if (!accepts(token)) return;
            if (this != current) {
                if (!upgrade.valid()) return;
                if (delivered || auth != null || active == null || !active.isCurrent()) {
                    upgrade.abort();
                    return;
                }
                delivered = true;
                callback.ready(active, null, null);
                return;
            }
            if (scope != null) return;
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
                    if (lease != null) credentialSource();
                    active = lease;
                    saveRequested = save;
                    callback.ready(lease, prompt.username(), failure);
                });
        }

        @Override public boolean credentialResult(long token, DesktopCredentialLease lease, boolean accepted) {
            if (!accepts(token) || lease == null || lease != active || !lease.isCurrent()) return false;
            if (this != current && !upgrade.valid()) return false;
            boolean consumed = accepted ? credentials.authenticationSucceeded(scope, lease, saveRequested)
                : credentials.authenticationRejected(scope, lease);
            active = null;
            verified = accepted && consumed;
            rejected = !accepted && consumed;
            if (!consumed) problem = DesktopCredentialController.Failure.CANCELLED;
            return consumed;
        }

        private DesktopClipboard clipboard;
        private View conflict;
        private boolean disclosed, unsupported;
        private final Runnable clipboardTick = this::syncClipboard;

        private boolean eligible() {
            return continuousControl() && inputEnabled && resumed && hasWindowFocus();
        }

        private boolean continuousControl() {
            return current == this && accepts(generation) && control && route == Route.WEBRTC &&
                authenticated && firstFrame && live &&
                !disconnected && !restoring && now() < recovery.deadline && transport instanceof WebRtcTransport;
        }

        private boolean syncEnabled() {
            return getSharedPreferences("desktop_clipboard", MODE_PRIVATE).getBoolean(machine.getId(), true);
        }

        private void suspendClipboard() {
            if (!continuousControl() || !syncEnabled()) { stopClipboard(); return; }
            ui.removeCallbacks(clipboardTick);
            if (clipboard != null) clipboard.suspend();
            dismissConflict();
        }

        private void stopClipboard() {
            ui.removeCallbacks(clipboardTick);
            if (clipboard != null) clipboard.stop();
            dismissConflict();
        }

        private void dismissConflict() {
            if (conflict != null) content.removeView(conflict);
            conflict = null;
        }

        private void syncClipboard() {
            ui.removeCallbacks(clipboardTick);
            if (!eligible()) { suspendClipboard(); return; }
            if (!syncEnabled()) { stopClipboard(); return; }
            if (unsupported) return;
            if (clipboard != null && clipboard.baselineTimedOut(now())) {
                unsupported = true;
                stopClipboard();
                android.widget.Toast.makeText(RemoteDesktopActivity.this,
                    "当前连接暂不支持自动同步", android.widget.Toast.LENGTH_LONG).show();
                return;
            }
            if (!disclosed) {
                disclosed = true;
                android.widget.Toast.makeText(RemoteDesktopActivity.this,
                    "已开启双向文本同步，可能包含未标记的秘密。可在悬浮菜单关闭。",
                    android.widget.Toast.LENGTH_LONG).show();
            }
            if (clipboard == null) clipboard = new DesktopClipboard(
                DesktopClipboard.system(RemoteDesktopActivity.this), transport::clipboard, this::showConflict,
                ((WebRtcTransport) transport)::clipboardSynced);
            try { clipboard.poll(now()); }
            catch (RuntimeException unavailable) { stopClipboard(); return; }
            if (!clipboard.hasConflict()) dismissConflict();
            ui.postDelayed(clipboardTick, 650);
        }

        private void showConflict() {
            conflict = new ClipboardConflictView(RemoteDesktopActivity.this, clipboard.canUsePhone(), (view, choice) -> {
                if (conflict != view || !eligible() || !syncEnabled()) return;
                dismissConflict();
                try { clipboard.resolve(choice, now()); }
                catch (RuntimeException unavailable) { stopClipboard(); }
            });
            content.addView(conflict, new FrameLayout.LayoutParams(-1, -1));
        }

        @Override public void onClipboard(long token, String value) {
            if (token != generation || !eligible()) return;
            if (value == null) {
                boolean enabled = syncEnabled();
                new RelaySheet(RemoteDesktopActivity.this)
                    .setTitle(unsupported ? "当前连接暂不支持自动同步" :
                        enabled ? "剪贴板同步已开启" : "剪贴板同步已关闭")
                    .setMessage("返回同一控制会话后同步新复制的纯文本。两端都复制时由你选择。可能包含未标记的秘密，不会自动粘贴。")
                    .setPositiveButton(enabled ? "关闭同步" : "开启同步", (dialog, which) -> {
                        if (current != this || stopped) return;
                        unsupported = false;
                        getSharedPreferences("desktop_clipboard", MODE_PRIVATE).edit()
                            .putBoolean(machine.getId(), !enabled).apply();
                        syncClipboard();
                    }).setNegativeButton("返回", null).show();
            } else if (clipboard != null && syncEnabled()) {
                try {
                    clipboard.receive(value, now());
                    if (!clipboard.hasConflict()) dismissConflict();
                }
                catch (RuntimeException unavailable) { stopClipboard(); }
            }
        }

        void updateInput() {
            boolean enabled = resumed && live && !disconnected && !stopped && now() < recovery.deadline;
            if (!enabled) suspendClipboard();
            if (inputEnabled == enabled) return;
            inputEnabled = enabled;
            transport.setInputEnabled(enabled);
            if (enabled) syncClipboard();
            if (!enabled) transport.clearInputState();
        }

        void retire() {
            if (this == current) ui.removeCallbacks(grace);
            stopped = true;
            updateInput();
            if (login != null) {
                RemoteDesktopTransport old = login;
                login = null;
                dispose(old);
            }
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

    @Override public void onWindowFocusChanged(boolean focused) {
        super.onWindowFocusChanged(focused);
        if (current != null) {
            if (focused) current.syncClipboard();
            else current.suspendClipboard();
        }
    }

    @Override protected void onPause() {
        resumed = false;
        keyboardOpen=false;
        if(insights!=null)insights.flush();
        if (observing) networks.unregisterNetworkCallback(observer);
        observing = false;
        content.setVisibility(View.INVISIBLE);
        ui.removeCallbacks(remind);
        if (recovering && (current == null || !current.credentials.awaitingDeviceCredential())) {
            ui.removeCallbacks(handoffTimeout);
            recovery.generation++;
            if (current == null && !waiting && recovery.attempts > 0) recovery.attempts--;
            waiting = false;
            removeSession();
            discardCover();
        } else if (current != null && current.disconnected) {
            ui.removeCallbacks(grace);
            ui.removeCallbacks(handoffTimeout);
            current.awaitingFrame = false;
            current.restoring = false;
        }
        cancelUpgrade();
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
        if (now() >= recovery.deadline) { finish(); return; }
        ui.removeCallbacks(expiry);
        ui.postDelayed(expiry, recovery.deadline - now());
        ui.postDelayed(remind, Math.max(0, recovery.deadline - now() - 60000));
        content.setVisibility(View.VISIBLE);
        networks.registerDefaultNetworkCallback(observer);
        observing = true;
        if (recovering && current == null) { waitForNetwork(); return; }
        if (current != null && current.disconnected && !current.stopped) { interrupted(); return; }
        changed(networks.getActiveNetwork());
        if (recovering && current == null) return;
        if (current == null) start();
        else {
            current.updateInput();
            schedulePoll();
        }
    }

    private void removeSession() {
        cancelUpgrade();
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
        recovery.cancel();
        ui.removeCallbacksAndMessages(null);
        resumed = false;
        cancelSelection();
        discardCover();
        removeSession();
        overlay.close();
        if (log != null) log.close();
    }

    @Override public void finish() {
        release();
        super.finish();
    }

    @Override protected void onDestroy() {
        unregisterReceiver(screenOff);
        release();
        super.onDestroy();
    }
}
