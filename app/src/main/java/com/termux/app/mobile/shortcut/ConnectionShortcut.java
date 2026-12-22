package com.termux.app.mobile.shortcut;

import java.net.InterfaceAddress;
import java.net.NetworkInterface;
import java.net.SocketException;
import java.util.Collections;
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
        this(id, name, type, host, user, direct, false);
    }

    // An offline LAN must not make an entire saved machine list unreadable.
    public static ConnectionShortcut fromStorage(String id, String name, Type type, String host, String user, boolean direct) {
        return new ConnectionShortcut(id, name, type, host, user, direct, true);
    }

    private ConnectionShortcut(String id, String name, Type type, String host, String user, boolean direct, boolean stored) {
        this.id = require(id, "id", "[A-Za-z0-9._-]{1,64}");
        this.name = require(name, "name", "[^\\p{Cntrl}]{1,64}");
        this.type = Objects.requireNonNull(type, "type");
        this.host = require(host, "host", type == Type.BASTION ?
            "[A-Za-z0-9][A-Za-z0-9._-]{0,127}" : "[A-Za-z0-9][A-Za-z0-9._:-]{0,252}");
        this.direct = direct;
        if (direct && (type != Type.SSH || !directIPv4(this.host, stored))) {
            throw new IllegalArgumentException("Direct SSH requires a LAN IPv4 address");
        }
        this.user = type == Type.BASTION ? requireEmpty(user, "user") :
            require(user, "user", "[A-Za-z0-9._-]{1,64}");
    }

    public boolean directAddressAvailable() {
        return !direct || directIPv4(host, false);
    }

    private static boolean directIPv4(String host, boolean stored) {
        String[] parts = host.split("[.]", -1);
        if (parts.length != 4) return false;
        for (String part : parts) {
            if (!part.matches("0|[1-9][0-9]{0,2}") || Integer.parseInt(part) > 255) return false;
        }
        int first = Integer.parseInt(parts[0]), second = Integer.parseInt(parts[1]);
        if (first == 0 || first == 127 || first >= 224) return false;
        if (stored || first == 10 || (first == 192 && second == 168)
                || (first == 172 && second >= 16 && second <= 31)
                || (first == 100 && second >= 64 && second <= 127)
                || (first == 169 && second == 254)) return true;

        // Also support nonstandard LAN numbering, but never match a default route or VPN.
        int target = (first << 24) | (second << 16) | (Integer.parseInt(parts[2]) << 8) | Integer.parseInt(parts[3]);
        try {
            java.util.Enumeration<NetworkInterface> interfaces = NetworkInterface.getNetworkInterfaces();
            if (interfaces == null) return false;
            for (NetworkInterface nic : Collections.list(interfaces)) {
                if (!nic.getName().matches("(wlan|eth|ap|swlan|bridge|br|rndis|usb)[0-9]+")
                        || !nic.isUp() || nic.isLoopback() || nic.isPointToPoint()) continue;
                for (InterfaceAddress address : nic.getInterfaceAddresses()) {
                    if (address.getAddress() != null && sameSubnet(target, address.getAddress().getAddress(),
                            address.getNetworkPrefixLength())) return true;
                }
            }
        } catch (SocketException | SecurityException unavailable) {
            return false;
        }
        return false;
    }

    static boolean sameSubnet(int target, byte[] address, int prefix) {
        if (address.length != 4 || prefix < 1 || prefix > 31) return false;
        int local = java.nio.ByteBuffer.wrap(address).getInt();
        int mask = -1 << (32 - prefix);
        return (target & mask) == (local & mask);
    }

    public boolean isDirect() { return direct; }

    // Preserve existing relay identities while isolating overlapping LAN addresses.
    public String endpoint() { return direct ? "lan:" + host : host; }

    public static final class InvalidField extends IllegalArgumentException {
        public final String field;
        private InvalidField(String field) {
            super("Invalid shortcut " + field);
            this.field = field;
        }
    }

    private static String require(String value, String field, String pattern) {
        String normalized = value == null ? "" : value.trim();
        if (!normalized.matches(pattern)) throw new InvalidField(field);
        return normalized;
    }

    private static String requireEmpty(String value, String field) {
        String normalized = value == null ? "" : value.trim();
        if (!normalized.isEmpty()) throw new InvalidField(field);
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
