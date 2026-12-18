package com.termux.app.mobile.desktop.credential;

import android.app.Activity;
import android.app.Application;
import android.app.KeyguardManager;
import android.security.keystore.KeyGenParameterSpec;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.io.File;
import java.security.GeneralSecurityException;
import java.security.Key;
import java.security.KeyStore;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;

import static com.termux.app.mobile.desktop.credential.DesktopCredentialStatus.*;
import static com.termux.app.mobile.desktop.credential.DesktopCredentialType.*;
import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=28, application=Application.class)
public class DesktopCredentialRecoveryTest {
    private final Activity owner = Robolectric.setupActivity(Activity.class);
    private final DesktopCredentialScope web = new DesktopCredentialScope("a","host","a",WEBRTC);
    private final DesktopCredentialScope other = new DesktopCredentialScope("orphan","host","a",WEBRTC);
    private final DesktopCredentialScope mac = new DesktopCredentialScope("a","host","a",MAC_LOGIN);
    private final String id = "0123456789abcdef0123456789abcdef";
    private final String alias = "vghost_desktop_webrtc_v1";
    private final File marker = new File(owner.getNoBackupFilesDir(),alias+".reserved");
    private Store store = new Store();
    private final Provider provider = new Provider();
    private final DesktopCredentialCrypto crypto = new DesktopCredentialCrypto(owner,provider);
    private DesktopCredentialRepository vault = new DesktopCredentialRepository(store,crypto);
    private DesktopCredentialUnlock.Session token;

    @Before public void seed() {
        shadowOf(owner.getSystemService(KeyguardManager.class)).setIsDeviceSecure(true);
        assertTrue(save(web));
        assertTrue(save(other));
        assertTrue(save(mac));
        owner.getSharedPreferences("other",0).edit().putString(web.storageKey(),"keep").commit();
    }

    private boolean save(DesktopCredentialScope scope) {
        return vault.saveVerified(scope,new char[]{'p'});
    }

    private void loseKey() {
        provider.problem = "invalidated";
        assertFalse(save(web));
        assertEquals(DesktopCredentialRepository.Recovery.SHARED_KEY,vault.diagnose(web).recovery);
    }

    private boolean reset() {
        DesktopCredentialUnlock gate = new DesktopCredentialUnlock((host,signal,done)->done.finish(null));
        gate.begin(owner,id,(session,failure)->token=session);
        try { return vault.reset(owner,id,token,vault.diagnose(web)); }
        finally { gate.close(); }
    }

    private void restart() {
        Store fresh = new Store();
        fresh.disk.putAll(store.disk);
        fresh.values.putAll(fresh.disk);
        assertNotSame(store.guard(),fresh.guard());
        store = fresh;
        vault = new DesktopCredentialRepository(store,new DesktopCredentialCrypto(owner,provider));
    }

    @Test public void deviceTokenIsRequiredAndCannotBeReusedForAnotherReset() {
        loseKey();
        assertFalse(vault.reset(owner,id,null,vault.diagnose(web)));
        assertTrue(marker.exists());
        assertTrue(store.values.containsKey(web.storageKey()));
        assertTrue(reset());
        assertFalse(marker.exists());
        assertEquals(2,provider.generations);
        assertEquals(MISSING,vault.status(other));
        assertEquals(MISSING,vault.status(web));
        assertEquals(VALID,vault.status(mac));
        assertEquals("keep",owner.getSharedPreferences("other",0).getString(web.storageKey(),""));
        assertTrue(save(web));
        assertEquals(3,provider.generations);
        loseKey();
        assertFalse(vault.reset(owner,id,token,vault.diagnose(web)));
    }

    @Test public void corruptedCiphertextOnlyRequiresSingleRecordRemoval() throws Exception {
        store.values.put(web.storageKey(),web.id()+":VALID:bad");
        assertThrows(DesktopCredentialCrypto.RecoveryRequiredException.class,
            () -> vault.open(owner,id,web,null,vault.snapshot(web)));
        assertEquals(DesktopCredentialRepository.Recovery.RECORD,vault.diagnose(web).recovery);
        assertFalse(vault.delete(web));
        assertTrue(store.values.containsKey(web.storageKey()));
        assertTrue(reset());
        assertEquals(MISSING,vault.status(web));
        assertEquals(VALID,vault.status(other));
        assertTrue(marker.exists());
        assertTrue(provider.keys.containsKey(alias));
    }

    @Test public void missingKeyAndMarkerCannotSilentlyRekeyOtherStoredCredentials() {
        provider.keys.remove(alias);
        assertTrue(marker.delete());
        DesktopCredentialScope fresh = new DesktopCredentialScope("new","host","a",WEBRTC);
        assertFalse(save(fresh));
        assertEquals(DesktopCredentialRepository.Recovery.NONE,vault.diagnose(other).recovery);
        assertEquals(2, provider.generations);
        assertTrue(store.values.containsKey(other.storageKey()));
    }

    @Test public void nullPrimaryLookupReusesSecretEntryWithoutRegenerating() throws Exception {
        String original = vault.readCiphertext(web);
        provider.problem = "entry";
        try (DesktopCredentialLease lease = vault.open(owner,id,web,null,vault.snapshot(web))) {
            assertNotNull(lease);
        }
        retryAfterRestart(original);
    }

    @Test public void reservedButBothLookupsNullCanRecoverAfterRestart() throws Exception {
        transientFailure("both-null");
    }

    @Test public void finalBlockOutageDoesNotDamageStoredCiphertext() throws Exception {
        vault = new DesktopCredentialRepository(store,new DesktopCredentialCrypto(owner,provider,
            (cipher,input,offset,length)->{throw new javax.crypto.IllegalBlockSizeException();}));
        transientFailure(null);
    }

    @Test public void wrappedProviderFailureCanRecoverAfterRestart() throws Exception {
        transientFailure("wrapped");
    }

    private void transientFailure(String problem) throws Exception {
        String original = vault.readCiphertext(web);
        provider.problem = problem;
        GeneralSecurityException failure = assertThrows(GeneralSecurityException.class,
            () -> vault.open(owner,id,web,null,vault.snapshot(web)));
        assertFalse(failure instanceof DesktopCredentialCrypto.RecoveryRequiredException);
        retryAfterRestart(original);
    }

    private void retryAfterRestart(String original) throws Exception {
        assertEquals(VALID,vault.status(web));
        assertEquals(VALID,vault.status(other));
        assertFalse(store.disk.containsKey("key.WEBRTC"));
        restart();
        assertEquals(VALID,vault.status(web));
        assertEquals(original,vault.readCiphertext(web));
        try (DesktopCredentialLease lease = vault.open(owner,id,web,null,vault.snapshot(web))) {
            assertNotNull(lease);
        }
        assertEquals(2,provider.generations);
        assertEquals(0,provider.deletes);
    }

    @Test public void incompleteResetBlocksFinalCommitEvenWithoutSlot() {
        loseKey();
        provider.failAlias = true;
        assertFalse(reset());
        assertFalse(store.values.containsKey(web.storageKey()));
        com.termux.app.mobile.shortcut.ConnectionShortcut machine =
            new com.termux.app.mobile.shortcut.ConnectionShortcut("a","Mac","host","a");
        com.termux.app.mobile.shortcut.ConnectionShortcutRepository shortcuts =
            new com.termux.app.mobile.shortcut.ConnectionShortcutRepository(owner);
        shortcuts.save(machine);
        assertThrows(IllegalStateException.class,()->vault.commitEdit(shortcuts,machine,
            new com.termux.app.mobile.shortcut.ConnectionShortcut("a","Mac","new","a")));
        assertEquals(machine,shortcuts.selected());
    }

    @Test public void transientFailuresNeverRequireDestructiveRecoveryAndReuseOriginalKey() throws Exception {
        String original = vault.readCiphertext(web);
        for (String failure : new String[]{"provider","io","keystore","reservation"}) {
            if ("reservation".equals(failure)) {
                assertTrue(marker.delete());
                assertTrue(marker.mkdir());
            } else provider.problem = failure;
            GeneralSecurityException problem = assertThrows(GeneralSecurityException.class,
                () -> vault.open(owner,id,web,null,vault.snapshot(web)));
            assertFalse(problem instanceof DesktopCredentialCrypto.RecoveryRequiredException);
            assertEquals(DesktopCredentialRepository.Recovery.NONE,vault.diagnose(web).recovery);
            assertEquals(VALID,vault.status(other));
            if ("reservation".equals(failure)) assertTrue(marker.delete());
            restart();
            try (DesktopCredentialLease lease = vault.open(owner,id,web,null,vault.snapshot(web))) {
                assertNotNull(lease);
            }
            assertEquals(original,vault.readCiphertext(web));
        }
        assertEquals(2,provider.generations);
        assertEquals(0,provider.deletes);
    }

    @Test public void truncatedIndependentSlotRequiresAuthenticationOnHostChange() {
        DesktopCredentialScope independent = new DesktopCredentialScope("a","host","a",MAC_LOGIN,
            DesktopCredentialScope.MacAuth.VNC);
        store.values.put(mac.storageKey(),independent.id());
        assertEquals(RECOVERY_REQUIRED,vault.status(independent));
        assertFalse(vault.onShortcutDeleted(
            new com.termux.app.mobile.shortcut.ConnectionShortcut("a","Mac","host","a")));
        assertEquals(VALID,vault.status(web));
    }

    @Test public void hostCleanupAndDeletionCannotBypassBrokenKey() {
        loseKey();
        com.termux.app.mobile.shortcut.ConnectionShortcut before =
            new com.termux.app.mobile.shortcut.ConnectionShortcut("a","Mac","host","a");
        assertFalse(vault.onShortcutChanged(before,
            new com.termux.app.mobile.shortcut.ConnectionShortcut("a","Mac","new","a")));
        assertFalse(vault.onShortcutDeleted(before));
        assertTrue(store.values.containsKey(web.storageKey()));
        assertEquals(VALID,vault.status(mac));
    }

    @Test public void authExpiryIsRetryableAndDoesNotOfferSharedDestruction() throws Exception {
        provider.expired = true;
        assertThrows(android.security.keystore.UserNotAuthenticatedException.class,
            () -> vault.open(owner,id,web,null,vault.snapshot(web)));
        assertEquals(DesktopCredentialRepository.Recovery.NONE, vault.diagnose(web).recovery);
        assertEquals(VALID,vault.status(other));
    }

    @Test public void failedTombstoneDoesNotDeleteAnything() {
        loseKey();
        store.failAfter = 1;
        assertFalse(reset());
        assertTrue(store.values.containsKey(web.storageKey()));
        assertTrue(store.values.containsKey(other.storageKey()));
        assertTrue(marker.exists());
        assertEquals(0,provider.deletes);
    }

    @Test public void interruptedClearingResumesFromTombstone() {
        loseKey();
        store.failAfter = 2;
        assertFalse(reset());
        assertTrue(store.disk.containsKey(web.storageKey()));
        assertTrue(marker.exists());
        assertBlockedAndResume();
    }

    @Test public void aliasDeletionFailureLeavesReservationUntilAuthenticatedRetry() {
        loseKey();
        provider.failAlias = true;
        assertFalse(reset());
        assertFalse(store.values.containsKey(other.storageKey()));
        assertTrue(marker.exists());
        assertFalse(reset());
        assertTrue(save(mac));
        provider.failAlias = false;
        assertBlockedAndResume();
    }

    @Test public void reservationDeletionFailureCanResume() throws Exception {
        loseKey();
        assertTrue(marker.delete());
        assertTrue(marker.mkdir());
        File obstruction = new File(marker,"child");
        assertTrue(obstruction.createNewFile());
        assertFalse(reset());
        assertFalse(reset());
        assertTrue(save(mac));
        assertTrue(obstruction.delete());
        assertBlockedAndResume();
    }

    @Test public void sameProcessRetryAfterFailedFinalizationNeedsAnotherAuthentication() {
        loseKey();
        store.failAfter = 3;
        assertFalse(reset());
        assertEquals("RESETTING",store.disk.get("key.WEBRTC"));
        assertEquals(RECOVERY_REQUIRED,vault.status(web));
        assertFalse(vault.reset(owner,id,token,vault.diagnose(web)));
        assertTrue(reset());
        restart();
        assertEquals(MISSING,vault.status(web));
        assertEquals(VALID,vault.status(mac));
    }

    @Test public void failureAfterAliasAndMarkerRemovalBlocksRegeneration() {
        loseKey();
        store.failAfter = 3;
        assertFalse(reset());
        assertFalse(marker.exists());
        assertBlockedAndResume();
    }

    @Test public void consecutiveTombstoneFailuresDoNotBlockMac() { consecutiveFailures(1); }

    @Test public void consecutiveClearFailuresDoNotBlockMac() { consecutiveFailures(2); }

    @Test public void consecutiveFinalizationFailuresDoNotBlockMac() { consecutiveFailures(3); }

    private void consecutiveFailures(int step) {
        loseKey();
        store.failAfter = step;
        store.failureCount = 2;
        assertFalse(reset());
        assertEquals(1,store.failureCount);
        assertFalse(vault.recoveryRequired());
        assertEquals(DesktopCredentialRepository.Recovery.SHARED_KEY,vault.diagnose(web).recovery);
        assertEquals(VALID,vault.snapshot(mac).status);
        store.failAfter = step;
        assertFalse(reset());
        assertEquals(0,store.failureCount);
        assertEquals(RECOVERY_REQUIRED,vault.status(web));
        assertTrue(save(mac));
        assertEquals("RESETTING",store.disk.get("key.WEBRTC"));
        assertEquals(RECOVERY_REQUIRED,vault.snapshot(web).status);
        assertBlockedAndResume();
    }

    private void assertBlockedAndResume() {
        restart();
        assertEquals(RECOVERY_REQUIRED,vault.status(web));
        assertEquals(RECOVERY_REQUIRED,vault.snapshot(other).status);
        assertNull(vault.readCiphertext(other));
        assertFalse(vault.delete(web));
        assertFalse(save(other));
        assertTrue(save(mac));
        assertEquals(2,provider.generations);
        assertTrue(reset());
        assertEquals(MISSING,vault.status(web));
        assertEquals(MISSING,vault.status(other));
        assertEquals(VALID,vault.status(mac));
        assertFalse(marker.exists());
    }

    private final class Provider extends DesktopCredentialCrypto.KeystoreKeys {
        final Map<String,SecretKey> keys = new HashMap<>();
        int generations, deletes;
        boolean failAlias, expired;
        Provider() { super(DesktopCredentialRecoveryTest.this.owner); }
        String problem;
        boolean useEntry;
        @Override Key readKey(String name) throws GeneralSecurityException, java.io.IOException {
            String failure = problem;
            problem = null;
            if ("wrapped".equals(failure) || "invalidated".equals(failure)) {
                java.security.UnrecoverableKeyException error = new java.security.UnrecoverableKeyException();
                error.initCause("wrapped".equals(failure) ? new java.security.ProviderException()
                    : new android.security.keystore.KeyPermanentlyInvalidatedException());
                throw error;
            }
            if ("entry".equals(failure)) { useEntry = true; return null; }
            if ("both-null".equals(failure)) return null;
            if ("provider".equals(failure)) throw new java.security.ProviderException();
            if ("io".equals(failure)) throw new java.io.IOException();
            if ("keystore".equals(failure)) throw new java.security.KeyStoreException();
            if (expired) throw new android.security.keystore.UserNotAuthenticatedException();
            return keys.get(name);
        }
        @Override KeyStore.Entry readEntry(String name) {
            if (!useEntry) return null;
            useEntry = false;
            return new KeyStore.SecretKeyEntry(keys.get(name));
        }
        @Override void deleteAlias(String name) throws GeneralSecurityException {
            deletes++;
            if (failAlias) throw new GeneralSecurityException();
            keys.remove(name);
        }
        @Override SecretKey generate(KeyGenParameterSpec spec) {
            generations++;
            SecretKey key = new SecretKeySpec(new byte[32],"AES");
            keys.put(spec.getKeystoreAlias(),key);
            return key;
        }
    }

    private static final class Store implements DesktopCredentialRepository.Persistence {
        final Map<String,String> values = new HashMap<>();
        final Map<String,String> disk = new HashMap<>();
        final DesktopCredentialRepository.TransactionGuard guard = new DesktopCredentialRepository.TransactionGuard();
        int failAfter, failureCount = 1;
        @Override public DesktopCredentialRepository.TransactionGuard guard() { return guard; }
        @Override public Set<String> keys() { return values.keySet(); }
        @Override public String get(String key) { return values.get(key); }
        @Override public boolean commit(Map<String,String> changes) {
            changes.forEach((key,value)->{
                if (value==null) values.remove(key); else values.put(key,value);
            });
            if (failAfter > 0 && --failAfter == 0 && failureCount > 0) {
                if (--failureCount > 0) failAfter = 1;
                return false;
            }
            disk.clear();
            disk.putAll(values);
            return true;
        }
    }

    @Test public void singleRecordResetRevokesRequestBeforeItTakesTheWorkerSnapshot() {
        store.values.put(web.storageKey(),web.id() + ":broken");
        java.util.Queue<Runnable> work = new java.util.ArrayDeque<>();
        DesktopCredentialController controller = new DesktopCredentialController(owner, vault, new DesktopCredentialUnlock(),
            work::add, failure -> fail("unexpected write"));
        java.util.List<DesktopCredentialController.Failure> results = new java.util.ArrayList<>();
        controller.request(web, id, (status, entry) -> fail("reset preceded snapshot"),
            (lease, save, failure) -> results.add(failure));
        assertTrue(reset());
        work.remove().run();
        assertEquals(java.util.List.of(DesktopCredentialController.Failure.CANCELLED), results);
    }
}
