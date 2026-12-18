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

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.Arrays;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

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
        assertRecovery(MAC, envelope);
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

    private void assertRecovery(DesktopCredentialScope scope, String envelope) {
        GeneralSecurityException failure = assertThrows(DesktopCredentialCrypto.RecoveryRequiredException.class,
            () -> crypto.decrypt(scope, envelope));
        assertNull(failure.getCause());
        if (envelope != null && !envelope.isEmpty()) assertFalse(failure.toString().contains(envelope));
    }
}
