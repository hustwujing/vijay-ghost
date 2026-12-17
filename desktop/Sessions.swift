import Foundation
import ScreenCaptureKit

final class DesktopSession {
    let id = UUID()
    let output: FileHandle
    let control: Bool
    var phone: TrustedPhone?
    var connected = false
    var stopping = false
    var rate = 0.0
    var latency = -1.0
    var status = "验证密码"
    let started = Date()
    init(_ output: FileHandle, control: Bool) {
        self.output = output
        self.control = control
    }
    var label: String { (phone?.code ?? "待验证") + (control ? " · 控制" : " · 查看") }
    func stop() {
        guard !stopping else { return }
        stopping = true
        shutdown(output.fileDescriptor, SHUT_RDWR)
    }
}

@MainActor final class Sessions {
    private(set) var all: [UUID:DesktopSession] = [:]
    private(set) var controller: UUID?
    func add(_ session:DesktopSession) { all[session.id] = session }

    // Reserve only after authentication. All ownership transitions run on the main actor.
    func reserve(_ session:DesktopSession) -> Bool {
        guard all[session.id] === session, session.phone != nil, !session.stopping else { return false }
        guard session.control else { return true }
        guard controller == nil || controller == session.id else { return false }
        controller = session.id
        return true
    }

    func acceptsInput(_ session:DesktopSession) -> Bool {
        controller == session.id && session.control && session.connected && !session.stopping &&
            all[session.id] === session
    }

    func remove(_ session:DesktopSession) {
        if controller == session.id { controller = nil }
        all.removeValue(forKey:session.id)
    }

    func revoke(_ fingerprint:Data) {
        for session in all.values where session.phone?.fingerprint == fingerprint { session.stop() }
    }
}

// Each consumer has one in-flight frame. A slow socket cannot block the other viewers.
final class FrameSink: @unchecked Sendable {
    private let busy = DispatchSemaphore(value:1)
    private let queue = DispatchQueue(label:"relay.frame")
    private let file:FileHandle
    init(_ file:FileHandle) throws {
        let fd = dup(file.fileDescriptor)
        guard fd >= 0 else { throw CocoaError(.fileWriteUnknown) }
        self.file = FileHandle(fileDescriptor:fd,closeOnDealloc:true)
    }
    func send(_ data:Data) {
        guard busy.wait(timeout:.now()) == .success else { return }
        queue.async { [self] in
            defer { busy.signal() }
            do { try file.write(contentsOf:data) }
            catch { shutdown(file.fileDescriptor,SHUT_RDWR) }
        }
    }
    func stop() { shutdown(file.fileDescriptor,SHUT_RDWR) }
}

@MainActor final class CaptureHub {
    struct Source {
        let display: CGDirectDisplayID
        let bounds: CGRect
        let stream: SCStream
        let screen: Screen
    }
    private var starting: Task<Source,Error>?
    private var source: Source?
    private var consumers = Set<UUID>()

    func attach(_ session:DesktopSession) async throws -> Source {
        consumers.insert(session.id)
        if starting == nil {
            starting = Task { try await Self.start() }
        }
        let current = try await starting!.value
        source = current
        guard !session.stopping else { throw CancellationError() }
        try session.output.write(contentsOf:Data("[\(current.screen.width),\(current.screen.height)]\n".utf8))
        try current.screen.attach(session.id,output:session.output)
        return current
    }

    func detach(_ id:UUID) {
        guard consumers.remove(id) != nil else { return }
        source?.screen.detach(id)
        if consumers.isEmpty {
            let previous = source
            source = nil
            starting = nil
            if let previous { Task { try? await previous.stream.stopCapture() } }
        }
    }

    private static func start() async throws -> Source {
        let content = try await SCShareableContent.excludingDesktopWindows(false,onScreenWindowsOnly:false)
        let id = CGMainDisplayID()
        guard let display = content.displays.first(where: { $0.displayID == id }) else { throw CocoaError(.fileNoSuchFile) }
        let bounds = CGDisplayBounds(id)
        let cfg = SCStreamConfiguration()
        let scale = min(1.0,1024.0 / Double(max(display.width,display.height)))
        cfg.width = Int((Double(display.width)*scale/2).rounded())*2
        cfg.height = Int((Double(display.height)*scale/2).rounded())*2
        cfg.minimumFrameInterval = CMTime(value:1,timescale:20)
        cfg.queueDepth = 3
        cfg.pixelFormat = kCVPixelFormatType_32BGRA
        cfg.showsCursor = true
        cfg.capturesAudio = false
        let screen = Screen(cfg.width,cfg.height)
        let filter = SCContentFilter(display:display,excludingWindows:[])
        let stream = SCStream(filter:filter,configuration:cfg,delegate:screen)
        try stream.addStreamOutput(screen,type:.screen,sampleHandlerQueue:DispatchQueue(label:"relay.screen"))
        try await stream.startCapture()
        return Source(display:id,bounds:bounds,stream:stream,screen:screen)
    }
}
