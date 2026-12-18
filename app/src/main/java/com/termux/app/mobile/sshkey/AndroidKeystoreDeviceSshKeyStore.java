package com.termux.app.mobile.sshkey;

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

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

public final class AndroidKeystoreDeviceSshKeyStore implements DeviceSshKeyStore {

    private static final String ANDROID_KEYSTORE = "AndroidKeyStore";
    private static final String KEY_ALIAS = "mobile_relay_device_ssh_v1";
    private static final String PREFERENCES = "mobile_relay_secure_device_ssh";
    private static final String IDENTITY = "identity";

    public interface Persistence {
        void put(String key, String value);
        String get(String key);
        void remove(String key);
    }

    public interface Crypto {
        String encrypt(byte[] plaintext);
        byte[] decrypt(String ciphertext);
        byte[] decryptExisting(String ciphertext);
    }

    private final Persistence persistence;
    private final Crypto crypto;

    public AndroidKeystoreDeviceSshKeyStore(Context context) {
        this(new SharedPreferencesPersistence(
            context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)), new KeystoreCrypto());
    }

    public AndroidKeystoreDeviceSshKeyStore(Persistence persistence, Crypto crypto) {
        this.persistence = persistence;
        this.crypto = crypto;
    }

    @Override public DeviceSshKeyMaterial get() { return read(false); }

    @Override public DeviceSshKeyMaterial getExisting() { return read(true); }

    private DeviceSshKeyMaterial read(boolean existingOnly) {
        String ciphertext = persistence.get(IDENTITY);
        if (ciphertext == null) return null;
        try {
            return deserialize(existingOnly ? crypto.decryptExisting(ciphertext) : crypto.decrypt(ciphertext));
        } catch (RuntimeException error) {
            throw new DeviceKeyRecoveryRequiredException("Stored device SSH key cannot be recovered", error);
        }
    }

    @Override
    public void put(DeviceSshKeyMaterial material) {
        if (material == null) throw new IllegalArgumentException("Device SSH key is required");
        persistence.put(IDENTITY, crypto.encrypt(serialize(material)));
    }

    @Override
    public void delete() {
        persistence.remove(IDENTITY);
    }

    private static byte[] serialize(DeviceSshKeyMaterial material) {
        try {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            DataOutputStream output = new DataOutputStream(bytes);
            output.writeInt(1);
            byte[] privateKey = material.getPrivateKey();
            output.writeInt(privateKey.length);
            output.write(privateKey);
            byte[] publicKey = material.getPublicKey().getBytes(StandardCharsets.UTF_8);
            output.writeInt(publicKey.length);
            output.write(publicKey);
            output.flush();
            return bytes.toByteArray();
        } catch (Exception error) {
            throw new IllegalStateException("Unable to serialize device SSH key", error);
        }
    }

    private static DeviceSshKeyMaterial deserialize(byte[] serialized) {
        try {
            DataInputStream input = new DataInputStream(new ByteArrayInputStream(serialized));
            if (input.readInt() != 1) throw new IllegalArgumentException("Unsupported device SSH key version");
            int privateLength = input.readInt();
            if (privateLength <= 0 || privateLength > 131072) {
                throw new IllegalArgumentException("Invalid private key length");
            }
            byte[] privateKey = new byte[privateLength];
            input.readFully(privateKey);
            int publicLength = input.readInt();
            if (publicLength <= 0 || publicLength > 16384) {
                throw new IllegalArgumentException("Invalid public key length");
            }
            byte[] publicKey = new byte[publicLength];
            input.readFully(publicKey);
            if (input.available() != 0) throw new IllegalArgumentException("Trailing device SSH key data");
            return new DeviceSshKeyMaterial(privateKey, new String(publicKey, StandardCharsets.UTF_8));
        } catch (Exception error) {
            throw new IllegalArgumentException("Invalid device SSH key payload", error);
        }
    }

    private static final class SharedPreferencesPersistence implements Persistence {
        private final SharedPreferences preferences;

        private SharedPreferencesPersistence(SharedPreferences preferences) {
            this.preferences = preferences;
        }

        @Override public void put(String key, String value) {
            preferences.edit().putString(key, value).apply();
        }
        @Override public String get(String key) { return preferences.getString(key, null); }
        @Override public void remove(String key) { preferences.edit().remove(key).apply(); }
    }

    private static final class KeystoreCrypto implements Crypto {
        @Override
        public String encrypt(byte[] plaintext) {
            try {
                Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
                cipher.init(Cipher.ENCRYPT_MODE, resolveKey(true));
                return Base64.encodeToString(cipher.getIV(), Base64.NO_WRAP) + "." +
                    Base64.encodeToString(cipher.doFinal(plaintext), Base64.NO_WRAP);
            } catch (Exception error) {
                throw new IllegalStateException("Unable to encrypt device SSH key", error);
            }
        }

        @Override public byte[] decrypt(String ciphertext) { return decrypt(ciphertext, true); }

        @Override public byte[] decryptExisting(String ciphertext) { return decrypt(ciphertext, false); }

        private byte[] decrypt(String ciphertext, boolean allowCreation) {
            try {
                String[] parts = ciphertext.split("\\.", 2);
                if (parts.length != 2) throw new IllegalArgumentException("Invalid encrypted device key");
                Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
                cipher.init(Cipher.DECRYPT_MODE, resolveKey(allowCreation),
                    new GCMParameterSpec(128, Base64.decode(parts[0], Base64.NO_WRAP)));
                return cipher.doFinal(Base64.decode(parts[1], Base64.NO_WRAP));
            } catch (Exception error) {
                throw new IllegalStateException("Unable to decrypt device SSH key", error);
            }
        }

        private static SecretKey resolveKey(boolean allowCreation) throws Exception {
            KeyStore keyStore = KeyStore.getInstance(ANDROID_KEYSTORE);
            keyStore.load(null);
            if (keyStore.containsAlias(KEY_ALIAS)) {
                return ((KeyStore.SecretKeyEntry) keyStore.getEntry(KEY_ALIAS, null)).getSecretKey();
            }
            if (!allowCreation) throw new IllegalStateException("Device key unavailable");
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
