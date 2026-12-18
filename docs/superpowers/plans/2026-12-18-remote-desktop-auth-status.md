# Remote Desktop Authentication and Status Protocol Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Remove Mac-side first-connection confirmation, automatically enroll fully verified phones, and give Android exact versioned connection states and failures.

**Architecture:** Keep SSH stdio as the control channel. Add a small versioned line protocol around the existing challenge, verification, and offer messages; centralize enrollment policy in Swift and map Mac codes directly to Android progress and recovery copy.

**Tech Stack:** Swift/AppKit/CryptoKit/Security, Java/Android/Robolectric, SSH stdio

**Spec:** `docs/superpowers/specs/2026-12-18-zero-touch-remote-desktop-design.md`

## Global Constraints

- macOS 13+, Intel and Apple Silicon are release-blocking targets.
- Never log passwords, public keys, hostnames, IP addresses, SDP, or raw system errors.
- Automatic enrollment requires successful SSH access, password HMAC, P-256 device proof, unexpired challenge, allowed scope, and no rate limit.
- Do not modify `sshd` or claim binding to the exact key accepted for the current SSH session.
- View trust must not authorize control; scope upgrades require a fresh complete proof.

## Review Focus

- A fragmented or oversized proof must fail closed without blocking the worker; covered by Task 2 authentication tests.
- A replayed/expired challenge must never enroll; covered by Task 2 policy tests.
- View-to-control upgrade must require a fresh proof and current Mac control permission; covered by Task 2 scope tests.
- Unknown protocol versions/codes must become a stable update-required error, not fall through; covered by Task 3 parser tests.
- A disconnected phone between verification and enrollment must not be saved; covered by Task 2 socket-liveness test.

---

### Task 1: Versioned Mac/Android status protocol

**Files:**
- Create: `desktop/DesktopStatusProtocol.swift`
- Create: `desktop/TestDesktopStatusProtocol.swift`
- Create: `app/src/main/java/com/termux/app/mobile/runtime/DesktopStatusProtocol.java`
- Create: `app/src/test/java/com/termux/app/mobile/runtime/DesktopStatusProtocolTest.java`
- Modify: `desktop/build-mac.sh`

**Interfaces:**
- Produces Swift `enum DesktopStage: String` and `enum DesktopFailure: String` plus `DesktopStatusProtocol.encode(stage:)`, `encode(failure:)`, and `parse(_:)`.
- Produces Java `DesktopStatusProtocol.Event parse(String line)` with `Kind.STAGE`, `FAILURE`, `OFFER`, `IGNORE`, `UNSUPPORTED`.
- Wire format: `VG-STATUS 1 <CODE>`, `VG-ERROR 1 <CODE>`, while existing `VG1 <offer>` remains the media offer during migration.

- [ ] **Step 1: Write failing Swift and Java protocol tests**

Assert round trips for `AUTHENTICATED`, `DEVICE_ENROLLED`, `POWER_WAKING`, `CAPTURE_STARTING`, `MEDIA_CONNECTING`, and every failure in the spec; assert malformed, extra-field, over-256-byte, and version `2` lines are rejected as unsupported/ignored without exposing payload text.

- [ ] **Step 2: Run tests and verify failure**

Run: `swiftc -parse-as-library desktop/DesktopStatusProtocol.swift desktop/TestDesktopStatusProtocol.swift -o desktop/.build/test-status && desktop/.build/test-status` and `./gradlew :app:testDebugUnitTest --tests '*DesktopStatusProtocolTest'`

Expected: FAIL because protocol types do not exist.

- [ ] **Step 3: Implement both protocol codecs and add the Swift file to `build-mac.sh`**

Use an explicit allowlist; never forward unknown text as user-visible diagnostics.

- [ ] **Step 4: Run focused tests**

Expected: both commands PASS.

- [ ] **Step 5: Commit**

```bash
git add desktop/DesktopStatusProtocol.swift desktop/TestDesktopStatusProtocol.swift desktop/build-mac.sh app/src/main/java/com/termux/app/mobile/runtime/DesktopStatusProtocol.java app/src/test/java/com/termux/app/mobile/runtime/DesktopStatusProtocolTest.java
git commit -m "feat: add remote desktop status protocol"
```

### Task 2: Verified automatic phone enrollment

**Files:**
- Modify: `desktop/TrustedPhone.swift`
- Modify: `desktop/Menu.swift`
- Modify: `desktop/TestTrustedPhone.swift`
- Modify: `desktop/TestSessions.swift`

**Interfaces:**
- Produces `struct TrustedPhoneRecord: Codable, Equatable` with `phone`, `firstSeen`, `lastSeen` and backward decoding from existing `[TrustedPhone]` data.
- Produces `enum EnrollmentDecision { case permitted(existingIndex: Int), enroll(TrustedPhoneRecord), upgrade(TrustedPhoneRecord), reject(DesktopFailure) }`.
- Produces `TrustedPhoneStore.authorize(phone:now:allowControl:streamAlive:) -> EnrollmentDecision` and atomic `commit(_:) -> Bool`.

- [ ] **Step 1: Extend `TestTrustedPhone.swift` with failing enrollment and migration cases**

Cover first view enrollment, first control enrollment, existing view reuse, denied control upgrade when Mac control is off, successful fresh control upgrade, replay/expired proof rejection, disconnected stream rejection, and legacy record migration preserving fingerprints.

- [ ] **Step 2: Run the Swift test and verify failure**

Run: `swiftc -parse-as-library desktop/ConnectionPassword.swift desktop/TrustedPhone.swift desktop/DesktopStatusProtocol.swift desktop/TestTrustedPhone.swift -o desktop/.build/test-phone && desktop/.build/test-phone`

Expected: FAIL for missing enrollment/store APIs.

- [ ] **Step 3: Implement records, decisions, migration, and atomic keychain update**

Keep failed writes fail-closed. Update `lastSeen` only after successful proof. Do not delete valid records when the keychain is temporarily unavailable.

- [ ] **Step 4: Replace `Menu.approve` with automatic authorization**

After `VG-VERIFIED`, call the store, emit `DEVICE_ENROLLED` for new/upgrade cases, send a local notification containing only pairing code and scope, and continue without `NSAlert`. Preserve revocation and single-controller rules.

- [ ] **Step 5: Run phone/session tests**

Run the Task 2 Swift command and the existing `TestSessions.swift` build command from `desktop/README.md`.

Expected: PASS, including the review-focus replay, fragmentation, liveness, and scope cases.

- [ ] **Step 6: Commit**

```bash
git add desktop/TrustedPhone.swift desktop/Menu.swift desktop/TestTrustedPhone.swift desktop/TestSessions.swift
git commit -m "feat: enroll verified desktop phones automatically"
```

### Task 3: Exact Android progress and recovery actions

**Files:**
- Modify: `app/src/main/java/com/termux/app/mobile/runtime/DesktopActivity.java`
- Modify: `app/src/main/java/com/termux/app/mobile/runtime/DesktopProgress.java`
- Modify: `app/src/test/java/com/termux/app/mobile/runtime/DesktopActivityTest.java`
- Create: `app/src/test/java/com/termux/app/mobile/runtime/DesktopProgressTest.java`

**Interfaces:**
- Consumes: `DesktopStatusProtocol.Event` from Task 1.
- Produces: `DesktopProgress.showStage(DesktopStage)` and `failure(Activity, DesktopFailure)` with one allowlisted action per recoverable failure.

- [ ] **Step 1: Write failing parser-to-UI tests**

Assert each Mac stage advances the matching six-stage UI; `USER_SESSION_LOCKED` offers VNC, `ICE_DIRECT_FAILED` offers compatible connection, keychain/password errors request only their own remediation, and unknown version shows “请更新手机和 Mac 客户端”.

- [ ] **Step 2: Run focused Robolectric tests and verify failure**

Run: `./gradlew :app:testDebugUnitTest --tests '*DesktopActivityTest' --tests '*DesktopProgressTest'`

- [ ] **Step 3: Replace ad-hoc line matching with the protocol parser**

Keep legacy `VG-WAIT`, `VG-VERIFIED`, `ERROR`, and `VG1` parsing only for an explicit one-release compatibility branch.

- [ ] **Step 4: Run focused and full desktop tests**

Run the Step 2 command, then `./gradlew :app:testDebugUnitTest --tests 'com.termux.app.mobile.runtime.*Desktop*'`.

- [ ] **Step 5: Commit**

```bash
git add app/src/main/java/com/termux/app/mobile/runtime/DesktopActivity.java app/src/main/java/com/termux/app/mobile/runtime/DesktopProgress.java app/src/test/java/com/termux/app/mobile/runtime/DesktopActivityTest.java app/src/test/java/com/termux/app/mobile/runtime/DesktopProgressTest.java
git commit -m "feat: report exact remote desktop stages"
```
