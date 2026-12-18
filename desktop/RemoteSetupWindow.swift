import AppKit

private final class SetupDocument: NSView {
    override var isFlipped: Bool { true }
}

extension ReadinessItem {
    var title: String {
        switch self {
        case .install: return "安装与签名"
        case .screen: return "屏幕录制"
        case .accessibility: return "辅助功能"
        case .password: return "连接密码"
        case .trustedKeychain: return "手机信任"
        case .loginItem: return "登录启动"
        case .runtime: return "WebRTC 运行环境"
        case .launcher: return "SSH 启动器"
        case .graphicalSession: return "图形会话"
        case .sessionLock: return "锁屏"
        case .display: return "显示器"
        case .lid: return "合盖"
        case .battery: return "供电"
        case .networkWake: return "网络唤醒"
        case .fileVault: return "FileVault"
        case .remoteLogin: return "远程登录"
        case .screenSharing: return "屏幕共享"
        case .vncRecovery: return "VNC 恢复"
        }
    }
}

struct SetupSummary {
    let ready: Bool
    let title: String
    let detail: String
    let environment: String

    init(_ rows: [ReadinessResult]) {
        let power = rows.first { $0.item == .battery }?.detail ?? "供电待检查"
        let display = rows.first { $0.item == .display }?.detail ?? "显示器待检查"
        environment = power + " · " + display
        let required = rows.filter { $0.severity == .required }
        let ok = !required.isEmpty && required.allSatisfy { $0.state == .pass }
        ready = ok
        let limited = rows.contains { $0.severity == .limit && $0.item != .vncRecovery && $0.state != .pass }
        title = !ok ? "需要完成设置" : limited ? "系统限制" : "远程连接已就绪"
        let recovery = rows.first { $0.item == .vncRecovery }?.state == .pass ? "可用" : "未验证"
        detail = "WebRTC 主通道" + (ok ? "就绪" : "待检查") + " · VNC 恢复" + recovery
    }
}

@MainActor final class RemoteSetupWindow: NSWindow {
    var route: ((ReadinessAction) -> Void)?
    var recheck: (() -> Void)?
    var complete: (() -> Void)?
    let retry = NSButton(title:"重新检查", target:nil, action:nil)
    let done = NSButton(title:"完成", target:nil, action:nil)
    private(set) var labels = [NSTextField]()
    private(set) var buttons = [NSButton]()
    private var actions = [ReadinessAction]()
    private let document = SetupDocument()
    private let scroll = NSScrollView()
    private let heading = NSTextField(labelWithString:"")

    init() {
        let height = min(640, (NSScreen.main?.visibleFrame.height ?? 680) - 40)
        super.init(contentRect:NSRect(x:0,y:0,width:680,height:height),
                   styleMask:[.titled,.closable,.miniaturizable], backing:.buffered, defer:false)
        title = "远程连接设置"
        isReleasedWhenClosed = false
        heading.frame = NSRect(x:22,y:height-36,width:640,height:24)
        heading.font = .systemFont(ofSize:16,weight:.semibold)
        let note = NSTextField(wrappingLabelWithString:"通过密码和设备验证的手机将自动加入信任列表，每次连接仍需验密。可在菜单栏「已信任手机」查看记录或撤销信任。仅查看无需辅助功能，控制需开启「允许手机申请控制」。")
        note.frame = NSRect(x:22,y:height-84,width:636,height:46)
        scroll.frame = NSRect(x:0,y:56,width:680,height:height-144)
        scroll.hasVerticalScroller = true
        scroll.drawsBackground = false
        scroll.documentView = document
        retry.frame = NSRect(x:16,y:12,width:120,height:32)
        done.frame = NSRect(x:560,y:12,width:100,height:32)
        retry.target = self
        retry.action = #selector(check)
        retry.keyEquivalent = "r"
        done.target = self
        done.action = #selector(finish)
        done.keyEquivalent = "\r"
        for view in [heading,note,scroll,retry,done] as [NSView] { contentView?.addSubview(view) }
        update([])
        center()
    }

    func checking() {
        heading.stringValue = "正在检查远程连接…"
        retry.isEnabled = false
        done.isEnabled = false
        buttons.forEach { $0.isEnabled = false }
    }

    func update(_ rows: [ReadinessResult]) {
        let summary = SetupSummary(rows)
        heading.stringValue = summary.title + "    " + summary.detail
        done.isEnabled = summary.ready
        retry.isEnabled = true
        labels.removeAll()
        buttons.removeAll()
        actions.removeAll()
        document.subviews = []
        var y: CGFloat = 8
        for (severity, name) in [(ReadinessSeverity.required,"必需"),(.recommended,"建议"),(.limit,"系统限制")] {
            let group = rows.filter { $0.severity == severity }
            guard !group.isEmpty else { continue }
            let section = NSTextField(labelWithString:name)
            section.font = .systemFont(ofSize:14,weight:.semibold)
            section.frame = NSRect(x:22,y:y,width:580,height:22)
            document.addSubview(section)
            y += 26
            for row in group {
                let state = row.state == .pass ? "通过" : row.state == .action ? "待处理" : "未确认"
                var text = "\(state) · \(row.item.title)    \(row.detail)"
                if row.item == .battery { text += "。MacBook 可使用电池连接，网络唤醒可能增加耗电。建议接入电源。" }
                if row.item == .fileVault && row.state != .pass { text += "。启用后重启需在本机解锁。" }
                let label = NSTextField(wrappingLabelWithString:text)
                label.textColor = row.state == .pass ? .labelColor : .systemOrange
                label.preferredMaxLayoutWidth = 492
                let height = max(30, label.fittingSize.height + 6)
                label.frame = NSRect(x:22,y:y+4,width:496,height:height)
                labels.append(label)
                document.addSubview(label)
                if row.action != .none {
                    let name: String
                    switch row.action {
                    case .password: name = "设置或授权"
                    case .trust: name = "授权钥匙串"
                    case .restart: name = "重启应用"
                    case .login: name = "设置登录项"
                    default: name = "打开设置"
                    }
                    let button = NSButton(title:name,target:self,action:#selector(openAction(_:)))
                    button.setAccessibilityLabel(row.item.title + "，" + name)
                    button.tag = actions.count
                    actions.append(row.action)
                    button.frame = NSRect(x:524,y:y,width:124,height:30)
                    buttons.append(button)
                    document.addSubview(button)
                }
                y += height + 6
            }
        }
        document.frame = NSRect(x:0,y:0,width:scroll.contentSize.width,height:y)
        recalculateKeyViewLoop()
    }

    @objc private func openAction(_ sender: NSButton) { route?(actions[sender.tag]) }
    @objc private func check() { recheck?() }
    @objc private func finish() {
        guard done.isEnabled else { return }
        complete?()
        close()
    }
}
