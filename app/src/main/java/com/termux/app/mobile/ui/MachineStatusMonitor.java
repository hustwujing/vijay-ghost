package com.termux.app.mobile.ui;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.Network;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;
import android.text.style.RelativeSizeSpan;
import android.widget.TextView;

import com.termux.R;
import com.termux.app.mobile.runtime.BastionSessions;
import com.termux.app.mobile.runtime.BastionProbe;
import android.widget.Toast;
import com.termux.app.mobile.desktop.DesktopProbeClient;
import com.termux.app.mobile.desktop.DesktopRoutePlanner.ProbeResult;
import com.termux.app.mobile.shortcut.ConnectionShortcut;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/** Main-thread card state. Serialize SSH checks because they share the staged phone key. */
public final class MachineStatusMonitor {
    enum Status {
        CHECKING("检查中…", R.color.mr_blue),
        READY("在线", R.color.mr_green),
        LOCKED("在线 · 已锁屏", R.color.mr_green),
        LOGIN("在线 · 等待登录", R.color.mr_green),
        PERMISSION("在线 · 需录屏权限", R.color.mr_orange),
        CLIENT("在线 · 检查客户端", R.color.mr_orange),
        HOST("需核对主机身份", R.color.mr_orange),
        KEY("需核对登录密钥", R.color.mr_orange),
        REFUSED("SSH 服务拒绝连接", R.color.mr_danger),
        NETWORK("手机网络不可用", R.color.mr_secondary),
        TIMEOUT("无响应 · 可能休眠", R.color.mr_secondary),
        UNKNOWN("状态未知", R.color.mr_secondary);

        final String text;
        final int color;
        Status(String text, int color) { this.text = text; this.color = color; }

        static Status from(ProbeResult result, boolean refused) {
            switch (result) {
                case READY: return READY;
                case LOCKED: return LOCKED;
                case LOGIN_WINDOW: return LOGIN;
                case PERMISSION_UNAVAILABLE: return PERMISSION;
                case CLIENT_UNAVAILABLE: case RUNTIME_UNAVAILABLE: case UPDATE_REQUIRED: return CLIENT;
                case HOST_KEY_REJECTED: return HOST;
                case SSH_KEY_REJECTED: return KEY;
                case TIMEOUT: return TIMEOUT;
                case UNAVAILABLE: return refused ? REFUSED : UNKNOWN;
                default: return UNKNOWN;
            }
        }
    }

    interface Probe { Status check(ConnectionShortcut target); }
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final List<Row> rows = new ArrayList<>();
    private final List<Runnable> bastions = new ArrayList<>();
    private Probe probe;
    private java.util.function.Supplier<Network> network;
    private Network active;
    private boolean running;

    public void bind(ConnectionShortcut target, TextView label) {
        Row row = new Row(target, label);
        rows.add(row);
        label.setOnClickListener(v -> { if (running) row.check(); });
    }

    interface ManualProbe { BastionProbe.Result check(Context app,ConnectionShortcut target,String identity); }
    ManualProbe manualProbe=BastionProbe::check;
    private final ExecutorService manualWorker=Executors.newSingleThreadExecutor();
    private final java.util.Map<String,ManualCheck> checks=new java.util.HashMap<>();
    private static final class ManualCheck {
        boolean checking;
        BastionProbe.Result result;
        long checkedAt;
    }
    public void bindBastion(ConnectionShortcut target,String identity,TextView label) {
        if(target.getType()!=ConnectionShortcut.Type.BASTION)throw new IllegalArgumentException();
        label.setMinHeight(RelayUi.dp(label.getContext(),48));
        label.setGravity(android.view.Gravity.CENTER_VERTICAL);
        ManualCheck check=checks.computeIfAbsent(identity,k->new ManualCheck());
        Runnable update=()->{
            BastionSessions.State state=BastionSessions.state(identity);
            if(state==BastionSessions.State.CONNECTED||state==BastionSessions.State.CONNECTING)
                check.result=null;
            long age=SystemClock.elapsedRealtime()-check.checkedAt;
            if(age>=60000)check.result=null;
            String title;
            int color;
            if(state==BastionSessions.State.CONNECTED){title="已连接";color=R.color.mr_green;}
            else if(state==BastionSessions.State.CONNECTING){title="连接中…";color=R.color.mr_blue;}
            else if(check.checking){title="检测中…";color=R.color.mr_blue;}
            else if(check.result!=null){
                title=check.result.label;
                color=check.result==BastionProbe.Result.REACHABLE?R.color.mr_green:
                    check.result==BastionProbe.Result.UNREACHABLE?R.color.mr_danger:
                    check.result==BastionProbe.Result.MENU||check.result==BastionProbe.Result.DENIED||
                    check.result==BastionProbe.Result.INTERACTIVE?R.color.mr_orange:R.color.mr_secondary;
            }else if(state==BastionSessions.State.FAILED){title="连接失败";color=R.color.mr_danger;}
            else {title="状态未知";color=R.color.mr_secondary;}
            long last=BastionSessions.lastConnected(label.getContext(),identity);
            String detail="  ·  公司堡垒机";
            if(check.result!=null&&!check.checking)detail+="  ·  "+age(age);
            if(last>0)detail+="\n最近连接成功  "+new java.text.SimpleDateFormat(
                    "yyyy-MM-dd HH:mm",java.util.Locale.ROOT).format(new java.util.Date(last));
            String primary="●  "+title;
            SpannableString text=new SpannableString(primary+detail);
            text.setSpan(new ForegroundColorSpan(RelayUi.color(label.getContext(),R.color.mr_secondary)),
                primary.length(),text.length(),Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            text.setSpan(new RelativeSizeSpan(.92f),primary.length(),text.length(),Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            if(!text.toString().contentEquals(label.getText())){
                label.setTextColor(RelayUi.color(label.getContext(),color));
                label.setText(text);
                label.setContentDescription(text+"，点按检测连接");
            }
        };
        label.setOnClickListener(v->{
            Context app=label.getContext().getApplicationContext();
            BastionSessions.State state=BastionSessions.state(identity);
            if(check.checking)return;
            if(!running||state==BastionSessions.State.CONNECTING||state==BastionSessions.State.CONNECTED){
                update.run();
                Toast.makeText(app,state==BastionSessions.State.CONNECTED?"终端会话仍在运行":
                    state==BastionSessions.State.CONNECTING?"正在连接终端":"请先完成账号设置或等待连接结束",Toast.LENGTH_SHORT).show();
                return;
            }
            check.checking=true;check.result=null;update.run();
            Network requested=network.get();
            manualWorker.execute(()->{
                BastionProbe.Result result=requested==null?BastionProbe.Result.OFFLINE:manualProbe.check(app,target,identity);
                ui.post(()->{
                    check.checking=false;
                    if(!running||!Objects.equals(requested,network.get())||!BastionSessions.state(identity).equals(state))return;
                    check.checkedAt=SystemClock.elapsedRealtime();
                    check.result=result;
                    for(Runnable refresh:bastions)refresh.run();
                    if(bastions.contains(update))Toast.makeText(app,result.message,Toast.LENGTH_SHORT).show();
                });
            });
        });
        bastions.add(update);
        update.run();
    }

    public void start(Context host) {
        Context app = host.getApplicationContext();
        ConnectivityManager cm = app.getSystemService(ConnectivityManager.class);
        start(cm::getActiveNetwork, target -> {
            try (DesktopProbeClient client = new DesktopProbeClient(app, target)) {
                ProbeResult result = client.probe(false);
                return Status.from(result, client.serviceRefused());
            }
        });
    }

    void start(java.util.function.Supplier<Network> network, Probe probe) {
        if (running || (rows.isEmpty() && bastions.isEmpty())) return;
        this.network = network;
        this.probe = probe;
        active = network.get();
        running = true;
        for (Runnable update : bastions) update.run();
        for (Row row : rows) row.check();
        ui.postDelayed(tick, 2000);
    }

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            if (!running) return;
            for (Runnable update : bastions) update.run();
            Network next = network.get();
            boolean changed = !Objects.equals(next, active);
            active = next;
            if(changed)for(ManualCheck check:checks.values())check.result=null;
            long now = SystemClock.elapsedRealtime();
            for (Row row : rows) {
                if (changed) row.cancel();
                if (changed || now >= row.nextCheck) row.check();
                else if (row.task == null && row.checked >= 0) row.render();
            }
            ui.postDelayed(this, 2000);
        }
    };

    public void stop() {
        running = false;
        ui.removeCallbacks(tick);
        for (Row row : rows) row.cancel();
    }
    public void clear() { stop(); rows.clear(); bastions.clear(); }
    public void close() { clear(); manualWorker.shutdownNow();worker.shutdownNow(); }

    static String age(long elapsed) {
        long seconds = Math.max(0,elapsed / 1000);
        if (seconds < 5) return "刚刚";
        return seconds < 60 ? seconds+" 秒前" : seconds/60+" 分钟前";
    }

    private final class Row {
        final ConnectionShortcut target;
        final TextView label;
        Future<?> task;
        int revision;
        long checked = -1, nextCheck;
        Status status;

        Row(ConnectionShortcut target, TextView label) {
            this.target = target;
            this.label = label;
        }

        void cancel() {
            revision++;
            if (task != null) task.cancel(true);
            task = null;
        }

        void check() {
            if (task != null) return;
            nextCheck = SystemClock.elapsedRealtime() + 60000;
            checked = -1;
            Network requested = network.get();
            status = requested == null ? Status.NETWORK : Status.CHECKING;
            render();
            if (requested == null) return;
            int token = ++revision;
            Probe current = probe;
            task = worker.submit(() -> {
                Status result;
                try { result = current.check(target); }
                catch (RuntimeException unavailable) { result = Status.UNKNOWN; }
                Status answer = result;
                ui.post(() -> {
                    if (!running || revision != token) return;
                    task = null;
                    if (!requested.equals(network.get())) { check(); return; }
                    status = answer;
                    checked = SystemClock.elapsedRealtime();
                    render();
                });
            });
        }

        void render() {
            String title = "●  " + status.text;
            String time = checked < 0 ? "" : "  ·  " + age(SystemClock.elapsedRealtime()-checked);
            SpannableString text = new SpannableString(title + time);
            label.setTextColor(RelayUi.color(label.getContext(),status.color));
            if (!time.isEmpty()) {
                text.setSpan(new ForegroundColorSpan(RelayUi.color(label.getContext(),R.color.mr_secondary)),
                    title.length(), text.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                text.setSpan(new RelativeSizeSpan(.92f),title.length(),text.length(),Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            }
            label.setText(text);
            label.setContentDescription(status.text + time + "，点按刷新");
        }
    }
}
