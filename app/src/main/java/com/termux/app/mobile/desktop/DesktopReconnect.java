package com.termux.app.mobile.desktop;

/** Main-thread retry budget. All times are elapsed realtime milliseconds. */
final class DesktopReconnect {
    static final long GRACE = 3000;
    final long deadline;
    long generation;
    int attempts;
    private boolean eligible;
    private long stable = -1;

    DesktopReconnect(long start) { deadline = start + 1200000; }

    void live(long now) {
        eligible = true;
        stable = now;
    }

    long next(long now) {
        if (!eligible) return -1;
        if (stable >= 0 && now - stable >= 30000) attempts = 0;
        stable = -1;
        long delay = 1000L << attempts;
        if (attempts >= 5 || now + delay >= deadline) return -1;
        attempts++;
        generation++;
        return delay;
    }

    void cancel() {
        eligible = false;
        generation++;
    }
}
