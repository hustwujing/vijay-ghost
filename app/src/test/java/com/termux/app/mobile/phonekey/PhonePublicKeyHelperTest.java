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
            assertSummary(fixture, "id_ed25519", "ssh-ed25519 AAAATEST");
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
            assertSummary(fixture, "id_vijay_phone", "ssh-ed25519 AAAATEST");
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
            assertSummary(fixture, "id_rsa", "ssh-rsa AAAARSA");
        }
    }
    @Test public void existingDedicatedKeyAlsoPrintsTheFullSummary() throws Exception {
        try (Fixture fixture = new Fixture()) {
            fixture.pair("id_vijay_phone", "private-secret-a", "ssh-ed25519 AAAATEST");
            assertEquals(0, fixture.run());
            assertSummary(fixture, "id_vijay_phone", "ssh-ed25519 AAAATEST");
        }
    }
    @Test public void ttyColorsOnlySummaryAndKeepsPublicKeyLinePlain() throws Exception {
        try (Fixture fixture = new Fixture()) {
            fixture.pair("id_ed25519", "private-secret-a", "ssh-ed25519 AAAATEST");
            String output = fixture.runPty(false, "xterm-256color");
            assertTrue(output.contains("\u001b[32m========== 公钥已准备好"));
            assertTrue(output.contains("\u001b[34m公钥文件："));
            assertTrue(output.contains("\u001b[33m请只复制"));
            assertTrue(output.contains("\u001b[36m----- 公钥开始 -----"));
            assertTrue(output.contains("\nssh-ed25519 AAAATEST\n"));
            assertFalse(output.contains("private-secret"));
        }
    }
    @Test public void redirectedNoColorAndDumbOutputsStayPlain() throws Exception {
        try (Fixture fixture = new Fixture()) {
            fixture.pair("id_ed25519", "private-secret-a", "ssh-ed25519 AAAATEST");
            assertEquals(0, fixture.run());
            assertFalse(fixture.output().contains("\u001b"));
            assertFalse(fixture.runPty(true, "xterm-256color").contains("\u001b"));
            assertFalse(fixture.runPty(false, "dumb").contains("\u001b"));
        }
    }
    private static void assertSummary(Fixture fixture, String name, String publicKey) throws Exception {
        String output = fixture.output();
        assertTrue(output.contains("公钥已准备好"));
        assertTrue(output.contains("公钥文件：" + fixture.file(name + ".pub").getAbsolutePath()));
        assertTrue(output.contains("私钥文件（不要分享）：" + fixture.file(name).getAbsolutePath()));
        assertTrue(output.contains("请只复制下面这一行到手机App→访问这台手机→添加设备公钥\n" + publicKey + "\n----- 公钥结束 -----"));
        assertTrue(output.contains("再复制 SSH 登录命令到电脑执行"));
        int publicLines = 0;
        for (String line : output.split("\\r?\\n")) if (line.startsWith("ssh-")) publicLines++;
        assertEquals(1, publicLines);
        assertFalse(output.contains("private-secret"));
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
        String runPty(boolean noColor, String term) throws Exception {
            File command = new File(root, "helper.sh");
            Files.write(command.toPath(), PhonePublicKeyHelper.unixCommand().getBytes(StandardCharsets.UTF_8));
            String python = "import os,pty,subprocess,sys,errno,select,time\n" +
                "env=dict(os.environ,HOME=sys.argv[1],PATH=sys.argv[2]+':/usr/bin:/bin',TERM=sys.argv[3])\n" +
                "env.pop('NO_COLOR',None)\nif sys.argv[4]=='yes': env['NO_COLOR']=''\n" +
                "master,slave=pty.openpty()\np=subprocess.Popen(['/bin/sh',sys.argv[5]],stdin=slave,stdout=slave,stderr=slave,env=env)\nos.close(slave)\n" +
                "data=b''\ndeadline=time.monotonic()+5\n" +
                "try:\n while time.monotonic()<deadline:\n  if not select.select([master],[],[],0.1)[0]: continue\n  try: block=os.read(master,65536)\n  except OSError as e:\n   if e.errno==errno.EIO: break\n   raise\n  if not block: break\n  data+=block\n p.wait(timeout=1)\n assert p.returncode==0\n sys.stdout.buffer.write(data.replace(b'\\r\\n',b'\\n'))\n" +
                "finally:\n os.close(master)\n if p.poll() is None: p.kill();p.wait()\n";
            ProcessBuilder builder = new ProcessBuilder("python3", "-c", python, root.getAbsolutePath(),
                bin.getAbsolutePath(), term, noColor ? "yes" : "no", command.getAbsolutePath());
            builder.redirectErrorStream(true).redirectOutput(output);
            Process process = builder.start();
            assertTrue(process.waitFor(10, TimeUnit.SECONDS));
            assertEquals(output(), 0, process.exitValue());
            return output();
        }
        @Override public void close() { delete(root); }
        void delete(File file) { if(!Files.isSymbolicLink(file.toPath())){File[] children=file.listFiles();if(children!=null)for(File child:children)delete(child);}file.delete(); }
    }
}
