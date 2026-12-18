import CryptoKit
import Foundation

/// Immutable v1 metadata. Only DesktopLogPolicy may serialize these values.
struct DesktopLogEvent {
    enum Level: String, CaseIterable {
        case debug = "DEBUG"
        case info = "INFO"
        case warn = "WARN"
        case error = "ERROR"
    }

    enum Component: String, CaseIterable {
        case session = "SESSION"
        case router = "ROUTER"
        case ssh = "SSH"
        case credentials = "CREDENTIALS"
        case vnc = "VNC"
        case webrtc = "WEBRTC"
        case bridge = "BRIDGE"
        case ice = "ICE"
        case input = "INPUT"
        case launcher = "LAUNCHER"
        case selfCheck = "SELF_CHECK"
        case trust = "TRUST"
        case power = "POWER"
        case environment = "ENVIRONMENT"
        case capture = "CAPTURE"
    }

    enum Event: String, CaseIterable {
        case start = "START"
        case ready = "READY"
        case end = "END"
        case route = "ROUTE"
        case status = "STATUS"
        case credentialSaved = "CREDENTIAL_SAVED"
        case credentialManual = "CREDENTIAL_MANUAL"
        case authentication = "AUTHENTICATION"
        case proof = "PROOF"
        case trustRead = "TRUST_READ"
        case trustWrite = "TRUST_WRITE"
        case powerAssertion = "POWER_ASSERTION"
        case classification = "CLASSIFICATION"
        case rebuild = "REBUILD"
        case stop = "STOP"
        case stats = "STATS"
        case offer = "OFFER"
        case answer = "ANSWER"
        case candidate = "CANDIDATE"
        case firstFrame = "FIRST_FRAME"
        case tapCount = "TAP_COUNT"
        case keyCount = "KEY_COUNT"
        case scrollCount = "SCROLL_COUNT"
        case fallback = "FALLBACK"
        case handoff = "HANDOFF"
        case disconnect = "DISCONNECT"
    }

    enum Stage: String, CaseIterable {
        case routing = "ROUTING"
        case sshConnecting = "SSH_CONNECTING"
        case authenticating = "AUTHENTICATING"
        case authenticated = "AUTHENTICATED"
        case deviceEnrolled = "DEVICE_ENROLLED"
        case powerWaking = "POWER_WAKING"
        case captureStarting = "CAPTURE_STARTING"
        case mediaConnecting = "MEDIA_CONNECTING"
        case connected = "CONNECTED"
        case switching = "SWITCHING"
        case disconnected = "DISCONNECTED"
    }

    enum Outcome: String, CaseIterable {
        case started = "STARTED"
        case success = "SUCCESS"
        case failure = "FAILURE"
        case timeout = "TIMEOUT"
        case cancelled = "CANCELLED"
        case skipped = "SKIPPED"
    }

    enum Code: String, CaseIterable {
        case sshUnavailable = "SSH_UNAVAILABLE"
        case sshKeyRejected = "SSH_KEY_REJECTED"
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

    let timeMs, monoMs: Int64
    let level: Level
    let component: Component
    let event: Event
    let sessionId: String
    let targetTag: String?
    let stage: Stage?
    let outcome: Outcome?
    let code: Code?
    let durationMs, bytesIn, bytesOut, frames, width, height, count: Int64?

    /// timeMs is Unix epoch milliseconds. monoMs is a monotonic clock reading.
    init(timeMs: Int64, monoMs: Int64, level: Level, component: Component, event: Event, sessionId: String,
         targetTag: String? = nil, stage: Stage? = nil, outcome: Outcome? = nil, code: Code? = nil,
         durationMs: Int64? = nil, bytesIn: Int64? = nil, bytesOut: Int64? = nil, frames: Int64? = nil,
         width: Int64? = nil, height: Int64? = nil, count: Int64? = nil) {
        self.timeMs = timeMs
        self.monoMs = monoMs
        self.level = level
        self.component = component
        self.event = event
        self.sessionId = sessionId
        self.targetTag = targetTag
        self.stage = stage
        self.outcome = outcome
        self.code = code
        self.durationMs = durationMs
        self.bytesIn = bytesIn
        self.bytesOut = bytesOut
        self.frames = frames
        self.width = width
        self.height = height
        self.count = count
    }
}

/// The only v1 writer. Returns nil on rejection, never a fallback message.
enum DesktopLogPolicy {
    static let maxLineBytes = 4096
    private static let utc: DateFormatter = {
        let formatter = DateFormatter()
        formatter.locale = Locale(identifier: "en_US_POSIX")
        formatter.calendar = Calendar(identifier: .gregorian)
        formatter.timeZone = TimeZone(secondsFromGMT: 0)
        formatter.dateFormat = "yyyy-MM-dd'T'HH:mm:ss"
        return formatter
    }()

    /// HMAC the canonical ConnectionShortcut ID with at least 32 random bytes from this installation.
    static func targetTag(installSalt: Data, shortcutId: String) -> String? {
        guard installSalt.count >= 32, (1...64).contains(shortcutId.utf8.count),
              shortcutId.utf8.allSatisfy({ byte in
                  switch byte {
                  case 48...57, 65...90, 97...122, 46, 95, 45: return true // [A-Za-z0-9._-]
                  default: return false
                  }
              }) else { return nil }
        let hash = HMAC<SHA256>.authenticationCode(for: Data(shortcutId.utf8), using: SymmetricKey(data: installSalt))
        return hash.prefix(8).map { String(format: "%02x", $0) }.joined()
    }

    private static func lowerHex(_ id: String, bytes: Int) -> Bool {
        id.utf8.count == bytes && id.utf8.allSatisfy { (48...57).contains($0) || (97...102).contains($0) }
    }

    static func isSessionId(_ id: String) -> Bool {
        lowerHex(id, bytes: 32)
    }

    // targetTag is common correlation metadata. All other optional fields depend on the event.
    private static func allowsFields(_ e: DesktopLogEvent) -> Bool {
        let media = e.component == .vnc || e.component == .webrtc || e.component == .capture
        let noBytes = e.bytesIn == nil && e.bytesOut == nil
        let noDimensions = e.width == nil && e.height == nil
        switch e.event {
        case .tapCount, .keyCount, .scrollCount:
            return e.component == .input && e.count != nil
                && noBytes && noDimensions && e.frames == nil && e.durationMs == nil
                && e.stage == nil && e.outcome == nil && e.code == nil
        case .offer, .answer, .candidate:
            // One directional byte length, optional sequence (count), duration and outcome.
            return e.component == .bridge && (e.bytesIn == nil) != (e.bytesOut == nil)
                && noDimensions && e.frames == nil && e.stage == nil && e.code == nil
        case .stats:
            return media
        case .firstFrame:
            return media && noBytes && e.frames == nil && e.count == nil
        case .start, .ready, .end, .route, .status,
             .credentialSaved, .credentialManual, .authentication, .proof,
             .trustRead, .trustWrite, .powerAssertion, .classification,
             .rebuild, .stop, .fallback, .handoff, .disconnect:
            return e.component != .input && noBytes && noDimensions && e.frames == nil && e.count == nil
        }
    }

    static func encode(_ e: DesktopLogEvent) -> String? {
        // Restrict time to the Unix epoch through the last four-digit UTC year.
        guard (0...253402300799999).contains(e.timeMs), e.monoMs >= 0, isSessionId(e.sessionId), allowsFields(e),
              e.targetTag.map({ lowerHex($0, bytes: 16) }) ?? true,
              [e.durationMs, e.bytesIn, e.bytesOut, e.frames, e.count].allSatisfy({ ($0 ?? 0) >= 0 }),
              [e.width, e.height].allSatisfy({ (1...65535).contains($0 ?? 1) }) else { return nil }

        // Preserve milliseconds as integers even for dates near the upper bound.
        let seconds = Date(timeIntervalSince1970: Double(e.timeMs / 1000))
        let time = utc.string(from: seconds) + String(format: ".%03dZ", Int32(e.timeMs % 1000))
        // Only fixed ASCII tokens, validated identifiers and decimal integers reach this writer.
        var line = "{\"v\":1,\"time\":\"\(time)\",\"monoMs\":\(e.monoMs)"
        line += ",\"level\":\"\(e.level.rawValue)\",\"component\":\"\(e.component.rawValue)\""
        line += ",\"event\":\"\(e.event.rawValue)\",\"sessionId\":\"\(e.sessionId)\""
        if let tag = e.targetTag { line += ",\"targetTag\":\"\(tag)\"" }
        if let stage = e.stage { line += ",\"stage\":\"\(stage.rawValue)\"" }
        if let outcome = e.outcome { line += ",\"outcome\":\"\(outcome.rawValue)\"" }
        if let code = e.code { line += ",\"code\":\"\(code.rawValue)\"" }
        if let duration = e.durationMs { line += ",\"durationMs\":\(duration)" }
        if let bytes = e.bytesIn { line += ",\"bytesIn\":\(bytes)" }
        if let bytes = e.bytesOut { line += ",\"bytesOut\":\(bytes)" }
        if let frames = e.frames { line += ",\"frames\":\(frames)" }
        if let width = e.width { line += ",\"width\":\(width)" }
        if let height = e.height { line += ",\"height\":\(height)" }
        if let count = e.count { line += ",\"count\":\(count)" }
        line += "}\n"
        return line.utf8.count <= maxLineBytes ? line : nil
    }
}
