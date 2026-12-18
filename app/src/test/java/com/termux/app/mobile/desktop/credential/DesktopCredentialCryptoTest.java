package com.termux.app.mobile.desktop.credential;

import android.app.Application;
import android.app.KeyguardManager;
import android.content.Context;
import android.os.Build;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyPermanentlyInvalidatedException;
import android.security.keystore.KeyProperties;
import android.security.keystore.UserNotAuthenticatedException;
import android.util.Base64;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.Key;
import java.security.KeyStore;
import java.security.KeyStoreException;
import java.security.ProviderException;
import java.util.Arrays;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

import static com.termux.app.mobile.desktop.credential.DesktopCredentialType.*;
import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28, application = Application.class)
public class DesktopCredentialCryptoTest {
    private static final DesktopCredentialScope WEB = new DesktopCredentialScope("home", "host", "a", WEBRTC);
    private static final DesktopCredentialScope MAC = new DesktopCredentialScope("home", "host", "a", MAC_LOGIN);
    private final Context context = RuntimeEnvironment.getApplication();
    private final KeyguardManager lock = context.getSystemService(KeyguardManager.class);
    private SecretKey key;
    private KeyGenParameterSpec request;
    private DesktopCredentialCrypto crypto;

    @Before public void setUp() throws Exception {
        shadowOf(lock).setIsDeviceSecure(true);
        // Use the same AES key across aliases so cross-type replay tests depend on AAD.
        key = KeyGenerator.getInstance("AES").generateKey();
        crypto = new DesktopCredentialCrypto(context, (spec, create) -> {
            request = spec;
            if (key == null && create) fail("Decryption must never replace a missing key");
            return key;
        });
    }

    @Test @Config(sdk = {24, 28, 33})
    public void onlyMacRequestsAnAuthenticationBoundKey() throws Exception {
        char[] password = {'p'};
        crypto.encrypt(WEB, password);
        assertEquals("vghost_desktop_webrtc_v1", request.getKeystoreAlias());
        assertFalse(request.isUserAuthenticationRequired());
        crypto.encrypt(MAC, password);
        assertEquals("vghost_desktop_mac_login_v1", request.getKeystoreAlias());
        assertTrue(request.isUserAuthenticationRequired());
        assertTrue(request.isRandomizedEncryptionRequired());
        assertEquals(60, request.getUserAuthenticationValidityDurationSeconds());
        if (Build.VERSION.SDK_INT >= 30) {
            assertEquals(KeyProperties.AUTH_BIOMETRIC_STRONG | KeyProperties.AUTH_DEVICE_CREDENTIAL,
                request.getUserAuthenticationType());
        }
    }

    @Test public void usesFreshTwelveByteIvAndScopeIdAsAssociatedData() throws Exception {
        char[] password = {'p', '密', '\u0000', '\ud83d', '\udd10'};
        char[] original = password.clone();
        String envelope = crypto.encrypt(MAC, password);
        String next = crypto.encrypt(MAC, password);
        assertArrayEquals(original, password);
        assertTrue(envelope.startsWith("v1."));
        byte[] frame = Base64.decode(envelope.substring(3), Base64.NO_WRAP);
        byte[] second = Base64.decode(next.substring(3), Base64.NO_WRAP);
        assertFalse(Arrays.equals(Arrays.copyOf(frame, 12), Arrays.copyOf(second, 12)));

        Cipher independent = Cipher.getInstance("AES/GCM/NoPadding");
        independent.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(128, frame, 0, 12));
        independent.updateAAD(MAC.id().getBytes(StandardCharsets.UTF_8));
        assertArrayEquals("p密\u0000🔐".getBytes(StandardCharsets.UTF_8),
            independent.doFinal(frame, 12, frame.length - 12));
        assertArrayEquals(original, crypto.decrypt(MAC, envelope));
        assertArrayEquals(original, crypto.decrypt(WEB, crypto.encrypt(WEB, password)));
    }

    @Test public void scopeReplayAndMalformedCiphertextNeedRecoveryWithoutReturningPartialText() throws Exception {
        String envelope = crypto.encrypt(MAC, new char[] {'p'});
        DesktopCredentialScope other = new DesktopCredentialScope("home", "host", "b", MAC_LOGIN);
        assertRecovery(other, envelope);
        assertRecovery(WEB, envelope);
        byte[] frame = Base64.decode(envelope.substring(3), Base64.NO_WRAP);
        frame[frame.length - 1] ^= 1;
        for (String malformed : new String[] { null, "", "v1.", "v1.AA==", "v2." + envelope.substring(3),
            "v1." + Base64.encodeToString(frame, Base64.NO_WRAP), envelope + "!", envelope + "\n",
            "v1." + new String(new char[20_000]).replace('\0', 'a') }) {
            assertRecovery(MAC, malformed);
        }
    }

    @Test public void acceptsAtMost4096Utf8BytesAndNeverReplacesMalformedUnicode() throws Exception {
        char[] max = new char[4096];
        assertArrayEquals(max, crypto.decrypt(MAC, crypto.encrypt(MAC, max)));
        max[4095] = '密';
        for (char[] invalid : new char[][] {max, new char[0], new char[] {'p', '\ud800'}}) {
            assertThrows(GeneralSecurityException.class, () -> crypto.encrypt(MAC, invalid));
        }
    }

    @Test public void insecureDeviceRefusesMacUseAndPreservesSavedRecordWhileWebStillWorks() throws Exception {
        DesktopCredentialRepository repository = new DesktopCredentialRepository(context, crypto);
        assertTrue(repository.saveVerified(MAC, new char[] {'p'}));
        String envelope = repository.readCiphertext(MAC);
        shadowOf(lock).setIsDeviceSecure(false);
        assertFalse(repository.saveVerified(MAC, new char[] {'x'}));
        assertEquals(envelope, repository.readCiphertext(MAC));
        assertThrows(DesktopCredentialCrypto.InsecureDeviceException.class, () -> crypto.decrypt(MAC, envelope));
        assertArrayEquals(new char[] {'a'}, crypto.decrypt(WEB, crypto.encrypt(WEB, new char[] {'a'})));
    }

    @Test public void lostAndInvalidatedKeysRequireRecoveryButAuthExpiryCanBeRetried() throws Exception {
        DesktopCredentialRepository repository = new DesktopCredentialRepository(context, crypto);
        assertTrue(repository.saveVerified(MAC, new char[] {'p'}));
        String envelope = repository.readCiphertext(MAC);
        key = null;
        assertUnavailableRead(envelope);
        crypto = new DesktopCredentialCrypto(context, (spec, create) -> {
            throw new KeyPermanentlyInvalidatedException();
        });
        assertRecovery(MAC, envelope);
        assertThrows(DesktopCredentialCrypto.RecoveryRequiredException.class,
            () -> crypto.encrypt(MAC, new char[] {'x'}));
        crypto = new DesktopCredentialCrypto(context, (spec, create) -> {
            throw new UserNotAuthenticatedException();
        });
        assertThrows(UserNotAuthenticatedException.class, () -> crypto.decrypt(MAC, envelope));
        assertEquals(envelope, repository.readCiphertext(MAC));
        assertEquals(DesktopCredentialStatus.VALID, repository.status(MAC));
    }

    @Test public void lookupErrorsAndEntryFallbackNeverAuthorizeGeneration() throws Exception {
        Store store = new Store();
        crypto = new DesktopCredentialCrypto(context, store);
        store.lookupFailure = new KeyPermanentlyInvalidatedException();
        assertSaveNeedsRecovery();
        store.lookupFailure = new KeyStoreException();
        assertUnavailable();
        store.lookupFailure = null;
        store.metadataFailure = new ProviderException();
        assertUnavailable();
        store.metadataFailure = null;
        store.conflict = new KeyStore.SecretKeyEntry(key);
        assertNotNull(crypto.encrypt(MAC,new char[]{'x'}));
        assertEquals(0, store.generations.get());
    }

    @Test public void wrongKeyTypeAndMissedDecryptionLookupCannotClaimAnAlias() throws Exception {
        String envelope = crypto.encrypt(MAC, new char[] {'p'});
        Store store = new Store();
        crypto = new DesktopCredentialCrypto(context, store);
        assertUnavailableRead(envelope);
        store.lookupFailure = new KeyStoreException();
        assertUnavailableRead(envelope);
        store.lookupFailure = null;
        store.stored = new SecretKeySpec(new byte[32], "HmacSHA256");
        assertSaveNeedsRecovery();
        assertEquals(0, store.generations.get());
    }

    @Test public void confirmedAbsenceAllowsOneCreationAndMissingReservedKeyFailsClosed() throws Exception {
        Store store = new Store();
        crypto = new DesktopCredentialCrypto(context, store);
        String envelope = crypto.encrypt(MAC, new char[] {'p'});
        assertArrayEquals(new char[] {'p'}, crypto.decrypt(MAC, envelope));
        assertEquals(1, store.generations.get());

        // Even a fresh crypto instance must reject a provider silently reporting an empty store.
        Store restarted = new Store();
        crypto = new DesktopCredentialCrypto(context, restarted);
        assertUnavailable();
        assertUnavailableRead(envelope);
        assertEquals(0, restarted.generations.get());
        assertNotNull(crypto.encrypt(WEB, new char[] {'a'}));
        assertEquals(1, restarted.generations.get());
    }

    @Test public void existingKeyWithoutAMarkerIsProtectedOnFirstRead() throws Exception {
        String envelope = crypto.encrypt(MAC, new char[] {'p'});
        Store store = new Store();
        store.stored = key;
        crypto = new DesktopCredentialCrypto(context, store);
        assertArrayEquals(new char[] {'p'}, crypto.decrypt(MAC, envelope));
        store.stored = null;
        assertUnavailable();
        assertEquals(0, store.generations.get());
    }

    @Test public void unusableReservationPreventsGenerationAndUseOfAnUntrackedKey() {
        File invalid = new File(context.getNoBackupFilesDir(), "vghost_desktop_mac_login_v1.reserved");
        assertTrue(invalid.mkdir());
        Store store = new Store();
        crypto = new DesktopCredentialCrypto(context, store);
        assertUnavailable();
        store.stored = key;
        assertUnavailable();
        assertEquals(0, store.generations.get());
    }

    @Test public void failedGenerationLeavesTheReservationIntactAcrossRestarts() {
        Store store = new Store();
        store.generationFailure = new ProviderException();
        crypto = new DesktopCredentialCrypto(context, store);
        assertUnavailable();
        assertEquals(1, store.generations.get());
        Store restarted = new Store();
        crypto = new DesktopCredentialCrypto(context, restarted);
        assertUnavailable();
        assertEquals(0, restarted.generations.get());
    }

    @Test public void concurrentFirstWritersGenerateOnlyOneKey() throws Exception {
        Store store = new Store();
        DesktopCredentialCrypto first = new DesktopCredentialCrypto(context, store);
        DesktopCredentialCrypto second = new DesktopCredentialCrypto(context, store);
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService threads = Executors.newFixedThreadPool(2);
        try {
            Future<String> a = threads.submit(() -> {
                start.await();
                return first.encrypt(WEB, new char[] {'a'});
            });
            Future<String> b = threads.submit(() -> {
                start.await();
                return second.encrypt(WEB, new char[] {'b'});
            });
            start.countDown();
            assertArrayEquals(new char[] {'a'}, second.decrypt(WEB, a.get(5, TimeUnit.SECONDS)));
            assertArrayEquals(new char[] {'b'}, first.decrypt(WEB, b.get(5, TimeUnit.SECONDS)));
            assertEquals(1, store.generations.get());
        } finally {
            threads.shutdownNow();
        }
    }

    private void assertUnavailable() {
        GeneralSecurityException error = assertThrows(GeneralSecurityException.class,
            () -> crypto.encrypt(MAC,new char[]{'x'}));
        assertFalse(error instanceof DesktopCredentialCrypto.RecoveryRequiredException);
    }

    private void assertUnavailableRead(String envelope) {
        GeneralSecurityException error = assertThrows(GeneralSecurityException.class,
            () -> crypto.decrypt(MAC,envelope));
        assertFalse(error instanceof DesktopCredentialCrypto.RecoveryRequiredException);
    }

    private void assertSaveNeedsRecovery() {
        GeneralSecurityException error = assertThrows(DesktopCredentialCrypto.RecoveryRequiredException.class,
            () -> crypto.encrypt(MAC, new char[] {'x'}));
        assertNull(error.getCause());
    }

    // Only the external provider operations are substituted. Reservation and creation policy are real.
    private final class Store extends DesktopCredentialCrypto.KeystoreKeys {
        final AtomicInteger generations = new AtomicInteger();
        SecretKey stored;
        KeyStore.Entry conflict;
        GeneralSecurityException lookupFailure;
        ProviderException metadataFailure;
        ProviderException generationFailure;

        Store() { super(DesktopCredentialCryptoTest.this.context); }

        @Override Key readKey(String alias) throws GeneralSecurityException {
            if (lookupFailure != null) throw lookupFailure;
            return stored;
        }

        @Override KeyStore.Entry readEntry(String alias) {
            if (metadataFailure != null) throw metadataFailure;
            return conflict;
        }

        @Override SecretKey generate(KeyGenParameterSpec spec) {
            generations.incrementAndGet();
            if (generationFailure != null) throw generationFailure;
            return stored = key;
        }
    }

    private void assertRecovery(DesktopCredentialScope scope, String envelope) {
        GeneralSecurityException failure = assertThrows(DesktopCredentialCrypto.RecoveryRequiredException.class,
            () -> crypto.decrypt(scope, envelope));
        assertNull(failure.getCause());
        if (envelope != null && !envelope.isEmpty()) assertFalse(failure.toString().contains(envelope));
    }
}
