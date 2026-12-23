import AppKit
import LocalAuthentication
import ScreenCaptureKit

// Independent of capture lifetime: the stream and its state token can already
// be gone while WindowServer is still switching to the login screen.
struct CurtainExit {
    enum Phase { case idle, covered, locking, awaitingOwner }
    private(set) var phase = Phase.idle
    var protecting: Bool { phase == .locking || phase == .awaitingOwner }
    mutating func covered() { if phase == .idle { phase = .covered } }
    mutating func requestLock() -> Bool {
        guard phase == .covered || phase == .awaitingOwner else { return false }
        phase = .locking
        return true
    }
    mutating func timeout() { if phase == .locking { phase = .awaitingOwner } }
    mutating func release(locked: Bool? = nil, owner: Bool = false, phone: Bool = false) -> Bool {
        guard phase == .idle || locked == true || owner || (phase == .covered && phone) else { return false }
        phase = .idle
        return true
    }
}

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

    private var coverageDeadline: ContinuousClock.Instant?
    var checkingCoverage: Bool { coverageDeadline != nil }
    var status: String { visible && !checkingCoverage ? "on" : active ? "pending" : "off" }

    // AppKit may briefly report panels as occluded during a full-screen Space
    // animation. Keep the panels ordered in, but stop claiming verified coverage.
    mutating func checkSpace(shadeVisible: Bool, controlsVisible: Bool,
                             now: ContinuousClock.Instant = .now) {
        guard visible else { return }
        if shadeVisible && controlsVisible { coverageDeadline = nil; return }
        if let deadline = coverageDeadline {
            if now >= deadline { end() }
        } else {
            coverageDeadline = now + .milliseconds(1500)
        }
    }

    mutating func check(valid: Bool) { if !valid { end() } }
    mutating func end() {
        coverageDeadline = nil
        token = nil
        phase = .idle
    }
}

struct CurtainPointerArea {
    let display: CGRect
    let controls: CGRect

    // AppKit measures from the lower left; pointer events use Quartz top-left coordinates.
    init(display: CGRect, controls: CGRect, screen: CGRect) {
        self.display = display
        let sx = display.width / screen.width, sy = display.height / screen.height
        self.controls = CGRect(x:display.minX + (controls.minX - screen.minX) * sx,
                               y:display.minY + (screen.maxY - controls.maxY) * sy,
                               width:controls.width * sx, height:controls.height * sy)
    }

    func blocks(_ point: CGPoint, remote: Bool) -> Bool {
        !remote && display.contains(point) && !controls.contains(point)
    }
}

// A normal click-through panel would also pass local clicks to the hidden Dock.
// Scope the filter to the shared display and leave the recovery controls reachable.
// No key events, pointer movement, event contents or positions are recorded.
private final class CurtainPointerGuard {
    let area: CurtainPointerArea
    private var tap: CFMachPort?
    private var source: CFRunLoopSource?
    var authenticating = false
    var enabled: Bool { tap.map { CGEvent.tapIsEnabled(tap:$0) } ?? false }

    init(area:CurtainPointerArea) { self.area = area }

    func start() -> Bool {
        let types: [CGEventType] = [.leftMouseDown,.rightMouseDown,.otherMouseDown,
                                    .leftMouseDragged,.rightMouseDragged,.otherMouseDragged,.scrollWheel]
        let mask = types.reduce(CGEventMask(0)) { $0 | (CGEventMask(1) << $1.rawValue) }
        guard let port = CGEvent.tapCreate(tap:.cgSessionEventTap,place:.headInsertEventTap,
            options:.defaultTap,eventsOfInterest:mask,callback:{ _,type,event,info in
                guard let info, type != .tapDisabledByTimeout, type != .tapDisabledByUserInput
                    else { return Unmanaged.passUnretained(event) }
                let guardView = Unmanaged<CurtainPointerGuard>.fromOpaque(info).takeUnretainedValue()
                let remote = event.getIntegerValueField(.eventSourceUnixProcessID) == Int64(getpid())
                if !guardView.authenticating && guardView.area.blocks(event.location,remote:remote) { return nil }
                return Unmanaged.passUnretained(event)
            },userInfo:Unmanaged.passUnretained(self).toOpaque()) else { return false }
        guard let loopSource = CFMachPortCreateRunLoopSource(kCFAllocatorDefault,port,0) else {
            CFMachPortInvalidate(port)
            return false
        }
        tap = port
        source = loopSource
        CFRunLoopAddSource(CFRunLoopGetMain(),loopSource,.commonModes)
        CGEvent.tapEnable(tap:port,enable:true)
        return enabled
    }

    func stop() {
        if let tap { CFMachPortInvalidate(tap) }
        if let source { CFRunLoopRemoveSource(CFRunLoopGetMain(),source,.commonModes) }
        tap = nil
        source = nil
    }
    deinit { stop() }
}

private final class CurtainPanel: NSPanel {
    // AppKit normally constrains a window to the work area below the menu bar.
    override func constrainFrameRect(_ frameRect:NSRect, to screen:NSScreen?) -> NSRect { frameRect }
}

@MainActor final class PrivacyCurtain: NSObject {
    // Keep the shared shade and control window IDs stable. Ordered-out windows
    // contribute no pixels and the source filter never excludes another app.
    private let shade = panel()
    private let controls = panel()
    private var otherShades = [NSPanel]()
    private var pointerGuard: CurtainPointerGuard?
    private var context: LAContext?
    private var state = CurtainState()
    private var exitGuard = CurtainExit()
    private var lockTask: Task<Void, Never>?
    private var stopSharing: (() -> Void)?
    private var valid: (() -> Bool)?
    private var busy = false
    private(set) var failed = false
    var active: Bool { state.active || exitGuard.protecting }
    var status: String { exitGuard.protecting ? "pending" : state.status }
    private var coverageTask: Task<Void, Never>?
    private var watchdog: Task<Void, Never>?
    private var sharedDisplay: CGDirectDisplayID?

    // WindowServer slides even stationary, all-Spaces panels during native
    // fullscreen transitions. Keep opaque margins for one Space plus its gap.
    static func shadeFrame(_ frame: CGRect, screenCount: Int) -> CGRect {
        guard screenCount == 1 else { return frame }
        return frame.insetBy(dx: -frame.width - 100, dy: 0)
    }

    // The filter excludes only the original shade. New secondary screens can
    // be covered synchronously while keeping the same capture and input map.
    private func reconcileDisplays() -> Bool {
        let next=Self.displays()
        if next==layout {return true}
        guard state.visible, !paused, let id=sharedDisplay,
              let original=layout.first(where:{$0.id==id}), next.contains(original),
              valid?()==true else {return false}
        var replacements=[NSPanel]()
        for screen in next where screen.id != id {
            let panel=Self.panel()
            panel.backgroundColor = .black
            panel.contentView=CurtainBackdrop(frame:.zero)
            panel.setFrame(screen.frame,display:false)
            panel.orderFrontRegardless()
            replacements.append(panel)
        }
        shade.setFrame(Self.shadeFrame(original.frame,screenCount:next.count),display:true)
        for previous in otherShades {previous.orderOut(nil)}
        otherShades=replacements
        layout=next
        controls.orderFrontRegardless()
        return true
    }

    // Ignore changes to visibleFrame (Dock/menu bar) and enumeration order.
    struct Display: Equatable {
        let id: CGDirectDisplayID
        let frame: CGRect
        let scale: CGFloat
    }
    private var layout = [Display]()
    private static func displays() -> [Display] {
        NSScreen.screens.map { screen in
            let number = screen.deviceDescription[NSDeviceDescriptionKey("NSScreenNumber")] as? NSNumber
            return Display(id:number?.uint32Value ?? 0, frame:screen.frame, scale:screen.backingScaleFactor)
        }.sorted { $0.id < $1.id }
    }
    var changed: ((String) -> Void)?
    var releaseInput: (() -> Void)?
    var paused: Bool { context != nil || exitGuard.protecting }
    var available: Bool { !busy && !active }

    static func panel() -> NSPanel {
        let panel = CurtainPanel(contentRect: .zero, styleMask: [.borderless, .nonactivatingPanel],
                            backing: .buffered, defer: false)
        panel.level = NSWindow.Level(rawValue:Int(CGWindowLevelForKey(.popUpMenuWindow)) + 1)
        panel.collectionBehavior = [.canJoinAllSpaces,.fullScreenAuxiliary,.stationary,.ignoresCycle]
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
        shade.contentView = CurtainBackdrop(frame: .zero)
        controls.level = NSWindow.Level(rawValue:shade.level.rawValue + 1)
        controls.isOpaque = false
        controls.backgroundColor = .clear
        let bar = CurtainControls(frame: .zero)
        bar.reveal.target = self
        bar.reveal.action = #selector(reveal)
        bar.stop.target = self
        bar.stop.action = #selector(stop)
        controls.contentView = bar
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
        check()
        Task {
            // Recheck after WindowServer has updated the active Space and occlusion.
            try? await Task.sleep(for: .milliseconds(300))
            guard state.token == attempt else { return }
            check()
        }
    }

    @objc private func reset(_ notification: Notification) {
        if exitGuard.protecting {
            if notification.name == NSApplication.didChangeScreenParametersNotification { coverCurrentScreens() }
            return
        }
        if notification.name == NSApplication.didChangeScreenParametersNotification {
            guard active else { return }
            if !reconcileDisplays() { end("display"); return }
            spaceChanged(notification)
        } else {
            end("lost")
        }
    }
    static var localClick: Bool {
        guard let event = NSApp.currentEvent, event.type == .leftMouseUp else { return false }
        return event.cgEvent?.getIntegerValueField(.eventSourceUnixProcessID) == 0
    }

    @objc func reveal() {
        guard Self.localClick, context == nil else { return }
        let stopped = exitGuard.protecting
        let token = stopped ? nil : state.beginReveal()
        guard stopped || token != nil else { return }
        releaseInput?()
        // Pause remote input and let the system authentication UI receive local clicks.
        shade.ignoresMouseEvents = false
        pointerGuard?.authenticating = true
        let auth = LAContext()
        context = auth
        Task {
            let ok = try? await auth.evaluatePolicy(.deviceOwnerAuthentication,
                localizedReason: stopped ? "共享已停止。验证身份后在本机显示桌面。" : "在本机显示桌面，手机仍可查看和控制。")
            guard context === auth else { return }
            context = nil
            pointerGuard?.authenticating = false
            shade.ignoresMouseEvents = !stopped
            if let token, !state.finishReveal(token, approved: ok == true) {
                changed?("denied")
                return
            }
            if ok == true && exitGuard.release(owner: true) { clearPanels("local") }
        }
    }
    @objc private func stop() {
        if exitGuard.protecting {
            if Self.localClick && context == nil { protectAfterStop() }
        } else { end("stopped") }
    }

    private static func locked() -> Bool? {
        (CGSessionCopyCurrentDictionary() as? [String:Any])?["CGSSessionScreenIsLocked"] as? Bool
    }

    private func coverCurrentScreens() {
        let screens = NSScreen.screens
        guard let first = screens.first else { return }
        while otherShades.count < screens.count - 1 {
            let panel = Self.panel()
            panel.backgroundColor = .black
            panel.contentView = CurtainBackdrop(frame:.zero)
            otherShades.append(panel)
        }
        for (screen,panel) in zip(screens,[shade] + otherShades) {
            panel.ignoresMouseEvents = false
            panel.setFrame(Self.shadeFrame(screen.frame,screenCount:screens.count),display:true)
            panel.orderFrontRegardless()
        }
        controls.setFrame(CurtainControls.placement(in:first.visibleFrame),display:true)
        controls.orderFrontRegardless()
    }

    private func protectAfterStop() {
        guard exitGuard.requestLock() else { return }
        lockTask?.cancel()
        state.end()
        context?.invalidate()
        context = nil
        releaseInput?()
        let stop = stopSharing
        stopSharing = nil
        stop?()
        pointerGuard?.stop()
        pointerGuard = nil
        coverCurrentScreens()
        let bar = controls.contentView as? CurtainControls
        bar?.setStopped(waiting:true)
        // Request the system Lock Screen shortcut. Posting events is NOT proof
        // of a lock. Never dismiss the panels on a timer or on display sleep.
        if Self.locked() != true, AXIsProcessTrusted(),
           let down = CGEvent(keyboardEventSource:nil,virtualKey:12,keyDown:true),
           let up = CGEvent(keyboardEventSource:nil,virtualKey:12,keyDown:false) {
            down.flags = [.maskCommand,.maskControl]
            up.flags = down.flags
            down.post(tap:.cghidEventTap)
            up.post(tap:.cghidEventTap)
        }
        lockTask = Task { [weak self] in
            var ticks = 0
            while !Task.isCancelled, let self, self.exitGuard.protecting {
                if self.exitGuard.release(locked:Self.locked()) {
                    self.clearPanels("lost")
                    return
                }
                if ticks == 30 {
                    self.exitGuard.timeout()
                    bar?.setStopped(waiting:false)
                }
                ticks += 1
                try? await Task.sleep(for:.milliseconds(ticks < 30 ? 100 : 500))
            }
        }
    }

    func end(_ reason: String = "lost") {
        guard !exitGuard.protecting else { return }
        if !exitGuard.release(phone:reason == "phone") {
            protectAfterStop()
            return
        }
        clearPanels(reason)
    }

    private func clearPanels(_ reason:String) {
        lockTask?.cancel()
        lockTask = nil
        (controls.contentView as? CurtainControls)?.setSharing()
        coverageTask?.cancel()
        coverageTask = nil
        watchdog?.cancel()
        watchdog=nil
        sharedDisplay=nil
        layout.removeAll()
        let notify = changed
        changed = nil
        releaseInput = nil
        state.end()
        context?.invalidate()
        context = nil
        valid = nil
        stopSharing = nil
        pointerGuard?.stop()
        pointerGuard = nil
        shade.ignoresMouseEvents = true
        shade.orderOut(nil)
        controls.orderOut(nil)
        for panel in otherShades { panel.orderOut(nil) }
        otherShades.removeAll()
        notify?(failed ? "failed" : reason)
    }

    private func visibleHere(_ panel: NSPanel) -> Bool {
        panel.isVisible && panel.isOnActiveSpace && panel.occlusionState.contains(.visible)
    }

    private func coversScreens(authenticating:Bool = false) -> Bool {
        let panels = [shade] + otherShades
        let screens = NSScreen.screens
        return pointerGuard?.enabled == true && screens.count == panels.count &&
            screens.allSatisfy { screen in
                let expected = Self.shadeFrame(screen.frame,screenCount:screens.count)
                return panels.contains { $0.frame == expected && (authenticating ? $0.isVisible : visibleHere($0)) }
            }
    }

    func check() {
        guard let attempt = state.token else { return }
        guard reconcileDisplays() else { end("display"); return }
        state.check(valid: valid?() == true)
        guard active else { end(); return }
        guard state.visible else { return }
        guard pointerGuard?.enabled == true else { end(); return }
        // Authentication can obscure the controls. Never order panels over its sheet.
        let wasChecking = state.checkingCoverage
        state.checkSpace(shadeVisible: coversScreens(authenticating:paused),
                         controlsVisible: paused ? controls.isVisible : visibleHere(controls))
        guard active else { end(); return }
        if wasChecking != state.checkingCoverage { changed?("status") }
        guard state.checkingCoverage else {
            coverageTask?.cancel()
            coverageTask = nil
            return
        }
        if !paused {
            for panel in otherShades { panel.orderFrontRegardless() }
            shade.orderFrontRegardless()
            controls.orderFrontRegardless()
        }
        guard coverageTask == nil else { return }
        coverageTask = Task { [weak self] in
            try? await Task.sleep(for: .milliseconds(100))
            guard !Task.isCancelled, let self, self.state.token == attempt else { return }
            self.coverageTask = nil
            self.check()
        }
    }

    func begin(screen: NSScreen, id: CGDirectDisplayID, stream: SCStream, phone: String, remote: Bool,
               valid: @escaping () -> Bool, stop: @escaping () -> Void) {
        failed = true
        let auth = LAContext()
        guard available, remote || auth.canEvaluatePolicy(.deviceOwnerAuthentication, error: nil),
              let attempt = state.begin(eligible: valid()) else { end(); return }
        layout = Self.displays()
        sharedDisplay=id
        failed = false
        context = remote ? nil : auth
        self.valid = valid
        stopSharing = stop
        let frame = screen.frame
        // Keep buttons out of the phone's view of the Dock; only the shade covers it.
        let safe = screen.visibleFrame
        var bar = CurtainControls.placement(in:safe)
        bar.origin.x = max(safe.minX,min(floor(frame.midX - bar.width / 2),safe.maxX - bar.width))
        guard bar.width >= 236, frame.contains(bar) else { end("failed"); return }
        shade.setFrame(Self.shadeFrame(frame,screenCount:layout.count), display: false)
        for other in NSScreen.screens where other !== screen {
            let panel = Self.panel()
            panel.backgroundColor = .black
            panel.contentView = CurtainBackdrop(frame:.zero)
            panel.setFrame(other.frame, display:false)
            otherShades.append(panel)
        }
        controls.setFrame(bar, display: false)
        controls.contentView?.layoutSubtreeIfNeeded()
        changed?("status")
        Task {
            let ok = remote ? true : try? await auth.evaluatePolicy(.deviceOwnerAuthentication,
                localizedReason: "仅本次遮挡本机所有屏幕。手机 \(phone) 仍可查看和控制共享桌面。")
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
            guard excluded, valid(), screen.frame == frame else { failed = true; end(); return }
            let area = CurtainPointerArea(display:CGDisplayBounds(id), controls:controls.frame, screen:frame)
            let pointer = CurtainPointerGuard(area:area)
            guard pointer.start() else { failed = true; end(); return }
            pointerGuard = pointer
            exitGuard.covered()
            for panel in otherShades { panel.orderFrontRegardless() }
            shade.orderFrontRegardless()
            controls.orderFrontRegardless()
            // WindowServer may publish occlusion changes on the next run loop.
            for _ in 0..<20 {
                guard state.token == attempt else { return }
                guard valid(), screen.frame == frame else { end(); return }
                if coversScreens(), visibleHere(controls), state.show(attempt, excluded: excluded) {
                    watchdog=Task { [weak self] in
                        while !Task.isCancelled {
                            try? await Task.sleep(for:.milliseconds(500))
                            guard !Task.isCancelled, let self, self.state.token==attempt else {return}
                            self.check()
                        }
                    }
                    changed?(remote ? "phone" : "local")
                    return
                }
                try? await Task.sleep(for: .milliseconds(25))
            }
            if state.token == attempt { failed = true; end() }
        }
    }
}
