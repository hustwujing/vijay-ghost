enum DesktopStage: String {
    case authenticated = "AUTHENTICATED"
    case deviceEnrolled = "DEVICE_ENROLLED"
    case powerWaking = "POWER_WAKING"
    case captureStarting = "CAPTURE_STARTING"
    case mediaConnecting = "MEDIA_CONNECTING"
}

enum DesktopFailure: String {
    case sshUnavailable = "SSH_UNAVAILABLE"
    case hostKeyRejected = "HOST_KEY_REJECTED"
    case keychainLocked = "KEYCHAIN_LOCKED"
    case passwordRejected = "PASSWORD_REJECTED"
    case deviceProofRejected = "DEVICE_PROOF_REJECTED"
    case powerWakeFailed = "POWER_WAKE_FAILED"
    case systemAsleep = "SYSTEM_ASLEEP"
    case fileVaultLoginRequired = "FILEVAULT_LOGIN_REQUIRED"
    case userSessionLocked = "USER_SESSION_LOCKED"
    case lidClosedNoDisplay = "LID_CLOSED_NO_DISPLAY"
    case displayUnavailable = "DISPLAY_UNAVAILABLE"
    case screenPermissionRevoked = "SCREEN_PERMISSION_REVOKED"
    case accessibilityPermissionRevoked = "ACCESSIBILITY_PERMISSION_REVOKED"
    case captureStartFailed = "CAPTURE_START_FAILED"
    case runtimeUnavailable = "RUNTIME_UNAVAILABLE"
    case iceDirectFailed = "ICE_DIRECT_FAILED"
    case controllerBusy = "CONTROLLER_BUSY"
    case batteryCritical = "BATTERY_CRITICAL"
}

enum DesktopStatusProtocol {
    enum Event: Equatable {
        case stage(DesktopStage)
        case failure(DesktopFailure)
        case offer(String)
        case ignore
        case unsupported
    }

    private static let version = "1"
    private static let maxStatusBytes = 256
    private static let statusPrefix = "VG-STATUS"
    private static let errorPrefix = "VG-ERROR"
    private static let offerPrefix = "VG1 "
    private static let digits = UInt8(ascii: "0")...UInt8(ascii: "9")
    private static let uppercaseLetters = UInt8(ascii: "A")...UInt8(ascii: "Z")

    static func encode(stage: DesktopStage) -> String {
        "\(statusPrefix) \(version) \(stage.rawValue)"
    }

    static func encode(failure: DesktopFailure) -> String {
        "\(errorPrefix) \(version) \(failure.rawValue)"
    }

    static func parse(_ line: String) -> Event {
        if line == "VG-UPDATE-REQUIRED" { return .unsupported }
        let bytes = line.utf8
        if bytes.starts(with: offerPrefix.utf8) {
            let offer = bytes.dropFirst(offerPrefix.utf8.count)
            guard !offer.isEmpty, !offer.contains(UInt8(ascii: "\n")), !offer.contains(UInt8(ascii: "\r")) else {
                return .ignore
            }
            return .offer(String(decoding: offer, as: UTF8.self))
        }

        guard bytes.count <= maxStatusBytes else { return .ignore }
        let fields = line.split(separator: " ", omittingEmptySubsequences: false)
        guard fields.count == 3,
              fields[0] == statusPrefix || fields[0] == errorPrefix,
              !fields[1].isEmpty, fields[1].utf8.allSatisfy(digits.contains),
              isCode(fields[2]) else { return .ignore }
        guard fields[1] == version else { return .unsupported }

        let code = String(fields[2])
        if fields[0] == statusPrefix, let stage = DesktopStage(rawValue: code) {
            return .stage(stage)
        }
        if fields[0] == errorPrefix, let failure = DesktopFailure(rawValue: code) {
            return .failure(failure)
        }
        return .unsupported
    }

    private static func isCode(_ code: Substring) -> Bool {
        guard let first = code.utf8.first, uppercaseLetters.contains(first) else { return false }
        return code.utf8.allSatisfy { uppercaseLetters.contains($0) || digits.contains($0) || $0 == UInt8(ascii: "_") }
    }
}
