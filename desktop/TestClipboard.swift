import Foundation
@main struct TestClipboard {
    static func main() {
        let full = String(repeating: "é", count: 32768)
        precondition(DesktopClipboard.safe(full))
        precondition(!DesktopClipboard.safe(full + "x"))
        precondition(!DesktopClipboard.safe("验证码 687231"))
        precondition(DesktopClipboard.safe("port = 8080\nhttps://example.org"))
        precondition(!DesktopClipboard.safe("https://example.org?token=abcdef"))
        precondition(!DesktopClipboard.safe("mailto:person@example.org"))
        precondition(!DesktopClipboard.safe("https://example.org"))
        var revision = 1
        var text = "before"
        let board = DesktopClipboard(count: { revision }, read: { text }, write: { text = $0; revision += 1 })
        precondition(board.receive("1:-1:0:1:") == "1:1:")
        precondition(board.receive("2:1:0:1:") == "2:1:")
        revision += 1
        text = "你好"
        precondition(board.receive("3:1:0:1:YQ==") == "3:2:5L2g5aW9")
        precondition(text == "你好")
        precondition(board.receive("4:2:0:1:YQ==") == "4:3:")
        precondition(text == "a")
        precondition(board.receive("4:3:0:1:Yg==") == nil)
        let encoded = Array(Data(full.utf8).base64EncodedString())
        for offset in stride(from: 0, to: encoded.count, by: 3000) {
            let end = min(offset + 3000, encoded.count)
            let last = end == encoded.count
            let part = String(encoded[offset..<end])
            let result = board.receive("5:3:\(offset/3000):\(last ? 1 : 0):\(part)")
            precondition(result == (last ? "5:4:" : nil))
        }
        precondition(text == full)
        precondition(board.receive("6:4:0:0:YQ") == nil)
        precondition(board.receive("7:-2:0:1:") == nil)
        precondition(board.receive("8:4:0:1:YQ==") == nil)
        precondition(board.receive("9:-1:0:1:") == "9:4:")
        precondition(board.receive("6:4:1:1:==") == nil)
        precondition(board.receive("10:4:0:0:YQ") == nil)
        precondition(board.transition("lock", active: true) == "0:0:-")
        precondition(board.receive("10:4:1:1:==") == nil)
        precondition(board.receive("11:-1:0:1:") == nil)
        precondition(board.transition("sleep", active: true) == "0:0:-")
        precondition(board.transition("lock", active: false) == "0:0:-")
        precondition(board.receive("12:-1:0:1:") == nil)
        precondition(board.transition("sleep", active: false) == "0:0:-")
        precondition(board.receive("13:4:0:1:YQ==") == nil)
        precondition(board.receive("14:-1:0:1:") == "14:4:")
        precondition(text == full)
    }
}
