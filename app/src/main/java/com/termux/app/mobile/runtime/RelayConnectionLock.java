package com.termux.app.mobile.runtime;

/** Guards shared SSH configuration, control socket and one-use OTP staging. */
public final class RelayConnectionLock {
    public static final Object INSTANCE = new Object();
    private RelayConnectionLock() { }
}
