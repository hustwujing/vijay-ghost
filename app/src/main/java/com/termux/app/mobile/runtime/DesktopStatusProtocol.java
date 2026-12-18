package com.termux.app.mobile.runtime;

import java.nio.charset.StandardCharsets;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class DesktopStatusProtocol {
    public enum Stage {
        AUTHENTICATED,
        DEVICE_ENROLLED,
        POWER_WAKING,
        CAPTURE_STARTING,
        MEDIA_CONNECTING
    }

    public enum Failure {
        SSH_UNAVAILABLE,
        HOST_KEY_REJECTED,
        KEYCHAIN_LOCKED,
        PASSWORD_REJECTED,
        DEVICE_PROOF_REJECTED,
        POWER_WAKE_FAILED,
        SYSTEM_ASLEEP,
        FILEVAULT_LOGIN_REQUIRED,
        USER_SESSION_LOCKED,
        LID_CLOSED_NO_DISPLAY,
        DISPLAY_UNAVAILABLE,
        SCREEN_PERMISSION_REVOKED,
        ACCESSIBILITY_PERMISSION_REVOKED,
        CAPTURE_START_FAILED,
        RUNTIME_UNAVAILABLE,
        ICE_DIRECT_FAILED,
        CONTROLLER_BUSY,
        BATTERY_CRITICAL
    }

    public enum Kind { STAGE, FAILURE, OFFER, IGNORE, UNSUPPORTED }

    public static final class Event {
        public final Kind kind;
        public final Stage stage;
        public final Failure failure;
        public final String offer;

        private Event(Kind kind, Stage stage, Failure failure, String offer) {
            this.kind = kind;
            this.stage = stage;
            this.failure = failure;
            this.offer = offer;
        }
    }

    private static final int MAX_STATUS_BYTES = 256;
    private static final String OFFER_PREFIX = "VG1 ";
    private static final Pattern STATUS_LINE = Pattern.compile("(VG-STATUS|VG-ERROR) ([0-9]+) ([A-Z][A-Z0-9_]*)");
    private static final Event IGNORE = new Event(Kind.IGNORE, null, null, null);
    private static final Event UNSUPPORTED = new Event(Kind.UNSUPPORTED, null, null, null);

    private DesktopStatusProtocol() {}

    public static Event parse(String line) {
        if (line == null) return IGNORE;
        if ("VG-UPDATE-REQUIRED".equals(line)) return UNSUPPORTED;
        if (line.startsWith(OFFER_PREFIX)) {
            if (line.length() == OFFER_PREFIX.length() || line.indexOf('\n') >= 0 || line.indexOf('\r') >= 0) {
                return IGNORE;
            }
            return new Event(Kind.OFFER, null, null, line.substring(OFFER_PREFIX.length()));
        }

        if (line.length() > MAX_STATUS_BYTES || line.getBytes(StandardCharsets.UTF_8).length > MAX_STATUS_BYTES) {
            return IGNORE;
        }
        Matcher fields = STATUS_LINE.matcher(line);
        if (!fields.matches()) return IGNORE;
        if (!"1".equals(fields.group(2))) return UNSUPPORTED;

        String code = fields.group(3);
        try {
            if ("VG-STATUS".equals(fields.group(1))) {
                return new Event(Kind.STAGE, Stage.valueOf(code), null, null);
            }
            return new Event(Kind.FAILURE, null, Failure.valueOf(code), null);
        } catch (IllegalArgumentException unknownCode) {
            return UNSUPPORTED;
        }
    }
}
