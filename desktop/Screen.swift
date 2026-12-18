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
    var x, y: Double?
    var value: String?
}

@MainActor final class DesktopInput {
    private let post: (CGEvent) -> Void
    private var held: CGPoint?

    init(post: @escaping (CGEvent) -> Void = { $0.post(tap: .cghidEventTap) }) {
        self.post = post
    }

    private func mouse(_ type: CGEventType, _ point: CGPoint, clicks: Int64 = 1) {
        let right = type == .rightMouseDown || type == .rightMouseUp
        guard let event = CGEvent(mouseEventSource:nil, mouseType:type, mouseCursorPosition:point,
                                  mouseButton:right ? .right : .left) else { return }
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
                                   wheel1:pixels(y), wheel2:pixels(x), wheel3:0) { post(event) }
        case "shortcut":
            guard let value, value.utf8.count <= 32, value.utf8.allSatisfy({ $0 < 128 }) else { return }
            var parts = value.split(separator:"+", omittingEmptySubsequences:false)
            guard let name = parts.popLast(), let key = Self.keys[String(name)] else { return }
            var flags = CGEventFlags()
            for part in parts {
                guard let flag = Self.modifiers[String(part)], !flags.contains(flag) else { return }
                flags.insert(flag)
            }
            type(key, [], flags)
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

    private func type(_ key: CGKeyCode, _ chars: [UInt16], _ flags: CGEventFlags = []) {
        for down in [true,false] {
            let event = CGEvent(keyboardEventSource: nil, virtualKey: key, keyDown: down)
            if !chars.isEmpty { event?.keyboardSetUnicodeString(stringLength: chars.count, unicodeString: chars) }
            if let event { event.flags = flags; post(event) }
        }
    }
}
