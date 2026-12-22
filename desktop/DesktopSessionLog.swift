import Foundation

/// One session across transports. The menu's detail deadline applies to current
/// and future sessions in this process. Counters never carry text or coordinates.
final class DesktopSessionLog {
    typealias Log = DesktopLogEvent
    let sessionId: String
    private let shortcutId: String?
    private let store: DesktopLogStore
    private let lock = NSLock()
    private var cancelTimer: (() -> Void)?
    private var closed = false
    private var recent=[String]()
    func summary() -> [String] { lock.withLock { recent } }
    private var lastFlush: Int64
    private var inputs = [Log.Event: Int64]()
    private var traffic = [Log.Component: Traffic]()

    private struct Traffic {
        var incoming: Int64 = 0, outgoing: Int64 = 0, frames: Int64 = 0
    }

    private static func newID() -> String {
        (0..<16).map { _ in String(format: "%02x", UInt8.random(in: .min ... .max)) }.joined()
    }

    // Startup metadata must not become the latest remote session for exports.
    static func startup(store: DesktopLogStore, screen: Bool, accessibility: Bool, control: Bool) {
        let id = newID()
        let failure: Log.Code? = !screen ? .screenPermissionRevoked :
            (control && !accessibility ? .accessibilityPermissionRevoked : nil)
        store.append(Log(timeMs: store.wall(), monoMs: store.mono(), level: .info, component: .launcher,
                         event: .start, sessionId: id))
        store.append(Log(timeMs: store.wall(), monoMs: store.mono(), level: .info, component: .selfCheck,
                         event: .status, sessionId: id, outcome: failure == nil ? .success : .failure, code: failure))
    }

    init(store: DesktopLogStore = .shared, shortcutId: String? = nil, sessionId: String? = nil) {
        self.store = store
        self.shortcutId = shortcutId
        if let sessionId, DesktopLogPolicy.isSessionId(sessionId) {
            self.sessionId = sessionId
        } else {
            self.sessionId = Self.newID()
        }
        lastFlush = store.mono()
        emit(.info, .session, .start)
        cancelTimer = store.schedule(5) { [weak self] in
            guard let self else { return }
            self.lock.withLock { self.flushDue() }
        }
    }

    deinit { close() }

    func record(_ level: Log.Level, _ component: Log.Component, _ event: Log.Event,
                stage: Log.Stage? = nil, outcome: Log.Outcome? = nil, code: Log.Code? = nil,
                durationMs: Int64? = nil, bytesIn: Int64? = nil, bytesOut: Int64? = nil, frames: Int64? = nil,
                width: Int64? = nil, height: Int64? = nil, count: Int64? = nil) {
        lock.withLock {
            guard !closed, component != .input, event != .stats, level != .debug || store.detailEnabled else { return }
            emit(level, component, event, stage: stage, outcome: outcome, code: code, durationMs: durationMs,
                 bytesIn: bytesIn, bytesOut: bytesOut, frames: frames, width: width, height: height, count: count)
        }
    }

    func input(_ event: Log.Event) {
        lock.withLock {
            guard !closed, event == .tapCount || event == .keyCount || event == .scrollCount else { return }
            inputs[event, default: 0] += 1
        }
    }

    func media(_ component: Log.Component, bytesIn: Int64, bytesOut: Int64, frames: Int64) {
        lock.withLock {
            guard !closed, component == .webrtc || component == .vnc || component == .capture,
                  bytesIn >= 0, bytesOut >= 0, frames >= 0 else { return }
            var sample = traffic[component] ?? Traffic()
            guard bytesIn <= .max - sample.incoming, bytesOut <= .max - sample.outgoing,
                  frames <= .max - sample.frames else { store.drop(); return }
            sample.incoming += bytesIn
            sample.outgoing += bytesOut
            sample.frames += frames
            traffic[component] = sample
        }
    }

    func close() {
        lock.withLock {
            guard !closed else { return }
            cancelTimer?()
            cancelTimer = nil
            flushDue()
            closed = true
            emit(.info, .session, .end)
            store.cleanup()
        }
    }

    private func flushDue() {
        let now = store.mono()
        guard !closed, now - lastFlush >= 5_000 else { return }
        lastFlush = now
        for (event, count) in inputs { emit(.info, .input, event, count: count) }
        for (component, sample) in traffic {
            emit(.info, component, .stats, bytesIn: sample.incoming, bytesOut: sample.outgoing, frames: sample.frames)
        }
        inputs.removeAll(keepingCapacity: true)
        traffic.removeAll(keepingCapacity: true)
    }

    private func emit(_ level: Log.Level, _ component: Log.Component, _ event: Log.Event,
                      stage: Log.Stage? = nil, outcome: Log.Outcome? = nil, code: Log.Code? = nil,
                      durationMs: Int64? = nil, bytesIn: Int64? = nil, bytesOut: Int64? = nil, frames: Int64? = nil,
                      width: Int64? = nil, height: Int64? = nil, count: Int64? = nil) {
        let frozen = Log(timeMs: store.wall(), monoMs: store.mono(), level: level, component: component, event: event,
                         sessionId: sessionId, stage: stage, outcome: outcome, code: code, durationMs: durationMs,
                         bytesIn: bytesIn, bytesOut: bytesOut, frames: frames, width: width, height: height, count: count)
        if component != .input && event != .stats && level != .debug {
            if recent.count>=80 {recent.removeFirst()}
            recent.append([String(store.wall()),component.rawValue,event.rawValue,outcome?.rawValue ?? "-",code?.rawValue ?? "-"].joined(separator:" "))
        }
        store.append(frozen, shortcutId: shortcutId)
    }
}
