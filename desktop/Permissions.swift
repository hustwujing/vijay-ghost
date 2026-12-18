import AppKit

struct Permissions: Equatable {
    let screen: Bool
    let accessibility: Bool

    static func current() -> Self {
        Self(screen: CGPreflightScreenCaptureAccess(), accessibility: AXIsProcessTrusted())
    }

    func notice(fresh: Permissions?, control: Bool = true) -> String? {
        var missing = [String]()
        var restart = [String]()
        if !screen {
            if fresh?.screen == true { restart.append("录屏权限") }
            else { missing.append("录屏权限") }
        }
        if control && !accessibility {
            if fresh?.accessibility == true { restart.append("辅助功能权限") }
            else { missing.append("辅助功能权限") }
        }
        var text = [String]()
        if !missing.isEmpty {
            text.append("请从菜单栏点击「" + missing.joined(separator:"」和「") + "」并完成授权。")
        }
        if !restart.isEmpty {
            text.append(restart.joined(separator:"、") + "已更新，重启 Vijay Ghost Desktop 后生效。")
        }
        return text.isEmpty ? nil : text.joined(separator:"\n")
    }

    // Only a new process reporting access that the running app lacks warrants a restart.
    var code: Int32 { 10 + (screen ? 1 : 0) + (accessibility ? 2 : 0) }

    static func decode(_ code: Int32) -> Self? {
        guard (10...13).contains(code) else { return nil }
        return Self(screen: (code-10) & 1 != 0, accessibility: (code-10) & 2 != 0)
    }

    static func probe(_ complete: @escaping @MainActor (Permissions?) -> Void) {
        guard let executable = Bundle.main.executableURL else {
            Task { @MainActor in complete(nil) }
            return
        }
        let task = Process()
        task.executableURL = executable
        task.arguments = ["--permission-probe"]
        task.terminationHandler = { process in
            let value = process.terminationReason == .exit ? decode(process.terminationStatus) : nil
            Task { @MainActor in complete(value) }
        }
        do { try task.run() }
        catch { Task { @MainActor in complete(nil) } }
    }
}
