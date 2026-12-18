import AppKit

/// A marker and a socket owned by the current user in one private /tmp directory.
struct DesktopChannel {
    let command: String
    let marker: String
    private let socketPath: String

    static func privateItem(_ info: stat, type: mode_t, mode: mode_t) -> Bool {
        info.st_uid == getuid() && info.st_mode & S_IFMT == type &&
            info.st_mode & 0o7777 == mode && (type == S_IFDIR || info.st_nlink == 1)
    }

    init?(_ url: URL, probe: Bool) {
        guard url.isFileURL, (url.host ?? "").isEmpty, url.user == nil, url.password == nil,
              url.port == nil, url.query == nil, url.fragment == nil,
              !url.hasDirectoryPath, !url.path.utf8.contains(0) else { return nil }
        // Only the system /tmp alias is allowed. Never resolve a user-controlled symlink.
        let path = url.path.hasPrefix("/private/tmp/") ? String(url.path.dropFirst(8)) : url.path
        let parts = path.split(separator: "/", omittingEmptySubsequences: false)
        guard parts.count == 4, parts[0].isEmpty, parts[1] == "tmp",
              !parts[2].isEmpty, parts[2] != ".", parts[2] != ".." else { return nil }
        let commands = probe ? ["probe-view", "probe-control"] :
            ["app-view", "app-control", "web-view", "web-control", "password-view", "password-control"]
        guard let name = commands.first(where: { parts[3] == "\($0).vgsession" }) else { return nil }
        let directory = "/private/tmp/" + parts[2]
        let file = directory + "/" + parts[3]
        let channel = directory + (probe ? "/probe.sock" : "/screen.sock")
        var info = stat()
        guard lstat(directory, &info) == 0, Self.privateItem(info, type: S_IFDIR, mode: 0o700),
              lstat(file, &info) == 0, Self.privateItem(info, type: S_IFREG, mode: 0o600), info.st_size == 0,
              lstat(channel, &info) == 0, Self.privateItem(info, type: S_IFSOCK, mode: 0o600) else { return nil }
        command = name
        marker = file
        socketPath = channel
    }

    // Only read optional metadata inside the already validated request directory.
    var diagnosticID: String? {
        guard command.hasPrefix("password-") else { return nil }
        let path = (marker as NSString).deletingLastPathComponent + "/diagnostic-id"
        let fd = open(path, O_RDONLY | O_NOFOLLOW | O_NONBLOCK | O_CLOEXEC)
        guard fd >= 0 else { return nil }
        defer { close(fd) }
        var info = stat()
        guard fstat(fd, &info) == 0, Self.privateItem(info, type: S_IFREG, mode: 0o600),
              info.st_size == 32 else { return nil }
        var bytes = [UInt8](repeating: 0, count: 33)
        guard read(fd, &bytes, 33) == 32 else { return nil }
        let id = String(decoding: bytes.prefix(32), as: UTF8.self)
        return DesktopLogPolicy.isSessionId(id) ? id : nil
    }

    func connectSocket() -> FileHandle? {
        var address = sockaddr_un()
        address.sun_family = sa_family_t(AF_UNIX)
        let path = socketPath.utf8CString
        guard path.count <= MemoryLayout.size(ofValue: address.sun_path) else { return nil }
        withUnsafeMutableBytes(of: &address.sun_path) { $0.copyBytes(from: path.map { UInt8(bitPattern: $0) }) }
        let fd = socket(AF_UNIX, SOCK_STREAM, 0)
        guard fd >= 0 else { return nil }
        let size = socklen_t(MemoryLayout<sockaddr_un>.size)
        let result = withUnsafePointer(to: &address) {
            $0.withMemoryRebound(to: sockaddr.self, capacity: 1) { connect(fd, $0, size) }
        }
        var uid: uid_t = 0, gid: gid_t = 0
        guard result == 0, getpeereid(fd, &uid, &gid) == 0, uid == getuid() else {
            close(fd)
            return nil
        }
        return FileHandle(fileDescriptor: fd, closeOnDealloc: true)
    }
}

enum DesktopProbe {
    enum Result: String {
        case ready = "READY"
        case locked = "LOCKED"
        case loginWindow = "LOGIN_WINDOW"
        case runtimeUnavailable = "RUNTIME_UNAVAILABLE"
        case permissionUnavailable = "PERMISSION_UNAVAILABLE"
    }

    static func evaluate(session: [String: Any]?, environment: DesktopEnvironmentReading,
                         control: Bool, allowControl: Bool) -> Result {
        guard let session, session[kCGSessionLoginDoneKey] as? Bool == true,
              session[kCGSessionUserIDKey] as? uid_t == getuid() else { return .loginWindow }
        guard session[kCGSessionOnConsoleKey] as? Bool == true,
              session["CGSSessionScreenIsLocked"] as? Bool != true else { return .locked }
        let snapshot = environment.snapshot()
        switch snapshot.captureFailure(control: control) {
        case .userSessionLocked: return .locked
        case .screenPermissionRevoked, .accessibilityPermissionRevoked: return .permissionUnavailable
        case nil:
            if control && !allowControl { return .permissionUnavailable }
            return (snapshot.displayCount ?? 0) > 0 ? .ready : .runtimeUnavailable
        default: return .runtimeUnavailable
        }
    }

    private static func current(control: Bool) -> Result {
        evaluate(session: CGSessionCopyCurrentDictionary() as? [String: Any],
                 environment: SystemDesktopEnvironmentReader(), control: control,
                 allowControl: UserDefaults.standard.bool(forKey: "acceptControlRequests"))
    }

    static func request(_ urls: [URL], expected: URL?) -> DesktopChannel? {
        guard urls.count == 1, let channel = DesktopChannel(urls[0], probe: true) else { return nil }
        if let expected, DesktopChannel(expected, probe: true)?.marker != channel.marker { return nil }
        return channel
    }

    static func respond(_ urls: [URL], expected: URL?, readiness: (Bool) -> Result = current) {
        guard let channel = request(urls, expected: expected), let socket = channel.connectSocket() else { return }
        defer { try? socket.close() }
        // A probe has no stdin. Require the worker's half-close and reject even one extra byte.
        var readable = pollfd(fd: socket.fileDescriptor, events: Int16(POLLIN), revents: 0)
        var byte: UInt8 = 0
        guard poll(&readable, 1, 1000) == 1, read(socket.fileDescriptor, &byte, 1) == 0 else { return }
        let state = readiness(channel.command == "probe-control")
        try? socket.write(contentsOf: Data("VG-PROBE 1 \(state.rawValue)\n".utf8))
    }
}

/// On a cold launch, Launch Services supplies both an open event and --args.
/// Never instantiate the menu delegate, even for an invalid probe request.
@MainActor final class DesktopProbeDelegate: NSObject, NSApplicationDelegate {
    private let expected: URL
    private var received = false

    private init(expected: URL) { self.expected = expected }

    static func run(arguments: [String]) {
        guard arguments.count == 3, arguments[1] == "--desktop-probe", arguments[2].hasPrefix("/") else { exit(2) }
        let expected = URL(fileURLWithPath: arguments[2])
        guard DesktopChannel(expected, probe: true) != nil else { exit(2) }
        let delegate = DesktopProbeDelegate(expected: expected)
        let app = NSApplication.shared
        app.delegate = delegate
        app.setActivationPolicy(.prohibited)
        DispatchQueue.global().asyncAfter(deadline: .now() + 5) { exit(1) }
        withExtendedLifetime(delegate) { app.run() }
    }

    func application(_ application: NSApplication, open urls: [URL]) {
        guard !received else { return }
        received = true
        DispatchQueue.global().async { [expected] in
            DesktopProbe.respond(urls, expected: expected)
            exit(0)
        }
    }
}
