import Foundation

@main struct TestDesktopLogEvent {
    typealias Policy = DesktopLogPolicy
    typealias Log = DesktopLogEvent

    static let session = "0123456789abcdef0123456789abcdef"
    static let shortcut = "51a19617-a693-4ad4-b649-4f3802dc1fa9"
    static let salt = Data(0..<32)
    static let tag = "dc6c0360f403a59f"

    static func main() throws {
        try testWireTokens()
        let base = Log(timeMs: 1704067200007, monoMs: 42, level: .info, component: .webrtc,
                       event: .stats, sessionId: session)
        let full = Log(timeMs: 1704067200007, monoMs: 42, level: .info, component: .webrtc,
                       event: .stats, sessionId: session, targetTag: Policy.targetTag(installSalt: salt, shortcutId: shortcut),
                       stage: .mediaConnecting, outcome: .failure, code: .iceDirectFailed, durationMs: 123,
                       bytesIn: 0, bytesOut: 345, frames: 2, width: 1920, height: 1080, count: 7)

        let prefix = #"{"v":1,"time":"2024-01-01T00:00:00.007Z","monoMs":42,"level":"INFO","component":"WEBRTC","event":"STATS","sessionId":"0123456789abcdef0123456789abcdef""#
        let suffix = #","targetTag":"dc6c0360f403a59f","stage":"MEDIA_CONNECTING","outcome":"FAILURE","code":"ICE_DIRECT_FAILED","durationMs":123,"bytesIn":0,"bytesOut":345,"frames":2,"width":1920,"height":1080,"count":7}"#
        let first = Policy.encode(full)!
        let second = Policy.encode(base)!
        precondition(first == prefix + suffix + "\n")
        precondition(second == prefix + "}\n")
        precondition(!first.contains(shortcut) && !first.contains("00010203040506070809"))
        testNumbers()
        testTag()
        testPrivacy()
        testEventFields()
        print(first + second, terminator: "")
    }

    static func testWireTokens() throws {
        func tokens<T: CaseIterable & RawRepresentable>(_ type: T.Type) -> String where T.RawValue == String {
            "\(type) " + type.allCases.map(\.rawValue).joined(separator: " ") + "\n"
        }
        let fixture = URL(fileURLWithPath: #filePath).deletingLastPathComponent().appendingPathComponent("DesktopLogV1.txt")
        let expected = try String(contentsOf: fixture, encoding: .ascii)
        let actual = tokens(Log.Level.self) + tokens(Log.Component.self) + tokens(Log.Event.self)
            + tokens(Log.Stage.self) + tokens(Log.Outcome.self) + tokens(Log.Code.self)
        precondition(actual == expected, "Desktop log enums differ from shared v1 fixture")
    }

    static func testEventFields() {
        func accepts(_ component: Log.Component, _ event: Log.Event, stage: Log.Stage? = nil,
                     outcome: Log.Outcome? = nil, code: Log.Code? = nil, duration: Int64? = nil,
                     incoming: Int64? = nil, outgoing: Int64? = nil, frames: Int64? = nil,
                     width: Int64? = nil, height: Int64? = nil, count: Int64? = nil) -> Bool {
            Policy.encode(Log(timeMs: 0, monoMs: 0, level: .info, component: component, event: event,
                              sessionId: session, targetTag: tag, stage: stage, outcome: outcome, code: code,
                              durationMs: duration, bytesIn: incoming, bytesOut: outgoing, frames: frames,
                              width: width, height: height, count: count)) != nil
        }

        for event in [Log.Event.offer, .answer, .candidate] {
            precondition(accepts(.bridge, event, outcome: .success, duration: 12, incoming: 123, count: 4))
            precondition(accepts(.bridge, event, outgoing: 0))
            precondition(!accepts(.bridge, event))
            precondition(!accepts(.input, event, incoming: 1))
            precondition(!accepts(.bridge, event, incoming: 1, outgoing: 1))
            precondition(!accepts(.bridge, event, stage: .connected, incoming: 1))
            precondition(!accepts(.bridge, event, code: .passwordRejected, incoming: 1))
            precondition(!accepts(.bridge, event, incoming: 1, frames: 1))
            precondition(!accepts(.bridge, event, incoming: 1, width: 1))
            precondition(!accepts(.bridge, event, incoming: 1, height: 1))
        }
        precondition(!accepts(.bridge, .stats, frames: 1))

        for event in [Log.Event.tapCount, .keyCount, .scrollCount] {
            precondition(accepts(.input, event, count: 0))
            precondition(!accepts(.input, event))
            precondition(!accepts(.bridge, event, count: 3))
            precondition(!accepts(.input, event, width: 42, count: 3))
            precondition(!accepts(.input, event, height: 51, count: 3))
            precondition(!accepts(.input, event, frames: 1, count: 3))
            precondition(!accepts(.input, event, incoming: 3, count: 3))
            precondition(!accepts(.input, event, outgoing: 3, count: 3))
            precondition(!accepts(.input, event, duration: 1, count: 3))
            precondition(!accepts(.input, event, stage: .connected, count: 3))
            precondition(!accepts(.input, event, outcome: .success, count: 3))
            precondition(!accepts(.input, event, code: .controllerBusy, count: 3))
        }
        precondition(!accepts(.input, .stats, width: 1))
        precondition(!accepts(.input, .firstFrame, height: 1))
        precondition(!accepts(.input, .status, duration: 1))

        for event in [Log.Event.start, .ready, .end, .route, .status, .credentialSaved, .credentialManual,
                      .authentication, .proof, .trustRead, .trustWrite, .powerAssertion, .classification,
                      .rebuild, .stop, .fallback, .handoff, .disconnect] {
            precondition(accepts(.session, event, stage: .authenticating, outcome: .failure,
                                 code: .passwordRejected, duration: 1))
            precondition(!accepts(.session, event, incoming: 1))
            precondition(!accepts(.session, event, outgoing: 1))
            precondition(!accepts(.session, event, frames: 1))
            precondition(!accepts(.session, event, width: 1))
            precondition(!accepts(.session, event, height: 1))
            precondition(!accepts(.session, event, count: 1))
        }
        precondition(accepts(.vnc, .firstFrame, duration: 4, width: 640, height: 480))
        precondition(!accepts(.vnc, .firstFrame, incoming: 1))
        precondition(!accepts(.vnc, .firstFrame, outgoing: 1))
        precondition(!accepts(.vnc, .firstFrame, frames: 1))
        precondition(!accepts(.vnc, .firstFrame, count: 1))
        precondition(accepts(.webrtc, .stats, incoming: 5, outgoing: 9))
        precondition(accepts(.capture, .stats, frames: 12, width: 640, height: 480))
    }

    static func testNumbers() {
        let largest = Log(timeMs: 253402300799999, monoMs: .max, level: .error, component: .capture,
                          event: .stats, sessionId: session, durationMs: .max, bytesIn: .max, bytesOut: .max,
                          frames: .max, width: 65535, height: 65535, count: .max)
        let line = Policy.encode(largest)!
        precondition(line.contains(#""time":"9999-12-31T23:59:59.999Z""#))
        precondition(line.contains(#""count":9223372036854775807"#))
        precondition(line.utf8.count <= 4096 && line.last == "\n")
        precondition(!line.dropLast().contains("\n") && !line.contains("\r"))
        func reject(time: Int64 = 0, mono: Int64 = 0, duration: Int64 = 0, incoming: Int64 = 0,
                    outgoing: Int64 = 0, frames: Int64 = 0, width: Int64 = 1, height: Int64 = 1, count: Int64 = 0) {
            let event = Log(timeMs: time, monoMs: mono, level: .info, component: .webrtc, event: .stats,
                            sessionId: session, durationMs: duration, bytesIn: incoming, bytesOut: outgoing,
                            frames: frames, width: width, height: height, count: count)
            precondition(Policy.encode(event) == nil)
        }
        reject(time: -1)
        reject(time: .max)
        reject(mono: -1)
        reject(duration: -1)
        reject(incoming: -1)
        reject(outgoing: -1)
        reject(frames: -1)
        reject(width: 0)
        reject(height: -1)
        reject(width: 65536)
        reject(height: .max)
        reject(count: .min)
    }

    static func testTag() {
        precondition(Policy.targetTag(installSalt: salt, shortcutId: shortcut) == tag)
        var other = salt
        other[0] += 1
        precondition(Policy.targetTag(installSalt: other, shortcutId: shortcut)! != tag)
        precondition(Policy.targetTag(installSalt: salt, shortcutId: shortcut.uppercased())! != tag)
        precondition(Policy.targetTag(installSalt: salt, shortcutId: "A._-1") != nil)
        precondition(Policy.targetTag(installSalt: Data(count: 31), shortcutId: shortcut) == nil)
        for id in ["", " padded", "a:b", "abc\n", "a\r", "中", session + session + "a"] {
            precondition(Policy.targetTag(installSalt: salt, shortcutId: id) == nil)
        }
    }

    static func testPrivacy() {
        func rejectIdentifiers(_ value: String) {
            precondition(Policy.encode(Log(timeMs: 0, monoMs: 0, level: .info, component: .webrtc,
                                           event: .stats, sessionId: value)) == nil)
            precondition(Policy.encode(Log(timeMs: 0, monoMs: 0, level: .info, component: .webrtc,
                                           event: .stats, sessionId: session, targetTag: value)) == nil)
        }
        for id in ["", session + "f", String(session.dropFirst()), tag + "0", String(tag.dropFirst()),
                   session.uppercased(), tag.uppercased(), session + "\n", tag + "\r",
                   session.replacingOccurrences(of: "a", with: "g"), tag.replacingOccurrences(of: "a", with: "g"),
                   String(repeating: "a", count: 4097)] {
            rejectIdentifiers(id)
        }
        for secret in ["password=p@55w0rd", "v=0\r\no=- 172...", "a=ice-ufrag:private",
                       "candidate:1 1 udp 50 10.1.2.3 1234 typ host", "user@secret.example", "192.168.2.31",
                       "INFO\n{}", "typed 你好", #"{"key":"ArrowLeft"}"#, "TOTP=981377",
                       "-----BEGIN PRIVATE KEY-----", "clipboard-text", "UNKNOWN",
                       "SHA256:XU7Vx6Z7N4QQ1hGCRR8788rL0qr/8r6gJONLhWCPfrU", "private-user", "desk.local",
                       "10.1.2.3:5900", "ssh: Permission denied", "pixel=#deadbeef", "x=234,y=56",
                       "file-content=private", "NSOSStatusErrorDomain -25300"] {
            rejectIdentifiers(secret)
            precondition(Log.Level(rawValue: secret) == nil && Log.Component(rawValue: secret) == nil)
            precondition(Log.Event(rawValue: secret) == nil && Log.Stage(rawValue: secret) == nil)
            precondition(Log.Outcome(rawValue: secret) == nil && Log.Code(rawValue: secret) == nil)
            let safe = Policy.encode(Log(timeMs: 0, monoMs: 0, level: .info, component: .bridge,
                                         event: .candidate, sessionId: session, bytesIn: Int64(secret.utf8.count)))!
            precondition(safe.contains(#""event":"CANDIDATE""#))
            precondition(safe.hasSuffix("\"bytesIn\":\(secret.utf8.count)}\n"))
            precondition(!safe.contains(secret))
        }
    }
}
