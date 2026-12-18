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
    private final Store store = new Store();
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
        provider.keys.remove(alias);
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
        vault = new DesktopCredentialRepository(store,crypto);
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
        assertEquals(DesktopCredentialRepository.Recovery.SHARED_KEY,vault.diagnose(other).recovery);
        assertEquals(2, provider.generations);
        assertTrue(store.values.containsKey(other.storageKey()));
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
        assertTrue(store.values.containsKey(web.storageKey()));
        assertTrue(marker.exists());
        assertBlockedAndResume();
    }

    @Test public void aliasDeletionFailureLeavesReservationUntilAuthenticatedRetry() {
        loseKey();
        provider.failAlias = true;
        assertFalse(reset());
        assertFalse(store.values.containsKey(other.storageKey()));
        assertTrue(marker.exists());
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
        assertTrue(obstruction.delete());
        assertBlockedAndResume();
    }

    @Test public void failureAfterAliasAndMarkerRemovalBlocksRegeneration() {
        loseKey();
        store.failAfter = 3;
        assertFalse(reset());
        assertFalse(marker.exists());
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
        @Override Key readKey(String name) throws GeneralSecurityException {
            if (expired) throw new android.security.keystore.UserNotAuthenticatedException();
            return keys.get(name);
        }
        @Override KeyStore.Entry readEntry(String name) { return null; }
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
        int failAfter;
        @Override public Set<String> keys() { return values.keySet(); }
        @Override public String get(String key) { return values.get(key); }
        @Override public boolean commit(Map<String,String> changes) {
            changes.forEach((key,value)->{
                if (value==null) values.remove(key); else values.put(key,value);
            });
            return --failAfter != 0;
        }
    }
}
