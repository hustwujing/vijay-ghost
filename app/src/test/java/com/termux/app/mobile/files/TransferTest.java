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
