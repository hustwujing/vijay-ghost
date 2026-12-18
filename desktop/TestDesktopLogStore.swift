// From desktop/: swiftc -parse-as-library DesktopLog*.swift DesktopSessionLog.swift DesktopDiagnosticsMenu.swift TestDesktopLogStore.swift -o .build/test-logs
import AppKit

private let day: Int64 = 86_400_000
private let now: Int64 = 1_704_067_200_007
private let id = "0123456789abcdef0123456789abcdef"
private let limit = 2 * 1024 * 1024
private let files = FileManager.default

private func event(_ seq: Int64) -> DesktopLogEvent {
    DesktopLogEvent(timeMs: now, monoMs: seq, level: .info, component: .session, event: .ready, sessionId: id)
}

private func encoded(_ seq: Int64) -> String { DesktopLogPolicy.encode(event(seq))! }

private func mode(_ url: URL) -> Int {
    try! files.attributesOfItem(atPath: url.path)[.posixPermissions] as! Int
}

private final class Reply<T> {
    private let ready = DispatchSemaphore(value: 0)
    private var value: Result<T, DesktopLogFailure>?
    func send(_ result: Result<T, DesktopLogFailure>) {
        precondition(!Thread.isMainThread)
        value = result
        ready.signal()
    }
    func expectPending(for seconds: Double) {
        precondition(ready.wait(timeout: .now() + seconds) == .timedOut, "premature completion")
    }
    func wait() -> Result<T, DesktopLogFailure> {
        precondition(ready.wait(timeout: .now() + 5) == .success)
        return value!
    }
}

private final class Fixture {
    let folder = files.temporaryDirectory.appendingPathComponent(UUID().uuidString)
    var root: URL { folder.appendingPathComponent("Logs") }
    private let clock = NSLock()
    private var wall = now, mono: Int64 = 10
    var time: Int64 {
        get { clock.withLock { wall } }
        set { clock.withLock { wall = newValue } }
    }
    var elapsed: Int64 {
        get { clock.withLock { mono } }
        set { clock.withLock { mono = newValue } }
    }
    var timers = [Int: () -> Void]()
    init() { try! files.createDirectory(at: folder, withIntermediateDirectories: true) }
    deinit { try? files.removeItem(at: folder) }

    func store(timeout: Double = 3, write: @escaping DesktopLogStore.Write = { _, file, bytes in
        try file.write(contentsOf: bytes)
    }) -> DesktopLogStore {
        DesktopLogStore(root: root, wall: { self.time }, mono: { self.elapsed },
                        schedule: { period, task in
                            precondition(self.timers[period] == nil)
                            self.timers[period] = task
                            return { self.timers[period] = nil }
                        }, timeout: timeout, write: write)
    }

    var entries: [URL] { try! files.contentsOfDirectory(at: root, includingPropertiesForKeys: nil) }
    var segments: [URL] { entries.filter { $0.pathExtension == "jsonl" }.sorted { $0.path < $1.path } }
    var text: String { segments.map { try! String(contentsOf: $0, encoding: .utf8) }.joined() }
    func size(_ url: URL) -> Int { try! files.attributesOfItem(atPath: url.path)[.size] as! Int }
    func resize(_ url: URL, to: Int) throws {
        let file = try FileHandle(forWritingTo: url)
        try file.truncate(atOffset: UInt64(to))
        try file.close()
    }
}

private func drain(_ store: DesktopLogStore) throws {
    let reply = Reply<[DesktopLogStore.Snapshot]>()
    store.snapshot(reply.send)
    _ = try reply.wait().get()
}

@main struct TestDesktopLogStore {
    @MainActor static func main() throws {
        try startup()
        if CommandLine.arguments.count == 3, CommandLine.arguments[1] == "--phone" {
            try correlatedArchives(URL(fileURLWithPath: CommandLine.arguments[2]))
        }
        try privateSessions()
        try rotationAndConcurrentCleanup()
        try rollbackAndMaintenance()
        try diskFailuresAndBoundedQueue()
        try aggregation()
        try rejectsPartialWritesAndUntrustedTags()
        try directoryIsolation()
        try unreadableEntry()
        try incompleteClear()
        try archive()
        try snapshotAndWriteFailures()
        try truncatedAndTimedOutArchive()
        try silentShortWrite()
        try publicationWinsDeadline()
        try largeArchive()
        try menu()
        print("Desktop log retention, queue, aggregation, sanitized ZIP and AppKit controls passed")
    }

    static func startup() throws {
        let f = Fixture(), store = f.store()
        DesktopSessionLog.startup(store: store, screen: false, accessibility: true, control: true)
        try drain(store)
        precondition(f.text.contains("LAUNCHER") && f.text.contains("SELF_CHECK"))
        precondition(f.text.contains("SCREEN_PERMISSION_REVOKED") && !f.text.contains("SESSION"))
    }

    static func correlatedArchives(_ phone: URL) throws {
        let f = Fixture(), store = f.store(), mac = f.folder.appendingPathComponent("mac.zip")
        let launch = try String(contentsOf: phone.deletingLastPathComponent().appendingPathComponent("launch.id"),
                                encoding: .utf8)
        precondition(DesktopLogPolicy.isSessionId(launch))
        let session = DesktopSessionLog(store: store, sessionId: launch)
        session.record(.info, .webrtc, .ready)
        session.close()
        DesktopSessionLog.startup(store: store, screen: true, accessibility: true, control: true)
        let reply = Reply<Void>()
        DesktopLogExporter(store: store).export(to: mac, scope: .latestSession, completion: reply.send)
        try reply.wait().get()
        for archive in [phone, mac] {
            let records = try unzip(archive, "-p", "events.jsonl")
            precondition(records.contains("WEBRTC") && !records.contains("SELF_CHECK"))
            for line in records.split(separator: "\n") {
                let event = try JSONSerialization.jsonObject(with: Data(line.utf8)) as! [String: Any]
                precondition(event["sessionId"] as? String == launch)
            }
        }
        print("Generated WebRTC launch ID matched every event in both ZIPs")
    }

    static func privateSessions() throws {
        precondition(DesktopLogStore.shared.root.path == NSHomeDirectory() + "/Library/Application Support/Vijay Ghost Desktop/Logs")
        let f = Fixture(), store = f.store()
        let session = DesktopSessionLog(store: store, shortcutId: "secret-shortcut", sessionId: id)
        precondition(session.sessionId == id)
        session.record(.debug, .ssh, .route, durationMs: 1)
        store.enableDetail()
        f.elapsed += 1_799_999
        session.record(.debug, .ssh, .route, durationMs: 2)
        session.record(.debug, .ssh, .route, count: 1)
        f.time -= day
        f.elapsed += 1
        session.record(.debug, .ssh, .route, durationMs: 3)
        session.close()
        session.close()
        session.record(.info, .session, .ready)
        try drain(store)
        precondition(!store.detailEnabled && store.dropped == 1 && f.text.split(separator: "\n").count == 3)
        precondition(f.text.contains("\"durationMs\":2") && f.text.contains("\"event\":\"END\""))
        precondition(!f.text.contains("secret-shortcut"))
        precondition(mode(f.root) == 0o700 && f.entries.allSatisfy { mode($0) == 0o600 })
        let salt = try Data(contentsOf: f.root.appendingPathComponent(".salt"))
        let tag = DesktopLogPolicy.targetTag(installSalt: salt, shortcutId: "secret-shortcut")!
        precondition(salt.count == 32 && f.text.components(separatedBy: tag).count == 4)
        for url in f.entries { try files.setAttributes([.posixPermissions: 0o644], ofItemAtPath: url.path) }
        try files.setAttributes([.posixPermissions: 0o755], ofItemAtPath: f.root.path)
        try drain(store)
        precondition(mode(f.root) == 0o700 && f.entries.allSatisfy { mode($0) == 0o600 })
        let restart = f.store()
        let other = DesktopSessionLog(store: restart, shortcutId: "secret-shortcut", sessionId: "invalid")
        other.close()
        try drain(restart)
        precondition(DesktopLogPolicy.isSessionId(other.sessionId) && other.sessionId != id)
        precondition(mode(f.root) == 0o700 && f.entries.allSatisfy { mode($0) == 0o600 })
        precondition(f.text.components(separatedBy: tag).count == 6)
        let rejected = Reply<Void>(), cleared = Reply<Void>()
        restart.clearAll(confirmed: false, completion: rejected.send)
        guard case .failure = rejected.wait() else { fatalError("unconfirmed clear") }
        precondition(f.segments.count == 1)
        restart.clearAll(confirmed: true, completion: cleared.send)
        restart.append(event(99))
        try cleared.wait().get()
        try drain(restart)
        precondition(f.text == encoded(99))
    }

    static func rotationAndConcurrentCleanup() throws {
        let f = Fixture()
        let store = f.store { kind, file, bytes in
            try file.write(contentsOf: bytes)
            if kind == .segment {
                precondition(f.segments.count <= 5)
                precondition(f.segments.map(f.size).reduce(0, +) <= 10 * 1024 * 1024)
            }
        }
        store.append(event(1))
        try drain(store)
        let first = f.segments.first!
        try f.resize(first, to: limit - encoded(2).utf8.count)
        store.append(event(2))
        try drain(store)
        precondition(f.segments.count == 1 && f.size(first) == limit)
        DispatchQueue.concurrentPerform(iterations: 50) { n in
            store.append(event(Int64(n)))
            store.cleanup()
        }
        try drain(store)
        precondition(f.segments.count == 2 && f.size(first) == limit)
        let lines = try String(contentsOf: f.segments[1], encoding: .utf8)
        precondition(lines.split(separator: "\n").count == 50)
        for i in 0..<50 { precondition(lines.contains(encoded(Int64(i)))) }
        for i in 0..<4 {
            try f.resize(f.segments.last!, to: limit)
            store.append(event(Int64(i)))
            try drain(store)
        }
        precondition(f.segments.count == 5 && !files.fileExists(atPath: first.path) && store.dropped == 0)
        let outside = f.folder.appendingPathComponent("outside")
        try Data("untouched".utf8).write(to: outside)
        try files.createSymbolicLink(at: f.root.appendingPathComponent("link"), withDestinationURL: outside)
        let old = f.root.appendingPathComponent("malformed")
        try Data().write(to: old)
        try files.setAttributes([.modificationDate: Date(timeIntervalSince1970: 1)], ofItemAtPath: old.path)
        try drain(store)
        precondition(!files.fileExists(atPath: old.path) && !files.fileExists(atPath: f.root.appendingPathComponent("link").path))
        precondition((try! String(contentsOf: outside, encoding: .utf8)) == "untouched")
    }

    static func rollbackAndMaintenance() throws {
        let f = Fixture(), store = f.store()
        store.append(event(1))
        try drain(store)
        f.time += 6 * day
        store.append(event(2))
        try drain(store)
        precondition(f.segments.count == 1)
        f.time -= 100 * day
        f.elapsed += day
        let restart = f.store()
        restart.startMaintenance()
        restart.startMaintenance()
        precondition(f.timers.count == 1 && f.timers[86_400] != nil)
        // Check maintenance itself before a snapshot could also clean up.
        for _ in 0..<200 where !f.segments.isEmpty { Thread.sleep(forTimeInterval: 0.005) }
        precondition(f.segments.isEmpty)
        try drain(restart)
        restart.append(event(3))
        try drain(restart)
        f.elapsed += 8 * day
        f.timers[86_400]!()
        // Check maintenance itself before a snapshot could also clean up.
        for _ in 0..<200 where !f.segments.isEmpty { Thread.sleep(forTimeInterval: 0.005) }
        precondition(f.segments.isEmpty)
        try drain(restart)
        restart.append(event(4))
        try drain(restart)
        f.elapsed += 8 * day
        var attempts = 0
        let failing = f.store { kind, file, bytes in
            if kind == .clock {
                attempts += 1
                if attempts == 1 { throw POSIXError(.ENOSPC) }
                precondition(f.segments.isEmpty, "failed state write prevented cleanup")
            }
            try file.write(contentsOf: bytes)
        }
        failing.cleanup()
        try drain(failing)
        precondition(failing.dropped == 1 && attempts == 2)
    }

    static func diskFailuresAndBoundedQueue() throws {
        let f = Fixture()
        let stalled = DispatchSemaphore(value: 0), release = DispatchSemaphore(value: 0)
        var writes = 0
        let store = f.store(timeout: 0.2) { kind, file, bytes in
            if kind == .segment {
                writes += 1
                switch writes {
                case 2:
                    try file.write(contentsOf: bytes.prefix(8))
                    throw POSIXError(.ENOSPC)
                case 3: throw POSIXError(.EACCES)
                case 5:
                    stalled.signal()
                    precondition(release.wait(timeout: .now() + 4) == .success)
                default: break
                }
            }
            try file.write(contentsOf: bytes)
        }
        for i in 1...4 { store.append(event(Int64(i))) }
        try drain(store)
        precondition(store.dropped == 2 && f.text == encoded(1) + encoded(4))
        store.append(event(5))
        precondition(stalled.wait(timeout: .now() + 2) == .success)
        let cleared = Reply<Void>()
        store.clearAll(confirmed: true, completion: cleared.send)
        let session = DesktopSessionLog(store: store, shortcutId: "machine")
        for _ in 0..<1000 { session.record(.info, .ssh, .status) }
        session.close()
        precondition(store.dropped > 700)
        guard case .failure(.timeout) = cleared.wait() else { fatalError("unbounded clear") }
        release.signal()
        for _ in 0..<100 {
            if (try? drain(store)) != nil { break }
            Thread.sleep(forTimeInterval: 0.01)
        }
        try drain(store)
        precondition(f.text.hasPrefix(encoded(1) + encoded(4) + encoded(5)))
    }

    static func rejectsPartialWritesAndUntrustedTags() throws {
        let f = Fixture()
        var partial = true
        let store = f.store { kind, file, data in
            if kind == .segment && partial {
                partial = false
                try file.write(contentsOf: data.prefix(1))
            } else {
                try file.write(contentsOf: data)
            }
        }
        store.append(event(1))
        store.append(DesktopLogEvent(timeMs: now, monoMs: 2, level: .info, component: .session, event: .ready,
                                     sessionId: id, targetTag: "untrusted"))
        store.append(event(3))
        try drain(store)
        precondition(store.dropped == 2 && f.text == encoded(3))
    }

    static func directoryIsolation() throws {
        let f = Fixture(), store = f.store()
        let outside = f.folder.appendingPathComponent("outside")
        try files.createDirectory(at: outside, withIntermediateDirectories: false)
        try files.createSymbolicLink(at: f.root, withDestinationURL: outside)
        store.append(event(1))
        let read = Reply<[DesktopLogStore.Snapshot]>()
        store.snapshot(read.send)
        guard case .failure = read.wait() else { fatalError("followed log directory symlink") }
        precondition(try! files.contentsOfDirectory(atPath: outside.path).isEmpty)
        try files.removeItem(at: f.root)
        store.append(event(2))
        try drain(store)
        let stray = f.root.appendingPathComponent("unexpected")
        try files.createDirectory(at: stray, withIntermediateDirectories: false)
        let nested = stray.appendingPathComponent("keep")
        try Data("unrelated".utf8).write(to: nested)
        let stale = f.segments[0]
        f.time += 7 * day
        store.cleanup()
        store.append(event(3))
        try drain(store)
        precondition(!files.fileExists(atPath: stale.path) && f.text == encoded(3))
        let clear = Reply<Void>()
        store.clearAll(confirmed: true, completion: clear.send)
        try clear.wait().get()
        precondition(f.segments.isEmpty)
        precondition(try! Data(contentsOf: nested) == Data("unrelated".utf8))
    }

    static func unreadableEntry() throws {
        let f = Fixture(), store = f.store()
        store.append(event(1))
        try drain(store)
        let inaccessible = f.segments[0]
        try files.setAttributes([.posixPermissions: 0o000], ofItemAtPath: inaccessible.path)
        defer { try? files.setAttributes([.posixPermissions: 0o600], ofItemAtPath: inaccessible.path) }
        store.append(event(2))
        try drain(store)
        precondition(f.segments.count == 2 && f.segments[1] != inaccessible)
        precondition(try! String(contentsOf: f.segments[1], encoding: .utf8) == encoded(2))
    }

    static func incompleteClear() throws {
        let f = Fixture(), destination = f.folder.appendingPathComponent("export.zip")
        try files.createDirectory(at: f.root, withIntermediateDirectories: false)
        let denied = f.root.appendingPathComponent("events-1704067200007-000000000.jsonl")
        let readable = f.root.appendingPathComponent("events-1704067200007-000000001.jsonl")
        let expired = f.root.appendingPathComponent("events-1-000000000.jsonl")
        let disappearing = f.root.appendingPathComponent("events-1704067200007-000000002.jsonl")
        try Data(encoded(1).utf8).write(to: denied)
        try Data(encoded(2).utf8).write(to: readable)
        try Data(encoded(3).utf8).write(to: expired)
        var denyLookup = true
        let store = DesktopLogStore(root: f.root, wall: { now }, mono: { 1 }, lookup: { url, info in
            if url.lastPathComponent == denied.lastPathComponent && denyLookup { return EACCES }
            if url.lastPathComponent == disappearing.lastPathComponent { precondition(unlink(url.path) == 0) }
            return lstat(url.path, &info) == 0 ? 0 : errno
        })
        store.cleanup()
        let exported = Reply<Void>()
        DesktopLogExporter(store: store).export(to: destination, scope: .lastDay, completion: exported.send)
        try exported.wait().get()
        precondition(!files.fileExists(atPath: expired.path))
        precondition(try! unzip(destination, "-p", "events.jsonl") == encoded(2))
        let partial = Reply<Void>()
        store.clearAll(confirmed: true, completion: partial.send)
        guard case .failure(.storage) = partial.wait() else { fatalError("reported success with unresolved segment") }
        precondition(f.segments.map { $0.lastPathComponent } == [denied.lastPathComponent] && f.text == encoded(1))
        denyLookup = false
        // A file removed between enumeration and lstat must not fail the retry.
        try Data(encoded(4).utf8).write(to: disappearing)
        let retry = Reply<Void>()
        store.clearAll(confirmed: true, completion: retry.send)
        try retry.wait().get()
        precondition(f.segments.isEmpty)
    }

    static func aggregation() throws {
        let f = Fixture(), store = f.store()
        let session = DesktopSessionLog(store: store)
        for _ in 0..<200 {
            session.input(.tapCount)
            session.media(.capture, bytesIn: 3, bytesOut: 1, frames: 1)
        }
        session.input(.keyCount)
        session.media(.webrtc, bytesIn: 12, bytesOut: 10, frames: 2)
        session.record(.info, .input, .keyCount, count: 2)
        session.record(.info, .capture, .stats, frames: 3)
        f.elapsed += 4999
        f.timers[5]!()
        try drain(store)
        precondition(f.text.split(separator: "\n").count == 1)
        f.elapsed += 1
        f.timers[5]!()
        try drain(store)
        precondition(f.text.contains("\"count\":200") && f.text.contains("\"bytesIn\":600,\"bytesOut\":200,\"frames\":200"))
        precondition(f.text.split(separator: "\n").count == 5)
        session.input(.tapCount)
        f.elapsed += 4999
        f.timers[5]!()
        try drain(store)
        precondition(f.text.split(separator: "\n").count == 5)
        f.elapsed += 1
        session.close()
        try drain(store)
        precondition(f.text.split(separator: "\n").count == 7 && f.timers.isEmpty)
    }
}

private extension TestDesktopLogStore {
    // Independently verify the CRCs, member list and decompressed bytes.
    static func unzip(_ url: URL, _ args: String...) throws -> String {
        let process = Process(), pipe = Pipe()
        process.executableURL = URL(fileURLWithPath: "/usr/bin/unzip")
        process.arguments = [args[0], url.path] + args.dropFirst()
        process.standardOutput = pipe
        try process.run()
        let output = pipe.fileHandleForReading.readDataToEndOfFile()
        process.waitUntilExit()
        precondition(process.terminationStatus == 0)
        return String(decoding: output, as: UTF8.self)
    }

    static func archive() throws {
        let f = Fixture(), store = f.store(), destination = f.folder.appendingPathComponent("logs.zip")
        let valid = #"{"v":1,"time":"2024-01-01T00:00:00.007Z","monoMs":42,"level":"INFO","component":"WEBRTC","event":"STATS","sessionId":"0123456789abcdef0123456789abcdef","targetTag":"dc6c0360f403a59f","stage":"MEDIA_CONNECTING","outcome":"FAILURE","code":"ICE_DIRECT_FAILED","durationMs":123,"bytesIn":0,"bytesOut":345,"frames":2,"width":1920,"height":1080,"count":7}"# + "\n"
        let old = DesktopLogEvent(timeMs: now - day - 1, monoMs: 1, level: .info, component: .session,
                                  event: .start, sessionId: String(repeating: "f", count: 32))
        let latest = DesktopLogEvent(timeMs: now - day, monoMs: 2, level: .info, component: .session,
                                     event: .start, sessionId: id)
        let other = DesktopLogPolicy.encode(old)!.replacingOccurrences(of: "2023-12-31T00:00:00.006", with: "2024-01-01T00:00:00.007")
            .replacingOccurrences(of: "START", with: "END")
        store.append(old)
        store.append(latest)
        try drain(store)
        let handle = try FileHandle(forWritingTo: f.segments[0])
        try handle.seekToEnd()
        for (before, after) in [
            ("{", "{\"password\":\"secret\","), ("{", "{\"v\":1,"), ("INFO", "TRACE"), ("STATS", "START"),
            ("2024-01-01", "2024-02-31"), ("007Z", "0070Z"), ("\"v\":1", "\"v\":true"), ("42", "\"42\""),
            ("42", "42.0"), ("42", "9223372036854775808"), ("42", "null"), ("}", "} {}"), ("}", ",}"),
            ("dc6c0360f403a59f", "alice@host"), ("MEDIA_CONNECTING", "ICE candidate"), ("1920", "65536")
        ] {
            try handle.write(contentsOf: Data(valid.replacingOccurrences(of: before, with: after).utf8))
        }
        try handle.write(contentsOf: Data((String(repeating: " ", count: 20000) + valid + "broken\n").utf8))
        let unformatted = valid.replacingOccurrences(of: "{\"v\":1,", with: "{   ").replacingOccurrences(of: "}", with: ", \"v\":1 }")
        try handle.write(contentsOf: Data((unformatted + other + String(valid.dropLast())).utf8))
        try handle.close()
        try Data(valid.utf8).write(to: f.root.appendingPathComponent("foreign"))
        let exporter = DesktopLogExporter(store: store)
        let first = Reply<Void>()
        exporter.export(to: destination, scope: .lastDay, completion: first.send)
        try first.wait().get()
        precondition(mode(destination) == 0o600)
        precondition(try! unzip(destination, "-Z1") == "manifest.json\nevents.jsonl\n")
        precondition(try! unzip(destination, "-p", "manifest.json") == "{\"v\":1,\"platform\":\"mac\"}\n")
        let events = try unzip(destination, "-p", "events.jsonl")
        precondition(events == DesktopLogPolicy.encode(latest)! + valid + other)
        for token in ["password", "secret", "alice@host", "candidate", "foreign", "broken"] {
            precondition(!events.contains(token))
        }
        let second = Reply<Void>()
        exporter.export(to: destination, scope: .latestSession, completion: second.send)
        try second.wait().get()
        precondition(try! unzip(destination, "-p", "events.jsonl") == DesktopLogPolicy.encode(latest)! + valid)
    }

    static func snapshotAndWriteFailures() throws {
        let f = Fixture(), store = f.store(), destination = f.folder.appendingPathComponent("logs.zip")
        let stalled = DispatchSemaphore(value: 0), release = DispatchSemaphore(value: 0)
        var first = true
        let slow = DesktopLogExporter(store: store, write: { file, data in
            if first {
                first = false
                stalled.signal()
                precondition(release.wait(timeout: .now() + 4) == .success)
            }
            try file.write(contentsOf: data)
        })
        let done = Reply<Void>()
        store.append(event(1))
        slow.export(to: destination, scope: .lastDay, completion: done.send)
        store.append(event(2))
        precondition(stalled.wait(timeout: .now() + 2) == .success)
        try drain(store)
        precondition(f.text == encoded(1) + encoded(2))
        release.signal()
        try done.wait().get()
        precondition(try! unzip(destination, "-p", "events.jsonl") == encoded(1))
        let failing = DesktopLogExporter(store: store, write: { file, data in
            try file.write(contentsOf: data.prefix(1))
            throw POSIXError(.ENOSPC)
        })
        let interrupted = Reply<Void>()
        failing.export(to: destination, scope: .lastDay, completion: interrupted.send)
        guard case .failure = interrupted.wait() else { fatalError("partial archive accepted") }
        precondition(try! unzip(destination, "-p", "events.jsonl") == encoded(1))
        precondition(try! files.contentsOfDirectory(atPath: f.folder.path).sorted() == ["Logs", "logs.zip"])
    }

    static func truncatedAndTimedOutArchive() throws {
        let f = Fixture(), store = f.store(), destination = f.folder.appendingPathComponent("logs.zip")
        store.append(event(1))
        try drain(store)
        var first = true
        let truncated = DesktopLogExporter(store: store, write: { file, data in
            if first {
                first = false
                try f.resize(f.segments[0], to: 5)
            }
            try file.write(contentsOf: data)
        })
        let failed = Reply<Void>()
        truncated.export(to: destination, scope: .lastDay, completion: failed.send)
        guard case .failure = failed.wait() else { fatalError("truncated snapshot accepted") }
        precondition(try! files.contentsOfDirectory(atPath: f.folder.path) == ["Logs"])
        let stalled = DispatchSemaphore(value: 0), release = DispatchSemaphore(value: 0)
        let slow = DesktopLogExporter(store: store, timeout: 0.3, write: { file, data in
            stalled.signal()
            precondition(release.wait(timeout: .now() + 3) == .success)
            try file.write(contentsOf: data)
        })
        let timedOut = Reply<Void>()
        slow.export(to: destination, scope: .lastDay, completion: timedOut.send)
        precondition(stalled.wait(timeout: .now() + 2) == .success)
        guard case .failure(.timeout) = timedOut.wait() else { fatalError("unbounded export") }
        release.signal()
        for _ in 0..<200 {
            if try files.contentsOfDirectory(atPath: f.folder.path) == ["Logs"] { break }
            Thread.sleep(forTimeInterval: 0.005)
        }
        precondition(try! files.contentsOfDirectory(atPath: f.folder.path) == ["Logs"])
    }

    static func silentShortWrite() throws {
        let f = Fixture(), store = f.store(), destination = f.folder.appendingPathComponent("logs.zip")
        store.append(event(1))
        let existing = Data("previous export".utf8)
        try existing.write(to: destination)
        let short = DesktopLogExporter(store: store, write: { file, data in
            try file.write(contentsOf: data.prefix(1))
        })
        let reply = Reply<Void>()
        short.export(to: destination, scope: .lastDay, completion: reply.send)
        guard case .failure = reply.wait() else { fatalError("silent short ZIP write accepted") }
        precondition(try! Data(contentsOf: destination) == existing)
        precondition(try! files.contentsOfDirectory(atPath: f.folder.path).sorted() == ["Logs", "logs.zip"])
    }

    static func publicationWinsDeadline() throws {
        let f = Fixture(), store = f.store(), destination = f.folder.appendingPathComponent("logs.zip")
        store.append(event(1))
        let started = DispatchSemaphore(value: 0), release = DispatchSemaphore(value: 0)
        let slow = DesktopLogExporter(store: store, timeout: 0.3, publish: { source, target in
            precondition(!Thread.isMainThread)
            started.signal()
            precondition(release.wait(timeout: .now() + 4) == .success)
            guard rename(source.path, target.path) == 0 else { throw POSIXError(.EIO) }
        })
        let first = Reply<Void>(), retry = Reply<Void>(), next = Reply<Void>()
        slow.export(to: destination, scope: .lastDay, completion: first.send)
        precondition(started.wait(timeout: .now() + 2) == .success)
        first.expectPending(for: 0.5)
        store.append(event(2))
        try drain(store)
        let other = DesktopLogExporter(store: store)
        other.export(to: destination, scope: .lastDay, completion: retry.send)
        guard case .failure(.busy) = retry.wait() else { fatalError("retry raced active rename") }
        precondition(!files.fileExists(atPath: destination.path))
        release.signal()
        try first.wait().get()
        precondition(try! unzip(destination, "-p", "events.jsonl") == encoded(1))
        other.export(to: destination, scope: .lastDay, completion: next.send)
        try next.wait().get()
        precondition(try! unzip(destination, "-p", "events.jsonl") == encoded(1) + encoded(2))
    }

    static func largeArchive() throws {
        let f = Fixture(), store = f.store(), destination = f.folder.appendingPathComponent("logs.zip")
        store.append(event(1))
        try drain(store)
        let records = (0..<2_000).map { _ in
            encoded(1).replacingOccurrences(of: id, with: UUID().uuidString.lowercased().replacingOccurrences(of: "-", with: ""))
        }.joined()
        try Data(records.utf8).write(to: f.segments[0])
        let done = Reply<Void>()
        DesktopLogExporter(store: store).export(to: destination, scope: .lastDay, completion: done.send)
        try done.wait().get()
        precondition(f.size(destination) > 32_768)
        precondition(try! unzip(destination, "-p", "events.jsonl") == records)
    }

    @MainActor static func menu() throws {
        NSApplication.shared.setActivationPolicy(.accessory)
        let f = Fixture(), store = f.store(), menu = NSMenu()
        let destination = f.folder.appendingPathComponent("menu.zip")
        var alerts = [String](), save: URL?
        var answer: ((Bool) -> Void)?, confirmButton: NSButton?
        let controls = DesktopDiagnosticsMenu(store: store, panel: { panel, picker, finish in
            precondition(Thread.isMainThread && panel.accessoryView != nil)
            precondition(picker.itemTitles == ["最近一次会话", "最近 24 小时"])
            picker.selectItem(at: 1)
            finish(save)
        }, alert: { alert, respond in
            precondition(Thread.isMainThread)
            alerts.append(alert.messageText)
            answer = respond
            confirmButton = alert.buttons.last
        })
        controls.install(in: menu)
        func click(_ title: String) {
            let index = menu.indexOfItem(withTitle: title)
            precondition(index >= 0 && menu.item(at: index)!.isEnabled)
            menu.performActionForItem(at: index)
        }
        func until(_ condition: () -> Bool) {
            let deadline = Date().addingTimeInterval(3)
            while !condition() && Date() < deadline { RunLoop.current.run(until: Date().addingTimeInterval(0.01)) }
            precondition(condition())
        }
        click("开启详细诊断（30 分钟）")
        precondition(store.detailEnabled && menu.item(withTitle: "开启详细诊断（30 分钟）")!.state == .on)
        f.elapsed += 1_800_000
        controls.refresh()
        precondition(menu.item(withTitle: "开启详细诊断（30 分钟）")!.state == .off)
        store.append(event(1))
        try drain(store)
        click("清空诊断日志…")
        precondition(answer != nil && !menu.item(withTitle: "清空诊断日志…")!.isEnabled)
        try drain(store)
        precondition(f.text == encoded(1))
        let cancelled = answer!
        cancelled(false)
        cancelled(true) // A stale reply cannot turn cancellation into confirmation.
        try drain(store)
        precondition(f.text == encoded(1))
        click("导出诊断…")
        save = destination
        click("导出诊断…")
        until { files.fileExists(atPath: destination.path) && menu.item(withTitle: "导出诊断…")!.isEnabled }
        precondition(try! unzip(destination, "-p", "events.jsonl") == encoded(1))
        save = f.folder.appendingPathComponent("missing/bad.zip")
        let count = alerts.count
        click("导出诊断…")
        until { alerts.count > count }
        precondition(alerts.last!.contains("失败") && !menu.item(withTitle: "导出诊断…")!.isEnabled)
        answer!(false)
        answer = nil
        click("清空诊断日志…")
        try drain(store)
        precondition(answer != nil && f.text == encoded(1))
        confirmButton!.performClick(nil)
        until { menu.item(withTitle: "清空诊断日志…")!.isEnabled }
        try drain(store)
        precondition(f.segments.isEmpty)
        try files.removeItem(at: f.root)
        try Data().write(to: f.root)
        store.append(event(2))
        let failed = Reply<[DesktopLogStore.Snapshot]>()
        store.snapshot(failed.send)
        guard case .failure = failed.wait() else { fatalError("unwritable store") }
        controls.refresh()
        precondition(menu.items.contains { !$0.isHidden && $0.title.contains("磁盘空间") })
        withExtendedLifetime(controls) {}
    }
}
