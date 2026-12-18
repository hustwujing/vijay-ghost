# Remote collaboration Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Retrieve an APK from a trusted Mac, recover from network changes, and synchronize text within active control sessions.

**Architecture:** Files use a separate SFTP channel over the existing strict SSH route. Desktop recovery and clipboard ownership follow the unified Activity generation and current input owner.

**Tech Stack:** Android Java 24+, bundled OpenSSH, Swift/AppKit, Python aiortc, WebView.

**Spec:** docs/superpowers/specs/2026-12-18-remote-collaboration-design.md

## Global Constraints

- Implement all relevant spec rules per module. No live installs or system configuration changes.
- No secrets, paths, addresses, file names, hashes or clipboard payloads in diagnostics. No shell interpolation of target data.
- Preserve strict host verification, read-only mode, cancellation, single input owner and existing authentication gates.

## Review Focus

- Changed source or alias cannot resume an unrelated file.
- A failed publication cannot overwrite existing data.
- Lifecycle cancellation must prevent late reconnect and stale input.
- Echo, simultaneous edits or locks must not silently overwrite newer text.
- Malformed or oversized remote content cannot reach the clipboard.

---

### Task 1: Files over SFTP
**Files:** app/src/main/java/com/termux/app/mobile/MobileRelayActivity.java, new files/RemoteFilesActivity.java, files/SftpClient.java, files/TransferQueue.java in the same mobile package, app/src/main/AndroidManifest.xml and corresponding app/src/test/java/com/termux/app/mobile/files tests.
**Interfaces:** SftpClient over ssh -s target sftp with strict host and existing device key. list(path), read/write by offset, exclusive create, private temporary upload and non-overwriting rename. TransferQueue owns encrypted checkpoints and cancellation.
- [ ] Test against isolated SFTP including Unicode, traversal, symlinks, partial transfers, changed source and collisions. Assert no publication on failure and no plaintext checkpoints.
- [ ] Run ./gradlew :app:testDebugUnitTest --tests '*files.*' before implementation and observe failure.
- [ ] Implement independent SSH-only card entry, browse folders, multi-file Android picker, queue, 24h verified resume across process death, SHA-256 and user-confirmed APK opening via read-only URI as specified.
- [ ] Run focused tests and isolated real SFTP roundtrip. Verify APK prompt never installs silently.
- [ ] Commit files and tests.

### Task 2: Network recovery
**Files:** app/src/main/java/com/termux/app/mobile/desktop/{RemoteDesktopActivity,DesktopReconnect,WebRtcTransport,VncTransport}.java, app/src/main/assets/desktop/index.html, desktop/share.py and corresponding tests.
**Interfaces:** DesktopReconnect tracks monotonic deadline, generation and retry index. Only confirmed network loss after LIVE may recover.
- [ ] Test fake time, assert waits [1,2,4,8,16] seconds, 3s disconnected grace, cancel and 20 minute cap, no retry on unknown, user stop or security failure.
- [ ] Run ./gradlew :app:testDebugUnitTest --tests '*Reconnect*' for RED.
- [ ] Integrate lifecycle-safe retries with frozen cover, fresh authorization, old-input disposal, geometry restoration, unchanged fallback budget and 30s stable reset.
- [ ] Run desktop tests, Chrome regression and inspect timeout/late callback results.
- [ ] Commit recovery code and tests.

### Task 3: Automatic clipboard
**Files:** app/src/main/java/com/termux/app/mobile/desktop/{DesktopClipboard,RemoteDesktopActivity,VncTransport,WebRtcTransport}.java, app/src/main/assets/{desktop/index.html,vnc/controls.js,vnc/viewer.js}, desktop/{Menu.swift,share.py,DesktopClipboard.swift} and build/test counterparts.
**Interfaces:** DesktopClipboard owns controller-only focused session, baseline, revisions, conflict decisions, per-machine opt-out. Native Swift pasteboard handling and typed data channel messages, scoped VNC clipboard events.
- [ ] Test 65536 bytes accepted, 65537 rejected, Unicode, sensitive flags, simultaneous changes, focus, lock, handoff, stale sequence, no echo and no remote input.
- [ ] Run ./gradlew :app:testDebugUnitTest --tests '*Clipboard*' and corresponding Swift/browser cases for RED.
- [ ] Implement bounded transfer with change-only foreground sync per spec. Never sync pre-existing content, lock periods, untrusted state or disabled sessions. Never simulate paste. If VNC cannot provide a safe baseline or Unicode refuse with visible guidance.
- [ ] Run all desktop suites and inspect exported log fixtures for sensitive markers.
- [ ] Commit implementation and tests.
