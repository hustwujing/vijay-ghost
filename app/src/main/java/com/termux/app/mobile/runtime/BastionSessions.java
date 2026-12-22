package com.termux.app.mobile.runtime;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.SystemClock;
import com.termux.app.mobile.shortcut.ConnectionShortcut;
import com.termux.shared.termux.TermuxConstants;
import com.termux.terminal.TerminalSession;
import java.io.File;
import java.lang.ref.WeakReference;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/** Session evidence only. Never open a network channel to render a bastion card. */
public final class BastionSessions {
    public enum State { UNKNOWN, CONNECTING, CONNECTED, FAILED }
    private static final ConcurrentHashMap<String,Attempt> current = new ConcurrentHashMap<>();
    private static final ScheduledExecutorService watcher = Executors.newSingleThreadScheduledExecutor();

    private BastionSessions() {}

    public static String identity(String account, ConnectionShortcut target) {
        return account + "|" + target.getId() + "|" + target.getType() + "|" +
                target.endpoint() + "|" + target.getUser();
    }

    private static String key(String identity) {
        return UUID.nameUUIDFromBytes(identity.getBytes(StandardCharsets.UTF_8)).toString();
    }

    private static SharedPreferences history(Context context) {
        return context.getSharedPreferences("bastion_last_connected", Context.MODE_PRIVATE);
    }

    public static long lastConnected(Context context,String identity) {
        return history(context).getLong(key(identity),0);
    }

    static final class Attempt {
        final long started = SystemClock.elapsedRealtime();
        volatile State state = State.CONNECTING;
        WeakReference<TerminalSession> terminal;
        boolean live(){
            TerminalSession session=terminal==null ? null : terminal.get();
            return session!=null && session.isRunning();
        }

        State read() {
            if (state == State.CONNECTED && !live()) return State.UNKNOWN;
            if (state == State.CONNECTING && SystemClock.elapsedRealtime()-started >= 15000) return State.UNKNOWN;
            return state;
        }

        State update(boolean confirmed,boolean running,int exit) {
            if (confirmed) state=State.CONNECTED;
            if (!running) {
                state = state!=State.CONNECTED && (exit==69 || exit==255) ? State.FAILED : State.UNKNOWN;
            }
            return state;
        }
    }

    public static State state(String identity) {
        Attempt attempt=current.get(identity);
        return attempt==null ? State.UNKNOWN : attempt.read();
    }

    public static void starting(String identity) {
        current.compute(identity,(id,old)->old!=null && old.live() ? old : new Attempt());
    }

    public static void failed(String identity) {
        Attempt a=current.get(identity);
        if(a!=null && a.terminal==null)a.state=State.FAILED;
    }

    public static void watch(Context context,String identity,String token,TerminalSession terminal) {
        if(identity==null || token==null)return;
        watchMarker(context,identity,new File(TermuxConstants.TERMUX_TMP_PREFIX_DIR,"mr-bastion-"+token),terminal);
    }

    static void watchMarker(Context context,String identity,File marker,TerminalSession terminal) {
        Attempt attempt=new Attempt();
        attempt.terminal=new WeakReference<>(terminal);
        current.put(identity,attempt);
        SharedPreferences prefs=history(context);
        String historyKey=key(identity);
        String[] parts=identity.split("[|]",-1);
        if(parts.length==5 && "BASTION".equals(parts[2])){
            android.os.Handler ui=new android.os.Handler(android.os.Looper.getMainLooper());
            ui.postDelayed(new Runnable(){
                public void run(){
                    if(current.get(identity)!=attempt || !terminal.isRunning() ||
                       attempt.state!=State.CONNECTING || SystemClock.elapsedRealtime()-attempt.started>15000)return;
                    if(BastionPrompt.visible(terminal.getEmulator(),parts[3])){
                        attempt.state=State.CONNECTED;
                        prefs.edit().putLong(historyKey,System.currentTimeMillis()).apply();
                        android.util.Log.i("VG-Bastion","target_prompt=confirmed");
                    }else ui.postDelayed(this,400);
                }
            },350);
        }
        watcher.execute(new Runnable(){
            @Override public void run(){
                boolean running=terminal.isRunning();
                boolean confirmed=marker.isFile();
                if(confirmed){
                    long time=marker.lastModified();
                    if(time>prefs.getLong(historyKey,0))prefs.edit().putLong(historyKey,time).apply();
                    marker.delete();
                }
                State result=attempt.update(confirmed,running,running?0:terminal.getExitStatus());
                if(!running){
                    if(result==State.UNKNOWN)current.remove(identity,attempt);
                }else if(!confirmed && result!=State.CONNECTED && current.get(identity)==attempt &&
                        SystemClock.elapsedRealtime()-attempt.started<120000){
                    watcher.schedule(this,1,TimeUnit.SECONDS);
                }
            }
        });
    }
}
