import AppKit
import Security
import CryptoKit
import CommonCrypto
import LocalAuthentication

// Legacy login-keychain queries can still display a SecurityAgent prompt
// despite the modern per-query option. Background reads must fail closed.
enum DesktopKeychain {
    static func read(_ query:[String:Any], interactive:Bool, result:inout CFTypeRef?) -> OSStatus {
        if interactive { return SecItemCopyMatching(query as CFDictionary,&result) }
        var previous = DarwinBoolean(false)
        guard SecKeychainGetUserInteractionAllowed(&previous) == errSecSuccess,
              SecKeychainSetUserInteractionAllowed(false) == errSecSuccess else {
            return errSecInteractionNotAllowed
        }
        defer { SecKeychainSetUserInteractionAllowed(previous.boolValue) }
        var options = query
        let context = LAContext()
        context.interactionNotAllowed = true
        options[kSecUseAuthenticationContext as String] = context
        return SecItemCopyMatching(options as CFDictionary,&result)
    }
}

struct ConnectionPassword: Codable, Equatable {
    let salt: Data
    let key: Data

    static func derive(_ password:String, salt:Data) -> Data? {
        guard salt.count == 16 else { return nil }
        var result = Data(count:32)
        let status = password.withCString { ptr in
            salt.withUnsafeBytes { raw in
                result.withUnsafeMutableBytes { dest in
                    CCKeyDerivationPBKDF(CCPBKDFAlgorithm(kCCPBKDF2),ptr,password.utf8.count,
                        raw.bindMemory(to:UInt8.self).baseAddress,salt.count,
                        CCPseudoRandomAlgorithm(kCCPRFHmacAlgSHA256),600000,
                        dest.bindMemory(to:UInt8.self).baseAddress,32)
                }
            }
        }
        return status == kCCSuccess ? result : nil
    }

    static func create(_ value:String) -> Self? {
        var raw = [UInt8](repeating:0,count:16)
        guard SecRandomCopyBytes(kSecRandomDefault,16,&raw)==errSecSuccess else { return nil }
        let salt = Data(raw)
        guard let key = derive(value,salt:salt) else { return nil }
        return Self(salt:salt,key:key)
    }

    func check(_ password:String) -> Bool {
        guard let candidate = Self.derive(password,salt:salt) else { return false }
        return SymmetricKey(data:candidate) == SymmetricKey(data:key)
    }

    private static var query: [String:Any] {
        [kSecClass as String:kSecClassGenericPassword,
         kSecAttrService as String:"com.vghost.desktop.connection.v1",
         kSecAttrAccount as String:"desktop-password"]
    }

    static func load(interactive:Bool = true) throws -> Self? {
        var q = query
        q[kSecReturnData as String] = true
        var result:CFTypeRef?
        let status = DesktopKeychain.read(q,interactive:interactive,result:&result)
        if status == errSecItemNotFound { return nil }
        guard status == errSecSuccess, let data = result as? Data else {
            throw NSError(domain:NSOSStatusErrorDomain,code:Int(status))
        }
        let record = try JSONDecoder().decode(Self.self,from:data)
        guard record.salt.count == 16,record.key.count == 32 else { throw CocoaError(.fileReadCorruptFile) }
        return record
    }

    func save(replacing:Bool) -> Bool {
        guard let data = try? JSONEncoder().encode(self) else { return false }
        let attributes = [kSecValueData as String:data]
        if replacing {
            return SecItemUpdate(Self.query as CFDictionary,attributes as CFDictionary) == errSecSuccess
        }
        var entry = Self.query
        entry[kSecValueData as String] = data
        return SecItemAdd(entry as CFDictionary,nil) == errSecSuccess
    }

    @MainActor static func edit(previous:Self?,reset:Bool) -> (password: Self, revoke: Bool)? {
        let dialog = NSAlert()
        dialog.icon = NSImage(systemSymbolName: "lock.shield", accessibilityDescription: "远程桌面密码")
        dialog.messageText = reset ? "重置桌面连接密码" : previous == nil ? "设置桌面连接密码" : "修改桌面连接密码"
        dialog.informativeText = "查看或控制桌面时需使用此密码。请设置 8 至 128 个字符的独立密码。" +
            (reset ? "重置会撤销已信任的手机。" : "")
        let old = NSSecureTextField()
        let password = NSSecureTextField()
        let confirm = NSSecureTextField()
        old.placeholderString = "当前连接密码"
        password.placeholderString = "新连接密码"
        confirm.placeholderString = "再次输入新密码"
        let checkOld = previous != nil && !reset
        let fields = checkOld ? [old,password,confirm] : [password,confirm]
        let stack = NSStackView()
        stack.orientation = .vertical
        stack.spacing = 10
        stack.alignment = .leading
        for field in fields {
            let label = NSTextField(labelWithString: field.placeholderString ?? "")
            label.font = .systemFont(ofSize: 12, weight: .medium)
            label.textColor = .secondaryLabelColor
            stack.addArrangedSubview(label)
            stack.setCustomSpacing(4, after: label)
            field.setAccessibilityLabel(label.stringValue)
            field.placeholderString = nil
            field.bezelStyle = .roundedBezel
            field.controlSize = .large
            field.widthAnchor.constraint(equalToConstant:320).isActive = true
            stack.addArrangedSubview(field)
        }
        let revoke = NSButton(checkboxWithTitle:"同时撤销所有已信任手机",target:nil,action:nil)
        revoke.state = .on
        if checkOld { stack.addArrangedSubview(revoke) }
        let error = NSTextField(labelWithString:"")
        error.textColor = .systemRed
        stack.addArrangedSubview(error)
        stack.frame = NSRect(origin:.zero,size:stack.fittingSize)
        dialog.accessoryView = stack
        dialog.window.initialFirstResponder = fields.first
        dialog.addButton(withTitle:reset ? "重置并撤销信任" : "保存").hasDestructiveAction = reset
        dialog.addButton(withTitle:"取消").keyEquivalent = "\u{1b}"
        NSApp.activate(ignoringOtherApps:true)
        defer { fields.forEach { $0.stringValue = "" } }
        while dialog.runModal() == .alertFirstButtonReturn {
            let value = password.stringValue
            if value.count < 8 || value.utf16.count > 128 || value.trimmingCharacters(in:.whitespacesAndNewlines).isEmpty {
                error.stringValue = "请输入 8 至 128 个字符的密码。"
            } else if !value.utf8.elementsEqual(confirm.stringValue.utf8) {
                error.stringValue = "两次输入的新密码不一致。"
            } else if checkOld && previous?.check(old.stringValue) != true {
                error.stringValue = "当前连接密码不正确。"
                old.stringValue = ""
            } else { return Self.create(value).map { ($0, reset || (checkOld && revoke.state == .on)) } }
        }
        return nil
    }
}
