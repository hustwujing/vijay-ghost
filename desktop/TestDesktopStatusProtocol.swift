@main struct TestDesktopStatusProtocol {
    static func main() {
        testStages()
        testFailures()
        testInvalidLines()
        testVersionAndByteLimit()
        testLegacyOffer()
        print("Desktop status protocol tests passed")
    }

    private static func testStages() {
        let stages: [(DesktopStage, String)] = [
            (.authenticated, "AUTHENTICATED"),
            (.deviceEnrolled, "DEVICE_ENROLLED"),
            (.powerWaking, "POWER_WAKING"),
            (.captureStarting, "CAPTURE_STARTING"),
            (.mediaConnecting, "MEDIA_CONNECTING")
        ]
        for (stage, code) in stages {
            let line = DesktopStatusProtocol.encode(stage: stage)
            precondition(line == "VG-STATUS 1 \(code)")
            precondition(DesktopStatusProtocol.parse(line) == .stage(stage))
        }
    }

    private static func testFailures() {
        let failures: [(DesktopFailure, String)] = [
            (.sshUnavailable, "SSH_UNAVAILABLE"),
            (.hostKeyRejected, "HOST_KEY_REJECTED"),
            (.keychainLocked, "KEYCHAIN_LOCKED"),
            (.passwordRejected, "PASSWORD_REJECTED"),
            (.deviceProofRejected, "DEVICE_PROOF_REJECTED"),
            (.powerWakeFailed, "POWER_WAKE_FAILED"),
            (.systemAsleep, "SYSTEM_ASLEEP"),
            (.fileVaultLoginRequired, "FILEVAULT_LOGIN_REQUIRED"),
            (.userSessionLocked, "USER_SESSION_LOCKED"),
            (.lidClosedNoDisplay, "LID_CLOSED_NO_DISPLAY"),
            (.displayUnavailable, "DISPLAY_UNAVAILABLE"),
            (.screenPermissionRevoked, "SCREEN_PERMISSION_REVOKED"),
            (.accessibilityPermissionRevoked, "ACCESSIBILITY_PERMISSION_REVOKED"),
            (.captureStartFailed, "CAPTURE_START_FAILED"),
            (.runtimeUnavailable, "RUNTIME_UNAVAILABLE"),
            (.iceDirectFailed, "ICE_DIRECT_FAILED"),
            (.controllerBusy, "CONTROLLER_BUSY"),
            (.batteryCritical, "BATTERY_CRITICAL")
        ]
        for (failure, code) in failures {
            let line = DesktopStatusProtocol.encode(failure: failure)
            precondition(line == "VG-ERROR 1 \(code)")
            precondition(DesktopStatusProtocol.parse(line) == .failure(failure))
        }
    }

    private static func testInvalidLines() {
        let invalidLines = [
            "", "VG-WAIT", "ERROR private-detail", "VG-STATUS", "VG-STATUS 1", "VG-ERROR 1 ",
            "VG-STATUS 1 unknown", "VG-ERROR 1 _INVALID", "VG-UPDATE-REQUIRED extra",
            "VG-STATUS 1 AUTHENTICATED private-detail", "VG-ERROR 1 PASSWORD_REJECTED private-detail",
            "VG-STATUS 1  AUTHENTICATED", "VG-STATUS 1\tAUTHENTICATED", "VG-STATUS 1 AUTHENTICATED ",
            "VG-STATUS 1 AUTHENTICATED\n", "VG-ERROR 2", "VG-ERROR 2 PRIVATE DETAIL",
            "VG-ERROR 2 p@ssword", "VG-ERROR x PASSWORD_REJECTED"
        ]
        for line in invalidLines {
            precondition(DesktopStatusProtocol.parse(line) == .ignore)
        }
    }

    private static func testVersionAndByteLimit() {
        for line in ["VG-STATUS 1 FUTURE_STAGE", "VG-ERROR 1 FUTURE_FAILURE", "VG-UPDATE-REQUIRED",
                     "VG-ERROR 1 AUTHENTICATED", "VG-STATUS 1 PASSWORD_REJECTED"] {
            precondition(DesktopStatusProtocol.parse(line) == .unsupported)
        }
        precondition(DesktopStatusProtocol.parse("VG-STATUS 2 AUTHENTICATED") == .unsupported)
        precondition(DesktopStatusProtocol.parse("VG-ERROR 2 PASSWORD_REJECTED") == .unsupported)

        let prefix = "VG-STATUS 2 "
        let line = prefix + String(repeating: "A", count: 256 - prefix.utf8.count)
        precondition(DesktopStatusProtocol.parse(line) == .unsupported)
        precondition(DesktopStatusProtocol.parse(line + "A") == .ignore)
        precondition(DesktopStatusProtocol.parse("VG-ERROR 2 " + String(repeating: "A", count: 256)) == .ignore)
        precondition(DesktopStatusProtocol.parse(prefix + String(repeating: "é", count: 128)) == .ignore)
    }

    private static func testLegacyOffer() {
        let offer = "{\"sdp\":\"" + String(repeating: "a", count: 257) + "\"}"
        precondition(DesktopStatusProtocol.parse("VG1 " + offer) == .offer(offer))
        precondition(DesktopStatusProtocol.parse("VG1 \u{301}") == .offer("\u{301}"))
        precondition(DesktopStatusProtocol.parse("VG1 ") == .ignore)
        precondition(DesktopStatusProtocol.parse("VG1 " + offer + "\nVG-WAIT") == .ignore)
    }
}
