@main struct TestDesktopEnvironment {
    static func main() {
        let ready = DesktopEnvironmentSnapshot(
            sessionLocked: false, displayCount: 1, lidClosed: false, externalDisplayAvailable: false,
            onBattery: true, batteryLevel: 42, batteryCritical: false, thermalCritical: false,
            screenAuthorized: true, accessibilityAuthorized: true
        )
        precondition(ready.captureFailure(control: true) == nil)

        var locked = ready
        locked.sessionLocked = true
        precondition(locked.captureFailure(control: false) == .userSessionLocked)
        locked.displayCount = 0
        precondition(locked.captureFailure(control: true) == .userSessionLocked)

        var notebook = ready
        notebook.displayCount = 0
        precondition(notebook.captureFailure(control: false) == .displayUnavailable)
        notebook.lidClosed = true
        precondition(notebook.captureFailure(control: false) == .lidClosedNoDisplay)
        notebook.displayCount = 1
        precondition(notebook.captureFailure(control: true) == .lidClosedNoDisplay)
        notebook.externalDisplayAvailable = true
        precondition(notebook.captureFailure(control: true) == nil)

        var power = ready
        power.batteryLevel = 3
        precondition(power.captureFailure(control: true) == nil)
        power.batteryCritical = true
        precondition(power.captureFailure(control: true) == .batteryCritical)
        power = ready
        power.onBattery = false
        power.thermalCritical = true
        precondition(power.captureFailure(control: false) == .batteryCritical)

        var permissions = ready
        permissions.accessibilityAuthorized = false
        precondition(permissions.captureFailure(control: false) == nil)
        precondition(permissions.captureFailure(control: true) == .accessibilityPermissionRevoked)
        permissions.accessibilityAuthorized = true
        permissions.screenAuthorized = false
        precondition(permissions.captureFailure(control: false) == .screenPermissionRevoked)
        precondition(permissions.captureFailure(control: true) == .screenPermissionRevoked)

        var unknown = DesktopEnvironmentSnapshot(
            sessionLocked: nil, displayCount: nil, lidClosed: nil, externalDisplayAvailable: nil,
            onBattery: nil, batteryLevel: nil, batteryCritical: nil, thermalCritical: false,
            screenAuthorized: true, accessibilityAuthorized: true
        )
        precondition(unknown.captureFailure(control: true) == nil)
        unknown.lidClosed = true
        precondition(unknown.captureFailure(control: true) == nil)
        unknown.displayCount = 0
        precondition(unknown.captureFailure(control: true) == .lidClosedNoDisplay)

        print("Desktop environment tests passed")
    }
}
