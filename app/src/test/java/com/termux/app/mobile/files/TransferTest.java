package com.termux.app.mobile.files;

import static org.junit.Assert.*;

import android.content.*;
import android.net.Uri;

import com.termux.app.mobile.files.TransferQueue.Job;

import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.Config;

import java.io.*;
import java.nio.file.Files;
import java.util.*;

import javax.crypto.spec.SecretKeySpec;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28)
public class TransferTest {
    @Rule public org.junit.rules.TemporaryFolder tmp = new org.junit.rules.TemporaryFolder();

    TransferQueue queue(String owner) {
        return new TransferQueue(
                RuntimeEnvironment.getApplication(), owner, new SecretKeySpec(new byte[32], "AES"));
    }

    @Test
    public void missingKeyCannotReplaceEncryptedState() throws Exception {
        TransferQueue q = queue("one");
        File empty = tmp.newFolder();
        assertSame(q.key, TransferQueue.resolveKey(empty, null, () -> q.key));
        for (String name : Arrays.asList("a.job", "a.job.bak", "grants", "grants.bak", "a.job.new", "")) {
            File dir = tmp.newFolder();
            if (name.isEmpty()) assertTrue(dir.delete());
            else assertTrue(new File(dir, name).createNewFile());
            try {
                TransferQueue.resolveKey(dir, null, () -> { throw new AssertionError(); });
                fail();
            } catch (IOException expected) {
            }
            assertSame(q.key, TransferQueue.resolveKey(dir, q.key, () -> { throw new AssertionError(); }));
        }
    }

    @Test
    public void incompleteScanKeepsGrantUntilReadable() throws Exception {
        TransferQueue q = queue("one");
        File grants = new File(q.dir, "grants");
        String uri = "content://example/file";
        Files.write(grants.toPath(), TransferQueue.seal(q.key, new org.json.JSONObject().put(uri, true).toString()));
        File job = new File(q.dir, "a.job");
        Files.write(job.toPath(), new byte[1]);
        q.releaseUnused();
        assertTrue(TransferQueue.unseal(q.key, Files.readAllBytes(grants.toPath())).contains("example"));
        assertTrue(job.delete());
        q.releaseUnused();
        assertEquals("{}", TransferQueue.unseal(q.key, Files.readAllBytes(grants.toPath())));
    }

    @Test
    public void strictCommand() {
        List<String> args =
                SftpClient.command(
                                new com.termux.app.mobile.shortcut.ConnectionShortcut(
                                        "mac", "Mac", "raw_host", "raw_user"))
                        .command();
        assertEquals(
                Arrays.asList("-s", "target", "sftp"), args.subList(args.size() - 3, args.size()));
        assertTrue(
                args.containsAll(
                        Arrays.asList(
                                "StrictHostKeyChecking=yes",
                                "BatchMode=yes",
                                "IdentitiesOnly=yes",
                                "ControlPath=none")));
        assertFalse(args.toString().contains("raw_"));
    }

    @Test
    public void restartAfterPublishWithDamagedSibling() throws Exception {
        TransferQueue q = queue("one");
        Job healthy = q.add("", "ok.apk", null),
                bad = q.add("", "bad", null),
                stale = q.add("", "stale", null);
        stale.data.put("start", 1);
        q.save(stale);
        assertTrue(q.part(stale).createNewFile());
        Files.write(q.record(bad).getBaseFile().toPath(), new byte[3]);
        byte[] data = {1, 2, 3};
        String hash =
                TransferQueue.hex(java.security.MessageDigest.getInstance("SHA-256").digest(data));
        healthy.data.put("size", 3).put("pending", hash);
        q.save(healthy);
        Files.write(q.part(healthy).toPath(), data);
        q.result(healthy).getParentFile().mkdirs();
        assertTrue(q.part(healthy).renameTo(q.result(healthy)));
        TransferQueue restarted = queue("one");
        List<Job> jobs = restarted.restore();
        assertTrue(restarted.partialRecovery);
        assertFalse(q.part(stale).exists());
        assertEquals(1, jobs.size());
        assertEquals(hash, jobs.get(0).value("done"));
        restarted.discard(jobs.get(0));
        assertFalse(q.result(healthy).exists());
    }

    @Test
    public void alteredPendingPublishNeverOpensAndCanBeRemoved() throws Exception {
        TransferQueue q = queue("one");
        Job j = q.add("", "app.apk", null);
        j.data.put("size", 3)
                .put(
                        "pending",
                        TransferQueue.hex(
                                java.security.MessageDigest.getInstance("SHA-256")
                                        .digest(new byte[] {1, 2, 3})));
        q.save(j);
        q.result(j).getParentFile().mkdirs();
        Files.write(q.result(j).toPath(), new byte[] {1, 2, 4});
        TransferQueue restarted = queue("one");
        Job recovered = restarted.restore().get(0);
        assertTrue(restarted.partialRecovery);
        assertFalse(recovered.data.has("done"));
        restarted.discard(recovered);
        assertFalse(q.result(j).exists());
    }

    @Test
    public void readOnlyInstaller() {
        Intent i = RemoteFilesActivity.view(Uri.parse("content://example/build.apk"), true);
        assertEquals(Intent.ACTION_VIEW, i.getAction());
        assertEquals(Intent.FLAG_GRANT_READ_URI_PERMISSION, i.getFlags());
        assertEquals("application/vnd.android.package-archive", i.getType());
    }

    SftpClient server() throws Exception {
        File server = new File("/usr/libexec/sftp-server");
        if (!server.exists()) server = new File("/usr/lib/openssh/sftp-server");
        Assume.assumeTrue(server.canExecute());
        return new SftpClient(
                new ProcessBuilder(server.getPath()).directory(tmp.getRoot()).start());
    }

    // Observe only SSH_FXP_READ offsets on the isolated SFTP test server.
    private SftpClient tracingServer(List<Long> offsets) throws Exception {
        File binary = new File("/usr/libexec/sftp-server");
        if (!binary.exists()) binary = new File("/usr/lib/openssh/sftp-server");
        Assume.assumeTrue(binary.canExecute());
        Process child = new ProcessBuilder(binary.getPath()).directory(tmp.getRoot()).start();
        return new SftpClient(new Process() {
            public OutputStream getOutputStream() {
                return new ByteArrayOutputStream() {
                    @Override public void flush() throws IOException {
                        DataInputStream packet = new DataInputStream(new ByteArrayInputStream(buf, 0, count));
                        packet.readInt();
                        if (packet.readUnsignedByte() == 5) {
                            packet.readInt();
                            packet.skipBytes(packet.readInt());
                            offsets.add(packet.readLong());
                        }
                        writeTo(child.getOutputStream());
                        child.getOutputStream().flush();
                        reset();
                    }
                };
            }
            public InputStream getInputStream() { return child.getInputStream(); }
            public InputStream getErrorStream() { return child.getErrorStream(); }
            public int waitFor() throws InterruptedException { return child.waitFor(); }
            public int exitValue() { return child.exitValue(); }
            public void destroy() { child.destroy(); }
        });
    }

    @Test public void repeatedPauseResumesAtSavedRemoteOffset() throws Exception {
        byte[] data = new byte[TransferQueue.BLOCK * 9 + 57];
        new Random(904).nextBytes(data);
        Files.write(tmp.newFile("resume.bin").toPath(), data);
        TransferQueue q = queue("resume");
        Job job = q.add("", "resume.bin", null);
        for (int block : new int[]{3, 7, 10}) {
            List<Long> offsets = new ArrayList<>();
            List<Long> shown = new ArrayList<>();
            long start = q.part(job).length();
            final Job current = job;
            try (SftpClient s = tracingServer(offsets)) {
                q.run(current, s, (pos,total) -> {
                    shown.add(pos);
                    if (pos >= block * TransferQueue.BLOCK) current.stopped = true;
                });
                assertEquals(10, block);
            } catch (InterruptedIOException expected) {
                assertNotEquals(10, block);
            }
            assertEquals(start, (long) offsets.get(0));
            assertFalse(shown.isEmpty());
            assertTrue(shown.get(0) >= start);
            if (block != 10) {
                job = q.restore().get(0);
                assertEquals(block * TransferQueue.BLOCK, q.part(job).length());
            }
        }
        assertArrayEquals(data, qBytes(q.result(job)));
    }

    @Test public void corruptedSavedBlockStopsBeforeNetworkRead() throws Exception {
        byte[] data = new byte[TransferQueue.BLOCK * 3];
        Files.write(tmp.newFile("corrupt.bin").toPath(),data);
        TransferQueue q = queue("corrupt");
        Job job = q.add("", "corrupt.bin", null);
        try (SftpClient s = server()) {
            try {
                q.run(job, s, (pos,total) -> job.stopped = true);
                fail();
            } catch (InterruptedIOException expected) { }
        }
        try (RandomAccessFile file = new RandomAccessFile(q.part(job),"rw")) {
            file.write(1);
        }
        List<Long> offsets = new ArrayList<>();
        try (SftpClient s = tracingServer(offsets)) {
            try {
                q.run(q.restore().get(0), s, (pos,total) -> fail());
                fail();
            } catch (TransferQueue.Changed expected) { }
        }
        assertTrue(offsets.isEmpty());
        assertFalse(q.result(job).exists());
    }

    @Test
    public void processDeathChangedSourceAndCancel() throws Exception {
        File src = tmp.newFile("app.apk");
        byte[] bytes = new byte[90000];
        new Random(41).nextBytes(bytes);
        Files.write(src.toPath(), bytes);
        TransferQueue q = queue("one");
        Job j = q.add("", src.getName(), null);
        try (SftpClient s = server()) {
            try {
                q.run(j, s, (p, total) -> j.stopped = true);
                fail();
            } catch (InterruptedIOException expected) {
            }
        }
        assertFalse(q.result(j).exists());
        assertEquals(32768, q.part(j).length());
        assertTrue(queue("other").restore().isEmpty());
        TransferQueue restored = queue("one");
        Job r = restored.restore().get(0);
        long time = src.lastModified();
        bytes[4]++;
        Files.write(src.toPath(), bytes);
        assertTrue(src.setLastModified(time));
        try (SftpClient s = server()) {
            try {
                restored.run(r, s, (p, total) -> {});
                fail();
            } catch (TransferQueue.Changed expected) {
            }
        }
        assertFalse(q.result(j).exists());
        bytes[4]--;
        Files.write(src.toPath(), bytes);
        assertTrue(src.setLastModified(time));
        try (SftpClient s = server()) {
            restored.run(r, s, (p, total) -> {});
        }
        assertArrayEquals(bytes, qBytes(restored.result(r)));
        assertEquals(64, r.value("done").length());
        restored.discard(r);
        assertTrue(restored.restore().isEmpty());
    }

    private static byte[] qBytes(File f) throws Exception {
        return Files.readAllBytes(f.toPath());
    }

    @Test
    public void uploadResumeAndCollision() throws Exception {
        byte[] data = new byte[80314];
        new Random(48).nextBytes(data);
        Uri uri = Uri.parse("content://sample/build");
        ContentResolver resolver = RuntimeEnvironment.getApplication().getContentResolver();
        org.robolectric.shadows.ShadowContentResolver shadow = Shadows.shadowOf(resolver);
        shadow.registerInputStreamSupplier(uri, () -> new ByteArrayInputStream(data));
        org.robolectric.shadows.ShadowContentResolver.registerProviderInternal(
                "sample",
                new ContentProvider() {
                    public boolean onCreate() {
                        return true;
                    }

                    public String getType(Uri u) {
                        return null;
                    }

                    public Uri insert(Uri u, ContentValues v) {
                        return null;
                    }

                    public int delete(Uri u, String w, String[] args) {
                        return 0;
                    }

                    public int update(Uri u, ContentValues v, String w, String[] args) {
                        return 0;
                    }

                    public android.database.Cursor query(
                            Uri u,
                            String[] projection,
                            String selection,
                            String[] args,
                            String sort) {
                        android.database.MatrixCursor c =
                                new android.database.MatrixCursor(projection);
                        c.addRow(new Object[] {"app.apk", data.length, 1234L});
                        return c;
                    }
                });
        File original = tmp.newFile("app.apk");
        TransferQueue q = queue("one");
        Job j = q.add("", null, uri);
        assertFalse(resolver.getPersistedUriPermissions().isEmpty());
        Job second = queue("two").add("", null, uri);
        queue("two").discard(second);
        assertFalse(resolver.getPersistedUriPermissions().isEmpty());
        try (SftpClient s = server()) {
            try {
                q.run(j, s, (p, total) -> j.stopped = true);
                fail();
            } catch (InterruptedIOException expected) {
            }
        }
        assertEquals(0, original.length());
        assertFalse(new File(tmp.getRoot(), "app (1).apk").exists());
        Job restored = q.restore().get(0);
        try (SftpClient s = server()) {
            q.run(restored, s, (p, total) -> {});
        }
        assertEquals(0, original.length());
        assertArrayEquals(data, qBytes(new File(tmp.getRoot(), "app (1).apk")));
        assertTrue(resolver.getPersistedUriPermissions().isEmpty());
        try {
            q.retain(restored, Uri.parse("content://sample/wrong"));
            fail();
        } catch (TransferQueue.Changed expected) {
        }
        assertTrue(resolver.getPersistedUriPermissions().isEmpty());
        Job cancelled = q.add("", null, uri);
        q.cancelUpload(cancelled);
        q.releaseUnused();
        assertTrue(resolver.getPersistedUriPermissions().isEmpty());
        Job old = q.add("", null, uri);
        old.data.put("start", 1);
        q.save(old);
        q.restore();
        assertTrue(resolver.getPersistedUriPermissions().isEmpty());
        resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
        Job partial = q.add("", null, uri);
        try (SftpClient s = server()) {
            try {
                q.run(partial, s, (p, total) -> partial.stopped = true);
                fail();
            } catch (InterruptedIOException expected) {
            }
        }
        partial.stopped = false;
        try (SftpClient s = server()) {
            q.cleanup(partial, s);
        }
        assertFalse(new File(tmp.getRoot(), partial.temp()).exists());
        assertFalse(resolver.getPersistedUriPermissions().isEmpty());
    }

    @Test
    public void expiredLocalPartRemoved() throws Exception {
        TransferQueue q = queue("one");
        Job j = q.add("", "hidden", null);
        j.data.put("start", 1);
        q.save(j);
        assertTrue(q.part(j).createNewFile());
        assertTrue(q.restore().isEmpty());
        assertFalse(q.part(j).exists());
    }
}
