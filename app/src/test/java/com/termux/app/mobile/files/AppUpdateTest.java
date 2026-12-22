package com.termux.app.mobile.files;

import static org.junit.Assert.*;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28, application = android.app.Application.class)
public class AppUpdateTest {
    @org.junit.Rule
    public org.junit.rules.TemporaryFolder temp = new org.junit.rules.TemporaryFolder();

    @Test
    public void sameVersionNameStillIdentifiesTheBuild() throws Exception {
        assertEquals("0.5.2 (21)", new AppUpdate(manifest(21, 3, HASH)).versionLabel());
        assertEquals("0.5.2 (22)", new AppUpdate(manifest(22, 3, HASH)).versionLabel());
    }

    @Test
    public void resumeReadsOnlySuffixAndRejectsCorruptRetainedBytes() throws Exception {
        java.io.File server = new java.io.File("/usr/libexec/sftp-server");
        org.junit.Assume.assumeTrue(server.canExecute());
        java.io.File root = temp.newFolder();
        AppUpdate update = new AppUpdate(manifest(15, 3, HASH));
        java.nio.file.Path apk = root.toPath().resolve(update.path());
        java.nio.file.Files.createDirectories(apk.getParent());
        // Only the suffix is correct on the server. Restarting at zero would fail the digest.
        java.nio.file.Files.write(apk, new byte[] {'x', 'b', 'c'});
        java.io.File part = temp.newFile();
        java.nio.file.Files.write(part.toPath(), new byte[] {'a'});
        try (SftpClient s =
                new SftpClient(
                        new ProcessBuilder(server.getPath(), "-R").directory(root).start())) {
            java.util.List<Integer> progress = new java.util.ArrayList<>();
            assertEquals(HASH, update.resume(s, part, progress::add));
            assertEquals(Integer.valueOf(33), progress.get(0));
            assertEquals(Integer.valueOf(100), progress.get(progress.size() - 1));
            for (byte[] bad : new byte[][] {{'z'}, {'x', 'b', 'c'}, {'a', 'b', 'c', 'd'}}) {
                java.nio.file.Files.write(part.toPath(), bad);
                assertThrows(SecurityException.class, () -> update.resume(s, part, p -> {}));
                assertFalse(part.exists());
            }
        }
    }

    @Test
    public void foregroundServiceWaitsForLastJobAndHandlesFastCompletion() {
        android.app.Application context = org.robolectric.RuntimeEnvironment.getApplication();
        TransferService.Lease first = TransferService.begin(context, "文件");
        TransferService.Lease second = TransferService.begin(context, "应用更新");
        org.robolectric.android.controller.ServiceController<TransferService> controller =
                org.robolectric.Robolectric.buildService(TransferService.class).create();
        TransferService service = controller.get();
        android.content.Intent intent = new android.content.Intent(context, TransferService.class);
        try {
            assertEquals(
                    android.app.Service.START_NOT_STICKY, service.onStartCommand(intent, 0, 1));
            first.progress(50);
            first.progress(37, "校验中", true);
            android.app.Notification progress = org.robolectric.Shadows.shadowOf(service).getLastForegroundNotification();
            assertEquals(37,progress.extras.getInt(android.app.Notification.EXTRA_PROGRESS));
            assertTrue(service.cpuHeld());
            first.close();
            first.close();
            assertNotNull(
                    org.robolectric.Shadows.shadowOf(service).getLastForegroundNotification());
            assertFalse(org.robolectric.Shadows.shadowOf(service).isStoppedBySelf());
            second.close();
            assertTrue(org.robolectric.Shadows.shadowOf(service).isStoppedBySelf());
            assertFalse(service.cpuHeld());
            service.onStartCommand(intent, 0, 2);
            assertEquals(2, org.robolectric.Shadows.shadowOf(service).getStopSelfResultId());
        } finally {
            first.close();
            second.close();
            controller.destroy();
        }
    }

    @Test
    public void readPrivateManifestOverLocalSftp() throws Exception {
        java.io.File server = new java.io.File("/usr/libexec/sftp-server");
        org.junit.Assume.assumeTrue(server.canExecute());
        java.io.File root = temp.newFolder();
        java.nio.file.Path dir =
                java.nio.file.Files.createDirectories(root.toPath().resolve(AppUpdate.ROOT));
        java.nio.file.Path json = dir.resolve("latest.json");
        java.nio.file.Files.write(json, manifest(15, 3, HASH).getBytes("UTF-8"));
        try (SftpClient s =
                new SftpClient(
                        new ProcessBuilder(server.getPath(), "-R").directory(root).start())) {
            assertEquals("改进连接", AppUpdate.check(s).notes);
            java.nio.file.Files.write(json, new byte[16385]);
            assertThrows(java.io.IOException.class, () -> AppUpdate.check(s));
        }
    }

    @Test
    public void machineBindingAndRateLimit() {
        com.termux.app.mobile.shortcut.ConnectionShortcut first =
                new com.termux.app.mobile.shortcut.ConnectionShortcut(
                        "mac", "Mac", "mini", "owner");
        com.termux.app.mobile.shortcut.ConnectionShortcut replacement =
                new com.termux.app.mobile.shortcut.ConnectionShortcut(
                        "mac", "Mac", "other", "owner");
        assertNotEquals(
                UpdateController.identity("user", first),
                UpdateController.identity("user", replacement));
        assertNotEquals(
                UpdateController.identity("user", first),
                UpdateController.identity("other", first));
        assertTrue(UpdateController.due(10, 0, 100));
        assertFalse(UpdateController.due(109, 10, 100));
        assertTrue(UpdateController.due(110, 10, 100));
        assertTrue(UpdateController.due(1, 10, 100));
    }

    private static final String HASH =
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad";

    private String manifest(int code, long size, String hash) {
        return "{\"code\":"
                + code
                + ",\"name\":\"0.5.2\",\"size\":"
                + size
                + ",\"sha256\":\""
                + hash
                + "\",\"notes\":\"改进连接\"}";
    }

    @Test
    public void manifestIsBoundedAndNeverSuppliesAPath() throws Exception {
        AppUpdate u = new AppUpdate(manifest(15, 3, HASH));
        assertTrue(u.newer(14));
        assertFalse(u.newer(15));
        assertFalse(u.newer(16));
        assertEquals(AppUpdate.ROOT + HASH + ".apk", u.path());
        for (String bad :
                new String[] {
                    manifest(15, 0, HASH),
                    manifest(15, 1L << 30, HASH),
                    manifest(15, 3, "../x"),
                    manifest(-1, 3, HASH)
                }) assertThrows(Exception.class, () -> new AppUpdate(bad));
    }

    @Test
    public void rejectsCorruptionAndWrongIdentity() throws Exception {
        AppUpdate u = new AppUpdate(manifest(15, 3, HASH));
        String pin = AppUpdate.PIN;
        assertTrue(u.matches("com.vghost", 15, "0.5.2", pin, pin, HASH));
        assertFalse(u.matches("com.other", 15, "0.5.2", pin, pin, HASH));
        assertFalse(u.matches("com.vghost", 14, "0.5.2", pin, pin, HASH));
        assertFalse(u.matches("com.vghost", 15, "0.5.2", HASH, HASH, HASH));
        assertFalse(u.matches("com.vghost", 15, "0.5.2", pin, HASH, HASH));
        assertFalse(u.matches("com.vghost", 15, "0.5.2", pin, pin, pin));
    }
}
