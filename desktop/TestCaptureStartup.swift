// From the repository root:
// swiftc -parse-as-library desktop/{Screen,TrustedPhone,ConnectionPassword,DesktopStatusProtocol,DesktopEnvironment,DesktopPowerLease,Sessions,TestCaptureStartup}.swift -o desktop/.build/test-capture && desktop/.build/test-capture
import Foundation
import CoreGraphics
import ScreenCaptureKit

private final class Hardware: DesktopEnvironmentReading, PowerManaging {
    var state = DesktopEnvironmentSnapshot(
        sessionLocked: false, displayCount: 1, lidClosed: false, externalDisplayAvailable: false,
        onBattery: true, batteryLevel: 34, batteryCritical: false, thermalCritical: false,
        screenAuthorized: true, accessibilityAuthorized: true
    )
    var reads = 0, wakes = 0
    var fail: PowerAssertionKind?
    var live = Set<PowerAssertionToken>()
    private var token: UInt32 = 0

    func snapshot() -> DesktopEnvironmentSnapshot {
        reads += 1
        return state
    }
    func declareRemoteUserActivity() throws -> PowerAssertionToken {
        wakes += 1
        return next()
    }
    func create(_ kind: PowerAssertionKind, timeout: TimeInterval) throws -> PowerAssertionToken {
        if kind == fail { throw PowerLeaseError.wakeFailed }
        return next()
    }
    private func next() -> PowerAssertionToken {
        token += 1
        live.insert(token)
        return token
    }
    func release(_ token: PowerAssertionToken) throws {
        precondition(live.remove(token) != nil, "duplicate release")
    }
}

@MainActor private final class Peer {
    let session: DesktopSession
    let remote: FileHandle
    init(control: Bool = false) {
        var fds: [Int32] = [0, 0]
        precondition(socketpair(AF_UNIX, SOCK_STREAM, 0, &fds) == 0)
        session = DesktopSession(FileHandle(fileDescriptor: fds[0], closeOnDealloc: true), control: control)
        session.phone = TrustedPhone(fingerprint: Data(repeating: 7, count: 32), control: control)
        remote = FileHandle(fileDescriptor: fds[1], closeOnDealloc: true)
    }
    func expect(_ text: String, bytes: Data = Data()) {
        let expected = Data(text.utf8) + bytes
        var actual = Data()
        while actual.count < expected.count, let chunk = remote.receiveChunk(limit: expected.count - actual.count) {
            actual.append(chunk)
        }
        precondition(actual == expected, "expected \(text), received \(String(decoding: actual.prefix(100), as: UTF8.self))")
    }
    func started() {
        expect("VG-STATUS 1 POWER_WAKING\nVG-STATUS 1 CAPTURE_STARTING\nVG-FRAMES 1\n")
    }
}

// Both sleepers become runnable at one virtual instant. Select which resumes
// first without moving the clock or substituting a later watchdog deadline.
@MainActor private final class DeadlineRace {
    enum Wake { case watchdog, poll }
    let first: Wake
    private var sleepers: [Wake: CheckedContinuation<Void, Never>] = [:]
    var order: [Wake] = []

    init(_ first: Wake) { self.first = first }

    func wake(_ side: Wake) async {
        await withCheckedContinuation { continuation in
            sleepers[side] = continuation
            if sleepers.count == 2 { sleepers.removeValue(forKey: first)!.resume() }
        }
        order.append(side)
        if side == first {
            sleepers.values.first!.resume()
            sleepers.removeAll()
        }
    }
}

@MainActor private final class Fixture {
    let hardware = Hardware()
    let origin = ContinuousClock.now
    var now: Duration = .zero
    var displayAt: Duration?
    var shareableAt: Duration = .zero
    var blockSleep = false
    var oversleep: Duration = .zero
    var race: DeadlineRace?
    var deadlineLookups = 0
    enum Stall { case lookup, start }
    var stall: Stall?
    var unblock: CheckedContinuation<Void, Never>?
    var lookupReturned = false
    var lookupDelay: Duration = .zero
    var switchedBounds: CGRect?
    var slept = false
    var startFails = false
    var deniedDuringStart = false
    var interruptNextStart = false
    var starts = 0, stops = 0
    var display: CGDirectDisplayID = 1
    var bounds = CGRect(x: 0, y: 0, width: 4, height: 2)
    var ids: [CGDirectDisplayID] = [1, 72]
    var screens = [Screen]()
    lazy var hub = CaptureHub(
        environment: hardware, lease: DesktopPowerLease(power: hardware),
        now: { [unowned self] in self.origin.advanced(by: self.now) },
        sleep: { [unowned self] delay in
            precondition(delay > .zero && delay <= .seconds(1))
            self.slept = true
            if self.blockSleep { try await Task.sleep(for: .seconds(60)) }
            self.now += delay + self.oversleep
            if let bounds = self.switchedBounds { self.bounds = bounds }
            if let at = self.displayAt, self.now >= at { self.hardware.state.displayCount = 1 }
            if self.now >= .seconds(8) { await self.race?.wake(.poll) }
        },
        waitUntil: { [unowned self] deadline in
            if let race = self.race {
                precondition(deadline == self.origin.advanced(by: .seconds(8)))
                await race.wake(.watchdog)
                return
            }
            guard self.stall != nil else { return try await Task.sleep(for: .seconds(60)) }
            precondition(deadline == self.origin.advanced(by: .seconds(8)))
            while self.unblock == nil { try Task.checkCancellation(); await Task.yield() }
            self.now = .seconds(8)
        },
        geometry: { [unowned self] in (self.display, self.bounds) },
        displays: { [unowned self] in self.ids },
        discover: { [unowned self] in
            if self.now >= .seconds(8) { self.deadlineLookups += 1 }
            if self.stall == .lookup { await withCheckedContinuation { self.unblock = $0 } }
            self.now += self.lookupDelay
            self.lookupReturned = true
            guard self.now >= self.shareableAt else { return nil }
            return { [unowned self] in
                self.starts += 1
                if self.stall == .start { await withCheckedContinuation { self.unblock = $0 } }
                if self.startFails { throw CocoaError(.fileReadUnknown) }
                let screen = Screen(Int(self.bounds.width), Int(self.bounds.height))
                if self.interruptNextStart {
                    self.interruptNextStart = false
                    screen.recordStop(SCStreamError(.noCaptureSource))
                }
                if self.deniedDuringStart { screen.recordStop(SCStreamError(.userDeclined)) }
                self.screens.append(screen)
                return CaptureHub.Source(display: self.display, bounds: self.bounds, screen: screen,
                                         stop: { [unowned self] in self.stops += 1 })
            }
        }
    )

    func rejected(_ failure: DesktopFailure, peer: Peer? = nil) async {
        let peer = peer ?? Peer()
        do {
            _ = try await hub.attach(peer.session)
            preconditionFailure("unexpected capture")
        } catch {
            precondition(error.failure == failure, "expected \(failure), got \(error)")
        }
        precondition(hardware.live.isEmpty)
    }
}

@main @MainActor struct TestCaptureStartup {
    static func main() async throws {
        signal(SIGPIPE, SIG_IGN)
        alarm(15)
        let f = Fixture(), a = Peer(control: true), b = Peer()
        precondition(CaptureHub.captureSize(1920,1080) == (1920,1080))
        precondition(CaptureHub.captureSize(3840,2160) == (1920,1080))
        precondition(CaptureHub.captureSize(2160,3840) == (1080,1920))
        precondition(CaptureHub.captureSize(1440,1440) == (1440,1440))
        for (w,h) in [(2560,1600),(3456,2234),(1365,767),(5120,1440)] {
            let (x,y)=CaptureHub.captureSize(w,h)
            precondition(x<=w && y<=h && x*y<=1920*1080 && x.isMultiple(of:2) && y.isMultiple(of:2))
        }
        _ = try await f.hub.attach(a.session)
        _ = try await f.hub.attach(b.session)
        precondition(f.hub.options(a.session, alone: false) == "none")
        precondition(f.hub.options(b.session, alone: true) == "none")
        precondition(f.hub.curtainSource(for: a.session) == nil)
        f.hub.detach(b.session.id)
        f.ids = [1]
        precondition(f.hub.options(a.session, alone: true) == "single")
        f.ids = [1,72]
        precondition(f.hub.curtainSource(for: a.session) != nil)
        var resets = 0
        f.hub.curtainReset = { resets += 1 }
        a.started()
        a.session.sound.request("1", eligible: true)
        a.session.sound.check(false)
        a.session.sound.check(false)
        a.session.sound.request("2", eligible: true)
        let token = String(f.hub.options(a.session, alone: true).split(separator: ":")[1])
        precondition(!f.hub.select(a.session, "old:2", alone: true))
        precondition(!f.hub.select(a.session, token+":2", alone: false))
        precondition(f.hub.select(a.session, token+":2", alone: true))
        precondition(resets == 1 && f.hub.curtainSource(for: a.session) == nil)
        precondition(a.session.sound.token == nil)
        f.display = 72
        f.bounds.origin.x = -4
        while f.stops == 0 { await Task.yield() }
        a.expect("VG-AUDIO 1 0\nVG-AUDIO 2 0\nVG-DISPLAY start:\(token)\n")
        f.hub.presented(a.session, "old")
        precondition(f.hub.inputBounds(for:a.session) == nil)
        f.hub.presented(a.session, token)
        precondition(f.hub.inputBounds(for:a.session)?.minX == -4)
        do { _ = try await f.hub.attach(b.session); preconditionFailure() } catch {}
        f.ids = [1]
        f.hub.reconfigureIfNeeded()
        precondition(a.session.stopping)
        precondition(resets == 2)
        let locked = Fixture(), controller = Peer(control: true)
        _ = try await locked.hub.attach(controller.session)
        locked.hub.curtainReset = { resets += 1 }
        locked.hardware.state.sessionLocked = true
        precondition(locked.hub.curtainSource(for: controller.session) == nil)
        locked.hub.reconfigureIfNeeded()
        precondition(resets == 3 && controller.session.stopping)
        try await immediateAndShared()
        try await earlyInterruption()
        try await polling()
        try await finalPollRace()
        await suspendedDiscovery()
        await failures()
        try await cancellation()
        try await monitoring()
        try await geometryChanges()
        try await resizeWhileBusy()
        try await explicitStop()
        print("Authenticated capture, wake deadline, shared leases, cancellation, live failures and rebuild passed")
    }

    static func immediateAndShared() async throws {
        let f = Fixture(), a = Peer(control: true), b = Peer(), c = Peer()
        f.hardware.state.lidClosed = true
        f.hardware.state.externalDisplayAvailable = true
        f.hub.reconfigureIfNeeded()
        precondition(f.hardware.reads == 0 && f.hardware.wakes == 0)
        let first = Task { try await f.hub.attach(a.session) }
        let second = Task { try await f.hub.attach(b.session) }
        let one = try await first.value, two = try await second.value
        let three = try await f.hub.attach(c.session)
        a.started()
        b.started()
        c.started()
        precondition(one.screen === two.screen && two.screen === three.screen && f.starts == 1)
        precondition(!f.slept && f.hardware.wakes == 1 && f.hardware.live == [3, 4])
        f.hub.detach(b.session.id)
        f.hub.detach(b.session.id)
        f.hub.detach(a.session.id)
        precondition(f.hardware.live == [3, 4] && f.stops == 0)
        f.hub.detach(c.session.id)
        precondition(f.hardware.live.isEmpty && f.stops == 1)
    }

    static func earlyInterruption() async throws {
        let f = Fixture(), a = Peer()
        _ = try await f.hub.attach(a.session)
        a.started()
        f.screens[0].recordStop(SCStreamError(.noCaptureSource))
        // A timer tick may precede the WindowServer display change.
        f.interruptNextStart = true
        f.shareableAt = .milliseconds(250)
        f.switchedBounds = CGRect(x: 0, y: 0, width: 6, height: 4)
        f.hub.reconfigureIfNeeded()
        precondition(!a.session.stopping && f.bounds.width == 4)
        while f.stops < 2 { await Task.yield() }
        precondition(f.slept && f.starts == 3 && f.hardware.wakes == 1 && f.hardware.live == [3, 4])
        let pixels = Data(repeating: 6, count: 96)
        f.screens[2].publish(pixels)
        a.expect("[6,4]\n", bytes: pixels)
        f.hub.detach(a.session.id)
    }

    static func polling() async throws {
        for waitForShareableContent in [false, true] {
            let f = Fixture(), a = Peer()
            if waitForShareableContent {
                f.shareableAt = .seconds(8)
            } else {
                f.hardware.state.displayCount = 0
                f.displayAt = .seconds(8)
            }
            _ = try await f.hub.attach(a.session)
            a.started()
            precondition(f.now == .seconds(8) && f.starts == 1 && f.hardware.wakes == 1)
            f.hub.detach(a.session.id)
            precondition(f.hardware.live.isEmpty)
        }
        let f = Fixture()
        f.hardware.state.displayCount = 0
        await f.rejected(.displayUnavailable)
        precondition(f.now == .seconds(8) && f.starts == 0 && f.hardware.wakes == 1)

        let late = Fixture()
        late.hardware.state.displayCount = 0
        late.displayAt = .seconds(8)
        late.oversleep = .seconds(8)
        await late.rejected(.displayUnavailable)
        precondition(late.starts == 0 && late.now > .seconds(8))
    }

    static func finalPollRace() async throws {
        enum Outcome { case ready, overslept, suspended }
        for first in [DeadlineRace.Wake.watchdog, .poll] {
            for outcome in [Outcome.ready, .overslept, .suspended] {
                let f = Fixture(), peer = Peer(), race = DeadlineRace(first)
                f.race = race
                f.hardware.state.displayCount = 0
                f.displayAt = .seconds(8)
                switch outcome {
                case .ready:
                    _ = try await f.hub.attach(peer.session)
                    peer.started()
                    precondition(f.now == .seconds(8) && f.deadlineLookups == 1 && f.starts == 1)
                    f.hub.detach(peer.session.id)
                case .overslept:
                    f.oversleep = .seconds(8)
                    await f.rejected(.displayUnavailable, peer: peer)
                    precondition(f.now > .seconds(8) && f.deadlineLookups == 0 && f.starts == 0)
                case .suspended:
                    f.stall = .lookup
                    await f.rejected(.displayUnavailable, peer: peer)
                    precondition(f.now == .seconds(8) && f.deadlineLookups == 1)
                    f.unblock!.resume()
                    while !f.lookupReturned { await Task.yield() }
                    precondition(f.starts == 0)
                }
                while race.order.count < 2 { await Task.yield() }
                precondition(race.order.first == first && f.hardware.live.isEmpty)
            }
        }
    }

    static func suspendedDiscovery() async {
        let late = Fixture()
        late.lookupDelay = .seconds(9)
        await late.rejected(.displayUnavailable)
        precondition(late.starts == 0)
        for stage in [Fixture.Stall.lookup, .start] {
            let f = Fixture()
            f.stall = stage
            await f.rejected(.displayUnavailable)
            precondition(f.now == .seconds(8) && f.unblock != nil)
            f.unblock?.resume()
            while !f.lookupReturned || (stage == .start && f.stops == 0) { await Task.yield() }
            precondition(f.starts == (stage == .lookup ? 0 : 1) && f.stops == f.starts)
            precondition(f.hardware.live.isEmpty)
        }
    }

    static func failures() async {
        let unauthenticated = Peer(), f = Fixture()
        unauthenticated.session.phone = nil
        await f.rejected(.deviceProofRejected, peer: unauthenticated)
        precondition(f.hardware.wakes == 0 && f.starts == 0)
        let cases: [(DesktopFailure, (inout DesktopEnvironmentSnapshot) -> Void)] = [
            (.userSessionLocked, { $0.sessionLocked = true }),
            (.batteryCritical, { $0.batteryCritical = true }),
            (.batteryCritical, { $0.thermalCritical = true }),
            (.screenPermissionRevoked, { $0.screenAuthorized = false }),
            (.accessibilityPermissionRevoked, { $0.accessibilityAuthorized = false }),
            (.lidClosedNoDisplay, { $0.lidClosed = true })
        ]
        for (failure, change) in cases {
            let fixture = Fixture()
            change(&fixture.hardware.state)
            await fixture.rejected(failure, peer: Peer(control: true))
            precondition(fixture.starts == 0 && !fixture.slept)
        }
        let failed = Fixture()
        failed.startFails = true
        await failed.rejected(.captureStartFailed)
        precondition(failed.starts == 1)
        let denied = Fixture()
        denied.deniedDuringStart = true
        await denied.rejected(.screenPermissionRevoked)
        precondition(denied.stops == 1)
        for step in [PowerAssertionKind.handshakeSystem, .sessionDisplay] {
            let fixture = Fixture()
            fixture.hardware.fail = step
            await fixture.rejected(.powerWakeFailed)
            precondition(fixture.stops == fixture.starts)
        }
    }

    static func cancellation() async throws {
        for disconnect in [false, true] {
            let f = Fixture(), a = Peer()
            f.hardware.state.displayCount = 0
            f.blockSleep = true
            let task = Task { try await f.hub.attach(a.session) }
            while !f.slept { await Task.yield() }
            precondition(f.hardware.live == [1, 2])
            if disconnect {
                try a.remote.close()
                f.hub.reconfigureIfNeeded()
            } else { task.cancel() }
            do {
                _ = try await task.value
                preconditionFailure("cancelled startup succeeded")
            } catch { precondition(error is CaptureStartError) }
            precondition(f.hardware.live.isEmpty && f.starts == 0)
            f.hardware.state.displayCount = 1
            let b = Peer()
            _ = try await f.hub.attach(b.session)
            b.started()
            precondition(f.hardware.wakes == 2 && f.hardware.live.count == 2)
            f.hub.detach(b.session.id)
        }
    }

    static func monitoring() async throws {
        for thermal in [false, true] {
            let f = Fixture(), a = Peer(control: true), b = Peer()
            _ = try await f.hub.attach(a.session)
            _ = try await f.hub.attach(b.session)
            a.started()
            b.started()
            f.hardware.state.accessibilityAuthorized = false
            f.hub.reconfigureIfNeeded()
            a.expect("VG-ERROR 1 ACCESSIBILITY_PERMISSION_REVOKED\n")
            precondition(a.session.stopping && !b.session.stopping && f.hardware.live.count == 2)
            // Queue the terminal record behind an in-flight frame, never inside it.
            let pixels = Data(repeating: 10, count: 32)
            f.screens[0].publish(pixels)
            f.hardware.state.thermalCritical = thermal
            f.hardware.state.batteryCritical = !thermal
            f.hub.reconfigureIfNeeded()
            b.expect("[4,2]\n", bytes: pixels)
            b.expect("VG-ERROR 1 BATTERY_CRITICAL\n")
            precondition(b.session.stopping && f.hardware.live.isEmpty && f.stops == 1)
            let reads = f.hardware.reads
            f.hub.reconfigureIfNeeded()
            precondition(f.hardware.reads == reads && f.hardware.wakes == 1)
        }
    }

    static func explicitStop() async throws {
        let f = Fixture(), peer = Peer()
        _ = try await f.hub.attach(peer.session)
        peer.started()
        f.screens[0].recordStop(SCStreamError(.userStopped))
        f.display = 2
        f.hub.reconfigureIfNeeded()
        precondition(peer.session.stopping && f.starts == 1 && f.hardware.live.isEmpty)
        peer.expect("VG-ERROR 1 CAPTURE_START_FAILED\n")
    }

    static func resizeWhileBusy() async throws {
        let f = Fixture(), a = Peer()
        f.bounds = CGRect(x: 0, y: 0, width: 1024, height: 768)
        _ = try await f.hub.attach(a.session)
        a.started()
        let old = Data(repeating: 2, count: 1024 * 768 * 4)
        f.screens[0].publish(old) // Larger than the socket buffer. No reads until after the switch.
        f.bounds = CGRect(x: 0, y: 0, width: 4, height: 2)
        f.hub.reconfigureIfNeeded()
        while f.stops == 0 { await Task.yield() }
        let latest = Data(repeating: 3, count: 32)
        f.screens[1].publish(latest)
        a.expect("[1024,768]\n", bytes: old)
        var event = pollfd(fd: a.remote.fileDescriptor, events: Int16(POLLIN), revents: 0)
        precondition(poll(&event, 1, 1000) == 1, "static desktop lost its only resized frame")
        a.expect("[4,2]\n", bytes: latest)
        f.hub.detach(a.session.id)
    }

    static func geometryChanges() async throws {
        let f = Fixture(), a = Peer(control: true), b = Peer()
        _ = try await f.hub.attach(a.session)
        _ = try await f.hub.attach(b.session)
        a.started()
        b.started()
        f.bounds = CGRect(x: 0, y: 0, width: 2, height: 6)
        f.screens[0].recordStop(SCStreamError(.noCaptureSource))
        precondition(f.hub.inputBounds(for: a.session) == nil)
        f.hub.reconfigureIfNeeded()
        f.hub.reconfigureIfNeeded()
        while f.stops == 0 { await Task.yield() }
        precondition(f.starts == 2 && f.hardware.wakes == 1 && f.hardware.live == [3, 4])
        precondition(f.hub.inputBounds(for: a.session) == f.bounds)
        f.screens[0].publish(Data(repeating: 0, count: 32))
        let frame = Data(repeating: 1, count: 48)
        f.screens[1].publish(frame)
        a.expect("[2,6]\n", bytes: frame)
        b.expect("[2,6]\n", bytes: frame)
        f.display = 2
        f.startFails = true
        f.hub.reconfigureIfNeeded()
        while !a.session.stopping { await Task.yield() }
        a.expect("VG-ERROR 1 CAPTURE_START_FAILED\n")
        b.expect("VG-ERROR 1 CAPTURE_START_FAILED\n")
        precondition(b.session.stopping && f.hardware.live.isEmpty && f.starts == 3 && f.stops == 2)
    }
}
