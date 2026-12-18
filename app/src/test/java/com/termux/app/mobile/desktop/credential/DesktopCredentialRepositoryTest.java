package com.termux.app.mobile.desktop.credential;

import com.termux.app.mobile.shortcut.ConnectionShortcut;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import java.security.GeneralSecurityException;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;

import static com.termux.app.mobile.desktop.credential.DesktopCredentialScope.MacAuth.ARD;
import static com.termux.app.mobile.desktop.credential.DesktopCredentialScope.MacAuth.VNC;
import static com.termux.app.mobile.desktop.credential.DesktopCredentialStatus.*;
import static com.termux.app.mobile.desktop.credential.DesktopCredentialType.*;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28, application = android.app.Application.class)
public class DesktopCredentialRepositoryTest {
    private static final String ID = "private-machine-id";
    private static final String HOST = "private-machine.local";
    private static final String USER = "private-account";
    private static final ConnectionShortcut MACHINE = new ConnectionShortcut(ID, "Home", HOST, USER);
    private static final DesktopCredentialScope WEB = new DesktopCredentialScope(ID, HOST, USER, WEBRTC);
    private static final DesktopCredentialScope MAC = new DesktopCredentialScope(ID, HOST, USER, MAC_LOGIN);
    private static final DesktopCredentialScope OTHER = new DesktopCredentialScope("other", HOST, USER, MAC_LOGIN);

    private MemoryPreferences preferences = new MemoryPreferences();
    private final TestCipher cipher = new TestCipher();
    private DesktopCredentialRepository repository = new DesktopCredentialRepository(preferences, cipher);

    private void restart() {
        MemoryPreferences freshProcess = new MemoryPreferences();
        freshProcess.disk = new HashMap<>(preferences.disk);
        freshProcess.memory = new HashMap<>(preferences.disk);
        preferences = freshProcess;
        repository = new DesktopCredentialRepository(preferences, new TestCipher());
    }

    private boolean save(DesktopCredentialScope scope, char version) {
        char[] candidate = { 'p', 'r', 'i', 'v', 'a', 't', 'e', '-', version };
        try {
            return repository.saveVerified(scope, candidate);
        } finally {
            Arrays.fill(candidate, '\0');
        }
    }

    private void assertRecord(DesktopCredentialScope scope, DesktopCredentialStatus status, String ciphertext) {
        assertEquals(status, repository.status(scope));
        assertTrue(java.util.Objects.equals(ciphertext, repository.readCiphertext(scope)));
    }

    private void saveAll() {
        assertTrue(save(WEB, '1'));
        assertTrue(save(MAC, '2'));
        assertTrue(save(OTHER, '3'));
    }

    private void reject() {
        assertTrue(save(MAC, '1'));
        assertTrue(repository.markRejected(MAC));
        assertRecord(MAC, NEEDS_UPDATE, "sealed1");
    }

    @Test public void onlyExplicitRejectionMarksStaleAndVerifiedReplacementCommitsOnce() {
        assertRecord(MAC, MISSING, null);
        repository.markRejected(MAC);
        assertRecord(MAC, MISSING, null);
        assertTrue(save(MAC, '1'));
        restart();
        assertRecord(MAC, VALID, "sealed1");
        assertTrue(repository.markRejected(MAC));
        restart();
        assertRecord(MAC, NEEDS_UPDATE, "sealed1");
        int before = preferences.commits;
        assertTrue(save(MAC, '2'));
        assertEquals(before + 1, preferences.commits);
        restart();
        assertRecord(MAC, VALID, "sealed2");
    }

    @Test public void cipherReceivesWipedCopyAndCallerRetainsOwnership() {
        char[] candidate = { '1' };
        try {
            assertTrue(repository.saveVerified(WEB, candidate));
            assertTrue(candidate != cipher.borrowed);
            assertTrue(candidate[0] == '1');
            assertTrue(Arrays.equals(new char[1], cipher.borrowed));
        } finally {
            Arrays.fill(candidate, '\0');
        }
    }

    @Test public void encryptionFailureWipesBufferAndPreservesRejectedValue() {
        reject();
        cipher.fail = true;
        assertFalse(save(MAC, '2'));
        assertTrue(Arrays.equals(new char[9], cipher.borrowed));
        assertRecord(MAC, NEEDS_UPDATE, "sealed1");
        restart();
        assertRecord(MAC, NEEDS_UPDATE, "sealed1");
    }

    @Test public void failedCommitRestoresMemoryBeforeAnotherWriteCanFlushIt() {
        reject();
        preferences.failures = 1;
        assertFalse(save(MAC, '2'));
        assertRecord(MAC, NEEDS_UPDATE, "sealed1");
        assertTrue(save(WEB, '3'));
        restart();
        assertRecord(MAC, NEEDS_UPDATE, "sealed1");
        assertRecord(WEB, VALID, "sealed3");
    }

    @Test public void failedCompensationAlsoReportsFailureWithoutPublishingReplacement() {
        reject();
        preferences.failures = 2;
        assertFalse(save(MAC, '2'));
        assertRecord(MAC, NEEDS_UPDATE, "sealed1");
        restart();
        assertRecord(MAC, NEEDS_UPDATE, "sealed1");
    }

    @Test public void failedRollbackHidesReplacementAndBlocksOtherWritesAcrossInstancesUntilRecovery() {
        reject();
        DesktopCredentialRepository first = repository;
        assertFalse(first.recoveryRequired());
        preferences.failures = 1;
        preferences.blockRollback = true;
        assertFalse(save(MAC, '2'));
        assertRecord(MAC, NEEDS_UPDATE, "sealed1");
        assertTrue(first.recoveryRequired());
        repository = new DesktopCredentialRepository(preferences, new TestCipher());
        assertTrue(repository.recoveryRequired());
        assertRecord(MAC, NEEDS_UPDATE, "sealed1");
        assertFalse(save(WEB, '3'));
        assertTrue(first.recoveryRequired());
        assertRecord(WEB, MISSING, null);

        preferences.blockRollback = false;
        assertTrue(save(WEB, '3'));
        assertFalse(repository.recoveryRequired());
        repository = first;
        assertFalse(first.recoveryRequired());
        assertRecord(MAC, NEEDS_UPDATE, "sealed1");
        assertRecord(WEB, VALID, "sealed3");
        restart();
        assertRecord(MAC, NEEDS_UPDATE, "sealed1");
        assertRecord(WEB, VALID, "sealed3");
    }

    @Test public void restartDuringFailedRollbackReloadsOnlyDurableData() {
        reject();
        preferences.failures = 1;
        preferences.blockRollback = true;
        assertFalse(save(MAC, '2'));
        assertFalse(save(OTHER, '3'));
        assertTrue(repository.recoveryRequired());
        restart();
        assertFalse(repository.recoveryRequired());
        assertRecord(MAC, NEEDS_UPDATE, "sealed1");
        assertRecord(OTHER, MISSING, null);
        assertTrue(save(MAC, '4'));
        assertRecord(MAC, VALID, "sealed4");
    }

    @Test public void failedInitialSaveHidesNewRecordWhenRollbackFailsBeforePublication() {
        preferences.failures = 1;
        preferences.blockRollback = true;
        assertFalse(save(MAC, '1'));
        assertRecord(MAC, MISSING, null);
        preferences.blockRollback = false;
        assertTrue(save(OTHER, '2'));
        restart();
        assertRecord(MAC, MISSING, null);
        assertRecord(OTHER, VALID, "sealed2");
    }

    @Test public void separateDeletionAndRejectionLeaveOtherScopesUntouched() {
        saveAll();
        assertTrue(repository.markRejected(WEB));
        assertRecord(MAC, VALID, "sealed2");
        assertTrue(repository.delete(MAC));
        restart();
        assertRecord(WEB, NEEDS_UPDATE, "sealed1");
        assertRecord(MAC, MISSING, null);
        assertRecord(OTHER, VALID, "sealed3");
    }

    @Test public void displayNameChangeKeepsBoth() {
        saveAll();
        assertTrue(repository.onShortcutChanged(MACHINE, new ConnectionShortcut(ID, "Office", HOST, USER)));
        restart();
        assertRecord(MAC, VALID, "sealed2");
        assertRecord(WEB, VALID, "sealed1");
    }

    @Test public void changedHostCannotReadOldRecordsEvenBeforeCleanupAndClearsBoth() {
        saveAll();
        String next = "next.local";
        assertRecord(new DesktopCredentialScope(ID, next, USER, WEBRTC), MISSING, null);
        assertRecord(new DesktopCredentialScope(ID, next, USER, MAC_LOGIN), MISSING, null);
        assertTrue(repository.onShortcutChanged(MACHINE, new ConnectionShortcut(ID, "Home", next, USER)));
        assertCleared();
    }

    @Test public void deletionClearsBothIncludingNonDefaultMacAuth() {
        saveAll();
        DesktopCredentialScope vnc = new DesktopCredentialScope(ID, HOST, USER, MAC_LOGIN, VNC);
        assertTrue(save(vnc, '4'));
        assertTrue(repository.onShortcutDeleted(MACHINE));
        assertCleared();
        assertRecord(vnc, MISSING, null);
    }

    private void assertCleared() {
        restart();
        assertRecord(WEB, MISSING, null);
        assertRecord(MAC, MISSING, null);
        assertRecord(OTHER, VALID, "sealed3");
    }

    @Test public void changedUsernameClearsOnlyMacAndWebRtcRemainsUsable() {
        saveAll();
        String next = "another-account";
        assertRecord(new DesktopCredentialScope(ID, HOST, next, MAC_LOGIN), MISSING, null);
        assertTrue(repository.onShortcutChanged(MACHINE, new ConnectionShortcut(ID, "Home", HOST, next)));
        restart();
        assertRecord(new DesktopCredentialScope(ID, HOST, next, WEBRTC), VALID, "sealed1");
        assertRecord(MAC, MISSING, null);
        assertRecord(OTHER, VALID, "sealed3");
    }

    @Test public void independentVncIgnoresUsernameButNotHostOrScheme() {
        DesktopCredentialScope original = DesktopCredentialScope.from(MACHINE, MAC_LOGIN, VNC);
        ConnectionShortcut renamed = new ConnectionShortcut(ID, "Home", HOST, "different");
        DesktopCredentialScope renamedVnc = DesktopCredentialScope.from(renamed, MAC_LOGIN, VNC);
        assertEquals(original.id(), renamedVnc.id());
        assertEquals(original.id(), new DesktopCredentialScope(ID, HOST, null, MAC_LOGIN, VNC).id());
        assertNotEquals(original.id(), MAC.id());
        assertNotEquals(original.id(), new DesktopCredentialScope(ID, "other", null, MAC_LOGIN, VNC).id());
        saveAll();
        assertTrue(save(original, '4'));
        assertTrue(repository.onShortcutChanged(MACHINE, renamed));
        assertTrue(repository.onShortcutChanged(renamed, MACHINE, VNC, VNC));
        restart();
        assertRecord(renamedVnc, VALID, "sealed4");
        assertTrue(repository.onShortcutChanged(MACHINE, MACHINE, VNC, ARD));
        assertRecord(original, MISSING, null);
        assertRecord(WEB, VALID, "sealed1");
        assertTrue(save(original, '4'));
        assertTrue(repository.onShortcutChanged(MACHINE, new ConnectionShortcut(ID, "Home", "other", USER)));
        assertCleared();
        assertRecord(original, MISSING, null);
    }

    @Test public void malformedMatchingSlotCannotBeUsedOrSilentlyReplaced() {
        for (String bad : new String[]{"", "malformed", WEB.id(), WEB.id()+":VALID", WEB.id()+":VALID:",
                WEB.id()+":INVALID:opaque", WEB.id()+":NEEDS_UPDATE:", WEB.id()+":VALID:too:many"}) {
            preferences.memory.put(WEB.storageKey(), bad);
            assertEquals(RECOVERY_REQUIRED, repository.status(WEB));
            assertTrue(repository.readCiphertext(WEB) == null);
            assertFalse(repository.markRejected(WEB));
            assertFalse(save(WEB, '1'));
            assertTrue(bad.equals(preferences.memory.get(WEB.storageKey())));
            assertEquals(0, preferences.commits);
        }
    }

    @Test public void changedAuthClearsOnlyMac() {
        saveAll();
        assertRecord(new DesktopCredentialScope(ID, HOST, USER, MAC_LOGIN, ARD), VALID, "sealed2");
        assertRecord(new DesktopCredentialScope(ID, HOST, USER, MAC_LOGIN, VNC), MISSING, null);
        assertTrue(repository.onShortcutChanged(MACHINE, MACHINE, ARD, VNC));
        restart();
        assertRecord(WEB, VALID, "sealed1");
        assertRecord(MAC, MISSING, null);
        assertRecord(OTHER, VALID, "sealed3");
    }

    @Test public void storedRecordsAndDescriptionsExcludeTargetAndSecret() {
        saveAll();
        for (Map.Entry<String, String> entry : preferences.disk.entrySet()) {
            assertTrue(entry.getKey().length() <= 96);
            assertFalse(entry.getKey().contains("private-"));
            assertFalse(entry.getValue().contains("private-"));
        }
        assertFalse(MAC.id().contains("private-"));
        assertFalse(MAC.toString().contains("private-"));
        assertFalse(repository.toString().contains("private-"));
    }

    @Test public void shortcutScopeFactoryExcludesBastions() {
        assertEquals(MAC.id(), DesktopCredentialScope.from(MACHINE, MAC_LOGIN, ARD).id());
        ConnectionShortcut bastion = new ConnectionShortcut(ID, "Gateway", ConnectionShortcut.Type.BASTION, HOST, "");
        assertThrows(IllegalArgumentException.class, () -> DesktopCredentialScope.from(bastion, WEBRTC, ARD));
    }

    @Test public void preferencesShareRecordsAcrossInstancesAndRemoveBothTogether() {
        repository = new DesktopCredentialRepository(RuntimeEnvironment.getApplication(), cipher);
        saveAll();
        assertTrue(repository.markRejected(MAC));
        repository = new DesktopCredentialRepository(RuntimeEnvironment.getApplication(), new TestCipher());
        assertRecord(MAC, NEEDS_UPDATE, "sealed2");
        assertRecord(WEB, VALID, "sealed1");
        assertTrue(repository.onShortcutDeleted(MACHINE));
        repository = new DesktopCredentialRepository(RuntimeEnvironment.getApplication(), new TestCipher());
        assertRecord(WEB, MISSING, null);
        assertRecord(MAC, MISSING, null);
        assertRecord(OTHER, VALID, "sealed3");
    }

    @Test public void throwingCommitRestoresBothRecordsAndReturnsFailure() {
        saveAll();
        preferences.throwOnCommit = true;
        assertFalse(repository.onShortcutDeleted(MACHINE));
        assertRecord(WEB, VALID, "sealed1");
        assertRecord(MAC, VALID, "sealed2");
        restart();
        assertRecord(WEB, VALID, "sealed1");
        assertRecord(MAC, VALID, "sealed2");
        assertRecord(OTHER, VALID, "sealed3");
    }

    @Test public void invalidScopeAndEmptyPasswordsCannotBeSaved() {
        assertThrows(IllegalArgumentException.class, () -> new DesktopCredentialScope("", HOST, USER, WEBRTC));
        assertThrows(IllegalArgumentException.class, () -> new DesktopCredentialScope(ID, " ", USER, MAC_LOGIN));
        assertThrows(IllegalArgumentException.class, () -> new DesktopCredentialScope(ID, HOST, "", MAC_LOGIN));
        assertThrows(IllegalArgumentException.class, () -> new DesktopCredentialScope(ID, HOST, USER, null));
        assertFalse(repository.saveVerified(MAC, new char[0]));
        assertRecord(MAC, MISSING, null);
    }

    // Like SharedPreferences, publish memory changes before reporting a disk failure.
    private static final class MemoryPreferences implements DesktopCredentialRepository.Persistence {
        private final DesktopCredentialRepository.TransactionGuard process =
            new DesktopCredentialRepository.TransactionGuard();

        @Override public DesktopCredentialRepository.TransactionGuard guard() { return process; }

        Map<String, String> disk = new HashMap<>();
        Map<String, String> memory = new HashMap<>();
        boolean throwOnCommit;
        boolean blockRollback;
        int failures;
        int commits;

        @Override public java.util.Set<String> keys() { return memory.keySet(); }
        @Override public String get(String key) { return memory.get(key); }

        @Override public boolean commit(Map<String, String> changes) {
            commits++;
            // Fail only attempts to restore the durable snapshot. An unrelated write
            // would otherwise flush the failed replacement along with its own data.
            if (blockRollback && failures == 0 &&
                changes.entrySet().stream().allMatch(entry ->
                    java.util.Objects.equals(disk.get(entry.getKey()), entry.getValue()))) {
                throw new IllegalStateException();
            }
            changes.forEach((key, value) -> {
                if (value == null) memory.remove(key);
                else memory.put(key, value);
            });
            if (throwOnCommit) throw new IllegalStateException();
            if (failures > 0) {
                failures--;
                return false;
            }
            disk = new HashMap<>(memory);
            return true;
        }
    }

    private static final class TestCipher implements CredentialCipher {
        char[] borrowed;
        boolean fail;

        @Override public String encrypt(DesktopCredentialScope scope, char[] password) throws GeneralSecurityException {
            borrowed = password;
            if (fail) throw new GeneralSecurityException();
            switch (password[password.length - 1]) {
                case '1': return "sealed1";
                case '2': return "sealed2";
                case '3': return "sealed3";
                case '4': return "sealed4";
                default: throw new AssertionError();
            }
        }

        @Override public char[] decrypt(DesktopCredentialScope scope, String ciphertext) {
            throw new AssertionError();
        }
    }

    private boolean lateSave(DesktopCredentialScope scope, DesktopCredentialRepository.Snapshot state)
            throws GeneralSecurityException {
        char[] input = {'4'};
        try { return repository.saveVerified(scope, input, state); }
        finally { Arrays.fill(input, '\0'); }
    }

    @Test public void delayedFirstSaveCannotResurrectDeletedOrChangedHostEvenAfterChangeBack() throws Exception {
        ConnectionShortcut next = new ConnectionShortcut(ID, "Home", "new.local", USER);
        for (boolean deleted : new boolean[]{false, true}) {
            DesktopCredentialRepository otherInstance = new DesktopCredentialRepository(preferences, cipher);
            DesktopCredentialScope vnc = DesktopCredentialScope.from(MACHINE, MAC_LOGIN, VNC);
            DesktopCredentialRepository.Snapshot web = repository.snapshot(WEB);
            DesktopCredentialRepository.Snapshot mac = repository.snapshot(MAC);
            DesktopCredentialRepository.Snapshot independent = repository.snapshot(vnc);
            DesktopCredentialRepository.Snapshot unrelated = repository.snapshot(OTHER);
            if (deleted) assertTrue(otherInstance.onShortcutDeleted(MACHINE));
            else {
                assertTrue(otherInstance.onShortcutChanged(MACHINE, next));
                assertTrue(otherInstance.onShortcutChanged(next, MACHINE));
            }
            assertFalse(lateSave(WEB, web));
            assertFalse(lateSave(MAC, mac));
            assertFalse(lateSave(vnc, independent));
            assertTrue(lateSave(OTHER, unrelated));
        }
    }

    @Test public void usernameEditCancelsOnlyPendingArdAndAuthSwitchInvalidatesEmptyMacSlot() throws Exception {
        DesktopCredentialScope vnc = DesktopCredentialScope.from(MACHINE, MAC_LOGIN, VNC);
        ConnectionShortcut next = new ConnectionShortcut(ID, "Home", HOST, "different");
        DesktopCredentialRepository.Snapshot web = repository.snapshot(WEB);
        DesktopCredentialRepository.Snapshot mac = repository.snapshot(MAC);
        DesktopCredentialRepository.Snapshot independent = repository.snapshot(vnc);
        assertTrue(repository.onShortcutChanged(MACHINE, next));
        assertTrue(repository.onShortcutChanged(next, MACHINE));
        assertFalse(lateSave(MAC, mac));
        assertTrue(lateSave(vnc, independent));
        assertTrue(repository.delete(vnc));
        mac = repository.snapshot(MAC);
        independent = repository.snapshot(vnc);
        assertTrue(repository.onShortcutChanged(MACHINE, MACHINE, ARD, VNC));
        assertFalse(lateSave(MAC, mac));
        assertFalse(lateSave(vnc, independent));
        assertTrue(lateSave(WEB, web));
    }

    @Test public void failedVaultCommitPreventsDeviceKeyResetAndPreservesCredentials() {
        saveAll();
        preferences.failures = 1;
        assertFalse(repository.resetDeviceKey(() -> fail("key reset before durable invalidation")));
        restart();
        assertRecord(MAC, VALID, "sealed2");
        assertRecord(WEB, VALID, "sealed1");
    }

    @Test public void keyDeletionFailureLeavesAllValidRecordsStaleAndRecoveryMarkersIntact() throws Exception {
        saveAll();
        preferences.memory.put("damaged." + MAC.storageKey(), MAC.id());
        DesktopCredentialScope unused = new DesktopCredentialScope("unused", HOST, USER, WEBRTC);
        DesktopCredentialRepository.Snapshot attempt = repository.snapshot(unused);
        boolean[] ran = {false};
        assertFalse(repository.resetDeviceKey(() -> {
            ran[0] = true;
            assertRecord(WEB, NEEDS_UPDATE, "sealed1");
            assertRecord(OTHER, NEEDS_UPDATE, "sealed3");
            throw new IllegalStateException();
        }));
        assertTrue(ran[0]);
        assertFalse(lateSave(unused, attempt));
        restart();
        assertRecord(WEB, NEEDS_UPDATE, "sealed1");
        assertRecord(MAC, RECOVERY_REQUIRED, null);
        assertTrue(preferences.disk.get(MAC.storageKey()).contains(":VALID:"));
        assertRecord(OTHER, NEEDS_UPDATE, "sealed3");
        preferences.memory.put("key.WEBRTC","RESETTING");
        assertTrue(repository.resetDeviceKey(() -> {}));
        restart();
        assertRecord(WEB, RECOVERY_REQUIRED, null);
    }
}
