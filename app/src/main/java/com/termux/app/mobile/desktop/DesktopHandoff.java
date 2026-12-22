package com.termux.app.mobile.desktop;

import com.termux.app.mobile.desktop.credential.DesktopCredentialLease;

/** One attempt. The session owns the lease, including wiping it after authentication. */
final class DesktopHandoff {
    enum State { VNC_ACTIVE, WEBRTC_PREPARING, SWITCHING, WEBRTC_ACTIVE, ABORTED }
    // Keep VNC interactive through SSH, authentication and the first decoded frame.
    static final long PREPARE_MS = 30_000;
    static long stepBudget(DesktopProgress.Step step) {
        switch (step) {
            case AUTH: case WAKE: case CAPTURE: return 130_000;
            default: return PREPARE_MS;
        }
    }
    static final long INPUT_TRANSFER_MS = 2_000;
    private State state = State.VNC_ACTIVE;
    private long generation;
    private boolean cleared;

    State state() { return state; }

    boolean begin(long token, DesktopCredentialLease lease) {
        if (state != State.VNC_ACTIVE || lease == null || !lease.isCurrent()) return false;
        generation = token;
        state = State.WEBRTC_PREPARING;
        return true;
    }

    boolean onFirstFrame(long token) {
        if (token != generation || state != State.WEBRTC_PREPARING) return false;
        state = State.SWITCHING;
        return true;
    }

    boolean cleared(long token) {
        if (token != generation || state != State.SWITCHING || cleared) return false;
        cleared = true;
        return true;
    }

    boolean resumeAcknowledged(long token) {
        if (token != generation || state != State.SWITCHING || !cleared) return false;
        state = State.WEBRTC_ACTIVE;
        return true;
    }

    void onTimeout(long token) {
        if (token == generation) cancel();
    }

    void cancel() {
        if (state != State.WEBRTC_ACTIVE) state = State.ABORTED;
    }
}
