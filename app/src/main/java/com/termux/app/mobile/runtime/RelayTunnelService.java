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
    private static volatile RelayProgress published;
    private volatile RelayProgress attempt;
    private RelayHealthProbe.Snapshot measured;
    private int attempts;
    private long lastSuccess;
    private boolean repairing;
    private long verificationStarted,probeStarted;
    public static RelayProgress progress(){return published;}
    public static boolean reconnecting(){
        RelayProgress p=published;
        return retryPending() || (p!=null && p.running());
    }

    private synchronized void advance(RelayProgress.Step step) {
        if(destroyed || controls.isPaused() || attempt==null)return;
        RelayProgress updated=attempt.advance(step,SystemClock.elapsedRealtime());
        if(updated==attempt)return;
        attempt=updated;
        publishStep();
    }

    private synchronized void publishStep() {
        if(destroyed || controls.isPaused())return;
        published=attempt;
        notifyStatus("正在重连 · "+attempt.step.title);
    }

    private void notifyStatus(String text) {
        try {
            if(!destroyed)((NotificationManager)getSystemService(NOTIFICATION_SERVICE)).notify(NOTIFICATION,notification(text));
        } catch(RuntimeException ignored) { /* Notification delivery cannot change tunnel health. */ }
    }
    public static boolean retryPending() {
        return retryRequested != retryFinished && SystemClock.elapsedRealtime()-retryStarted < 90000;
    }
    public static long retryRevision() { return retryFinished; }

    private ChannelControls controls;
    private final ScheduledExecutorService worker = Executors.newSingleThreadScheduledExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());
    private RelayMaintenance maintenance;
    private ScheduledFuture<?> next,followUp;
    private volatile boolean destroyed;
    private String account = "";

    public static RelayMaintenance.State currentState() { return current; }
    public static boolean isConnectedFor(String account) { return current==RelayMaintenance.State.CONNECTED && account!=null && account.equals(connectedAccount); }
    public static String failureReason() { return failureReason; }
    public static int retrySeconds() { return (int)Math.max(0,(nextCheckAt-SystemClock.elapsedRealtime()+999)/1000); }
    public static boolean isPaused(Context context) { return new ChannelControls(context).isPaused(); }
    public static synchronized void retryNow(Context context) {
        if(isPaused(context) || reconnecting())return;
        nextCheckAt=0;
        retryStarted=SystemClock.elapsedRealtime();
        Intent i=new Intent(context,RelayTunnelService.class).setAction("retry")
            .putExtra("retryTicket",++retryRequested);
        if(Build.VERSION.SDK_INT>=26)context.startForegroundService(i);else context.startService(i);
    }
    public static void setPaused(Context context,boolean paused) {
        new ChannelControls(context).setPaused(paused);
        if(paused){retryFinished=retryRequested;published=null;}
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

    private android.net.ConnectivityManager networkManager;
    private android.net.Network lastNetwork;
    private final Runnable networkSettled=()->{
        if(destroyed||controls.isPaused()||retryPending())return;
        worker.execute(()->{
            if(destroyed||controls.isPaused()||retryPending()||controls.isAuthBlocked())return;
            if(next!=null)next.cancel(false);
            if(followUp!=null)followUp.cancel(false);
            schedule(0);
        });
    };
    private final android.net.ConnectivityManager.NetworkCallback networkObserver=
        new android.net.ConnectivityManager.NetworkCallback(){
            @Override public void onAvailable(android.net.Network network){
                main.post(()->{
                    if(destroyed||network.equals(lastNetwork))return;
                    lastNetwork=network;
                    main.removeCallbacks(networkSettled);
                    main.postDelayed(networkSettled,1200);
                });
            }
            @Override public void onLost(android.net.Network network){
                main.post(()->{if(network.equals(lastNetwork)){lastNetwork=null;main.removeCallbacks(networkSettled);}});
            }
        };

    @Override public void onCreate() {
        super.onCreate();
        controls=new ChannelControls(this);
        networkManager=getSystemService(android.net.ConnectivityManager.class);
        if(networkManager!=null)try{
            lastNetwork=networkManager.getActiveNetwork();
            networkManager.registerDefaultNetworkCallback(networkObserver);
        }catch(RuntimeException unavailable){networkManager=null;}
        connectedAccount="";
        NotificationManager manager = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (Build.VERSION.SDK_INT >= 26)
            manager.createNotificationChannel(new NotificationChannel(CHANNEL, "手机回连通道", NotificationManager.IMPORTANCE_LOW));
        current = RelayMaintenance.State.CONNECTING;
        startForeground(NOTIFICATION, notification("正在连接 Relay"));
        maintenance = new RelayMaintenance(new RelayMaintenance.Backend() {
            public boolean healthy() {
                if (destroyed || controls.isPaused() || PendingRelayPassword.has(account)) return false;
                probeStarted=SystemClock.elapsedRealtime();
                RelayHealthProbe.Snapshot snapshot=new RelayHealthProbe().check();
                measured=snapshot;
                if(snapshot.state!=RelayHealthProbe.State.HEALTHY)failureReason=snapshot.reason;
                if(repairing && attempt.running() && snapshot.port>0)advance(RelayProgress.Step.VERIFY);
                return snapshot.state == RelayHealthProbe.State.HEALTHY;
            }
            public RelayMaintenance.Auth connect() {
                if(destroyed || controls.isPaused())return RelayMaintenance.Auth.RETRY;
                if(published!=attempt)publishStep();
                long started=attempt.started;
                RelayAuthenticator authenticator = new RelayAuthenticator(RelayTunnelService.this,AuthTrace.production(code->{
                    synchronized(RelayTunnelService.this){
                        if(attempt==null || attempt.started!=started || !attempt.running())return;
                        if("password_prompt".equals(code))advance(RelayProgress.Step.PASSWORD);
                        if("otp_prompt".equals(code))advance(RelayProgress.Step.OTP);
                    }
                }));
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
                if(destroyed || controls.isPaused())return;
                RuntimeProvisioner runtime = new RuntimeProvisioner(RelayTunnelService.this);
                advance(RelayProgress.Step.FORWARD);
                repairing=true;
                runtime.stop();
                if(destroyed || controls.isPaused())return;
                if(runtime.start())advance(RelayProgress.Step.VERIFY);
                verificationStarted=SystemClock.elapsedRealtime();
            }
            public boolean awaitVerification(int round) {
                if(measured==null || measured.state!=RelayHealthProbe.State.PARTIAL ||
                    "port_unavailable".equals(measured.reason) || "listener_start_failed".equals(measured.reason) ||
                    SystemClock.elapsedRealtime()-verificationStarted>=6000 || destroyed || controls.isPaused())return false;
                try { Thread.sleep(round==1?400:1200); }
                catch(InterruptedException stopped){Thread.currentThread().interrupt();return false;}
                return !destroyed && !controls.isPaused();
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
            if (retry) {
                long requested=intent.getLongExtra("retryTicket",0);
                if(requested<=retryFinished || requested!=retryRequested)return;
                scheduledRetry=requested;
            }
            if (refresh) maintenance.credentialsChanged();
            if (next == null || next.isDone() || refresh || retry || PendingRelayPassword.has(new OnboardingStateRepository(this).load().getAccount())) {
                if (next != null) next.cancel(false);
                if (followUp != null) followUp.cancel(false);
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

    // Keep the original retry deadline. A late forward can recover during backoff
    // without running another login, prompting for OTP or cycling the SSH listener.
    private void watchForward(RelayProgress expected,int seconds) {
        if(destroyed || controls.isPaused() || expected==null || expected.state!=RelayMaintenance.State.RETRYING ||
            expected.health==null || expected.health.state!=RelayHealthProbe.State.PARTIAL ||
            "port_unavailable".equals(expected.reason) || "listener_start_failed".equals(expected.reason) ||
            retrySeconds()<=seconds)return;
        followUp=worker.schedule(()->{
            synchronized(RelayConnectionLock.INSTANCE){
                if(destroyed || controls.isPaused() || published!=expected || retryPending() ||
                    !account.equals(new OnboardingStateRepository(this).load().getAccount()))return;
                String previousReason=failureReason;
                if(maintenance.verifyOnly()){
                    next.cancel(false);
                    attempt=expected.resumeVerification(probeStarted);
                    complete(RelayMaintenance.State.CONNECTED,15);
                    schedule(15);
                }else {
                    failureReason=previousReason;
                    watchForward(expected,15);
                }
            }
        },seconds,TimeUnit.SECONDS);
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
            boolean changed=!account.equals(state.getAccount());
            if(changed){attempts=0;lastSuccess=0;}
            boolean quiet=ticket==0 && !changed && !PendingRelayPassword.has(account) &&
                (current==RelayMaintenance.State.CONNECTED || current==RelayMaintenance.State.CREDENTIAL_REQUIRED);
            measured=null;
            repairing=false;
            attempt=RelayProgress.begin(++attempts,SystemClock.elapsedRealtime(),lastSuccess);
            if(!quiet)publishStep();
            android.net.ConnectivityManager cm=(android.net.ConnectivityManager)getSystemService(CONNECTIVITY_SERVICE);
            boolean offline=cm!=null && cm.getActiveNetwork()==null;
            attempt=attempt.advance(RelayProgress.Step.RELAY,SystemClock.elapsedRealtime());
            if(!quiet)publishStep();
            if(changed) {
                new RuntimeProvisioner(this).provision();
                new RuntimeProvisioner(this).configureRelay(state.getAccount());
                account = state.getAccount(); maintenance.credentialsChanged();
            }
            if (PendingRelayPassword.has(account)) maintenance.credentialsChanged();
            delay = maintenance.tick(ticket > 0);
            RelayMaintenance.State result=maintenance.state();
            if(result==RelayMaintenance.State.CREDENTIAL_REQUIRED && controls.isAuthBlocked())
                failureReason=controls.blockReason();
            if(result==RelayMaintenance.State.RETRYING && offline && "relay_unavailable".equals(failureReason))
                failureReason="network_offline";
            if(quiet && result==RelayMaintenance.State.CREDENTIAL_REQUIRED && published!=null && published.state==result){
                attempts--;
                attempt=published;
            }
            if(result==RelayMaintenance.State.CONNECTED && !repairing){
                if(quiet && published!=null && published.state==result)attempt=published;
                else attempt=attempt.advance(RelayProgress.Step.VERIFY,probeStarted);
            }
            complete(result,delay);
        }
        } catch (RuntimeException unavailable) {
            failureReason="runtime_error";
            complete(RelayMaintenance.State.RETRYING,delay);
        } finally {
            schedule(delay);
            if(repairing && !destroyed)watchForward(published,4);
            if(ticket>0 && !destroyed && ticket==retryRequested)retryFinished=ticket;
        }
    }

    private synchronized void complete(RelayMaintenance.State result,int delay) {
        if(destroyed || controls.isPaused() || attempt==null)return;
        long now=SystemClock.elapsedRealtime();
        attempt=attempt.finish(result,measured,failureReason,now);
        if(result==RelayMaintenance.State.CONNECTED){
            if(current!=result)recoveryRevision++;
            attempts=0;
            lastSuccess=attempt.lastSuccess;
            failureReason="verified";
        }
        connectedAccount=result==RelayMaintenance.State.CONNECTED?account:"";
        current=result;
        nextCheckAt=now+delay*1000L;
        published=attempt;
        String message=result==RelayMaintenance.State.CONNECTED?"通道已连通 · 回连端口 "+measured.port:
            com.termux.app.mobile.diagnostics.ConnectionDiagnosis.message(failureReason)+
            (result==RelayMaintenance.State.RETRYING?" "+delay+" 秒后自动重试。":"");
        notifyStatus(message);
    }

    private Notification notification(String message) {
        // Resume the current screen just like the launcher, including a live desktop.
        Intent launch = Intent.makeMainActivity(new android.content.ComponentName(this, MobileRelayActivity.class))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
        PendingIntent open = PendingIntent.getActivity(this, 0, launch,
            PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder builder = Build.VERSION.SDK_INT >= 26 ? new Notification.Builder(this, CHANNEL) : new Notification.Builder(this);
        return builder.setSmallIcon(R.drawable.ic_service_notification).setContentTitle("vijay ghost · 手机回连")
            .setContentText(message).setStyle(new Notification.BigTextStyle().bigText(message))
            .setContentIntent(open).setOngoing(true).setOnlyAlertOnce(true).build();
    }

    @Override public IBinder onBind(Intent intent) { return null; }
    @Override public synchronized void onDestroy() {
        published=null;retryFinished=retryRequested;
        destroyed = true; current = controls.isPaused()?RelayMaintenance.State.PAUSED:null;connectedAccount="";nextCheckAt=0;
        main.removeCallbacks(networkSettled);
        if(networkManager!=null)networkManager.unregisterNetworkCallback(networkObserver);
        worker.shutdownNow(); stopForeground(true);
        super.onDestroy();
    }
}
