package com.termux.app.mobile.desktop.credential;

import android.content.Context;
import android.content.SharedPreferences;

import com.termux.app.mobile.desktop.credential.DesktopCredentialScope.MacAuth;
import com.termux.app.mobile.shortcut.ConnectionShortcut;

import java.security.GeneralSecurityException;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

import static com.termux.app.mobile.desktop.credential.DesktopCredentialStatus.*;
import static com.termux.app.mobile.desktop.credential.DesktopCredentialType.*;

/** Synchronous. All instances share the same preference file and transaction lock. */
public final class DesktopCredentialRepository {
    private static final Object LOCK = new Object();

    interface Persistence {
        String get(String key);
        /** A null value removes the corresponding key. */
        boolean commit(Map<String, String> changes);
    }

    private final Persistence persistence;
    private final CredentialCipher cipher;

    DesktopCredentialRepository(Context context, CredentialCipher cipher) {
        this(new Preferences(context.getSharedPreferences("desktop_credentials", Context.MODE_PRIVATE)), cipher);
    }

    DesktopCredentialRepository(Persistence persistence, CredentialCipher cipher) {
        this.persistence = persistence;
        this.cipher = cipher;
    }

    public DesktopCredentialStatus status(DesktopCredentialScope scope) {
        synchronized (LOCK) {
            Record record = read(scope);
            return record == null ? MISSING : record.status;
        }
    }

    String readCiphertext(DesktopCredentialScope scope) {
        synchronized (LOCK) {
            Record record = read(scope);
            return record == null ? null : record.ciphertext;
        }
    }

    /** Call only after protocol authentication succeeds. The caller still owns password. */
    public boolean saveVerified(DesktopCredentialScope scope, char[] password) {
        if (password == null || password.length == 0) return false;
        synchronized (LOCK) {
            String ciphertext;
            char[] copy = password.clone();
            try {
                ciphertext = cipher.encrypt(scope, copy);
            } catch (GeneralSecurityException | RuntimeException failure) {
                return false;
            } finally {
                Arrays.fill(copy, '\0');
            }
            if (ciphertext == null || ciphertext.isEmpty()) return false;
            return write(scope, VALID, ciphertext);
        }
    }

    public boolean markRejected(DesktopCredentialScope scope) {
        synchronized (LOCK) {
            Record record = read(scope);
            return record != null && (record.status == NEEDS_UPDATE ||
                write(scope, NEEDS_UPDATE, record.ciphertext));
        }
    }

    public boolean delete(DesktopCredentialScope scope) {
        synchronized (LOCK) {
            return read(scope) == null || commit(Collections.singletonMap(scope.storageKey(), null));
        }
    }

    public boolean onShortcutChanged(ConnectionShortcut old, ConnectionShortcut updated) {
        return onShortcutChanged(old, updated, MacAuth.ARD, MacAuth.ARD);
    }

    public boolean onShortcutChanged(ConnectionShortcut old, ConnectionShortcut updated,
                                     MacAuth oldAuth, MacAuth updatedAuth) {
        if (old.getType() != ConnectionShortcut.Type.SSH) return true;
        if (updated == null || updated.getType() != old.getType() ||
            !old.getId().equals(updated.getId()) || !old.getHost().equals(updated.getHost())) {
            return onShortcutDeleted(old);
        }
        if (old.getUser().equals(updated.getUser()) && oldAuth == updatedAuth) return true;
        synchronized (LOCK) {
            return commit(Collections.singletonMap(DesktopCredentialScope.storageKey(old.getId(), MAC_LOGIN), null));
        }
    }

    public boolean onShortcutDeleted(ConnectionShortcut old) {
        if (old.getType() != ConnectionShortcut.Type.SSH) return true;
        Map<String, String> changes = new HashMap<>();
        changes.put(DesktopCredentialScope.storageKey(old.getId(), WEBRTC), null);
        changes.put(DesktopCredentialScope.storageKey(old.getId(), MAC_LOGIN), null);
        synchronized (LOCK) {
            return commit(changes);
        }
    }

    private Record read(DesktopCredentialScope scope) {
        String value = persistence.get(scope.storageKey());
        if (value == null) return null;
        String[] parts = value.split(":", 3);
        if (parts.length != 3 || !scope.id().equals(parts[0]) || parts[2].isEmpty()) return null;
        if (VALID.name().equals(parts[1])) return new Record(VALID, parts[2]);
        if (NEEDS_UPDATE.name().equals(parts[1])) return new Record(NEEDS_UPDATE, parts[2]);
        return null;
    }

    private boolean write(DesktopCredentialScope scope, DesktopCredentialStatus status, String ciphertext) {
        String value = scope.id() + ":" + status.name() + ":" + ciphertext;
        return commit(Collections.singletonMap(scope.storageKey(), value));
    }

    private boolean commit(Map<String, String> changes) {
        Map<String, String> previous = new HashMap<>();
        for (String key : changes.keySet()) previous.put(key, persistence.get(key));
        if (tryCommit(changes)) return true;
        // SharedPreferences publishes changes to memory before reporting disk failure.
        // Restore the old snapshot even if disk writes are still failing.
        tryCommit(previous);
        return false;
    }

    private boolean tryCommit(Map<String, String> changes) {
        try {
            return persistence.commit(changes);
        } catch (RuntimeException failure) {
            return false;
        }
    }

    private static final class Record {
        final DesktopCredentialStatus status;
        final String ciphertext;

        Record(DesktopCredentialStatus status, String ciphertext) {
            this.status = status;
            this.ciphertext = ciphertext;
        }
    }

    private static final class Preferences implements Persistence {
        private final SharedPreferences preferences;

        Preferences(SharedPreferences preferences) { this.preferences = preferences; }

        @Override public String get(String key) { return preferences.getString(key, null); }

        @Override public boolean commit(Map<String, String> changes) {
            SharedPreferences.Editor editor = preferences.edit();
            for (Map.Entry<String, String> change : changes.entrySet()) {
                if (change.getValue() == null) editor.remove(change.getKey());
                else editor.putString(change.getKey(), change.getValue());
            }
            return editor.commit();
        }
    }
}
