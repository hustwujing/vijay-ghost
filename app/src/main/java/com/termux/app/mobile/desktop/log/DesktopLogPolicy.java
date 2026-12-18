package com.termux.app.mobile.desktop.log;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeFormatterBuilder;
import java.util.Locale;
import java.util.regex.Pattern;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/** The only v1 writer. Returns null on rejection, never a fallback message. */
public final class DesktopLogPolicy {
    public static final int MAX_LINE_BYTES = 4096;
    private static final Pattern SESSION = Pattern.compile("[0-9a-f]{32}");
    private static final Pattern TAG = Pattern.compile("[0-9a-f]{16}");
    private static final Pattern SHORTCUT = Pattern.compile("[A-Za-z0-9._-]{1,64}");
    private static final DateTimeFormatter UTC = new DateTimeFormatterBuilder().appendInstant(3).toFormatter(Locale.ROOT);

    private DesktopLogPolicy() {}

    /** HMAC the canonical ConnectionShortcut ID with at least 32 random bytes from this installation. */
    public static String targetTag(byte[] installSalt, String shortcutId) {
        if (installSalt == null || installSalt.length < 32 || shortcutId == null
            || !SHORTCUT.matcher(shortcutId).matches()) return null;
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(installSalt, "HmacSHA256"));
            byte[] hash = mac.doFinal(shortcutId.getBytes(StandardCharsets.US_ASCII));
            StringBuilder tag = new StringBuilder(16);
            for (int i = 0; i < 8; i++) {
                tag.append(Character.forDigit((hash[i] & 0xff) >>> 4, 16));
                tag.append(Character.forDigit(hash[i] & 15, 16));
            }
            return tag.toString();
        } catch (GeneralSecurityException unavailable) {
            return null;
        }
    }

    public static boolean isSessionId(String id) {
        return id != null && SESSION.matcher(id).matches();
    }

    private static boolean negative(Long value) {
        return value != null && value < 0;
    }

    private static boolean invalidDimension(Long value) {
        return value != null && (value < 1 || value > 65535);
    }

    // targetTag is common correlation metadata. All other optional fields depend on the event.
    private static boolean allowsFields(DesktopLogEvent e) {
        boolean media = e.component == DesktopLogEvent.Component.VNC
            || e.component == DesktopLogEvent.Component.WEBRTC || e.component == DesktopLogEvent.Component.CAPTURE;
        boolean noBytes = e.bytesIn == null && e.bytesOut == null;
        boolean noDimensions = e.width == null && e.height == null;
        switch (e.event) {
            case TAP_COUNT: case KEY_COUNT: case SCROLL_COUNT:
                return e.component == DesktopLogEvent.Component.INPUT && e.count != null
                    && noBytes && noDimensions && e.frames == null && e.durationMs == null
                    && e.stage == null && e.outcome == null && e.code == null;
            case OFFER: case ANSWER: case CANDIDATE:
                // One directional byte length, optional sequence (count), duration and outcome.
                return e.component == DesktopLogEvent.Component.BRIDGE && (e.bytesIn == null) != (e.bytesOut == null)
                    && noDimensions && e.frames == null && e.stage == null && e.code == null;
            case STATS:
                return media;
            case FIRST_FRAME:
                return media && noBytes && e.frames == null && e.count == null;
            case START: case READY: case END: case ROUTE: case STATUS:
            case CREDENTIAL_SAVED: case CREDENTIAL_MANUAL: case AUTHENTICATION: case PROOF:
            case TRUST_READ: case TRUST_WRITE: case POWER_ASSERTION: case CLASSIFICATION:
            case REBUILD: case STOP: case FALLBACK: case HANDOFF: case DISCONNECT:
                return e.component != DesktopLogEvent.Component.INPUT
                    && noBytes && noDimensions && e.frames == null && e.count == null;
            default:
                return false;
        }
    }

    public static String encode(DesktopLogEvent e) {
        // Restrict time to the Unix epoch through the last four-digit UTC year.
        if (e == null || e.timeMs < 0 || e.timeMs > 253402300799999L || e.monoMs < 0
            || e.level == null || e.component == null || e.event == null || !isSessionId(e.sessionId)
            || !allowsFields(e) || (e.targetTag != null && !TAG.matcher(e.targetTag).matches())
            || negative(e.durationMs) || negative(e.bytesIn) || negative(e.bytesOut) || negative(e.frames)
            || negative(e.count) || invalidDimension(e.width) || invalidDimension(e.height)) return null;

        // Only fixed ASCII tokens, validated identifiers and decimal integers reach this writer.
        StringBuilder line = new StringBuilder(384);
        line.append("{\"v\":1,\"time\":\"").append(UTC.format(Instant.ofEpochMilli(e.timeMs)))
            .append("\",\"monoMs\":").append(e.monoMs)
            .append(",\"level\":\"").append(e.level.name())
            .append("\",\"component\":\"").append(e.component.name())
            .append("\",\"event\":\"").append(e.event.name())
            .append("\",\"sessionId\":\"").append(e.sessionId).append('"');
        if (e.targetTag != null) line.append(",\"targetTag\":\"").append(e.targetTag).append('"');
        if (e.stage != null) line.append(",\"stage\":\"").append(e.stage.name()).append('"');
        if (e.outcome != null) line.append(",\"outcome\":\"").append(e.outcome.name()).append('"');
        if (e.code != null) line.append(",\"code\":\"").append(e.code.name()).append('"');
        if (e.durationMs != null) line.append(",\"durationMs\":").append(e.durationMs);
        if (e.bytesIn != null) line.append(",\"bytesIn\":").append(e.bytesIn);
        if (e.bytesOut != null) line.append(",\"bytesOut\":").append(e.bytesOut);
        if (e.frames != null) line.append(",\"frames\":").append(e.frames);
        if (e.width != null) line.append(",\"width\":").append(e.width);
        if (e.height != null) line.append(",\"height\":").append(e.height);
        if (e.count != null) line.append(",\"count\":").append(e.count);
        String result = line.append("}\n").toString();
        return result.getBytes(StandardCharsets.UTF_8).length <= MAX_LINE_BYTES ? result : null;
    }
}
