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
    private final ScheduledExecutorService worker = Executors.newSingleThreadScheduledExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());
    private RelayMaintenance maintenance;
    private ScheduledFuture<?> next;
    private volatile boolean destroyed;
    private String account = "";

    public static RelayMaintenance.State currentState() { return current; }

    public static void ensureStarted(Context context, boolean credentialsChanged) {
        if (!new OnboardingStateRepository(context).isComplete() || !RuntimeReadiness.isReady()) return;
        Intent intent = new Intent(context, RelayTunnelService.class).putExtra(REFRESH_CREDENTIAL, credentialsChanged);
        if (Build.VERSION.SDK_INT >= 26) context.startForegroundService(intent);
        else context.startService(intent);
    }

    @Override public void onCreate() {
        super.onCreate();
        NotificationManager manager = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (Build.VERSION.SDK_INT >= 26)
            manager.createNotificationChannel(new NotificationChannel(CHANNEL, "手机回连通道", NotificationManager.IMPORTANCE_LOW));
        current = RelayMaintenance.State.CONNECTING;
        startForeground(NOTIFICATION, notification("正在连接 Relay"));
        maintenance = new RelayMaintenance(new RelayMaintenance.Backend() {
            public boolean healthy() {
                return new RelayHealthProbe().check().state == RelayHealthProbe.State.HEALTHY;
            }
            public RelayMaintenance.Auth connect() {
                RelayAuthenticator authenticator = new RelayAuthenticator();
                if (authenticator.isConnected()) return RelayMaintenance.Auth.CONNECTED;
                RuntimeProvisioner runtime = new RuntimeProvisioner(RelayTunnelService.this);
                runtime.configureRelay(account);
                TotpConfiguration totp = new AndroidKeystoreTotpSecretStore(RelayTunnelService.this).get(account);
                if (totp == null) return RelayMaintenance.Auth.CREDENTIAL_REQUIRED;
                runtime.writeEphemeralTotpCodes(TotpCodeWindow.create(totp, System.currentTimeMillis()/1000));
                RelayConnectionController.Outcome outcome = new RelayConnectionController(
                    new AndroidKeystoreRelayCredentialStore(RelayTunnelService.this), authenticator).connectSaved(account);
                if (outcome == RelayConnectionController.Outcome.CONNECTED) return RelayMaintenance.Auth.CONNECTED;
                return outcome == RelayConnectionController.Outcome.NEEDS_CREDENTIAL || outcome == RelayConnectionController.Outcome.NEEDS_VERIFICATION ?
                    RelayMaintenance.Auth.CREDENTIAL_REQUIRED : RelayMaintenance.Auth.RETRY;
            }
            public void repair() {
                RuntimeProvisioner runtime = new RuntimeProvisioner(RelayTunnelService.this);
                runtime.stop();
                runtime.start();
            }
            public void invalidate() { new RelayAuthenticator().disconnect(); }
        });
    }

    @Override public int onStartCommand(Intent intent, int flags, int id) {
        boolean refresh = intent != null && intent.getBooleanExtra(REFRESH_CREDENTIAL, false);
        worker.execute(() -> {
            if (refresh) maintenance.credentialsChanged();
            if (next == null || next.isDone() || refresh) {
                if (next != null) next.cancel(false);
                schedule(0);
            }
        });
        return START_STICKY;
    }

    private void schedule(int seconds) {
        if (!destroyed) next = worker.schedule(this::check, seconds, TimeUnit.SECONDS);
    }

    private void check() {
        int delay = 15;
        try {
        synchronized (RelayConnectionLock.INSTANCE) {
            if (destroyed || Thread.currentThread().isInterrupted()) return;
            OnboardingState state = new OnboardingStateRepository(this).load();
            if (!state.isComplete() || !RuntimeReadiness.isReady()) {
                main.post(this::stopSelf); return;
            }
            if (!account.equals(state.getAccount())) {
                new RuntimeProvisioner(this).provision();
                new RuntimeProvisioner(this).configureRelay(state.getAccount());
                account = state.getAccount(); maintenance.credentialsChanged();
            }
            delay = maintenance.tick();
            current = maintenance.state();
        }
        String message;
        switch (current) {
            case CONNECTED: message = "通道已连通 · 已授权设备可访问本手机"; break;
            case CREDENTIAL_REQUIRED: message = "需要更新登录凭证 · 打开 App 设置"; break;
            default: message = "通道未连通 · " + delay + " 秒后自动重试，请确认公司 VPN 已开启";
        }
        if (!destroyed) {
            ((NotificationManager)getSystemService(NOTIFICATION_SERVICE)).notify(NOTIFICATION, notification(message));
        }
        } catch (RuntimeException unavailable) {
            current = RelayMaintenance.State.RETRYING;
        } finally {
            schedule(delay);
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
        destroyed = true; current = null;
        worker.shutdownNow(); stopForeground(true);
        super.onDestroy();
    }
}
