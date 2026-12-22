package com.termux.app.mobile.desktop.credential;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;

import com.termux.app.mobile.desktop.credential.DesktopCredentialScope.MacAuth;
import com.termux.app.mobile.shortcut.ConnectionShortcut;
import com.termux.app.mobile.shortcut.ConnectionShortcutRepository;

import java.security.GeneralSecurityException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLongArray;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

import static com.termux.app.mobile.desktop.credential.DesktopCredentialStatus.*;
import static com.termux.app.mobile.desktop.credential.DesktopCredentialType.*;

/** All instances share the same preference file and transaction lock. */
public final class DesktopCredentialRepository {
    private static final TransactionGuard PROCESS_GUARD = new TransactionGuard();

    /** Shared by every adapter to this process's credential preferences. */
    static final class TransactionGuard {
        private Map<String, String> pendingRestore;
        private final Map<DesktopCredentialType, Outage> outages = new EnumMap<>(DesktopCredentialType.class);
        private final Set<DesktopCredentialType> resetting = EnumSet.noneOf(DesktopCredentialType.class);
        private final Map<String, Long> slotGenerations = new ConcurrentHashMap<>();
        private final Map<String, Long> revisions = new ConcurrentHashMap<>();
        private final AtomicLongArray generations = new AtomicLongArray(DesktopCredentialType.values().length);
    }

    interface Persistence {
        default TransactionGuard guard() { return PROCESS_GUARD; }
        String get(String key);
        Set<String> keys();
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

    enum Recovery { NONE, RECORD, SHARED_KEY }
    private enum Outage { TRANSIENT, ALIAS_NOT_FOUND }

    static final class Diagnosis {
        final DesktopCredentialScope scope;
        final DesktopCredentialStatus status;
        final Recovery recovery;
        final boolean resuming, unavailable, advancedReset;
        private final Snapshot expected;

        private Diagnosis(DesktopCredentialScope scope, Snapshot expected, Recovery recovery,
                          boolean resuming, Outage outage) {
            this.scope = scope;
            this.expected = expected;
            this.status = expected.status;
            this.recovery = recovery;
            this.resuming = resuming;
            this.unavailable = outage != null;
            this.advancedReset = outage == Outage.ALIAS_NOT_FOUND;
        }
    }

    private static String shared(DesktopCredentialType type) { return "key." + type.name(); }
    private static String damaged(String slot) { return "damaged." + slot; }

    Diagnosis diagnose(DesktopCredentialScope scope) {
        synchronized (guard) {
            Snapshot state = snapshot(scope);
            if (state == null) throw new IllegalStateException("Storage unavailable");
            Recovery reason = state.status != RECOVERY_REQUIRED ? Recovery.NONE :
                blocked(scope.type()) ? Recovery.SHARED_KEY : Recovery.RECORD;
            return new Diagnosis(scope, state, reason, resetting(scope.type()),
                reason == Recovery.NONE ? guard.outages.get(scope.type()) : null);
        }
    }

    // Enumerate only the dedicated vault. Orphaned slots still share the same key.
    private Set<String> storedSlots(DesktopCredentialType type) {
        Set<String> slots = new HashSet<>();
        String prefix = DesktopCredentialScope.prefix(type);
        for (String name : persistence.keys()) {
            if (name.startsWith(prefix)) slots.add(name);
        }
        return slots;
    }

    private boolean resetting(DesktopCredentialType type) {
        return guard.resetting.contains(type) || "RESETTING".equals(visible(shared(type)));
    }

    private boolean blocked(DesktopCredentialType type) {
        return resetting(type) || "BROKEN".equals(visible(shared(type)));
    }

    private void noteFailure(DesktopCredentialScope scope, Snapshot expected, GeneralSecurityException failure) {
        synchronized (guard) {
            if (recoveryRequired() || blocked(scope.type()) || !matches(scope, expected)) return;
            if (failure instanceof DesktopCredentialCrypto.SharedKeyException) {
                guard.generations.incrementAndGet(scope.type().ordinal());
                commit(Collections.singletonMap(shared(scope.type()), "BROKEN"));
            } else if (failure instanceof DesktopCredentialCrypto.UnavailableException) {
                // Retry hint only. Never persist or use it to change credential eligibility.
                guard.outages.put(scope.type(), failure instanceof DesktopCredentialCrypto.AliasNotFoundException
                    ? Outage.ALIAS_NOT_FOUND : Outage.TRANSIENT);
            } else if (failure instanceof DesktopCredentialCrypto.DamagedRecordException) {
                commit(Collections.singletonMap(damaged(scope.storageKey()), scope.id()));
            }
        }
    }

    // A reset is authorized for one diagnosis. An interrupted shared reset can only
    // resume after a fresh warning and device challenge, never on a normal read/write.
    boolean reset(Activity owner, String id, DesktopCredentialUnlock.Session token, Diagnosis diagnosis) {
        return reset(owner, id, token, diagnosis, false);
    }

    boolean reset(Activity owner, String id, DesktopCredentialUnlock.Session token, Diagnosis diagnosis,
                  boolean advanced) {
        synchronized (guard) {
            DesktopCredentialScope scope = diagnosis.scope;
            DesktopCredentialType type = scope.type();
            if (token == null || recoveryRequired() || !matches(scope, diagnosis.expected)) return false;
            Diagnosis current = diagnose(scope);
            if (advanced) {
                // Never infer permanent loss from the number of failed lookups.
                if (!diagnosis.advancedReset || !current.advancedReset) return false;
            } else if (diagnosis.recovery == Recovery.NONE || current.recovery != diagnosis.recovery) return false;
            if (!token.consumeForReset(owner, id)) return false;
            if (diagnosis.recovery == Recovery.RECORD) {
                invalidate(scope.generationKey());
                return clear(scope.storageKey());
            }

            // Never compensate destructive writes. Failed commits may already be
            // visible in memory. Keep this type blocked until the final durable removal.
            String key = shared(type);
            guard.outages.remove(type);
            guard.resetting.add(type);
            guard.generations.incrementAndGet(type.ordinal());
            try {
                if (!tryCommit(Collections.singletonMap(key, "RESETTING"))) return false;
                Map<String, String> changes = new HashMap<>();
                for (String slot : storedSlots(type)) remove(changes, slot);
                if (!tryCommit(changes)) return false;
                cipher.resetKey(type);
                if (!tryCommit(Collections.singletonMap(key, null), type)) return false;
                guard.resetting.remove(type);
                return true;
            } catch (GeneralSecurityException | RuntimeException unavailable) {
                return false;
            }
        }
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

    // Capture on the caller thread, before even an empty slot can sit in the worker queue.
    // Reads here and at the SSH boundary must never wait on a Keystore or disk operation.
    BooleanSupplier attempt(DesktopCredentialScope scope) {
        int type = scope.type().ordinal();
        String key = scope.generationKey();
        long reset = guard.generations.get(type);
        long identity = guard.slotGenerations.getOrDefault(key, 0L);
        return () -> reset == guard.generations.get(type) &&
            identity == guard.slotGenerations.getOrDefault(key, 0L);
    }

    // Compare the entire slot on completion. A different auth scheme shares the same
    // storage key, and a late protocol result must not replace or stale another attempt.
    static final class Snapshot {
        final DesktopCredentialStatus status;
        private final BooleanSupplier attempt;
        private final long revision;
        private final String value;
        private final String ciphertext;

        Snapshot(String value, Record record, BooleanSupplier attempt, long revision) {
            this.attempt = attempt;
            this.revision = revision;
            this.value = value;
            status = record == null ? MISSING : record.status;
            ciphertext = record == null ? null : record.ciphertext;
        }
    }

    Snapshot snapshot(DesktopCredentialScope scope) {
        synchronized (guard) {
            if (recoveryRequired()) return null;
            String value = persistence.get(scope.storageKey());
            return new Snapshot(value, read(scope), attempt(scope),
                guard.revisions.getOrDefault(scope.storageKey(), 0L));
        }
    }

    // UI delivery must be able to observe revocation without waiting for vault I/O.
    boolean currentGeneration(DesktopCredentialScope scope, Snapshot snapshot) {
        return snapshot.attempt.getAsBoolean() &&
            snapshot.revision == guard.revisions.getOrDefault(scope.storageKey(), 0L);
    }

    private boolean matches(DesktopCredentialScope scope, Snapshot snapshot) {
        return snapshot == null || (currentGeneration(scope, snapshot) &&
            java.util.Objects.equals(snapshot.value, persistence.get(scope.storageKey())));
    }

    private boolean current(DesktopCredentialScope scope, Snapshot snapshot) {
        synchronized (guard) {
            return !recoveryRequired() && status(scope) == VALID && matches(scope, snapshot);
        }
    }

    // Recheck after the system prompt and after Keystore returns. Never hold the
    // preference lock across a slow decryption. A null lease means the record changed.
    DesktopCredentialLease open(Activity owner, String id, DesktopCredentialScope scope,
                                DesktopCredentialUnlock.Session session, Snapshot snapshot)
            throws GeneralSecurityException {
        if (snapshot.status != VALID || !current(scope, snapshot)) return null;
        if (scope.type() == MAC_LOGIN && session == null) throw new GeneralSecurityException();
        DesktopCredentialLease lease;
        try {
            lease = scope.type() == WEBRTC
                ? new DesktopCredentialLease(cipher.decrypt(scope, snapshot.ciphertext))
                : session.open(owner, id, scope, cipher, snapshot.ciphertext);
        } catch (GeneralSecurityException failure) {
            noteFailure(scope, snapshot, failure);
            throw failure;
        }
        try {
            synchronized (guard) {
                if (!current(scope, snapshot)) return null;
                guard.outages.remove(scope.type());
            }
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
                // A missing marker AND a missing key are not proof of a first save.
                boolean first = storedSlots(scope.type()).isEmpty();
                ciphertext = cipher.encrypt(scope, copy, first);
            } catch (GeneralSecurityException failure) {
                noteFailure(scope, expected, failure);
                throw failure;
            } finally {
                Arrays.fill(copy, '\0');
            }
            if (ciphertext == null || ciphertext.isEmpty()) return false;
            guard.outages.remove(scope.type());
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

    /** A device identity reset must never leave credentials eligible for automatic reuse. */
    public void resetDeviceKeyAsync(Runnable reset, Consumer<Boolean> done) {
        // Revoke already issued attempts even if another vault operation blocks the worker.
        for (DesktopCredentialType type : DesktopCredentialType.values()) {
            guard.generations.incrementAndGet(type.ordinal());
        }
        DesktopCredentialController.IO.execute(() -> done.accept(resetDeviceKey(reset)));
    }

    boolean resetDeviceKey(Runnable reset) {
        synchronized (guard) {
            try {
                if (!recover()) return false;
                Map<String, String> changes = new HashMap<>();
                for (DesktopCredentialType type : DesktopCredentialType.values()) {
                    guard.generations.incrementAndGet(type.ordinal());
                    if (blocked(type)) continue;
                    for (String slot : storedSlots(type)) {
                        String value = persistence.get(slot);
                        if (value == null) continue;
                        String[] parts = value.split(":", 4);
                        if (parts.length == 3 && parts[0].matches("[0-9a-f]{64}") &&
                            VALID.name().equals(parts[1]) && !parts[2].isEmpty() &&
                            !parts[0].equals(persistence.get(damaged(slot)))) {
                            changes.put(slot, parts[0] + ":" + NEEDS_UPDATE.name() + ":" + parts[2]);
                        }
                    }
                }
                if (!commit(changes)) return false;
                // Keep the durable invalidation even if deleting the SSH key fails.
                reset.run();
                return true;
            } catch (RuntimeException unavailable) {
                return false;
            }
        }
    }

    private void invalidate(String key) {
        guard.slotGenerations.merge(key, 1L, Long::sum);
    }

    private void invalidateMac(ConnectionShortcut old) {
        for (MacAuth auth : MacAuth.values()) {
            invalidate(DesktopCredentialScope.from(old, MAC_LOGIN, auth).generationKey());
        }
    }

    public boolean delete(DesktopCredentialScope scope) {
        synchronized (guard) {
            invalidate(scope.generationKey());
            DesktopCredentialStatus state = status(scope);
            return state == MISSING || (state != RECOVERY_REQUIRED && clear(scope.storageKey()));
        }
    }

    boolean delete(Diagnosis diagnosis) {
        synchronized (guard) {
            return !recoveryRequired() && diagnosis.recovery == Recovery.NONE &&
                matches(diagnosis.scope, diagnosis.expected) && status(diagnosis.scope) == diagnosis.status &&
                delete(diagnosis.scope);
        }
    }

    private boolean clear(String slot) {
        Map<String, String> changes = new HashMap<>();
        remove(changes, slot);
        return commit(changes);
    }

    private static void remove(Map<String, String> changes, String slot) {
        changes.put(slot, null);
        changes.put(damaged(slot), null);
    }

    // Revalidate under the same lock used by protocol completions. No credential
    // can become protected between the check and healthy post-commit cleanup.
    boolean commitEdit(ConnectionShortcutRepository machines, ConnectionShortcut old,
                       ConnectionShortcut updated) {
        return commitEdit(machines, old, updated, () -> true);
    }

    boolean commitEdit(ConnectionShortcutRepository machines, ConnectionShortcut old,
                       ConnectionShortcut updated, BooleanSupplier active) {
        synchronized (guard) {
            if (old != null && (!machines.list().contains(old) || !protectedChanges(old, updated).isEmpty())) {
                throw new IllegalStateException("Machine or credential changed");
            }
            if (!active.getAsBoolean()) return false;
            machines.saveAndSelect(updated);
            return old == null || onShortcutChanged(old, updated);
        }
    }

    // Preserve an independent VNC slot on a username-only edit. An unreadable
    // identity is protected unless we can rule it out as belonging to this edit.
    List<Diagnosis> protectedChanges(ConnectionShortcut old, ConnectionShortcut updated) {
        synchronized (guard) {
            List<Diagnosis> protectedSlots = new ArrayList<>();
            if (old == null || old.getType() != ConnectionShortcut.Type.SSH) return protectedSlots;
            boolean both = updated == null || updated.getType() != old.getType() ||
                !old.getId().equals(updated.getId()) || !old.endpoint().equals(updated.endpoint());
            if (!both && old.getUser().equals(updated.getUser())) return protectedSlots;
            for (DesktopCredentialType type : DesktopCredentialType.values()) {
                if (!both && type == WEBRTC) continue;
                DesktopCredentialScope scope = DesktopCredentialScope.from(old, type, MacAuth.ARD);
                // Slot removal happens before alias deletion. A failed or interrupted
                // reset must still be authorized again even when the slot vanished.
                if (resetting(type)) {
                    protectedSlots.add(diagnose(scope));
                    continue;
                }
                String slot = visible(scope.storageKey());
                if (slot == null) continue;
                if (type == MAC_LOGIN) {
                    DesktopCredentialScope independent = DesktopCredentialScope.from(old, type, MacAuth.VNC);
                    if (slot.equals(independent.id()) || slot.startsWith(independent.id() + ":")) {
                        if (!both) continue;
                        scope = independent;
                    }
                }
                if (status(scope) == RECOVERY_REQUIRED) protectedSlots.add(diagnose(scope));
            }
            return protectedSlots;
        }
    }

    public boolean onShortcutChanged(ConnectionShortcut old, ConnectionShortcut updated) {
        return onShortcutChanged(old, updated, MacAuth.ARD, MacAuth.ARD);
    }

    public boolean onShortcutChanged(ConnectionShortcut old, ConnectionShortcut updated,
                                     MacAuth oldAuth, MacAuth updatedAuth) {
        if (old.getType() != ConnectionShortcut.Type.SSH) return true;
        if (updated == null || updated.getType() != old.getType() ||
            !old.getId().equals(updated.getId()) || !old.endpoint().equals(updated.endpoint())) {
            return onShortcutDeleted(old);
        }
        if (oldAuth != updatedAuth) {
            synchronized (guard) {
                invalidate(DesktopCredentialScope.from(old, MAC_LOGIN, updatedAuth).generationKey());
                return delete(DesktopCredentialScope.from(old, MAC_LOGIN, oldAuth));
            }
        }
        // Editing the SSH account invalidates only a matching ARD account. An
        // independent password may occupy the same slot even if auth is unknown.
        return old.getUser().equals(updated.getUser()) ||
            delete(DesktopCredentialScope.from(old, MAC_LOGIN, MacAuth.ARD));
    }

    public boolean onShortcutDeleted(ConnectionShortcut old) {
        if (old.getType() != ConnectionShortcut.Type.SSH) return true;
        Map<String, String> changes = new HashMap<>();
        synchronized (guard) {
            if (!protectedChanges(old, null).isEmpty()) return false;
            invalidate(DesktopCredentialScope.storageKey(old.getId(), WEBRTC));
            invalidateMac(old);
            for (DesktopCredentialType type : DesktopCredentialType.values()) {
                if (!blocked(type)) remove(changes, DesktopCredentialScope.storageKey(old.getId(), type));
            }
            return commit(changes);
        }
    }

    private Record read(DesktopCredentialScope scope) {
        String key = scope.storageKey();
        if (blocked(scope.type()) || scope.id().equals(visible(damaged(key)))) {
            return new Record(RECOVERY_REQUIRED, null);
        }
        return parse(scope, visible(key));
    }

    private String visible(String key) {
        Map<String, String> previous = guard.pendingRestore;
        // A null value in the snapshot records a missing key before the failed write.
        return previous != null && previous.containsKey(key) ? previous.get(key) : persistence.get(key);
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
        Map<String, String> changes = new HashMap<>();
        changes.put(scope.storageKey(), value);
        changes.put(damaged(scope.storageKey()), null);
        return commit(changes);
    }

    private boolean commit(Map<String, String> changes) {
        // An unrelated commit can flush all preferences, including a failed replacement.
        if (!recover()) return false;
        Map<String, String> previous = new HashMap<>();
        for (String key : changes.keySet()) previous.put(key, persistence.get(key));
        // A queued retry may legitimately see the previous result before taking its
        // snapshot. Only already captured snapshots depend on the record revision.
        for (String key : changes.keySet()) {
            if (key.startsWith("slot.")) guard.revisions.merge(key, 1L, Long::sum);
            if (key.startsWith("damaged.slot.")) {
                String slot = key.substring("damaged.".length());
                if (!changes.containsKey(slot)) guard.revisions.merge(slot, 1L, Long::sum);
            }
        }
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
        return tryCommit(changes, null);
    }

    private boolean tryCommit(Map<String, String> changes, DesktopCredentialType completing) {
        try {
            // An unrelated SharedPreferences write can flush a failed final removal.
            // Reassert every unfinished type in that same disk transaction.
            if (!guard.resetting.isEmpty()) {
                changes = new HashMap<>(changes);
                for (DesktopCredentialType type : guard.resetting) {
                    if (type != completing) changes.put(shared(type), "RESETTING");
                }
            }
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

        @Override public Set<String> keys() { return preferences.getAll().keySet(); }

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
