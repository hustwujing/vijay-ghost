package com.termux.app.mobile.desktop.credential;

import android.app.Activity;
import com.termux.app.mobile.shortcut.ConnectionShortcut;
import android.app.KeyguardManager;
import android.security.keystore.UserNotAuthenticatedException;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.security.GeneralSecurityException;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;

import static com.termux.app.mobile.desktop.credential.DesktopCredentialController.Failure;
import static com.termux.app.mobile.desktop.credential.DesktopCredentialStatus.*;
import static com.termux.app.mobile.desktop.credential.DesktopCredentialType.*;
import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28, application = android.app.Application.class)
public class DesktopCredentialControllerTest {
    private static final String SESSION = "0123456789abcdef0123456789abcdef";
    private static final DesktopCredentialScope WEB = new DesktopCredentialScope("home", "host", "user", WEBRTC);
    private static final DesktopCredentialScope ARD = new DesktopCredentialScope("home", "host", "user", MAC_LOGIN);
    private static final DesktopCredentialScope VNC = new DesktopCredentialScope("home", "host", "user", MAC_LOGIN,
        DesktopCredentialScope.MacAuth.VNC);
    private final Activity owner = Robolectric.setupActivity(Activity.class);
    private final Store store = new Store();
    private final Cipher cipher = new Cipher();
    private final DesktopCredentialRepository vault = new DesktopCredentialRepository(store, cipher);
    private DesktopCredentialController controller;
    private DesktopCredentialController.Entry entry;
    private DesktopCredentialLease lease;
    private DesktopCredentialUnlock.Completion unlock;
    private Failure problem;
    private boolean update, save;
    private int prompts, calls;

    @Before public void setUp() {
        shadowOf(owner.getSystemService(KeyguardManager.class)).setIsDeviceSecure(true);
    }

    private void request(DesktopCredentialScope scope) {
        lease = null;
        entry = null;
        problem = null;
        unlock = null;
        controller = new DesktopCredentialController(owner, vault,
            new DesktopCredentialUnlock((prompt, signal, done) -> unlock = done),
            Runnable::run, failure -> problem = failure);
        controller.request(scope, SESSION, (stale, submit) -> {
            prompts++;
            entry = submit;
            update = stale == NEEDS_UPDATE;
        }, (credential, requested, failure) -> {
            calls++;
            lease = credential;
            save = requested;
            problem = failure;
        });
    }

    private void seed(DesktopCredentialScope scope) {
        char[] password = {'a'};
        try { assertTrue(vault.saveVerified(scope, password)); }
        finally { Arrays.fill(password, '\0'); }
    }

    private void assertWiped(char[] chars) {
        assertTrue(Arrays.equals(new char[chars.length], chars));
    }

    @Test public void savedDesktopAutoUsesWithoutPhoneAuthAndSuccessDoesNotRewrite() {
        seed(WEB);
        request(WEB);
        assertNull(unlock);
        assertNull(entry);
        assertNotNull(lease);
        char[] copy = lease.copy();
        try { assertTrue(copy.length == 1 && copy[0] == 'a'); }
        finally { Arrays.fill(copy, '\0'); }
        controller.authenticationSucceeded(WEB, lease, true);
        assertWiped(cipher.decrypted);
        assertEquals(VALID, vault.status(WEB));
        assertEquals(1, store.commits);
    }

    @Test public void explicitRejectionAndFailedReplacementKeepOriginalUntilVerified() {
        seed(WEB);
        String original = vault.readCiphertext(WEB);
        request(WEB);
        controller.authenticationRejected(WEB, lease);
        assertEquals(NEEDS_UPDATE, vault.status(WEB));
        assertWiped(cipher.decrypted);
        assertEquals(0, prompts);
        assertEquals(1, calls);

        request(WEB);
        assertTrue(update);
        char[] bad = {'b'};
        entry.submit(bad, true);
        assertTrue(save);
        controller.authenticationRejected(WEB, lease);
        assertWiped(bad);
        assertEquals(NEEDS_UPDATE, vault.status(WEB));
        assertTrue(original.equals(vault.readCiphertext(WEB)));
        assertEquals(1, prompts);
        assertEquals(2, calls);

        request(WEB);
        char[] replacement = {'c'};
        entry.submit(replacement, true);
        assertTrue(original.equals(vault.readCiphertext(WEB)));
        controller.authenticationSucceeded(WEB, lease, save);
        assertWiped(replacement);
        assertWiped(cipher.borrowed);
        assertFalse(original.equals(vault.readCiphertext(WEB)));
        assertEquals(VALID, vault.status(WEB));
        assertEquals(3, store.commits);
    }

    @Test public void explicitUpdateKeepsValidRecordUntilVerifiedThenOverwrites() {
        seed(WEB);
        String original = vault.readCiphertext(WEB);
        controller = new DesktopCredentialController(owner,vault,new DesktopCredentialUnlock(),Runnable::run,
            failure -> fail("Unexpected failure"));
        controller.request(WEB,SESSION,true,(updating,submit)->{
            assertEquals(VALID,updating);
            submit.submit(new char[]{'r'},true);
        },(credential,requested,failure)->{
            assertNull(failure);
            assertTrue(requested);
            lease = credential;
        });
        assertNotNull(lease);
        assertEquals(original,vault.readCiphertext(WEB));
        controller.authenticationSucceeded(WEB,lease,true);
        assertNotEquals(original,vault.readCiphertext(WEB));
        assertEquals(VALID,vault.status(WEB));
    }

    @Test public void cancellationAndOptOutDiscardUnverifiedOrOneTimeValues() {
        request(WEB);
        assertFalse(update);
        char[] manual = {'a'};
        entry.submit(manual, false);
        controller.authenticationSucceeded(WEB, lease, true);
        assertWiped(manual);
        assertEquals(MISSING, vault.status(WEB));

        seed(WEB);
        vault.markRejected(WEB);
        request(WEB);
        entry.submit(null, false);
        assertEquals(Failure.CANCELLED, problem);
        assertNull(lease);
        request(WEB);
        char[] pending = {'b'};
        entry.submit(pending, true);
        controller.close();
        assertWiped(pending);
        char[] late = {'c'};
        entry.submit(late, true);
        assertWiped(late);
        assertEquals(NEEDS_UPDATE, vault.status(WEB));
        assertEquals(2, store.commits);
    }

    @Test public void resultAfterFinishCannotPersistAnAbandonedReplacement() {
        seed(WEB);
        vault.markRejected(WEB);
        request(WEB);
        char[] abandoned = {'x'};
        entry.submit(abandoned, true);
        owner.finish();
        controller.authenticationSucceeded(WEB, lease, save);
        assertWiped(abandoned);
        assertEquals(NEEDS_UPDATE, vault.status(WEB));
    }

    @Test public void deletingWhilePhonePromptIsOpenPreventsReadAndUse() {
        seed(ARD);
        request(ARD);
        assertTrue(vault.delete(ARD));
        unlock.finish(null);
        assertNull(lease);
        assertNull(cipher.decrypted);
        assertEquals(Failure.CANCELLED, problem);
    }

    @Test public void ignoringOrLosingAnAttemptDoesNotReleaseOrRetainDecryptedData() {
        seed(WEB);
        cipher.duringDecrypt = () -> controller.close();
        request(WEB);
        assertWiped(cipher.decrypted);
        assertNull(lease);
        assertEquals(0, calls);
        assertEquals(VALID, vault.status(WEB));
    }

    @Test public void changedWhileDecryptingWipesAndSuppressesStaleResult() {
        seed(WEB);
        cipher.duringDecrypt = () -> vault.markRejected(WEB);
        request(WEB);
        assertWiped(cipher.decrypted);
        assertNull(lease);
        assertEquals(Failure.CANCELLED, problem);
        assertEquals(NEEDS_UPDATE, vault.status(WEB));
    }

    @Test public void savedMacRequiresCurrentSessionUnlockAndDoesNotCrossSchemes() {
        seed(ARD);
        request(VNC);
        assertNotNull(entry);
        assertNull(unlock);
        controller.close();
        request(ARD);
        assertNull(lease);
        assertNull(cipher.decrypted);
        unlock.finish(DesktopCredentialUnlock.Failure.CANCELLED);
        assertEquals(Failure.CANCELLED, problem);
        assertNull(cipher.decrypted);
        assertEquals(VALID, vault.status(ARD));
        request(ARD);
        unlock.finish(null);
        assertNotNull(lease);
        controller.authenticationRejected(VNC, lease);
        assertEquals(VALID, vault.status(ARD));
        controller.authenticationRejected(ARD, lease);
        assertEquals(NEEDS_UPDATE, vault.status(ARD));
        assertWiped(cipher.decrypted);
    }

    @Test public void savingManualMacRequiresUnlockAndExplicitSuccess() {
        request(VNC);
        char[] candidate = {'x'};
        entry.submit(candidate, true);
        assertNull(lease);
        unlock.finish(DesktopCredentialUnlock.Failure.CANCELLED);
        assertWiped(candidate);
        assertEquals(Failure.CANCELLED, problem);
        assertEquals(MISSING, vault.status(VNC));
        request(VNC);
        entry.submit(new char[]{'x'}, true);
        unlock.finish(null);
        assertNotNull(lease);
        assertEquals(MISSING, vault.status(VNC));
        controller.authenticationSucceeded(VNC, lease, save);
        assertEquals(VALID, vault.status(VNC));
    }

    @Test public void insecureDeviceAllowsOneTimeMacEntryOnly() {
        shadowOf(owner.getSystemService(KeyguardManager.class)).setIsDeviceSecure(false);
        request(ARD);
        char[] candidate = {'x'};
        entry.submit(candidate, false);
        assertNotNull(lease);
        assertNull(unlock);
        controller.authenticationSucceeded(ARD, lease, save);
        assertWiped(candidate);
        assertEquals(MISSING, vault.status(ARD));
        seed(ARD);
        request(ARD);
        assertEquals(Failure.INSECURE_DEVICE, problem);
        assertNull(lease);
        assertNull(cipher.decrypted);
        assertEquals(VALID, vault.status(ARD));
    }

    @Test public void corruptStoredRecordReportsRecoveryAndNeverPromptsOrMutates() {
        for (DesktopCredentialScope scope : new DesktopCredentialScope[]{WEB, ARD, VNC}) {
            for (String bad : new String[]{"", scope.id()+":VALID:", scope.id()+":BROKEN:opaque"}) {
                store.values.put(scope.storageKey(), bad);
                request(scope);
                assertEquals(Failure.RECOVERY, problem);
                assertNull(entry);
                assertNull(unlock);
                assertNull(lease);
                assertTrue(bad.equals(store.values.get(scope.storageKey())));
            }
        }
        assertEquals(0, store.commits);
    }

    @Test public void recoveryAndExpiredAuthenticationAreReportedWithoutDeleting() {
        seed(WEB);
        cipher.failure = new DesktopCredentialCrypto.RecoveryRequiredException();
        request(WEB);
        assertEquals(Failure.RECOVERY, problem);
        assertNull(lease);
        assertEquals(VALID, vault.status(WEB));
        cipher.failure = new UserNotAuthenticatedException();
        request(WEB);
        assertEquals(Failure.EXPIRED, problem);
        assertNull(lease);
        cipher.failure = null;
        store.fail = true;
        assertFalse(vault.markRejected(WEB));
        request(WEB);
        assertEquals(Failure.STORAGE, problem);
        assertNull(lease);
        assertEquals(VALID, vault.status(WEB));
    }

    @Test public void encryptionRecoveryOnVerifiedReplacementPreservesStaleValue() {
        seed(WEB);
        vault.markRejected(WEB);
        request(WEB);
        char[] candidate = {'b'};
        entry.submit(candidate, true);
        cipher.failure = new DesktopCredentialCrypto.RecoveryRequiredException();
        controller.authenticationSucceeded(WEB, lease, save);
        assertWiped(candidate);
        assertEquals(Failure.RECOVERY, problem);
        assertEquals(NEEDS_UPDATE, vault.status(WEB));
    }

    @Test public void lateResultsCannotChangeANewerRecord() {
        seed(WEB);
        request(WEB);
        seed(WEB);
        controller.authenticationRejected(WEB, lease);
        assertEquals(VALID, vault.status(WEB));
        vault.markRejected(WEB);
        request(WEB);
        entry.submit(new char[]{'x'}, true);
        vault.delete(WEB);
        controller.authenticationSucceeded(WEB, lease, save);
        assertEquals(MISSING, vault.status(WEB));
    }

    private static final class Store implements DesktopCredentialRepository.Persistence {
        final DesktopCredentialRepository.TransactionGuard guard = new DesktopCredentialRepository.TransactionGuard();
        final Map<String, String> values = new HashMap<>();
        int commits;
        boolean fail;
        @Override public DesktopCredentialRepository.TransactionGuard guard() { return guard; }
        @Override public java.util.Set<String> keys() { return values.keySet(); }
        @Override public String get(String key) { return values.get(key); }
        @Override public boolean commit(Map<String, String> changes) {
            commits++;
            values.putAll(changes);
            return !fail;
        }
    }

    private static final class Cipher implements CredentialCipher {
        Runnable duringDecrypt;
        int writes;
        char[] borrowed, decrypted;
        GeneralSecurityException failure;
        @Override public String encrypt(DesktopCredentialScope scope, char[] password) throws GeneralSecurityException {
            borrowed = password;
            if (failure != null) throw failure;
            return "sealed" + ++writes;
        }
        @Override public char[] decrypt(DesktopCredentialScope scope, String ciphertext) throws GeneralSecurityException {
            if (failure != null) throw failure;
            decrypted = new char[]{'a'};
            if (duringDecrypt != null) duringDecrypt.run();
            return decrypted;
        }
    }

    private Runnable queueWebDecryption() {
        seed(WEB);
        java.util.Queue<Runnable> tasks = new java.util.ArrayDeque<>();
        controller = new DesktopCredentialController(owner,vault,new DesktopCredentialUnlock(),
            tasks::add, failure -> problem = failure);
        controller.request(WEB,SESSION,(status,entry) -> fail("unexpected prompt"),(value,save,failure) -> {
            calls++;
            lease = value;
            problem = failure;
        });
        tasks.remove().run();
        return tasks.remove();
    }

    @Test public void cancellingBeforeQueuedDecryptionSkipsKeystore() {
        Runnable open = queueWebDecryption();
        controller.close();
        open.run();
        assertTrue(cipher.decrypted == null);
        assertEquals(0,calls);
    }

    @Test public void cancellingAfterWorkerDecryptWipesBeforeMainQueueDelivery() throws Exception {
        Thread worker = new Thread(queueWebDecryption());
        worker.start();
        worker.join(5000);
        assertTrue(cipher.decrypted != null);
        controller.close();
        assertWiped(cipher.decrypted);
        shadowOf(android.os.Looper.getMainLooper()).idle();
        assertEquals(0,calls);
    }

    @Test public void phoneResetBetweenDecryptionAndDeliveryPreventsAutomaticUse() throws Exception {
        Thread worker = new Thread(queueWebDecryption());
        worker.start();
        worker.join(5000);
        assertTrue(cipher.decrypted != null);
        assertTrue(vault.resetDeviceKey(() -> {}));
        shadowOf(android.os.Looper.getMainLooper()).idle();
        assertTrue(lease == null);
        assertWiped(cipher.decrypted);
        assertEquals(Failure.CANCELLED,problem);
        request(WEB);
        assertNotNull(entry);
        assertTrue(update);
    }

    private final ConnectionShortcut machine = new ConnectionShortcut("home", "Home", "host", "user");
    private final ConnectionShortcut edited = new ConnectionShortcut("home", "Home", "new", "user");

    @Test public void queuedFirstSaveCannotCrossMachineChangeOrResetEvenWhenSlotWasEmpty() {
        for (DesktopCredentialScope scope : new DesktopCredentialScope[]{WEB, ARD, VNC}) {
            for (String operation : new String[]{"edit", "delete", "reset"}) {
                java.util.Queue<Runnable> work = new java.util.ArrayDeque<>();
                controller = new DesktopCredentialController(owner, vault, new DesktopCredentialUnlock(),
                    work::add, failure -> fail("write"));
                problem = null;
                controller.request(scope, SESSION, (status, submit) -> prompts++, (value, save, failure) -> {
                    assertNull(value);
                    problem = failure;
                });
                DesktopCredentialRepository other = new DesktopCredentialRepository(store, cipher);
                if (operation.equals("edit")) {
                    assertTrue(other.onShortcutChanged(machine, edited));
                    assertTrue(other.onShortcutChanged(edited, machine));
                } else if (operation.equals("delete")) assertTrue(other.onShortcutDeleted(machine));
                else assertTrue(other.resetDeviceKey(() -> {}));
                work.remove().run();
                assertEquals(0, prompts);
                assertEquals(Failure.CANCELLED, problem);
                assertEquals(MISSING, vault.status(scope));
            }
        }
    }

    @Test public void unrelatedMachineAndUsernameChangesLeaveIndependentAttemptsUsable() {
        DesktopCredentialRepository other = new DesktopCredentialRepository(store, cipher);
        for (DesktopCredentialScope scope : new DesktopCredentialScope[]{WEB, VNC}) {
            request(scope);
            char[] typed = {'x'};
            entry.submit(typed, false);
            assertTrue(other.onShortcutDeleted(new ConnectionShortcut("else", "Else", "host", "user")));
            assertTrue(other.onShortcutChanged(machine, new ConnectionShortcut("home", "Home", "host", "other")));
            char[] copy = lease.copy();
            assertArrayEquals(new char[]{'x'}, copy);
            Arrays.fill(copy, '\0');
            controller.close();
            assertWiped(typed);
        }
    }

    @Test public void deliveredSavedAndManualLeasesRevokeAcrossRepositoryInstances() {
        DesktopCredentialRepository other = new DesktopCredentialRepository(store, cipher);
        for (DesktopCredentialScope scope : new DesktopCredentialScope[]{WEB, ARD, VNC}) {
            for (boolean saved : new boolean[]{false, true}) {
                for (boolean edit : new boolean[]{false, true}) {
                    if (saved) seed(scope);
                    request(scope);
                    char[] typed = {'x'};
                    if (!saved) entry.submit(typed, false);
                    if (unlock != null) unlock.finish(null);
                    assertNotNull(lease);
                    if (edit) assertTrue(other.onShortcutChanged(machine, edited));
                    else assertTrue(other.resetDeviceKey(() -> {}));
                    assertThrows(IllegalStateException.class, lease::copy);
                    assertWiped(saved ? cipher.decrypted : typed);
                    controller.close();
                    assertTrue(other.delete(scope));
                }
            }
        }
    }

    @Test public void changedSlotWhileWaitingForUiCancelsDecryptedDelivery() throws Exception {
        Thread worker = new Thread(queueWebDecryption());
        worker.start();
        worker.join(5000);
        seed(WEB);
        shadowOf(android.os.Looper.getMainLooper()).idle();
        assertNull(lease);
        assertWiped(cipher.decrypted);
        assertEquals(Failure.CANCELLED, problem);
    }

    @Test public void confirmedPhoneKeyResetRevokesImmediatelyEvenWithBlockedWorker() throws Exception {
        seed(WEB);
        request(WEB);
        java.util.concurrent.CountDownLatch blocked = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.CountDownLatch done = new java.util.concurrent.CountDownLatch(1);
        DesktopCredentialController.IO.execute(() -> {
            try { blocked.await(5, java.util.concurrent.TimeUnit.SECONDS); }
            catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
        });
        try {
            new DesktopCredentialRepository(store, cipher).resetDeviceKeyAsync(() -> {}, ok -> done.countDown());
            assertThrows(IllegalStateException.class, lease::copy);
            assertWiped(cipher.decrypted);
        } finally { blocked.countDown(); }
        assertTrue(done.await(5, java.util.concurrent.TimeUnit.SECONDS));
        assertEquals(NEEDS_UPDATE, vault.status(WEB));
        controller.close();
    }
}
