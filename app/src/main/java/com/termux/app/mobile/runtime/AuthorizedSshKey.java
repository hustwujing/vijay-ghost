package com.termux.app.mobile.runtime;

public final class AuthorizedSshKey {

    private AuthorizedSshKey() {}

    public static String normalize(String value) {
        String key = value == null ? "" : value.trim().replaceAll("[ \\t]+", " ");
        if (key.contains("\n") || key.contains("\r") ||
            !key.matches("(?:ssh-ed25519|ssh-rsa|ecdsa-sha2-nistp(?:256|384|521)) [A-Za-z0-9+/]+={0,2}(?: [^\\p{Cntrl}]{1,128})?")) {
            throw new IllegalArgumentException("Invalid SSH public key");
        }
        return key;
    }
}
