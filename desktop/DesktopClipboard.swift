import AppKit
import UniformTypeIdentifiers

// A focused phone polls one request at a time. No timer or pasteboard observer on Mac.
final class DesktopClipboard {
    private let count: () -> Int
    private let read: () -> String?
    private let write: (String) -> Bool
    private var sequence = 0, part = 0, expected = -1, acknowledged = -1
    private var previousRevision = -1
    private var pending = ""
    private var deadline = Date.distantPast

    private let eligible: () -> Bool

    static func eligible(_ session: [String: Any]?, uid: uid_t) -> Bool {
        guard let session, session[kCGSessionOnConsoleKey] as? Bool == true,
              session[kCGSessionLoginDoneKey] as? Bool == true,
              session[kCGSessionUserIDKey] as? Int == Int(uid) else { return false }
        // Unlocked sessions may omit the lock flag.
        guard let locked = session["CGSSessionScreenIsLocked"] else { return true }
        return locked as? Bool == false
    }

    init(eligible: @escaping () -> Bool, count: @escaping () -> Int, read: @escaping () -> String?, write: @escaping (String) -> Bool) {
        self.eligible = eligible
        self.count = count
        self.read = read
        self.write = write
    }

    @MainActor static func system() -> DesktopClipboard {
        return DesktopClipboard(eligible: {
            Self.eligible(CGSessionCopyCurrentDictionary() as? [String: Any], uid: getuid())
        }, count: { NSPasteboard.general.changeCount }, read: {
            plain(NSPasteboard.general.pasteboardItems ?? [])
        }, write: { text in
            let item = NSPasteboardItem()
            guard item.setString(text, forType: .string) else { return false }
            let board = NSPasteboard.general
            board.clearContents()
            return board.writeObjects([item])
        })
    }

    // Office editors advertise alternate representations of the same text.
    // Only fetch the plain string. Unknown, concealed, URL and file types veto it.
    private static let textTypes: Set<String> = [
        "public.utf8-plain-text", "NSStringPboardType", "public.utf16-external-plain-text",
        "public.utf16-plain-text", "CorePasteboardFlavorType 0x75743136",
        "public.rtf", "NeXT Rich Text Format v1.0 pasteboard type", "text/richtext",
        "public.html", "Apple HTML pasteboard type", "text/html", "text/plain",
        "application/vnd.oasis.opendocument.text-flat-xml", "application/x-openoffice-internal"
    ]

    static func plain(_ items: [NSPasteboardItem]) -> String? {
        guard items.count == 1, items[0].types.contains(.string) else { return nil }
        for type in items[0].types where !textTypes.contains(type.rawValue) {
            guard type.rawValue.hasPrefix("dyn."),
                  let aliases = UTType(type.rawValue)?.tags[UTTagClass(rawValue:"com.apple.nspboard-type")],
                  !aliases.isEmpty, aliases.allSatisfy(textTypes.contains) else { return nil }
        }
        return items[0].string(forType: .string)
    }

    static func safe(_ text: String) -> Bool {
        !text.isEmpty && text.utf8.count <= 65536 &&
        text.range(of: #"(?i)^\s*[a-z][a-z0-9+.\-]*:\S+\s*$|\x00|(?:content|file)://|^\s*[0-9]{4,8}\s*$|验证码|verification code|one.time (?:code|password)|otp\b|password|secret|token|private key|api[_ -]?key|sk-[a-z0-9_-]{8}|gh[pousr]_|github_pat_|AKIA|Bearer |https?://[^/\s]*@|[?&](?:key|auth|code|signature)="#,
                   options: .regularExpression) == nil
    }

    private var suspended = Set<String>()
    private var observations: [(NotificationCenter, NSObjectProtocol)] = []

    @MainActor func observeSession(_ notify: @escaping @MainActor (String) -> Void) {
        let workspace = NSWorkspace.shared.notificationCenter
        let distributed = DistributedNotificationCenter.default()
        let changes: [(NotificationCenter, Notification.Name, String, Bool)] = [
            (distributed, .init("com.apple.screenIsLocked"), "lock", true),
            (distributed, .init("com.apple.screenIsUnlocked"), "lock", false),
            (workspace, NSWorkspace.willSleepNotification, "sleep", true),
            (workspace, NSWorkspace.didWakeNotification, "sleep", false),
            (workspace, NSWorkspace.screensDidSleepNotification, "display", true),
            (workspace, NSWorkspace.screensDidWakeNotification, "display", false),
            (workspace, NSWorkspace.sessionDidResignActiveNotification, "switch", true),
            (workspace, NSWorkspace.sessionDidBecomeActiveNotification, "switch", false)
        ]
        for (center, name, reason, active) in changes {
            let observer = center.addObserver(forName: name, object: nil, queue: .main) { [weak self] _ in
                MainActor.assumeIsolated {
                    guard let self else { return }
                    notify(self.transition(reason, active: active))
                }
            }
            observations.append((center, observer))
        }
    }

    deinit {
        for (center, observer) in observations { center.removeObserver(observer) }
    }

    func transition(_ reason: String, active: Bool) -> String {
        if active { suspended.insert(reason) } else { suspended.remove(reason) }
        pause()
        return "0:0:-"
    }

    func pause(through id: Int? = nil) {
        if let id { sequence = max(sequence, id) }
        pending = ""
        part = -1
        acknowledged = -1
        previousRevision = -1
        deadline = .distantPast
    }

    func expire() {
        if Date() >= deadline { pending = ""; part = 0 }
    }

    func receive(_ value: String) -> String? {
        guard suspended.isEmpty else { return nil }
        func denied() -> String {
            pause()
            return "0:0:-"
        }
        guard eligible() else { return denied() }
        let fields = value.components(separatedBy: ":")
        guard fields.count == 5, let id = Int(fields[0]), let revision = Int(fields[1]),
              let index = Int(fields[2]), ["0","1"].contains(fields[3]) else { return nil }
        expire()
        if id > sequence && index == 0 {
            sequence = id
            if revision == -2 {
                pause()
                return nil
            }
            expected = revision
            deadline = Date().addingTimeInterval(3)
            pending = ""
            part = 0
        }
        guard id == sequence, index == part, expected == revision, part < 30,
              Date() < deadline, pending.utf8.count + fields[4].utf8.count <= 87384 else { return nil }
        pending += fields[4]
        part += 1
        guard fields[3] == "1" else { return nil }
        defer { pending = ""; part = -1 }
        // A reply can be lost as the phone loses focus. Only retry the last
        // observed revision, and still compare it with the current pasteboard.
        guard revision == -1 || revision >= 0 && (acknowledged == revision || previousRevision == revision)
            else { return nil }
        previousRevision = revision
        guard eligible() else { return denied() }
        let current = count()
        guard eligible() else { return denied() }
        var payload = ""
        if revision != -1 {
            if revision != current {
                if let text = read(), Self.safe(text) {
                    guard eligible() else { return denied() }
                    payload = count() == current ? Data(text.utf8).base64EncodedString() : "-"
                } else { payload = "-" }
            } else if !pending.isEmpty {
                guard let bytes = Data(base64Encoded: pending), let text = String(data: bytes, encoding: .utf8),
                      Self.safe(text) else { return nil }
                guard eligible() else { return denied() }
                guard count() == current else { return nil }
                guard eligible() else { return denied() }
                guard write(text), eligible() else { return denied() }
                acknowledged = count()
                guard eligible() else { return denied() }
                return "\(id):\(acknowledged):"
            }
        }
        guard eligible() else { return denied() }
        acknowledged = current
        return "\(id):\(current):\(payload)"
    }
}
