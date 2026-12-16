package com.termux.app.mobile.phonekey;

import org.junit.Test;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import static org.junit.Assert.*;

public class PhoneAccessLogTest {
    private String accepted(String ip, String fingerprint) {
        return "2026-12-16T08:12:34Z Accepted publickey for phone from " + ip +
            " port 54321 ssh2: ED25519 " + fingerprint + "\n";
    }
    @Test public void displaysOnlyAcceptedMetadataAndNeverClaimsDeviceIdentity() {
        assertEquals("2026-12-16T08:12:34Z · 来源 127.0.0.1\n密钥指纹 SHA256:abc123",
            PhoneAccessLog.parse(accepted("127.0.0.1", "SHA256:abc123")).get(0));
        assertTrue(PhoneAccessLog.parse("Failed password for phone from 1.2.3.4 port 22 ssh2\n" +
            accepted("evil.example", "SHA256:abc123") + accepted("127.0.0.1", "SHA256:abc\u001b123")).isEmpty());
    }
    @Test public void rejectsMalformedIpv6ButAllowsLoopback() {
        assertTrue(PhoneAccessLog.parse(accepted("::::", "SHA256:abc")).isEmpty());
        assertTrue(PhoneAccessLog.parse(accepted("::1", "SHA256:abc")).get(0).contains("来源 ::1"));
    }
    @Test public void readsBothRotationsButBoundsUntrustedFileSize() throws Exception {
        File directory = Files.createTempDirectory("phone-access").toFile();
        File previous = new File(directory, "sshd-access.log.1");
        File current = new File(directory, "sshd-access.log");
        try {
            Files.write(previous.toPath(), accepted("10.0.0.1", "SHA256:abc").getBytes(StandardCharsets.UTF_8));
            Files.write(current.toPath(), accepted("10.0.0.2", "SHA256:def").getBytes(StandardCharsets.UTF_8));
            assertEquals(2, PhoneAccessLog.read(directory).size());
            assertTrue(PhoneAccessLog.read(directory).get(0).contains("10.0.0.2"));
            Files.write(previous.toPath(), (accepted("10.0.0.1", "SHA256:abc") + new String(new char[140000]).replace('\0', 'x')).getBytes(StandardCharsets.UTF_8));
            assertEquals(1, PhoneAccessLog.read(directory).size());
        } finally { previous.delete(); current.delete(); directory.delete(); }
    }
    @Test public void keepsLatestTwentyEntriesNewestFirst() {
        StringBuilder input = new StringBuilder();
        for (int i = 1; i <= 30; i++) input.append(accepted("10.0.0." + i, "SHA256:abc"));
        assertEquals(20, PhoneAccessLog.parse(input.toString()).size());
        assertTrue(PhoneAccessLog.parse(input.toString()).get(0).contains("10.0.0.30"));
    }
}
