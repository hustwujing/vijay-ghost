package com.termux.app.mobile.runtime;

import com.termux.app.mobile.shortcut.ConnectionShortcut;

import org.junit.Assert;
import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HashMap;
import java.util.Map;

public class RuntimeProvisionerTest {

    @Test public void lanSshOnlyChangesTheSelectedTarget() {
        MemoryFiles files = new MemoryFiles();
        RuntimeProvisioner provisioner = new RuntimeProvisioner(path -> new byte[0], files, () -> true, new FakeRunner());
        ConnectionShortcut normal = new ConnectionShortcut("mac", "Mac", "192.168.43.17", "alice");
        ConnectionShortcut direct = new ConnectionShortcut("mac", "Mac", ConnectionShortcut.Type.SSH,
            normal.getHost(), normal.getUser(), true);
        String path = "config/mobile-relay/targets/mac.conf";
        provisioner.configureConnection("account", normal);
        String original = text(files, path);
        String relay = text(files, "config/mobile-relay/ssh_config");
        Assert.assertTrue(original.contains("ProxyCommand ~/.local/bin/relay-proxy %h %p"));
        provisioner.configureConnection("account", direct);
        String local = text(files, path);
        Assert.assertTrue(local.contains("HostName 192.168.43.17"));
        Assert.assertFalse(local.contains("ProxyCommand"));
        Assert.assertTrue(local.contains("HostKeyAlias vg-lan-192.168.43.17"));
        Assert.assertTrue(local.contains("StrictHostKeyChecking ask"));
        Assert.assertNotEquals(socketPath(original), socketPath(local));
        Assert.assertEquals(relay, text(files, "config/mobile-relay/ssh_config"));
        provisioner.configureConnection("account", normal);
        Assert.assertEquals(original, text(files, path));
    }

    @Test public void editedTargetAndAccountNeverReuseTheOldControlSocket() {
        MemoryFiles files = new MemoryFiles();
        RuntimeProvisioner provisioner = new RuntimeProvisioner(path -> new byte[0], files, () -> true, new FakeRunner());
        ConnectionShortcut first = new ConnectionShortcut("same-id", "server", "host-a", "alice");
        provisioner.configureConnection("account-a", first);
        String original = socketPath(text(files, "config/mobile-relay/targets/same-id.conf"));
        provisioner.configureConnection("account-a", new ConnectionShortcut("same-id", "server", "host-b", "alice"));
        Assert.assertNotEquals(original, socketPath(text(files, "config/mobile-relay/targets/same-id.conf")));
        provisioner.configureConnection("account-b", first);
        Assert.assertNotEquals(original, socketPath(text(files, "config/mobile-relay/targets/same-id.conf")));
    }

    private static String socketPath(String config) {
        for(String line:config.split("\n")) if(line.trim().startsWith("ControlPath ")) return line.trim();
        throw new AssertionError("Missing control path");
    }

    @Test
    public void bastionUsesMenuCommandWithoutTargetSshConfig() {
        MemoryFiles files = new MemoryFiles();
        RuntimeProvisioner provisioner = provisioner(manifest("bin/phone-tunnel", sha256(new byte[]{1})),
            new byte[]{1}, files, true, new FakeRunner());
        ConnectionShortcut shortcut = new ConnectionShortcut("bastion", "Bastion",
            ConnectionShortcut.Type.BASTION, "ali-sh-updream-gpu-dev-01", "");
        provisioner.configureConnection("tester", shortcut);
        Assert.assertFalse(files.values.containsKey("config/mobile-relay/targets/bastion.conf"));
        Assert.assertTrue(provisioner.getConnectionCommand(shortcut).endsWith("/connect-bastion"));
        Assert.assertArrayEquals(new String[]{"ali-sh-updream-gpu-dev-01"},
            provisioner.getConnectionArguments(shortcut));
    }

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

        Assert.assertEquals("/data/data/com.vghost/files/home", environment.get("HOME"));
        Assert.assertEquals("/data/data/com.vghost/files/usr", environment.get("PREFIX"));
        Assert.assertEquals("/data/data/com.vghost/files/usr/bin", environment.get("PATH"));
        Assert.assertEquals("/data/data/com.vghost/files/usr/tmp", environment.get("TMPDIR"));
    }

    @Test
    public void connectionConfigsAreIsolatedPerShortcut() {
        MemoryFiles files = new MemoryFiles();
        RuntimeProvisioner provisioner = provisioner(manifest("bin/phone-tunnel", sha256(new byte[]{1})),
            new byte[]{1}, files, true, new FakeRunner());

        ConnectionShortcut gpu = new ConnectionShortcut("gpu-1", "GPU", "gpu.internal", "deploy");
        ConnectionShortcut db = new ConnectionShortcut("db-2", "DB", "db.internal", "reader");
        provisioner.configureConnection("wujing03", gpu);
        provisioner.configureConnection("wujing03", db);

        String relay = text(files, "config/mobile-relay/ssh_config");
        String gpuConfig = text(files, "config/mobile-relay/targets/gpu-1.conf");
        String dbConfig = text(files, "config/mobile-relay/targets/db-2.conf");
        Assert.assertTrue(relay.contains("HostName relay.bilibili.co"));
        Assert.assertTrue(relay.contains("User wujing03"));
        Assert.assertFalse(relay.contains("gpu.internal"));
        Assert.assertTrue(gpuConfig.contains("Include ~/.local/config/mobile-relay/ssh_config"));
        Assert.assertTrue(gpuConfig.contains("HostName gpu.internal"));
        Assert.assertTrue(gpuConfig.contains("User deploy"));
        Assert.assertTrue(gpuConfig.contains("IdentityFile ~/.local/state/mobile-relay/device-id_ed25519"));
        Assert.assertTrue(gpuConfig.contains("ControlPath ~/.ssh/sockets/t-"));
        Assert.assertFalse(gpuConfig.contains("db.internal"));
        Assert.assertTrue(dbConfig.contains("HostName db.internal"));
        Assert.assertTrue(dbConfig.contains("User reader"));
        Assert.assertNotEquals(socketPath(gpuConfig), socketPath(dbConfig));
        Assert.assertEquals("/data/data/com.vghost/files/home/.local/bin/connect-target",
            provisioner.getConnectionCommand(gpu));
        Assert.assertArrayEquals(new String[]{"gpu-1"}, provisioner.getConnectionArguments(gpu));
    }

    @Test(expected = IllegalStateException.class)
    public void connectionCommandRejectsUnconfiguredShortcut() {
        RuntimeProvisioner provisioner = provisioner(manifest("bin/phone-tunnel", sha256(new byte[]{1})),
            new byte[]{1}, new MemoryFiles(), true, new FakeRunner());

        provisioner.getConnectionCommand(new ConnectionShortcut("missing", "Missing", "host", "user"));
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

    private static String text(MemoryFiles files, String path) {
        return new String(files.values.get(path), StandardCharsets.UTF_8);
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
