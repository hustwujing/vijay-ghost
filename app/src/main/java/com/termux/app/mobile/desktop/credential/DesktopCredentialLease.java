package com.termux.app.mobile.desktop.credential;

import java.util.Arrays;
import java.util.Objects;
import java.util.function.BooleanSupplier;

/** Owns the supplied password until close. Never place it in saved state. */
public final class DesktopCredentialLease implements AutoCloseable {
    private char[] password;
    private BooleanSupplier valid;

    DesktopCredentialLease(char[] password) {
        this(password, () -> true);
    }

    DesktopCredentialLease(char[] password, BooleanSupplier valid) {
        this.password = Objects.requireNonNull(password);
        this.valid = Objects.requireNonNull(valid);
    }

    synchronized void restrict(BooleanSupplier current) {
        if (password == null) return;
        BooleanSupplier original = valid;
        valid = () -> original.getAsBoolean() && current.getAsBoolean();
    }

    /** Check again immediately before sending any response derived from a previous copy. */
    public synchronized boolean isCurrent() {
        if (password != null && !valid.getAsBoolean()) close();
        return password != null;
    }

    /** The caller owns this copy and must zero it in a finally block. */
    public synchronized char[] copy() {
        if (!isCurrent()) throw new IllegalStateException("Closed credential lease");
        return password.clone();
    }

    @Override public synchronized void close() {
        if (password == null) return;
        Arrays.fill(password, '\0');
        password = null;
        valid = null;
    }
}
