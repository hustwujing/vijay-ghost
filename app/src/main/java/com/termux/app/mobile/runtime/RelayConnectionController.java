package com.termux.app.mobile.runtime;

import com.termux.app.mobile.credential.RelayCredentialStore;

import java.util.Arrays;

public final class RelayConnectionController {

    public enum Outcome { CONNECTED, NEEDS_CREDENTIAL, NEEDS_VERIFICATION, AUTH_REJECTED, ERROR }

    private final RelayCredentialStore store;
    private final RelayAuthenticator authenticator;
    private String reason="relay_unavailable";
    public String failureReason() { return reason; }

    public RelayConnectionController(RelayCredentialStore store, RelayAuthenticator authenticator) {
        this.store = store;
        this.authenticator = authenticator;
    }

    public Outcome connectSaved(String account) {
        return connectSaved(account,false);
    }
    public Outcome connectSaved(String account,boolean authBlocked) {
        if (authenticator.isConnected()) return Outcome.CONNECTED;
        if(authBlocked){reason="auth_rejected";return Outcome.AUTH_REJECTED;}
        char[] password;
        try { password = store.get(account); }
        catch (RuntimeException unavailable) { reason="credential_unavailable"; return Outcome.ERROR; }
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
    public Outcome verifySaved(String account) {
        long revision=PendingRelayPassword.revision();
        char[] password;
        try { password = store.get(account); }
        catch (RuntimeException unavailable) { reason="credential_unavailable"; return Outcome.ERROR; }
        if (password==null || password.length==0) {
            reason="credential_missing";
            return Outcome.NEEDS_CREDENTIAL;
        }
        try{
            RelayAuthenticator.Result result=authenticator.verifySaved(password);
            if (revision!=PendingRelayPassword.revision()) {
                reason="credential_superseded"; return Outcome.ERROR;
            }
            if (result == RelayAuthenticator.Result.CONNECTED_WITHOUT_PASSWORD) {
                reason="password_not_checked"; return Outcome.ERROR;
            }
            return map(account,result,true);
        }
        finally{Arrays.fill(password,'\0');}
    }

    public Outcome connectProvided(String account, char[] password, boolean save) {
        return authenticate(account, password, save, PendingRelayPassword.begin());
    }

    Outcome connectPending(String account) {
        char[] candidate;
        long token;
        synchronized (PendingRelayPassword.class) {
            candidate = PendingRelayPassword.take(account);
            if (candidate == null) return Outcome.ERROR;
            token = PendingRelayPassword.begin();
        }
        try { return authenticate(account, candidate, true, token); }
        finally { Arrays.fill(candidate, '\0'); }
    }

    private Outcome authenticate(String account, char[] password, boolean save, long token) {
        if (password == null || password.length == 0) {reason="credential_missing";return Outcome.NEEDS_CREDENTIAL;}
        char[] working = password.clone();
        try {
            RelayAuthenticator.Result result = authenticator.authenticateProvided(working);
            if (result == RelayAuthenticator.Result.CONNECTED) {
                reason="verified";
                if (save) {
                    try {
                        if (!PendingRelayPassword.commit(token, () -> store.put(account,working))) {
                            reason="credential_superseded"; return Outcome.ERROR;
                        }
                    } catch (RuntimeException failed) {
                        reason="credential_save_failed"; return Outcome.ERROR;
                    }
                }
                return Outcome.CONNECTED;
            }
            if (result == RelayAuthenticator.Result.CONNECTED_WITHOUT_PASSWORD) {
                reason="password_not_checked"; return Outcome.CONNECTED;
            }
            if (result == RelayAuthenticator.Result.REJECTED) {
                reason="password_rejected";
                return Outcome.NEEDS_CREDENTIAL;
            }
            if(result==RelayAuthenticator.Result.AUTH_REJECTED){reason="auth_rejected";return Outcome.AUTH_REJECTED;}
            if(result==RelayAuthenticator.Result.CREDENTIAL_MISSING){reason="credential_missing";return Outcome.NEEDS_CREDENTIAL;}
            if(result==RelayAuthenticator.Result.OTP_UNAVAILABLE){reason="otp_unavailable";return Outcome.NEEDS_VERIFICATION;}
            if (result == RelayAuthenticator.Result.VERIFICATION_REQUIRED) {reason="otp_rejected";return Outcome.NEEDS_VERIFICATION;}
            reason="relay_unavailable";
            return Outcome.ERROR;
        } finally {
            Arrays.fill(working, '\0');
        }
    }

    private Outcome map(String account, RelayAuthenticator.Result result, boolean hadCredential) {
        if (result == RelayAuthenticator.Result.CONNECTED_WITHOUT_PASSWORD) {
            reason="password_not_checked"; return Outcome.CONNECTED;
        }
        if (result == RelayAuthenticator.Result.CONNECTED) {reason="verified";return Outcome.CONNECTED;}
        if (result == RelayAuthenticator.Result.VERIFICATION_REQUIRED) {reason="otp_rejected";return Outcome.NEEDS_VERIFICATION;}
        if(result==RelayAuthenticator.Result.AUTH_REJECTED){reason="auth_rejected";return Outcome.AUTH_REJECTED;}
        if(result==RelayAuthenticator.Result.CREDENTIAL_MISSING){reason="credential_missing";return Outcome.NEEDS_CREDENTIAL;}
        if(result==RelayAuthenticator.Result.OTP_UNAVAILABLE){reason="otp_unavailable";return Outcome.NEEDS_VERIFICATION;}
        if (result == RelayAuthenticator.Result.REJECTED) {
            reason=hadCredential?"password_rejected":"credential_missing";
            return Outcome.NEEDS_CREDENTIAL;
        }
        reason="relay_unavailable";
        return Outcome.ERROR;
    }
}
