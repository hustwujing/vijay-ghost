import AppKit
import ServiceManagement
import CryptoKit
import IOKit.ps

enum ReadinessItem: String, Codable, CaseIterable {
    case install, screen, accessibility, password, trustedKeychain, loginItem, runtime, launcher
    case graphicalSession, sessionLock, display, lid, battery, networkWake, fileVault, remoteLogin, screenSharing, vncRecovery
}

enum ReadinessSeverity: String, Codable {
    case required = "REQUIRED", recommended = "RECOMMENDED", limit = "LIMIT"
}

enum ReadinessState: String, Codable {
    case pass = "PASS", action = "ACTION", unavailable = "UNAVAILABLE"
}

enum ReadinessAction: String, Codable {
    case none, screen, accessibility, password, trust, login, battery, energy, sharing, restart

    @MainActor func openSettings() {
        let pane: String
        switch self {
        case .screen: pane = "com.apple.preference.security?Privacy_ScreenCapture"
        case .accessibility: pane = "com.apple.preference.security?Privacy_Accessibility"
        case .login: SMAppService.openSystemSettingsLoginItems(); return
        case .battery: pane = "com.apple.Battery-Settings.extension"
        case .energy: pane = "com.apple.preference.energysaver"
        case .sharing: pane = "com.apple.Sharing-Settings.extension"
        default: return
        }
        NSWorkspace.shared.open(URL(string: "x-apple.systempreferences:" + pane)!)
    }
}

struct ReadinessResult: Codable {
    let item: ReadinessItem
    let severity: ReadinessSeverity
    let state: ReadinessState
    let detail: String
    let action: ReadinessAction
}

struct ReadinessSnapshot {
    var install, password, trust, runtime, launcher, session, sessionLocked, display: Bool?
    var portable, closed, external, onBattery, critical, wake, fileVault, remoteLogin, sharing: Bool?
    var level: Int?
    var current, fresh: Permissions?
    var login: SMAppService.Status?
    enum Architecture: String { case arm64, x86_64 }
    var missingArch: Architecture?
}

protocol DesktopReadinessProbing {
    func read(interactive: Bool) async -> ReadinessSnapshot
}

struct DesktopReadinessService {
    let control: Bool
    let probe: DesktopReadinessProbing

    init(control: Bool = true, probe: DesktopReadinessProbing = SystemReadinessProbe()) {
        self.control = control
        self.probe = probe
    }

    func checkAll() async -> [ReadinessResult] {
        let d = await probe.read(interactive: false)
        var rows = [ReadinessResult]()
        func add(_ item: ReadinessItem, _ severity: ReadinessSeverity, _ ok: Bool?,
                 _ detail: String, _ action: ReadinessAction = .none) {
            let state: ReadinessState = ok == nil ? .unavailable : ok == true ? .pass : .action
            rows.append(ReadinessResult(item: item, severity: severity, state: state,
                                        detail: detail, action: state == .pass ? .none : action))
        }
        add(.install, .required, d.install, d.install == true ? "安装位置与签名正确" : "请重新安装签名版本")
        func permission(_ item: ReadinessItem, _ key: KeyPath<Permissions, Bool>, _ action: ReadinessAction) {
            let current = d.current?[keyPath: key], fresh = d.fresh?[keyPath: key]
            let restart = current == false && fresh == true
            let ok = fresh == true ? current : fresh
            let detail = restart ? "重启应用后权限生效" : ok == true ? "已授权" :
                ok == false ? "请在隐私与安全性中授权" : "无法核实新进程权限"
            add(item, item == .accessibility && !control ? .recommended : .required,
                ok, detail, restart ? .restart : action)
        }
        permission(.screen, \.screen, .screen)
        permission(.accessibility, \.accessibility, .accessibility)
        add(.password, .required, d.password, d.password == true ? "连接密码可用" : "请设置连接密码或授权读取", .password)
        add(.trustedKeychain, .required, d.trust, d.trust == true ? "可读取信任记录" : "请授权访问信任钥匙串", .trust)
        let loginText: String
        switch d.login {
        case .enabled: loginText = "已启用登录项"
        case .requiresApproval: loginText = "请在登录项中批准启动"
        case .notRegistered: loginText = "请启用登录时自动启动"
        case .notFound: loginText = "找不到登录项，请检查安装"
        default: loginText = "无法核实登录项"
        }
        add(.loginItem, .recommended, d.login.flatMap { status -> Bool? in
            switch status {
            case .enabled: return true
            case .requiresApproval, .notRegistered, .notFound: return false
            @unknown default: return nil
            }
        }, loginText, .login)
        let runtimeText = d.runtime == true ? "离线媒体测试通过" : "未通过离线媒体测试，请检查安装"
        add(.runtime, .required, d.runtime, runtimeText + (d.missingArch.map { "，缺少 " + $0.rawValue } ?? ""))
        add(.launcher, .required, d.launcher, d.launcher == true ? "启动器可执行" : "请重新安装 SSH 启动器")
        add(.graphicalSession, .required, d.session, d.session == true ? "当前用户已登录图形桌面" : "请确认当前用户已登录图形桌面")
        // WindowServer can omit the lock flag even for a valid console session.
        let unlocked = d.session == true ? d.sessionLocked.map { !$0 } : nil
        add(.sessionLock, unlocked == nil ? .limit : .required, unlocked,
            unlocked == nil ? "无法核实锁屏状态，连接前请确认 Mac 已解锁" :
                unlocked == true ? "桌面已解锁" : "请先解锁 Mac")
        add(.display, .required, d.display, d.display == true ? "有活动显示器" : "请连接并唤醒显示器")
        let lid = d.portable == false ? true : d.closed.flatMap { closed in
            closed ? d.external.flatMap { $0 ? d.onBattery.map { !$0 } : false } : true
        }
        add(.lid, .limit, lid, d.portable == false ? "台式 Mac 无需合盖设置" :
            d.closed == false ? "屏幕已打开" : lid == true ? "合盖，已接电源和外接显示器" : "请打开屏幕或连接电源和外接显示器")
        let low = d.onBattery == true && (d.level ?? 101) <= 20
        let level = d.level.map { "（\($0)%）" } ?? ""
        let powerText = low ? "电量低，请连接电源" :
            d.critical == true ? "电池或温度异常，请检查供电和散热" :
            d.portable == false ? "台式 Mac 请保持供电" : d.onBattery == true ? "正在使用电池，建议连接电源" :
            d.onBattery == false ? "已连接电源" : "无法核实供电状态"
        add(.battery, d.critical == true ? .required : .recommended,
            d.critical == true ? false : d.onBattery.map { !$0 }, powerText + level)
        add(.networkWake, d.wake == nil ? .limit : .recommended, d.wake,
            d.wake == true ? "已配置网络唤醒，实际唤醒取决于网络" : "请核实「唤醒以供网络访问」",
            d.portable == true ? .battery : d.portable == false ? .energy : .none)
        add(.fileVault, .limit, d.fileVault == false ? true : nil,
            d.fileVault == true ? "重启后需在本机解锁 FileVault" : d.fileVault == false ? "FileVault 未开启" : "无法核实 FileVault 状态")
        add(.remoteLogin, .required, d.remoteLogin, d.remoteLogin == true ? "远程登录服务已加载" : "请核实共享中的远程登录", .sharing)
        add(.screenSharing, .recommended, d.sharing, d.sharing == true ? "屏幕共享服务已加载" : "请核实共享中的屏幕共享", .sharing)
        let recovery = d.fileVault == true ? "FileVault 解锁前无法保证远程恢复" :
            d.fileVault == false && d.sharing == true && d.remoteLogin == true ?
            "重启后可能通过 VNC 登录，尚未验证" : "无法确认重启后可通过 VNC 恢复"
        add(.vncRecovery, .limit, nil, recovery)
        return rows
    }
}

struct SystemReadinessProbe: DesktopReadinessProbing {
    func read(interactive: Bool) async -> ReadinessSnapshot {
        var data = ReadinessSnapshot()
        let env = SystemDesktopEnvironmentReader().snapshot()
        data.current = Permissions(screen: env.screenAuthorized, accessibility: env.accessibilityAuthorized)
        data.fresh = await withCheckedContinuation { continuation in
            Permissions.probe { continuation.resume(returning: $0) }
        }
        data.login = SMAppService.mainApp.status
        // Keep process-wide keychain interaction changes serialized with menu accesses.
        let keys = await MainActor.run {
            () -> (Bool, Bool) in
            let password = (try? ConnectionPassword.load(interactive: false)) != nil
            let trust = (try? TrustedPhoneStore.open(interactive: false)) != nil
            return (password, trust)
        }
        data.password = keys.0
        data.trust = keys.1
        if let session = CGSessionCopyCurrentDictionary() as? [String: Any],
           let user = session[kCGSessionUserIDKey] as? uid_t,
           let console = session[kCGSessionOnConsoleKey] as? Bool,
           let login = session[kCGSessionLoginDoneKey] as? Bool {
            data.session = user == getuid() && console && login
            data.sessionLocked = env.sessionLocked
        }
        data.display = env.displayCount.map { $0 > 0 }
        data.external = env.externalDisplayAvailable
        data.closed = env.lidClosed
        data.onBattery = env.onBattery
        data.level = env.batteryLevel
        data.critical = env.thermalCritical || env.batteryCritical == true
        if let power = IOPSCopyPowerSourcesInfo()?.takeRetainedValue(),
           let sources = IOPSCopyPowerSourcesList(power)?.takeRetainedValue() as? [Any] {
            let types = sources.compactMap { source in
                let info = IOPSGetPowerSourceDescription(power, source as CFTypeRef)?.takeUnretainedValue()
                return (info as? [String: Any])?[kIOPSTypeKey] as? String
            }
            if types.count == sources.count { data.portable = types.contains(kIOPSInternalBatteryType) }
        }
        if env.lidClosed != nil || env.batteryLevel != nil { data.portable = true }
        let fm = FileManager.default
        let home = fm.homeDirectoryForCurrentUser
        let app = home.appendingPathComponent("Applications/Vijay Ghost Desktop.app")
        data.install = false
        var expected: String?
        #if VG_RELEASE
        if let team = Bundle.main.object(forInfoDictionaryKey: "VGDeveloperTeam") as? String,
           team.range(of: "^[A-Z0-9]{10}$", options: .regularExpression) != nil {
            expected = #"identifier "com.vghost.desktop" and anchor apple generic and certificate leaf[field.1.2.840.113635.100.6.1.13] exists and certificate leaf[subject.OU] = "\#(team)""#
        }
        #else
        let pin = home.appendingPathComponent("Library/Application Support/Vijay Ghost Desktop/signing.sha1")
        if let identity = try? String(contentsOf: pin, encoding: .ascii).trimmingCharacters(in: .whitespacesAndNewlines),
           identity.count == 40, identity.allSatisfy({ $0.isHexDigit }) {
            expected = #"identifier "com.vghost.desktop" and certificate leaf = H"\#(identity)""#
        }
        #endif
        if Bundle.main.bundleURL.path == app.path, let requirement = expected {
            data.install = output("/usr/bin/codesign", ["--verify", "--strict", "--all-architectures",
                                                       "-R=" + requirement, app.path]) != nil
        }
        data.launcher = fm.isExecutableFile(atPath: home.appendingPathComponent(".local/bin/vijay-desktop").path)
        data.runtime = false
        if data.install == true {
            checkRuntime(app.appendingPathComponent("Contents/Resources/runtime"), &data)
        }
        if let status = output("/usr/bin/fdesetup", ["status"]) {
            if status.hasPrefix("FileVault is On.") { data.fileVault = true }
            if status.trimmingCharacters(in: .whitespacesAndNewlines) == "FileVault is Off." { data.fileVault = false }
        }
        if let power = output("/usr/bin/pmset", ["-g", "custom"]) {
            let ac = power.components(separatedBy: "AC Power:").dropFirst().first
            for line in ac?.split(separator: "\n") ?? [] {
                let fields = line.split(whereSeparator: { $0.isWhitespace })
                if fields.count == 2 && fields[0] == "womp" && ["0","1"].contains(fields[1]) {
                    data.wake = fields[1] == "1"
                    break
                }
            }
        }
        data.remoteLogin = loaded("com.openssh.sshd")
        data.sharing = loaded("com.apple.screensharing")
        return data
    }

    private func loaded(_ label: String) -> Bool? {
        guard let text = output("/bin/launchctl", ["print", "system/" + label]) else { return nil }
        return text.contains("system/" + label + " = {") ? true : nil
    }

    private struct Manifest: Decodable {
        let v: Int
        let workers: [String: String]
    }

    func checkRuntime(_ directory: URL, _ data: inout ReadinessSnapshot) {
        data.runtime = false
        data.missingArch = nil
        #if arch(arm64)
        let native = "arm64", other = "x86_64"
        #else
        let native = "x86_64", other = "arm64"
        #endif
        guard let file = try? Data(contentsOf: directory.appendingPathComponent("runtime-manifest.json")),
              let manifest = try? JSONDecoder().decode(Manifest.self, from: file), manifest.v == 1 else { return }
        func verified(_ arch: String) -> URL? {
            let url = directory.appendingPathComponent(arch + "/vijay-share")
            guard FileManager.default.isExecutableFile(atPath: url.path),
                  let bytes = try? Data(contentsOf: url, options: .mappedIfSafe),
                  SHA256.hash(data: bytes).map({ String(format: "%02x", $0) }).joined() == manifest.workers[arch]
            else { return nil }
            return url
        }
        guard let worker = verified(native) else { data.missingArch = .init(rawValue: native); return }
        if verified(other) == nil { data.missingArch = .init(rawValue: other) }
        guard let line = output(worker.path, ["--stdio", "--demo"], demo: true)?.split(separator: "\n").first,
              line.hasPrefix("VG1 "),
              let cfg = try? JSONSerialization.jsonObject(with: Data(line.dropFirst(4).utf8)) as? [String: Any],
              cfg["demo"] as? Bool == true, let offer = cfg["offer"] as? [String: String],
              offer["type"] == "offer", offer["sdp"]?.hasPrefix("v=0") == true else { return }
        data.runtime = true
    }

    func checkFileAccess() -> String {
        let home = FileManager.default.homeDirectoryForCurrentUser.path
        let filters = FileAccessCheck.folders.map {
            NSPredicate(format:"eventMessage ENDSWITH %@", " " + home + "/" + $0.0)
        }
        let scope = NSCompoundPredicate(orPredicateWithSubpredicates:filters).predicateFormat
        let query = #"processID == 0 AND subsystem == "com.apple.sandbox.reporting" AND eventMessage CONTAINS "System Policy: sftp-server(" AND eventMessage CONTAINS " deny(" AND ("# + scope + ")"
        let records = output("/usr/bin/log", ["show","--last","3m","--style","compact","--predicate",query],timeout:10)
        return FileAccessCheck.summary(records,home:home)
    }

    // Drain while running. A wedged worker or inherited pipe cannot stall setup indefinitely.
    private func output(_ executable: String, _ args: [String], demo: Bool = false, timeout: Int = 5) -> String? {
        let process = Process(), pipe = Pipe(), input = Pipe()
        process.executableURL = URL(fileURLWithPath: executable)
        process.arguments = args
        process.standardError = FileHandle.nullDevice
        process.standardOutput = pipe
        if demo {
            input.fileHandleForWriting.write(Data("{\"type\":\"stop\"}\n".utf8))
            input.fileHandleForWriting.closeFile()
            process.standardInput = input.fileHandleForReading
        } else { process.standardInput = FileHandle.nullDevice }
        let done = DispatchSemaphore(value: 0)
        process.terminationHandler = { _ in done.signal() }
        do { try process.run() } catch { return nil }
        defer { if process.isRunning { kill(process.processIdentifier, SIGKILL) } }
        let deadline = DispatchTime.now() + .seconds(demo ? 20 : timeout)
        let handle = pipe.fileHandleForReading
        var output = Data(), fd = pollfd(fd: handle.fileDescriptor, events: Int16(POLLIN), revents: 0)
        while output.count < 262144 {
            let now = DispatchTime.now()
            guard now < deadline,
                  poll(&fd, 1, Int32((deadline.uptimeNanoseconds - now.uptimeNanoseconds) / 1000000)) > 0 else { return nil }
            var bytes = [UInt8](repeating: 0, count: 8192)
            let count = Darwin.read(fd.fd, &bytes, bytes.count)
            guard count >= 0 else { return nil }
            if count == 0 { break }
            output.append(contentsOf: bytes.prefix(count))
        }
        guard output.count < 262144, done.wait(timeout: deadline) == .success,
              process.terminationReason == .exit, process.terminationStatus == 0 else { return nil }
        return String(data: output, encoding: .utf8)
    }
}

// The desktop app and sshd have separate grants. Only report observed SFTP denials.
// Run on explicit request, never as a remote desktop or installation prerequisite.
enum FileAccessCheck {
    static let folders = [("Downloads","下载"), ("Desktop","桌面"), ("Documents","文稿")]
    static func summary(_ output: String?, home: String) -> String {
        guard let output else { return "无法确认远程文件权限。系统日志不可用，请在手机上打开目标文件夹验证。" }
        let lines = output.split(separator:"\n").filter {
            $0.contains("System Policy: sftp-server(") && $0.contains(" deny(")
        }
        let denied = folders.compactMap { folder, label in
            lines.contains { $0.hasSuffix(" " + home + "/" + folder) } ? label : nil
        }
        if denied.isEmpty { return "最近 3 分钟未发现相关拒绝记录，无法确认是否已授权。请在手机上打开目标文件夹验证。" }
        return "最近 3 分钟，macOS 曾拒绝远程登录服务访问「" + denied.joined(separator:"」「") + "」。如果刚改过权限，请在手机上重试。"
    }

    static func prepareFolder(in home: URL) -> URL? {
        let folder = home.appendingPathComponent("Vijay-Transfer", isDirectory:true)
        guard mkdir(folder.path, 0o700) == 0 || errno == EEXIST else { return nil }
        var info = stat()
        guard lstat(folder.path, &info) == 0, (info.st_mode & S_IFMT) == S_IFDIR,
              info.st_uid == getuid(), info.st_mode & 0o077 == 0,
              access(folder.path, R_OK | W_OK | X_OK) == 0 else { return nil }
        return folder
    }
}
