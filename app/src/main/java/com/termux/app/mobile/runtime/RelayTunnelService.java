package com.termux.app.mobile.runtime;

import android.app.*;
import android.content.*;
import android.os.*;
import com.termux.R;
import com.termux.app.mobile.*;
import com.termux.app.mobile.credential.AndroidKeystoreRelayCredentialStore;
import com.termux.app.mobile.totp.*;
import java.util.concurrent.*;

/** Owns phone reachability independently of Activity and outbound terminal sessions. */
public final class RelayTunnelService extends Service {
    private static final String CHANNEL = "relay_reachability";
    private static final int NOTIFICATION = 10041;
    private static final String REFRESH_CREDENTIAL = "refresh_credential";
    private static volatile RelayMaintenance.State current;
    private static volatile String connectedAccount="";
    private static volatile long nextCheckAt;
    private static volatile long recoveryRevision;
    public static long recoveryRevision() { return recoveryRevision; }
    private static volatile String failureReason="relay_unavailable";
    private static volatile long retryRequested, retryFinished;
    private static volatile long retryStarted;
    private long scheduledRetry;
    public static boolean retryPending() {
        return retryRequested != retryFinished && SystemClock.elapsedRealtime()-retryStarted < 90000;
    }
    public static long retryRevision() { return retryFinished; }

    private ChannelControls controls;
    private final ScheduledExecutorService worker = Executors.newSingleThreadScheduledExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());
    private RelayMaintenance maintenance;
    private ScheduledFuture<?> next;
    private volatile boolean destroyed;
    private String account = "";

    public static RelayMaintenance.State currentState() { return current; }
    public static boolean isConnectedFor(String account) { return current==RelayMaintenance.State.CONNECTED && account!=null && account.equals(connectedAccount); }
    public static String failureReason() { return failureReason; }
    public static int retrySeconds() { return (int)Math.max(0,(nextCheckAt-SystemClock.elapsedRealtime()+999)/1000); }
    public static boolean isPaused(Context context) { return new ChannelControls(context).isPaused(); }
    public static synchronized void retryNow(Context context) {
        if(isPaused(context) || retryPending())return;
        nextCheckAt=0;
        retryStarted=SystemClock.elapsedRealtime();
        Intent i=new Intent(context,RelayTunnelService.class).setAction("retry")
            .putExtra("retryTicket",++retryRequested);
        if(Build.VERSION.SDK_INT>=26)context.startForegroundService(i);else context.startService(i);
    }
    public static void setPaused(Context context,boolean paused) {
        new ChannelControls(context).setPaused(paused);
        if(paused)retryFinished=retryRequested;
        if(!paused){ensureStarted(context,false);return;}
        Intent i=new Intent(context,RelayTunnelService.class).setAction("pause");
        if(Build.VERSION.SDK_INT>=26)context.startForegroundService(i);else context.startService(i);
    }

    public static void ensureStarted(Context context, boolean credentialsChanged) {
        if(credentialsChanged)new ChannelControls(context).setAuthBlocked(false);
        if(isPaused(context))return;
        if (!new OnboardingStateRepository(context).isComplete() || !RuntimeReadiness.isReady()) return;
        Intent intent = new Intent(context, RelayTunnelService.class).putExtra(REFRESH_CREDENTIAL, credentialsChanged);
        if (Build.VERSION.SDK_INT >= 26) context.startForegroundService(intent);
        else context.startService(intent);
    }

    @Override public void onCreate() {
        super.onCreate();
        controls=new ChannelControls(this);
        connectedAccount="";
        NotificationManager manager = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (Build.VERSION.SDK_INT >= 26)
            manager.createNotificationChannel(new NotificationChannel(CHANNEL, "手机回连通道", NotificationManager.IMPORTANCE_LOW));
        current = RelayMaintenance.State.CONNECTING;
        startForeground(NOTIFICATION, notification("正在连接 Relay"));
        maintenance = new RelayMaintenance(new RelayMaintenance.Backend() {
            public boolean healthy() {
                if (PendingRelayPassword.has(account)) return false;
                RelayHealthProbe.Snapshot snapshot=new RelayHealthProbe().check();
                if(snapshot.state!=RelayHealthProbe.State.HEALTHY)failureReason=snapshot.reason;
                return snapshot.state == RelayHealthProbe.State.HEALTHY;
            }
            public RelayMaintenance.Auth connect() {
                if(controls.isPaused())return RelayMaintenance.Auth.RETRY;
                RelayAuthenticator authenticator = new RelayAuthenticator(RelayTunnelService.this);
                boolean pending = PendingRelayPassword.has(account);
                if (!pending && authenticator.isConnected()) return RelayMaintenance.Auth.CONNECTED;
                if(!pending && controls.isAuthBlocked()){failureReason=controls.blockReason();return RelayMaintenance.Auth.CREDENTIAL_REQUIRED;}
                RuntimeProvisioner runtime = new RuntimeProvisioner(RelayTunnelService.this);
                runtime.configureRelay(account);
                RelayConnectionController controller=new RelayConnectionController(new AndroidKeystoreRelayCredentialStore(RelayTunnelService.this),authenticator);
                RelayConnectionController.Outcome outcome = pending ? controller.connectPending(account) : controller.connectSaved(account);
                if (outcome == RelayConnectionController.Outcome.CONNECTED) {
                    if (pending) controls.setAuthBlocked(false);
                    return RelayMaintenance.Auth.CONNECTED;
                }
                if (pending) {
                    failureReason=controller.failureReason();
                    return RelayMaintenance.Auth.RETRY;
                }
                if(outcome==RelayConnectionController.Outcome.AUTH_REJECTED || outcome==RelayConnectionController.Outcome.NEEDS_VERIFICATION || outcome==RelayConnectionController.Outcome.NEEDS_CREDENTIAL){failureReason=controller.failureReason();controls.blockAuth(failureReason);}
                else failureReason=controller.failureReason();
                return outcome == RelayConnectionController.Outcome.AUTH_REJECTED || outcome == RelayConnectionController.Outcome.NEEDS_CREDENTIAL || outcome == RelayConnectionController.Outcome.NEEDS_VERIFICATION ?
                    RelayMaintenance.Auth.CREDENTIAL_REQUIRED : RelayMaintenance.Auth.RETRY;
            }
            public void repair() {
                if(controls.isPaused())return;
                RuntimeProvisioner runtime = new RuntimeProvisioner(RelayTunnelService.this);
                runtime.stop();
                runtime.start();
            }
            public void invalidate() { new RelayAuthenticator().disconnect(); }
            public boolean canReuse() { return new RelayAuthenticator().isConnected(); }
        });
    }

    @Override public int onStartCommand(Intent intent, int flags, int id) {
        boolean refresh = intent != null && intent.getBooleanExtra(REFRESH_CREDENTIAL, false);
        boolean retry = intent!=null && "retry".equals(intent.getAction());
        worker.execute(() -> {
            if(controls.isPaused()) {
                if(next!=null)next.cancel(false);
                synchronized(RelayConnectionLock.INSTANCE){new RuntimeProvisioner(this).stop();}
                current=RelayMaintenance.State.PAUSED;failureReason="paused";nextCheckAt=0;
                main.post(()->{if(controls.isPaused())stopSelf();});return;
            }
            if (retry) scheduledRetry=intent.getLongExtra("retryTicket",0);
            if (refresh) maintenance.credentialsChanged();
            if (next == null || next.isDone() || refresh || retry || PendingRelayPassword.has(new OnboardingStateRepository(this).load().getAccount())) {
                if (next != null) next.cancel(false);
                schedule(0);
            }
        });
        return START_STICKY;
    }

    private void schedule(int seconds) {
        if (!destroyed && !controls.isPaused()) {
            nextCheckAt=SystemClock.elapsedRealtime()+seconds*1000L;
            next = worker.schedule(this::check, seconds, TimeUnit.SECONDS);
        }
    }

    private void check() {
        long ticket=scheduledRetry;
        scheduledRetry=0;
        int delay = 15;
        try {
        synchronized (RelayConnectionLock.INSTANCE) {
            if (destroyed || controls.isPaused() || Thread.currentThread().isInterrupted()) return;
            OnboardingState state = new OnboardingStateRepository(this).load();
            if (!state.isComplete() || !RuntimeReadiness.isReady()) {
                main.post(this::stopSelf); return;
            }
            if (!account.equals(state.getAccount())) {
                new RuntimeProvisioner(this).provision();
                new RuntimeProvisioner(this).configureRelay(state.getAccount());
                account = state.getAccount(); maintenance.credentialsChanged();
            }
            if (PendingRelayPassword.has(account)) maintenance.credentialsChanged();
            delay = maintenance.tick(ticket > 0);
            if (current != RelayMaintenance.State.CONNECTED && maintenance.state()==RelayMaintenance.State.CONNECTED)
                recoveryRevision++;
            current = maintenance.state();
            connectedAccount=current==RelayMaintenance.State.CONNECTED?account:"";
            if(current==RelayMaintenance.State.CONNECTED)failureReason="verified";
        }
        String message;
        switch (current) {
            case CONNECTED: message = "通道已连通 · 已授权设备可访问本手机"; break;
            case CREDENTIAL_REQUIRED: message = "需要更新登录凭证 · 打开 App 设置"; break;
            default: message = "通道未连通 · " + delay + " 秒后自动重试，请确认公司 VPN 已开启";
        }
        if ("port_unavailable".equals(failureReason) && current==RelayMaintenance.State.RETRYING)
            message="固定回连端口 "+new OnboardingStateRepository(this).load().getRelayPort()+" 申请失败，可能已占用。请在连接与诊断中更换端口。";
        if (current==RelayMaintenance.State.RETRYING && failureReason.startsWith("credential_"))
            message=com.termux.app.mobile.diagnostics.ConnectionDiagnosis.message(failureReason);
        if (!destroyed) {
            ((NotificationManager)getSystemService(NOTIFICATION_SERVICE)).notify(NOTIFICATION, notification(message));
        }
        } catch (RuntimeException unavailable) {
            current = RelayMaintenance.State.RETRYING;
            failureReason="runtime_error";
        } finally {
            schedule(delay);
            if(ticket>0)retryFinished=ticket;
        }
    }

    private Notification notification(String message) {
        PendingIntent open = PendingIntent.getActivity(this, 0, new Intent(this, MobileRelayActivity.class),
            PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder builder = Build.VERSION.SDK_INT >= 26 ? new Notification.Builder(this, CHANNEL) : new Notification.Builder(this);
        return builder.setSmallIcon(R.drawable.ic_service_notification).setContentTitle("vijay ghost · 手机回连")
            .setContentText(message).setStyle(new Notification.BigTextStyle().bigText(message))
            .setContentIntent(open).setOngoing(true).setOnlyAlertOnce(true).build();
    }

    @Override public IBinder onBind(Intent intent) { return null; }
    @Override public void onDestroy() {
        destroyed = true; current = controls.isPaused()?RelayMaintenance.State.PAUSED:null;connectedAccount="";nextCheckAt=0;
        worker.shutdownNow(); stopForeground(true);
        super.onDestroy();
    }
}
