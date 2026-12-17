import Foundation
import Security
import CryptoKit

extension FileHandle {
    // No input is expected while the user is deciding whether to approve.
    var awaitingApproval: Bool {
        var byte: UInt8 = 0
        let n = Darwin.recv(fileDescriptor, &byte, 1, MSG_PEEK | MSG_DONTWAIT)
        return n < 0 && (errno == EAGAIN || errno == EWOULDBLOCK)
    }

    // Socket messages are newline-delimited. Foundation's read(upToCount:) can
    // wait for the entire buffer or EOF on macOS even after receiving a newline.
    func receiveChunk(limit: Int) -> Data? {
        guard limit > 0 else { return nil }
        var bytes = [UInt8](repeating: 0, count: limit)
        while true {
            let count = Darwin.recv(fileDescriptor, &bytes, limit, 0)
            if count < 0 && errno == EINTR { continue }
            guard count > 0 else { return nil }
            return Data(bytes.prefix(count))
        }
    }
}

struct TrustedPhone: Codable, Equatable {
    let fingerprint: Data
    let control: Bool

    var code: String {
        let hex = fingerprint.prefix(4).map { String(format:"%02X",$0) }.joined()
        return String(hex.prefix(4)) + "-" + String(hex.suffix(4))
    }

    func permits(_ request: TrustedPhone) -> Bool {
        fingerprint == request.fingerprint && (!request.control || control)
    }

    static func verify(_ line:String, nonce:String, control:Bool, password:ConnectionPassword) -> TrustedPhone? {
        let parts = line.split(separator:" ")
        guard parts.count == 3, nonce.utf8.count == 64,
              let der = Data(base64Encoded:String(parts[0])),
              let key = try? P256.Signing.PublicKey(derRepresentation:der),
              der == key.derRepresentation,
              let signature = Data(base64Encoded:String(parts[1])),
              let proof = try? P256.Signing.ECDSASignature(derRepresentation:signature) else { return nil }
        let message = Data(("VG-Desktop-v2|" + (control ? "control" : "view") + "|" + nonce + "|" + String(parts[0])).utf8)
        guard let tag = Data(base64Encoded:String(parts[2])),
              HMAC<SHA256>.isValidAuthenticationCode(tag, authenticating:message, using:SymmetricKey(data:password.key)),
              key.isValidSignature(proof,for:message) else { return nil }
        return TrustedPhone(fingerprint:Data(SHA256.hash(data:der)),control:control)
    }

    static func authenticate(_ stream:FileHandle,control:Bool,password:ConnectionPassword) async -> TrustedPhone? {
        var bytes = [UInt8](repeating:0,count:32)
        guard SecRandomCopyBytes(kSecRandomDefault,32,&bytes)==errSecSuccess else {return nil}
        let nonce = bytes.map { String(format:"%02x",$0) }.joined()
        do { try stream.write(contentsOf:Data("VG-CHALLENGE \(nonce) \(password.salt.base64EncodedString())\n".utf8)) }
        catch { return nil }
        let expiry = Task {
            try await Task.sleep(nanoseconds:90_000_000_000)
            shutdown(stream.fileDescriptor,SHUT_RD)
        }
        defer { expiry.cancel() }
        return await Task.detached {
            var buffer = Data()
            while let chunk = stream.receiveChunk(limit:512 - buffer.count) {
                buffer.append(chunk)
                if let end = buffer.firstIndex(of:10) {
                    guard end == buffer.count - 1 else { return nil }
                    return verify(String(decoding:buffer.dropLast(), as:UTF8.self), nonce:nonce,control:control,password:password)
                }
            }
            return nil
        }.value
    }

    private static var query: [String:Any] {
        [kSecClass as String:kSecClassGenericPassword,
         kSecAttrService as String:"com.vghost.desktop.trust.v1",
         kSecAttrAccount as String:"paired-phone"]
    }

    static func loadAll(interactive:Bool = true) -> [TrustedPhone] {
        var q = query
        q[kSecReturnData as String] = true
        var result:CFTypeRef?
        guard DesktopKeychain.read(q,interactive:interactive,result:&result) == errSecSuccess,
              let data = result as? Data else { return [] }
        if let records = try? JSONDecoder().decode([TrustedPhone].self,from:data) { return records }
        if let legacy = try? JSONDecoder().decode(TrustedPhone.self,from:data) { return [legacy] }
        return []
    }

    static func saveAll(_ records:[TrustedPhone]) -> Bool {
        if records.isEmpty { return revoke() }
        guard let data = try? JSONEncoder().encode(records) else { return false }
        let attributes = [kSecValueData as String:data]
        var status = SecItemUpdate(Self.query as CFDictionary,attributes as CFDictionary)
        if status == errSecItemNotFound {
            var entry = Self.query
            entry[kSecValueData as String] = data
            status = SecItemAdd(entry as CFDictionary,nil)
        }
        return status == errSecSuccess && Self.loadAll() == records
    }

    static func revoke() -> Bool {
        let code = SecItemDelete(query as CFDictionary)
        return code == errSecSuccess || code == errSecItemNotFound
    }
}
