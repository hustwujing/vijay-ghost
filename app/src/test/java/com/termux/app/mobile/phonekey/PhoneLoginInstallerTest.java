package com.termux.app.mobile.phonekey;

import org.junit.Test;
import static org.junit.Assert.*;
import java.io.File;
import java.nio.file.Files;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;

public class PhoneLoginInstallerTest {
    private static final String KEY = "ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIAABAgMEBQYHCAkKCwwNDg8QERITFBUWFxgZGhscHR4f synthetic";
    @Test(expected=IllegalArgumentException.class) public void rejectsAccountShellInjection() {
        PhoneLoginInstaller.create("a;touch /tmp/injected", 44001, "phone", KEY);
    }
    @Test(expected=IllegalArgumentException.class) public void rejectsNonHostKeyAndNewlines() {
        PhoneLoginInstaller.create("tester", 44001, "phone", KEY + "\necho bad");
    }
    @Test public void installerRunsInIsolatedHomeAndPreservesKeysAndForeignLauncher() throws Exception {
        File root = Files.createTempDirectory("phone-installer-test").toFile();
        try {
            File fake = new File(root, "tools"); assertTrue(fake.mkdirs());
            executable(new File(fake, "uname"), "#!/bin/sh\nprintf '%s\\n' \"${TEST_OS:-Linux}\"\n");
            executable(new File(fake, "ssh-keygen"), "#!/bin/sh\nwhile [ $# -gt 0 ]; do if [ \"$1\" = -f ]; then shift; key=$1; fi; shift; done\nprintf 'synthetic-private' >\"$key\"\nprintf 'ssh-ed25519 synthetic-public\\n' >\"$key.pub\"\n");
            executable(new File(fake, "ssh"), "#!/bin/sh\nprintf '%s\\n' \"$@\" >\"$HOME/ssh-args\"\nexit \"${TEST_SSH_EXIT:-0}\"\n");
            File installer = new File(root, "install.sh");
            Files.write(installer.toPath(), PhoneLoginInstaller.create("tester", 44001, "phone", KEY).getBytes(StandardCharsets.UTF_8));
            assertEquals(0, run(root, fake, installer, "Linux", "0"));
            File launcher = new File(root, ".local/bin/myphone");
            assertTrue(launcher.isFile());
            assertEquals(0, run(root, fake, launcher, "Linux", "0"));
            String args = new String(Files.readAllBytes(new File(root, "ssh-args").toPath()), StandardCharsets.UTF_8);
            assertTrue(args.contains("StrictHostKeyChecking=yes"));
            assertTrue(args.contains("44001"));
            File config = new File(root, ".config/vijay-phone");
            File key = new File(config.listFiles()[0], "id_ed25519");
            Files.write(key.toPath(), "keep-existing-private".getBytes(StandardCharsets.UTF_8));
            Files.write(installer.toPath(), PhoneLoginInstaller.create("tester", 44002, "phone", KEY).getBytes(StandardCharsets.UTF_8));
            assertEquals(0, run(root, fake, installer, "Darwin", "0"));
            assertEquals("keep-existing-private", new String(Files.readAllBytes(key.toPath()), StandardCharsets.UTF_8));
            assertEquals(0, run(root, fake, launcher, "Linux", "0"));
            assertTrue(new String(Files.readAllBytes(new File(root, "ssh-args").toPath()), StandardCharsets.UTF_8).contains("44002"));
            assertEquals(255, run(root, fake, launcher, "Linux", "255"));
            Files.write(launcher.toPath(), "#!/bin/sh\necho personal\n".getBytes(StandardCharsets.UTF_8));
            assertNotEquals(0, run(root, fake, installer, "Linux", "0"));
            assertEquals("#!/bin/sh\necho personal\n", new String(Files.readAllBytes(launcher.toPath()), StandardCharsets.UTF_8));
        } finally { delete(root); }
    }
    private static void executable(File file, String text) throws Exception {
        Files.write(file.toPath(), text.getBytes(StandardCharsets.UTF_8)); assertTrue(file.setExecutable(true));
    }
    private static int run(File home, File tools, File script, String os, String sshExit) throws Exception {
        ProcessBuilder builder = new ProcessBuilder("/bin/sh", script.getAbsolutePath());
        builder.environment().put("HOME", home.getAbsolutePath());
        builder.environment().put("PATH", tools.getAbsolutePath() + ":/usr/bin:/bin");
        builder.environment().put("TEST_OS", os);
        builder.environment().put("TEST_SSH_EXIT", sshExit);
        builder.redirectErrorStream(true).redirectOutput(new File(home, "output"));
        Process process = builder.start();
        assertTrue(process.waitFor(10, TimeUnit.SECONDS));
        return process.exitValue();
    }
    private static void delete(File file) { File[] files=file.listFiles(); if(files!=null)for(File child:files)delete(child); file.delete(); }
}
