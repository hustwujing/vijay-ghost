package com.termux.app.mobile.desktop.log;

import org.junit.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Arrays;
import java.util.Locale;
import java.util.stream.Collectors;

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

    private static Builder sample(Component component, Event event) {
        return builder(0, 0, Level.INFO, component, event, SESSION);
    }

    @Test public void bridgeMessagesCarryOnlyOneDirectionLengthSequenceDurationAndResult() {
        for (Event event : new Event[]{Event.OFFER, Event.ANSWER, Event.CANDIDATE}) {
            assertNotNull(encode(sample(Component.BRIDGE, event).targetTag(TAG).bytesIn(123).count(4)
                .durationMs(12).outcome(Outcome.SUCCESS).build()));
            assertNotNull(encode(sample(Component.BRIDGE, event).bytesOut(0).build()));
            assertNull(encode(sample(Component.BRIDGE, event).build()));
            assertNull(encode(sample(Component.INPUT, event).bytesIn(1).build()));
            assertNull(encode(sample(Component.BRIDGE, event).bytesIn(1).bytesOut(1).build()));
            assertNull(encode(sample(Component.BRIDGE, event).bytesIn(1).stage(Stage.CONNECTED).build()));
            assertNull(encode(sample(Component.BRIDGE, event).bytesIn(1).code(Code.PASSWORD_REJECTED).build()));
            assertNull(encode(sample(Component.BRIDGE, event).bytesIn(1).frames(1).build()));
            assertNull(encode(sample(Component.BRIDGE, event).bytesIn(1).width(1).build()));
            assertNull(encode(sample(Component.BRIDGE, event).bytesIn(1).height(1).build()));
        }
        assertNull(encode(sample(Component.BRIDGE, Event.STATS).frames(1).build()));
    }

    @Test public void aggregateInputOnlyCarriesCount() {
        for (Event event : new Event[]{Event.TAP_COUNT, Event.KEY_COUNT, Event.SCROLL_COUNT}) {
            assertNotNull(encode(sample(Component.INPUT, event).targetTag(TAG).count(0).build()));
            assertNull(encode(sample(Component.INPUT, event).build()));
            assertNull(encode(sample(Component.BRIDGE, event).count(3).build()));
            assertNull(encode(sample(Component.INPUT, event).count(3).width(42).build()));
            assertNull(encode(sample(Component.INPUT, event).count(3).height(51).build()));
            assertNull(encode(sample(Component.INPUT, event).count(3).frames(1).build()));
            assertNull(encode(sample(Component.INPUT, event).count(3).bytesIn(3).build()));
            assertNull(encode(sample(Component.INPUT, event).count(3).bytesOut(3).build()));
            assertNull(encode(sample(Component.INPUT, event).count(3).durationMs(1).build()));
            assertNull(encode(sample(Component.INPUT, event).count(3).stage(Stage.CONNECTED).build()));
            assertNull(encode(sample(Component.INPUT, event).count(3).outcome(Outcome.SUCCESS).build()));
            assertNull(encode(sample(Component.INPUT, event).count(3).code(Code.CONTROLLER_BUSY).build()));
        }
        assertNull(encode(sample(Component.INPUT, Event.STATS).width(1).build()));
        assertNull(encode(sample(Component.INPUT, Event.FIRST_FRAME).height(1).build()));
        assertNull(encode(sample(Component.INPUT, Event.STATUS).durationMs(1).build()));
    }

    @Test public void lifecycleAndMediaMetadataAreSeparate() {
        for (Event event : new Event[]{Event.START, Event.READY, Event.END, Event.ROUTE, Event.STATUS,
            Event.CREDENTIAL_SAVED, Event.CREDENTIAL_MANUAL, Event.AUTHENTICATION, Event.PROOF,
            Event.TRUST_READ, Event.TRUST_WRITE, Event.POWER_ASSERTION, Event.CLASSIFICATION,
            Event.REBUILD, Event.STOP, Event.FALLBACK, Event.HANDOFF, Event.DISCONNECT}) {
            assertNotNull(encode(sample(Component.SESSION, event).stage(Stage.AUTHENTICATING)
                .outcome(Outcome.FAILURE).code(Code.PASSWORD_REJECTED).durationMs(1).build()));
            assertNull(encode(sample(Component.SESSION, event).bytesIn(1).build()));
            assertNull(encode(sample(Component.SESSION, event).bytesOut(1).build()));
            assertNull(encode(sample(Component.SESSION, event).frames(1).build()));
            assertNull(encode(sample(Component.SESSION, event).width(1).build()));
            assertNull(encode(sample(Component.SESSION, event).height(1).build()));
            assertNull(encode(sample(Component.SESSION, event).count(1).build()));
        }
        assertNotNull(encode(sample(Component.VNC, Event.FIRST_FRAME).width(640).height(480).durationMs(4).build()));
        assertNull(encode(sample(Component.VNC, Event.FIRST_FRAME).bytesIn(1).build()));
        assertNull(encode(sample(Component.VNC, Event.FIRST_FRAME).bytesOut(1).build()));
        assertNull(encode(sample(Component.VNC, Event.FIRST_FRAME).frames(1).build()));
        assertNull(encode(sample(Component.VNC, Event.FIRST_FRAME).count(1).build()));
        assertNotNull(encode(sample(Component.WEBRTC, Event.STATS).bytesIn(5).bytesOut(9).build()));
        assertNotNull(encode(sample(Component.CAPTURE, Event.STATS).frames(12).width(640).height(480).build()));
    }

    private static String tokens(String name, Enum<?>[] values) {
        return name + " " + Arrays.stream(values).map(Enum::name).collect(Collectors.joining(" ")) + "\n";
    }

    @Test public void allWireTokensMatchSharedFixture() throws IOException {
        Path fixture = Paths.get("desktop", "DesktopLogV1.txt");
        if (!Files.exists(fixture)) fixture = Paths.get("..").resolve(fixture);
        String actual = tokens("Level", Level.values()) + tokens("Component", Component.values())
            + tokens("Event", Event.values()) + tokens("Stage", Stage.values())
            + tokens("Outcome", Outcome.values()) + tokens("Code", Code.values());
        assertEquals(new String(Files.readAllBytes(fixture), StandardCharsets.US_ASCII), actual);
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
        assertTrue(encode(builder(0, 0, Level.INFO, Component.WEBRTC, Event.STATS, value).build()) == null);
        assertTrue(encode(fixture().targetTag(value).build()) == null);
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
            "-----BEGIN PRIVATE KEY-----", "clipboard-text", "UNKNOWN",
            "SHA256:XU7Vx6Z7N4QQ1hGCRR8788rL0qr/8r6gJONLhWCPfrU", "private-user", "desk.local",
            "10.1.2.3:5900", "ssh: Permission denied", "pixel=#deadbeef", "x=234,y=56",
            "credential:ARD:private-user\nsynthetic-only", "credential:VNC:sample",
            "file-content=private", "NSOSStatusErrorDomain -25300"}) {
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
