package com.termux.app.mobile.runtime;

import com.termux.app.mobile.credential.RelayCredentialStore;

import java.util.Arrays;

public final class RelayConnectionController {

    public enum Outcome { CONNECTED, NEEDS_CREDENTIAL, NEEDS_VERIFICATION, ERROR }

    private final RelayCredentialStore store;
    private final RelayAuthenticator authenticator;

    public RelayConnectionController(RelayCredentialStore store, RelayAuthenticator authenticator) {
        this.store = store;
        this.authenticator = authenticator;
    }

    public Outcome connectSaved(String account) {
        if (authenticator.isConnected()) return Outcome.CONNECTED;
        char[] password = store.get(account);
        if (password == null) {
            RelayAuthenticator.Result result = authenticator.ensureConnected(null);
            return map(account, result, false);
        }
        try {
            return map(account, authenticator.ensureConnected(password), true);
        } finally {
            Arrays.fill(password, '\0');
        }
    }

    public Outcome connectProvided(String account, char[] password, boolean save) {
        if (password == null || password.length == 0) return Outcome.NEEDS_CREDENTIAL;
        char[] working = password.clone();
        try {
            RelayAuthenticator.Result result = authenticator.authenticateProvided(working);
            if (result == RelayAuthenticator.Result.CONNECTED) {
                if (save) store.put(account, working);
                else store.delete(account);
                return Outcome.CONNECTED;
            }
            if (result == RelayAuthenticator.Result.REJECTED) {
                store.delete(account);
                return Outcome.NEEDS_CREDENTIAL;
            }
            if (result == RelayAuthenticator.Result.VERIFICATION_REQUIRED) return Outcome.NEEDS_VERIFICATION;
            return Outcome.ERROR;
        } finally {
            Arrays.fill(working, '\0');
        }
    }

    private Outcome map(String account, RelayAuthenticator.Result result, boolean hadCredential) {
        if (result == RelayAuthenticator.Result.CONNECTED) return Outcome.CONNECTED;
        if (result == RelayAuthenticator.Result.VERIFICATION_REQUIRED) return Outcome.NEEDS_VERIFICATION;
        if (result == RelayAuthenticator.Result.REJECTED) {
            if (hadCredential) store.delete(account);
            return Outcome.NEEDS_CREDENTIAL;
        }
        return Outcome.ERROR;
    }
}
