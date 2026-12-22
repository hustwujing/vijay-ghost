import AppKit
import Foundation
import ScreenCaptureKit
import ApplicationServices
import CoreMedia

// A private session socket carries the geometry and tightly packed BGRA frames.
final class Screen: NSObject, SCStreamOutput, SCStreamDelegate, @unchecked Sendable {
    @MainActor weak var captureStream: SCStream?
    let width: Int
    let height: Int
    private let lock = NSLock()
    private var viewers = [UUID:FrameSink]()
    private var latest: Data?
    enum Stop {
        case interrupted
        case terminal(DesktopFailure)
    }
    private var stopped: Stop?
    var stopReason: Stop? {
        lock.lock()
        defer { lock.unlock() }
        return stopped
    }
    private let header: Data
    init(_ w: Int, _ h: Int) {
        width = w
        height = h
        header = Data("[\(w),\(h)]\n".utf8)
    }

    func attach(_ id:UUID, viewer:FrameSink) {
        lock.lock()
        defer { lock.unlock() }
        guard stopped == nil else { return }
        viewers[id] = viewer
        // A new stream may supply just one frame on a static desktop. Consult
        // the shared cache after any old in-flight write, without queuing pixels.
        viewer.afterCurrentFrame { [weak self] in self?.sendLatest(to: id) }
    }

    private func sendLatest(to id: UUID) {
        lock.lock()
        defer { lock.unlock() }
        guard stopped == nil, let latest else { return }
        viewers[id]?.send(header: header, bytes: latest)
    }

    func detach(_ id:UUID) {
        lock.lock()
        defer { lock.unlock() }
        viewers.removeValue(forKey:id)
    }

    func publish(_ bytes:Data) {
        lock.lock()
        defer { lock.unlock() }
        guard stopped == nil else { return }
        latest = bytes
        for viewer in viewers.values { viewer.send(header:header, bytes:bytes) }
    }

    func stream(_ stream: SCStream, didStopWithError error: Error) {
        recordStop(error)
    }

    func recordStop(_ error: Error) {
        lock.lock()
        defer { lock.unlock() }
        // A display switch may interrupt the old stream before the geometry
        // changes. Explicit user and system stops must never restart capture.
        let code = (error as? SCStreamError)?.code
        if code == .userDeclined {
            stopped = .terminal(.screenPermissionRevoked)
        } else if code == .userStopped {
            stopped = .terminal(.captureStartFailed)
        } else if #available(macOS 15.0, *), code == .systemStoppedStream {
            stopped = .terminal(.captureStartFailed)
        } else { stopped = .interrupted }
    }
    func stream(_ stream: SCStream, didOutputSampleBuffer sample: CMSampleBuffer,
                of type: SCStreamOutputType) {
        guard sample.isValid, let buffer = sample.imageBuffer,
              CVPixelBufferGetWidth(buffer) == width, CVPixelBufferGetHeight(buffer) == height,
              let info = (CMSampleBufferGetSampleAttachmentsArray(sample, createIfNecessary: false)
                as? [[SCStreamFrameInfo: Any]])?.first,
              info[.status] as? Int == SCFrameStatus.complete.rawValue else { return }
        guard CVPixelBufferLockBaseAddress(buffer, .readOnly) == kCVReturnSuccess else { return }
        defer { CVPixelBufferUnlockBaseAddress(buffer, .readOnly) }
        guard let base = CVPixelBufferGetBaseAddress(buffer) else { return }
        let stride = CVPixelBufferGetBytesPerRow(buffer)
        var bytes = Data(capacity: width * height * 4)
        for y in 0..<height {
            bytes.append(base.advanced(by: stride*y).assumingMemoryBound(to: UInt8.self), count: width*4)
        }
        publish(bytes)
    }
}

struct Input: Decodable {
    let kind: String
    var payloadBytes: Int64?
    var editID: Int?
    var x, y: Double?
    var value: String?
}

// Check a remote editing shortcut without reading the text or clipboard data.
struct DesktopEditReceipt {
    let id: Int
    let pid: pid_t
    private let revision: Int?
    private let field: AXUIElement?
    private let previous: Selection?

    struct Selection: Equatable {
        let count, location, length: Int
        func replaced(by next: Selection) -> Bool {
            // A pure caret move is not an insertion.
            next.length == 0 && next.location > location &&
                next.count - count + length == next.location - location
        }
    }

    private static func focused(_ pid: pid_t) -> AXUIElement? {
        let app = AXUIElementCreateApplication(pid)
        AXUIElementSetMessagingTimeout(app, 0.04)
        var result: CFTypeRef?
        guard AXUIElementCopyAttributeValue(app, kAXFocusedUIElementAttribute as CFString, &result) == .success,
              let result, CFGetTypeID(result) == AXUIElementGetTypeID() else { return nil }
        return (result as! AXUIElement)
    }

    private static func selection(_ element: AXUIElement) -> Selection? {
        AXUIElementSetMessagingTimeout(element, 0.04)
        let attrs = [kAXSubroleAttribute, kAXNumberOfCharactersAttribute, kAXSelectedTextRangeAttribute]
        var values: CFArray?
        guard AXUIElementCopyMultipleAttributeValues(element, attrs as CFArray, [], &values) == .success,
              let items = values as? [AnyObject], items.count == 3,
              items[0] as? String != "AXSecureTextField",
              let count = items[1] as? Int, CFGetTypeID(items[2]) == AXValueGetTypeID() else { return nil }
        var range = CFRange()
        guard AXValueGetValue(items[2] as! AXValue, .cfRange, &range),
              range.location >= 0, range.length >= 0, range.location <= count,
              range.length <= count - range.location else { return nil }
        return Selection(count:count, location:range.location, length:range.length)
    }

    @MainActor init?(_ input: Input) {
        guard input.kind == "shortcut", let token = input.editID, (1...999999999).contains(token),
              let pid = NSWorkspace.shared.frontmostApplication?.processIdentifier,
              pid != getpid() else { return nil }
        self.id = token
        self.pid = pid
        switch input.value {
        case "Cmd+C", "Cmd+X":
            revision = NSPasteboard.general.changeCount
            field = nil
            previous = nil
        case "Cmd+V":
            guard let target = Self.focused(pid), let selection = Self.selection(target) else { return nil }
            field = target
            previous = selection
            revision = nil
        default: return nil
        }
    }

    @MainActor func confirmed() -> Bool {
        guard NSWorkspace.shared.frontmostApplication?.processIdentifier == pid else { return false }
        if let revision { return NSPasteboard.general.changeCount != revision }
        guard let field, let previous, let current = Self.focused(pid), CFEqual(field,current),
              let next = Self.selection(current) else { return false }
        return previous.replaced(by:next)
    }
}

// Never read AXValue, selected text, field names or the contents of a document.
enum DesktopTextFocus {
    static func classify(role:String, editable:Bool?, writable:Bool, secure:Bool,
                         frame:CGRect, point:CGPoint) -> String {
        guard !frame.isEmpty, frame.contains(point), editable != false else { return "none" }
        switch role {
        case "AXTextField", "AXSearchField", "AXTextArea", "AXComboBox":
            guard writable || editable == true || secure else { return "none" }
        case "AXWebArea", "AXGroup":
            guard editable == true else { return "none" }
        default: return "none"
        }
        return secure ? "secure" : "text"
    }

    static func inspect(pid:pid_t, point:CGPoint) -> String {
        let app=AXUIElementCreateApplication(pid)
        AXUIElementSetMessagingTimeout(app,0.12)
        func read(_ element:AXUIElement,_ key:String) -> CFTypeRef? {
            var value:CFTypeRef?
            guard AXUIElementCopyAttributeValue(element,key as CFString,&value) == .success else { return nil }
            return value
        }
        guard let focus=read(app,kAXFocusedUIElementAttribute),
              CFGetTypeID(focus)==AXUIElementGetTypeID() else { return "none" }
        let field=focus as! AXUIElement
        AXUIElementSetMessagingTimeout(field,0.12)
        guard let role=read(field,kAXRoleAttribute) as? String,
              read(field,kAXEnabledAttribute) as? Bool != false,
              let p=read(field,kAXPositionAttribute), let s=read(field,kAXSizeAttribute),
              CFGetTypeID(p)==AXValueGetTypeID(),CFGetTypeID(s)==AXValueGetTypeID() else {return "none"}
        var origin=CGPoint.zero,size=CGSize.zero
        guard AXValueGetValue(p as! AXValue,.cgPoint,&origin),
              AXValueGetValue(s as! AXValue,.cgSize,&size) else {return "none"}
        var settable=DarwinBoolean(false)
        let writable=AXUIElementIsAttributeSettable(field,kAXValueAttribute as CFString,&settable) == .success
            && settable.boolValue
        return classify(role:role,editable:read(field,"AXEditable") as? Bool,writable:writable,
            secure:read(field,kAXSubroleAttribute) as? String == "AXSecureTextField",
            frame:CGRect(origin:origin,size:size),point:point)
    }
}

@MainActor final class DesktopInput {
    let windows = DesktopWindows()
    private let post: (CGEvent) -> Void
    private let overview: () -> Bool
    private var held: CGPoint?

    init(post: @escaping (CGEvent) -> Void = { $0.post(tap: .cghidEventTap) },
         overview: @escaping () -> Bool = {
             NSWorkspace.shared.open(URL(fileURLWithPath: "/System/Applications/Mission Control.app"))
         }) {
        self.post = post
        self.overview = overview
    }

    private func mouse(_ type: CGEventType, _ point: CGPoint, clicks: Int64 = 1) {
        let right = type == .rightMouseDown || type == .rightMouseUp
        guard let event = CGEvent(mouseEventSource:nil, mouseType:type, mouseCursorPosition:point,
                                  mouseButton:right ? .right : .left) else { return }
        // A nil event source inherits the Mac's current modifier flags. In
        // particular, a prior Ctrl+Up must not turn a plain tap into Ctrl+click.
        event.flags = []
        event.setIntegerValueField(.mouseEventClickState, value:clicks)
        post(event)
    }

    func release() {
        guard let point = held else { return }
        held = nil
        mouse(.leftMouseUp, point)
    }

    func send(_ input: Input, to bounds: CGRect) {
        let kind = input.kind
        let value = input.value
        switch kind {
        case "move", "down", "drag", "up", "click", "right", "double":
            guard let x = input.x, let y = input.y, (0...1).contains(x), (0...1).contains(y),
                  bounds.width >= 1, bounds.height >= 1 else {
                if kind == "up" { release() }
                return
            }
            let point = CGPoint(x: bounds.minX + x*(bounds.width-1), y: bounds.minY + y*(bounds.height-1))
            switch kind {
            case "down":
                release()
                held = point
                mouse(.leftMouseDown, point)
            case "drag", "up":
                guard held != nil else { return }
                held = point
                if kind == "up" { release() } else { mouse(.leftMouseDragged, point) }
            case "move":
                if held == nil { mouse(.mouseMoved, point, clicks:0) }
            default:
                release()
                let right = kind == "right"
                for count: Int64 in 1...(kind == "double" ? 2 : 1) {
                    mouse(right ? .rightMouseDown : .leftMouseDown, point, clicks:count)
                    mouse(right ? .rightMouseUp : .leftMouseUp, point, clicks:count)
                }
            }
        case "scroll":
            let x = input.x ?? 0, y = input.y ?? 0
            guard x.isFinite, y.isFinite else { return }
            func pixels(_ v: Double) -> Int32 { Int32(max(-600,min(600,v))) }
            if let event = CGEvent(scrollWheelEvent2Source:nil, units:.pixel, wheelCount:2,
                                   wheel1:pixels(y), wheel2:pixels(x), wheel3:0) { event.flags = []; post(event) }
        case "shortcut":
            // Use the system launcher even if the user reassigned Control–Up.
            if value == "MissionControl" {
                if !overview() { type(126, [], .maskControl) }
                return
            }
            guard let value, value.utf8.count <= 32, value.utf8.allSatisfy({ $0 < 128 }) else { return }
            var parts = value.split(separator:"+", omittingEmptySubsequences:false)
            guard let name = parts.popLast(), let key = Self.keys[String(name)] else { return }
            var flags = CGEventFlags()
            for part in parts {
                guard let flag = Self.modifiers[String(part)], !flags.contains(flag) else { return }
                flags.insert(flag)
            }
            if key == 48 && flags.contains(.maskCommand) {
                switchApplication(flags)
            } else {
                type(key, [], flags)
            }
        case "key", "text":
            guard let value else { return }
            let keys: [String: CGKeyCode] = ["Enter":36, "Backspace":51, "Escape":53, "Tab":48]
            if kind == "key" {
                if let key = keys[value] { type(key, []) }
            } else if value.utf16.count <= 512 && !value.unicodeScalars.contains(where: CharacterSet.controlCharacters.contains) {
                for char in value { type(0, Array(String(char).utf16)) }
            }
        default: break
        }
    }
    private static let modifiers: [String:CGEventFlags] = [
        "Cmd":.maskCommand, "Ctrl":.maskControl, "Shift":.maskShift, "Alt":.maskAlternate, "Option":.maskAlternate
    ]
    private static let keys: [String:CGKeyCode] = [
        "A":0,"S":1,"D":2,"F":3,"H":4,"G":5,"Z":6,"X":7,"C":8,"V":9,"B":11,"Q":12,"W":13,
        "E":14,"R":15,"Y":16,"T":17,"1":18,"2":19,"3":20,"4":21,"6":22,"5":23,"9":25,
        "7":26,"8":28,"0":29,"O":31,"U":32,"I":34,"P":35,"L":37,"J":38,"K":40,"N":45,"M":46,
        "Enter":36,"Tab":48,"Space":49,"Backspace":51,"Escape":53,"Delete":117,
        "Left":123,"Right":124,"Down":125,"Up":126,"Home":115,"End":119,"PageUp":116,"PageDown":121
    ]

    // The macOS app switcher commits the selection on Command release.
    // Construct the entire sequence before posting so a failed allocation
    // cannot leave Command held.
    private func switchApplication(_ flags: CGEventFlags) {
        guard let down = CGEvent(keyboardEventSource:nil, virtualKey:55, keyDown:true),
              let tabDown = CGEvent(keyboardEventSource:nil, virtualKey:48, keyDown:true),
              let tabUp = CGEvent(keyboardEventSource:nil, virtualKey:48, keyDown:false),
              let up = CGEvent(keyboardEventSource:nil, virtualKey:55, keyDown:false) else { return }
        down.type = .flagsChanged
        up.type = .flagsChanged
        down.flags = .maskCommand
        tabDown.flags = flags
        tabUp.flags = flags
        up.flags = []
        for event in [down, tabDown, tabUp, up] { post(event) }
    }

    private func type(_ key: CGKeyCode, _ chars: [UInt16], _ flags: CGEventFlags = []) {
        for down in [true,false] {
            let event = CGEvent(keyboardEventSource: nil, virtualKey: key, keyDown: down)
            if !chars.isEmpty { event?.keyboardSetUnicodeString(stringLength: chars.count, unicodeString: chars) }
            if let event { event.flags = down ? flags : []; post(event) }
        }
    }
}

// Window actions are scoped to the frontmost app on the captured display.
// AX references and geometry stay on the Mac and expire with the controller.
@MainActor final class DesktopWindows {
    private struct Restore {
        let window: AXUIElement
        let previous: CGRect
        let filled: CGRect
        let screen: CGRect
    }
    private var history = [Restore]()
    private var armed: (window:AXUIElement, started:ContinuousClock.Instant, action:String, full:Bool)?
    private func attribute(_ item: AXUIElement, _ name: String) -> CFTypeRef? {
        var value: CFTypeRef?
        guard AXUIElementCopyAttributeValue(item, name as CFString, &value) == .success else { return nil }
        return value
    }
    private func element(_ item: AXUIElement, _ name: String) -> AXUIElement? {
        guard let ref = attribute(item,name), CFGetTypeID(ref) == AXUIElementGetTypeID() else { return nil }
        return (ref as! AXUIElement)
    }
    private func frame(_ item: AXUIElement) -> CGRect? {
        guard let p = attribute(item,kAXPositionAttribute), let s = attribute(item,kAXSizeAttribute),
              CFGetTypeID(p) == AXValueGetTypeID(), CFGetTypeID(s) == AXValueGetTypeID() else { return nil }
        var point = CGPoint.zero, size = CGSize.zero
        guard AXValueGetValue(p as! AXValue,.cgPoint,&point),
              AXValueGetValue(s as! AXValue,.cgSize,&size),
              size.width > 0, size.height > 0 else { return nil }
        return CGRect(origin:point,size:size)
    }
    static func usable(_ visible: CGRect, on screen: CGRect, captured: CGRect) -> CGRect {
        CGRect(x:captured.minX + visible.minX - screen.minX,
               y:captured.minY + screen.maxY - visible.maxY, width:visible.width,height:visible.height)
    }
    static func matches(_ a: CGRect, _ b: CGRect) -> Bool {
        abs(a.minX-b.minX)<2 && abs(a.minY-b.minY)<2 &&
            abs(a.width-b.width)<2 && abs(a.height-b.height)<2
    }
    private func resize(_ window: AXUIElement, _ rect: CGRect) -> Bool {
        var size=rect.size, point=rect.origin
        guard let s=AXValueCreate(.cgSize,&size), let p=AXValueCreate(.cgPoint,&point) else { return false }
        guard AXUIElementSetAttributeValue(window,kAXSizeAttribute as CFString,s) == .success,
              AXUIElementSetAttributeValue(window,kAXPositionAttribute as CFString,p) == .success else { return false }
        return AXUIElementSetAttributeValue(window,kAXSizeAttribute as CFString,s) == .success
    }
    private var scene=SlideScene()
    private var choices=[String:Choice]()
    private var transitioning=false
    static func screenTarget(_ action:String, full:Bool) -> Bool? {
        if action=="fullscreen" {return !full}
        if full && ["maximize","minimize","close"].contains(action) {return false}
        return nil
    }
    static func presentation(fullScreen:Bool, saved:Bool, frame:CGRect, area:CGRect) -> String {
        if fullScreen {return "fullscreen"}
        return saved || matches(frame,area) ? "maximized" : "normal"
    }
    private func unlocked() -> Bool {
        guard let session=CGSessionCopyCurrentDictionary() as? [String:Any] else {return false}
        return session[kCGSessionOnConsoleKey] as? Bool == true &&
               session[kCGSessionLoginDoneKey] as? Bool == true &&
               session["CGSSessionScreenIsLocked"] as? Bool != true
    }
    func perform(_ action: String, bounds: CGRect, authorized: () -> Bool) async -> String {
        guard !transitioning, authorized() else {return "busy"}
        let previousArm=armed
        armed=nil
        guard unlocked(),
              let app=NSWorkspace.shared.frontmostApplication,
              app.processIdentifier != getpid() else { return "unavailable" }
        // A presentation surface can sit above the focused editor without an
        // AX window of its own. Never resize or close that underlying document.
        let pid=app.processIdentifier
        if SlideScene.showing(app,on:bounds) {
            return scene.report("slideshow",pid:pid,bounds:bounds)
        }
        let target=AXUIElementCreateApplication(pid)
        AXUIElementSetMessagingTimeout(target,0.35)
        guard let window=element(target,kAXFocusedWindowAttribute),
              attribute(window,kAXRoleAttribute) as? String == kAXWindowRole,
              let rect=frame(window),
              bounds.contains(CGPoint(x:rect.midX,y:rect.midY)),
              let screen=NSScreen.screens.first(where: {
                  guard let id=$0.deviceDescription[NSDeviceDescriptionKey("NSScreenNumber")] as? NSNumber else {return false}
                  return CGDisplayBounds(id.uint32Value)==bounds
              }) else {
            return action=="status" ? scene.report("unavailable",pid:pid,bounds:bounds) : "unavailable"
        }
        let area=Self.usable(screen.visibleFrame,on:screen.frame,captured:bounds)
        let saved=history.first { CFEqual($0.window,window) && $0.screen==bounds && Self.matches(rect,$0.filled) }
        let full=attribute(window,"AXFullScreen") as? Bool == true
        if action=="status" {
            let value=Self.presentation(fullScreen:full,saved:saved != nil,frame:rect,area:area)
            return scene.report(value,pid:pid,bounds:bounds)
        }
        if action=="arm" || action=="armFull" {
            armed=(window,.now,action=="arm" ? "close":"fullscreen",full)
            return "armed"
        }
        guard ["close","minimize","maximize","fullscreen"].contains(action) else {return "unsupported"}
        if action=="close" || action=="fullscreen" {
            guard let arm=previousArm, arm.action==action, arm.full==full, CFEqual(arm.window,window),
                  arm.started.duration(to:.now) >= .milliseconds(450),
                  arm.started.duration(to:.now) < .seconds(4) else {return "cancelled"}
        }
        if let enter=Self.screenTarget(action,full:full) {
            // Space transitions are asynchronous. Keep the original AX object;
            // never run a deferred command on whichever window happens to be frontmost.
            transitioning=true
            defer { transitioning=false }
            var writable=DarwinBoolean(false)
            guard AXUIElementIsAttributeSettable(window,"AXFullScreen" as CFString,&writable) == .success,
                  writable.boolValue,
                  AXUIElementSetAttributeValue(window,"AXFullScreen" as CFString,
                      enter ? kCFBooleanTrue : kCFBooleanFalse) == .success
                else {return enter ? "unsupported" : "fullscreenUnsupported"}
            var ready=false
            for attempt in 0..<20 {
                try? await Task.sleep(for:.milliseconds(100))
                guard !Task.isCancelled, authorized(), unlocked(),
                      NSWorkspace.shared.frontmostApplication?.processIdentifier==app.processIdentifier
                    else {return "cancelled"}
                if let focused=element(target,kAXFocusedWindowAttribute), !CFEqual(focused,window) {return "cancelled"}
                if attempt>=4, attribute(window,"AXFullScreen") as? Bool == enter,
                   let focused=element(target,kAXFocusedWindowAttribute),CFEqual(focused,window),
                   let current=frame(window), bounds.contains(CGPoint(x:current.midX,y:current.midY)) {
                    ready=true
                    break
                }
            }
            guard ready else {return "cancelled"}
            if enter {return "fullscreen"}
            if action=="maximize" || action=="fullscreen" {
                guard let current=frame(window) else {return "unavailable"}
                let wasFilled=history.contains { CFEqual($0.window,window) && $0.screen==bounds && Self.matches($0.filled,current) }
                let usable=Self.usable(screen.visibleFrame,on:screen.frame,captured:bounds)
                return wasFilled || Self.matches(current,usable) ? "maximized" : "restored"
            }
        }
        switch action {
        case "close":
            guard let button=element(window,kAXCloseButtonAttribute),
                  AXUIElementPerformAction(button,kAXPressAction as CFString) == .success else {return "unsupported"}
            return "closed"
        case "minimize":
            return AXUIElementSetAttributeValue(window,kAXMinimizedAttribute as CFString,kCFBooleanTrue) == .success ? "minimized":"unsupported"
        case "maximize":
            guard !area.isEmpty else {return "unavailable"}
            let restoring = saved != nil || Self.matches(rect,area)
            let desired=saved?.previous ?? (restoring ? area.insetBy(dx:area.width/10,dy:area.height/10) : area)
            guard resize(window,desired), let actual=frame(window), !Self.matches(actual,rect) else {
                if let changed=frame(window), !Self.matches(changed,rect) { _=resize(window,rect) }
                return "unsupported"
            }
            history.removeAll{CFEqual($0.window,window)}
            if restoring {return "restored"}
            if history.count>=32 {history.removeFirst()}
            history.append(Restore(window:window,previous:rect,filled:actual,screen:bounds))
            return "maximized"
        default: return "unsupported"
        }
    }
}

// Only explicit requests from the authorized controller enumerate windows.
// Handles expire and are resolved locally; neither PID nor title is logged.
extension DesktopWindows {
    static func sceneHint(bounds:CGRect) -> String {
        guard let app=NSWorkspace.shared.frontmostApplication else {return "auto"}
        let hint:String
        switch app.bundleIdentifier?.lowercased() {
        case "org.videolan.vlc", "com.colliderli.iina", "com.apple.quicktimeplayerx": hint="video"
        case "com.apple.preview","com.adobe.reader","com.adobe.acrobat.pro","com.microsoft.word": hint="document"
        case "com.microsoft.vscode","com.apple.dt.xcode","com.jetbrains.intellij","com.sublimetext.4": hint="code"
        default:return "auto"
        }
        let target=AXUIElementCreateApplication(app.processIdentifier)
        AXUIElementSetMessagingTimeout(target,0.05)
        let inspector=DesktopWindows()
        guard let w=inspector.element(target,kAXFocusedWindowAttribute),let rect=inspector.frame(w),
              bounds.contains(CGPoint(x:rect.midX,y:rect.midY)) else {return "auto"}
        return hint
    }

    func focusRect(_ bounds:CGRect) -> [Int] {
        guard unlocked(), let app=NSWorkspace.shared.frontmostApplication,
              app.processIdentifier != getpid(), !SlideScene.showing(app,on:bounds) else {return []}
        let ax=AXUIElementCreateApplication(app.processIdentifier)
        AXUIElementSetMessagingTimeout(ax,0.08)
        guard let w=element(ax,kAXFocusedWindowAttribute),let box=frame(w),
              bounds.contains(CGPoint(x:box.midX,y:box.midY)) else {return []}
        let crop=box.insetBy(dx:-10,dy:-10).intersection(bounds)
        guard crop.width>=80,crop.height>=50 else {return []}
        return [(crop.minX-bounds.minX)/bounds.width,(crop.minY-bounds.minY)/bounds.height,
                crop.width/bounds.width,crop.height/bounds.height].map {Int(($0*10000).rounded())}
    }

    private struct Choice {
        let app:NSRunningApplication
        let window:AXUIElement
        let bounds:CGRect
        let expiry:ContinuousClock.Instant
    }

    func chooseWindow(_ command:String, bounds:CGRect) -> [String:Any] {
        let stale:[String:Any]=["kind":"selected","ok":false]
        guard unlocked(), !transitioning else {return stale}
        if command != "list" {
            let token=String(command.dropFirst(6))
            guard let choice=choices[token],choice.expiry > .now,choice.bounds==bounds,
                  !choice.app.isTerminated,let rect=frame(choice.window),
                  bounds.contains(CGPoint(x:rect.midX,y:rect.midY)) else {return stale}
            choices.removeAll()
            if attribute(choice.window,kAXMinimizedAttribute) as? Bool == true {
                guard AXUIElementSetAttributeValue(choice.window,kAXMinimizedAttribute as CFString,kCFBooleanFalse) == .success else {return stale}
            }
            guard choice.app.activate(options:[.activateIgnoringOtherApps]),
                  AXUIElementPerformAction(choice.window,kAXRaiseAction as CFString) == .success else {return stale}
            return ["kind":"selected","ok":true]
        }
        choices.removeAll()
        let start=ContinuousClock.now
        let apps=NSWorkspace.shared.runningApplications.filter { $0.activationPolicy == .regular && !$0.isTerminated && $0.processIdentifier != getpid() }
        var rows=[[String:String]]()
        for app in apps.sorted(by:{ $0.isActive && !$1.isActive }) {
            if rows.count>=32 || start.duration(to:.now) > .milliseconds(450) {break}
            let target=AXUIElementCreateApplication(app.processIdentifier)
            AXUIElementSetMessagingTimeout(target,0.05)
            guard let list=attribute(target,kAXWindowsAttribute) as? [AXUIElement] else {continue}
            for item in list.prefix(32) {
                AXUIElementSetMessagingTimeout(item,0.05)
                if rows.count>=32 || start.duration(to:.now) > .milliseconds(450) {break}
                guard attribute(item,kAXRoleAttribute) as? String == kAXWindowRole,let rect=frame(item),
                      bounds.contains(CGPoint(x:rect.midX,y:rect.midY)) else {continue}
                let token=UUID().uuidString.lowercased()
                choices[token]=Choice(app:app,window:item,bounds:bounds,expiry:start + .seconds(30))
                let title=attribute(item,kAXTitleAttribute) as? String ?? ""
                rows.append(["id":token,"app":String((app.localizedName ?? "应用").prefix(32)),
                             "title":String(title.prefix(72))])
            }
        }
        return ["kind":"windows","items":rows]
    }
}
