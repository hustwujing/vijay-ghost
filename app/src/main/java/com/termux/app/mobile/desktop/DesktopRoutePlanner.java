package com.termux.app.mobile.desktop;

import com.termux.app.mobile.runtime.DesktopStatusProtocol.Failure;

/** Immutable per-session fallback budget. Retain decision.next even across a hot upgrade. */
public final class DesktopRoutePlanner {
    public enum ProbeResult {
        READY, LOCKED, LOGIN_WINDOW, CLIENT_UNAVAILABLE, RUNTIME_UNAVAILABLE, PERMISSION_UNAVAILABLE,
        TIMEOUT, UNAVAILABLE, UPDATE_REQUIRED, HOST_KEY_REJECTED, SSH_KEY_REJECTED, CANCELLED
    }
    public enum Route { WEBRTC, VNC, STOP, UPDATE_REQUIRED }
    public enum CredentialAvailability { READY_SAVED_MAC, PROMPT_NEEDED }
    public enum Action { START_VNC, PROMPT_MAC, STOP }

    public static final class RouteDecision {
        public final Action action;
        public final DesktopRoutePlanner next;

        private RouteDecision(Action action, DesktopRoutePlanner next) {
            this.action = action;
            this.next = next;
        }
    }

    private final boolean spent;

    public DesktopRoutePlanner() { this(false); }
    DesktopRoutePlanner(boolean spent) { this.spent = spent; }
    boolean spent() { return spent; }

    public static Route initial(ProbeResult probe) {
        switch (probe) {
            case READY: return Route.WEBRTC;
            case LOCKED:
            case LOGIN_WINDOW:
            case CLIENT_UNAVAILABLE:
            case RUNTIME_UNAVAILABLE:
            case PERMISSION_UNAVAILABLE:
            case TIMEOUT:
            case UNAVAILABLE:
                return Route.VNC;
            case UPDATE_REQUIRED: return Route.UPDATE_REQUIRED;
            default: return Route.STOP;
        }
    }

    public RouteDecision fallback(Route current, ProbeResult failure, CredentialAvailability credential) {
        return decide(current, initial(failure) == Route.VNC, credential);
    }

    public RouteDecision fallback(Route current, Failure failure, CredentialAvailability credential) {
        return decide(current, canFallback(current, failure), credential);
    }

    boolean canFallback(Route current, Failure failure) {
        if (spent || current != Route.WEBRTC || failure == null) return false;
        switch (failure) {
            case CAPTURE_START_FAILED:
            case ICE_DIRECT_FAILED:
            case POWER_WAKE_FAILED:
            case DISPLAY_UNAVAILABLE:
            case LID_CLOSED_NO_DISPLAY:
            case USER_SESSION_LOCKED:
            case RUNTIME_UNAVAILABLE:
            case SCREEN_PERMISSION_REVOKED:
            case ACCESSIBILITY_PERMISSION_REVOKED:
                return true;
            default:
                // Includes authentication, host key and device proof failures.
                return false;
        }
    }

    private RouteDecision decide(Route current, boolean recoverable, CredentialAvailability credential) {
        if (spent || current != Route.WEBRTC || !recoverable) return new RouteDecision(Action.STOP, this);
        Action action = credential == CredentialAvailability.READY_SAVED_MAC ? Action.START_VNC : Action.PROMPT_MAC;
        return new RouteDecision(action, new DesktopRoutePlanner(true));
    }
}
