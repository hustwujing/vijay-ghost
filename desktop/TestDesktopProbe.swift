import AppKit

@main struct TestDesktopProbe {
    final class Environment: DesktopEnvironmentReading {
        var reads = 0
        var value = DesktopEnvironmentSnapshot(
            sessionLocked: nil, displayCount: 1, lidClosed: false, externalDisplayAvailable: false,
            onBattery: false, batteryLevel: nil, batteryCritical: false, thermalCritical: false,
            screenAuthorized: true, accessibilityAuthorized: true
        )
        func snapshot() -> DesktopEnvironmentSnapshot { reads += 1; return value }
    }

    static func readiness() {
        var session: [String: Any] = [kCGSessionUserIDKey: getuid(), kCGSessionOnConsoleKey: true,
                                      kCGSessionLoginDoneKey: true]
        let environment = Environment()
        func result(_ control: Bool = false, allow: Bool = true) -> DesktopProbe.Result {
            DesktopProbe.evaluate(session: session, environment: environment, control: control, allowControl: allow)
        }
        session[kCGSessionLoginDoneKey] = false
        precondition(result() == .loginWindow)
        session[kCGSessionLoginDoneKey] = true
        session[kCGSessionOnConsoleKey] = false
        precondition(result() == .locked)
        session[kCGSessionOnConsoleKey] = true
        session[kCGSessionUserIDKey] = getuid() + 1
        precondition(result() == .loginWindow)
        session[kCGSessionUserIDKey] = getuid()
        session["CGSSessionScreenIsLocked"] = true
        precondition(result() == .locked && environment.reads == 0)
        session["CGSSessionScreenIsLocked"] = nil
        precondition(result(true) == .ready && environment.reads == 1)
        precondition(result(true, allow: false) == .permissionUnavailable)
        environment.value.accessibilityAuthorized = false
        precondition(result() == .ready && result(true) == .permissionUnavailable)
        environment.value.screenAuthorized = false
        precondition(result() == .permissionUnavailable)
        environment.value.screenAuthorized = true
        environment.value.sessionLocked = true
        precondition(result() == .locked)
        environment.value.sessionLocked = false
        for count: Int? in [0, nil] {
            environment.value.displayCount = count
            precondition(result() == .runtimeUnavailable)
        }
        environment.value.displayCount = 1
        environment.value.lidClosed = true
        precondition(result() == .runtimeUnavailable)
        environment.value.externalDisplayAvailable = true
        precondition(result() == .ready)
        environment.value.batteryCritical = true
        precondition(result() == .runtimeUnavailable)
        environment.value.batteryCritical = false
        environment.value.thermalCritical = true
        precondition(result() == .runtimeUnavailable)
    }

    static func channel() throws {
        let fm = FileManager.default
        let folder = URL(fileURLWithPath: "/tmp/vg-\(UUID())")
        try fm.createDirectory(at: folder, withIntermediateDirectories: false, attributes: [.posixPermissions: 0o700])
        defer { try? fm.removeItem(at: folder) }
        let marker = folder.appendingPathComponent("probe-view.vgsession")
        let control = folder.appendingPathComponent("probe-control.vgsession")
        let password = folder.appendingPathComponent("password-view.vgsession")
        for file in [marker, control, password] {
            precondition(fm.createFile(atPath: file.path, contents: nil, attributes: [.posixPermissions: 0o600]))
        }
        let path = folder.appendingPathComponent("probe.sock").path
        let server = socket(AF_UNIX, SOCK_STREAM, 0)
        defer { close(server) }
        var address = sockaddr_un()
        address.sun_family = sa_family_t(AF_UNIX)
        withUnsafeMutableBytes(of: &address.sun_path) { $0.copyBytes(from: path.utf8CString.map { UInt8(bitPattern: $0) }) }
        let size = socklen_t(MemoryLayout<sockaddr_un>.size)
        precondition(withUnsafePointer(to: &address) {
            $0.withMemoryRebound(to: sockaddr.self, capacity: 1) { bind(server, $0, size) }
        } == 0 && chmod(path, 0o600) == 0 && listen(server, 4) == 0)
        func valid(_ files: [URL], _ expected: URL? = nil) -> Bool {
            DesktopProbe.request(files, expected: expected) != nil
        }
        precondition(valid([marker], marker.resolvingSymlinksInPath()) && valid([control]))
        precondition(!valid([password]) && !valid([marker], control) && !valid([marker, marker]))
        precondition(!valid([folder.appendingPathComponent("../\(folder.lastPathComponent)/probe-view.vgsession")]))
        precondition(!valid([URL(string: marker.absoluteString + "?extra")!]))
        for authority in ["user@", ":90"] {
            if valid([URL(string: "file://\(authority)\(marker.path)")!]) {
                print("Accepted a non-local file URL")
                exit(1)
            }
        }
        let normal = folder.appendingPathComponent("screen.sock").path
        precondition(rename(path, normal) == 0 && !valid([marker]))
        precondition(DesktopChannel(password, probe: false)?.command == "password-view")
        let sidecar = folder.appendingPathComponent("diagnostic-id")
        let id = "0123456789abcdef0123456789abcdef"
        precondition(fm.createFile(atPath: sidecar.path, contents: Data(id.utf8), attributes: [.posixPermissions: 0o600]))
        precondition(DesktopChannel(password, probe: false)?.diagnosticID == id)
        precondition(chmod(sidecar.path, 0o644) == 0)
        precondition(DesktopChannel(password, probe: false)?.diagnosticID == nil)
        precondition(unlink(sidecar.path) == 0)
        precondition(DesktopChannel(marker, probe: false) == nil && rename(normal, path) == 0)
        precondition(chmod(folder.path, 0o755) == 0 && !valid([marker]))
        precondition(chmod(folder.path, 0o700) == 0)
        precondition(chmod(marker.path, 0o644) == 0 && !valid([marker]))
        precondition(chmod(marker.path, 0o600) == 0)
        precondition(chmod(path, 0o666) == 0 && !valid([marker]))
        precondition(chmod(path, 0o600) == 0)
        var metadata = stat()
        precondition(lstat(path, &metadata) == 0)
        metadata.st_uid = getuid() + 1
        precondition(!DesktopChannel.privateItem(metadata, type: S_IFSOCK, mode: 0o600))

        let alias = folder.appendingPathExtension("alias")
        try fm.createSymbolicLink(at: alias, withDestinationURL: folder)
        defer { try? fm.removeItem(at: alias) }
        precondition(!valid([alias.appendingPathComponent(marker.lastPathComponent)]))
        try fm.removeItem(at: control)
        try fm.createSymbolicLink(at: control, withDestinationURL: marker)
        precondition(!valid([control]))
        try fm.removeItem(at: control)
        try fm.linkItem(at: marker, to: control)
        precondition(!valid([marker]))
        try fm.removeItem(at: control)
        let moved = folder.appendingPathComponent("other.sock").path
        precondition(rename(path, moved) == 0 && symlink(moved, path) == 0 && !valid([marker]))
        precondition(unlink(path) == 0 && rename(moved, path) == 0)
        try Data("proof\n".utf8).write(to: marker)
        precondition(!valid([marker]))
        try Data().write(to: marker)
        precondition(chmod(marker.path, 0o600) == 0)
        for extra in [false, true] {
            let done = DispatchSemaphore(value: 0)
            DispatchQueue.global().async {
                DesktopProbe.respond([marker], expected: marker) { control in
                    precondition(!control && !extra)
                    return .ready
                }
                done.signal()
            }
            var ready = pollfd(fd: server, events: Int16(POLLIN), revents: 0)
            precondition(poll(&ready, 1, 1000) == 1)
            let peer = accept(server, nil, nil)
            precondition(peer >= 0)
            if extra { precondition(write(peer, "proof", 5) == 5) }
            shutdown(peer, SHUT_WR)
            precondition(done.wait(timeout: .now() + 2) == .success)
            let file = FileHandle(fileDescriptor: peer, closeOnDealloc: true)
            let data = (try? file.readToEnd()) ?? Data()
            precondition(data == Data((extra ? "" : "VG-PROBE 1 READY\n").utf8))
        }
    }

    static func main() throws {
        readiness()
        try channel()
        print("Desktop probe tests passed")
    }
}
