import ServiceManagement
import Foundation
import CryptoKit

private struct FakeProbe: DesktopReadinessProbing {
    var data: ReadinessSnapshot
    func read(interactive: Bool) async -> ReadinessSnapshot {
        precondition(!interactive)
        return data
    }
}

@main struct TestDesktopReadiness {
    static func main() async throws {
        let line = "System Policy: sftp-server(123) deny(1) file-read-data /Users/test/Downloads"
        precondition(FileAccessCheck.summary(line, home:"/Users/test").contains("下载"))
        precondition(!FileAccessCheck.summary(line, home:"/Users/test").contains("/Users/"))
        precondition(FileAccessCheck.summary(line, home:"/Users/other").contains("无法确认"))
        precondition(FileAccessCheck.summary(nil, home:"/Users/test").contains("无法确认"))
        precondition(FileAccessCheck.summary("", home:"/Users/test").contains("无法确认"))
        precondition(FileAccessCheck.summary(line + "/private", home:"/Users/test").contains("无法确认"))
        precondition(FileAccessCheck.summary(line.replacingOccurrences(of:"sftp-server",with:"other"), home:"/Users/test").contains("无法确认"))
        let fm = FileManager.default
        let temp = fm.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        try fm.createDirectory(at:temp,withIntermediateDirectories:false)
        defer { try? fm.removeItem(at:temp) }
        let folder = FileAccessCheck.prepareFolder(in:temp)!
        precondition(FileAccessCheck.prepareFolder(in:temp) == folder)
        try fm.removeItem(at:folder)
        try fm.createSymbolicLink(at:folder, withDestinationURL:temp)
        precondition(FileAccessCheck.prepareFolder(in:temp) == nil)
        try runtime()
        var data = ReadinessSnapshot()
        func rows(_ control: Bool = true) async -> [ReadinessItem: ReadinessResult] {
            let values = await DesktopReadinessService(control: control, probe: FakeProbe(data: data)).checkAll()
            precondition(values.count == ReadinessItem.allCases.count)
            return Dictionary(uniqueKeysWithValues: values.map { ($0.item, $0) })
        }
        var r = await rows()
        precondition(r.values.allSatisfy { $0.state == .unavailable })
        precondition(r[.screen]?.severity == .required && r[.networkWake]?.severity == .limit)
        data.session = true
        r = await rows()
        precondition(r[.graphicalSession]?.state == .pass)
        precondition(r[.sessionLock]?.state == .unavailable && r[.sessionLock]?.severity == .limit)
        data.sessionLocked = true
        r = await rows()
        precondition(r[.sessionLock]?.state == .action && r[.sessionLock]?.severity == .required)
        data.sessionLocked = false
        r = await rows()
        precondition(r[.sessionLock]?.state == .pass)
        data.session = false
        r = await rows()
        precondition(r[.graphicalSession]?.state == .action && r[.sessionLock]?.state == .unavailable)
        data.current = Permissions(screen: false, accessibility: false)
        data.fresh = Permissions(screen: true, accessibility: false)
        data.runtime = false
        r = await rows()
        precondition(r[.screen]?.action == .restart && r[.accessibility]?.severity == .required)
        precondition(r[.runtime]?.state == .action)
        r = await rows(false)
        precondition(r[.accessibility]?.severity == .recommended)
        data.current = Permissions(screen: true, accessibility: true)
        data.fresh = Permissions(screen: false, accessibility: true)
        for status in [SMAppService.Status.enabled, .requiresApproval, .notRegistered, .notFound] {
            data.login = status
            r = await rows()
            precondition(r[.screen]?.action == .screen)
            precondition((r[.loginItem]?.state == .pass) == (status == .enabled))
        }
        for vault in [true, false, nil] {
            for sharing in [true, false, nil] {
                data.fileVault = vault
                data.sharing = sharing
                data.remoteLogin = true
                r = await rows()
                let recovery = r[.vncRecovery]!
                precondition(recovery.state != .pass) // No login test.
                precondition(recovery.detail.contains("可能") == (vault == false && sharing == true))
            }
        }
        data.portable = false
        r = await rows()
        precondition(r[.battery]!.detail.contains("台式"))
        data.portable = true
        data.closed = true
        data.external = false
        data.onBattery = true
        data.level = 20
        r = await rows()
        precondition(r[.lid]?.state == .action)
        precondition(r[.battery]!.detail.contains("20%") && r[.battery]!.detail.contains("电量低"))
        data.external = true
        data.level = 21
        r = await rows()
        precondition(r[.lid]?.state != .pass && !r[.battery]!.detail.contains("电量低"))
        data.onBattery = false
        r = await rows()
        precondition(r[.lid]?.state == .pass)
        let json = String(decoding: try JSONEncoder().encode(Array(r.values)), as: UTF8.self)
        precondition(!json.contains("/") && !json.contains("@"))
    }

    private static func runtime() throws {
        let fm = FileManager.default
        let directory = fm.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        defer { try? fm.removeItem(at: directory) }
        let probe = SystemReadinessProbe()
        var data = ReadinessSnapshot()
        probe.checkRuntime(directory, &data)
        precondition(data.runtime == false)
        #if arch(arm64)
        let arch = "arm64"
        #else
        let arch = "x86_64"
        #endif
        let bin = directory.appendingPathComponent(arch)
        try fm.createDirectory(at: bin, withIntermediateDirectories: true)
        let worker = bin.appendingPathComponent("vijay-share")
        let body = Data(#"""
        #!/bin/sh
        [ "$*" = "--stdio --demo" ] || exit 1
        read -r input
        [ "$input" = '{"type":"stop"}' ] || exit 2
        echo 'VG1 {"demo":true,"offer":{"type":"offer","sdp":"v=0"}}'
        """#.utf8)
        try body.write(to: worker)
        try fm.setAttributes([.posixPermissions: 0o700], ofItemAtPath: worker.path)
        let hash = SHA256.hash(data: body).map { String(format: "%02x", $0) }.joined()
        let json = try JSONSerialization.data(withJSONObject: ["v": 1, "workers": [arch: hash]])
        try json.write(to: directory.appendingPathComponent("runtime-manifest.json"))
        probe.checkRuntime(directory, &data)
        precondition(data.runtime == true && data.missingArch != nil)
        try (body + Data([10])).write(to: worker)
        probe.checkRuntime(directory, &data)
        precondition(data.runtime == false)
    }
}
