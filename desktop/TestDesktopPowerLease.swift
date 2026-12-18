import Foundation

private final class FakePower: PowerManaging {
    enum Event: Equatable {
        case activity
        case create(PowerAssertionKind, TimeInterval)
        case release(PowerAssertionToken)
    }
    struct Failure: Error {}

    var failOnce: Event?
    var unavailable: Event?
    private(set) var events: [Event] = []
    private(set) var live = Set<PowerAssertionToken>()
    private var next: PowerAssertionToken = 1

    private func record(_ event: Event) throws {
        events.append(event)
        if event == unavailable { throw Failure() }
        if event == failOnce {
            failOnce = nil
            throw Failure()
        }
    }

    private func acquire(_ event: Event) throws -> PowerAssertionToken {
        try record(event)
        live.insert(next)
        defer { next += 1 }
        return next
    }

    func declareRemoteUserActivity() throws -> PowerAssertionToken {
        try acquire(.activity)
    }

    func create(_ kind: PowerAssertionKind, timeout: TimeInterval) throws -> PowerAssertionToken {
        try acquire(.create(kind, timeout))
    }

    func release(_ token: PowerAssertionToken) throws {
        try record(.release(token))
        precondition(live.remove(token) != nil, "unknown or already released token")
    }
}

@main @MainActor struct TestDesktopPowerLease {
    static func main() throws {
        try sharedCapture()
        try cancellationAndReuse()
        try rollback()
        try cleanupFailure()
        try repeatedFailure()
        try abandonedLease()
        print("Desktop power lease tests passed")
    }

    static func sharedCapture() throws {
        let power = FakePower()
        let lease = DesktopPowerLease(power: power)
        do {
            try lease.beginCapture()
            preconditionFailure("capture before handshake")
        } catch PowerLeaseError.missingHandshake {}
        precondition(power.events.isEmpty)
        try lease.beginHandshake()
        try lease.beginHandshake()
        precondition(power.events == [.activity, .create(.handshakeSystem, 45)])
        try lease.beginCapture()
        precondition(Array(power.events.prefix(4)) == [
            .activity, .create(.handshakeSystem, 45),
            .create(.sessionSystem, 0), .create(.sessionDisplay, 0)
        ], "releasing the handshake early leaves an assertion gap")
        try lease.beginCapture()
        precondition(power.live == [3, 4])
        lease.retainCapture()
        lease.retainCapture()
        lease.releaseCapture()
        lease.releaseCapture()
        precondition(power.live == [3, 4] && power.events.count == 6)
        lease.releaseCapture()
        precondition(power.live.isEmpty && !lease.cleanupFailed)
        lease.releaseCapture()
        lease.close()
        lease.close()
        precondition(power.events.count == 8)
    }

    static func cancellationAndReuse() throws {
        let power = FakePower()
        let lease = DesktopPowerLease(power: power)
        try lease.beginHandshake()
        lease.close()
        lease.close()
        precondition(power.live.isEmpty)
        try lease.beginHandshake()
        try lease.beginCapture()
        lease.retainCapture()
        lease.close()
        lease.releaseCapture()
        precondition(power.live.isEmpty)
    }

    static func rollback() throws {
        let failures: [FakePower.Event] = [
            .activity, .create(.handshakeSystem, 45),
            .create(.sessionSystem, 0), .create(.sessionDisplay, 0),
            .release(1), .release(2)
        ]
        for failure in failures {
            let power = FakePower()
            power.failOnce = failure
            let lease = DesktopPowerLease(power: power)
            do {
                try lease.beginHandshake()
                try lease.beginCapture()
                preconditionFailure("ignored failure at \(failure)")
            } catch {
                precondition(power.failOnce == nil && power.live.isEmpty, "leak at \(failure)")
            }
            lease.close()
        }
    }

    static func cleanupFailure() throws {
        let power = FakePower()
        let lease = DesktopPowerLease(power: power)
        try lease.beginHandshake()
        try lease.beginCapture()
        power.failOnce = .release(4)
        lease.releaseCapture()
        precondition(lease.cleanupFailed && power.live.isEmpty)
        lease.close()
    }

    static func repeatedFailure() throws {
        let power = FakePower()
        let lease = DesktopPowerLease(power: power)
        try lease.beginHandshake()
        try lease.beginCapture()
        power.unavailable = .release(4)
        lease.close()
        precondition(lease.cleanupFailed && power.live == [4])
        do {
            try lease.beginHandshake()
            preconditionFailure("lost ownership of an unreleased assertion")
        } catch PowerLeaseError.releaseFailed {}
        power.unavailable = nil
        lease.close()
        precondition(power.live.isEmpty)
        try lease.beginHandshake()
        precondition(!lease.cleanupFailed)
        lease.close()
    }

    static func abandonedLease() throws {
        let power = FakePower()
        do {
            let lease = DesktopPowerLease(power: power)
            try lease.beginHandshake()
            power.failOnce = .release(3)
            try lease.beginCapture()
        }
        precondition(power.live.isEmpty)
    }
}
