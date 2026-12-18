import Foundation
import Security
import CryptoKit

extension FileHandle {
    // A verified peer must stay connected and wait for the capture header.
    var awaitingCapture: Bool {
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

    enum Authentication: Equatable {
        case success(TrustedPhone)
        case failure(DesktopFailure)
        case expired
    }

    static func verify(_ line:String, nonce:String, control:Bool, password:ConnectionPassword) -> Authentication {
        let parts = line.split(separator:" ")
        guard parts.count == 3, nonce.utf8.count == 64,
              let der = Data(base64Encoded:String(parts[0])),
              let key = try? P256.Signing.PublicKey(derRepresentation:der),
              der == key.derRepresentation,
              let signature = Data(base64Encoded:String(parts[1])),
              let proof = try? P256.Signing.ECDSASignature(derRepresentation:signature) else { return .failure(.deviceProofRejected) }
        let message = Data(("VG-Desktop-v2|" + (control ? "control" : "view") + "|" + nonce + "|" + String(parts[0])).utf8)
        guard let tag = Data(base64Encoded:String(parts[2])),
              HMAC<SHA256>.isValidAuthenticationCode(tag, authenticating:message, using:SymmetricKey(data:password.key)) else { return .failure(.passwordRejected) }
        guard key.isValidSignature(proof,for:message) else { return .failure(.deviceProofRejected) }
        return .success(TrustedPhone(fingerprint:Data(SHA256.hash(data:der)),control:control))
    }

    static func authenticate(_ stream:FileHandle,control:Bool,password:ConnectionPassword,
                             deadline: ContinuousClock.Instant = .now.advanced(by: .seconds(90))) async -> Authentication {
        var bytes = [UInt8](repeating:0,count:32)
        guard SecRandomCopyBytes(kSecRandomDefault,32,&bytes)==errSecSuccess else {return .failure(.deviceProofRejected)}
        let nonce = bytes.map { String(format:"%02x",$0) }.joined()
        do { try stream.write(contentsOf:Data("VG-CHALLENGE \(nonce) \(password.salt.base64EncodedString())\n".utf8)) }
        catch { return .failure(.deviceProofRejected) }
        let expiry = Task {
            try await Task.sleep(until: deadline, clock: .continuous)
            shutdown(stream.fileDescriptor,SHUT_RD)
        }
        defer { expiry.cancel() }
        return await Task.detached {
            var buffer = Data()
            while let chunk = stream.receiveChunk(limit:512 - buffer.count) {
                buffer.append(chunk)
                if let end = buffer.firstIndex(of:10) {
                    guard ContinuousClock.now < deadline else { return .expired }
                    guard end == buffer.count - 1 else { return .failure(.deviceProofRejected) }
                    return verify(String(decoding:buffer.dropLast(), as:UTF8.self), nonce:nonce,control:control,password:password)
                }
            }
            return ContinuousClock.now < deadline ? .failure(.deviceProofRejected) : .expired
        }.value
    }

}

extension DesktopFailure: Error {}

struct TrustedPhoneRecord: Codable, Equatable {
    let phone: TrustedPhone
    let firstSeen: Date
    let lastSeen: Date
    // Missing fields in previously saved records grant nothing.
    var remoteCurtain: Bool?
    var autoCurtain: Bool?
    var curtainAllowed: Bool { phone.control && remoteCurtain == true }
    var automatic: Bool { phone.control && autoCurtain == true }
}

enum EnrollmentDecision: Equatable {
    case permitted(existingIndex: Int)
    case enroll(TrustedPhoneRecord)
    case upgrade(TrustedPhoneRecord)
    case reject(DesktopFailure)
}

// The menu opens a fresh snapshot for each synchronous main-actor transaction.
final class TrustedPhoneStore {
    static func skipsEnrollment(developmentPreference: Bool) -> Bool {
        #if VG_LOCAL_DEVELOPMENT
        return developmentPreference
        #else
        return false
        #endif
    }

    private(set) var records: [TrustedPhoneRecord]
    private let persist: ([TrustedPhoneRecord]) -> Bool
    private var pending: (decision: EnrollmentDecision, records: [TrustedPhoneRecord])?

    init(records: [TrustedPhoneRecord], persist: @escaping ([TrustedPhoneRecord]) -> Bool) {
        self.records = records
        self.persist = persist
    }

    func authorize(phone: TrustedPhone, now: Date, allowControl: Bool, streamAlive: Bool) -> EnrollmentDecision {
        pending = nil
        guard streamAlive, !phone.control || allowControl else { return .reject(.deviceProofRejected) }
        var updated = records
        let decision: EnrollmentDecision
        if let index = records.firstIndex(where: { $0.phone.fingerprint == phone.fingerprint }) {
            let old = records[index]
            let permitted = old.phone.permits(phone)
            let record = TrustedPhoneRecord(phone: permitted ? old.phone : phone, firstSeen: old.firstSeen, lastSeen: now,
                remoteCurtain: permitted ? old.remoteCurtain : nil, autoCurtain: permitted ? old.autoCurtain : nil)
            updated[index] = record
            decision = permitted ? .permitted(existingIndex: index) : .upgrade(record)
        } else {
            let record = TrustedPhoneRecord(phone: phone, firstSeen: now, lastSeen: now)
            updated.append(record)
            decision = .enroll(record)
        }
        pending = (decision, updated)
        return decision
    }

    func commit(_ decision: EnrollmentDecision) -> Bool {
        defer { pending = nil }
        guard let pending, pending.decision == decision, persist(pending.records) else { return false }
        records = pending.records
        return true
    }

    func setCurtain(_ record: TrustedPhoneRecord, enabled: Bool, auto: Bool = false) -> Bool {
        pending = nil
        guard record.phone.control, let index = records.firstIndex(of: record) else { return false }
        var updated = records
        if auto { updated[index].autoCurtain = enabled }
        else { updated[index].remoteCurtain = enabled }
        guard persist(updated) else { return false }
        records = updated
        return true
    }

    func remove(fingerprint: Data) -> Bool {
        let updated = records.filter { $0.phone.fingerprint != fingerprint }
        guard persist(updated) else { return false }
        records = updated
        pending = nil
        return true
    }

    static func decode(_ data: Data, now: Date) throws -> [TrustedPhoneRecord] {
        let decoder = JSONDecoder()
        if let records = try? decoder.decode([TrustedPhoneRecord].self, from: data) { return records }
        let legacy: [TrustedPhone]
        if let phones = try? decoder.decode([TrustedPhone].self, from: data) {
            legacy = phones
        } else {
            legacy = [try decoder.decode(TrustedPhone.self, from: data)]
        }
        return legacy.map { TrustedPhoneRecord(phone: $0, firstSeen: now, lastSeen: now) }
    }

    private static var query: [String:Any] {
        [kSecClass as String:kSecClassGenericPassword,
         kSecAttrService as String:"com.vghost.desktop.trust.v1",
         kSecAttrAccount as String:"paired-phone"]
    }

    fileprivate func authorizeWrite() -> Bool {
        // Retry only the unchanged snapshot read by the local menu action.
        persist(records)
    }

    static func open(now: Date = Date(), interactive: Bool = false) throws -> TrustedPhoneStore {
        var q = query
        q[kSecReturnData as String] = true
        var result: CFTypeRef?
        let status = DesktopKeychain.read(q, interactive: interactive, result: &result)
        let records: [TrustedPhoneRecord]
        if status == errSecItemNotFound {
            records = []
        } else {
            guard status == errSecSuccess, let data = result as? Data else { throw DesktopFailure.keychainLocked }
            records = try decode(data, now: now)
        }
        var exists = status == errSecSuccess
        return TrustedPhoneStore(records: records) { updated in
            guard let data = try? JSONEncoder().encode(updated) else { return false }
            var previous = DarwinBoolean(false)
            if !interactive {
                guard SecKeychainGetUserInteractionAllowed(&previous) == errSecSuccess,
                      SecKeychainSetUserInteractionAllowed(false) == errSecSuccess else { return false }
            }
            defer { if !interactive { SecKeychainSetUserInteractionAllowed(previous.boolValue) } }
            let attributes = [kSecValueData as String: data]
            if exists {
                return SecItemUpdate(query as CFDictionary, attributes as CFDictionary) == errSecSuccess
            }
            let entry = query.merging(attributes) { _, new in new }
            exists = SecItemAdd(entry as CFDictionary, nil) == errSecSuccess
            return exists
        }
    }

    static func revokeAll() -> Bool {
        let status = SecItemDelete(query as CFDictionary)
        return status == errSecSuccess || status == errSecItemNotFound
    }
}

// Password and phone records have independent Keychain access controls.
final class DesktopKeychainAccess {
    private let readPassword: (Bool) throws -> ConnectionPassword?
    private let openStore: (Bool) throws -> TrustedPhoneStore
    private(set) var passwordBlocked = false
    private(set) var records: [TrustedPhoneRecord] = []
    var trusted: [TrustedPhone] { records.map(\.phone) }
    private enum TrustFailure { case read, write }
    private var trustFailure: TrustFailure?

    init(loadPassword: @escaping (Bool) throws -> ConnectionPassword? = ConnectionPassword.load,
         openStore: @escaping (Bool) throws -> TrustedPhoneStore = { try TrustedPhoneStore.open(interactive: $0) }) {
        self.readPassword = loadPassword
        self.openStore = openStore
    }

    var trustAction: String? {
        switch trustFailure {
        case .read: return "授权读取已信任手机…"
        case .write: return "授权保存已信任手机…"
        case nil: return nil
        }
    }

    func loadPassword(interactive: Bool = false) throws -> ConnectionPassword? {
        do {
            let password = try readPassword(interactive)
            passwordBlocked = false
            return password
        } catch {
            passwordBlocked = true
            throw error
        }
    }

    func openTrust() throws -> TrustedPhoneStore {
        do {
            let store = try openStore(false)
            records = store.records
            if trustFailure == .read { trustFailure = nil }
            return store
        } catch {
            if trustFailure == nil { trustFailure = .read }
            throw error
        }
    }

    func authorizeTrust() throws {
        guard let trustFailure else { return }
        let store = try openStore(true)
        if trustFailure == .write && !store.authorizeWrite() { throw DesktopFailure.keychainLocked }
        records = store.records
        self.trustFailure = nil
    }

    func commit(_ decision: EnrollmentDecision, to store: TrustedPhoneStore) -> Bool {
        guard store.commit(decision) else { trustFailure = .write; return false }
        records = store.records
        trustFailure = nil
        return true
    }

    func setCurtain(_ record: TrustedPhoneRecord, enabled: Bool, auto: Bool) -> Bool {
        guard let store = try? openTrust(), store.setCurtain(record, enabled: enabled, auto: auto) else { return false }
        records = store.records
        return true
    }

    func remove(fingerprint: Data) -> Bool {
        guard let store = try? openTrust() else { return false }
        guard store.remove(fingerprint: fingerprint) else { trustFailure = .write; return false }
        records = store.records
        trustFailure = nil
        return true
    }

    func revokeAll() -> Bool {
        guard TrustedPhoneStore.revokeAll() else { trustFailure = .write; return false }
        records = []
        trustFailure = nil
        return true
    }
}
