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
    public Outcome verifySaved(String account) {
        char[] password=store.get(account);
        try{return map(account,authenticator.verifySaved(password),password!=null);}
        finally{if(password!=null)Arrays.fill(password,'\0');}
    }

    public Outcome connectProvided(String account, char[] password, boolean save) {
        if (password == null || password.length == 0) {reason="credential_missing";return Outcome.NEEDS_CREDENTIAL;}
        char[] working = password.clone();
        try {
            RelayAuthenticator.Result result = authenticator.authenticateProvided(working);
            if (result == RelayAuthenticator.Result.CONNECTED) {
                reason="verified";
                if (save) store.put(account, working);
                else store.delete(account);
                return Outcome.CONNECTED;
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
