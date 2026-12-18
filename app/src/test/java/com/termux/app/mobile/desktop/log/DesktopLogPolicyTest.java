package com.termux.app.mobile.desktop.log;

import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.util.Locale;

import static com.termux.app.mobile.desktop.log.DesktopLogEvent.*;
import static com.termux.app.mobile.desktop.log.DesktopLogPolicy.*;
import static org.junit.Assert.*;

public class DesktopLogPolicyTest {
    private static final String SESSION = "0123456789abcdef0123456789abcdef";
    private static final String SHORTCUT = "51a19617-a693-4ad4-b649-4f3802dc1fa9";
    private static final String TAG = "dc6c0360f403a59f";

    private static byte[] salt() {
        byte[] bytes = new byte[32];
        for (int i = 0; i < bytes.length; i++) bytes[i] = (byte) i;
        return bytes;
    }

    private static Builder fixture() {
        return builder(1704067200007L, 42, Level.INFO, Component.WEBRTC, Event.STATS, SESSION);
    }

    private static String full() {
        return encode(fixture().targetTag(targetTag(salt(), SHORTCUT)).stage(Stage.MEDIA_CONNECTING)
            .outcome(Outcome.FAILURE).code(Code.ICE_DIRECT_FAILED).durationMs(123)
            .bytesIn(0).bytesOut(345).frames(2).width(1920).height(1080).count(7).build());
    }

    public static void main(String[] args) {
        System.out.print(full() + encode(fixture().build()));
    }

    @Test public void canonicalJsonLinesAndOptionalFields() {
        String prefix = "{\"v\":1,\"time\":\"2024-01-01T00:00:00.007Z\",\"monoMs\":42,\"level\":\"INFO\","
            + "\"component\":\"WEBRTC\",\"event\":\"STATS\",\"sessionId\":\"" + SESSION + "\"";
        assertEquals(prefix + "}\n", encode(fixture().build()));
        assertEquals(prefix + ",\"targetTag\":\"" + TAG + "\",\"stage\":\"MEDIA_CONNECTING\","
            + "\"outcome\":\"FAILURE\",\"code\":\"ICE_DIRECT_FAILED\",\"durationMs\":123,"
            + "\"bytesIn\":0,\"bytesOut\":345,\"frames\":2,\"width\":1920,\"height\":1080,\"count\":7}\n", full());
    }

    @Test public void boundedLineWithLargestMetrics() {
        String line = encode(builder(253402300799999L, Long.MAX_VALUE, Level.ERROR, Component.CAPTURE,
            Event.STATS, SESSION).durationMs(Long.MAX_VALUE).bytesIn(Long.MAX_VALUE).bytesOut(Long.MAX_VALUE)
            .frames(Long.MAX_VALUE).count(Long.MAX_VALUE).width(65535).height(65535).build());
        assertTrue(line.contains("\"time\":\"9999-12-31T23:59:59.999Z\""));
        assertTrue(line.contains("\"count\":9223372036854775807"));
        assertTrue(line.getBytes(StandardCharsets.UTF_8).length <= 4096);
        assertTrue(line.endsWith("\n"));
        assertEquals(line.length() - 1, line.indexOf('\n'));
        assertFalse(line.contains("\r"));
    }

    @Test public void rejectsInvalidNumbersAndMissingFields() {
        for (Builder b : new Builder[] {
            builder(-1, 0, Level.INFO, Component.WEBRTC, Event.STATS, SESSION),
            builder(Long.MAX_VALUE, 0, Level.INFO, Component.WEBRTC, Event.STATS, SESSION),
            builder(0, -1, Level.INFO, Component.WEBRTC, Event.STATS, SESSION),
            builder(0, 0, null, Component.WEBRTC, Event.STATS, SESSION),
            builder(0, 0, Level.INFO, null, Event.STATS, SESSION),
            builder(0, 0, Level.INFO, Component.WEBRTC, null, SESSION),
            builder(0, 0, Level.INFO, Component.WEBRTC, Event.STATS, null),
            fixture().durationMs(-1), fixture().bytesIn(-1), fixture().bytesOut(-1),
            fixture().frames(-1), fixture().count(Long.MIN_VALUE), fixture().width(0),
            fixture().height(-1), fixture().width(65536), fixture().height(Long.MAX_VALUE)
        }) assertNull(encode(b.build()));
        assertNull(encode(null));
    }

    @Test public void pseudonymRequiresSaltAndCanonicalShortcutId() {
        assertEquals(TAG, targetTag(salt(), SHORTCUT));
        byte[] other = salt();
        other[0]++;
        assertNotEquals(TAG, targetTag(other, SHORTCUT));
        assertNotEquals(TAG, targetTag(salt(), SHORTCUT.toUpperCase(Locale.ROOT)));
        assertNotNull(targetTag(salt(), "A._-1"));
        assertNull(targetTag(new byte[31], SHORTCUT));
        assertNull(targetTag(null, SHORTCUT));
        assertNull(targetTag(salt(), null));
        for (String id : new String[]{"", " padded", "a:b", "abc\n", "a\r", "中", SESSION + SESSION + "a"})
            assertNull(targetTag(salt(), id));
        assertFalse(full().contains(SHORTCUT));
        assertFalse(full().contains("00010203040506070809"));
    }

    private static void rejectIdentifiers(String value) {
        assertNull(encode(builder(0, 0, Level.INFO, Component.WEBRTC, Event.STATS, value).build()));
        assertNull(encode(fixture().targetTag(value).build()));
    }

    @Test public void strictLowercaseHexOnly() {
        for (String id : new String[]{"", SESSION + "f", SESSION.substring(1), TAG.substring(1),
            TAG + "0", SESSION.toUpperCase(Locale.ROOT), TAG.toUpperCase(Locale.ROOT), SESSION + "\n",
            TAG + "\r", SESSION.replace('a', 'g'), TAG.replace('a', 'g'), new String(new char[4097]).replace('\0','a')})
            rejectIdentifiers(id);
    }

    @Test public void secretsCannotEnterMetadataOrIdentifiers() {
        for (String secret : new String[]{"password=p@55w0rd", "v=0\r\no=- 172...",
            "a=ice-ufrag:private", "candidate:1 1 udp 50 10.1.2.3 1234 typ host", "user@secret.example",
            "192.168.2.31", "INFO\n{}", "typed 你好", "{\"key\":\"ArrowLeft\"}", "TOTP=981377",
            "-----BEGIN PRIVATE KEY-----", "clipboard-text", "UNKNOWN"}) {
            rejectIdentifiers(secret);
            assertThrows(IllegalArgumentException.class, () -> Level.valueOf(secret));
            assertThrows(IllegalArgumentException.class, () -> Component.valueOf(secret));
            assertThrows(IllegalArgumentException.class, () -> Event.valueOf(secret));
            assertThrows(IllegalArgumentException.class, () -> Stage.valueOf(secret));
            assertThrows(IllegalArgumentException.class, () -> Outcome.valueOf(secret));
            assertThrows(IllegalArgumentException.class, () -> Code.valueOf(secret));
            int length = secret.getBytes(StandardCharsets.UTF_8).length;
            String safe = encode(builder(0, 0, Level.INFO, Component.BRIDGE, Event.CANDIDATE, SESSION)
                .bytesIn(length).build());
            assertTrue(safe.contains("\"event\":\"CANDIDATE\""));
            assertTrue(safe.endsWith("\"bytesIn\":" + length + "}\n"));
            assertFalse(safe.contains(secret));
        }
    }
}
