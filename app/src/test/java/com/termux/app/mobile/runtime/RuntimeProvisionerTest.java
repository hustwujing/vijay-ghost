package com.termux.app.mobile.runtime;

import com.termux.app.mobile.shortcut.ConnectionShortcut;

import org.junit.Assert;
import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HashMap;
import java.util.Map;

public class RuntimeProvisionerTest {

    @Test
    public void provisionsVerifiedAssetAndIsIdempotent() throws Exception {
        byte[] script = "#!/bin/sh\necho ready\n".getBytes(StandardCharsets.UTF_8);
        String manifest = manifest("bin/phone-tunnel", sha256(script));
        MemoryFiles files = new MemoryFiles();
        RuntimeProvisioner provisioner = provisioner(manifest, script, files, true, new FakeRunner());

        provisioner.provision();
        provisioner.provision();

        Assert.assertArrayEquals(script, files.values.get("bin/phone-tunnel"));
        Assert.assertEquals(1, files.writeCount);
        Assert.assertTrue(files.executable.get("bin/phone-tunnel"));
    }

    @Test
    public void rejectsChecksumMismatchBeforeWriting() {
        byte[] script = "tampered".getBytes(StandardCharsets.UTF_8);
        MemoryFiles files = new MemoryFiles();
        RuntimeProvisioner provisioner = provisioner(manifest("bin/phone-tunnel", sixtyFour('0')),
            script, files, true, new FakeRunner());

        try {
            provisioner.provision();
            Assert.fail("Expected checksum mismatch");
        } catch (IllegalStateException expected) {
            Assert.assertTrue(expected.getMessage().contains("checksum"));
        }

        Assert.assertEquals(0, files.writeCount);
    }

    @Test
    public void incompleteOnboardingCannotStartTunnel() {
        FakeRunner runner = new FakeRunner();
        RuntimeProvisioner provisioner = provisioner(manifest("bin/phone-tunnel", sha256(new byte[]{1})),
            new byte[]{1}, new MemoryFiles(), false, runner);

        Assert.assertFalse(provisioner.start());
        Assert.assertEquals(0, runner.startCount);
    }

    @Test
    public void completeOnboardingControlsTunnelLifecycle() {
        FakeRunner runner = new FakeRunner();
        RuntimeProvisioner provisioner = provisioner(manifest("bin/phone-tunnel", sha256(new byte[]{1})),
            new byte[]{1}, new MemoryFiles(), true, runner);

        Assert.assertTrue(provisioner.start());
        Assert.assertEquals(RuntimeProvisioner.Status.RUNNING, provisioner.status());
        provisioner.stop();
        Assert.assertEquals(RuntimeProvisioner.Status.STOPPED, provisioner.status());
    }

    @Test
    public void configureWritesValidatedRelaySettings() {
        MemoryFiles files = new MemoryFiles();
        RuntimeProvisioner provisioner = provisioner(manifest("bin/phone-tunnel", sha256(new byte[]{1})),
            new byte[]{1}, files, true, new FakeRunner());

        provisioner.configure("wujing03", 22022);

        String configuration = new String(files.values.get("config/mobile-relay/config.env"), StandardCharsets.UTF_8);
        Assert.assertEquals("AD_ACCOUNT='wujing03'\nPHONE_RELAY_PORT='22022'\n", configuration);
    }

    @Test
    public void configureAcceptsUnallocatedDynamicPort() {
        RuntimeProvisioner provisioner = provisioner(manifest("bin/phone-tunnel", sha256(new byte[]{1})),
            new byte[]{1}, new MemoryFiles(), true, new FakeRunner());

        provisioner.configure("wujing03", 0);
    }

    @Test
    public void readsOnlyValidAllocatedPorts() {
        MemoryFiles files = new MemoryFiles();
        RuntimeProvisioner provisioner = provisioner(manifest("bin/phone-tunnel", sha256(new byte[]{1})),
            new byte[]{1}, files, true, new FakeRunner());

        files.values.put("state/mobile-relay/allocated-port", "43127\n".getBytes(StandardCharsets.US_ASCII));
        Assert.assertEquals(43127, provisioner.getAllocatedPort());
        files.values.put("state/mobile-relay/allocated-port", "0\n".getBytes(StandardCharsets.US_ASCII));
        Assert.assertEquals(0, provisioner.getAllocatedPort());
        files.values.put("state/mobile-relay/allocated-port", "not-a-port\n".getBytes(StandardCharsets.US_ASCII));
        Assert.assertEquals(0, provisioner.getAllocatedPort());
    }

    @Test
    public void activePortRejectsStaleStateAndAcceptsLiveTunnel() {
        MemoryFiles files = new MemoryFiles();
        FakeRunner runner = new FakeRunner();
        RuntimeProvisioner provisioner = provisioner(manifest("bin/phone-tunnel", sha256(new byte[]{1})),
            new byte[]{1}, files, true, runner);
        files.values.put("state/mobile-relay/allocated-port", "43127\n".getBytes(StandardCharsets.US_ASCII));

        Assert.assertEquals(0, provisioner.getActiveAllocatedPort());
        runner.start();
        Assert.assertEquals(43127, provisioner.getActiveAllocatedPort());
    }

    @Test
    public void backgroundCommandsReceiveTermuxEnvironment() {
        Map<String, String> environment = RuntimeProvisioner.termuxCommandEnvironment();

        Assert.assertEquals("/data/data/com.termux/files/home", environment.get("HOME"));
        Assert.assertEquals("/data/data/com.termux/files/usr", environment.get("PREFIX"));
        Assert.assertEquals("/data/data/com.termux/files/usr/bin", environment.get("PATH"));
        Assert.assertEquals("/data/data/com.termux/files/usr/tmp", environment.get("TMPDIR"));
    }

    @Test
    public void connectionConfigUsesRelayAndSelectedTarget() {
        MemoryFiles files = new MemoryFiles();
        RuntimeProvisioner provisioner = provisioner(manifest("bin/phone-tunnel", sha256(new byte[]{1})),
            new byte[]{1}, files, true, new FakeRunner());

        provisioner.configureConnection("wujing03",
            new ConnectionShortcut("gpu", "GPU", "gpu.internal", "deploy"));

        String ssh = new String(files.values.get("config/mobile-relay/ssh_config"), StandardCharsets.UTF_8);
        Assert.assertTrue(ssh.contains("HostName relay.bilibili.co"));
        Assert.assertTrue(ssh.contains("User wujing03"));
        Assert.assertTrue(ssh.contains("HostName gpu.internal"));
        Assert.assertTrue(ssh.contains("User deploy"));
        Assert.assertTrue(ssh.contains("ProxyCommand ~/.local/bin/relay-proxy"));
    }

    @Test(expected = IllegalArgumentException.class)
    public void configureRejectsShellInjection() {
        provisioner(manifest("bin/phone-tunnel", sha256(new byte[]{1})), new byte[]{1},
            new MemoryFiles(), true, new FakeRunner()).configure("bad'; rm -rf x", 22022);
    }

    private static RuntimeProvisioner provisioner(String manifest, byte[] asset, MemoryFiles files,
                                                  boolean complete, FakeRunner runner) {
        return new RuntimeProvisioner(
            path -> path.endsWith("runtime-manifest.json") ? manifest.getBytes(StandardCharsets.UTF_8) : asset,
            files,
            () -> complete,
            runner
        );
    }

    private static String manifest(String path, String checksum) {
        return "{\"version\":1,\"requiredPackages\":[\"openssh\"],\"files\":[{" +
            "\"path\":\"" + path + "\",\"sha256\":\"" + checksum + "\",\"executable\":true}]}";
    }

    private static String sha256(byte[] value) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(value);
            StringBuilder result = new StringBuilder();
            for (byte item : digest) result.append(String.format("%02x", item & 0xff));
            return result.toString();
        } catch (Exception error) {
            throw new AssertionError(error);
        }
    }

    private static String sixtyFour(char value) {
        return new String(new char[64]).replace('\0', value);
    }

    private static final class MemoryFiles implements RuntimeProvisioner.RuntimeFiles {
        private final Map<String, byte[]> values = new HashMap<>();
        private final Map<String, Boolean> executable = new HashMap<>();
        private int writeCount;

        @Override
        public byte[] read(String path) {
            return values.get(path);
        }

        @Override
        public void writeAtomic(String path, byte[] value) {
            values.put(path, value.clone());
            writeCount++;
        }

        @Override
        public void setExecutable(String path, boolean value) {
            executable.put(path, value);
        }
    }

    private static final class FakeRunner implements RuntimeProvisioner.CommandRunner {
        private int startCount;
        private RuntimeProvisioner.Status status = RuntimeProvisioner.Status.STOPPED;

        @Override
        public boolean start() {
            startCount++;
            status = RuntimeProvisioner.Status.RUNNING;
            return true;
        }

        @Override
        public void stop() {
            status = RuntimeProvisioner.Status.STOPPED;
        }

        @Override
        public RuntimeProvisioner.Status status() {
            return status;
        }
    }
}
