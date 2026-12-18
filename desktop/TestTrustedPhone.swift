import CryptoKit
import Foundation

@main struct TestTrustedPhone {
    static func testTrustAccess(password: ConnectionPassword, view: TrustedPhone, control: TrustedPhone) throws {
        let record = TrustedPhoneRecord(phone: view, firstSeen: .distantPast, lastSeen: .distantPast)
        var canRead = false
        var canWrite = false
        var saved = [record]
        let access = DesktopKeychainAccess(loadPassword: { _ in password }, openStore: { interactive in
            guard canRead || interactive else { throw DesktopFailure.keychainLocked }
            return TrustedPhoneStore(records: saved) { records in
                guard canWrite && interactive else { return false }
                saved = records
                return true
            }
        })

        let loaded = try access.loadPassword()
        precondition(loaded == password && !access.passwordBlocked)
        precondition((try? access.openTrust()) == nil)
        precondition(access.trustAction == "授权读取已信任手机…" && !access.passwordBlocked)
        try access.authorizeTrust()
        precondition(access.trustAction == nil && access.trusted == [view])

        canRead = true
        let store = try access.openTrust()
        let upgrade = store.authorize(phone: control, now: Date(), allowControl: true, streamAlive: true)
        precondition(!access.commit(upgrade, to: store))
        _ = try access.loadPassword()
        _ = try access.openTrust()
        precondition(access.trustAction == "授权保存已信任手机…" && !access.passwordBlocked)
        precondition((try? access.authorizeTrust()) == nil && access.trustAction != nil)
        canWrite = true
        try access.authorizeTrust()
        precondition(access.trustAction == nil && access.trusted == [view] && saved == [record])
    }

    static func testEnrollment(view: TrustedPhone, control: TrustedPhone) throws {
        let first = Date(timeIntervalSince1970: 100)
        let later = Date(timeIntervalSince1970: 200)
        var saved: [TrustedPhoneRecord] = []
        var writable = true
        let store = TrustedPhoneStore(records: []) { records in
            guard writable else { return false }
            saved = records
            return true
        }
        func decide(_ phone: TrustedPhone, _ date: Date, allow: Bool = true, alive: Bool = true) -> EnrollmentDecision {
            store.authorize(phone: phone, now: date, allowControl: allow, streamAlive: alive)
        }
        guard case .reject = decide(control, first, allow: false),
              case .reject = decide(view, first, alive: false) else { fatalError("Enrollment policy") }
        let add = decide(view, first, allow: false)
        guard case .enroll = add, store.commit(add) else { fatalError("First view enrollment") }
        precondition(saved == [TrustedPhoneRecord(phone: view, firstSeen: first, lastSeen: first)])
        guard case .reject = decide(control, later, allow: false) else { fatalError("Scope escalation") }
        precondition(!store.setCurtain(saved[0], enabled: true))
        let reuse = decide(view, later)
        guard case .permitted(existingIndex: 0) = reuse, store.commit(reuse) else { fatalError("Reuse") }
        precondition(saved[0].lastSeen == later && saved[0].firstSeen == first)
        writable = false
        let failed = decide(control, later)
        precondition(!store.commit(failed) && saved[0].phone == view && store.records[0].phone == view)
        writable = true
        let upgrade = decide(control, later)
        guard case .upgrade = upgrade, store.commit(upgrade) else { fatalError("Fresh control upgrade") }
        precondition(saved == [TrustedPhoneRecord(phone: control, firstSeen: first, lastSeen: later)])
        let other = TrustedPhone(fingerprint: Data(repeating: 127, count: 32), control: true)
        let firstControl = decide(other, later)
        guard case .enroll = firstControl, store.commit(firstControl) else { fatalError("First control") }
        precondition(saved.allSatisfy { !$0.curtainAllowed })
        precondition(store.setCurtain(saved[0], enabled: true))
        precondition(store.commit(decide(control, later)))
        precondition(saved[0].curtainAllowed && !saved[1].curtainAllowed)
        precondition(store.setCurtain(saved[0], enabled: false))
        precondition(!saved[0].curtainAllowed)
        precondition(store.setCurtain(saved[0], enabled: true, auto: true))
        precondition(saved[0].automatic && !saved[0].curtainAllowed)
        let prior = saved[0]
        precondition(store.remove(fingerprint: control.fingerprint))
        precondition(!store.setCurtain(prior, enabled: true))
        precondition(store.commit(decide(control, later)))
        precondition(!saved[1].automatic && !saved[1].curtainAllowed)
        precondition(saved.map(\.phone) == [other, control])
        for (legacy, expected) in [(try JSONEncoder().encode([view, other]), [view, other]),
                                   (try JSONEncoder().encode(view), [view])] {
            let migrated = try TrustedPhoneStore.decode(legacy, now: first)
            precondition(migrated.map(\.phone) == expected)
            let roundTrip = try TrustedPhoneStore.decode(JSONEncoder().encode(migrated), now: later)
            precondition(roundTrip == migrated)
        }
    }

    static func main() async throws {
        precondition(!TrustedPhoneStore.skipsEnrollment(developmentPreference: false))
        #if VG_LOCAL_DEVELOPMENT
        precondition(TrustedPhoneStore.skipsEnrollment(developmentPreference: true))
        #else
        precondition(!TrustedPhoneStore.skipsEnrollment(developmentPreference: true))
        #endif
        signal(SIGPIPE, SIG_IGN)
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
        guard case .success(let view) = TrustedPhone.verify(proof,nonce:nonce,control:false,password:password) else {fatalError()}
        precondition(TrustedPhone.verify(proof,nonce:nonce,control:true,password:password) == .failure(.passwordRejected))
        precondition(TrustedPhone.verify(proof,nonce:String(repeating:"b",count:64),control:false,password:password) == .failure(.passwordRejected))
        precondition(TrustedPhone.verify("invalid",nonce:nonce,control:false,password:password) == .failure(.deviceProofRejected))
        precondition(TrustedPhone.verify(proof,nonce:nonce,control:false,password:ConnectionPassword.create("different")!) == .failure(.passwordRejected))
        let invalidSignature = try P256.Signing.PrivateKey().signature(for: message).derRepresentation.base64EncodedString()
        let wrongKey = pub + " " + invalidSignature + " " + Data(tag).base64EncodedString()
        precondition(TrustedPhone.verify(wrongKey, nonce: nonce, control: false, password: password) == .failure(.deviceProofRejected))
        let controlMessage = Data(("VG-Desktop-v2|control|" + nonce + "|" + pub).utf8)
        let controlProof = pub + " " + (try key.signature(for: controlMessage)).derRepresentation.base64EncodedString()
            + " " + Data(HMAC<SHA256>.authenticationCode(for: controlMessage, using: SymmetricKey(data: password.key))).base64EncodedString()
        guard case .success(let control) = TrustedPhone.verify(controlProof, nonce: nonce, control: true, password: password) else { fatalError() }
        try testEnrollment(view: view, control: control)
        try testTrustAccess(password: password, view: view, control: control)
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
        precondition(result == .success(view) && server.awaitingCapture)
        let elapsed = ProcessInfo.processInfo.systemUptime - clock
        precondition(elapsed < 2)
        try client.write(contentsOf:Data("test\n".utf8))
        precondition(server.receiveChunk(limit:4096) == Data("test\n".utf8))
        try client.close()
        precondition(!server.awaitingCapture)
        for oversized in [false, true] {
            var pair = [Int32](repeating: 0, count: 2)
            precondition(socketpair(AF_UNIX, SOCK_STREAM, 0, &pair) == 0)
            let host = FileHandle(fileDescriptor: pair[0], closeOnDealloc: true)
            let remote = FileHandle(fileDescriptor: pair[1], closeOnDealloc: true)
            let sender = Task.detached {
                if oversized {
                    try remote.write(contentsOf: Data(repeating: 65, count: 513))
                    return
                }
                let challenge = String(decoding: remote.receiveChunk(limit: 512)!, as: UTF8.self)
                let nonce = challenge.split(separator: " ")[1]
                let signed = Data("VG-Desktop-v2|view|\(nonce)|\(pub)".utf8)
                let signature = try key.signature(for: signed).derRepresentation.base64EncodedString()
                let tag = Data(HMAC<SHA256>.authenticationCode(for: signed, using: SymmetricKey(data: password.key)))
                let line = Data("\(pub) \(signature) \(tag.base64EncodedString())".utf8)
                try remote.write(contentsOf: line)
                try await Task.sleep(for: .milliseconds(150))
                try? remote.write(contentsOf: Data([10]))
            }
            let start = ContinuousClock.now
            let deadline = start.advanced(by: oversized ? .seconds(5) : .milliseconds(50))
            let rejected = await TrustedPhone.authenticate(host, control: false, password: password, deadline: deadline)
            precondition(rejected == (oversized ? .failure(.deviceProofRejected) : .expired))
            if oversized { precondition(ContinuousClock.now - start < .seconds(2)) }
            else { precondition(ContinuousClock.now - start >= .milliseconds(50)) }
            try await sender.value
        }
        let disconnected = TrustedPhoneStore(records: []) { _ in fatalError("Disconnected peer was saved") }
        let decision = disconnected.authorize(phone: view, now: Date(), allowControl: true, streamAlive: server.awaitingCapture)
        precondition(decision == .reject(.deviceProofRejected) && !disconnected.commit(decision))
        print("Open socket authentication (fragmented):", elapsed, "s")
        print("Password, signature, nonce, device and scope checks passed")
    }
}
