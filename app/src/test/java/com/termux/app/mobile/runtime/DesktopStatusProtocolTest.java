package com.termux.app.mobile.runtime;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import com.termux.app.mobile.runtime.DesktopStatusProtocol.Event;
import com.termux.app.mobile.runtime.DesktopStatusProtocol.Failure;
import com.termux.app.mobile.runtime.DesktopStatusProtocol.Kind;
import com.termux.app.mobile.runtime.DesktopStatusProtocol.Stage;

import org.junit.Test;

import java.util.Collections;

public class DesktopStatusProtocolTest {
    @Test public void parsesEveryStage() {
        assertStage("AUTHENTICATED", Stage.AUTHENTICATED);
        assertStage("DEVICE_ENROLLED", Stage.DEVICE_ENROLLED);
        assertStage("POWER_WAKING", Stage.POWER_WAKING);
        assertStage("CAPTURE_STARTING", Stage.CAPTURE_STARTING);
        assertStage("MEDIA_CONNECTING", Stage.MEDIA_CONNECTING);
    }

    @Test public void parsesEveryFailure() {
        assertFailure("SSH_UNAVAILABLE", Failure.SSH_UNAVAILABLE);
        assertFailure("HOST_KEY_REJECTED", Failure.HOST_KEY_REJECTED);
        assertFailure("KEYCHAIN_LOCKED", Failure.KEYCHAIN_LOCKED);
        assertFailure("PASSWORD_REJECTED", Failure.PASSWORD_REJECTED);
        assertFailure("DEVICE_PROOF_REJECTED", Failure.DEVICE_PROOF_REJECTED);
        assertFailure("POWER_WAKE_FAILED", Failure.POWER_WAKE_FAILED);
        assertFailure("SYSTEM_ASLEEP", Failure.SYSTEM_ASLEEP);
        assertFailure("FILEVAULT_LOGIN_REQUIRED", Failure.FILEVAULT_LOGIN_REQUIRED);
        assertFailure("USER_SESSION_LOCKED", Failure.USER_SESSION_LOCKED);
        assertFailure("LID_CLOSED_NO_DISPLAY", Failure.LID_CLOSED_NO_DISPLAY);
        assertFailure("DISPLAY_UNAVAILABLE", Failure.DISPLAY_UNAVAILABLE);
        assertFailure("SCREEN_PERMISSION_REVOKED", Failure.SCREEN_PERMISSION_REVOKED);
        assertFailure("ACCESSIBILITY_PERMISSION_REVOKED", Failure.ACCESSIBILITY_PERMISSION_REVOKED);
        assertFailure("CAPTURE_START_FAILED", Failure.CAPTURE_START_FAILED);
        assertFailure("RUNTIME_UNAVAILABLE", Failure.RUNTIME_UNAVAILABLE);
        assertFailure("ICE_DIRECT_FAILED", Failure.ICE_DIRECT_FAILED);
        assertFailure("CONTROLLER_BUSY", Failure.CONTROLLER_BUSY);
        assertFailure("BATTERY_CRITICAL", Failure.BATTERY_CRITICAL);
    }

    @Test public void ignoresMalformedLinesWithoutPayload() {
        String[] invalidLines = {
            null, "", "VG-WAIT", "ERROR private-detail", "VG-STATUS", "VG-STATUS 1", "VG-ERROR 1 ",
            "VG-STATUS 1 unknown", "VG-ERROR 1 _INVALID", "VG-UPDATE-REQUIRED extra",
            "VG-STATUS 1 AUTHENTICATED private-detail", "VG-ERROR 1 PASSWORD_REJECTED private-detail",
            "VG-STATUS 1  AUTHENTICATED", "VG-STATUS 1\tAUTHENTICATED", "VG-STATUS 1 AUTHENTICATED ",
            "VG-STATUS 1 AUTHENTICATED\n", "VG-ERROR 2", "VG-ERROR 2 PRIVATE DETAIL",
            "VG-ERROR 2 p@ssword", "VG-ERROR x PASSWORD_REJECTED"
        };
        for (String line : invalidLines) {
            assertWithoutPayload(Kind.IGNORE, line);
        }
    }

    @Test public void rejectsUnsupportedVersionsWithoutPayload() {
        assertWithoutPayload(Kind.UNSUPPORTED, "VG-STATUS 2 AUTHENTICATED");
        assertWithoutPayload(Kind.UNSUPPORTED, "VG-ERROR 2 PASSWORD_REJECTED");
    }

    @Test public void rejectsUnknownCodesAndBridgeUpdateSignalWithoutPayload() {
        assertWithoutPayload(Kind.UNSUPPORTED, "VG-STATUS 1 FUTURE_STAGE");
        assertWithoutPayload(Kind.UNSUPPORTED, "VG-ERROR 1 FUTURE_FAILURE");
        assertWithoutPayload(Kind.UNSUPPORTED, "VG-ERROR 1 AUTHENTICATED");
        assertWithoutPayload(Kind.UNSUPPORTED, "VG-STATUS 1 PASSWORD_REJECTED");
        assertWithoutPayload(Kind.UNSUPPORTED, "VG-UPDATE-REQUIRED");
    }

    @Test public void rejectsStatusAndErrorLinesOver256Bytes() {
        String prefix = "VG-STATUS 2 ";
        String line = prefix + repeat("A", 256 - prefix.length());
        assertWithoutPayload(Kind.UNSUPPORTED, line);
        assertWithoutPayload(Kind.IGNORE, line + "A");
        assertWithoutPayload(Kind.IGNORE, "VG-ERROR 2 " + repeat("A", 256));
        assertWithoutPayload(Kind.IGNORE, prefix + repeat("é", 128));
    }

    @Test public void preservesTheLegacyOfferPayloadBeyond256Bytes() {
        String offer = "{\"sdp\":\"" + repeat("a", 257) + "\"}";
        Event event = DesktopStatusProtocol.parse("VG1 " + offer);
        assertEquals(Kind.OFFER, event.kind);
        assertEquals(offer, event.offer);
        assertNull(event.stage);
        assertNull(event.failure);
        assertEquals("\u0301", DesktopStatusProtocol.parse("VG1 \u0301").offer);
        assertWithoutPayload(Kind.IGNORE, "VG1 ");
        assertWithoutPayload(Kind.IGNORE, "VG1 " + offer + "\nVG-WAIT");
    }

    private static void assertStage(String code, Stage expected) {
        Event event = DesktopStatusProtocol.parse("VG-STATUS 1 " + code);
        assertEquals(Kind.STAGE, event.kind);
        assertEquals(expected, event.stage);
        assertNull(event.failure);
        assertNull(event.offer);
    }

    private static void assertFailure(String code, Failure expected) {
        Event event = DesktopStatusProtocol.parse("VG-ERROR 1 " + code);
        assertEquals(Kind.FAILURE, event.kind);
        assertEquals(expected, event.failure);
        assertNull(event.stage);
        assertNull(event.offer);
    }

    private static void assertWithoutPayload(Kind expected, String line) {
        Event event = DesktopStatusProtocol.parse(line);
        assertEquals(expected, event.kind);
        assertNull(event.stage);
        assertNull(event.failure);
        assertNull(event.offer);
    }

    private static String repeat(String value, int count) {
        return String.join("", Collections.nCopies(count, value));
    }
}
