package com.termux.app.mobile.shortcut;

import java.util.Objects;

public final class ConnectionShortcut {

    public enum Type { BASTION, SSH }

    private final String id;
    private final String name;
    private final Type type;
    private final String host;
    private final String user;
    private final boolean direct;

    public ConnectionShortcut(String id, String name, String host, String user) {
        this(id, name, Type.SSH, host, user);
    }

    public ConnectionShortcut(String id, String name, Type type, String host, String user) {
        this(id, name, type, host, user, false);
    }

    public ConnectionShortcut(String id, String name, Type type, String host, String user, boolean direct) {
        this.id = require(id, "id", "[A-Za-z0-9._-]{1,64}");
        this.name = require(name, "name", "[^\\p{Cntrl}]{1,64}");
        this.type = Objects.requireNonNull(type, "type");
        this.host = require(host, "host", type == Type.BASTION ?
            "[A-Za-z0-9][A-Za-z0-9._-]{0,127}" : "[A-Za-z0-9][A-Za-z0-9._:-]{0,252}");
        this.direct = direct;
        if (direct && (type != Type.SSH || !privateIPv4(this.host))) {
            throw new IllegalArgumentException("Direct SSH requires a private IPv4 address");
        }
        this.user = type == Type.BASTION ? requireEmpty(user, "user") :
            require(user, "user", "[A-Za-z0-9._-]{1,64}");
    }

    private static boolean privateIPv4(String host) {
        String[] parts = host.split("[.]", -1);
        if (parts.length != 4) return false;
        for (String part : parts) {
            if (!part.matches("0|[1-9][0-9]{0,2}") || Integer.parseInt(part) > 255) return false;
        }
        int second = Integer.parseInt(parts[1]);
        return parts[0].equals("10") || (parts[0].equals("192") && second == 168)
            || (parts[0].equals("172") && second >= 16 && second <= 31);
    }

    public boolean isDirect() { return direct; }

    // Preserve existing relay identities while isolating overlapping LAN addresses.
    public String endpoint() { return direct ? "lan:" + host : host; }

    private static String require(String value, String field, String pattern) {
        String normalized = value == null ? "" : value.trim();
        if (!normalized.matches(pattern)) throw new IllegalArgumentException("Invalid shortcut " + field);
        return normalized;
    }

    private static String requireEmpty(String value, String field) {
        String normalized = value == null ? "" : value.trim();
        if (!normalized.isEmpty()) throw new IllegalArgumentException("Invalid shortcut " + field);
        return normalized;
    }

    public String getId() { return id; }
    public String getName() { return name; }
    public Type getType() { return type; }
    public String getHost() { return host; }
    public String getUser() { return user; }

    @Override public String toString() {
        return type == Type.BASTION ? name + "（堡垒机：" + host + "）" :
            name + "（" + user + "@" + host + "）";
    }

    @Override
    public boolean equals(Object other) {
        if (this == other) return true;
        if (!(other instanceof ConnectionShortcut)) return false;
        ConnectionShortcut that = (ConnectionShortcut) other;
        return id.equals(that.id) && name.equals(that.name) && type == that.type &&
            direct == that.direct && host.equals(that.host) && user.equals(that.user);
    }

    @Override
    public int hashCode() { return Objects.hash(id, name, type, host, user, direct); }
}
