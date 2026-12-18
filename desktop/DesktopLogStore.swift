import Foundation

enum DesktopLogFailure: Error {
    case storage, timeout, cancelled, busy
}

/// Never wait for a queue barrier on AppKit or the session path. A late result
/// (including any open descriptors it holds) is discarded after the deadline.
final class DesktopLogRequest<Value> {
    private let lock = NSLock()
    private let deadline: DispatchTime
    private var publishing = false
    private var callback: ((Result<Value, DesktopLogFailure>) -> Void)?

    init(timeout: TimeInterval, completion: @escaping (Result<Value, DesktopLogFailure>) -> Void) {
        callback = completion
        deadline = .now() + timeout
        DispatchQueue.global(qos: .utility).asyncAfter(deadline: deadline) { [weak self] in
            self?.finish(.failure(.timeout), expiring: true)
        }
    }

    var pending: Bool { lock.withLock { callback != nil } }

    // A filesystem rename cannot be cancelled. Claim it under the same
    // lock as expiry, then report only the actual publication outcome.
    func claimPublication() -> Bool {
        lock.withLock {
            guard callback != nil, !publishing, DispatchTime.now() < deadline else { return false }
            publishing = true
            return true
        }
    }

    func finish(_ result: Result<Value, DesktopLogFailure>, expiring: Bool = false) {
        let notify = lock.withLock { () -> ((Result<Value, DesktopLogFailure>) -> Void)? in
            if expiring && publishing { return nil }
            defer { callback = nil }
            return callback
        }
        if let notify { DispatchQueue.global(qos: .utility).async { notify(result) } }
    }
}

final class DesktopLogStore {
    static let shared = DesktopLogStore()
    static let day: Int64 = 86_400_000
    private static let maxFile = 2 * 1024 * 1024
    private static let maxTime: Int64 = 253_402_300_799_999
    private static let name = try! NSRegularExpression(pattern: #"^events-([0-9]{1,15})-([0-9]{9})\.jsonl\z"#)

    enum Kind { case segment, clock, salt }
    /// Return zero on success or a POSIX error number on failure.
    typealias Lookup = (URL, inout stat) -> Int32
    typealias Write = (Kind, FileHandle, Data) throws -> Void
    typealias Schedule = (Int, @escaping () -> Void) -> () -> Void

    let root: URL
    let wall, mono: () -> Int64
    let schedule: Schedule
    private let lookup: Lookup
    private let write: Write
    private let timeout: TimeInterval
    private let writer = DispatchQueue(label: "com.vghost.desktop.diagnostics", qos: .utility)
    private let slots = DispatchSemaphore(value: 128)

    // This lock protects memory only. Disk access is confined to writer.
    private let lock = NSLock()
    private var failures = 0
    private var exporting = false
    private var detailUntil: Int64 = 0
    private var maintenance: (() -> Void)?
    private var highWater: Int64 = 0
    private var anchor: Int64?
    private var dirty = false
    private var salt: Data?

    init(root: URL = URL(fileURLWithPath: NSHomeDirectory() + "/Library/Application Support/Vijay Ghost Desktop/Logs", isDirectory: true),
         wall: @escaping () -> Int64 = { Int64(Date().timeIntervalSince1970 * 1000) },
         mono: @escaping () -> Int64 = { Int64(clock_gettime_nsec_np(CLOCK_MONOTONIC_RAW) / 1_000_000) },
         schedule: @escaping Schedule = DesktopLogStore.timer,
         timeout: TimeInterval = 5,
         lookup: @escaping Lookup = { lstat($0.path, &$1) == 0 ? 0 : errno },
         write: @escaping Write = { _, file, bytes in try file.write(contentsOf: bytes) }) {
        self.root = root
        self.wall = wall
        self.mono = mono
        self.schedule = schedule
        self.timeout = timeout
        self.lookup = lookup
        self.write = write
    }

    deinit { maintenance?() }

    private static func timer(seconds: Int, task: @escaping () -> Void) -> () -> Void {
        let source = DispatchSource.makeTimerSource(queue: .global(qos: .utility))
        source.schedule(deadline: .now() + .seconds(seconds), repeating: .seconds(seconds))
        source.setEventHandler(handler: task)
        source.resume()
        return { source.cancel() }
    }

    func startMaintenance() {
        let started = lock.withLock {
            guard maintenance == nil else { return false }
            maintenance = schedule(86_400) { [weak self] in self?.cleanup() }
            return true
        }
        if started { cleanup() }
    }

    // Exporters share the store even when the menu creates a new one for a retry.
    func beginExport() -> Bool {
        lock.withLock {
            guard !exporting else { return false }
            exporting = true
            return true
        }
    }

    func endExport() { lock.withLock { exporting = false } }

    func enableDetail() { lock.withLock { detailUntil = mono() + 1_800_000 } }
    var detailEnabled: Bool { lock.withLock { mono() < detailUntil } }
    var dropped: Int { lock.withLock { failures } }
    func drop() { lock.withLock { failures &+= 1 } }

    @discardableResult private func enqueue(_ work: @escaping () throws -> Void) -> Bool {
        guard slots.wait(timeout: .now()) == .success else { drop(); return false }
        writer.async { [self] in
            defer { slots.signal() }
            do { try work() } catch { drop() }
        }
        return true
    }

    private func ordered<T>(_ body: @escaping () throws -> T, completion: @escaping (Result<T, DesktopLogFailure>) -> Void) {
        let request = DesktopLogRequest<T>(timeout: timeout) { [self] result in
            if case .failure(.timeout) = result { drop() }
            completion(result)
        }
        let accepted = enqueue {
            guard request.pending else { return }
            do { request.finish(.success(try body())) }
            catch { request.finish(.failure(.storage)); throw error }
        }
        if !accepted { request.finish(.failure(.storage)) }
    }

    func cleanup() { enqueue { [self] in _ = try retained() } }

    func clearAll(confirmed: Bool, completion: @escaping (Result<Void, DesktopLogFailure>) -> Void) {
        guard confirmed else {
            DispatchQueue.global(qos: .utility).async { completion(.failure(.cancelled)) }
            return
        }
        ordered({ [self] in
            // Keep the installation salt and retention clock. Neither contains events.
            var failed = false
            let urls = try entries { failed = true }
            for url in urls {
                do { try remove(url) } catch { failed = true }
            }
            if failed { throw DesktopLogFailure.storage }
        }, completion: completion)
    }

    struct Snapshot {
        let file: FileHandle
        let size: Int
    }

    func snapshot(_ completion: @escaping (Result<[Snapshot], DesktopLogFailure>) -> Void) {
        ordered({ [self] in
            let (_, segments) = try retained()
            return try segments.filter { $0.sequence != nil }.map {
                Snapshot(file: try openPrivate($0.url, O_RDONLY), size: $0.size)
            }
        }, completion: completion)
    }

    func append(_ event: DesktopLogEvent, shortcutId: String? = nil) {
        enqueue { [self] in
            var (now, segments) = try retained()
            var tagged = event
            if let shortcutId {
                guard event.targetTag == nil else { throw DesktopLogFailure.storage }
                do { tagged = event.tagged(try targetTag(shortcutId)) } catch { drop() }
            }
            guard let line = DesktopLogPolicy.encode(tagged) else { throw DesktopLogFailure.storage }
            let bytes = Data(line.utf8)
            let active = segments.last { $0.sequence != nil }
            let rotate = active == nil || (active?.size ?? 0) + bytes.count > Self.maxFile
            try reserve(&segments, files: rotate ? 1 : 0, bytes: bytes.count)
            let file: FileHandle
            if let active, !rotate {
                file = try openPrivate(active.url, O_WRONLY | O_APPEND)
            } else {
                var next = active?.created == now ? (active?.sequence ?? 0) + 1 : 0
                // A quarantined segment can already own this timestamp and sequence.
                var name: String
                repeat {
                    guard next <= 999_999_999 else { throw DesktopLogFailure.storage }
                    name = "events-\(now)-" + String(format: "%09d", next) + ".jsonl"
                    next += 1
                } while segments.contains { $0.url.lastPathComponent == name }
                file = try openPrivate(root.appendingPathComponent(name), O_WRONLY | O_CREAT | O_EXCL)
            }
            let original = try file.seekToEnd()
            do {
                try write(.segment, file, bytes)
                guard try file.offset() == original + UInt64(bytes.count) else { throw DesktopLogFailure.storage }
                try file.close()
            } catch {
                // Don't join a partial record to the next valid event.
                try? file.truncate(atOffset: original)
                throw error
            }
        }
    }

    // MARK: - Writer-only filesystem operations

    private func openPrivate(_ url: URL, _ flags: Int32) throws -> FileHandle {
        let fd = open(url.path, flags | O_NOFOLLOW | O_CLOEXEC | O_NONBLOCK, 0o600)
        guard fd >= 0 else { throw DesktopLogFailure.storage }
        let file = FileHandle(fileDescriptor: fd, closeOnDealloc: true)
        var info = stat()
        guard fstat(fd, &info) == 0, info.st_mode & S_IFMT == S_IFREG, info.st_nlink == 1,
              info.st_mode & 0o7777 == 0o600 || fchmod(fd, 0o600) == 0 else { throw DesktopLogFailure.storage }
        return file
    }

    private func entries(onLookupFailure: () -> Void) throws -> [URL] {
        let manager = FileManager.default
        let parent = root.deletingLastPathComponent()
        try manager.createDirectory(at: parent, withIntermediateDirectories: true, attributes: [.posixPermissions: 0o700])
        var info = stat()
        guard lstat(parent.path, &info) == 0, info.st_mode & S_IFMT == S_IFDIR,
              mkdir(root.path, 0o700) == 0 || errno == EEXIST else { throw DesktopLogFailure.storage }
        let directory = open(root.path, O_RDONLY | O_DIRECTORY | O_NOFOLLOW | O_CLOEXEC)
        guard directory >= 0 else { throw DesktopLogFailure.storage }
        defer { close(directory) }
        guard fstat(directory, &info) == 0,
              info.st_mode & 0o7777 == 0o700 || fchmod(directory, 0o700) == 0 else { throw DesktopLogFailure.storage }
        return try manager.contentsOfDirectory(at: root, includingPropertiesForKeys: nil).filter {
            let error = lookup($0, &info)
            guard error == 0 else {
                // A vanished entry is already gone. Any other error leaves
                // clear incomplete, but cannot prevent processing its peers.
                if error != ENOENT { onLookupFailure() }
                return false
            }
            // This store only owns direct files. Never descend into directories.
            guard info.st_mode & S_IFMT != S_IFDIR else { return false }
            guard $0.lastPathComponent == ".clock" || $0.lastPathComponent == ".salt" else { return true }
            // Check metadata permissions even when its value is cached. A
            // failure here must not prevent expired segments from being removed.
            if info.st_mode & 0o7777 != 0o600 {
                do { try openPrivate($0, O_RDONLY).close() } catch { drop() }
            }
            return false
        }
    }

    private func remove(_ url: URL) throws {
        guard unlink(url.path) == 0 || errno == ENOENT else { throw DesktopLogFailure.storage }
    }

    private func save(_ bytes: Data, kind: Kind, to url: URL) throws {
        let temporary = root.appendingPathComponent(".new-" + UUID().uuidString)
        let file = try openPrivate(temporary, O_WRONLY | O_CREAT | O_EXCL)
        defer { try? remove(temporary) }
        try write(kind, file, bytes)
        guard try file.offset() == UInt64(bytes.count) else { throw DesktopLogFailure.storage }
        try file.close()
        guard rename(temporary.path, url.path) == 0 else { throw DesktopLogFailure.storage }
    }

    private func targetTag(_ shortcutId: String) throws -> String? {
        if salt == nil {
            let url = root.appendingPathComponent(".salt")
            if FileManager.default.fileExists(atPath: url.path) {
                let bytes = try openPrivate(url, O_RDONLY).read(upToCount: 33)
                guard bytes?.count == 32 else { throw DesktopLogFailure.storage }
                salt = bytes
            } else {
                let bytes = Data((0..<32).map { _ in UInt8.random(in: .min ... .max) })
                try save(bytes, kind: .salt, to: url)
                salt = bytes
            }
        }
        return salt.flatMap { DesktopLogPolicy.targetTag(installSalt: $0, shortcutId: shortcutId) }
    }

    // Advance time across wall-clock rollback, including after an app restart.
    // Persistence is best effort. Apply this pass's cutoff even when the disk is full.
    private func cleanupTime() -> Int64 {
        let url = root.appendingPathComponent(".clock")
        if anchor == nil && FileManager.default.fileExists(atPath: url.path) {
            do {
                let bytes = try openPrivate(url, O_RDONLY).read(upToCount: 64) ?? Data()
                let fields = String(decoding: bytes, as: UTF8.self).split(separator: ",")
                guard fields.count == 2, let saved = Int64(fields[0]), let elapsed = Int64(fields[1]),
                      (0...Self.maxTime).contains(saved), elapsed >= 0 else { throw DesktopLogFailure.storage }
                highWater = saved
                anchor = elapsed
            } catch { drop() }
        }
        let elapsed = max(0, mono())
        let delta = min(Self.maxTime, max(0, elapsed - (anchor ?? elapsed)))
        let now = min(Self.maxTime, max(wall(), highWater + delta))
        dirty = dirty || now != highWater || elapsed != anchor
        highWater = now
        anchor = elapsed
        if dirty {
            do {
                try save(Data("\(now),\(elapsed)".utf8), kind: .clock, to: url)
                dirty = false
            } catch { drop() }
        }
        return now
    }

    private struct Segment {
        let url: URL
        let created: Int64
        let sequence: Int?
        let size: Int
    }

    private func retained() throws -> (Int64, [Segment]) {
        let urls = try entries(onLookupFailure: drop)
        let now = cleanupTime()
        var segments = [Segment]()
        for url in urls {
            var info = stat()
            guard lstat(url.path, &info) == 0 else { drop(); continue }
            let name = url.lastPathComponent as NSString
            var created = Int64(info.st_mtimespec.tv_sec) * 1000
            var sequence: Int?
            if let match = Self.name.firstMatch(in: name as String, range: NSRange(location: 0, length: name.length)) {
                created = Int64(name.substring(with: match.range(at: 1)))!
                sequence = Int(name.substring(with: match.range(at: 2)))
            }
            do {
                guard info.st_mode & S_IFMT == S_IFREG, info.st_nlink == 1, info.st_size <= Self.maxFile,
                      created > now - 7 * Self.day, created <= now else {
                    try remove(url)
                    continue
                }
                if info.st_mode & 0o7777 != 0o600 { try openPrivate(url, O_RDONLY).close() }
            } catch {
                // Count an inaccessible file against capacity without reading,
                // appending to or exporting it. Continue pruning other entries.
                drop()
                sequence = nil
            }
            segments.append(Segment(url: url, created: created, sequence: sequence, size: Int(info.st_size)))
        }
        segments.sort { ($0.created, $0.url.lastPathComponent) < ($1.created, $1.url.lastPathComponent) }
        try reserve(&segments, files: 0, bytes: 0)
        return (now, segments)
    }

    private func reserve(_ segments: inout [Segment], files: Int, bytes: Int) throws {
        let capacity = 10 * 1024 * 1024
        var total = segments.reduce(bytes) { $0 + min($1.size, capacity + 1) }
        var index = 0
        while segments.count + files > 5 || total > capacity {
            guard index < segments.count else { throw DesktopLogFailure.storage }
            do {
                try remove(segments[index].url)
                total -= min(segments.remove(at: index).size, capacity + 1)
            } catch {
                drop()
                index += 1
            }
        }
    }
}

private extension DesktopLogEvent {
    func tagged(_ tag: String?) -> Self {
        Self(timeMs: timeMs, monoMs: monoMs, level: level, component: component, event: event,
             sessionId: sessionId, targetTag: tag, stage: stage, outcome: outcome, code: code,
             durationMs: durationMs, bytesIn: bytesIn, bytesOut: bytesOut, frames: frames,
             width: width, height: height, count: count)
    }
}
