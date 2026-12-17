import AppKit
import Foundation
import ScreenCaptureKit
import ApplicationServices
import CoreMedia

// A private session socket carries the geometry and tightly packed BGRA frames.
final class Screen: NSObject, SCStreamOutput, SCStreamDelegate, @unchecked Sendable {
    let width: Int
    let height: Int
    private let lock = NSLock()
    private var viewers = [UUID:FrameSink]()
    private var latest: Data?
    private var stopped = false
    init(_ w: Int, _ h: Int) { width = w; height = h }

    func attach(_ id:UUID,output:FileHandle) throws {
        let viewer = try FrameSink(output)
        lock.lock()
        defer { lock.unlock() }
        guard !stopped else { throw CancellationError() }
        viewers[id] = viewer
        if let latest { viewer.send(latest) }
    }

    func detach(_ id:UUID) {
        lock.lock()
        defer { lock.unlock() }
        viewers.removeValue(forKey:id)?.stop()
    }

    func publish(_ bytes:Data) {
        lock.lock()
        defer { lock.unlock() }
        guard !stopped else { return }
        latest = bytes
        for viewer in viewers.values { viewer.send(bytes) }
    }

    func stream(_ stream: SCStream, didStopWithError error: Error) {
        lock.lock()
        defer { lock.unlock() }
        stopped = true
        for viewer in viewers.values { viewer.stop() }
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
    var x, y: Double?
    var value: String?
    func send(to bounds: CGRect) {
        switch kind {
        case "click", "right":
            guard let x, let y, (0...1).contains(x), (0...1).contains(y) else { return }
            let point = CGPoint(x: bounds.minX + x*(bounds.width-1), y: bounds.minY + y*(bounds.height-1))
            let right = kind == "right"
            let events: [CGEventType] = right ? [.rightMouseDown,.rightMouseUp] : [.leftMouseDown,.leftMouseUp]
            for type in events {
                CGEvent(mouseEventSource: nil, mouseType: type, mouseCursorPosition: point,
                        mouseButton: right ? .right : .left)?.post(tap: .cghidEventTap)
            }
        case "scroll":
            guard let y, abs(y) <= 600 else { return }
            CGEvent(scrollWheelEvent2Source: nil, units: .pixel, wheelCount: 1,
                    wheel1: Int32(y), wheel2: 0, wheel3: 0)?.post(tap: .cghidEventTap)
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
    func type(_ key: CGKeyCode, _ chars: [UInt16]) {
        for down in [true,false] {
            let event = CGEvent(keyboardEventSource: nil, virtualKey: key, keyDown: down)
            if !chars.isEmpty { event?.keyboardSetUnicodeString(stringLength: chars.count, unicodeString: chars) }
            event?.post(tap: .cghidEventTap)
        }
    }
}
