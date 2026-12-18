package com.termux.app.mobile.desktop;

import com.termux.app.mobile.runtime.DesktopStatusProtocol.Failure;
import org.junit.Test;

import static com.termux.app.mobile.desktop.DesktopRoutePlanner.*;
import static com.termux.app.mobile.desktop.DesktopRoutePlanner.Route.*;
import static com.termux.app.mobile.desktop.DesktopRoutePlanner.Action.*;
import static com.termux.app.mobile.desktop.DesktopRoutePlanner.CredentialAvailability.*;
import static org.junit.Assert.*;

public class DesktopRoutePlannerTest {
    @Test public void initialRequiresPositiveReadinessAndStopsOnSecurityOrVersionFailure() {
        assertEquals(WEBRTC, initial(ProbeResult.READY));
        for (ProbeResult state : new ProbeResult[] { ProbeResult.LOCKED, ProbeResult.LOGIN_WINDOW,
                ProbeResult.CLIENT_UNAVAILABLE, ProbeResult.RUNTIME_UNAVAILABLE,
                ProbeResult.PERMISSION_UNAVAILABLE, ProbeResult.TIMEOUT, ProbeResult.UNAVAILABLE }) {
            assertEquals(state.name(), VNC, initial(state));
        }
        assertEquals(Route.UPDATE_REQUIRED, initial(ProbeResult.UPDATE_REQUIRED));
        assertEquals(Route.STOP, initial(ProbeResult.HOST_KEY_REJECTED));
        assertEquals(Route.STOP, initial(ProbeResult.SSH_KEY_REJECTED));
        assertEquals(Route.STOP, initial(ProbeResult.CANCELLED));
    }

    @Test public void onlyAnUnlockedValidMacCredentialMayStartVncSilently() {
        DesktopRoutePlanner plan = new DesktopRoutePlanner();
        for (Failure failure : new Failure[] { Failure.CAPTURE_START_FAILED, Failure.ICE_DIRECT_FAILED,
                Failure.DISPLAY_UNAVAILABLE, Failure.LID_CLOSED_NO_DISPLAY, Failure.USER_SESSION_LOCKED,
                Failure.RUNTIME_UNAVAILABLE, Failure.SCREEN_PERMISSION_REVOKED,
                Failure.ACCESSIBILITY_PERMISSION_REVOKED, Failure.POWER_WAKE_FAILED }) {
            assertEquals(failure.name(), START_VNC, plan.fallback(WEBRTC, failure, READY_SAVED_MAC).action);
            assertEquals(failure.name(), PROMPT_MAC, plan.fallback(WEBRTC, failure, PROMPT_NEEDED).action);
        }
        assertEquals(START_VNC, plan.fallback(WEBRTC, ProbeResult.CLIENT_UNAVAILABLE, READY_SAVED_MAC).action);
        assertEquals(PROMPT_MAC, plan.fallback(WEBRTC, ProbeResult.LOGIN_WINDOW, PROMPT_NEEDED).action);
        assertEquals(Action.STOP, plan.fallback(WEBRTC, ProbeResult.UPDATE_REQUIRED, READY_SAVED_MAC).action);
    }

    @Test public void authenticationAndNonRecoverableFailuresNeverChangeTransport() {
        DesktopRoutePlanner plan = new DesktopRoutePlanner();
        for (CredentialAvailability availability : CredentialAvailability.values()) {
            for (Failure failure : new Failure[] { Failure.PASSWORD_REJECTED, Failure.DEVICE_PROOF_REJECTED,
                    Failure.HOST_KEY_REJECTED, Failure.SSH_UNAVAILABLE, Failure.KEYCHAIN_LOCKED,
                    Failure.FILEVAULT_LOGIN_REQUIRED, Failure.SYSTEM_ASLEEP,
                    Failure.BATTERY_CRITICAL, Failure.CONTROLLER_BUSY }) {
                assertEquals(failure.name(), Action.STOP, plan.fallback(WEBRTC, failure, availability).action);
            }
            for (Failure failure : Failure.values())
                assertEquals(failure.name(), Action.STOP, plan.fallback(VNC, failure, availability).action);
        }
    }

    @Test public void oneBudgetPerSessionSurvivesPromptAndHotUpgrade() {
        DesktopRoutePlanner original = new DesktopRoutePlanner();
        for (CredentialAvailability availability : CredentialAvailability.values()) {
            RouteDecision first = original.fallback(WEBRTC, Failure.CAPTURE_START_FAILED, availability);
            assertNotEquals(Action.STOP, first.action);
            assertEquals(Action.STOP, first.next.fallback(WEBRTC, Failure.ICE_DIRECT_FAILED, availability).action);
            assertEquals(Action.STOP, first.next.fallback(WEBRTC, ProbeResult.LOCKED, availability).action);
        }
    }
}
