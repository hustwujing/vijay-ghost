package com.termux.app.mobile.phonekey;

import com.termux.app.mobile.runtime.AuthorizedSshKey;

import java.util.Objects;

public final class ManagedPhoneKey {

    private final String id;
    private final String name;
    private final String publicKey;

    public ManagedPhoneKey(String id, String name, String publicKey) {
        this.id = require(id, "[A-Za-z0-9._-]{1,64}", "id");
        this.name = require(name, "[^\\p{Cntrl}]{1,64}", "name");
        this.publicKey = AuthorizedSshKey.normalize(publicKey);
    }

    private static String require(String value, String pattern, String field) {
        String normalized = value == null ? "" : value.trim();
        if (!normalized.matches(pattern)) throw new IllegalArgumentException("Invalid phone key " + field);
        return normalized;
    }

    public String getId() { return id; }
    public String getName() { return name; }
    public String getPublicKey() { return publicKey; }

    public String getAuthorizedLine() {
        String[] parts = publicKey.split(" ", 3);
        return parts[0] + " " + parts[1] + " mobile-relay:" + id;
    }

    @Override public String toString() { return name; }

    @Override public boolean equals(Object other) {
        if (this == other) return true;
        if (!(other instanceof ManagedPhoneKey)) return false;
        ManagedPhoneKey that = (ManagedPhoneKey) other;
        return id.equals(that.id) && name.equals(that.name) && publicKey.equals(that.publicKey);
    }

    @Override public int hashCode() { return Objects.hash(id, name, publicKey); }
}
