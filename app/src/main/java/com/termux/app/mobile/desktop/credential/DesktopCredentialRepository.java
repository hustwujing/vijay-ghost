package com.termux.app.mobile.desktop.credential;

import android.app.Activity;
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
    private static final TransactionGuard PROCESS_GUARD = new TransactionGuard();

    /** Shared by every adapter to this process's credential preferences. */
    static final class TransactionGuard {
        private Map<String, String> pendingRestore;
    }

    interface Persistence {
        default TransactionGuard guard() { return PROCESS_GUARD; }
        String get(String key);
        /** A null value removes the corresponding key. */
        boolean commit(Map<String, String> changes);
    }

    private final Persistence persistence;
    private final TransactionGuard guard;
    private final CredentialCipher cipher;

    public DesktopCredentialRepository(Context context) {
        this(context, new DesktopCredentialCrypto(context));
    }

    DesktopCredentialRepository(Context context, CredentialCipher cipher) {
        this(new Preferences(context.getSharedPreferences("desktop_credentials", Context.MODE_PRIVATE)), cipher);
    }

    DesktopCredentialRepository(Persistence persistence, CredentialCipher cipher) {
        this.persistence = persistence;
        this.guard = persistence.guard();
        this.cipher = cipher;
    }

    /** True until the pre-failure snapshot can be committed again or the process restarts. */
    public boolean recoveryRequired() {
        synchronized (guard) {
            return guard.pendingRestore != null;
        }
    }

    public DesktopCredentialStatus status(DesktopCredentialScope scope) {
        synchronized (guard) {
            Record record = read(scope);
            return record == null ? MISSING : record.status;
        }
    }

    String readCiphertext(DesktopCredentialScope scope) {
        synchronized (guard) {
            Record record = read(scope);
            return record == null ? null : record.ciphertext;
        }
    }

    // Compare the entire slot on completion. A different auth scheme shares the same
    // storage key, and a late protocol result must not replace or stale another attempt.
    static final class Snapshot {
        final DesktopCredentialStatus status;
        private final String value;
        private final String ciphertext;

        Snapshot(String value, Record record) {
            this.value = value;
            status = record == null ? MISSING : record.status;
            ciphertext = record == null ? null : record.ciphertext;
        }
    }

    Snapshot snapshot(DesktopCredentialScope scope) {
        synchronized (guard) {
            if (recoveryRequired()) return null;
            String value = persistence.get(scope.storageKey());
            return new Snapshot(value, parse(scope, value));
        }
    }

    private boolean matches(DesktopCredentialScope scope, Snapshot snapshot) {
        return snapshot == null || java.util.Objects.equals(snapshot.value, persistence.get(scope.storageKey()));
    }

    private boolean current(DesktopCredentialScope scope, Snapshot snapshot) {
        synchronized (guard) {
            return !recoveryRequired() && matches(scope, snapshot);
        }
    }

    // Recheck after the system prompt and after Keystore returns. Never hold the
    // preference lock across a slow decryption. A null lease means the record changed.
    DesktopCredentialLease open(Activity owner, String id, DesktopCredentialScope scope,
                                DesktopCredentialUnlock.Session session, Snapshot snapshot)
            throws GeneralSecurityException {
        if (snapshot.status != VALID || !current(scope, snapshot)) return null;
        if (scope.type() == MAC_LOGIN && session == null) throw new GeneralSecurityException();
        DesktopCredentialLease lease = scope.type() == WEBRTC
            ? new DesktopCredentialLease(cipher.decrypt(scope, snapshot.ciphertext))
            : session.open(owner, id, scope, cipher, snapshot.ciphertext);
        try {
            if (!current(scope, snapshot)) return null;
            DesktopCredentialLease result = lease;
            lease = null;
            return result;
        } finally {
            if (lease != null) lease.close();
        }
    }

    /** Call only after protocol authentication succeeds. The caller still owns password. */
    public boolean saveVerified(DesktopCredentialScope scope, char[] password) {
        try {
            return saveVerified(scope, password, null);
        } catch (GeneralSecurityException | RuntimeException failure) {
            return false;
        }
    }

    boolean saveVerified(DesktopCredentialScope scope, char[] password, Snapshot expected)
            throws GeneralSecurityException {
        if (password == null || password.length == 0) return false;
        synchronized (guard) {
            if (!recover() || !matches(scope, expected) || status(scope) == RECOVERY_REQUIRED) return false;
            String ciphertext;
            char[] copy = password.clone();
            try {
                ciphertext = cipher.encrypt(scope, copy);
            } finally {
                Arrays.fill(copy, '\0');
            }
            if (ciphertext == null || ciphertext.isEmpty()) return false;
            return write(scope, VALID, ciphertext);
        }
    }

    public boolean markRejected(DesktopCredentialScope scope) {
        return markRejected(scope, null);
    }

    boolean markRejected(DesktopCredentialScope scope, Snapshot expected) {
        synchronized (guard) {
            if (expected != null && (!recover() || !matches(scope, expected))) return false;
            Record record = read(scope);
            if (record == null || record.status == RECOVERY_REQUIRED) return false;
            return record.status == NEEDS_UPDATE || write(scope, NEEDS_UPDATE, record.ciphertext);
        }
    }

    public boolean delete(DesktopCredentialScope scope) {
        synchronized (guard) {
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
        if (oldAuth != updatedAuth) return delete(DesktopCredentialScope.from(old, MAC_LOGIN, oldAuth));
        // Editing the SSH account invalidates only a matching ARD account. An
        // independent password may occupy the same slot even if auth is unknown.
        return old.getUser().equals(updated.getUser()) ||
            delete(DesktopCredentialScope.from(old, MAC_LOGIN, MacAuth.ARD));
    }

    public boolean onShortcutDeleted(ConnectionShortcut old) {
        if (old.getType() != ConnectionShortcut.Type.SSH) return true;
        Map<String, String> changes = new HashMap<>();
        changes.put(DesktopCredentialScope.storageKey(old.getId(), WEBRTC), null);
        changes.put(DesktopCredentialScope.storageKey(old.getId(), MAC_LOGIN), null);
        synchronized (guard) {
            return commit(changes);
        }
    }

    private Record read(DesktopCredentialScope scope) {
        String key = scope.storageKey();
        Map<String, String> previous = guard.pendingRestore;
        // A null value in the snapshot records a missing key before the failed write.
        String value = previous != null && previous.containsKey(key) ? previous.get(key) : persistence.get(key);
        return parse(scope, value);
    }

    private static Record parse(DesktopCredentialScope scope, String value) {
        if (value == null) return null;
        String[] parts = value.split(":", 4);
        if (!scope.id().equals(parts[0])) {
            // Only a well-formed different identity is evidence of a different scope.
            return parts[0].matches("[0-9a-f]{64}") ? null : new Record(RECOVERY_REQUIRED, null);
        }
        if (parts.length == 3 && !parts[2].isEmpty()) {
            if (VALID.name().equals(parts[1])) return new Record(VALID, parts[2]);
            if (NEEDS_UPDATE.name().equals(parts[1])) return new Record(NEEDS_UPDATE, parts[2]);
        }
        return new Record(RECOVERY_REQUIRED, null);
    }

    private boolean write(DesktopCredentialScope scope, DesktopCredentialStatus status, String ciphertext) {
        String value = scope.id() + ":" + status.name() + ":" + ciphertext;
        return commit(Collections.singletonMap(scope.storageKey(), value));
    }

    private boolean commit(Map<String, String> changes) {
        // An unrelated commit can flush all preferences, including a failed replacement.
        if (!recover()) return false;
        Map<String, String> previous = new HashMap<>();
        for (String key : changes.keySet()) previous.put(key, persistence.get(key));
        if (tryCommit(changes)) return true;
        // SharedPreferences publishes changes to memory before reporting disk failure.
        // Keep the old snapshot visible even if compensation fails before changing memory.
        guard.pendingRestore = Collections.unmodifiableMap(previous);
        recover();
        return false;
    }

    private boolean recover() {
        if (guard.pendingRestore == null) return true;
        if (!tryCommit(guard.pendingRestore)) return false;
        guard.pendingRestore = null;
        return true;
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
