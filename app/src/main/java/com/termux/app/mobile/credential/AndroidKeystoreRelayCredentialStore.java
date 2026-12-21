package com.termux.app.mobile.credential;

import android.content.Context;
import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;

import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.util.Arrays;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

public final class AndroidKeystoreRelayCredentialStore implements RelayCredentialStore {

    private static final String ANDROID_KEYSTORE = "AndroidKeyStore";
    private static final String KEY_ALIAS = "mobile_relay_ad_password_v1";
    private static final String PREFERENCES = "mobile_relay_secure_relay_credential";

    public interface Persistence {
        void put(String key, String value);
        String get(String key);
        void remove(String key);
    }

    public interface Crypto {
        String encrypt(byte[] plaintext);
        byte[] decrypt(String ciphertext);
    }

    private final Persistence persistence;
    private final Crypto crypto;

    /** Test presence only; opening diagnostics must not decrypt or submit a password. */
    public static boolean hasSaved(Context context, String account) {
        return account != null && !account.isEmpty() &&
            context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE).contains(account);
    }

    public AndroidKeystoreRelayCredentialStore(Context context) {
        this(new SharedPreferencesPersistence(
            context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)), new KeystoreCrypto());
    }

    public AndroidKeystoreRelayCredentialStore(Persistence persistence, Crypto crypto) {
        this.persistence = persistence;
        this.crypto = crypto;
    }

    @Override public void put(String account, char[] password) {
        requireAccount(account);
        if (password == null || password.length == 0) {
            throw new IllegalArgumentException("password is required");
        }
        char[] copy = password.clone();
        byte[] plaintext = encode(copy);
        try {
            persistence.put(account, crypto.encrypt(plaintext));
        } finally {
            Arrays.fill(copy, '\0');
            Arrays.fill(plaintext, (byte) 0);
        }
    }

    @Override public char[] get(String account) {
        requireAccount(account);
        String ciphertext = persistence.get(account);
        if (ciphertext == null) return null;
        byte[] plaintext = null;
        try {
            plaintext = crypto.decrypt(ciphertext);
            return decode(plaintext);
        } catch (RuntimeException unavailable) {
            throw new IllegalStateException("Saved Relay credential unavailable", unavailable);
        } finally {
            if (plaintext != null) Arrays.fill(plaintext, (byte) 0);
        }
    }

    @Override public void delete(String account) {
        requireAccount(account);
        persistence.remove(account);
        if (persistence.get(account) != null) throw new IllegalStateException("Relay credential still present");
    }

    private static void requireAccount(String account) {
        if (account == null || !account.matches("[A-Za-z0-9._-]{1,64}")) {
            throw new IllegalArgumentException("invalid account");
        }
    }

    private static byte[] encode(char[] value) {
        ByteBuffer encoded = StandardCharsets.UTF_8.encode(CharBuffer.wrap(value));
        byte[] result = new byte[encoded.remaining()];
        encoded.get(result);
        if (encoded.hasArray()) Arrays.fill(encoded.array(), (byte) 0);
        return result;
    }

    private static char[] decode(byte[] value) {
        CharBuffer decoded = StandardCharsets.UTF_8.decode(ByteBuffer.wrap(value));
        char[] result = new char[decoded.remaining()];
        decoded.get(result);
        if (decoded.hasArray()) Arrays.fill(decoded.array(), '\0');
        return result;
    }

    private static final class SharedPreferencesPersistence implements Persistence {
        private final SharedPreferences preferences;
        private SharedPreferencesPersistence(SharedPreferences preferences) { this.preferences = preferences; }
        @Override public void put(String key, String value) {
            String previous = preferences.getString(key, null);
            if (!preferences.edit().putString(key, value).commit()) {
                // commit() can publish the new in-memory value before reporting a disk error.
                preferences.edit().putString(key, previous).commit();
                throw new IllegalStateException("Unable to persist Relay credential");
            }
        }
        @Override public String get(String key) { return preferences.getString(key, null); }
        @Override public void remove(String key) {
            if (!preferences.edit().remove(key).commit())
                throw new IllegalStateException("Relay credential deletion not committed");
        }
    }

    private static final class KeystoreCrypto implements Crypto {
        @Override public String encrypt(byte[] plaintext) {
            try {
                Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
                cipher.init(Cipher.ENCRYPT_MODE, key(true));
                return Base64.encodeToString(cipher.getIV(), Base64.NO_WRAP) + "." +
                    Base64.encodeToString(cipher.doFinal(plaintext), Base64.NO_WRAP);
            } catch (Exception error) {
                throw new IllegalStateException("Unable to encrypt Relay credential", error);
            }
        }

        @Override public byte[] decrypt(String ciphertext) {
            try {
                String[] parts = ciphertext.split("\\.", 2);
                if (parts.length != 2) throw new IllegalArgumentException("Invalid Relay credential");
                Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
                cipher.init(Cipher.DECRYPT_MODE, key(false),
                    new GCMParameterSpec(128, Base64.decode(parts[0], Base64.NO_WRAP)));
                return cipher.doFinal(Base64.decode(parts[1], Base64.NO_WRAP));
            } catch (Exception error) {
                throw new IllegalStateException("Unable to decrypt Relay credential", error);
            }
        }

        private static synchronized SecretKey key(boolean create) throws Exception {
            KeyStore keyStore = KeyStore.getInstance(ANDROID_KEYSTORE);
            keyStore.load(null);
            if (keyStore.containsAlias(KEY_ALIAS)) {
                return ((KeyStore.SecretKeyEntry) keyStore.getEntry(KEY_ALIAS, null)).getSecretKey();
            }
            if (!create) throw new IllegalStateException("Relay key unavailable");
            KeyGenerator generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE);
            generator.init(new KeyGenParameterSpec.Builder(KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .build());
            return generator.generateKey();
        }
    }
}
