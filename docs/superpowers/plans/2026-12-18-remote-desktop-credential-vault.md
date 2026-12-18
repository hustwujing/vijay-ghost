# Remote Desktop Credential Vault Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Optionally save WebRTC and Mac/VNC credentials per machine, unlock high-sensitivity credentials safely, and update saved values only after explicit successful authentication.

**Architecture:** Store AES-GCM ciphertext in app-private preferences with separate Android Keystore aliases for WebRTC and Mac-login credentials. Keep credential state and replacement transactional; expose passwords only through short-lived `AutoCloseable` leases, with Mac credentials gated by biometric/device authentication once per remote-desktop session.

**Tech Stack:** Java, Android Keystore, platform BiometricPrompt/KeyguardManager, Robolectric/JUnit

**Spec:** `docs/superpowers/specs/2026-12-18-zero-touch-remote-desktop-design.md`

## Global Constraints

- `android:allowBackup="false"` remains mandatory.
- Passwords never enter logs, diagnostics, clipboard, saved instance state, autofill, Termux HOME, or project backup.
- WebRTC and Mac/VNC credentials use separate aliases, records, opt-ins, and lifecycle.
- Mac/VNC credential use requires secure lock screen and one device authentication per remote-desktop session.
- Only explicit protocol password rejection changes `VALID` to `NEEDS_UPDATE`; all transport/power/permission failures preserve state.
- New values replace old ciphertext only after real authentication succeeds.

## Review Focus

- Process death while verifying a replacement must leave the old `NEEDS_UPDATE` record intact; covered by Task 1 transaction test.
- A host change removes both credentials so an old password is never submitted to a new machine; username/auth-type change removes only the affected Mac credential; unrelated machines remain untouched; covered by Task 1 scope test.
- Authentication cancellation/timeout must wipe the decrypted Mac password and keep the record unchanged; covered by Task 2 lease test.
- Keystore invalidation/corrupt ciphertext must become recovery-required without logging or returning partial text; covered by Task 2 corruption test.
- Generic connection failures must never mark a password stale; covered by Task 3 failure-mapping test.

---

### Task 1: Credential records and update state machine

**Files:**
- Create: `app/src/main/java/com/termux/app/mobile/desktop/credential/DesktopCredentialType.java`
- Create: `app/src/main/java/com/termux/app/mobile/desktop/credential/DesktopCredentialStatus.java`
- Create: `app/src/main/java/com/termux/app/mobile/desktop/credential/DesktopCredentialScope.java`
- Create: `app/src/main/java/com/termux/app/mobile/desktop/credential/DesktopCredentialRepository.java`
- Create: `app/src/test/java/com/termux/app/mobile/desktop/credential/DesktopCredentialRepositoryTest.java`

**Interfaces:**
- Produces `DesktopCredentialType { WEBRTC, MAC_LOGIN }` and `DesktopCredentialStatus { MISSING, VALID, NEEDS_UPDATE }`.
- Produces immutable `DesktopCredentialScope(shortcutId, host, user, type)` with canonical scope ID.
- Produces repository methods `status(scope)`, `saveVerified(scope, char[])`, `markRejected(scope)`, `delete(scope)`, `onShortcutChanged(old, updated)`, and package-private `readCiphertext(scope)`.
- Produces injectable package-private `CredentialCipher` with `encrypt(scope, char[])` and `decrypt(scope, ciphertext)`; Task 1 tests use a fake and Task 2 supplies Android Keystore.
- Persistence writes ciphertext and status with one synchronous `SharedPreferences.Editor.commit()`.

- [ ] **Step 1: Write failing repository state tests**

Assert missing→verified→valid, explicit rejection→needs-update, failed replacement leaves old ciphertext/stale status, successful replacement atomically changes ciphertext/status, display-name edit preserves both values, host edit removes both, user/auth-type edit removes only Mac login, shortcut deletion removes both, and unrelated scopes survive.

- [ ] **Step 2: Run and verify failure**

Run: `./gradlew :app:testDebugUnitTest --tests '*DesktopCredentialRepositoryTest'`

- [ ] **Step 3: Implement the pure repository and scope validation**

Do not put plaintext into repository records or `toString()`.

- [ ] **Step 4: Run tests**

Expected: PASS, including simulated failed `commit()` and process-recreation cases.

- [ ] **Step 5: Commit**

```bash
git add app/src/main/java/com/termux/app/mobile/desktop/credential app/src/test/java/com/termux/app/mobile/desktop/credential
git commit -m "feat: model saved desktop credential state"
```

### Task 2: Keystore encryption and authenticated session leases

**Files:**
- Create: `app/src/main/java/com/termux/app/mobile/desktop/credential/DesktopCredentialCrypto.java`
- Create: `app/src/main/java/com/termux/app/mobile/desktop/credential/DesktopCredentialLease.java`
- Create: `app/src/main/java/com/termux/app/mobile/desktop/credential/DesktopCredentialUnlock.java`
- Create: `app/src/test/java/com/termux/app/mobile/desktop/credential/DesktopCredentialCryptoTest.java`
- Create: `app/src/test/java/com/termux/app/mobile/desktop/credential/DesktopCredentialLeaseTest.java`

**Interfaces:**
- Produces `encrypt(scope, char[]) -> String` and `decrypt(scope, String) -> char[]` with aliases `vghost_desktop_webrtc_v1` and `vghost_desktop_mac_login_v1`.
- Produces `DesktopCredentialLease implements AutoCloseable` with `char[] copy()`; `close()` zeros the owned array and copies are caller-owned.
- Produces `DesktopCredentialUnlock.begin(Activity, String sessionId, Callback)` and validates the 32-lowercase-hex ID through `DesktopLogPolicy.isSessionId`; the session token is valid only until the owning remote-desktop Activity ends.

- [ ] **Step 1: Write failing crypto/lease tests using injected fakes**

Assert AES-GCM IV uniqueness, scope-bound associated data, Unicode round trip, distinct aliases, corrupt/wrong-scope rejection, array zeroing on every close/cancel path, one unlock per session, and no reuse across Activity recreation without retained session ownership.

- [ ] **Step 2: Run and verify failure**

Run: `./gradlew :app:testDebugUnitTest --tests '*DesktopCredentialCryptoTest' --tests '*DesktopCredentialLeaseTest'`

- [ ] **Step 3: Implement Keystore backends**

WebRTC key has no user-auth requirement. Mac-login key uses a 60-second authentication validity window: API 30+ `AUTH_BIOMETRIC_STRONG | AUTH_DEVICE_CREDENTIAL`; API 24–29 secure device credential fallback. Refuse Mac saving when `KeyguardManager.isDeviceSecure()` is false.

- [ ] **Step 4: Implement the Activity unlock gate and lease ownership**

Never retain an Activity in static state. Cancel and zero leases on pause/finish unless a deliberate configuration-retained session owner remains active.

- [ ] **Step 5: Run tests and manifest assertion**

Run focused tests and `./gradlew :app:testDebugUnitTest --tests '*IndependentPackageTest'`; expected `allowBackup=false` remains asserted.

- [ ] **Step 6: Commit**

```bash
git add app/src/main/java/com/termux/app/mobile/desktop/credential app/src/test/java/com/termux/app/mobile/desktop/credential
git commit -m "feat: encrypt remote desktop credentials"
```

### Task 3: Verify-before-replace connection workflow

**Files:**
- Create: `app/src/main/java/com/termux/app/mobile/desktop/credential/DesktopCredentialController.java`
- Create: `app/src/test/java/com/termux/app/mobile/desktop/credential/DesktopCredentialControllerTest.java`
- Modify: `app/src/main/java/com/termux/app/mobile/runtime/DesktopActivity.java`
- Modify: `app/src/main/java/com/termux/app/mobile/runtime/VncActivity.java`
- Modify: `app/src/test/java/com/termux/app/mobile/runtime/DesktopActivityTest.java`
- Modify: `app/src/test/java/com/termux/app/mobile/runtime/VncActivityTest.java`

**Interfaces:**
- Produces `request(scope, SessionId, Prompt, Callback)` returning saved, update-required, or freshly entered lease.
- Produces `authenticationSucceeded(scope, lease, saveRequested)` and `authenticationRejected(scope, lease)`; only the former calls `saveVerified`.
- Consumes exact `PASSWORD_REJECTED`/VNC authentication failure, never generic transport errors.

- [ ] **Step 1: Write failing controller tests**

Cover valid auto-use, needs-update prompt, save checkbox default-on for stale records, explicit rejection marks stale, timeout/SSH/power/ICE errors leave valid, failed new password does not replace, successful new password replaces, cancel zeros temporary arrays, and automatic retry count remains zero.

- [ ] **Step 2: Run and verify failure**

Run: `./gradlew :app:testDebugUnitTest --tests '*DesktopCredentialControllerTest' --tests '*DesktopActivityTest' --tests '*VncActivityTest'`

- [ ] **Step 3: Implement controller and integrate WebRTC password flow**

Replace `pendingPassword` ownership with a lease. Preserve `FLAG_SECURE`, no autofill, no state saving, and explicit array clearing.

- [ ] **Step 4: Integrate VNC/ARD credential flow**

Pass credentials to the local noVNC page only for the active request and clear them after the authentication result; do not write them to WebView storage or JavaScript logs.

- [ ] **Step 5: Run focused and security tests**

Expected: all Task 3 tests PASS; existing VNC ARD/password protocol tests still prove no unauthenticated access.

- [ ] **Step 6: Commit**

```bash
git add app/src/main/java/com/termux/app/mobile/desktop/credential app/src/main/java/com/termux/app/mobile/runtime/DesktopActivity.java app/src/main/java/com/termux/app/mobile/runtime/VncActivity.java app/src/test/java/com/termux/app/mobile
git commit -m "feat: update saved desktop passwords after verification"
```

### Task 4: User credential controls

**Files:**
- Modify: `app/src/main/java/com/termux/app/mobile/MobileRelayActivity.java`
- Modify: `app/src/main/java/com/termux/app/mobile/ui/DesktopSheet.java`
- Create: `app/src/main/java/com/termux/app/mobile/desktop/credential/DesktopCredentialSettingsActivity.java`
- Create: `app/src/test/java/com/termux/app/mobile/desktop/credential/DesktopCredentialSettingsActivityTest.java`
- Modify: `app/src/main/AndroidManifest.xml`

**Interfaces:**
- Produces per-machine rows for WebRTC and Mac/VNC credentials showing `未保存`, `已保存`, or `需要更新` without revealing values.
- Produces explicit delete/update actions and separate save checkboxes on prompts.

- [ ] **Step 1: Write failing UI state tests**

Assert both credential types remain visually separate, stale copy is actionable, insecure devices disable Mac-password saving with explanation, deleting one leaves the other, and machine deletion invokes repository cleanup.

- [ ] **Step 2: Run and verify failure**

Run: `./gradlew :app:testDebugUnitTest --tests '*DesktopCredentialSettingsActivityTest' --tests '*MobileRelayActivityTest'`

- [ ] **Step 3: Implement settings and prompt copy**

Use “安全保存” wording and state that Mac login credentials require phone unlock before use.

- [ ] **Step 4: Run all mobile desktop/credential tests**

Run: `./gradlew :app:testDebugUnitTest --tests 'com.termux.app.mobile.desktop.credential.*' --tests 'com.termux.app.mobile.runtime.*Desktop*' --tests '*VncActivityTest'`.

- [ ] **Step 5: Commit**

```bash
git add app/src/main/java/com/termux/app/mobile app/src/test/java/com/termux/app/mobile app/src/main/AndroidManifest.xml
git commit -m "feat: manage saved remote desktop credentials"
```
