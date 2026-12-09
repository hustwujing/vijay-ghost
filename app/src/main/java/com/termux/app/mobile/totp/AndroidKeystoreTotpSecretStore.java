package com.termux.app.mobile.totp;

import android.content.Context;
import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.security.MessageDigest;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

public final class AndroidKeystoreTotpSecretStore implements TotpSecretStore {

    private static final String KEYSTORE = "AndroidKeyStore";
    private static final String KEY_ALIAS = "mobile_relay_totp_v1";
    private static final String PREFERENCES = "mobile_relay_secure_totp";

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

    public AndroidKeystoreTotpSecretStore(Context context) {
        this(new SharedPreferencesPersistence(
            context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)), new KeystoreCrypto());
    }

    public AndroidKeystoreTotpSecretStore(Persistence persistence, Crypto crypto) {
        this.persistence = persistence;
        this.crypto = crypto;
    }

    @Override
    public void put(String account, TotpConfiguration configuration) {
        requireAccount(account);
        persistence.put(storageKey(account), crypto.encrypt(serialize(configuration)));
    }

    @Override
    public TotpConfiguration get(String account) {
        requireAccount(account);
        String ciphertext = persistence.get(storageKey(account));
        return ciphertext == null ? null : deserialize(crypto.decrypt(ciphertext));
    }

    @Override
    public void delete(String account) {
        requireAccount(account);
        persistence.remove(storageKey(account));
    }

    private static void requireAccount(String account) {
        if (account == null || account.trim().isEmpty()) throw new IllegalArgumentException("account is required");
    }

    private static String storageKey(String account) {
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(account.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder(hash.length * 2);
            for (byte value : hash) hex.append(String.format(java.util.Locale.ROOT, "%02x", value & 0xff));
            return hex.toString();
        } catch (Exception error) {
            throw new IllegalStateException("Unable to hash account", error);
        }
    }

    private static byte[] serialize(TotpConfiguration configuration) {
        try {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            DataOutputStream output = new DataOutputStream(bytes);
            output.writeInt(1);
            output.writeUTF(configuration.getLabel());
            byte[] secret = configuration.getSecret();
            output.writeInt(secret.length);
            output.write(secret);
            output.writeInt(configuration.getDigits());
            output.writeInt(configuration.getPeriodSeconds());
            output.writeUTF(configuration.getMacAlgorithm());
            output.flush();
            return bytes.toByteArray();
        } catch (Exception error) {
            throw new IllegalStateException("Unable to serialize TOTP configuration", error);
        }
    }

    private static TotpConfiguration deserialize(byte[] serialized) {
        try {
            DataInputStream input = new DataInputStream(new ByteArrayInputStream(serialized));
            if (input.readInt() != 1) throw new IllegalArgumentException("Unsupported TOTP secret version");
            String label = input.readUTF();
            int length = input.readInt();
            if (length <= 0 || length > 4096) throw new IllegalArgumentException("Invalid TOTP secret length");
            byte[] secret = new byte[length];
            input.readFully(secret);
            return new TotpConfiguration(label, secret, input.readInt(), input.readInt(), input.readUTF());
        } catch (Exception error) {
            throw new IllegalStateException("Unable to deserialize TOTP configuration", error);
        }
    }

    private static final class SharedPreferencesPersistence implements Persistence {
        private final SharedPreferences preferences;

        private SharedPreferencesPersistence(SharedPreferences preferences) {
            this.preferences = preferences;
        }

        @Override
        public void put(String key, String value) {
            preferences.edit().putString(key, value).apply();
        }

        @Override
        public String get(String key) {
            return preferences.getString(key, null);
        }

        @Override
        public void remove(String key) {
            preferences.edit().remove(key).apply();
        }
    }

    private static final class KeystoreCrypto implements Crypto {
        @Override
        public String encrypt(byte[] plaintext) {
            try {
                Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
                cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey());
                String iv = Base64.encodeToString(cipher.getIV(), Base64.NO_WRAP);
                String encrypted = Base64.encodeToString(cipher.doFinal(plaintext), Base64.NO_WRAP);
                return iv + "." + encrypted;
            } catch (Exception error) {
                throw new IllegalStateException("Unable to encrypt TOTP secret", error);
            }
        }

        @Override
        public byte[] decrypt(String ciphertext) {
            try {
                String[] parts = ciphertext.split("\\.", 2);
                if (parts.length != 2) throw new IllegalArgumentException("Invalid encrypted TOTP payload");
                byte[] iv = Base64.decode(parts[0], Base64.NO_WRAP);
                byte[] encrypted = Base64.decode(parts[1], Base64.NO_WRAP);
                Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
                cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), new GCMParameterSpec(128, iv));
                return cipher.doFinal(encrypted);
            } catch (Exception error) {
                throw new IllegalStateException("Unable to decrypt TOTP secret", error);
            }
        }

        private static SecretKey getOrCreateKey() throws Exception {
            KeyStore keyStore = KeyStore.getInstance(KEYSTORE);
            keyStore.load(null);
            if (keyStore.containsAlias(KEY_ALIAS)) {
                return ((KeyStore.SecretKeyEntry) keyStore.getEntry(KEY_ALIAS, null)).getSecretKey();
            }
            KeyGenerator generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE);
            generator.init(new KeyGenParameterSpec.Builder(KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .build());
            return generator.generateKey();
        }
    }
}
