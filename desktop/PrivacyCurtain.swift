import AppKit
import LocalAuthentication
import ScreenCaptureKit

struct CurtainState {
    private enum Phase { case idle, authenticating, filtering, visible, revealing }
    private var phase = Phase.idle
    private(set) var token: UUID?
    var active: Bool { token != nil }
    var paused: Bool { phase == .authenticating || phase == .revealing }
    var visible: Bool { phase == .visible || phase == .revealing }

    mutating func beginReveal() -> UUID? {
        guard phase == .visible else { return nil }
        phase = .revealing
        return token
    }

    mutating func finishReveal(_ attempt: UUID, approved: Bool) -> Bool {
        guard token == attempt, phase == .revealing else { return false }
        phase = .visible
        if approved { end() }
        return approved
    }

    mutating func begin(eligible: Bool) -> UUID? {
        guard eligible, !active else { return nil }
        token = UUID()
        phase = .authenticating
        return token
    }

    mutating func authorize(_ attempt: UUID, approved: Bool) -> Bool {
        guard attempt == token, phase == .authenticating else { return false }
        guard approved else { end(); return false }
        phase = .filtering
        return true
    }

    mutating func show(_ attempt: UUID, excluded: Bool) -> Bool {
        guard attempt == token, phase == .filtering else { return false }
        guard excluded else { end(); return false }
        phase = .visible
        return true
    }

    mutating func checkSpace(shadeVisible: Bool, controlsVisible: Bool) {
        if visible && !(shadeVisible && controlsVisible) { end() }
    }

    mutating func check(valid: Bool) { if !valid { end() } }
    mutating func end() {
        token = nil
        phase = .idle
    }
}

@MainActor final class PrivacyCurtain: NSObject {
    // Keep the same windows (and IDs) for the app lifetime. Ordered-out windows
    // contribute no pixels and the source filter never excludes another app.
    private let shade = panel()
    private let controls = panel()
    private var context: LAContext?
    private var state = CurtainState()
    private var stopSharing: (() -> Void)?
    private var valid: (() -> Bool)?
    private var busy = false
    private(set) var failed = false
    var active: Bool { state.active }
    var status: String { state.visible ? "on" : active ? "pending" : "off" }
    var changed: ((String) -> Void)?
    var releaseInput: (() -> Void)?
    var paused: Bool { context != nil }
    var available: Bool { !busy && !active }

    private static func panel() -> NSPanel {
        let panel = NSPanel(contentRect: .zero, styleMask: [.borderless, .nonactivatingPanel],
                            backing: .buffered, defer: false)
        panel.level = .floating
        panel.collectionBehavior = [.canJoinAllSpaces]
        panel.hidesOnDeactivate = false
        panel.isReleasedWhenClosed = false
        panel.hasShadow = false
        panel.animationBehavior = .none
        return panel
    }

    override init() {
        super.init()
        shade.ignoresMouseEvents = true
        shade.backgroundColor = .black
        let title = NSTextField(labelWithString: "远程共享中")
        title.font = .boldSystemFont(ofSize: 22)
        let buttons = NSStackView(views: [
            NSButton(title: "本机显示桌面", target: self, action: #selector(reveal)),
            NSButton(title: "停止共享", target: self, action: #selector(stop))
        ])
        let stack = NSStackView(views: [title, buttons])
        stack.orientation = .vertical
        stack.spacing = 16
        stack.edgeInsets = NSEdgeInsets(top: 24, left: 32, bottom: 24, right: 32)
        controls.contentView = stack
        controls.setContentSize(stack.fittingSize)
        for name in [NSApplication.didChangeScreenParametersNotification, NSApplication.willTerminateNotification] {
            NotificationCenter.default.addObserver(self, selector: #selector(reset(_:)), name: name, object: nil)
        }
        for name in [NSWorkspace.sessionDidResignActiveNotification, NSWorkspace.screensDidSleepNotification,
                     NSWorkspace.willSleepNotification] {
            NSWorkspace.shared.notificationCenter.addObserver(self, selector: #selector(reset(_:)), name: name, object: nil)
        }
        NSWorkspace.shared.notificationCenter.addObserver(self, selector: #selector(spaceChanged(_:)),
            name: NSWorkspace.activeSpaceDidChangeNotification, object: nil)
    }

    @objc private func spaceChanged(_ notification: Notification) {
        guard let attempt = state.token else { return }
        Task {
            // Recheck after WindowServer has updated the active Space and occlusion.
            try? await Task.sleep(for: .milliseconds(300))
            guard state.token == attempt else { return }
            check(requireCoverage: true)
        }
    }

    @objc private func reset(_ notification: Notification) {
        end(notification.name == NSApplication.didChangeScreenParametersNotification ? "display" : "lost")
    }
    static var localClick: Bool {
        guard let event = NSApp.currentEvent, event.type == .leftMouseUp else { return false }
        return event.cgEvent?.getIntegerValueField(.eventSourceUnixProcessID) == 0
    }

    @objc func reveal() {
        guard Self.localClick, let token = state.beginReveal() else { return }
        releaseInput?()
        let auth = LAContext()
        context = auth
        Task {
            let ok = try? await auth.evaluatePolicy(.deviceOwnerAuthentication,
                localizedReason: "在本机显示桌面，手机仍可查看和控制。")
            guard context === auth else { return }
            context = nil
            if state.finishReveal(token, approved: ok == true) { end("local") }
            else { changed?("denied") }
        }
    }
    @objc private func stop() { stopSharing?(); end() }

    func end(_ reason: String = "lost") {
        let notify = changed
        changed = nil
        releaseInput = nil
        state.end()
        context?.invalidate()
        context = nil
        valid = nil
        stopSharing = nil
        shade.orderOut(nil)
        controls.orderOut(nil)
        notify?(failed ? "failed" : reason)
    }

    private func visibleHere(_ panel: NSPanel) -> Bool {
        panel.isVisible && panel.isOnActiveSpace && panel.occlusionState.contains(.visible)
    }

    func check(requireCoverage: Bool = false) {
        guard active else { return }
        state.check(valid: valid?() == true)
        if state.visible {
            // A local authentication sheet can temporarily obscure the panels.
            let authenticating = paused && !requireCoverage
            state.checkSpace(shadeVisible: authenticating ? shade.isVisible : visibleHere(shade),
                             controlsVisible: authenticating ? controls.isVisible : visibleHere(controls))
        }
        if !active { end() }
    }

    func begin(screen: NSScreen, id: CGDirectDisplayID, stream: SCStream, phone: String, remote: Bool,
               valid: @escaping () -> Bool, stop: @escaping () -> Void) {
        failed = true
        let auth = LAContext()
        guard available, remote || auth.canEvaluatePolicy(.deviceOwnerAuthentication, error: nil),
              let attempt = state.begin(eligible: valid()) else { end(); return }
        failed = false
        context = remote ? nil : auth
        self.valid = valid
        stopSharing = stop
        let frame = screen.visibleFrame
        shade.setFrame(frame, display: false)
        controls.setFrameOrigin(NSPoint(x: frame.midX - controls.frame.width / 2,
                                        y: frame.minY + 12))
        changed?("status")
        Task {
            let ok = remote ? true : try? await auth.evaluatePolicy(.deviceOwnerAuthentication,
                localizedReason: "仅本次遮挡共享屏幕。手机 \(phone) 仍可查看和控制桌面，本机点击会穿透黑色区域。")
            guard state.token == attempt else { return }
            context = nil
            guard state.authorize(attempt, approved: ok == true && valid()),
                  frame.contains(controls.frame) else { end("denied"); return }
            busy = true
            let timeout = Task {
                try? await Task.sleep(for: .seconds(8))
                if !Task.isCancelled && state.token == attempt { failed = true; end() }
            }
            defer { timeout.cancel() }
            defer { busy = false }
            var excluded = false
            do {
                let content = try await SCShareableContent.excludingDesktopWindows(false, onScreenWindowsOnly: false)
                // Leave the controls visible in the stream so phone clicks
                // never hit an invisible button.
                let idNumber = shade.windowNumber
                let windows = content.windows.filter {
                    Int($0.windowID) == idNumber && $0.owningApplication?.processID == getpid()
                }
                guard state.token == attempt else { return }
                guard valid(), idNumber > 0, windows.count == 1,
                      let display = content.displays.first(where: { $0.displayID == id }) else { failed = true; end(); return }
                try await stream.updateContentFilter(SCContentFilter(display: display, excludingWindows: windows))
                excluded = true
            } catch { excluded = false }
            guard state.token == attempt else { return }
            guard excluded, valid(), screen.visibleFrame == frame else { failed = true; end(); return }
            shade.orderFrontRegardless()
            controls.orderFrontRegardless()
            // WindowServer may publish occlusion changes on the next run loop.
            for _ in 0..<20 {
                guard state.token == attempt else { return }
                guard valid(), screen.visibleFrame == frame else { end(); return }
                if visibleHere(shade), visibleHere(controls), state.show(attempt, excluded: excluded) {
                    changed?(remote ? "phone" : "local")
                    return
                }
                try? await Task.sleep(for: .milliseconds(25))
            }
            if state.token == attempt { failed = true; end() }
        }
    }
}
