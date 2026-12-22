package com.termux.app.mobile.desktop.credential;

import com.termux.app.mobile.shortcut.ConnectionShortcut;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;

import static com.termux.app.mobile.desktop.credential.DesktopCredentialType.MAC_LOGIN;

/** One storage slot per shortcut and type. Only a matching target can read its contents. */
public final class DesktopCredentialScope {
    public enum MacAuth { ARD, VNC }

    private final DesktopCredentialType type;
    private final String key;
    private final boolean independent;
    private final String id;

    public DesktopCredentialScope(String shortcutId, String host, String user, DesktopCredentialType type) {
        this(shortcutId, host, user, type, MacAuth.ARD);
    }

    public DesktopCredentialScope(String shortcutId, String host, String user, DesktopCredentialType type,
                                  MacAuth auth) {
        boolean needsAccount = type == MAC_LOGIN && auth == MacAuth.ARD;
        if (shortcutId == null || !shortcutId.matches("[A-Za-z0-9._-]{1,64}") ||
            host == null || !host.matches("[A-Za-z0-9][A-Za-z0-9._:-]{0,252}") ||
            type == null || (type == MAC_LOGIN && auth == null) ||
            (needsAccount && (user == null || !user.matches("[A-Za-z0-9._-]{1,64}")))) {
            throw new IllegalArgumentException("Invalid desktop credential scope");
        }
        this.type = type;
        independent = type == MAC_LOGIN && auth == MacAuth.VNC;
        key = storageKey(shortcutId, type);
        if (type != MAC_LOGIN) id = digest(key, host);
        else if (auth == MacAuth.VNC) id = digest(key, host, auth.name());
        else id = digest(key, host, user, auth.name());
    }

    public static DesktopCredentialScope from(ConnectionShortcut shortcut, DesktopCredentialType type,
                                               MacAuth auth) {
        if (shortcut.getType() != ConnectionShortcut.Type.SSH) {
            throw new IllegalArgumentException("Desktop credentials require an SSH target");
        }
        return new DesktopCredentialScope(shortcut.getId(), shortcut.endpoint(), shortcut.getUser(), type, auth);
    }

    public DesktopCredentialType type() { return type; }

    /** Canonical identity for associated data, including the account only for ARD. */
    public String id() { return id; }

    String storageKey() { return key; }

    // The two Mac auth schemes share storage but only ARD depends on the SSH user.
    String generationKey() { return independent ? key + ".VNC" : key; }

    static String prefix(DesktopCredentialType type) {
        return "slot." + type.name() + ".";
    }

    static String storageKey(String shortcutId, DesktopCredentialType type) {
        return prefix(type) + digest(shortcutId, type.name());
    }

    // All accepted components exclude NUL, so field boundaries are unambiguous.
    private static String digest(String... components) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            for (String component : components) {
                byte[] data = component.getBytes(StandardCharsets.US_ASCII);
                try {
                    digest.update(data);
                    digest.update((byte) 0);
                } finally {
                    Arrays.fill(data, (byte) 0);
                }
            }
            byte[] bytes = digest.digest();
            try {
                StringBuilder hex = new StringBuilder(64);
                for (byte value : bytes) {
                    hex.append(Character.forDigit((value & 0xff) >>> 4, 16));
                    hex.append(Character.forDigit(value & 15, 16));
                }
                return hex.toString();
            } finally {
                Arrays.fill(bytes, (byte) 0);
            }
        } catch (NoSuchAlgorithmException unavailable) {
            throw new IllegalStateException("Scope digest unavailable");
        }
    }
}
