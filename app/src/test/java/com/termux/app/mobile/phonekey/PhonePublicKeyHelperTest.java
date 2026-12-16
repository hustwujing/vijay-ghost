package com.termux.app.mobile.phonekey;

import org.junit.Test;
import static org.junit.Assert.*;
import java.io.File;
import java.nio.file.Files;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;

public class PhonePublicKeyHelperTest {
    @Test public void existingMatchingPairIsKeptAndOnlyPublicKeyIsPrinted() throws Exception {
        try (Fixture fixture = new Fixture()) {
            fixture.pair("id_ed25519", "private-secret-a", "ssh-ed25519 AAAATEST");
            assertEquals(0, fixture.run());
            assertTrue(fixture.output().contains("ssh-ed25519 AAAATEST"));
            assertFalse(fixture.output().contains("private-secret"));
            assertEquals("private-secret-a", fixture.read("id_ed25519"));
            assertFalse(fixture.file("id_vijay_phone").exists());
        }
    }
    @Test public void publicWithoutPrivateDoesNotCountAndMissingPairGetsGenerated() throws Exception {
        try (Fixture fixture = new Fixture()) {
            fixture.write("id_ed25519.pub", "ssh-ed25519 AAAAORPHAN");
            assertEquals(0, fixture.run());
            assertEquals("private-secret-a", fixture.read("id_vijay_phone"));
            assertTrue(fixture.output().contains("ssh-ed25519 AAAATEST"));
            assertEquals("ssh-ed25519 AAAAORPHAN", fixture.read("id_ed25519.pub"));
            assertFalse(fixture.output().contains("private-secret"));
        }
    }
    @Test public void incompleteDedicatedKeyIsNeverOverwritten() throws Exception {
        try (Fixture fixture = new Fixture()) {
            fixture.write("id_vijay_phone", "keep-this-private");
            assertNotEquals(0, fixture.run());
            assertEquals("keep-this-private", fixture.read("id_vijay_phone"));
            assertFalse(fixture.file("id_vijay_phone.pub").exists());
            assertTrue(fixture.output().contains("不完整"));
        }
    }
    @Test public void mismatchedPreferredPairFallsBackToMatchingRsaPair() throws Exception {
        try (Fixture fixture = new Fixture()) {
            fixture.pair("id_ed25519", "private-secret-a", "ssh-ed25519 AAAAOTHER");
            fixture.pair("id_rsa", "private-secret-b", "ssh-rsa AAAARSA");
            assertEquals(0, fixture.run());
            assertTrue(fixture.output().contains("ssh-rsa AAAARSA"));
            assertFalse(fixture.file("id_vijay_phone").exists());
        }
    }
    @Test public void refusesSymlinkedDedicatedKeyWithoutChangingTarget() throws Exception {
        try (Fixture fixture = new Fixture()) {
            fixture.write("unrelated", "untouched");
            Files.createSymbolicLink(fixture.file("id_vijay_phone").toPath(), fixture.file("unrelated").toPath());
            assertNotEquals(0, fixture.run());
            assertEquals("untouched", fixture.read("unrelated"));
        }
    }
    private static final class Fixture implements AutoCloseable {
        final File root = Files.createTempDirectory("phone-public-key-helper").toFile();
        final File ssh = new File(root, ".ssh"), bin = new File(root, "tools"), output = new File(root, "output");
        Fixture() throws Exception {
            assertTrue(ssh.mkdir()); assertTrue(bin.mkdir());
            File keygen = new File(bin, "ssh-keygen");
            String fake = "#!/bin/sh\nmode=new\nwhile [ $# -gt 0 ]; do case $1 in -y) mode=derive;; -N) exit 77;; -f) shift; file=$1;; esac; shift; done\nif [ \"$mode\" = derive ]; then case $(cat \"$file\") in private-secret-a) echo 'ssh-ed25519 AAAATEST';; private-secret-b) echo 'ssh-rsa AAAARSA';; *) exit 1;; esac; else printf private-secret-a >\"$file\"; printf 'ssh-ed25519 AAAATEST\\n' >\"$file.pub\"; fi\n";
            Files.write(keygen.toPath(), fake.getBytes(StandardCharsets.UTF_8)); assertTrue(keygen.setExecutable(true));
        }
        File file(String name) { return new File(ssh, name); }
        void write(String name, String value) throws Exception { Files.write(file(name).toPath(), value.getBytes(StandardCharsets.UTF_8)); }
        void pair(String name,String privateKey,String publicKey) throws Exception { write(name,privateKey);write(name+".pub",publicKey); }
        String read(String name) throws Exception { return new String(Files.readAllBytes(file(name).toPath()), StandardCharsets.UTF_8); }
        String output() throws Exception { return new String(Files.readAllBytes(output.toPath()),StandardCharsets.UTF_8); }
        int run() throws Exception {
            File command = new File(root, "helper.sh"); Files.write(command.toPath(),PhonePublicKeyHelper.unixCommand().getBytes(StandardCharsets.UTF_8));
            ProcessBuilder builder = new ProcessBuilder("/bin/sh",command.getAbsolutePath());
            builder.environment().put("HOME",root.getAbsolutePath()); builder.environment().put("PATH",bin.getAbsolutePath()+":/usr/bin:/bin");
            builder.redirectErrorStream(true).redirectOutput(output);
            Process process = builder.start(); assertTrue(process.waitFor(10, TimeUnit.SECONDS)); return process.exitValue();
        }
        @Override public void close() { delete(root); }
        void delete(File file) { if(!Files.isSymbolicLink(file.toPath())){File[] children=file.listFiles();if(children!=null)for(File child:children)delete(child);}file.delete(); }
    }
}
