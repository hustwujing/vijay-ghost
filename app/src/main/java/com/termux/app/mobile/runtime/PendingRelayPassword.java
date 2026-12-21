package com.termux.app.mobile.runtime;

import java.util.Arrays;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/** One short-lived handoff from onboarding/import. Never persist an unverified password. */
public final class PendingRelayPassword {
    private static final ScheduledExecutorService TIMER = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "relay-password-expiry");
        t.setDaemon(true);
        return t;
    });
    private static ScheduledFuture<?> expiry;
    private static String owner;
    private static char[] candidate;
    private static long generation;

    private PendingRelayPassword() {}

    public static synchronized void stage(String account, char[] value) {
        clear();
        if (value == null || value.length == 0) return;
        owner = account;
        candidate = value.clone();
        long token = generation;
        expiry = TIMER.schedule(() -> {
            synchronized (PendingRelayPassword.class) {
                if (generation == token) clear();
            }
        }, 5, TimeUnit.MINUTES);
    }

    static synchronized boolean has(String account) {
        return candidate != null && owner.equals(account);
    }

    static synchronized char[] take(String account) {
        if (!has(account)) return null;
        char[] result = candidate;
        candidate = null;
        clear();
        return result;
    }

    static synchronized long begin() {
        clear();
        return generation;
    }

    static synchronized long revision() { return generation; }

    static synchronized boolean commit(long token, Runnable write) {
        if (generation != token) return false;
        write.run();
        return true;
    }

    public static synchronized void clear() {
        generation++;
        if (expiry != null) expiry.cancel(false);
        expiry = null;
        if (candidate != null) Arrays.fill(candidate, '\0');
        candidate = null;
        owner = null;
    }
}
