import AppKit

// A focused phone polls one request at a time. No timer or pasteboard observer on Mac.
final class DesktopClipboard {
    private let count: () -> Int
    private let read: () -> String?
    private let write: (String) -> Void
    private var sequence = 0, part = 0, expected = -1, acknowledged = -1
    private var pending = ""
    private var deadline = Date.distantPast

    init(count: @escaping () -> Int, read: @escaping () -> String?, write: @escaping (String) -> Void) {
        self.count = count
        self.read = read
        self.write = write
    }

    @MainActor static func system() -> DesktopClipboard {
        let board = NSPasteboard.general
        return DesktopClipboard(count: { board.changeCount }, read: {
            guard let items = board.pasteboardItems, items.count == 1,
                  items[0].types.allSatisfy({ [.string, NSPasteboard.PasteboardType("NSStringPboardType")].contains($0) })
            else { return nil }
            return items[0].string(forType: .string)
        }, write: { text in
            let item = NSPasteboardItem()
            guard item.setString(text, forType: .string) else { return }
            board.clearContents()
            board.writeObjects([item])
        })
    }

    static func safe(_ text: String) -> Bool {
        !text.isEmpty && text.utf8.count <= 65536 &&
        text.range(of: #"(?i)\x00|(?:content|file)://|^\s*[0-9]{4,8}\s*$|验证码|verification code|one.time (?:code|password)|otp\b|password|secret|token|private key|api[_ -]?key|sk-[a-z0-9_-]{8}|gh[pousr]_|github_pat_|AKIA|Bearer |https?://[^/\s]*@|[?&](?:key|auth|code|signature)="#,
                   options: .regularExpression) == nil
    }

    func pause() {
        pending = ""
        part = -1
        acknowledged = -1
        deadline = .distantPast
    }

    func expire() {
        if Date() >= deadline { pending = ""; part = 0 }
    }

    func receive(_ value: String) -> String? {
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
        guard revision == -1 || revision >= 0 && acknowledged == revision else { return nil }
        let current = count()
        var payload = ""
        if revision != -1 {
            if revision != current {
                if let text = read(), Self.safe(text), count() == current {
                    payload = Data(text.utf8).base64EncodedString()
                } else { payload = "-" }
            } else if !pending.isEmpty {
                guard let bytes = Data(base64Encoded: pending), let text = String(data: bytes, encoding: .utf8),
                      Self.safe(text), count() == current else { return nil }
                write(text)
                acknowledged = count()
                return "\(id):\(acknowledged):"
            }
        }
        acknowledged = current
        return "\(id):\(current):\(payload)"
    }
}
