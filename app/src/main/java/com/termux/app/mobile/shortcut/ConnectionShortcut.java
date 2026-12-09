package com.termux.app.mobile.shortcut;

import java.util.Objects;

public final class ConnectionShortcut {

    private final String id;
    private final String name;
    private final String host;
    private final String user;

    public ConnectionShortcut(String id, String name, String host, String user) {
        this.id = require(id, "id", "[A-Za-z0-9._-]{1,64}");
        this.name = require(name, "name", "[^\\p{Cntrl}]{1,64}");
        this.host = require(host, "host", "[A-Za-z0-9][A-Za-z0-9._:-]{0,252}");
        this.user = require(user, "user", "[A-Za-z0-9._-]{1,64}");
    }

    private static String require(String value, String field, String pattern) {
        String normalized = value == null ? "" : value.trim();
        if (!normalized.matches(pattern)) throw new IllegalArgumentException("Invalid shortcut " + field);
        return normalized;
    }

    public String getId() { return id; }
    public String getName() { return name; }
    public String getHost() { return host; }
    public String getUser() { return user; }

    @Override
    public String toString() { return name + "（" + user + "@" + host + "）"; }

    @Override
    public boolean equals(Object other) {
        if (this == other) return true;
        if (!(other instanceof ConnectionShortcut)) return false;
        ConnectionShortcut that = (ConnectionShortcut) other;
        return id.equals(that.id) && name.equals(that.name) && host.equals(that.host) && user.equals(that.user);
    }

    @Override
    public int hashCode() { return Objects.hash(id, name, host, user); }
}
