package com.termux.app.mobile.credential;

import org.junit.Assert;
import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;

public class AndroidKeystoreRelayCredentialStoreTest {

    @Test
    public void storesEncryptedCopyAndRoundTripsPassword() {
        MemoryPersistence persistence = new MemoryPersistence();
        AndroidKeystoreRelayCredentialStore store = new AndroidKeystoreRelayCredentialStore(
            persistence, new ReversingCrypto());
        char[] password = "relay-secret".toCharArray();

        store.put("wujing03", password);
        password[0] = 'X';

        Assert.assertFalse(persistence.values.values().iterator().next().contains("relay-secret"));
        Assert.assertArrayEquals("relay-secret".toCharArray(), store.get("wujing03"));
    }

    @Test
    public void deleteRemovesCredential() {
        MemoryPersistence persistence = new MemoryPersistence();
        AndroidKeystoreRelayCredentialStore store = new AndroidKeystoreRelayCredentialStore(
            persistence, new ReversingCrypto());
        store.put("wujing03", "secret".toCharArray());

        store.delete("wujing03");

        Assert.assertNull(store.get("wujing03"));
    }

    @Test
    public void unreadableCiphertextSurvivesAndCanBeReadAfterRecovery() {
        MemoryPersistence persistence = new MemoryPersistence();
        persistence.put("wujing03", "corrupt");
        AndroidKeystoreRelayCredentialStore store = new AndroidKeystoreRelayCredentialStore(
            persistence, new AndroidKeystoreRelayCredentialStore.Crypto() {
                @Override public String encrypt(byte[] plaintext) { return "unused"; }
                @Override public byte[] decrypt(String ciphertext) {
                    throw new IllegalStateException("bad ciphertext");
                }
            });

        Assert.assertThrows(IllegalStateException.class, () -> store.get("wujing03"));
        Assert.assertEquals("corrupt",persistence.get("wujing03"));
        AndroidKeystoreRelayCredentialStore recovered =
            new AndroidKeystoreRelayCredentialStore(persistence,new ReversingCrypto());
        Assert.assertArrayEquals("tpurroc".toCharArray(),recovered.get("wujing03"));
    }

    private static final class MemoryPersistence
            implements AndroidKeystoreRelayCredentialStore.Persistence {
        private final Map<String, String> values = new HashMap<>();
        @Override public void put(String key, String value) { values.put(key, value); }
        @Override public String get(String key) { return values.get(key); }
        @Override public void remove(String key) { values.remove(key); }
    }

    private static final class ReversingCrypto
            implements AndroidKeystoreRelayCredentialStore.Crypto {
        @Override public String encrypt(byte[] plaintext) {
            return new StringBuilder(new String(plaintext, StandardCharsets.UTF_8)).reverse().toString();
        }
        @Override public byte[] decrypt(String ciphertext) {
            return new StringBuilder(ciphertext).reverse().toString().getBytes(StandardCharsets.UTF_8);
        }
    }
}
