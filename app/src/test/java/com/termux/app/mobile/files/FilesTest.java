package com.termux.app.mobile.files;

import static org.junit.Assert.*;

import org.junit.*;
import org.junit.rules.TemporaryFolder;

import java.io.*;
import java.nio.file.Files;

import javax.crypto.spec.SecretKeySpec;

public class FilesTest {
    @Test(timeout = 3000)
    public void stalledHandshakeKillsChild() throws Exception {
        Process child = new ProcessBuilder("/bin/sleep", "10").start();
        try {
            new SftpClient(child, 100);
            fail();
        } catch (IOException expected) {
            assertTrue(child.waitFor(1, java.util.concurrent.TimeUnit.SECONDS));
        } finally {
            child.destroyForcibly();
        }
    }

    @Rule public TemporaryFolder tmp = new TemporaryFolder();

    @Test
    public void checkpoint() throws Exception {
        SecretKeySpec key = new SecretKeySpec(new byte[32], "AES");
        byte[] data = TransferQueue.seal(key, "private-name");
        assertFalse(new String(data).contains("private-name"));
        assertEquals("private-name", TransferQueue.unseal(key, data));
        data[13] ^= 1;
        try {
            TransferQueue.unseal(key, data);
            fail();
        } catch (java.security.GeneralSecurityException expected) {
        }
    }

    @Test
    public void isolatedServer() throws Exception {
        File server = new File("/usr/libexec/sftp-server");
        if (!server.exists()) server = new File("/usr/lib/openssh/sftp-server");
        Assume.assumeTrue(server.canExecute());
        File root = tmp.getRoot();
        Files.createSymbolicLink(new File(root, "link").toPath(), root.toPath());
        try (SftpClient s =
                new SftpClient(new ProcessBuilder(server.getPath()).directory(root).start())) {
            for (String path : new String[] {"../x", "link/x", "/etc", "a/../b"}) {
                try {
                    s.check(path);
                    fail();
                } catch (IOException expected) {
                }
            }
            String name = "中文 $(*).apk";
            byte[] h = s.create(name);
            s.write(h, 0, new byte[] {9, 8});
            s.closeHandle(h);
            try {
                s.create(name);
                fail();
            } catch (IOException expected) {
            }
            h = s.open(name, true);
            s.write(h, 2, new byte[] {7});
            s.closeHandle(h);
            assertEquals(3, s.stat(name).size);
            h = s.open(name, false);
            assertArrayEquals(new byte[] {8, 7}, s.read(h, 1, 2));
            s.closeHandle(h);
            s.closeHandle(s.create("part"));
            try {
                s.rename("part", name);
                fail();
            } catch (IOException expected) {
            }
            assertEquals(3, s.stat(name).size);
            assertTrue(s.list(".").stream().anyMatch(e -> e.name.equals(name)));
            s.remove("part");
        }
    }
}
