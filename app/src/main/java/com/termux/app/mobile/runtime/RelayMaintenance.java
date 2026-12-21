package com.termux.app.mobile.runtime;

/** Single-worker maintenance policy. Green is derived only from a verified round trip. */
public final class RelayMaintenance {
    public enum Auth { CONNECTED, RETRY, CREDENTIAL_REQUIRED }
    public enum State { CONNECTING, CONNECTED, RETRYING, CREDENTIAL_REQUIRED, PAUSED }
    public interface Backend {
        boolean healthy();
        Auth connect();
        void repair();
        void invalidate();
        default boolean awaitVerification(int round) { return false; }
        default boolean canReuse() { return false; }
    }
    private final Backend backend;
    private State state = State.CONNECTING;
    private int failures;
    private int failedRepairs;
    private boolean blocked;
    public RelayMaintenance(Backend backend) { this.backend = backend; }
    public State state() { return state; }
    public void credentialsChanged() { blocked = false; failures = 0; }
    /** During backoff only observe the existing path. Never reconnect or consume a retry. */
    boolean verifyOnly() {
        if(!backend.healthy())return false;
        state=State.CONNECTED;
        failures=0;
        failedRepairs=0;
        return true;
    }
    public int tick() {
        return tick(false);
    }
    public int tick(boolean manual) {
        // A deliberate retry starts a new countdown without clearing authentication blocks.
        if (manual) failures = 0;
        try {
            if (verifyOnly()) return 15;
            if (blocked && !backend.canReuse()) { state = State.CREDENTIAL_REQUIRED; return 15; }
            state = State.CONNECTING;
            Auth auth = backend.connect();
            if (auth == Auth.CREDENTIAL_REQUIRED) {
                blocked = true; state = State.CREDENTIAL_REQUIRED; return 15;
            }
            if (auth == Auth.CONNECTED) {
                backend.repair();
                // A newly allocated port may become reachable after the first probe.
                // Recheck identity only, never repeat login or recreate the forward here.
                for (int round=0; round<=2; round++) {
                    if (round>0 && !backend.awaitVerification(round)) break;
                    if (verifyOnly()) return 15;
                }
                if (++failedRepairs >= 2) {
                    // Reverse forwarding may fail while outbound terminals are still healthy.
                    // Existing masters use ServerAlive to expire a dead remote transport.
                    if(!backend.canReuse())backend.invalidate();
                    failedRepairs = 0;
                }
            }
        } catch (RuntimeException unavailable) { /* Surface a stable, non-secret status. */ }
        state = State.RETRYING;
        if (manual) return 15;
        return Math.min(300, 15 << Math.min(failures++, 5));
    }
}
