import Foundation
import ScreenCaptureKit
import AppKit

enum InputDisposition: Equatable {
    case sound, rejectSound(String), resetClipboard(Int?), drop, forward
}

@MainActor final class SoundConsent {
    // Revocations must survive owner authentication and capture filter changes.
    func route(_ input: Input, paused: Bool, eligible: @autoclosure () -> Bool) -> InputDisposition {
        if input.kind == "audio", let token = input.value,
           (1...9).contains(token.utf8.count), token.utf8.allSatisfy({ (48...57).contains($0) }) {
            request(token, eligible: !paused && eligible())
            return token != "0" && self.token == nil ? .rejectSound(token) : .sound
        }
        if input.kind == "clipboard" {
            guard let value = input.value else { return .resetClipboard(nil) }
            let fields = value.components(separatedBy: ":")
            if fields.count == 5 && fields[1] == "-2" && fields[2] == "0", let id = Int(fields[0]) {
                return .resetClipboard(id)
            }
        }
        return paused || invalidate != nil ? .drop : .forward
    }

    private(set) var token: String?
    private var latest = 0
    private var cancel: (() -> Void)?
    var active: Bool { cancel != nil }
    var ended: ((String) -> Void)?
    var invalidate: (() -> Void)?
    func check(_ eligible: Bool) {
        if !eligible, let revoked = token {
            token = nil
            invalidate?()
            invalidate = nil
            cancel?()
            cancel = nil
            ended?(revoked)
        }
    }
    func request(_ value: String, eligible: Bool) {
        check(false)
        guard eligible, let sequence = Int(value), sequence > latest else { return }
        latest = sequence
        token = value
    }
    func approve(_ value: String, eligible: Bool, start: () -> () -> Void) {
        check(eligible)
        guard token == value, !active else { return }
        cancel = start()
    }
}

// Only an audio output is registered. Never attach to the shared video fan-out.
private final class SoundOutput: NSObject, SCStreamOutput, SCStreamDelegate, @unchecked Sendable {
    let token: String
    let sink: FrameSink
    let failed: @MainActor @Sendable () -> Void
    private let lock = NSLock()
    private var live = true
    init(_ token: String, _ sink: FrameSink, failed: @escaping @MainActor @Sendable () -> Void) {
        self.token = token
        self.sink = sink
        self.failed = failed
    }
    func revoke() { lock.withLock { live = false } }
    var enabled: Bool { lock.withLock { live } }
    func fail() {
        guard enabled else { return }
        revoke()
        Task { @MainActor in failed() }
    }
    func stream(_ stream: SCStream, didStopWithError error: Error) { fail() }
    func stream(_ stream: SCStream, didOutputSampleBuffer sample: CMSampleBuffer,
                of type: SCStreamOutputType) {
        guard enabled, type == .audio, sample.isValid, sample.dataReadiness == .ready else { return }
        let count = sample.numSamples
        guard (1...4096).contains(count),
              let format = sample.formatDescription?.audioStreamBasicDescription,
              format.mFormatID == kAudioFormatLinearPCM, format.mSampleRate == 48000,
              format.mChannelsPerFrame == 1, format.mBitsPerChannel == 32,
              format.mFormatFlags & kAudioFormatFlagIsFloat != 0,
              let block = sample.dataBuffer, block.dataLength == count * 4 else { fail(); return }
        var samples = [Float](repeating: 0, count: count)
        guard samples.withUnsafeMutableBytes({ bytes in
            CMBlockBufferCopyDataBytes(block, atOffset: 0, dataLength: bytes.count,
                                       destination: bytes.baseAddress!)
        }) == noErr else { fail(); return }
        let pcm = samples.map { Int16(($0.isFinite ? min(1, max(-1, $0)) : 0) * 32767).littleEndian }
        sink.audio(self, pcm.withUnsafeBytes { Data($0) })
    }
}

@MainActor final class DesktopSession {
    let id = UUID()
    var diagnostics: DesktopSessionLog?
    let output: FileHandle
    let sound = SoundConsent()
    let inputDevice = DesktopInput()
    var focusCheck: Task<Void,Never>?
    var editCheck: Task<Void,Never>?
    let control: Bool
    var phone: TrustedPhone?
    var checkedAutoCurtain = false
    var connected = false
    var stopping = false
    var onStop: (() -> Void)?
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
        focusCheck?.cancel()
        editCheck?.cancel()
        inputDevice.release()
        sound.check(false)
        stopping = true
        shutdown(output.fileDescriptor, SHUT_RDWR)
        onStop?()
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
        session.sound.check(false)
        session.inputDevice.release()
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
    private let diagnostics: DesktopSessionLog?
    private var sentFirstFrame = false
    init(_ file:FileHandle, diagnostics: DesktopSessionLog? = nil) throws {
        self.diagnostics = diagnostics
        let fd = dup(file.fileDescriptor)
        guard fd >= 0 else { throw CocoaError(.fileWriteUnknown) }
        self.file = FileHandle(fileDescriptor:fd,closeOnDealloc:true)
    }
    func afterCurrentFrame(_ action: @escaping @Sendable () -> Void) {
        queue.async(execute: action)
    }
    private let editSlot = DispatchSemaphore(value: 1)
    private let clipboardSlot = DispatchSemaphore(value: 1)
    private let resetSlot = DispatchSemaphore(value: 1)
    private let displaySlot = DispatchSemaphore(value: 1)
    private let curtainSlots = DispatchSemaphore(value: 16)
    private let windowSlots = DispatchSemaphore(value: 4)
    func focusResult(_ token:Int, _ kind:String) {
        guard windowSlots.wait(timeout:.now()) == .success else {return}
        queue.async { [self] in
            defer {windowSlots.signal()}
            do {try file.write(contentsOf:Data("VG-FOCUS \(token) \(kind)\n".utf8))}
            catch {stop()}
        }
    }
    func tools(_ body:Data) {
        guard body.count<=32768,windowSlots.wait(timeout:.now()) == .success else {return}
        queue.async { [self] in
            defer {windowSlots.signal()}
            do {try file.write(contentsOf:Data("VG-TOOLS \(body.count)\n".utf8)+body)}
            catch {stop()}
        }
    }
    func windowResult(_ value:String) {
        guard windowSlots.wait(timeout:.now()) == .success else {return}
        queue.async { [self] in
            defer { windowSlots.signal() }
            do { try file.write(contentsOf:Data("VG-WINDOW \(value)\n".utf8)) }
            catch {stop()}
        }
    }
    func curtain(_ state: String, _ reason: String) {
        guard curtainSlots.wait(timeout: .now()) == .success else { return }
        queue.async { [self] in
            defer { curtainSlots.signal() }
            do { try file.write(contentsOf: Data("VG-CURTAIN \(state) \(reason)\n".utf8)) }
            catch { stop() }
        }
    }

    func display(_ value: String) {
        guard displaySlot.wait(timeout: .now()) == .success else { stop(); return }
        queue.async { [self] in
            defer { displaySlot.signal() }
            do { try file.write(contentsOf: Data("VG-DISPLAY \(value)\n".utf8)) }
            catch { stop() }
        }
    }

    func sendClipboard(_ value: String) {
        // Request zero is reserved for notices, never a clipboard transfer.
        let slot = value == "0:0:-" ? resetSlot : (value.hasPrefix("0:") ? editSlot : clipboardSlot)
        guard slot.wait(timeout: .now()) == .success else { return }
        queue.async { [self] in
            defer { slot.signal() }
            do {
                try file.write(contentsOf: Data("VG-CLIP \(value.utf8.count)\n\(value)".utf8))
            } catch { stop() }
        }
    }
    private let soundSlots = DispatchSemaphore(value: 4)
    fileprivate func audio(_ output: SoundOutput, _ bytes: Data) {
        guard soundSlots.wait(timeout: .now()) == .success else { return }
        let expiry = ContinuousClock.now.advanced(by: .milliseconds(120))
        queue.async { [self] in
            defer { soundSlots.signal() }
            guard output.enabled, ContinuousClock.now < expiry else { return }
            do { try file.write(contentsOf: Data("VG-AUDIO \(output.token) \(bytes.count)\n".utf8) + bytes) }
            catch { stop() }
        }
    }
    private let soundEndSlots = DispatchSemaphore(value: 4)
    func soundEnded(_ token: String) {
        guard soundEndSlots.wait(timeout: .now()) == .success else { stop(); return }
        queue.async { [self] in
            defer { soundEndSlots.signal() }
            do { try file.write(contentsOf: Data("VG-AUDIO \(token) 0\n".utf8)) }
            catch { stop() }
        }
    }
    func send(header: Data, bytes: Data) {
        guard busy.wait(timeout:.now()) == .success else { return }
        queue.async { [self] in
            defer { busy.signal() }
            do {
                try file.write(contentsOf:header)
                try file.write(contentsOf:bytes)
                if !sentFirstFrame {
                    sentFirstFrame = true
                    diagnostics?.record(.info, .capture, .firstFrame)
                }
                diagnostics?.media(.capture, bytesIn: 0, bytesOut: Int64(bytes.count), frames: 1)
            } catch { stop() }
        }
    }
    func finish(_ failure: DesktopFailure) {
        // Serialize the terminal message behind any in-flight pixels. A stalled
        // reader must not hold the session open indefinitely.
        queue.async { [self] in
            try? file.write(contentsOf:Data((DesktopStatusProtocol.encode(failure:failure) + "\n").utf8))
            stop()
        }
        DispatchQueue.global().asyncAfter(deadline:.now() + 1) { [weak self] in self?.stop() }
    }
    func stop() { shutdown(file.fileDescriptor,SHUT_RDWR) }
}

struct CaptureStartError: Error {
    let failure: DesktopFailure
    init(_ failure: DesktopFailure) { self.failure = failure }
}

@MainActor final class CaptureHub {
    struct Source {
        let display: CGDirectDisplayID
        let bounds: CGRect
        let screen: Screen
        let stop: @MainActor () -> Void
    }

    private struct Pending {
        let session: DesktopSession
        let result: CheckedContinuation<Result<Source, CaptureStartError>, Never>
    }

    private struct Viewer {
        let session: DesktopSession
        let sink: FrameSink
    }

    typealias StartCapture = @MainActor () async throws -> Source

    private let environment: DesktopEnvironmentReading
    private let lease: DesktopPowerLease
    private let now: () -> ContinuousClock.Instant
    private let sleep: (Duration) async throws -> Void
    private var selected: CGDirectDisplayID?
    private var waiting: String?
    private var offered: (String, [CGDirectDisplayID])?
    private let displays: () -> [CGDirectDisplayID]

    private static func activeDisplays() -> [CGDirectDisplayID] {
        var ids = [CGDirectDisplayID](repeating: 0, count: 9)
        var count: UInt32 = 0
        guard CGGetActiveDisplayList(9, &ids, &count) == .success, count <= 8 else { return [] }
        return Array(ids.prefix(Int(count)))
    }

    func options(_ peer: DesktopSession, alone: Bool) -> String {
        offered = nil
        let ids = displays()
        guard alone, peer.control, viewers.count == 1, viewers[peer.id] != nil,
              pending.isEmpty, starting == nil, waiting == nil,
              let source, let index = ids.firstIndex(of: source.display) else { return "none" }
        if ids.count == 1 { return "single" }
        let token = UUID().uuidString
        offered = (token, ids)
        return "list:\(token):\(ids.count):\(index + 1)"
    }

    private var previewBusy=false
    func preview(_ peer:DesktopSession, token:String, allowed:@escaping @MainActor ()->Bool){
        guard !previewBusy,let (offer,ids)=offered,offer==token,allowed() else {return}
        previewBusy=true
        Task { @MainActor [weak self,weak peer] in
            guard let self else {return}
            defer {self.previewBusy=false}
            guard let peer, let all=try? await SCShareableContent.excludingDesktopWindows(true,onScreenWindowsOnly:false) else {return}
            for (i,id) in ids.enumerated(){
                guard self.offered?.0==token,self.displays()==ids,allowed(),
                      let display=all.displays.first(where:{$0.displayID==id}) else {return}
                let image:CGImage?
                if #available(macOS 14.0, *) {
                    let config=SCStreamConfiguration()
                    config.width=176
                    config.height=max(1,min(240,176*display.height/max(1,display.width)))
                    config.showsCursor=false
                    image=try? await SCScreenshotManager.captureImage(
                        contentFilter:SCContentFilter(display:display,excludingWindows:[]),configuration:config)
                } else {
                    return // macOS 13 retains numbered display selection.
                }
                guard let image, self.offered?.0==token, self.displays()==ids,allowed() else {return}
                let width=176,height=max(1,min(240,176*image.height/max(1,image.width)))
                guard let ctx=CGContext(data:nil,width:width,height:height,bitsPerComponent:8,bytesPerRow:0,
                    space:CGColorSpaceCreateDeviceRGB(),bitmapInfo:CGImageAlphaInfo.noneSkipLast.rawValue) else {continue}
                ctx.draw(image,in:CGRect(x:0,y:0,width:width,height:height))
                guard let scaled=ctx.makeImage(),let jpeg=NSBitmapImageRep(cgImage:scaled)
                    .representation(using:.jpeg,properties:[.compressionFactor:0.55]), jpeg.count<=18000 else {continue}
                self.tools(peer,["kind":"preview","token":token,"index":i+1,"jpeg":jpeg.base64EncodedString()])
                try? await Task.sleep(for:.milliseconds(80))
            }
        }
    }

    func select(_ peer: DesktopSession, _ value: String, alone: Bool) -> Bool {
        guard alone, peer.control, viewers.count == 1, viewers[peer.id] != nil,
              pending.isEmpty, starting == nil, waiting == nil,
              let (token, ids) = offered, ids == displays(),
              let index = ids.indices.first(where: { value == "\(token):\($0 + 1)" }),
              ids[index] != source?.display else { return false }
        offered = nil
        selected = ids[index]
        waiting = token
        peer.inputDevice.release()
        start()
        return true
    }

    func presented(_ peer: DesktopSession, _ token: String) {
        if viewers[peer.id] != nil, peer.control, starting == nil, waiting == token { waiting = nil }
    }

    func displayCommand(_ peer: DesktopSession, _ value: String, alone: Bool) {
        guard let sink = viewers[peer.id]?.sink else { return }
        if value == "list" { sink.display(options(peer, alone: alone)) }
        else if value.hasPrefix("seen:") { presented(peer, String(value.dropFirst(5))) }
        else if !select(peer, value, alone: alone) { sink.display("denied") }
    }

    private var geometry: () -> (CGDirectDisplayID, CGRect)
    private var discover: @MainActor () async throws -> StartCapture?
    private let waitUntil: @MainActor (ContinuousClock.Instant) async throws -> Void
    private var pending: [UUID: Pending] = [:]
    func reportCurtain(_ state: String, _ reason: String, to peer: DesktopSession) {
        viewers[peer.id]?.sink.curtain(state, reason)
    }
    func tools(_ peer:DesktopSession, _ body:[String:Any]){
        guard let payload=try? JSONSerialization.data(withJSONObject:body) else {return}
        viewers[peer.id]?.sink.tools(payload)
    }
    func windowResult(_ peer: DesktopSession, value:String) {
        guard let sink=viewers[peer.id]?.sink else {return}
        sink.windowResult(value)
    }
    func focusResult(_ peer:DesktopSession, token:Int, kind:String) {
        viewers[peer.id]?.sink.focusResult(token,kind)
    }

    func rejectSound(_ peer: DesktopSession, token: String) { viewers[peer.id]?.sink.soundEnded(token) }

    func approveSound(_ peer: DesktopSession, token: String, eligible: Bool) {
        guard let sink = viewers[peer.id]?.sink, let id = source?.display else { return }
        peer.sound.approve(token, eligible: eligible && inputBounds(for: peer) != nil) {
            let output = SoundOutput(token, sink) { [weak peer] in
                if peer?.sound.token == token { peer?.sound.check(false) }
            }
            var current: SCStream?
            let task = Task { @MainActor in
                do {
                    let content = try await SCShareableContent.excludingDesktopWindows(false, onScreenWindowsOnly: true)
                    guard output.enabled, let display = content.displays.first(where: { $0.displayID == id })
                    else { output.fail(); return }
                    let cfg = SCStreamConfiguration()
                    cfg.capturesAudio = true
                    cfg.excludesCurrentProcessAudio = true
                    cfg.channelCount = 1
                    cfg.sampleRate = 48000
                    let filter = SCContentFilter(display: display, excludingWindows: [])
                    let stream = SCStream(filter: filter, configuration: cfg, delegate: output)
                    current = stream
                    try stream.addStreamOutput(output, type: .audio, sampleHandlerQueue: DispatchQueue(label: "relay.audio"))
                    try await stream.startCapture()
                    if !output.enabled { try? await stream.stopCapture() }
                } catch { output.fail() }
            }
            return {
                output.revoke()
                task.cancel()
                if let stream = current { Task { try? await stream.stopCapture() } }
            }
        }
    }

    func sendClipboard(_ value: String, to peer: DesktopSession) {
        viewers[peer.id]?.sink.sendClipboard(value)
    }
    private var viewers: [UUID: Viewer] = [:]
    private var starting: Task<Void, Never>?
    private var expiry: Task<Void, Never>?
    private var awaitingPoll = false
    private var captureAnnounced = false
    var curtainReset: (() -> Void)?
    func curtainSource(for peer: DesktopSession) -> Source? {
        guard viewers.count == 1, pending.isEmpty, inputBounds(for: peer) != nil,
              environment.snapshot().sessionLocked != true else { return nil }
        return source
    }

    private var source: Source?

    init(environment: DesktopEnvironmentReading = SystemDesktopEnvironmentReader(),
         lease: DesktopPowerLease? = nil,
         now: @escaping () -> ContinuousClock.Instant = { .now },
         sleep: @escaping (Duration) async throws -> Void = { try await Task.sleep(for: $0) },
         waitUntil: @escaping @MainActor (ContinuousClock.Instant) async throws -> Void = {
             try await Task.sleep(until: $0, clock: .continuous)
         },
         geometry: (() -> (CGDirectDisplayID, CGRect))? = nil,
         displays: (() -> [CGDirectDisplayID])? = nil,
         discover: (@MainActor () async throws -> StartCapture?)? = nil) {
        self.environment = environment
        self.lease = lease ?? DesktopPowerLease()
        self.now = now
        self.sleep = sleep
        self.displays = displays ?? { Self.activeDisplays() }
        self.geometry = geometry ?? { (0, .zero) }
        self.waitUntil = waitUntil
        self.discover = discover ?? { nil }
        if geometry == nil {
            self.geometry = { [unowned self] in
                let id = self.selected ?? CGMainDisplayID()
                return (id, CGDisplayBounds(id))
            }
        }
        if discover == nil {
            self.discover = { [unowned self] in try await Self.discoverDisplay(self.geometry().0) }
        }
    }

    func attach(_ session: DesktopSession) async throws(CaptureStartError) -> Source {
        guard session.phone != nil else { throw CaptureStartError(.deviceProofRejected) }
        guard selected == nil, !Task.isCancelled, !session.stopping, session.output.awaitingCapture,
              pending[session.id] == nil, viewers[session.id] == nil else {
            throw CaptureStartError(.captureStartFailed)
        }
        let result: Result<Source, CaptureStartError> = await withTaskCancellationHandler {
            await withCheckedContinuation { continuation in
                let request = Pending(session: session, result: continuation)
                enqueue(request)
            }
        } onCancel: {
            Task { @MainActor in self.detach(session.id) }
        }
        if Task.isCancelled {
            detach(session.id)
            throw CaptureStartError(.captureStartFailed)
        }
        return try result.get()
    }

    private func enqueue(_ request: Pending) {
        let peer = request.session
        let id = peer.id
        if let failure = environment.snapshot().captureFailure(control: peer.control),
           failure != .displayUnavailable {
            peer.diagnostics?.record(.warn, .environment, .classification, outcome: .failure,
                                     code: DesktopLogEvent.Code(rawValue: failure.rawValue))
            request.result.resume(returning: .failure(CaptureStartError(failure)))
            return
        }
        do {
            try send(.powerWaking, to: peer)
            if captureAnnounced { try send(.captureStarting, to: peer) }
        } catch {
            request.result.resume(returning: .failure(CaptureStartError(.captureStartFailed)))
            return
        }
        peer.onStop = { [weak self] in self?.detach(id) }
        pending[id] = request
        if let source {
            connect(id, to: source)
        } else if starting == nil {
            // Menu has verified the password, device signature and control reservation.
            do {
                try lease.beginHandshake()
                peer.diagnostics?.record(.info, .power, .powerAssertion, stage: .powerWaking, outcome: .success)
            }
            catch { failAll(.powerWakeFailed); return }
            start()
        }
    }

    private func send(_ stage: DesktopStage, to session: DesktopSession) throws {
        session.diagnostics?.record(.info, .capture, .status, stage: DesktopLogEvent.Stage(rawValue: stage.rawValue))
        try session.output.write(contentsOf:Data((DesktopStatusProtocol.encode(stage:stage) + "\n").utf8))
    }

    private func connect(_ id: UUID, to current: Source) {
        guard let request = pending[id] else { return }
        let session = request.session
        do {
            let sink = try FrameSink(session.output, diagnostics: session.diagnostics)
            try session.output.write(contentsOf: Data("VG-FRAMES 1\n".utf8))
            if !viewers.isEmpty { lease.retainCapture() }
            viewers[id] = Viewer(session: session, sink: sink)
            session.sound.ended = { [weak sink] token in sink?.soundEnded(token) }
            session.diagnostics?.record(.info, .power, .powerAssertion, stage: .captureStarting, outcome: .success)
            current.screen.attach(id, viewer: sink)
            pending.removeValue(forKey: id)
            request.result.resume(returning: .success(current))
        } catch { remove(id, failure: .captureStartFailed) }
    }

    func detach(_ id: UUID) { remove(id, failure: nil) }

    private func remove(_ id: UUID, failure: DesktopFailure?) {
        if let request = pending.removeValue(forKey: id) {
            request.session.onStop = nil
            request.result.resume(returning: .failure(CaptureStartError(failure ?? .captureStartFailed)))
        } else if let viewer = viewers.removeValue(forKey: id) {
            curtainReset?()
            viewer.session.inputDevice.release()
            viewer.session.sound.check(false)
            viewer.session.onStop = nil
            source?.screen.detach(id)
            lease.releaseCapture()
            if let failure {
                viewer.session.diagnostics?.record(.warn, .capture, .stop, outcome: .failure,
                                                   code: DesktopLogEvent.Code(rawValue: failure.rawValue))
                viewer.session.stopping = true
                viewer.sink.finish(failure)
            } else { viewer.sink.stop() }
        } else { return }

        if pending.isEmpty && viewers.isEmpty {
            starting?.cancel()
            starting = nil
            expiry?.cancel()
            expiry = nil
            captureAnnounced = false
            source?.stop()
            selected = nil
            waiting = nil
            offered = nil
            source = nil
            lease.close()
        }
    }

    private func failAll(_ failure: DesktopFailure) {
        for id in pending.keys { remove(id, failure: failure) }
        for id in viewers.keys { remove(id, failure: failure) }
    }

    private func check(_ state: DesktopEnvironmentSnapshot) {
        for (id, request) in pending {
            let session = request.session
            if session.stopping || !session.output.awaitingCapture {
                detach(id)
            } else if let failure = state.captureFailure(control: session.control), failure != .displayUnavailable {
                remove(id, failure: failure)
            }
        }
        for (id, viewer) in viewers {
            if let failure = state.captureFailure(control: viewer.session.control), failure != .displayUnavailable {
                remove(id, failure: failure)
            }
        }
        if case let .terminal(failure) = source?.screen.stopReason { failAll(failure) }
    }

    // Called by the menu's existing one-second timer, including while an async
    // ScreenCaptureKit operation is in flight. Never wake again during rebuild.
    func reconfigureIfNeeded() {
        guard !pending.isEmpty || !viewers.isEmpty else { return }
        let state = environment.snapshot()
        check(state)
        guard let source, starting == nil else { return }
        if let selected, !displays().contains(selected) || geometry() != (source.display, source.bounds) ||
            source.screen.stopReason != nil || state.displayCount == 0 {
            failAll(.displayUnavailable)
            return
        }
        // ScreenCaptureKit can lose the old source before WindowServer updates its geometry.
        if state.displayCount == 0 || source.screen.stopReason != nil ||
            geometry() != (source.display, source.bounds) {
            for viewer in viewers.values { viewer.session.inputDevice.release() }
            start()
        }
    }

    func inputBounds(for session: DesktopSession) -> CGRect? {
        guard waiting == nil, let source, viewers[session.id] != nil, starting == nil,
              source.screen.stopReason == nil, geometry() == (source.display, source.bounds) else { return nil }
        return source.bounds
    }

    private func announceCapture() {
        guard !captureAnnounced else { return }
        captureAnnounced = true
        for (id, request) in pending {
            do { try send(.captureStarting, to: request.session) }
            catch { remove(id, failure: .captureStartFailed) }
        }
    }

    private func withinDeadline(_ deadline: ContinuousClock.Instant) -> Bool {
        guard !Task.isCancelled else { return false }
        guard now() <= deadline else { failAll(.displayUnavailable); return false }
        return true
    }

    private func attemptCapture(until deadline: ContinuousClock.Instant) async throws -> Source? {
        do {
            guard let begin = try await discover(), withinDeadline(deadline) else { return nil }
            announceCapture()
            guard withinDeadline(deadline) else { return nil }
            return try await begin()
        } catch let error as SCStreamError where error.code == .noDisplayList || error.code == .noCaptureSource {
            return nil
        }
    }

    private func start() {
        curtainReset?()
        for viewer in viewers.values { viewer.session.sound.check(false) }
        let deadline = now().advanced(by: .seconds(8))
        awaitingPoll = true
        // An OS lookup may ignore cancellation. Expire the waiters and assertions
        // independently, then discard any eventual result from that cancelled task.
        expiry = Task { [weak self, waitUntil] in
            guard !Task.isCancelled else { return }
            do { try await waitUntil(deadline) } catch { return }
            // Both sleepers can wake at the same instant. Let the polling task
            // take its inclusive final turn, but never wait for a suspended lookup.
            while !Task.isCancelled, self?.awaitingPoll == true, self?.now() == deadline {
                await Task.yield()
            }
            if !Task.isCancelled { self?.failAll(.displayUnavailable) }
        }
        starting = Task {
            do {
                while withinDeadline(deadline) {
                    awaitingPoll = false
                    let state = environment.snapshot()
                    check(state)
                    guard withinDeadline(deadline) else { return }
                    if state.displayCount != 0, let next = try await attemptCapture(until: deadline) {
                        guard withinDeadline(deadline) else { next.stop(); return }
                        check(environment.snapshot())
                        guard withinDeadline(deadline) else { next.stop(); return }
                        if let reason = next.screen.stopReason {
                            next.stop()
                            if case .terminal(let failure) = reason { failAll(failure); return }
                            // The old display vanished during start. Retry within the original deadline.
                        } else {
                            install(next)
                            return
                        }
                    }
                    guard !Task.isCancelled else { return }
                    let remaining = now().duration(to: deadline)
                    guard remaining > .zero else { failAll(.displayUnavailable); return }
                    awaitingPoll = true
                    try await sleep(min(remaining, .milliseconds(250)))
                }
            } catch {
                guard withinDeadline(deadline) else { return }
                check(environment.snapshot())
                guard !Task.isCancelled else { return }
                let denied = (error as? SCStreamError)?.code == .userDeclined
                failAll(denied ? .screenPermissionRevoked : .captureStartFailed)
            }
        }
    }

    private func install(_ next: Source) {
        starting = nil
        expiry?.cancel()
        expiry = nil
        if let selected, next.display != selected || !displays().contains(selected) {
            next.stop()
            failAll(.displayUnavailable)
            return
        }
        if let previous = source {
            for (id, viewer) in viewers {
                viewer.session.diagnostics?.record(.info, .capture, .rebuild, outcome: .success)
                previous.screen.detach(id)
                if let waiting { viewer.sink.display("start:" + waiting) }
                next.screen.attach(id, viewer: viewer.sink)
            }
            previous.stop()
        } else {
            do { try lease.beginCapture() }
            catch {
                next.stop()
                failAll(.powerWakeFailed)
                return
            }
        }
        source = next
        for id in pending.keys { connect(id, to: next) }
    }

    private static func discoverDisplay(_ id: CGDirectDisplayID) async throws -> StartCapture? {
        let content = try await SCShareableContent.excludingDesktopWindows(false,onScreenWindowsOnly:false)
        guard let display = content.displays.first(where: { $0.displayID == id }),
              display.width > 0, display.height > 0 else { return nil }
        return { try await makeSource(display) }
    }

    // Fit 1080p in either orientation without increasing the 1440² BGRA frame budget.
    static func captureSize(_ width:Int,_ height:Int) -> (Int,Int) {
        let w=Double(width), h=Double(height)
        let scale=min(1.0,1920.0/max(w,h),sqrt(2073600.0/(w*h)))
        return (max(2,Int(w*scale/2)*2),max(2,Int(h*scale/2)*2))
    }

    private static func makeSource(_ display: SCDisplay) async throws -> Source {
        let id = display.displayID
        let bounds = CGDisplayBounds(id)
        let cfg = SCStreamConfiguration()
        let (width,height)=captureSize(display.width,display.height)
        cfg.width=width
        cfg.height=height
        cfg.minimumFrameInterval = CMTime(value:1,timescale:30)
        cfg.queueDepth = 3
        cfg.pixelFormat = kCVPixelFormatType_32BGRA
        cfg.showsCursor = true
        cfg.capturesAudio = false
        let screen = Screen(cfg.width,cfg.height)
        let filter = SCContentFilter(display:display,excludingWindows:[])
        let stream = SCStream(filter:filter,configuration:cfg,delegate:screen)
        do {
            try stream.addStreamOutput(screen,type:.screen,sampleHandlerQueue:DispatchQueue(label:"relay.screen"))
            try await stream.startCapture()
        } catch {
            try? await stream.stopCapture()
            throw error
        }
        screen.captureStream = stream
        return Source(display:id, bounds:bounds, screen:screen) {
            Task { try? await stream.stopCapture() }
        }
    }
}
