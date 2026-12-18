# Remote Desktop Power and Capture Reliability Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Wake an authenticated Mac desktop, keep it available only for the handshake/session lifetime, and classify capture failures accurately across Mac mini and MacBook.

**Architecture:** Put all IOKit calls behind an injectable, reference-counted power lease. Snapshot login, lock, lid, battery, and display state before ScreenCaptureKit starts; return typed failures through the status protocol instead of letting Android infer from its current step.

**Tech Stack:** Swift, IOKit power management, ScreenCaptureKit, AppKit, existing SSH status protocol

**Spec:** `docs/superpowers/specs/2026-12-18-zero-touch-remote-desktop-design.md`

## Global Constraints

- Never wake the display before password and device proof succeed.
- Handshake system-sleep lease is 45 seconds; display wake wait is at most 8 seconds; session limit remains 20 minutes.
- Release every assertion on failure, cancellation, last-viewer disconnect, or process termination.
- Do not fight user sleep, unsupported lid-close policy, critical battery, or thermal shutdown.
- Locked sessions return `USER_SESSION_LOCKED` and use VNC; WebRTC never enters a macOS password.

## Review Focus

- Cancellation during the 8-second wake loop must release the handshake lease; covered by Task 2 cancellation test.
- Two viewers and one controller must share one capture lease without premature release; covered by Task 3 reference-count test.
- A display that wakes after several polls must start capture once, not create duplicate streams; covered by Task 3 delayed-display test.
- Lid closed with a valid external display must remain supported; covered by Task 1 environment matrix test.
- Battery/thermal state changes during a session must report status without leaking assertions; covered by Task 3 backend-failure test.

---

### Task 1: Testable desktop environment classification

**Files:**
- Create: `desktop/DesktopEnvironment.swift`
- Create: `desktop/TestDesktopEnvironment.swift`
- Modify: `desktop/build-mac.sh`

**Interfaces:**
- Produces `struct DesktopEnvironmentSnapshot` with `sessionLocked`, `displayCount`, `lidClosed`, `externalDisplayAvailable`, `onBattery`, `batteryLevel`, `batteryCritical`, `thermalCritical`, `screenAuthorized`, `accessibilityAuthorized`.
- Produces `protocol DesktopEnvironmentReading { func snapshot() -> DesktopEnvironmentSnapshot }` and `SystemDesktopEnvironmentReader`.
- Produces `DesktopEnvironmentSnapshot.captureFailure(control:) -> DesktopFailure?`.

- [ ] **Step 1: Write the failing environment matrix test**

Assert locked → `USER_SESSION_LOCKED`; no display + lid closed → `LID_CLOSED_NO_DISPLAY`; no display otherwise → `DISPLAY_UNAVAILABLE`; lid closed + external display → allowed; critical battery or critical thermal state → `BATTERY_CRITICAL`; view mode ignores missing Accessibility but control mode does not.

- [ ] **Step 2: Run and verify failure**

Run: `swiftc -parse-as-library desktop/DesktopStatusProtocol.swift desktop/DesktopEnvironment.swift desktop/TestDesktopEnvironment.swift -o desktop/.build/test-environment && desktop/.build/test-environment`

- [ ] **Step 3: Implement the reader and pure classifier**

Read lock/session state via supported CoreGraphics session metadata, displays via CoreGraphics/ScreenCaptureKit, lid/power via IOKit. Treat unavailable probes as unknown and fail only when capture prerequisites are actually absent.

- [ ] **Step 4: Run the matrix test**

Expected: PASS on pure injected snapshots; no machine state mutation.

- [ ] **Step 5: Commit**

```bash
git add desktop/DesktopEnvironment.swift desktop/TestDesktopEnvironment.swift desktop/build-mac.sh
git commit -m "feat: classify Mac desktop availability"
```

### Task 2: Reference-counted power lease

**Files:**
- Create: `desktop/DesktopPowerLease.swift`
- Create: `desktop/TestDesktopPowerLease.swift`
- Modify: `desktop/build-mac.sh`

**Interfaces:**
- Produces `protocol PowerManaging` with `declareRemoteUserActivity()`, `create(_ kind: PowerAssertionKind, timeout: TimeInterval)`, and `release(_ token: PowerAssertionToken)`.
- Produces `@MainActor final class DesktopPowerLease` with `beginHandshake() throws`, `beginCapture() throws`, `retainCapture()`, `releaseCapture()`, and `close()`.
- `PowerAssertionKind` is exactly `.handshakeSystem`, `.sessionSystem`, `.sessionDisplay`.

- [ ] **Step 1: Write failing lease lifecycle tests with a fake backend**

Assert no calls before `beginHandshake`; one remote-user declaration and 45-second handshake assertion; capture upgrades to system+display assertions; N consumers release only after N calls; duplicate close is harmless; every injected backend error closes previously created tokens.

- [ ] **Step 2: Run and verify failure**

Run: `swiftc -parse-as-library desktop/DesktopPowerLease.swift desktop/TestDesktopPowerLease.swift -o desktop/.build/test-power && desktop/.build/test-power`

- [ ] **Step 3: Implement the lease and IOKit backend**

Use `IOPMAssertionDeclareUserActivity` with remote-user activity and named IOPM assertions. Add the required IOKit link flags to `build-mac.sh`.

- [ ] **Step 4: Run lifecycle tests and inspect a local assertion smoke test**

Expected: fake tests PASS; a short smoke build creates and releases named Vijay Ghost assertions without leaving entries in `pmset -g assertions`.

- [ ] **Step 5: Commit**

```bash
git add desktop/DesktopPowerLease.swift desktop/TestDesktopPowerLease.swift desktop/build-mac.sh
git commit -m "feat: manage desktop wake and sleep assertions"
```

### Task 3: CaptureHub wake, retry, and typed failures

**Files:**
- Modify: `desktop/Sessions.swift`
- Modify: `desktop/Screen.swift`
- Modify: `desktop/Menu.swift`
- Modify: `desktop/TestSessions.swift`
- Create: `desktop/TestCaptureStartup.swift`

**Interfaces:**
- Consumes: `DesktopPowerLease`, `DesktopEnvironmentReading`, and `DesktopFailure`.
- Produces `CaptureHub.attach(_ session: DesktopSession) async throws(CaptureStartError) -> Source` where `CaptureStartError.failure` is an allowlisted `DesktopFailure`.
- Produces `CaptureHub.reconfigureIfNeeded()` for display geometry changes.

- [ ] **Step 1: Write failing startup tests with fake environment, power, and capture factories**

Cover display available immediately, display appearing on the final allowed poll, timeout, locked session, compliant clamshell external display, critical battery, permission revoked, ScreenCaptureKit start error, cancellation, two consumers, and stream reconfiguration after geometry change.

While a session is active, use the existing bounded menu/session timer to re-read battery and thermal state; stop with the typed failure if either becomes critical, without polling or waking when no session exists.

- [ ] **Step 2: Run and verify failure**

Run: the dedicated Swift compile command listed in the new test header; expected FAIL for missing injected factories and typed errors.

- [ ] **Step 3: Refactor `CaptureHub.start` around the injected dependencies**

Poll at bounded intervals for no more than 8 seconds. Emit `POWER_WAKING` then `CAPTURE_STARTING`. Preserve one in-flight frame per viewer and single shared capture.

- [ ] **Step 4: Map every startup exit to `VG-ERROR 1 <CODE>` in `Menu.run`**

Do not collapse capture errors into `cancelled` or generic `capture`.

- [ ] **Step 5: Run all Swift desktop tests**

Run the focused tests plus `desktop/TestSessions.swift`, `desktop/TestPermissions.swift`, and `desktop/test_desktop.py` commands from `desktop/README.md`.

- [ ] **Step 6: Commit**

```bash
git add desktop/Sessions.swift desktop/Screen.swift desktop/Menu.swift desktop/TestSessions.swift desktop/TestCaptureStartup.swift
git commit -m "feat: wake displays before desktop capture"
```

### Task 4: Real-device power matrix spike

**Files:**
- Create: `docs/testing/2026-12-18-remote-desktop-power-matrix.md`
- Modify: `desktop/README.md`

**Interfaces:**
- Consumes the Task 1–3 diagnostic codes.
- Produces a recorded pass/fail matrix, not product code.

- [ ] **Step 1: Run Intel Mac mini tests**

Cover display on, display off/system awake, idle sleep with network wake, lock screen, login window, and FileVault-off restart recovery through VNC.

- [ ] **Step 2: Run Apple Silicon Mac mini tests**

Repeat the same matrix and record differing status/power behavior.

- [ ] **Step 3: Run Apple Silicon MacBook tests**

Cover open on battery, open on power, supported clamshell external desktop, unsupported closed lid, low battery, idle sleep, and user sleep.

- [ ] **Step 4: Record exact outcome and gate unsupported combinations**

Any combination that cannot meet the spec must produce a documented stable error, not be marked ready.

- [ ] **Step 5: Commit**

```bash
git add docs/testing/2026-12-18-remote-desktop-power-matrix.md desktop/README.md
git commit -m "test: document remote desktop power matrix"
```
