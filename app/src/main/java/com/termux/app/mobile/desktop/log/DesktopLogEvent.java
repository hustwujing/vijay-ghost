package com.termux.app.mobile.desktop.log;

/** Immutable v1 metadata. Only DesktopLogPolicy may serialize these values. */
public final class DesktopLogEvent {
    public enum Level {
        DEBUG, INFO, WARN, ERROR
    }

    public enum Component {
        SESSION, ROUTER, SSH, CREDENTIALS, VNC, WEBRTC, BRIDGE, ICE, INPUT, LAUNCHER, SELF_CHECK, TRUST,
        POWER, ENVIRONMENT, CAPTURE
    }

    public enum Event {
        START, READY, END, ROUTE, STATUS, CREDENTIAL_SAVED, CREDENTIAL_MANUAL, AUTHENTICATION, PROOF,
        TRUST_READ, TRUST_WRITE, POWER_ASSERTION, CLASSIFICATION, REBUILD, STOP, STATS, OFFER, ANSWER,
        CANDIDATE, FIRST_FRAME, TAP_COUNT, KEY_COUNT, SCROLL_COUNT, FALLBACK, HANDOFF, DISCONNECT
    }

    public enum Stage {
        ROUTING, SSH_CONNECTING, AUTHENTICATING, AUTHENTICATED, DEVICE_ENROLLED, POWER_WAKING,
        CAPTURE_STARTING, MEDIA_CONNECTING, CONNECTED, SWITCHING, DISCONNECTED
    }

    public enum Outcome {
        STARTED, SUCCESS, FAILURE, TIMEOUT, CANCELLED, SKIPPED
    }

    public enum Code {
        SSH_UNAVAILABLE, SSH_KEY_REJECTED, HOST_KEY_REJECTED, KEYCHAIN_LOCKED, PASSWORD_REJECTED, DEVICE_PROOF_REJECTED,
        POWER_WAKE_FAILED, SYSTEM_ASLEEP, FILEVAULT_LOGIN_REQUIRED, USER_SESSION_LOCKED,
        LID_CLOSED_NO_DISPLAY, DISPLAY_UNAVAILABLE, SCREEN_PERMISSION_REVOKED,
        ACCESSIBILITY_PERMISSION_REVOKED, CAPTURE_START_FAILED, RUNTIME_UNAVAILABLE, ICE_DIRECT_FAILED,
        CONTROLLER_BUSY, BATTERY_CRITICAL
    }

    public final long timeMs, monoMs;
    public final Level level;
    public final Component component;
    public final Event event;
    public final String sessionId, targetTag;
    public final Stage stage;
    public final Outcome outcome;
    public final Code code;
    public final Long durationMs, bytesIn, bytesOut, frames, width, height, count;

    private DesktopLogEvent(Builder b) {
        timeMs = b.timeMs;
        monoMs = b.monoMs;
        level = b.level;
        component = b.component;
        event = b.event;
        sessionId = b.sessionId;
        targetTag = b.targetTag;
        stage = b.stage;
        outcome = b.outcome;
        code = b.code;
        durationMs = b.durationMs;
        bytesIn = b.bytesIn;
        bytesOut = b.bytesOut;
        frames = b.frames;
        width = b.width;
        height = b.height;
        count = b.count;
    }

    // Apply the installation tag after the serial writer has loaded its private salt.
    DesktopLogEvent withTargetTag(String value) {
        Builder copy = builder(timeMs, monoMs, level, component, event, sessionId)
            .targetTag(value).stage(stage).outcome(outcome).code(code);
        copy.durationMs = durationMs;
        copy.bytesIn = bytesIn;
        copy.bytesOut = bytesOut;
        copy.frames = frames;
        copy.width = width;
        copy.height = height;
        copy.count = count;
        return copy.build();
    }

    /** timeMs is Unix epoch milliseconds. monoMs is a monotonic clock reading. */
    public static Builder builder(long timeMs, long monoMs, Level level, Component component,
                                  Event event, String sessionId) {
        return new Builder(timeMs, monoMs, level, component, event, sessionId);
    }

    public static final class Builder {
        private final long timeMs, monoMs;
        private final Level level;
        private final Component component;
        private final Event event;
        private final String sessionId;
        private String targetTag;
        private Stage stage;
        private Outcome outcome;
        private Code code;
        private Long durationMs, bytesIn, bytesOut, frames, width, height, count;

        private Builder(long timeMs, long monoMs, Level level, Component component, Event event, String sessionId) {
            this.timeMs = timeMs;
            this.monoMs = monoMs;
            this.level = level;
            this.component = component;
            this.event = event;
            this.sessionId = sessionId;
        }

        public Builder targetTag(String value) { targetTag = value; return this; }
        public Builder stage(Stage value) { stage = value; return this; }
        public Builder outcome(Outcome value) { outcome = value; return this; }
        public Builder code(Code value) { code = value; return this; }
        public Builder durationMs(long value) { durationMs = value; return this; }
        public Builder bytesIn(long value) { bytesIn = value; return this; }
        public Builder bytesOut(long value) { bytesOut = value; return this; }
        public Builder frames(long value) { frames = value; return this; }
        public Builder width(long value) { width = value; return this; }
        public Builder height(long value) { height = value; return this; }
        public Builder count(long value) { count = value; return this; }
        public DesktopLogEvent build() { return new DesktopLogEvent(this); }
    }
}
