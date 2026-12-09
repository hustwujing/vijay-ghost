package com.termux.app.mobile.totp;

import org.junit.Assert;
import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;

public class AndroidKeystoreTotpSecretStoreTest {

    @Test
    public void persistsOnlyEncryptedPayloadAndRoundTripsConfiguration() {
        MemoryPersistence persistence = new MemoryPersistence();
        AndroidKeystoreTotpSecretStore store = new AndroidKeystoreTotpSecretStore(
            persistence,
            new ReversingCrypto()
        );
        TotpConfiguration original = new TotpConfiguration(
            "wujing03@dashboard",
            "super-secret-seed".getBytes(StandardCharsets.UTF_8),
            6,
            30,
            "HmacSHA1"
        );

        store.put("wujing03", original);

        String persisted = persistence.values.values().iterator().next();
        Assert.assertFalse(persisted.contains("super-secret-seed"));
        Assert.assertEquals(original, store.get("wujing03"));
    }

    @Test
    public void deleteRemovesEncryptedSecret() {
        MemoryPersistence persistence = new MemoryPersistence();
        AndroidKeystoreTotpSecretStore store = new AndroidKeystoreTotpSecretStore(
            persistence,
            new ReversingCrypto()
        );
        store.put("account", new TotpConfiguration("", new byte[]{1, 2, 3}, 6, 30, "HmacSHA1"));

        store.delete("account");

        Assert.assertNull(store.get("account"));
    }

    private static final class MemoryPersistence implements AndroidKeystoreTotpSecretStore.Persistence {
        private final Map<String, String> values = new HashMap<>();

        @Override
        public void put(String key, String value) {
            values.put(key, value);
        }

        @Override
        public String get(String key) {
            return values.get(key);
        }

        @Override
        public void remove(String key) {
            values.remove(key);
        }
    }

    private static final class ReversingCrypto implements AndroidKeystoreTotpSecretStore.Crypto {
        @Override
        public String encrypt(byte[] plaintext) {
            return new StringBuilder(new String(plaintext, StandardCharsets.UTF_8)).reverse().toString();
        }

        @Override
        public byte[] decrypt(String ciphertext) {
            return new StringBuilder(ciphertext).reverse().toString().getBytes(StandardCharsets.UTF_8);
        }
    }
}
