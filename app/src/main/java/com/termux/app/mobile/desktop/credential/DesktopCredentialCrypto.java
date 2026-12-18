package com.termux.app.mobile.desktop.credential;

import android.app.KeyguardManager;
import android.content.Context;
import android.os.Build;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyPermanentlyInvalidatedException;
import android.security.keystore.KeyProperties;
import android.util.Base64;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.security.UnrecoverableKeyException;
import java.util.Arrays;

import javax.crypto.BadPaddingException;
import javax.crypto.Cipher;
import javax.crypto.IllegalBlockSizeException;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/** Raw vault primitive. Use DesktopCredentialUnlock.Session for Mac credential reads. */
final class DesktopCredentialCrypto implements CredentialCipher {
    private static final String WEB_ALIAS = "vghost_desktop_webrtc_v1";
    private static final String MAC_ALIAS = "vghost_desktop_mac_login_v1";
    private static final String KEYSTORE = "AndroidKeyStore";
    private static final String TRANSFORMATION = "AES/GCM/NoPadding";
    // v1. followed by canonical Base64(IV || ciphertext || 128-bit tag).
    private static final String VERSION = "v1.";
    private static final int IV_BYTES = 12;
    private static final int TAG_BYTES = 16;
    private static final int MAX_BYTES = 4096;
    private static final int MAX_FRAME = IV_BYTES + MAX_BYTES + TAG_BYTES;
    private static final int MAX_ENVELOPE = VERSION.length() + 4 * ((MAX_FRAME + 2) / 3);

    static final class RecoveryRequiredException extends GeneralSecurityException {}
    static final class InsecureDeviceException extends GeneralSecurityException {}

    interface Keys {
        SecretKey get(KeyGenParameterSpec spec, boolean create) throws GeneralSecurityException;
    }

    private final KeyguardManager keyguard;
    private final Keys keys;

    DesktopCredentialCrypto(Context context) {
        this(context, DesktopCredentialCrypto::keystoreKey);
    }

    DesktopCredentialCrypto(Context context, Keys keys) {
        keyguard = context.getApplicationContext().getSystemService(KeyguardManager.class);
        this.keys = keys;
    }

    @Override public String encrypt(DesktopCredentialScope scope, char[] password)
        throws GeneralSecurityException {
        if (password == null || password.length == 0 || password.length > MAX_BYTES) {
            throw new GeneralSecurityException();
        }
        byte[] plain = new byte[MAX_BYTES];
        byte[] iv = null;
        byte[] frame = null;
        try {
            ByteBuffer encoded = ByteBuffer.wrap(plain);
            if (!StandardCharsets.UTF_8.newEncoder().encode(CharBuffer.wrap(password), encoded, true).isUnderflow()) {
                throw new GeneralSecurityException();
            }
            Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            // Keystore requires a fresh, provider-generated IV for randomized encryption.
            cipher.init(Cipher.ENCRYPT_MODE, key(scope, true));
            iv = cipher.getIV();
            if (iv == null || iv.length != IV_BYTES) throw new GeneralSecurityException();
            bind(cipher, scope);
            int length = encoded.position();
            frame = Arrays.copyOf(iv, IV_BYTES + length + TAG_BYTES);
            if (cipher.doFinal(plain, 0, length, frame, IV_BYTES) != length + TAG_BYTES) {
                throw new GeneralSecurityException();
            }
            return VERSION + Base64.encodeToString(frame, Base64.NO_WRAP);
        } catch (KeyPermanentlyInvalidatedException | UnrecoverableKeyException invalid) {
            throw new RecoveryRequiredException();
        } finally {
            Arrays.fill(plain, (byte) 0);
            if (iv != null) Arrays.fill(iv, (byte) 0);
            if (frame != null) Arrays.fill(frame, (byte) 0);
        }
    }

    @Override public char[] decrypt(DesktopCredentialScope scope, String ciphertext)
        throws GeneralSecurityException {
        if (ciphertext == null || ciphertext.length() > MAX_ENVELOPE || !ciphertext.startsWith(VERSION)) {
            throw new RecoveryRequiredException();
        }
        byte[] frame = null;
        byte[] plain = null;
        char[] chars = null;
        try {
            String payload = ciphertext.substring(VERSION.length());
            frame = Base64.decode(payload, Base64.NO_WRAP);
            // Android's decoder silently skips non-alphabet bytes.
            if (frame.length <= IV_BYTES + TAG_BYTES || frame.length > MAX_FRAME ||
                !payload.equals(Base64.encodeToString(frame, Base64.NO_WRAP))) {
                throw new RecoveryRequiredException();
            }
            Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(Cipher.DECRYPT_MODE, key(scope, false), new GCMParameterSpec(128, frame, 0, IV_BYTES));
            bind(cipher, scope);
            plain = cipher.doFinal(frame, IV_BYTES, frame.length - IV_BYTES);
            chars = new char[plain.length];
            CharBuffer decoded = CharBuffer.wrap(chars);
            if (!StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(plain), decoded, true).isUnderflow()) {
                throw new RecoveryRequiredException();
            }
            return Arrays.copyOf(chars, decoded.position());
        } catch (IllegalArgumentException | BadPaddingException | IllegalBlockSizeException |
                 KeyPermanentlyInvalidatedException | UnrecoverableKeyException invalid) {
            throw new RecoveryRequiredException();
        } finally {
            if (frame != null) Arrays.fill(frame, (byte) 0);
            if (plain != null) Arrays.fill(plain, (byte) 0);
            if (chars != null) Arrays.fill(chars, '\0');
        }
    }

    private static void bind(Cipher cipher, DesktopCredentialScope scope) {
        byte[] aad = scope.id().getBytes(StandardCharsets.UTF_8);
        try {
            cipher.updateAAD(aad);
        } finally {
            Arrays.fill(aad, (byte) 0);
        }
    }

    @SuppressWarnings("deprecation") // Authentication validity before API 30.
    private SecretKey key(DesktopCredentialScope scope, boolean create) throws GeneralSecurityException {
        boolean mac = scope.type() == DesktopCredentialType.MAC_LOGIN;
        if (mac && (Build.VERSION.SDK_INT < 24 || keyguard == null || !keyguard.isDeviceSecure())) {
            throw new InsecureDeviceException();
        }
        KeyGenParameterSpec.Builder spec = new KeyGenParameterSpec.Builder(mac ? MAC_ALIAS : WEB_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
            .setKeySize(256)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setUserAuthenticationRequired(mac);
        if (mac) {
            if (Build.VERSION.SDK_INT >= 30) {
                spec.setUserAuthenticationParameters(60,
                    KeyProperties.AUTH_BIOMETRIC_STRONG | KeyProperties.AUTH_DEVICE_CREDENTIAL);
            } else {
                spec.setUserAuthenticationValidityDurationSeconds(60);
            }
        }
        SecretKey key = keys.get(spec.build(), create);
        if (key == null) throw new RecoveryRequiredException();
        return key;
    }

    private static synchronized SecretKey keystoreKey(KeyGenParameterSpec spec, boolean create)
        throws GeneralSecurityException {
        KeyStore store = KeyStore.getInstance(KEYSTORE);
        try {
            store.load(null);
        } catch (IOException unavailable) {
            throw new GeneralSecurityException();
        }
        String alias = spec.getKeystoreAlias();
        if (store.containsAlias(alias)) {
            java.security.Key key = store.getKey(alias, null);
            if (!(key instanceof SecretKey)) throw new RecoveryRequiredException();
            return (SecretKey) key;
        }
        if (!create) throw new RecoveryRequiredException();
        KeyGenerator generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE);
        generator.init(spec);
        return generator.generateKey();
    }
}
