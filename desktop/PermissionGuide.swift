import AppKit

@MainActor final class PermissionGuide: NSWindow {
    var screenAction: (() -> Void)?
    var inputAction: (() -> Void)?
    var restartAction: (() -> Void)?
    private let screenButton = NSButton()
    private let inputButton = NSButton()
    private let done = NSButton()
    private let screenStatus = NSTextField(labelWithString:"")
    private let inputStatus = NSTextField(labelWithString:"")
    private let restartButton = NSButton()
    private let hint = NSTextField(wrappingLabelWithString:"")

    init() {
        super.init(contentRect:NSRect(x:0,y:0,width:500,height:432),
                   styleMask:[.titled,.closable,.miniaturizable], backing:.buffered, defer:false)
        isReleasedWhenClosed = false
        title = "Vijay Ghost Desktop"
        titlebarAppearsTransparent = true
        titleVisibility = .hidden
        center()
        let icon = NSImageView(frame:NSRect(x:24,y:338,width:66,height:66))
        icon.image = NSApp.applicationIconImage
        contentView?.addSubview(icon)
        label("设置远程桌面", x:102, y:370, size:22, weight:.bold)
        label("每次共享都需要你在 Mac 上确认。", x:102, y:344, size:13)
        row(262, "录屏权限", "让手机查看主屏幕，不采集声音。",screenButton,screenStatus,#selector(openScreenPane))
        row(174, "辅助功能权限 · 可选", "允许键鼠操作。仅查看时可以跳过。",inputButton,inputStatus,#selector(input))
        hint.frame = NSRect(x:30,y:71,width:440,height:62)
        hint.font = .systemFont(ofSize:13)
        hint.textColor = .secondaryLabelColor
        contentView?.addSubview(hint)
        button(restartButton, "重新启动", .init(x:24,y:22,width:118,height:36), #selector(relaunch))
        button(done, "稍后设置", .init(x:350,y:22,width:126,height:36), #selector(finish))
        done.keyEquivalent = "\r"
    }

    private func label(_ value:String, x:CGFloat, y:CGFloat, size:CGFloat, weight:NSFont.Weight = .regular) {
        let text = NSTextField(labelWithString:value)
        text.font = .systemFont(ofSize:size, weight:weight)
        text.textColor = weight == .regular ? .secondaryLabelColor : .labelColor
        text.frame = NSRect(x:x,y:y,width:300,height:size+6)
        contentView?.addSubview(text)
    }

    private func button(_ b:NSButton,_ name:String,_ frame:NSRect,_ action:Selector) {
        b.title = name
        b.bezelStyle = .rounded
        b.frame = frame
        b.target = self
        b.action = action
        contentView?.addSubview(b)
    }

    private func row(_ y:CGFloat,_ name:String,_ info:String,_ b:NSButton,_ status:NSTextField,_ action:Selector) {
        let box = NSBox(frame:NSRect(x:24,y:y-22,width:452,height:80))
        box.boxType = .custom
        box.cornerRadius = 12
        box.borderWidth = 1
        box.borderColor = .separatorColor
        box.fillColor = .controlBackgroundColor
        contentView?.addSubview(box)
        label(name,x:42,y:y+17,size:14,weight:.semibold)
        label(info,x:42,y:y-6,size:12)
        status.frame = NSRect(x:340,y:y+25,width:120,height:18)
        status.alignment = .center
        status.font = .systemFont(ofSize:12,weight:.medium)
        contentView?.addSubview(status)
        button(b,"打开设置",NSRect(x:344,y:y-12,width:112,height:32),action)
        b.setAccessibilityLabel("打开" + name + "设置")
    }

    func update(_ current:Permissions, fresh:Permissions?, active:Bool) {
        func set(_ text:NSTextField, _ granted:Bool,_ updated:Bool) {
            text.stringValue = granted ? "已授权" : (updated ? "待重启" : "未授权")
            text.textColor = granted ? .systemGreen : .systemOrange
        }
        set(screenStatus,current.screen,fresh?.screen == true)
        set(inputStatus,current.accessibility,fresh?.accessibility == true)
        let restart = (!current.screen && fresh?.screen == true) || (!current.accessibility && fresh?.accessibility == true)
        restartButton.isHidden = !restart
        restartButton.isEnabled = !active
        done.title = current.screen ? "完成" : "稍后设置"
        if restart {
            hint.stringValue = active ? "请先结束共享，再重新启动应用。" : "系统权限已更新，请重新启动应用以生效。"
        } else if !current.screen {
            hint.stringValue = "在系统设置中打开 Vijay Ghost Desktop 的开关。如果列表中没有应用，请点「＋」添加。稍后也可以从菜单栏的「远程连接设置」返回这里。"
        } else {
            hint.stringValue = "现在可以从手机发起只读共享。需要控制时，请授予辅助功能权限，并在 Mac 菜单栏开启「允许手机申请控制」。"
        }
    }

    @objc private func openScreenPane() { screenAction?() }
    @objc private func input() { inputAction?() }
    @objc private func relaunch() { restartAction?() }
    @objc private func finish() { performClose(nil) }
    override func close() {
        UserDefaults.standard.set(true,forKey:"permissionGuideDismissed")
        super.close()
    }
}
