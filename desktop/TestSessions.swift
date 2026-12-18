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
        let screen = Screen(2,2)
        let test = Data(repeating:42,count:16)
        try screen.attach(a.id,output:a.output)
        screen.publish(test)
        try screen.attach(b.id,output:b.output)
        precondition(ra.receiveChunk(limit:16)==test && rb.receiveChunk(limit:16)==test)
        let (duplicate, duplicateRemote) = make(2, false)
        defer { try? duplicateRemote.close() }
        precondition(peers.reserve(duplicate))
        peers.revoke(b.phone!.fingerprint)
        precondition(duplicate.stopping && !peers.reserve(duplicate))
        precondition(b.stopping && peers.acceptsInput(a))
        screen.detach(b.id)
        peers.remove(b)
        a.stop()
        precondition(!peers.acceptsInput(a))
        screen.detach(a.id)
        peers.remove(a)
        precondition(peers.reserve(c) && peers.acceptsInput(c))
        try screen.attach(c.id,output:c.output)
        precondition(rc.receiveChunk(limit:16)==test)
        screen.detach(c.id)
        print("Parallel viewers, exclusive control, per-device disconnect, revocation and reassignment passed")
    }
}
