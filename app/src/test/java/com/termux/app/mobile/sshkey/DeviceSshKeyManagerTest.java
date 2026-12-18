package com.termux.app.mobile.sshkey;

import org.junit.Assert;
import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

public class DeviceSshKeyManagerTest {

    private static final String PRIVATE_PATH = "state/mobile-relay/device-id_ed25519";
    private static final String PUBLIC_PATH = PRIVATE_PATH + ".pub";
    private static final byte[] PRIVATE_KEY = (
        "-----BEGIN OPENSSH PRIVATE KEY-----\nmaterial\n-----END OPENSSH PRIVATE KEY-----\n")
        .getBytes(StandardCharsets.US_ASCII);
    private static final String PUBLIC_KEY =
        "ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIJUX7VqzN8nZ0xQ2kYH7cX0mQn7eQw2m5p6r8s9t0u1 phone";

    @Test
    public void firstUseGeneratesEd25519AndStoresCiphertext() {
        MemoryPersistence persistence = new MemoryPersistence();
        AndroidKeystoreDeviceSshKeyStore store = new AndroidKeystoreDeviceSshKeyStore(
            persistence, new Base64Crypto());
        CountingGenerator generator = new CountingGenerator(material());
        MemoryFiles files = new MemoryFiles();
        DeviceSshKeyManager manager = new DeviceSshKeyManager(store, generator, files);

        Assert.assertEquals(PUBLIC_KEY, manager.prepareForConnection());

        Assert.assertEquals(1, generator.count);
        Assert.assertFalse(persistence.onlyValue().contains("OPENSSH PRIVATE KEY"));
        Assert.assertArrayEquals(PRIVATE_KEY, files.values.get(PRIVATE_PATH));
        Assert.assertEquals(PUBLIC_KEY + "\n",
            new String(files.values.get(PUBLIC_PATH), StandardCharsets.UTF_8));
    }

    @Test
    public void existingIdentityDoesNotRegenerate() {
        MemoryStore store = new MemoryStore(material());
        CountingGenerator generator = new CountingGenerator(material());
        DeviceSshKeyManager manager = new DeviceSshKeyManager(store, generator, new MemoryFiles());

        manager.prepareForConnection();

        Assert.assertEquals(0, generator.count);
    }

    @Test
    public void prepareDeletesStalePlaintextBeforeStaging() {
        MemoryFiles files = new MemoryFiles();
        files.values.put(PRIVATE_PATH, "stale".getBytes(StandardCharsets.UTF_8));
        DeviceSshKeyManager manager = new DeviceSshKeyManager(
            new MemoryStore(material()), new CountingGenerator(material()), files);

        manager.prepareForConnection();

        Assert.assertEquals("delete:" + PRIVATE_PATH, files.events.get(0));
        Assert.assertEquals("write:" + PRIVATE_PATH, files.events.get(1));
        Assert.assertArrayEquals(PRIVATE_KEY, files.values.get(PRIVATE_PATH));
    }

    @Test
    public void stagedPrivateKeyIsOwnerOnly() {
        MemoryFiles files = new MemoryFiles();
        DeviceSshKeyManager manager = new DeviceSshKeyManager(
            new MemoryStore(material()), new CountingGenerator(material()), files);

        manager.prepareForConnection();

        Assert.assertTrue(files.ownerOnly.contains(PRIVATE_PATH));
    }

    @Test
    public void generationFailureLeavesNoPartialIdentity() {
        MemoryStore store = new MemoryStore(null);
        MemoryFiles files = new MemoryFiles();
        DeviceSshKeyManager manager = new DeviceSshKeyManager(store, () -> {
            throw new IllegalStateException("ssh-keygen failed");
        }, files);

        try {
            manager.prepareForConnection();
            Assert.fail("Expected generation failure");
        } catch (IllegalStateException expected) {
            Assert.assertEquals("ssh-keygen failed", expected.getMessage());
        }

        Assert.assertNull(store.material);
        Assert.assertFalse(files.values.containsKey(PRIVATE_PATH));
    }

    @Test
    public void recoveryRequiresExplicitReset() {
        MemoryStore store = new MemoryStore(null);
        store.recoveryFailure = true;
        MemoryFiles files = new MemoryFiles();
        DeviceSshKeyManager manager = new DeviceSshKeyManager(
            store, new CountingGenerator(material()), files);

        try {
            manager.prepareForConnection();
            Assert.fail("Expected recovery requirement");
        } catch (DeviceKeyRecoveryRequiredException expected) {
            Assert.assertEquals(0, store.deleteCount);
        }

        manager.resetAfterConfirmation();
        Assert.assertEquals(1, store.deleteCount);
        Assert.assertTrue(files.events.contains("delete:" + PRIVATE_PATH));
        Assert.assertTrue(files.events.contains("delete:" + PUBLIC_PATH));
    }

    @Test public void probeOnlyStagesAnExistingPrivateKey() {
        CountingGenerator generator = new CountingGenerator(material());
        MemoryStore store = new MemoryStore(null);
        MemoryFiles files = new MemoryFiles();
        DeviceSshKeyManager manager = new DeviceSshKeyManager(store, generator, files);
        for (boolean recovery : new boolean[]{false, true}) {
            store.recoveryFailure = recovery;
            try {
                manager.stageExistingPrivateKey();
                Assert.fail("Expected missing or unrecoverable key to stop the probe");
            } catch (IllegalStateException expected) {
                Assert.assertEquals(0, generator.count);
                Assert.assertNull(store.material);
                Assert.assertTrue(files.values.isEmpty());
            }
        }
        store.recoveryFailure = false;
        store.material = material();
        manager.stageExistingPrivateKey();
        Assert.assertEquals(0, generator.count);
        Assert.assertTrue(files.ownerOnly.contains(PRIVATE_PATH));
        Assert.assertArrayEquals(PRIVATE_KEY, files.values.get(PRIVATE_PATH));
        Assert.assertFalse(files.values.containsKey(PUBLIC_PATH));
        manager.clearStagedPrivateKey();
        Assert.assertTrue(files.values.isEmpty());
    }

    @Test public void missingWrappingKeyFailsClosedWithoutAReplacement() {
        MemoryPersistence persistence = new MemoryPersistence();
        Base64Crypto crypto = new Base64Crypto();
        AndroidKeystoreDeviceSshKeyStore store = new AndroidKeystoreDeviceSshKeyStore(persistence, crypto);
        MemoryFiles files = new MemoryFiles();
        CountingGenerator generator = new CountingGenerator(material());
        DeviceSshKeyManager manager = new DeviceSshKeyManager(store, generator, files);
        store.put(material());
        String original = persistence.onlyValue();
        crypto.missingWrappingKey = true;
        try {
            manager.stageExistingPrivateKey();
            Assert.fail("Missing wrapping key must stop probe");
        } catch (DeviceKeyRecoveryRequiredException expected) {
            Assert.assertTrue(crypto.missingWrappingKey);
            Assert.assertEquals(0, generator.count);
            Assert.assertTrue(files.values.isEmpty());
            Assert.assertEquals(original, persistence.onlyValue());
        }
        Assert.assertEquals(PUBLIC_KEY, manager.prepareForConnection());
        Assert.assertFalse(crypto.missingWrappingKey);
    }

    private static DeviceSshKeyMaterial material() {
        return new DeviceSshKeyMaterial(PRIVATE_KEY, PUBLIC_KEY);
    }

    private static final class CountingGenerator implements DeviceSshKeyManager.Generator {
        private final DeviceSshKeyMaterial material;
        private int count;
        private CountingGenerator(DeviceSshKeyMaterial material) { this.material = material; }
        @Override public DeviceSshKeyMaterial generate() { count++; return material; }
    }

    private static final class MemoryStore implements DeviceSshKeyStore {
        private DeviceSshKeyMaterial material;
        private boolean recoveryFailure;
        private int deleteCount;
        private MemoryStore(DeviceSshKeyMaterial material) { this.material = material; }
        @Override public DeviceSshKeyMaterial get() {
            if (recoveryFailure) throw new DeviceKeyRecoveryRequiredException("recover", new Exception());
            return material;
        }
        @Override public DeviceSshKeyMaterial getExisting() { return get(); }
        @Override public void put(DeviceSshKeyMaterial value) { material = value; }
        @Override public void delete() { deleteCount++; material = null; recoveryFailure = false; }
    }

    private static final class MemoryFiles implements DeviceSshKeyManager.StagingFiles {
        private final Map<String, byte[]> values = new HashMap<>();
        private final Set<String> ownerOnly = new HashSet<>();
        private final List<String> events = new ArrayList<>();
        @Override public void delete(String path) { events.add("delete:" + path); values.remove(path); }
        @Override public void writeAtomic(String path, byte[] value) {
            events.add("write:" + path); values.put(path, value.clone());
        }
        @Override public void setOwnerOnly(String path) { ownerOnly.add(path); }
    }

    private static final class MemoryPersistence implements AndroidKeystoreDeviceSshKeyStore.Persistence {
        private final Map<String, String> values = new HashMap<>();
        @Override public void put(String key, String value) { values.put(key, value); }
        @Override public String get(String key) { return values.get(key); }
        @Override public void remove(String key) { values.remove(key); }
        private String onlyValue() { return values.values().iterator().next(); }
    }

    private static final class Base64Crypto implements AndroidKeystoreDeviceSshKeyStore.Crypto {
        @Override public String encrypt(byte[] plaintext) {
            return Base64.getEncoder().encodeToString(plaintext);
        }
        boolean missingWrappingKey;
        @Override public byte[] decryptExisting(String ciphertext) {
            if (missingWrappingKey) throw new IllegalStateException("missing key");
            return Base64.getDecoder().decode(ciphertext);
        }
        @Override public byte[] decrypt(String ciphertext) {
            missingWrappingKey = false;
            return Base64.getDecoder().decode(ciphertext);
        }
    }
}
