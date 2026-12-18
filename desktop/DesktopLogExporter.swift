import Foundation
import zlib

final class DesktopLogExporter {
    enum Scope { case latestSession, lastDay }
    typealias Write = (FileHandle, Data) throws -> Void
    private let store: DesktopLogStore
    private let timeout: TimeInterval
    private let write: Write
    private let publish: (URL, URL) throws -> Void

    init(store: DesktopLogStore, timeout: TimeInterval = 30,
         publish: @escaping (URL, URL) throws -> Void = { source, destination in
             guard rename(source.path, destination.path) == 0 else { throw DesktopLogFailure.storage }
         }, write: @escaping Write = { try $0.write(contentsOf: $1) }) {
        self.store = store
        self.timeout = timeout
        self.write = write
        self.publish = publish
    }

    func export(to destination: URL, scope: Scope, completion: @escaping (Result<Void, DesktopLogFailure>) -> Void) {
        guard store.beginExport() else {
            DispatchQueue.global(qos: .utility).async { completion(.failure(.busy)) }
            return
        }
        let now = store.wall()
        let request = DesktopLogRequest<Void>(timeout: timeout) { [store] result in
            store.endExport()
            completion(result)
        }
        store.snapshot { [self] result in
            do {
                let sources = try result.get()
                try archive(sources, destination: destination, now: now, scope: scope, request: request)
                request.finish(.success(()))
            } catch {
                request.finish(.failure(error as? DesktopLogFailure ?? .storage))
            }
        }
    }

    // The writer has already released the queue. Open descriptors survive a
    // rotation or clear, and the fixed sizes exclude any subsequent appends.
    private func archive(_ sources: [DesktopLogStore.Snapshot], destination: URL, now: Int64, scope: Scope,
                         request: DesktopLogRequest<Void>) throws {
        let parent = destination.deletingLastPathComponent()
        let logs = store.root.resolvingSymlinksInPath().pathComponents
        guard request.pending, destination.isFileURL, !parent.resolvingSymlinksInPath().pathComponents.starts(with: logs)
        else { throw DesktopLogFailure.storage }

        let reader = EventReader()
        var latest: String?
        if scope == .latestSession {
            // A previous session can end after the newest one starts. When its
            // START has rotated out, fall back to the last retained event.
            var last: String?
            try reader.scan(sources, request: request) { event, _ in
                last = event.sessionId
                if event.component == .session && event.event == .start { latest = event.sessionId }
            }
            latest = latest ?? last
        }

        let temporary = parent.appendingPathComponent(".diagnostics-\(UUID().uuidString).tmp")
        let fd = open(temporary.path, O_WRONLY | O_CREAT | O_EXCL | O_CLOEXEC, 0o600)
        guard fd >= 0 else { throw DesktopLogFailure.storage }
        let file = FileHandle(fileDescriptor: fd, closeOnDealloc: true)
        defer { unlink(temporary.path) }
        let zip = DiagnosticsZIP { [write] data in
            guard request.pending else { throw DesktopLogFailure.timeout }
            try write(file, data)
        }
        try zip.writeEvents { output in
            try reader.scan(sources, request: request) { event, encoded in
                switch scope {
                case .latestSession: guard event.sessionId == latest else { return }
                case .lastDay: guard event.timeMs <= now, event.timeMs >= now - DesktopLogStore.day else { return }
                }
                try output(encoded)
            }
        }
        guard try file.offset() == zip.size else { throw DesktopLogFailure.storage }
        try file.close()
        guard request.claimPublication() else { throw DesktopLogFailure.timeout }
        try publish(temporary, destination)
    }
}

extension DesktopLogEvent.Level: Decodable {}
extension DesktopLogEvent.Component: Decodable {}
extension DesktopLogEvent.Event: Decodable {}
extension DesktopLogEvent.Stage: Decodable {}
extension DesktopLogEvent.Outcome: Decodable {}
extension DesktopLogEvent.Code: Decodable {}

private final class EventReader {
    private typealias Log = DesktopLogEvent
    private let decoder = JSONDecoder()
    private let utc = Date.ISO8601FormatStyle(includingFractionalSeconds: true)

    private struct Record: Decodable {
        let v: Int
        let time: String
        let monoMs: Int64
        let level: Log.Level
        let component: Log.Component
        let event: Log.Event
        let sessionId: String
        let targetTag: String?
        let stage: Log.Stage?
        let outcome: Log.Outcome?
        let code: Log.Code?
        let durationMs, bytesIn, bytesOut, frames, width, height, count: Int64?
    }

    private func parse(_ bytes: Data) -> (Log, Data)? {
        guard bytes.allSatisfy({ $0 < 128 && $0 != 92 }),
              let r = try? decoder.decode(Record.self, from: bytes), r.v == 1, r.time.utf8.count == 24,
              let date = try? utc.parse(r.time),
              let time = Int64(exactly: (date.timeIntervalSince1970 * 1000).rounded()) else { return nil }
        let event = Log(timeMs: time, monoMs: r.monoMs,
                        level: r.level, component: r.component, event: r.event, sessionId: r.sessionId,
                        targetTag: r.targetTag, stage: r.stage, outcome: r.outcome, code: r.code,
                        durationMs: r.durationMs, bytesIn: r.bytesIn, bytesOut: r.bytesOut, frames: r.frames,
                        width: r.width, height: r.height, count: r.count)
        guard let line = DesktopLogPolicy.encode(event) else { return nil }
        let encoded = Data(line.utf8.dropLast())
        // v1 is a flat object of integers and ASCII tokens with no escapes,
        // spaces or commas in strings. Compare every field to catch duplicate
        // or ignored keys, nulls, numeric coercion and normalized dates.
        if encoded != bytes {
            let compact = bytes.filter { $0 != 32 && $0 != 9 && $0 != 13 }
            guard compact.first == 123, compact.last == 125,
                  fields(compact) == fields(encoded) else { return nil }
        }
        return (event, Data(line.utf8))
    }

    private func fields(_ data: Data) -> [Data] {
        data.dropFirst().dropLast().split(separator: 44, omittingEmptySubsequences: false)
            .sorted { $0.lexicographicallyPrecedes($1) }
    }

    func scan(_ sources: [DesktopLogStore.Snapshot], request: DesktopLogRequest<Void>,
              consume: (DesktopLogEvent, Data) throws -> Void) throws {
        for source in sources {
            try source.file.seek(toOffset: 0)
            var remaining = source.size, line = [UInt8]()
            while remaining > 0 {
                guard request.pending else { throw DesktopLogFailure.timeout }
                guard let chunk = try source.file.read(upToCount: min(remaining, 32_768)), !chunk.isEmpty
                else { throw DesktopLogFailure.storage }
                remaining -= chunk.count
                for byte in chunk {
                    if byte == 10 {
                        if !line.isEmpty, line.count < DesktopLogPolicy.maxLineBytes, let (event, encoded) = parse(Data(line)) {
                            try consume(event, encoded)
                        }
                        line.removeAll(keepingCapacity: true)
                    } else if line.count < DesktopLogPolicy.maxLineBytes {
                        line.append(byte)
                    }
                }
            }
            // Skip an unterminated last line. Never join two source files.
        }
    }
}

// A streaming, two-member ZIP32. Raw DEFLATE and data descriptors let us
// calculate CRC and sizes as we go, without staging uncompressed files.
private final class DiagnosticsZIP {
    private let write: (Data) throws -> Void
    private var directory = Data()
    private(set) var size: UInt64 = 0

    init(write: @escaping (Data) throws -> Void) { self.write = write }

    private func send(_ bytes: Data) throws {
        try write(bytes)
        size += UInt64(bytes.count)
    }

    func writeEvents(_ events: (_ output: (Data) throws -> Void) throws -> Void) throws {
        try entry("manifest.json") { output in
            try output(Data("{\"v\":1,\"platform\":\"mac\"}\n".utf8))
        }
        try entry("events.jsonl", events)
        var end = Data()
        end.u32(0x06054b50)
        end.u16(0, 0, 2, 2)
        end.u32(UInt32(directory.count), UInt32(size))
        end.u16(0)
        try send(directory)
        try send(end)
    }

    private func entry(_ name: String, _ body: (_ output: (Data) throws -> Void) throws -> Void) throws {
        let offset = UInt32(size), filename = Data(name.utf8)
        var header = Data()
        header.u32(0x04034b50)
        header.u16(20, 8, 8, 0, 33) // version 2.0, descriptor, DEFLATE, 1980-01-01
        header.u32(0, 0, 0)
        header.u16(UInt16(filename.count), 0)
        header += filename
        try send(header)

        var stream = z_stream()
        guard deflateInit2_(&stream, Z_DEFAULT_COMPRESSION, Z_DEFLATED, -MAX_WBITS, 8,
                           Z_DEFAULT_STRATEGY, ZLIB_VERSION, Int32(MemoryLayout<z_stream>.size)) == Z_OK
        else { throw DesktopLogFailure.storage }
        defer { deflateEnd(&stream) }
        var checksum: uLong = 0
        var input = Data()
        var output = [UInt8](repeating: 0, count: 32_768)
        func compress(final: Bool) throws {
            try input.withUnsafeMutableBytes { (raw: UnsafeMutableRawBufferPointer) in
                stream.next_in = raw.bindMemory(to: Bytef.self).baseAddress
                stream.avail_in = uInt(raw.count)
                if raw.count > 0 { checksum = crc32(checksum, stream.next_in, stream.avail_in) }
                repeat {
                    let status = output.withUnsafeMutableBufferPointer { buffer in
                        stream.next_out = buffer.baseAddress
                        stream.avail_out = uInt(buffer.count)
                        return deflate(&stream, final ? Z_FINISH : Z_NO_FLUSH)
                    }
                    guard status == Z_OK || status == Z_STREAM_END else { throw DesktopLogFailure.storage }
                    let n = output.count - Int(stream.avail_out)
                    if n > 0 { try send(Data(output.prefix(n))) }
                    if status == Z_STREAM_END { break }
                } while final || stream.avail_in > 0
            }
            input.removeAll(keepingCapacity: true)
        }
        try body { data in
            input.append(data)
            if input.count >= 32_768 { try compress(final: false) }
        }
        try compress(final: true)
        // Input is capped at five 2 MiB snapshots. Both lengths fit ZIP32.
        var descriptor = Data()
        descriptor.u32(0x08074b50, UInt32(checksum), UInt32(stream.total_out), UInt32(stream.total_in))
        try send(descriptor)
        directory.u32(0x02014b50)
        directory.u16(0x0314, 20, 8, 8, 0, 33)
        directory += descriptor.dropFirst(4)
        directory.u16(UInt16(filename.count), 0, 0, 0, 0)
        directory.u32(0o100600 << 16, offset)
        directory += filename
    }
}

private extension Data {
    mutating func u16(_ values: UInt16...) {
        for value in values { Swift.withUnsafeBytes(of: value.littleEndian) { append(contentsOf: $0) } }
    }
    mutating func u32(_ values: UInt32...) {
        for value in values { Swift.withUnsafeBytes(of: value.littleEndian) { append(contentsOf: $0) } }
    }
}
