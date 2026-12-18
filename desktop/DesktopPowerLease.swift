import Foundation
import IOKit.pwr_mgt

typealias PowerAssertionToken = UInt32

enum PowerAssertionKind {
    case handshakeSystem, sessionSystem, sessionDisplay
}

protocol PowerManaging {
    func declareRemoteUserActivity() throws -> PowerAssertionToken
    func create(_ kind: PowerAssertionKind, timeout: TimeInterval) throws -> PowerAssertionToken
    func release(_ token: PowerAssertionToken) throws
}

enum PowerLeaseError: Error {
    case wakeFailed, releaseFailed, missingHandshake
}

struct SystemPowerManager: PowerManaging {
    func declareRemoteUserActivity() throws -> PowerAssertionToken {
        var token: IOPMAssertionID = 0
        let result = IOPMAssertionDeclareUserActivity(
            "Vijay Ghost Remote Activity" as CFString, kIOPMUserActiveRemote, &token
        )
        guard result == kIOReturnSuccess else { throw PowerLeaseError.wakeFailed }
        return token
    }

    func create(_ kind: PowerAssertionKind, timeout: TimeInterval) throws -> PowerAssertionToken {
        let type = kind == .sessionDisplay
            ? kIOPMAssertPreventUserIdleDisplaySleep : kIOPMAssertPreventUserIdleSystemSleep
        var token: IOPMAssertionID = 0
        let result = IOPMAssertionCreateWithDescription(
            type as CFString, "Vijay Ghost \(kind)" as CFString, nil, nil, nil,
            timeout, kIOPMAssertionTimeoutActionRelease as CFString, &token
        )
        guard result == kIOReturnSuccess else { throw PowerLeaseError.wakeFailed }
        return token
    }

    func release(_ token: PowerAssertionToken) throws {
        let result = IOPMAssertionRelease(token)
        // The system may already have expired the activity or handshake.
        guard result == kIOReturnSuccess || result == kIOReturnNotFound else {
            throw PowerLeaseError.releaseFailed
        }
    }
}

@MainActor final class DesktopPowerLease {
    private let power: PowerManaging
    private var handshake: [PowerAssertionToken] = []
    private var session: [PowerAssertionToken] = []
    private var pendingRelease: [PowerAssertionToken] = []
    private var consumers = 0
    private(set) var cleanupFailed = false

    init(power: PowerManaging = SystemPowerManager()) {
        self.power = power
    }

    func beginHandshake() throws {
        guard handshake.isEmpty && consumers == 0 else { return }
        guard pendingRelease.isEmpty else { throw PowerLeaseError.releaseFailed }
        cleanupFailed = false
        do {
            handshake.append(try power.declareRemoteUserActivity())
            handshake.append(try power.create(.handshakeSystem, timeout: 45))
        } catch {
            close()
            throw error
        }
    }

    func beginCapture() throws {
        guard consumers == 0 else { return }
        guard !handshake.isEmpty else { throw PowerLeaseError.missingHandshake }
        do {
            // Each viewer has its own deadline. Keep the pair until the last one leaves.
            session.append(try power.create(.sessionSystem, timeout: 0))
            session.append(try power.create(.sessionDisplay, timeout: 0))
            release(handshake)
            handshake.removeAll()
            guard !cleanupFailed else { throw PowerLeaseError.releaseFailed }
            consumers = 1
        } catch {
            close()
            throw error
        }
    }

    func retainCapture() {
        if consumers > 0 { consumers += 1 }
    }

    func releaseCapture() {
        guard consumers > 0 else { return }
        consumers -= 1
        if consumers == 0 { close() }
    }

    func close() {
        consumers = 0
        release(session + handshake)
        session.removeAll()
        handshake.removeAll()
        // Retry a transient failure once, keeping any unresolved tokens for the next close.
        let retry = pendingRelease
        pendingRelease.removeAll()
        release(retry)
    }

    private func release(_ tokens: [PowerAssertionToken]) {
        for token in tokens.reversed() {
            do { try power.release(token) }
            catch {
                cleanupFailed = true
                pendingRelease.append(token)
            }
        }
    }

    isolated deinit { close() }
}
