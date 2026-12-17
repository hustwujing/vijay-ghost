package com.termux.app.mobile.ui;

import android.os.Handler;
import android.os.Looper;
import com.termux.app.mobile.runtime.RelayHealthProbe;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import com.termux.app.mobile.runtime.RelayTunnelService;
import java.util.function.Consumer;

/** A foreground-only observer. No Activity is retained after stop(). */
final class TunnelMonitor {
    private final Handler main = new Handler(Looper.getMainLooper());
    private ScheduledExecutorService executor;
    private Consumer<RelayHealthProbe.Snapshot> observer;
    private int generation;


    void start(Consumer<RelayHealthProbe.Snapshot> observer) {
        stop(); this.observer=observer; int version=++generation;
        observer.accept(new RelayHealthProbe.Snapshot(RelayHealthProbe.State.CHECKING,0));
        executor=Executors.newSingleThreadScheduledExecutor();
        executor.scheduleWithFixedDelay(()->check(version),0,15,TimeUnit.SECONDS);
    }
    private void check(int version) {
        if(RelayTunnelService.retryPending())return;
        long revision=RelayTunnelService.retryRevision();
        RelayHealthProbe.Snapshot snapshot=new RelayHealthProbe().check();
        main.post(()->{
            if(generation==version && observer!=null && !RelayTunnelService.retryPending()
                && revision==RelayTunnelService.retryRevision())observer.accept(snapshot);
        });
    }
    void refresh() {
        if(executor==null||observer==null)return;
        observer.accept(new RelayHealthProbe.Snapshot(RelayHealthProbe.State.CHECKING,0));
        int version=generation;executor.execute(()->check(version));
    }
    void stop() {
        generation++;observer=null;
        if(executor!=null){executor.shutdownNow();executor=null;}
    }
}
