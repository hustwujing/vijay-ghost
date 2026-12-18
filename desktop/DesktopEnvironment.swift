import ApplicationServices
import Foundation
import IOKit.ps
import IOKit.pwr_mgt

struct DesktopEnvironmentSnapshot {
    // A missing probe is unknown, not evidence that the desktop is unavailable.
    var sessionLocked: Bool?
    var displayCount: Int?
    var lidClosed: Bool?
    var externalDisplayAvailable: Bool?
    var onBattery: Bool?
    var batteryLevel: Int? // Percent of full capacity.
    var batteryCritical: Bool?
    var thermalCritical: Bool
    var screenAuthorized: Bool
    var accessibilityAuthorized: Bool

    func captureFailure(control: Bool) -> DesktopFailure? {
        if sessionLocked == true { return .userSessionLocked }
        if batteryCritical == true || thermalCritical { return .batteryCritical }
        if !screenAuthorized { return .screenPermissionRevoked }
        if control && !accessibilityAuthorized { return .accessibilityPermissionRevoked }
        if lidClosed == true && (displayCount == 0 || externalDisplayAvailable == false) {
            return .lidClosedNoDisplay
        }
        if displayCount == 0 { return .displayUnavailable }
        return nil
    }
}

protocol DesktopEnvironmentReading {
    func snapshot() -> DesktopEnvironmentSnapshot
}

struct SystemDesktopEnvironmentReader: DesktopEnvironmentReading {
    func snapshot() -> DesktopEnvironmentSnapshot {
        let displays = activeDisplays()
        let power = IOPSCopyPowerSourcesInfo()?.takeRetainedValue()
        return DesktopEnvironmentSnapshot(
            sessionLocked: sessionLocked(),
            displayCount: displays?.count,
            lidClosed: lidClosed(),
            externalDisplayAvailable: displays?.contains { CGDisplayIsBuiltin($0) == 0 },
            onBattery: power.flatMap { IOPSGetProvidingPowerSourceType($0)?.takeUnretainedValue() }
                .map { ($0 as String) == kIOPMBatteryPowerKey },
            batteryLevel: power.flatMap(batteryLevel),
            batteryCritical: IOPSGetBatteryWarningLevel() == kIOPSLowBatteryWarningFinal,
            thermalCritical: ProcessInfo.processInfo.thermalState == .critical,
            screenAuthorized: CGPreflightScreenCaptureAccess(),
            accessibilityAuthorized: AXIsProcessTrusted()
        )
    }

    private func sessionLocked() -> Bool? {
        guard let session = CGSessionCopyCurrentDictionary() as? [String: Any] else { return nil }
        if session[kCGSessionOnConsoleKey] as? Bool == false ||
            session[kCGSessionLoginDoneKey] as? Bool == false { return true }
        // The optional lock flag isn't present in every WindowServer session.
        return session["CGSSessionScreenIsLocked"] as? Bool
    }

    private func activeDisplays() -> [CGDirectDisplayID]? {
        var count: UInt32 = 0
        guard CGGetActiveDisplayList(0, nil, &count) == .success else { return nil }
        guard count > 0 else { return [] }
        var ids = [CGDirectDisplayID](repeating: 0, count: Int(count))
        guard CGGetActiveDisplayList(count, &ids, &count) == .success else { return nil }
        return Array(ids.prefix(Int(count)))
    }

    private func lidClosed() -> Bool? {
        let root = IOServiceGetMatchingService(kIOMainPortDefault, IOServiceMatching("IOPMrootDomain"))
        guard root != IO_OBJECT_NULL else { return nil }
        defer { IOObjectRelease(root) }
        return IORegistryEntryCreateCFProperty(root, kAppleClamshellStateKey as CFString, nil, 0)?
            .takeRetainedValue() as? Bool
    }

    private func batteryLevel(_ power: CFTypeRef) -> Int? {
        guard let sources = IOPSCopyPowerSourcesList(power)?.takeRetainedValue() as? [Any] else { return nil }
        for source in sources {
            guard let info = IOPSGetPowerSourceDescription(power, source as CFTypeRef)?
                    .takeUnretainedValue() as? [String: Any],
                  info[kIOPSTypeKey] as? String == kIOPSInternalBatteryType,
                  let current = info[kIOPSCurrentCapacityKey] as? Int,
                  let maximum = info[kIOPSMaxCapacityKey] as? Int,
                  maximum > 0, (0...maximum).contains(current) else { continue }
            return Int((Double(current) * 100 / Double(maximum)).rounded())
        }
        return nil
    }
}
