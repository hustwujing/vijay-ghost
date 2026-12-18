package com.termux.app.mobile.desktop.credential;

import android.app.KeyguardManager;
import android.content.Context;
import android.os.Build;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyPermanentlyInvalidatedException;
import android.security.keystore.KeyProperties;
import android.security.keystore.UserNotAuthenticatedException;
import android.util.Base64;

import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.Key;
import java.security.KeyStore;
import java.util.Arrays;

import javax.crypto.AEADBadTagException;
import javax.crypto.Cipher;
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

    static class RecoveryRequiredException extends GeneralSecurityException {}
    static final class SharedKeyException extends RecoveryRequiredException {}
    static final class DamagedRecordException extends RecoveryRequiredException {}
    static final class InsecureDeviceException extends GeneralSecurityException {}
    static class UnavailableException extends GeneralSecurityException {}
    static final class AliasNotFoundException extends UnavailableException {}

    // Provider exceptions can wrap an outage, even as UnrecoverableKeyException.
    // Only a positively identified invalidation authorizes destructive recovery.
    private static GeneralSecurityException classify(Exception failure) {
        if (failure instanceof RecoveryRequiredException || failure instanceof UnavailableException ||
            failure instanceof InsecureDeviceException ||
            failure instanceof UserNotAuthenticatedException) return (GeneralSecurityException) failure;
        Throwable cause = failure;
        for (int depth = 0; cause != null && depth < 16; depth++, cause = cause.getCause()) {
            if (cause instanceof KeyPermanentlyInvalidatedException) return new SharedKeyException();
        }
        return new UnavailableException();
    }

    interface Keys {
        default void reset(String alias) throws GeneralSecurityException {
            throw new GeneralSecurityException();
        }
        SecretKey get(KeyGenParameterSpec spec, boolean create) throws GeneralSecurityException;
    }

    interface DecryptFinal {
        byte[] finish(Cipher cipher, byte[] input, int offset, int length) throws GeneralSecurityException;
    }

    private final DecryptFinal decryptFinal;
    private final KeyguardManager keyguard;
    private final Keys keys;

    DesktopCredentialCrypto(Context context) {
        this(context, new KeystoreKeys(context));
    }

    DesktopCredentialCrypto(Context context, Keys keys) {
        this(context, keys, Cipher::doFinal);
    }

    DesktopCredentialCrypto(Context context, Keys keys, DecryptFinal decryptFinal) {
        this.decryptFinal = decryptFinal;
        keyguard = context.getApplicationContext().getSystemService(KeyguardManager.class);
        this.keys = keys;
    }

    @Override public String encrypt(DesktopCredentialScope scope, char[] password)
        throws GeneralSecurityException {
        return encrypt(scope, password, true);
    }

    @Override public String encrypt(DesktopCredentialScope scope, char[] password, boolean allowCreation)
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
            cipher.init(Cipher.ENCRYPT_MODE, key(scope, allowCreation));
            iv = cipher.getIV();
            if (iv == null || iv.length != IV_BYTES) throw new GeneralSecurityException();
            bind(cipher, scope);
            int length = encoded.position();
            frame = Arrays.copyOf(iv, IV_BYTES + length + TAG_BYTES);
            if (cipher.doFinal(plain, 0, length, frame, IV_BYTES) != length + TAG_BYTES) {
                throw new GeneralSecurityException();
            }
            return VERSION + Base64.encodeToString(frame, Base64.NO_WRAP);
        } catch (GeneralSecurityException | RuntimeException failure) {
            throw classify(failure);
        } finally {
            Arrays.fill(plain, (byte) 0);
            if (iv != null) Arrays.fill(iv, (byte) 0);
            if (frame != null) Arrays.fill(frame, (byte) 0);
        }
    }

    @Override public char[] decrypt(DesktopCredentialScope scope, String ciphertext)
        throws GeneralSecurityException {
        if (ciphertext == null || ciphertext.length() > MAX_ENVELOPE || !ciphertext.startsWith(VERSION)) {
            throw new DamagedRecordException();
        }
        byte[] frame = null;
        byte[] plain = null;
        char[] chars = null;
        try {
            String payload = ciphertext.substring(VERSION.length());
            try {
                frame = Base64.decode(payload, Base64.NO_WRAP);
            } catch (IllegalArgumentException malformed) {
                throw new DamagedRecordException();
            }
            // Android's decoder silently skips non-alphabet bytes.
            if (frame.length <= IV_BYTES + TAG_BYTES || frame.length > MAX_FRAME ||
                !payload.equals(Base64.encodeToString(frame, Base64.NO_WRAP))) {
                throw new DamagedRecordException();
            }
            Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(Cipher.DECRYPT_MODE, key(scope, false), new GCMParameterSpec(128, frame, 0, IV_BYTES));
            bind(cipher, scope);
            plain = decryptFinal.finish(cipher, frame, IV_BYTES, frame.length - IV_BYTES);
            chars = new char[plain.length];
            CharBuffer decoded = CharBuffer.wrap(chars);
            if (!StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(plain), decoded, true).isUnderflow()) {
                throw new DamagedRecordException();
            }
            return Arrays.copyOf(chars, decoded.position());
        } catch (AEADBadTagException invalid) {
            throw new DamagedRecordException();
        } catch (GeneralSecurityException | RuntimeException failure) {
            throw classify(failure);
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
        if (key == null) throw new AliasNotFoundException();
        return key;
    }

    @Override public void resetKey(DesktopCredentialType type) throws GeneralSecurityException {
        keys.reset(type == DesktopCredentialType.MAC_LOGIN ? MAC_ALIAS : WEB_ALIAS);
    }

    static class KeystoreKeys implements Keys {
        private final Context app;

        KeystoreKeys(Context context) {
            app = context.getApplicationContext();
        }

        @Override public final SecretKey get(KeyGenParameterSpec spec, boolean create)
            throws GeneralSecurityException {
            synchronized (KeystoreKeys.class) {
                String alias = spec.getKeystoreAlias();
                try {
                    Key key = readKey(alias);
                    if (key == null) {
                        KeyStore.Entry entry = readEntry(alias);
                        if (entry instanceof KeyStore.SecretKeyEntry) {
                            key = ((KeyStore.SecretKeyEntry) entry).getSecretKey();
                        } else if (entry != null) throw new SharedKeyException();
                    }
                    if (key != null) {
                        if (!(key instanceof SecretKey) || !KeyProperties.KEY_ALGORITHM_AES.equals(key.getAlgorithm())) {
                            throw new SharedKeyException();
                        }
                        reserve(alias, true);
                        return (SecretKey) key;
                    }
                    // Both lookups may hide the same outage. A reservation forbids
                    // regeneration but cannot prove permanent loss of the key.
                    File marker = reservation(alias);
                    if (marker.exists() && (!marker.isFile() || marker.length() != 0)) throw new UnavailableException();
                    if (!create || marker.exists()) throw new AliasNotFoundException();
                    reserve(alias, false);
                    return generate(spec);
                } catch (IOException | GeneralSecurityException | RuntimeException failure) {
                    throw classify(failure);
                }
            }
        }

        // Called only under the vault transaction guard with a durable RESETTING marker.
        // Both steps are idempotent, including when a previous attempt lost power.
        @Override public final void reset(String alias) throws GeneralSecurityException {
            synchronized (KeystoreKeys.class) {
                try {
                    deleteAlias(alias);
                    File directory = app.getNoBackupFilesDir();
                    if (directory == null) throw new SharedKeyException();
                    File marker = new File(directory, alias + ".reserved");
                    if (marker.exists() && !marker.delete()) throw new SharedKeyException();
                } catch (IOException | RuntimeException failure) {
                    throw new SharedKeyException();
                }
            }
        }

        void deleteAlias(String alias) throws GeneralSecurityException, IOException {
            load().deleteEntry(alias);
        }

        // Some Android providers report lookup failures as absence. Claim the alias atomically
        // before generation and keep the empty marker even if generation or the process fails.
        private File reservation(String alias) throws IOException {
            File directory = app.getNoBackupFilesDir();
            if (directory == null) throw new IOException();
            return new File(directory, alias + ".reserved");
        }

        private void reserve(String alias, boolean foundKey) throws IOException {
            File marker = reservation(alias);
            if ((!marker.createNewFile() && !foundKey) || !marker.isFile() || marker.length() != 0) {
                throw new IOException();
            }
        }

        private KeyStore load() throws GeneralSecurityException, IOException {
            KeyStore store = KeyStore.getInstance(KEYSTORE);
            store.load(null);
            return store;
        }

        Key readKey(String alias) throws GeneralSecurityException, IOException {
            return load().getKey(alias, null);
        }

        KeyStore.Entry readEntry(String alias) throws GeneralSecurityException, IOException {
            return load().getEntry(alias, null);
        }

        SecretKey generate(KeyGenParameterSpec spec) throws GeneralSecurityException {
            KeyGenerator generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE);
            generator.init(spec);
            return generator.generateKey();
        }
    }
}
