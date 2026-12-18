package com.termux.app.mobile.sshkey;

import org.junit.Assert;
import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;

public class AndroidKeystoreDeviceSshKeyStoreTest {

    private static final byte[] PRIVATE_KEY = (
        "-----BEGIN OPENSSH PRIVATE KEY-----\n" +
        "test-private-material\n" +
        "-----END OPENSSH PRIVATE KEY-----\n").getBytes(StandardCharsets.US_ASCII);
    private static final String PUBLIC_KEY =
        "ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIJUX7VqzN8nZ0xQ2kYH7cX0mQn7eQw2m5p6r8s9t0u1 phone";

    @Test
    public void roundTripsEncryptedIdentity() {
        MemoryPersistence persistence = new MemoryPersistence();
        AndroidKeystoreDeviceSshKeyStore store = new AndroidKeystoreDeviceSshKeyStore(
            persistence, new XorCrypto());

        store.put(new DeviceSshKeyMaterial(PRIVATE_KEY,
            "  ssh-ed25519   AAAAC3NzaC1lZDI1NTE5AAAAIJUX7VqzN8nZ0xQ2kYH7cX0mQn7eQw2m5p6r8s9t0u1   phone  "));

        String ciphertext = persistence.onlyValue();
        Assert.assertFalse(ciphertext.contains("OPENSSH PRIVATE KEY"));
        Assert.assertFalse(ciphertext.contains("ssh-ed25519"));
        DeviceSshKeyMaterial restored = store.get();
        Assert.assertArrayEquals(PRIVATE_KEY, restored.getPrivateKey());
        Assert.assertEquals(PUBLIC_KEY, restored.getPublicKey());

        byte[] exposed = restored.getPrivateKey();
        exposed[0] = 0;
        Assert.assertArrayEquals(PRIVATE_KEY, restored.getPrivateKey());
    }

    @Test
    public void missingIdentityReturnsNull() {
        AndroidKeystoreDeviceSshKeyStore store = new AndroidKeystoreDeviceSshKeyStore(
            new MemoryPersistence(), new XorCrypto());

        Assert.assertNull(store.get());
    }

    @Test(expected = DeviceKeyRecoveryRequiredException.class)
    public void corruptCiphertextRequiresExplicitRecovery() {
        MemoryPersistence persistence = new MemoryPersistence();
        persistence.put("identity", "not-valid-ciphertext");
        AndroidKeystoreDeviceSshKeyStore store = new AndroidKeystoreDeviceSshKeyStore(
            persistence, new XorCrypto());

        store.get();
    }

    @Test(expected = IllegalArgumentException.class)
    public void invalidPublicKeyIsRejected() {
        new DeviceSshKeyMaterial(PRIVATE_KEY,
            "ssh-rsa AAAAB3NzaC1yc2EAAAADAQABAAABAQC123 phone");
    }

    private static final class MemoryPersistence implements AndroidKeystoreDeviceSshKeyStore.Persistence {
        private final Map<String, String> values = new HashMap<>();

        @Override public void put(String key, String value) { values.put(key, value); }
        @Override public String get(String key) { return values.get(key); }
        @Override public void remove(String key) { values.remove(key); }

        private String onlyValue() {
            Assert.assertEquals(1, values.size());
            return values.values().iterator().next();
        }
    }

    private static final class XorCrypto implements AndroidKeystoreDeviceSshKeyStore.Crypto {
        @Override
        public String encrypt(byte[] plaintext) {
            byte[] transformed = plaintext.clone();
            for (int index = 0; index < transformed.length; index++) transformed[index] ^= 0x5a;
            return Base64.getEncoder().encodeToString(transformed);
        }

        @Override public byte[] decryptExisting(String ciphertext) { return decrypt(ciphertext); }

        @Override
        public byte[] decrypt(String ciphertext) {
            byte[] transformed = Base64.getDecoder().decode(ciphertext);
            for (int index = 0; index < transformed.length; index++) transformed[index] ^= 0x5a;
            return transformed;
        }
    }
}
