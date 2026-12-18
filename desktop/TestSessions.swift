import Foundation

@main struct TestSessions {
    @MainActor static func main() throws {
        signal(SIGPIPE,SIG_IGN)
        let peers = Sessions()
        func make(_ id:UInt8, _ control:Bool) -> (DesktopSession,FileHandle) {
            var fds = [Int32](repeating:0,count:2)
            precondition(socketpair(AF_UNIX,SOCK_STREAM,0,&fds)==0)
            let peer = DesktopSession(FileHandle(fileDescriptor:fds[0],closeOnDealloc:true),control:control)
            peer.phone = TrustedPhone(fingerprint:Data(repeating:id,count:32),control:control)
            peer.connected = true
            peers.add(peer)
            return (peer,FileHandle(fileDescriptor:fds[1],closeOnDealloc:true))
        }
        let (a,ra)=make(1,true), (b,rb)=make(2,false), (c,rc)=make(3,true)
        precondition(peers.reserve(a) && peers.reserve(b) && !peers.reserve(c))
        precondition(peers.acceptsInput(a) && !peers.acceptsInput(b) && !peers.acceptsInput(c))
        var stopped = 0
        precondition(!a.sound.active)
        a.sound.request("1", eligible: peers.acceptsInput(a))
        b.sound.request("1", eligible: peers.acceptsInput(b))
        precondition(!a.sound.active && b.sound.token == nil)
        a.sound.approve("2", eligible: true) { { stopped += 1 } }
        precondition(!a.sound.active)
        a.sound.approve("1", eligible: true) { { stopped += 1 } }
        precondition(a.sound.active)
        func duringAuthentication(_ kind: String, _ value: String?) -> InputDisposition {
            a.sound.route(Input(kind: kind, value: value), paused: true, eligible: true)
        }
        precondition(duringAuthentication("click", nil) == .drop && a.sound.active)
        precondition(duringAuthentication("clipboard", "7:-2:0:1:") == .resetClipboard(7))
        precondition(duringAuthentication("clipboard", nil) == .resetClipboard(nil))
        precondition(duringAuthentication("clipboard", "8:-1:0:1:") == .drop)
        precondition(duringAuthentication("audio", "0") == .sound)
        precondition(!a.sound.active && stopped == 1 && a.sound.token == nil)
        precondition(duringAuthentication("audio", "2") == .rejectSound("2"))
        precondition(!a.sound.active && stopped == 1 && a.sound.token == nil)
        let screen = Screen(2,2)
        let test = Data(repeating:42,count:16)
        let record = Data("[2,2]\n".utf8) + test
        func expectRecord(_ file: FileHandle) {
            var bytes = Data()
            while bytes.count < record.count, let chunk = file.receiveChunk(limit:record.count - bytes.count) {
                bytes.append(chunk)
            }
            precondition(bytes == record)
        }
        let controller = try FrameSink(a.output)
        screen.attach(a.id, viewer:controller)
        screen.publish(test)
        controller.sendClipboard("1:7:YQ==")
        screen.attach(b.id, viewer:try FrameSink(b.output))
        expectRecord(ra)
        expectRecord(rb)
        let response = Data("VG-CLIP 8\n1:7:YQ==".utf8)
        precondition(ra.readData(ofLength: response.count) == response)
        let (duplicate, duplicateRemote) = make(2, false)
        defer { try? duplicateRemote.close() }
        precondition(peers.reserve(duplicate))
        peers.revoke(b.phone!.fingerprint)
        precondition(duplicate.stopping && !peers.reserve(duplicate))
        precondition(b.stopping && peers.acceptsInput(a))
        screen.detach(b.id)
        peers.remove(b)
        a.sound.request("1", eligible: true)
        precondition(a.sound.token == nil)
        a.sound.request("2", eligible: true)
        a.sound.invalidate = { stopped += 1 }
        a.sound.request("0", eligible: false)
        precondition(stopped == 2 && a.sound.invalidate == nil)
        a.sound.request("3", eligible: true)
        a.sound.approve("3", eligible: true) { { stopped += 1 } }
        a.stop()
        precondition(stopped == 3 && !a.sound.active)
        precondition(!peers.acceptsInput(a))
        screen.detach(a.id)
        peers.remove(a)
        precondition(peers.reserve(c) && peers.acceptsInput(c))
        screen.attach(c.id, viewer:try FrameSink(c.output))
        expectRecord(rc)
        screen.detach(c.id)
        print("Parallel viewers, exclusive control, per-device disconnect, revocation and reassignment passed")
    }
}
