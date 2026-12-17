import CryptoKit
import Foundation

@main struct TestTrustedPhone {
    static func main() async throws {
        let salt = Data(0..<16)
        let password = ConnectionPassword(salt:salt,key:ConnectionPassword.derive("Example测试123",salt:salt)!)
        let mac = HMAC<SHA256>.authenticationCode(for:Data("test-message".utf8),using:SymmetricKey(data:password.key))
        precondition(mac.map { String(format:"%02x",$0) }.joined() == "51a7c1086cffa41b5f23a8887bf4ca8cb24c74fe5b0c946c5b44581693044480")
        precondition(password.check("Example测试123") && !password.check("Example测试124"))
        let key = P256.Signing.PrivateKey()
        let nonce = String(repeating:"a",count:64)
        let pub = key.publicKey.derRepresentation.base64EncodedString()
        let message = Data(("VG-Desktop-v2|view|"+nonce+"|"+pub).utf8)
        let sig = try key.signature(for:message)
        let tag = HMAC<SHA256>.authenticationCode(for:message,using:SymmetricKey(data:password.key))
        let proof = pub+" "+sig.derRepresentation.base64EncodedString()+" "+Data(tag).base64EncodedString()
        guard let view = TrustedPhone.verify(proof,nonce:nonce,control:false,password:password) else {fatalError()}
        precondition(TrustedPhone.verify(proof,nonce:nonce,control:true,password:password) == nil)
        precondition(TrustedPhone.verify(proof,nonce:String(repeating:"b",count:64),control:false,password:password) == nil)
        precondition(TrustedPhone.verify("invalid",nonce:nonce,control:false,password:password) == nil)
        precondition(TrustedPhone.verify(proof,nonce:nonce,control:false,password:ConnectionPassword.create("different")!) == nil)
        let control = TrustedPhone(fingerprint:view.fingerprint,control:true)
        precondition(!view.permits(control) && control.permits(view))
        precondition(!control.permits(TrustedPhone(fingerprint:Data(),control:false)))
        // Keep both ends open: buffered reads used to wait for the 90-second timeout.
        var fds = [Int32](repeating:0,count:2)
        precondition(socketpair(AF_UNIX,SOCK_STREAM,0,&fds)==0)
        let server = FileHandle(fileDescriptor:fds[0],closeOnDealloc:true)
        let client = FileHandle(fileDescriptor:fds[1],closeOnDealloc:true)
        let clock = ProcessInfo.processInfo.systemUptime
        let watchdog = Task {
            try await Task.sleep(nanoseconds:3_000_000_000)
            shutdown(client.fileDescriptor, SHUT_RDWR)
        }
        defer { watchdog.cancel() }
        let remote = Task.detached {
            let challenge = String(decoding:client.receiveChunk(limit:512)!,as:UTF8.self)
            let fields = challenge.split(separator:" ")
            let message = Data(("VG-Desktop-v2|view|" + String(fields[1]) + "|" + pub).utf8)
            let signature = try key.signature(for:message)
            let tag = HMAC<SHA256>.authenticationCode(for:message,using:SymmetricKey(data:password.key))
            let response = pub+" "+signature.derRepresentation.base64EncodedString()+" "+Data(tag).base64EncodedString()+"\n"
            try client.write(contentsOf:Data(response.utf8.prefix(20)))
            try await Task.sleep(nanoseconds:15_000_000)
            try client.write(contentsOf:Data(response.utf8.dropFirst(20)))
        }
        let result = await TrustedPhone.authenticate(server,control:false,password:password)
        try await remote.value
        precondition(result == view && server.awaitingApproval)
        let elapsed = ProcessInfo.processInfo.systemUptime - clock
        precondition(elapsed < 2)
        try client.write(contentsOf:Data("test\n".utf8))
        precondition(server.receiveChunk(limit:4096) == Data("test\n".utf8))
        try client.close()
        precondition(!server.awaitingApproval)
        print("Open socket authentication (fragmented):", elapsed, "s")
        print("Password, signature, nonce, device and scope checks passed")
    }
}
