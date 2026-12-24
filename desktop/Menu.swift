import AppKit
import CryptoKit
import SwiftUI
import ServiceManagement
import LocalAuthentication
import CoreServices
import ScreenCaptureKit
import UserNotifications

@main @MainActor final class Desktop: NSObject, NSApplicationDelegate, NSMenuDelegate {
    private let item = NSStatusBar.system.statusItem(withLength: NSStatusItem.variableLength)
    private let menu = NSMenu()
    private let diagnostics = DesktopDiagnosticsMenu(store: .shared)
    private let status = NSTextField(labelWithString: "")
    private let environment = NSTextField(labelWithString:"")
    private let detail = NSTextField(labelWithString: "")
    private var refreshTimer: Timer?
    private var rendered: [ObjectIdentifier: Indicator] = [:]
    private struct DesktopRelease: Decodable {
        let version: String
        let build: Int
    }
    private let runningBuild = Bundle.main.object(forInfoDictionaryKey:"CFBundleVersion") as? String
    private let runningVersion = Bundle.main.object(forInfoDictionaryKey:"CFBundleShortVersionString") as? String ?? ""
    private var lastUpdateCheck = Date.distantPast
    private var checkingUpdate = false
    private var updateSummary="未检查"
    private var installingUpdate = false
    private var updateItem = NSMenuItem()
    private var restartItem = NSMenuItem()
    private var cancelControlItem = NSMenuItem()
    private var fresh: Permissions?
    private var probing = false
    private var lastProbe = Date.distantPast
    private var guide: RemoteSetupWindow?
    private var summary = SetupSummary([])
    private var checkingSetup = false
    private var watchUntil = Date.distantPast
    private var forgetItem = NSMenuItem()
    private let manager = DeviceManagerModel()
    private var managementWindow: NSWindow?
    private let keychain = DesktopKeychainAccess()
    private var trustItem = NSMenuItem()
    private var trusted: [TrustedPhone] { keychain.trusted }
    private var soundItem = NSMenuItem()
    private var connectionsItem = NSMenuItem()
    private var historyItem = NSMenuItem()
    private var history: [String] {
        get { UserDefaults.standard.stringArray(forKey:"desktopHistory") ?? [] }
        set { UserDefaults.standard.set(Array(newValue.prefix(50)),forKey:"desktopHistory") }
    }
    private var passwordItem = NSMenuItem()
    private var resetItem = NSMenuItem()
    private var hasPassword = false
    private var keychainBlocked: Bool { keychain.passwordBlocked || keychain.trustAction != nil }
    private var passwordOnlyItem = NSMenuItem()
    private var passwordOnly:Bool {
        TrustedPhoneStore.skipsEnrollment(developmentPreference: UserDefaults.standard.bool(forKey:"developmentPasswordOnly"))
    }
    private var editingPassword = false
    private var attempts = 0
    private var cooldown = Date.distantPast
    private var launchItem = NSMenuItem()
    private var controlItem = NSMenuItem()
    private var disconnectItem = NSMenuItem()
    private var screenItem = NSMenuItem()
    private var inputItem = NSMenuItem()
    private let sessions = Sessions()
    private let hub = CaptureHub()
    private var curtain: PrivacyCurtain?
    private var grantingCurtain = false
    private var curtainItem = NSMenuItem()
    private var active:Bool { !sessions.all.isEmpty || curtain?.active == true }
    private var allowControl: Bool {
        get { UserDefaults.standard.bool(forKey: "acceptControlRequests") }
        set { UserDefaults.standard.set(newValue, forKey: "acceptControlRequests") }
    }

    private static func explainKeychain(_ items: String, retry: Bool = false) -> Bool {
        let dialog = NSAlert()
        dialog.alertStyle = .warning
        dialog.messageText = retry ? "仍需为钥匙串选择「始终允许」" : "在钥匙串中选择「始终允许」"
        dialog.informativeText = """
        请核对系统弹窗里的应用名称为 Vijay Ghost Desktop，再逐项选择「始终允许」。

        只点「允许」仅本次有效。下次远程连接或升级复查时仍需在 Mac 上操作。
        """
        let itemLabel = NSTextField(wrappingLabelWithString: "待授权项目  \(items)")
        itemLabel.font = .systemFont(ofSize: 13, weight: .medium)
        itemLabel.textColor = .labelColor
        itemLabel.preferredMaxLayoutWidth = 300
        itemLabel.frame = NSRect(origin: .zero, size: itemLabel.fittingSize)
        dialog.accessoryView = itemLabel
        dialog.addButton(withTitle: retry ? "重新授权" : "继续授权")
        dialog.addButton(withTitle: "取消")
        return dialog.runModal() == .alertFirstButtonReturn
    }

    static func main() {
        if CommandLine.arguments.contains("--desktop-probe") {
            signal(SIGPIPE, SIG_IGN)
            DesktopProbeDelegate.run(arguments: CommandLine.arguments)
            return
        }
        if CommandLine.arguments.contains("--permission-probe") { exit(Permissions.current().code) }
        if CommandLine.arguments.contains("--authorize-upgrade") {
            let app = NSApplication.shared
            app.setActivationPolicy(.accessory)
            app.activate(ignoringOtherApps: true)
            let password = (try? ConnectionPassword.load(interactive:false)) == nil
            let trust = (try? TrustedPhoneStore.open(interactive:false)) == nil
            var items = [String]()
            if password { items.append("连接密码") }
            if trust { items.append("已信任手机") }
            let retry = CommandLine.arguments.contains("--retry-keychain")
            guard items.isEmpty || explainKeychain(items.joined(separator:"、"), retry:retry) else { exit(1) }
            do {
                if password { guard try ConnectionPassword.load(interactive:true) != nil else { exit(1) } }
                if trust { _ = try TrustedPhoneStore.open(interactive:true) }
                print("authorized")
                exit(0)
            } catch { exit(1) }
        }
        signal(SIGPIPE, SIG_IGN)
        if CommandLine.arguments.contains("--readiness-json") {
            Task {
                let results = await DesktopReadinessService(control: !CommandLine.arguments.contains("--view")).checkAll()
                guard let output = try? JSONEncoder().encode(results) else { exit(1) }
                print(String(decoding: output, as: UTF8.self))
                exit(0)
            }
            dispatchMain()
        }
        let app = NSApplication.shared
        let delegate = Desktop()
        app.delegate = delegate
        app.setActivationPolicy(.accessory)
        withExtendedLifetime(delegate) { app.run() }
    }

    func applicationDidFinishLaunching(_ notification: Notification) {
        let checking = CommandLine.arguments.contains("--check")
        if !checking {
            DesktopLogStore.shared.startMaintenance()
            let permissions = Permissions.current()
            DesktopSessionLog.startup(store: .shared, screen: permissions.screen,
                                      accessibility: permissions.accessibility, control: allowControl)
        }
        let image = NSImage(named: "MenuGhost")!
        image.isTemplate = true
        image.size = NSSize(width: 19, height: 19)
        item.button?.image = image
        item.button?.imagePosition = .imageLeading
        menu.delegate = self
        menu.autoenablesItems = false
        let header = NSView(frame: NSRect(x:0,y:0,width:398,height:110))
        let icon = NSImageView(frame: NSRect(x:14,y:31,width:48,height:48))
        icon.image = NSApp.applicationIconImage
        header.addSubview(icon)
        let title = NSTextField(labelWithString:"Vijay Ghost Desktop")
        title.font = .systemFont(ofSize:14, weight:.semibold)
        title.frame = NSRect(x:72,y:79,width:318,height:20)
        status.font = .systemFont(ofSize:13, weight:.medium)
        status.frame = NSRect(x:72,y:56,width:318,height:20)
        detail.font = .monospacedDigitSystemFont(ofSize:11, weight:.regular)
        detail.textColor = .secondaryLabelColor
        detail.frame = NSRect(x:72,y:35,width:318,height:18)
        environment.frame = NSRect(x:72,y:13,width:318,height:18)
        environment.font = detail.font
        environment.textColor = .secondaryLabelColor
        for label in [title,status,detail,environment] {
            label.lineBreakMode = .byTruncatingTail
            header.addSubview(label)
        }
        let first = NSMenuItem()
        first.view = header
        menu.addItem(first)
        soundItem = add("共享系统声音", "speaker.wave.2", #selector(toggleSound))
        connectionsItem = add("当前连接", "display.2", #selector(refreshLists))
        curtainItem = add("本机隐私遮罩…", "eye.slash", #selector(toggleCurtain))
        hub.curtainReset = { [weak self] in self?.curtain?.end("display") }
        disconnectItem = add("断开全部连接", "stop.circle", #selector(disconnect))
        menu.addItem(.separator())
        #if VG_LOCAL_DEVELOPMENT
        passwordOnlyItem = add("仅密码验证 · 开发版","key.viewfinder",#selector(togglePasswordOnly))
        #endif
        passwordItem = add("设置连接密码…","key",#selector(setPassword))
        resetItem = add("忘记连接密码…","lock.rotation",#selector(resetPassword))
        controlItem = add("允许手机申请控制", "cursorarrow.click", #selector(toggleControl))
        cancelControlItem = add("关闭控制请求", "xmark.circle", #selector(cancelControl))
        trustItem = add("授权读取已信任手机…","lock",#selector(authorizeTrust))
        forgetItem = add("已信任手机…","iphone",#selector(showPhones))
        historyItem = add("连接记录…","clock",#selector(showHistory))
        if !checking {
            _ = try? keychain.openTrust()
            hasPassword = (try? keychain.loadPassword()) != nil
        }
        launchItem = add("登录时自动启动", "power", #selector(toggleLogin))
        menu.addItem(.separator())
        screenItem = add("录屏权限", "display", #selector(screenSettings))
        inputItem = add("辅助功能权限", "keyboard", #selector(inputSettings))
        add("检查文件访问…", "folder.badge.questionmark", #selector(checkFileAccess(_:)))
        add("远程连接设置…", "questionmark.circle", #selector(showGuide))
        restartItem = add("重新启动以应用权限", "arrow.clockwise", #selector(restart))
        menu.addItem(.separator())
        diagnostics.install(in: menu)
        updateItem = add("检查更新…", "arrow.down.circle", #selector(checkUpdates))
        menu.addItem(.separator())
        add("退出 Vijay Ghost Desktop", "power.circle", #selector(quit)).keyEquivalent = "q"
        item.menu = menu
        refresh()
        refreshLists()
        NSWorkspace.shared.notificationCenter.addObserver(self, selector:#selector(systemChanged),
            name:NSWorkspace.didActivateApplicationNotification, object:nil)
        NSWorkspace.shared.notificationCenter.addObserver(self, selector:#selector(systemChanged),
            name:NSWorkspace.didWakeNotification, object:nil)
        let timer = Timer(timeInterval:1, repeats:true) { [weak self] _ in
            Task { @MainActor in
                guard let self, self.menuVisible || self.guide?.isVisible == true || self.active || self.watchUntil > Date() else { return }
                self.hub.reconfigureIfNeeded()
                self.refresh()
                if self.menuVisible || self.guide?.isVisible == true || self.watchUntil > Date() { self.verifyFreshPermissions() }
            }
        }
        RunLoop.main.add(timer, forMode:.common)
        refreshTimer = timer
        if checking {
            for _ in 0..<4 { refresh() }
            for enabled in [false,true] {
                for screen in [false,true] {
                    for ax in [false,true] {
                        let result = Indicator.control(requested:enabled, screen:screen, accessibility:ax)
                        precondition((result == .enabled) == (enabled && screen && ax))
                    }
                }
            }
            precondition(Indicator.login(.requiresApproval) == .pending)
            precondition(Indicator.login(.enabled) == .enabled)
            print("screen=\(CGPreflightScreenCaptureAccess()) accessibility=\(AXIsProcessTrusted()) login=\(SMAppService.mainApp.status.rawValue) requested=\(allowControl)")
            for entry in [controlItem, launchItem, screenItem, inputItem] {
                precondition(entry.title.filter { $0 == "●" }.count == 1)
                print(entry.title.replacingOccurrences(of:"\u{fffc}", with:" "))
            }
            print("passwordOnly=\(passwordOnly) keychain=unchecked")
            print(detail.stringValue)
            NSApp.terminate(nil)
            return
        }
        discoverUpdate(manual: false)
        if !UserDefaults.standard.bool(forKey:"remoteSetupCompleted") && !active {
            showGuide()
        }
    }

    @objc private func showGuide() {
        if guide == nil {
            let panel = RemoteSetupWindow()
            panel.route = { [weak self] action in self?.performSetup(action) }
            panel.recheck = { [weak self] in self?.checkSetup() }
            panel.complete = { UserDefaults.standard.set(true, forKey:"remoteSetupCompleted") }
            guide = panel
        }
        checkSetup()
        NSApp.activate(ignoringOtherApps:true)
        guide?.makeKeyAndOrderFront(nil)
    }

    private func checkSetup() {
        guide?.checking()
        summary = SetupSummary([])
        guard !checkingSetup else { return }
        checkingSetup = true
        Task {
            let control = allowControl
            let rows = await DesktopReadinessService(control:control).checkAll()
            checkingSetup = false
            guard control == allowControl else { checkSetup(); return }
            summary = SetupSummary(rows)
            guide?.update(rows)
            refresh()
        }
    }

    private func performSetup(_ action: ReadinessAction) {
        guard !installingUpdate else { return }
        switch action {
        case .screen: screenSettings()
        case .accessibility: inputSettings()
        case .password: setPassword()
        case .trust:
            _ = try? keychain.openTrust()
            authorizeTrust()
        case .restart: restart()
        case .login:
            if SMAppService.mainApp.status == .notRegistered {
                do { try SMAppService.mainApp.register() }
                catch { action.openSettings() }
            }
            else { action.openSettings() }
        case .battery,.energy,.sharing: action.openSettings()
        case .none: break
        }
    }

    @discardableResult private func add(_ name:String, _ symbol:String, _ action:Selector) -> NSMenuItem {
        let entry = NSMenuItem(title:name, action:action, keyEquivalent:"")
        entry.identifier = NSUserInterfaceItemIdentifier(name)
        entry.target = self
        entry.image = NSImage(systemSymbolName:symbol, accessibilityDescription:nil)
        menu.addItem(entry)
        return entry
    }

    func applicationShouldHandleReopen(_ sender: NSApplication, hasVisibleWindows flag: Bool) -> Bool {
        item.button?.performClick(nil)
        return false
    }

    func menuNeedsUpdate(_ menu:NSMenu) { refresh(); refreshLists() }

    private var menuVisible = false
    func menuWillOpen(_ menu:NSMenu) {
        menuVisible = true
        if !active && Date().timeIntervalSince(lastUpdateCheck) > 300 { discoverUpdate(manual:false) }
        checkSetup()
        refresh()
        verifyFreshPermissions()
    }
    func menuDidClose(_ menu:NSMenu) { menuVisible = false }
    @objc private func systemChanged(_ note: Notification) {
        refresh()
        if watchUntil > Date() { verifyFreshPermissions() }
    }

    private func verifyFreshPermissions() {
        let current = Permissions.current()
        guard !probing, !current.screen || !current.accessibility,
              Date().timeIntervalSince(lastProbe) >= 3 else { return }
        lastProbe = Date()
        probing = true
        Permissions.probe { [weak self] result in
            guard let self else { return }
            self.probing = false
            self.fresh = result
            self.refresh()
        }
    }

    private enum Indicator {
        case enabled, disabled, authorized, missing, pending, unavailable, blocked, manual, notFound, restart

        var label: String {
            switch self {
            case .enabled: return "已开启"
            case .disabled: return "已关闭"
            case .authorized: return "已授权"
            case .missing: return "未授权"
            case .pending: return "待批准"
            case .unavailable: return "未确认"
            case .blocked: return "未生效"
            case .manual: return "已添加"
            case .notFound: return "未找到"
            case .restart: return "待重启"
            }
        }

        var color: NSColor {
            switch self {
            case .enabled, .authorized, .manual: return .systemGreen
            case .disabled: return .secondaryLabelColor
            default: return .systemOrange
            }
        }

        // SMAppService does not own login items added manually in System Settings.
        // Only consult the session login list if the service itself is absent.
        private static func manuallyAdded() -> Bool? {
            guard let list = LSSharedFileListCreate(nil, kLSSharedFileListSessionLoginItems.takeUnretainedValue(), nil)?.takeRetainedValue(),
                  let items = LSSharedFileListCopySnapshot(list,nil)?.takeRetainedValue() as? [LSSharedFileListItem] else { return nil }
            let bundle = Bundle.main.bundleURL.standardizedFileURL
            let flags = UInt32(kLSSharedFileListNoUserInteraction | kLSSharedFileListDoNotMountVolumes)
            for entry in items {
                guard let url = LSSharedFileListItemCopyResolvedURL(entry,flags,nil)?.takeRetainedValue() as URL? else { continue }
                if url.standardizedFileURL == bundle { return true }
            }
            return false
        }

        static func login(_ state: SMAppService.Status) -> Self {
            switch state {
            case .enabled: return .enabled
            case .requiresApproval: return .pending
            case .notRegistered, .notFound:
                guard let added = manuallyAdded() else { return .unavailable }
                if added { return .manual }
                return state == .notRegistered ? .disabled : .notFound
            @unknown default: return .unavailable
            }
        }

        static func control(requested: Bool, screen: Bool, accessibility: Bool) -> Self {
            guard requested else { return .disabled }
            return screen && accessibility ? .enabled : .blocked
        }
    }

    // Preserve native menu navigation, hit targets and keyboard activation.
    private func show(_ entry: NSMenuItem, _ state: Indicator, hint: String) {
        let key = ObjectIdentifier(entry)
        guard rendered[key] != state, let label = entry.identifier?.rawValue else { return }
        rendered[key] = state
        let text = NSMutableAttributedString(string:label, attributes:[.font:NSFont.menuFont(ofSize:13)])
        let spacer = NSTextAttachment()
        spacer.bounds = NSRect(x:0, y:0, width:max(12, 192 - text.size().width), height:1)
        spacer.image = NSImage(size:spacer.bounds.size)
        text.append(NSAttributedString(attachment:spacer))
        text.append(NSAttributedString(string:"●  " + state.label, attributes:[
            .font:NSFont.systemFont(ofSize:12,weight:.semibold), .foregroundColor:state.color
        ]))
        entry.attributedTitle = text
        entry.setAccessibilityLabel(label + "，" + state.label)
        entry.toolTip = hint
    }

    private var soundPeer: DesktopSession? {
        guard let id = sessions.controller, let peer = sessions.all[id],
              sessions.acceptsInput(peer), allowControl, AXIsProcessTrusted(),
              CGPreflightScreenCaptureAccess(), hub.inputBounds(for: peer) != nil else { return nil }
        return peer
    }

    private var curtainPeer: DesktopSession? {
        guard sessions.all.count == 1, let peer = soundPeer, peer.sound.invalidate == nil,
              peer.phone != nil, hub.curtainSource(for: peer)?.screen.captureStream != nil else { return nil }
        return peer
    }

    private func permission(_ peer: DesktopSession) -> TrustedPhoneRecord? {
        guard !passwordOnly, let phone = peer.phone, phone.control else { return nil }
        return keychain.records.first { $0.phone == phone }
    }

    private func reportCurtain(_ peer: DesktopSession, _ reason: String) {
        let allowed = curtainPeer === peer && permission(peer)?.curtainAllowed == true
        let result = !allowed && (reason == "status" || curtain?.status == "on") ? "unauthorized" : reason
        hub.reportCurtain(curtain?.status ?? "off", result, to: peer)
    }

    private func requestCurtain(_ peer: DesktopSession, _ value: String?) {
        curtain?.check()
        guard sessions.acceptsInput(peer) else {
            hub.reportCurtain("unknown", "unauthorized", to: peer)
            return
        }
        if value == "status" { reportCurtain(peer, "status"); return }
        guard curtainPeer === peer, permission(peer)?.curtainAllowed == true else {
            reportCurtain(peer, "unauthorized")
            return
        }
        guard !grantingCurtain, curtain?.paused != true else { reportCurtain(peer, "denied"); return }
        switch value {
        case "on" where curtain?.active != true: beginCurtain(peer, remote: true)
        case "off" where curtain?.active == true: curtain?.end("phone")
        case "on", "off": reportCurtain(peer, "status")
        default: reportCurtain(peer, "denied")
        }
    }

    private weak var curtainConfirmation: NSButton?

    @objc private func confirmLocalCurtain(_ sender: NSButton) {
        guard sender === curtainConfirmation, sender.window === NSApp.modalWindow else { return }
        guard PrivacyCurtain.localClick else {
            sender.title = "请用本机鼠标点击"
            return
        }
        NSApp.stopModal(withCode: .OK)
    }

    @objc private func toggleCurtain() {
        guard !grantingCurtain, curtainConfirmation == nil else { return }
        if curtain?.active == true { curtain?.reveal(); return }
        guard let peer = curtainPeer else { return }
        // AppKit can dispatch a status menu command after the mouse event.
        // Require a fresh local button click if its origin is ambiguous.
        if !PrivacyCurtain.localClick {
            let dialog = NSAlert()
            dialog.messageText = "开启本机隐私遮罩"
            dialog.informativeText = "请用这台 Mac 的鼠标点击下方按钮，再完成系统身份验证。"
            let button = NSButton(title: "在本机继续验证", target: self, action: #selector(confirmLocalCurtain(_:)))
            button.frame = NSRect(x: 0, y: 0, width: 240, height: 32)
            dialog.accessoryView = button
            dialog.addButton(withTitle: "取消").keyEquivalent = "\u{1b}"
            curtainConfirmation = button
            NSApp.activate(ignoringOtherApps: true)
            let result = dialog.runModal()
            curtainConfirmation = nil
            guard result == .OK, !grantingCurtain, curtainPeer === peer,
                  curtain?.available != false else { return }
        }
        beginCurtain(peer, remote: false)
    }

    private func beginCurtain(_ peer: DesktopSession, remote: Bool) {
        peer.checkedAutoCurtain = true
        guard curtain?.available != false, let source = hub.curtainSource(for: peer),
              let stream = source.screen.captureStream,
              let screen = NSScreen.screens.first(where: {
                  ($0.deviceDescription[NSDeviceDescriptionKey("NSScreenNumber")] as? NSNumber)?.uint32Value == source.display
              }) else { reportCurtain(peer, "failed"); return }
        if curtain == nil { curtain = PrivacyCurtain() }
        curtain?.changed = { [weak self, weak peer] reason in
            guard let self, let peer else { return }
            self.reportCurtain(peer, reason)
        }
        curtain?.releaseInput = { [weak peer] in peer?.inputDevice.release() }
        if !remote { peer.inputDevice.release() }
        curtain?.begin(screen: screen, id: source.display, stream: stream, phone: peer.phone?.code ?? "", remote: remote,
            valid: { [weak self, weak peer] in
                guard let self, let peer, self.curtainPeer === peer else { return false }
                return self.hub.curtainSource(for: peer)?.screen === source.screen
            }, stop: { [weak peer] in peer?.stop() })
    }

    @objc private func toggleSound() {
        guard curtain?.paused != true else { return }
        guard let peer = soundPeer, let token = peer.sound.token,
              soundItem.representedObject as? String == peer.id.uuidString + token else { return }
        if peer.sound.active {
            peer.sound.check(false)
            refresh()
            return
        }
        guard peer.sound.invalidate == nil else { return }
        let context = LAContext()
        peer.sound.invalidate = { context.invalidate() }
        peer.inputDevice.release()
        Task {
            let reason = "仅本次向手机 \(peer.phone?.code ?? "") 共享 Mac 系统声音（包括其他应用的声音）"
            let approved = try? await context.evaluatePolicy(.deviceOwnerAuthentication, localizedReason: reason)
            guard peer.sound.token == token else { return }
            peer.sound.invalidate = nil
            if approved == true, soundPeer === peer {
                hub.approveSound(peer, token: token, eligible: true)
            } else {
                peer.sound.check(false)
            }
            refresh()
        }
    }

    private func refresh() {
        curtain?.check()
        if let peer = curtainPeer, !peer.checkedAutoCurtain, !grantingCurtain {
            peer.checkedAutoCurtain = true
            if permission(peer)?.automatic == true { beginCurtain(peer, remote: true) }
            else { reportCurtain(peer, "status") }
        }
        curtainItem.title = curtain?.active == true ? "退出本机隐私遮罩" : "本机隐私遮罩…"
        if curtain?.failed == true { curtainItem.title = "遮罩不可用 · 未遮挡桌面" }
        curtainItem.isEnabled = curtain?.active == true || (curtain?.available != false && curtainPeer != nil)
        diagnostics.refresh()
        let permissions = Permissions.current()
        let ready = permissions.screen
        let trusted = permissions.accessibility
        if ready && trusted { fresh = nil }
        let screenRestart = !ready && fresh?.screen == true
        let inputRestart = !trusted && fresh?.accessibility == true
        restartItem.isHidden = !screenRestart && !inputRestart
        updateItem.isEnabled = !checkingUpdate && !installingUpdate && !active && !editingPassword
        restartItem.isEnabled = !active && !installingUpdate

        cancelControlItem.isHidden = !allowControl || (ready && trusted)
        let login = Indicator.login(SMAppService.mainApp.status)
        let controlState = Indicator.control(requested:allowControl, screen:ready, accessibility:trusted)
        let live = sessions.all.values.filter { $0.connected && !$0.stopping }
        for peer in live where peer.control && !allowControl { peer.stop() }
        soundItem.isHidden = true
        for peer in live where peer.sound.token != nil {
            peer.sound.check(ready && trusted && soundPeer === peer)
            if let token = peer.sound.token {
                soundItem.isHidden = false
                soundItem.representedObject = peer.id.uuidString + token
                soundItem.title = (peer.sound.active ? "停止共享系统声音 · " : "允许本次共享系统声音 · ") + (peer.phone?.code ?? "")
                soundItem.isEnabled = peer.sound.invalidate == nil
            }
        }
        let hasController = live.contains(where: { $0.control })
        environment.stringValue = summary.environment
        if active {
            let waiting = sessions.all.count - live.count
            status.stringValue = "已连接 " + String(live.count) + " 台" + (waiting > 0 ? " · 连接中 " + String(waiting) : "")
            if live.isEmpty {
                detail.stringValue = sessions.all.values.first?.status ?? "准备中"
            } else {
                let rate = live.reduce(0.0) { $0 + $1.rate }
                let latency = live.map { $0.latency }.max() ?? -1
                let delay = latency >= 0 ? String(format:"%.0f ms",latency) : "测量中"
                detail.stringValue = String(format:"↑ %.0f kbps  ·  ", rate) + (live.count > 1 ? "最高 " : "") + delay
            }
            status.stringValue += " · " + summary.title
            detail.stringValue = summary.detail + " · " + detail.stringValue
            status.textColor = .labelColor
        }
        #if VG_LOCAL_DEVELOPMENT
        show(passwordOnlyItem, passwordOnly ? .enabled : .disabled, hint:"仍需通过 SSH 和每次连接密码验证，不再要求配对确认。")
        passwordOnlyItem.isEnabled = !installingUpdate && !active && !editingPassword
        #endif
        passwordItem.title = keychain.passwordBlocked ? "授权读取连接密码…" : hasPassword ? "修改连接密码…" : "设置连接密码…"
        resetItem.isHidden = !hasPassword
        passwordItem.isEnabled = !installingUpdate && !active && !editingPassword
        resetItem.isEnabled = !installingUpdate && !active && !editingPassword
        connectionsItem.title = "当前连接 · " + String(live.count) + " 台在线"
        refreshLive()
        trustItem.isHidden = keychain.trustAction == nil
        if let action = keychain.trustAction { trustItem.title = action }
        trustItem.isEnabled = !installingUpdate && !active && !editingPassword
        forgetItem.title = keychain.trustAction == nil ? "已信任手机 · " + String(self.trusted.count) : "已信任手机 · 需要授权"
        historyItem.title = "连接记录 · " + String(history.count)
        if managementWindow?.isVisible == true { updateManagement() }
        if !active {
            status.stringValue = summary.title
            status.textColor = summary.title == "远程连接已就绪" ? .labelColor : .systemOrange
            detail.stringValue = summary.detail
        }
        item.button?.title = active ? (hasController ? " 控制中" : live.isEmpty ? " 连接中" : " 共享中") : ""
        item.button?.toolTip = "Vijay Ghost Desktop · " + status.stringValue
        disconnectItem.isHidden = !active
        disconnectItem.isEnabled = active
        show(controlItem, controlState,
             hint:controlState == .enabled ? "关闭控制请求并结束当前控制会话" : "点击检查录屏和辅助功能权限")
        show(launchItem, login, hint:[Indicator.pending, .manual, .unavailable].contains(login) ? "请在系统设置中核对登录项" : "点击切换登录时自动启动")
        show(screenItem, ready ? .authorized : (screenRestart ? .restart : .missing), hint:"打开系统设置中的录屏权限")
        show(inputItem, trusted ? .authorized : (inputRestart ? .restart : .missing), hint:"打开系统设置中的辅助功能权限")
    }

    private func alert(_ title:String, _ text:String, confirm:String? = nil, destructive:Bool = false) -> Bool {
        NSApp.activate(ignoringOtherApps:true)
        let dialog = NSAlert()
        dialog.messageText = title
        dialog.informativeText = text
        dialog.addButton(withTitle: confirm == nil ? "知道了" : "取消")
        if let confirm {
            dialog.addButton(withTitle:confirm).hasDestructiveAction = destructive
            dialog.buttons.first?.keyEquivalent = "\u{1b}"
        }
        return dialog.runModal() == .alertSecondButtonReturn
    }

    @objc private func checkFileAccess(_ sender: NSMenuItem) {
        sender.isEnabled = false
        sender.title = "正在检查文件访问…"
        Task { @MainActor in
            let summary = await Task.detached(priority:.utility) {
                SystemReadinessProbe().checkFileAccess()
            }.value
            sender.title = "检查文件访问…"
            sender.isEnabled = true
            let dialog = NSAlert()
            dialog.icon = NSImage(systemSymbolName:"folder.badge.gearshape", accessibilityDescription:"文件访问")
            dialog.messageText = "远程文件访问"
            dialog.informativeText = """
            \(summary)

            互传文件  ·  准备 Vijay-Transfer 文件夹后，在手机上用同一账号刷新主目录。

            访问下载、桌面或文稿  ·  请检查「共享 → 远程登录 ⓘ」。完全磁盘访问会扩大远程用户的访问范围，请先核对允许登录的账号。
            """
            dialog.addButton(withTitle:"准备传输文件夹")
            dialog.addButton(withTitle:"打开共享设置")
            dialog.addButton(withTitle:"关闭").keyEquivalent = "\u{1b}"
            NSApp.activate(ignoringOtherApps:true)
            switch dialog.runModal() {
            case .alertFirstButtonReturn:
                guard let url = FileAccessCheck.prepareFolder(in:FileManager.default.homeDirectoryForCurrentUser),
                      NSWorkspace.shared.open(url) else {
                    _ = alert("无法打开传输文件夹", "请检查主目录里的 Vijay-Transfer 是否为本人专用的可读写文件夹。现有文件和权限未被修改。")
                    return
                }
            case .alertSecondButtonReturn: ReadinessAction.sharing.openSettings()
            default: break
            }
        }
    }

    @objc private func screenSettings() {
        watchUntil = Date().addingTimeInterval(120)
        NSWorkspace.shared.open(URL(string:"x-apple.systempreferences:com.apple.preference.security?Privacy_ScreenCapture")!)
    }

    @objc private func inputSettings() {
        watchUntil = Date().addingTimeInterval(120)
        NSWorkspace.shared.open(URL(string:"x-apple.systempreferences:com.apple.preference.security?Privacy_Accessibility")!)
    }

    @objc private func cancelControl() {
        allowControl = false
        if let owner = sessions.controller { sessions.all[owner]?.stop() }
        refresh()
    }

    @objc private func toggleControl() {
        let permissions = Permissions.current()
        if let message = permissions.notice(fresh:fresh) {
            _ = alert("暂时无法允许手机控制", message)
        } else if allowControl {
            cancelControl()
        } else {
            allowControl = true
        }
        refresh()
    }

    @objc private func checkUpdates() { discoverUpdate(manual: true) }

    private func discoverUpdate(manual: Bool) {
        guard !checkingUpdate, !installingUpdate, let build = runningBuild else { return }
        lastUpdateCheck = Date()
        checkingUpdate = true
        updateItem.title = "正在检查本机更新…"
        updateItem.isEnabled = false
        Task {
            defer { checkingUpdate = false; refresh() }
            let data = await runInstaller(["--check-update", build])
            updateItem.title = "检查更新… · \(runningVersion) (\(build))"
            updateSummary = data == nil ? "检查失败" : "无本机更新包"
            guard let data else {
                if manual { _ = alert("无法检查更新", "请检查本机更新包、签名和 Xcode 命令行工具。") }
                return
            }
            guard let release = try? JSONDecoder().decode(DesktopRelease.self, from: data) else {
                if manual { _ = alert("本机没有可用更新", "当前版本 \(runningVersion) (\(build))") }
                return
            }
            let label = "\(release.version) (\(release.build))"
            updateSummary="可更新至 "+label
            updateItem.title = "更新至 \(label)…"
            guard manual else { return }
            guard alert("更新至 \(label)？", "当前版本 \(runningVersion) (\(build))。安装期间暂停接入，完成后自动重启。", confirm:"安装并重启") else { return }
            guard !active, !editingPassword else {
                _ = alert("暂时无法更新", "请先结束共享并完成密码设置。")
                return
            }
            installingUpdate = true
            updateItem.title = "正在安装 \(label)…"
            refresh()
            if await runInstaller(["--apply-update", build, String(release.build), release.version]) != nil {
                relaunch()
            } else {
                installingUpdate = false
                updateItem.title = "重新检查更新…"
                _ = alert("更新未完成", "请检查签名、录屏权限、钥匙串和运行环境后重试。若安装恢复受阻，请保留 .vijay-recovery 目录。")
            }
        }
    }

    private func runInstaller(_ arguments: [String]) async -> Data? {
        guard let script = Bundle.main.url(forResource:"install_app", withExtension:"py") else { return nil }
        var environment = ["HOME": NSHomeDirectory(), "PATH": "/usr/bin:/bin:/usr/sbin:/sbin"]
        if arguments.first == "--apply-update" { environment["VG_INTERACTIVE_UPGRADE"] = "1" }
        #if VG_RELEASE
        guard let team = Bundle.main.object(forInfoDictionaryKey:"VGDeveloperTeam") as? String else { return nil }
        environment["VG_RELEASE"] = "1"
        environment["VG_TEAM_ID"] = team
        #elseif VG_LOCAL_DEVELOPMENT
        environment["VG_LOCAL_DEVELOPMENT"] = "1"
        #endif
        return await Task.detached(priority:.utility) { [environment] in
            let process = Process()
            process.executableURL = URL(fileURLWithPath:"/usr/bin/python3")
            process.arguments = ["-I", "-B", script.path] + arguments
            process.environment = environment
            let pipe = Pipe()
            process.standardOutput = pipe
            process.standardError = FileHandle.nullDevice
            do { try process.run() } catch { return nil }
            let data = pipe.fileHandleForReading.readDataToEndOfFile()
            process.waitUntilExit()
            return process.terminationStatus == 0 ? data : nil
        }.value
    }

    @objc private func restart() {
        guard !active, !installingUpdate, !restartItem.isHidden else { return }
        relaunch()
    }

    private func relaunch() {
        let config = NSWorkspace.OpenConfiguration()
        config.createsNewApplicationInstance = true
        NSWorkspace.shared.openApplication(at:Bundle.main.bundleURL, configuration:config) { app, error in
            Task { @MainActor in
                if app != nil { NSApp.terminate(nil) }
                else { self.installingUpdate = false; _ = self.alert("重新启动失败", error?.localizedDescription ?? "请退出后再次打开应用。") }
            }
        }
    }

    @objc private func toggleLogin() {
        watchUntil = Date().addingTimeInterval(60)
        do {
            switch Indicator.login(SMAppService.mainApp.status) {
            case .enabled:
                try SMAppService.mainApp.unregister()
            case .disabled, .notFound:
                try SMAppService.mainApp.register()
            default:
                SMAppService.openSystemSettingsLoginItems()
            }
        } catch {
            _ = alert("无法更改登录项", "请在系统设置的登录项中检查 Vijay Ghost Desktop。")
        }
        refresh()
    }

    #if VG_LOCAL_DEVELOPMENT
    @objc private func togglePasswordOnly() {
        guard !active && !editingPassword else { return }
        if !passwordOnly && !alert("开启仅密码验证？","通过 SSH 登录且输入正确连接密码的手机无需配对即可访问。控制仍受 Mac 控制开关限制。",confirm:"开启") {return}
        UserDefaults.standard.set(!passwordOnly,forKey:"developmentPasswordOnly")
        refresh()
    }
    #endif
    @objc private func setPassword() {
        if keychain.passwordBlocked {
            guard Self.explainKeychain("连接密码") else { return }
            do {
                hasPassword = try keychain.loadPassword(interactive: true) != nil
                refresh()
            } catch { _ = alert("钥匙串未放行","请在 Mac 上检查登录钥匙串授权。") }
            return
        }
        editPassword(reset:false)
    }
    @objc private func authorizeTrust() {
        guard !active && !editingPassword else { return }
        guard Self.explainKeychain("已信任手机") else { return }
        do { try keychain.authorizeTrust() }
        catch { _ = alert("已信任手机未获授权","请检查登录钥匙串，并允许远程桌面访问已信任手机记录。") }
        refresh()
        refreshLists()
    }
    @objc private func resetPassword() { editPassword(reset:true) }

    private func editPassword(reset:Bool) {
        guard !installingUpdate, !editingPassword, !active else { return }
        editingPassword = true
        Task {
            defer { editingPassword = false; refresh() }
            do {
                let previous = try keychain.loadPassword(interactive: true)
                if reset {
                    let reason = "验证 Mac 用户后重置桌面连接密码并撤销手机信任"
                    guard try await LAContext().evaluatePolicy(.deviceOwnerAuthentication,localizedReason:reason) else { return }
                }
                guard let (password, revoke) = ConnectionPassword.edit(previous:previous,reset:reset) else { return }
                if revoke {
                    guard keychain.revokeAll() else {
                        _ = alert("无法撤销手机信任","请检查钥匙串，连接密码未变更。")
                        return
                    }
                }
                guard password.save(replacing:previous != nil) else {
                    _ = alert("未能保存密码","请确认登录钥匙串可用。")
                    return
                }
                hasPassword = true
                attempts = 0
                cooldown = .distantPast
                _ = alert("桌面连接密码已保存","下次查看或控制桌面时，请在手机上输入新密码。")
            } catch is LAError { return }
            catch { _ = alert("未能读取连接密码","请检查登录钥匙串。") }
        }
    }

    private func row(_ menu:NSMenu,_ title:String,_ action:Selector? = nil,_ value:Any? = nil) {
        let row = NSMenuItem(title:title,action:action,keyEquivalent:"")
        row.target = self
        row.representedObject = value
        row.isEnabled = action != nil
        menu.addItem(row)
    }

    private func refreshLive() {
        let peers = sessions.all.values.sorted { $0.started < $1.started }
        let live = connectionsItem.submenu ?? NSMenu()
        if connectionsItem.submenu == nil { connectionsItem.submenu = live }
        let existing = live.items.compactMap { $0.representedObject as? UUID }
        if peers.map({ $0.id }) != existing || live.items.isEmpty {
            live.removeAllItems()
            if peers.isEmpty { row(live,"暂无连接") }
            for peer in peers {
                row(live,peer.label)
                row(live,"断开此连接",#selector(dropSession(_:)),peer.id)
            }
        }
        for (i,peer) in peers.enumerated() {
            let speed = String(format:"↑ %.0f kbps",peer.rate)
            let latency = peer.latency < 0 ? " · 测量中" : String(format:" · %.0f ms",peer.latency)
            let elapsed = max(0,Int(Date().timeIntervalSince(peer.started)))
            let duration = String(format:"%02d:%02d",elapsed/60,elapsed%60)
            let info = peer.stopping ? "正在断开" : (peer.connected ? speed + latency : peer.status)
            live.item(at:2*i)?.title = peer.label + " · " + duration + " · " + info
            live.item(at:2*i+1)?.title = "断开 " + (peer.phone?.code ?? "待验证连接")
            live.item(at:2*i+1)?.isEnabled = !peer.stopping
        }
    }

    @objc private func refreshLists() {
        refreshLive()
        if managementWindow?.isVisible == true { updateManagement() }
    }

    @objc private func showPhones() { openManagement(.phones) }
    @objc private func showHistory() { openManagement(.history) }

    private func updateManagement() {
        let peers = sessions.all.values.filter { $0.connected && !$0.stopping }
        let controller = peers.first(where: { sessions.acceptsInput($0) })?.phone?.fingerprint
        let restriction: String?
        if grantingCurtain { restriction = "正在等待本机身份验证…" }
        else if curtain?.active == true { restriction = "请先解除隐私遮罩，再调整手机授权。" }
        else if let action = keychain.trustAction { restriction = "请先在菜单栏选择「\(action)」。" }
        else if passwordOnly { restriction = "仅密码验证模式下无法使用按设备授权的隐私遮罩。" }
        else if installingUpdate { restriction = "更新期间暂时无法更改授权。" }
        else { restriction = nil }
        manager.update(records:keychain.records, live:Set(peers.compactMap { $0.phone?.fingerprint }),
                       controller:controller, history:history, restriction:restriction)
    }

    private func openManagement(_ page: DeviceManagerModel.Page) {
        if managementWindow == nil {
            manager.configure = { [weak self] record, auto, enable, local in
                self?.configureCurtain(record,auto:auto,enable:enable,local:local)
            }
            manager.revoke = { [weak self] phone in self?.forgetPhone(phone.fingerprint) }
            manager.disconnect = { [weak self] phone in
                guard let self else { return }
                let peers = self.sessions.all.values.filter { $0.phone?.fingerprint == phone.fingerprint }
                guard !peers.isEmpty, self.alert("断开 \(phone.code) 的连接？",
                    "将结束这台手机的当前连接，保留信任和授权。",confirm:"断开",destructive:true) else { return }
                for peer in peers { peer.stop() }
                self.refresh()
            }
            manager.clear = { [weak self] in self?.clearHistory() }
            manager.delete = { [weak self] index, line in
                guard let self, self.alert("删除这条连接记录？",line + "\n不会断开连接或撤销信任。",confirm:"删除",destructive:true) else { return }
                var records = self.history
                guard records.indices.contains(index), records[index] == line else {
                    self.manager.feedback = "连接记录已更新，请重新选择。"
                    return
                }
                records.remove(at:index)
                self.history = records
                self.manager.feedback = "已删除一条记录"
                self.refresh()
            }
            let window = NSWindow(contentViewController:NSHostingController(rootView:DeviceManagerView(model:manager)))
            window.title = "设备与连接管理"
            window.styleMask = [.titled,.closable,.miniaturizable,.resizable]
            window.isReleasedWhenClosed = false
            window.setContentSize(NSSize(width:680,height:540))
            window.center()
            manager.close = { [weak window] in window?.close() }
            managementWindow = window
        }
        manager.page = page
        manager.feedback = ""
        manager.query = ""
        manager.filter = .all
        updateManagement()
        NSApp.activate(ignoringOtherApps:true)
        managementWindow?.makeKeyAndOrderFront(nil)
    }

    private func configureCurtain(_ record:TrustedPhoneRecord, auto:Bool, enable:Bool, local:Bool) {
        guard local else {
            manager.feedback = "未识别到 Mac 本机点击。请在 Mac 上用鼠标或触摸板操作。"
            return
        }
        updateManagement()
        guard manager.restriction == nil, record.phone.control, keychain.records.contains(record),
              (auto ? record.automatic : record.curtainAllowed) != enable else { return }
        let operation = auto ? "连接时自动开启" : "允许手机开关"
        let code = record.phone.code
        grantingCurtain = true
        manager.feedback = enable ? "请完成 \(code) 的本机身份验证" : "正在保存…"
        updateManagement()
        for peer in sessions.all.values { peer.inputDevice.release() }
        Task {
            defer {
                grantingCurtain = false
                refresh()
                updateManagement()
                if let peer = curtainPeer { reportCurtain(peer, "status") }
            }
            if enable {
                let auth = LAContext()
                do {
                    guard try await auth.evaluatePolicy(.deviceOwnerAuthentication,
                        localizedReason:"为手机 \(code) 打开「\(operation)」隐私遮罩权限。") else {
                        manager.feedback = "身份验证未通过，权限未更改。"
                        return
                    }
                } catch {
                    manager.feedback = "未完成本机身份验证，权限未更改。请重新选择「打开」。"
                    return
                }
            }
            guard !installingUpdate, !passwordOnly, curtain?.active != true,
                  keychain.setCurtain(record, enabled:enable, auto:auto) else {
                manager.feedback = "未能保存授权。请核对设备状态和登录钥匙串后再试。"
                return
            }
            manager.feedback = "\(code) · \(operation)已\(enable ? "打开" : "关闭")" +
                (auto && enable ? "，下次控制连接时生效。" : "。")
        }
    }

    @objc private func dropSession(_ sender:NSMenuItem) {
        if let id = sender.representedObject as? UUID { sessions.all[id]?.stop() }
    }
    @objc private func clearHistory() {
        if alert("清空连接记录？","仅删除本机最近的连接记录，不影响设备信任。",confirm:"清空",destructive:true) {
            history = []
            manager.feedback = "已清空连接记录"
            refresh()
        }
    }
    private func forgetPhone(_ fingerprint:Data) {
        guard !grantingCurtain, !installingUpdate, let phone = trusted.first(where: { $0.fingerprint == fingerprint }),
              alert("撤销 " + phone.code + " 的信任？","此手机的连接会断开。其他手机不受影响。",confirm:"撤销",destructive:true) else { return }
        guard keychain.remove(fingerprint: fingerprint) else {
            _ = alert("撤销失败","请检查登录钥匙串是否可用。")
            return
        }
        sessions.revoke(fingerprint)
        manager.feedback = "已撤销该手机的信任"
        refresh()
    }

    private func record(_ peer: DesktopSession) {
        let formatter = DateFormatter()
        formatter.dateFormat = "MM-dd HH:mm:ss"
        let duration = max(0,Int(Date().timeIntervalSince(peer.started)))
        let result = peer.connected ? "已结束 · \(duration) 秒" : peer.status
        let label = peer.phone == nil ? "未验证设备" : peer.label
        history = [formatter.string(from:peer.started) + "  " + label + " · " + result] + history
    }

    private func notifyEnrollment(_ phone: TrustedPhone) {
        UNUserNotificationCenter.current().requestAuthorization(options: [.alert, .provisional]) { granted, _ in
            guard granted else { return }
            let content = UNMutableNotificationContent()
            content.title = phone.code
            content.body = phone.control ? "查看和控制" : "仅查看"
            UNUserNotificationCenter.current().add(UNNotificationRequest(identifier: UUID().uuidString, content: content, trigger: nil))
        }
    }

    @objc private func disconnect() {
        for peer in sessions.all.values { peer.stop() }
        refresh()
    }
    @objc private func quit() {
        guard !installingUpdate else { return }
        disconnect()
        NSApp.terminate(nil)
    }

    func applicationShouldTerminate(_ sender: NSApplication) -> NSApplication.TerminateReply {
        if let curtain, curtain.active {
            curtain.end()
            if curtain.active { return .terminateCancel }
        }
        return .terminateNow
    }

    func application(_ application: NSApplication, open urls: [URL]) {
        if urls.contains(where: { $0.lastPathComponent.hasPrefix("probe-") }) {
            DispatchQueue.global().async { DesktopProbe.respond(urls, expected: nil) }
            return
        }
        for url in urls {
            guard let channel = DesktopChannel(url, probe: false), let socket = channel.connectSocket() else { continue }
            let command = channel.command
            guard command.hasPrefix("password-") else {
                try? socket.write(contentsOf:Data("ERROR version\n".utf8))
                try? socket.close()
                continue
            }
            if installingUpdate || editingPassword || curtain?.active == true {
                try? socket.write(contentsOf: Data("ERROR busy\n".utf8))
                try? socket.close()
                continue
            }
            let peer = DesktopSession(socket, control:command.hasSuffix("-control"))
            peer.diagnostics = DesktopSessionLog(sessionId: channel.diagnosticID)
            peer.diagnostics?.record(.info, .launcher, .ready)
            sessions.add(peer)
            Task { await self.run(peer) }
        }
    }

    private func run(_ peer: DesktopSession) async {
        let output = peer.output
        let controlling = peer.control
        defer {
            peer.stop()
            hub.detach(peer.id)
            try? output.close()
            peer.diagnostics?.close()
            sessions.remove(peer)
            record(peer)
            refresh()
        }
        func reject(_ reason:String) {
            peer.diagnostics?.record(.warn, .credentials, .authentication, outcome: .failure)
            switch reason {
            case "locked": peer.status = "暂时锁定"
            case "expired": peer.status = "已超时"
            case "unset": peer.status = "未设置密码"
            default: peer.status = "连接未完成"
            }
            try? output.write(contentsOf:Data("ERROR \(reason)\n".utf8))
        }
        func send(_ line: String) throws {
            try output.write(contentsOf: Data((line + "\n").utf8))
        }
        func reject(_ failure: DesktopFailure, status: String) {
            peer.diagnostics?.record(.warn, .session, .status, outcome: .failure,
                                     code: DesktopLogEvent.Code(rawValue: failure.rawValue))
            peer.status = status
            try? send(DesktopStatusProtocol.encode(failure: failure))
        }
        refresh()
        guard cooldown <= Date() else { reject("locked"); return }
        let password: ConnectionPassword
        do {
            guard let saved = try keychain.loadPassword() else { reject("unset"); return }
            password = saved
            hasPassword = true
        } catch {
            reject(.keychainLocked, status: "钥匙串未授权")
            return
        }
        peer.status = "等待验证桌面连接密码"
        let deadline = ContinuousClock.now.advanced(by: .seconds(90))
        let proof = await TrustedPhone.authenticate(output, control: controlling, password: password, deadline: deadline)
        guard !peer.stopping else { return }
        guard ContinuousClock.now < deadline else { reject("expired"); return }
        guard cooldown <= Date() else { reject("locked"); return }
        let phone: TrustedPhone
        switch proof {
        case .success(let verified): phone = verified
        case .expired: reject("expired"); return
        case .failure(let failure):
            attempts += 1
            if attempts >= 5 { cooldown = Date().addingTimeInterval(60); attempts = 0 }
            reject(failure, status: "验证失败")
            return
        }
        attempts = 0
        guard output.awaitingCapture else { return }
        do {
            try send("VG-VERIFIED")
            try send(DesktopStatusProtocol.encode(stage: .authenticated))
        } catch { return }
        peer.diagnostics?.record(.info, .credentials, .proof, stage: .authenticated, outcome: .success)
        peer.phone = phone
        let store: TrustedPhoneStore?
        do { store = passwordOnly ? nil : try keychain.openTrust() }
        catch { reject(.keychainLocked, status: "钥匙串未授权"); return }
        let permissions = Permissions.current()
        guard permissions.screen else { reject(.screenPermissionRevoked, status: "缺少录屏权限"); return }
        guard !controlling || allowControl else { reject("control-disabled"); return }
        guard !controlling || permissions.accessibility else {
            reject(.accessibilityPermissionRevoked, status: "缺少辅助功能权限")
            return
        }
        guard sessions.reserve(peer) else { reject(.controllerBusy, status: "控制权占用"); return }
        guard ContinuousClock.now < deadline else { reject("expired"); return }
        if let store {
            peer.diagnostics?.record(.debug, .trust, .trustRead, outcome: .success)
            let decision = store.authorize(phone: phone, now: Date(), allowControl: allowControl,
                                           streamAlive: output.awaitingCapture && !peer.stopping)
            if case .reject(let failure) = decision { reject(failure, status: "设备验证失败"); return }
            guard keychain.commit(decision, to: store) else { reject(.keychainLocked, status: "未保存信任"); return }
            peer.diagnostics?.record(.info, .trust, .trustWrite, outcome: .success)
            switch decision {
            case .enroll, .upgrade:
                notifyEnrollment(phone)
                do { try send(DesktopStatusProtocol.encode(stage: .deviceEnrolled)) } catch { return }
            default: break
            }
        }
        guard output.awaitingCapture && !peer.stopping else { return }
        do {
            peer.status = "正在建立 WebRTC 连接"
            _ = try await hub.attach(peer)
            peer.diagnostics?.record(.info, .capture, .ready)
            let deadline = Task {
                try await Task.sleep(nanoseconds:1_200_000_000_000)
                peer.stop()
            }
            defer { deadline.cancel() }
            let clipboard = controlling ? DesktopClipboard.system() : nil
            clipboard?.observeSession { [weak self, weak peer] reset in
                guard let self, let peer, self.sessions.acceptsInput(peer) else { return }
                self.hub.sendClipboard(reset, to: peer)
            }
            await Task.detached {
                var pending = Data()
                while let chunk = output.receiveChunk(limit:4096) {
                    pending.append(chunk)
                    while let end = pending.firstIndex(of:10) {
                        let line = pending[..<end]
                        pending.removeSubrange(...end)
                        if let input = try? JSONDecoder().decode(Input.self,from:line) {
                            await self.receive(input, peer:peer, clipboard:clipboard)
                        }
                    }
                    if pending.count > 16384 { break }
                }
            }.value
            if !peer.connected { peer.status = "连接已断开" }
        } catch {
            reject(error.failure, status: "未能启动采集")
        }
    }

    private func checkTextFocus(_ input:Input, peer:DesktopSession, bounds:CGRect) {
        guard let value=input.value, let token=Int(value), (1...999999999).contains(token),
              let x=input.x,let y=input.y,(0...1).contains(x),(0...1).contains(y) else {return}
        let point=CGPoint(x:bounds.minX+x*(bounds.width-1),y:bounds.minY+y*(bounds.height-1))
        peer.focusCheck=Task { @MainActor [weak self,weak peer] in
            // Let the posted mouse-up reach the app before testing its focused element.
            try? await Task.sleep(for:.milliseconds(120))
            guard !Task.isCancelled, let self,let peer,self.sessions.acceptsInput(peer),
                  self.allowControl, AXIsProcessTrusted(),self.hub.inputBounds(for:peer)==bounds,
                  !self.grantingCurtain,self.curtain?.paused != true,
                  let pid=NSWorkspace.shared.frontmostApplication?.processIdentifier,
                  pid != getpid() else {return}
            let kind=await Task.detached(priority:.userInitiated) {
                DesktopTextFocus.inspect(pid:pid,point:point)
            }.value
            guard !Task.isCancelled,self.sessions.acceptsInput(peer),self.allowControl,
                  !self.grantingCurtain,self.curtain?.paused != true,AXIsProcessTrusted(),
                  self.hub.inputBounds(for:peer)==bounds,
                  NSWorkspace.shared.frontmostApplication?.processIdentifier==pid else {return}
            self.hub.focusResult(peer,token:token,kind:kind)
        }
    }

    private func receive(_ input:Input, peer:DesktopSession, clipboard: DesktopClipboard?) {
        guard !peer.stopping else { return }
        if ["click","double","down","right","display","scroll"].contains(input.kind) ||
            (input.kind=="window" && input.value != "status") ||
            (input.kind=="curtain" && input.value != "status") ||
            (input.kind=="tools" && input.value?.hasPrefix("focus:")==true) {
            peer.focusCheck?.cancel()
        }
        if input.kind == "curtain" { requestCurtain(peer, input.value); return }
        switch peer.sound.route(input, paused: grantingCurtain || curtain?.paused == true, eligible: soundPeer === peer) {
        case .rejectSound(let token):
            hub.rejectSound(peer, token: token)
            refresh()
            return
        case .sound:
            refresh()
            return
        case .resetClipboard(let id):
            clipboard?.pause(through: id)
            if input.value == nil, clipboard != nil { hub.sendClipboard("0:0:-", to: peer) }
            return
        case .drop: return
        case .forward: break
        }
        if input.kind == "ready" {
            if !peer.connected { peer.diagnostics?.record(.info, .webrtc, .ready, stage: .connected) }
            peer.connected = true
        } else if input.kind == "stats", let kbps = input.x, let ms = input.y {
            if !peer.connected { peer.diagnostics?.record(.info, .webrtc, .ready, stage: .connected) }
            if let bytes = input.payloadBytes {
                peer.diagnostics?.media(.webrtc, bytesIn: 0, bytesOut: bytes, frames: 0)
            }
            peer.connected = true
            peer.rate = kbps
            peer.latency = ms
            refresh()
        } else if input.kind == "display", let value = input.value,
                  sessions.acceptsInput(peer), allowControl, AXIsProcessTrusted() {
            hub.displayCommand(peer, value, alone: sessions.all.count == 1)
        } else if sessions.acceptsInput(peer) && allowControl && AXIsProcessTrusted(),
                  let bounds = hub.inputBounds(for: peer) {
            if input.kind=="tools", let command=input.value {
                guard !grantingCurtain, curtain?.paused != true else {return}
                if command=="rect" {
                    hub.tools(peer,["kind":"rect","rect":peer.inputDevice.windows.focusRect(bounds)])
                } else if command.hasPrefix("preview:") {
                    hub.preview(peer,token:String(command.dropFirst(8))) { [weak self,weak peer] in
                        guard let self,let peer else {return false}
                        return self.curtain?.active != true && !self.grantingCurtain && self.allowControl &&
                            self.sessions.all.count==1 && self.sessions.acceptsInput(peer) &&
                            self.hub.inputBounds(for:peer)==bounds && AXIsProcessTrusted() &&
                            CGPreflightScreenCaptureAccess() && self.hub.curtainSource(for:peer) != nil
                    }
                } else if command=="health" {
                    if !checkingUpdate && Date().timeIntervalSince(lastUpdateCheck)>300 {discoverUpdate(manual:false)}
                    let appTag=NSWorkspace.shared.frontmostApplication?.bundleIdentifier.map { id in
                        SHA256.hash(data:Data(id.utf8)).prefix(12).map {String(format:"%02x",$0)}.joined()
                    } ?? ""
                    hub.tools(peer,["appTag":appTag,"kind":"health","version":runningVersion,"build":runningBuild ?? "",
                        "update":checkingUpdate ? "正在检查" : updateSummary,"protocol":1,
                        "screen":CGPreflightScreenCaptureAccess(),"access":AXIsProcessTrusted(),
                        "curtain":curtain?.status ?? "off","session":peer.diagnostics?.sessionId ?? "",
                        "scene":DesktopWindows.sceneHint(bounds:bounds),
                        "events":peer.diagnostics?.summary() ?? []])
                } else if command=="list" || command.hasPrefix("focus:") {
                    hub.tools(peer,peer.inputDevice.windows.chooseWindow(command,bounds:bounds))
                }
                return
            }
            if input.kind == "window", let action=input.value {
                Task { @MainActor [weak self,weak peer] in
                    guard let self, let peer else {return}
                    let value=await peer.inputDevice.windows.perform(action,bounds:bounds) {
                        self.sessions.acceptsInput(peer) && self.allowControl && AXIsProcessTrusted()
                            && !self.grantingCurtain && self.curtain?.paused != true
                            && self.hub.inputBounds(for:peer)==bounds
                    }
                    self.hub.windowResult(peer,value:value)
                }
                return
            }
            if input.kind == "clipboard" {
                guard let value = input.value else { return }
                if let response = clipboard?.receive(value) {
                    hub.sendClipboard(response, to: peer)
                } else if value.contains(":0:0:") {
                    Task { @MainActor [weak clipboard] in
                        try? await Task.sleep(nanoseconds: 3_100_000_000)
                        clipboard?.expire()
                    }
                }
                return
            }
            switch input.kind {
            case "click", "right", "double": peer.diagnostics?.input(.tapCount)
            case "scroll": peer.diagnostics?.input(.scrollCount)
            case "key", "text", "shortcut": peer.diagnostics?.input(.keyCount)
            default: break
            }
            if input.kind != "move" { peer.editCheck?.cancel() }
            let receipt = DesktopEditReceipt(input)
            peer.inputDevice.send(input, to:bounds)
            if let receipt {
                peer.editCheck = Task { @MainActor [weak self, weak peer] in
                    for delay in [100, 180, 280] {
                        try? await Task.sleep(for: .milliseconds(delay))
                        guard !Task.isCancelled, let self, let peer, self.sessions.acceptsInput(peer),
                              self.allowControl, AXIsProcessTrusted(), self.hub.inputBounds(for:peer) == bounds,
                              !self.grantingCurtain, self.curtain?.paused != true else { return }
                        if receipt.confirmed() {
                            self.hub.sendClipboard("0:\(receipt.id):ok", to:peer)
                            return
                        }
                    }
                }
            }
            if input.kind=="click" || input.kind=="double" {
                checkTextFocus(input,peer:peer,bounds:bounds)
            }
        } else {
            peer.inputDevice.release()
        }
    }
}
