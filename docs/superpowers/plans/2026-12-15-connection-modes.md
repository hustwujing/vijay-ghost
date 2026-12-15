# Mobile Relay Connection Modes Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Add saved Relay authentication, one-tap company bastion entry, ordinary Linux/macOS key enrollment, and automatic terminal keyboard display.

**Architecture:** Android owns encrypted Relay credentials and establishes the Relay control master before launching a terminal. Typed shortcuts route either to an interactive Relay-menu bastion script or the existing ordinary target-key flow. Termux receives only the final connection command and a keyboard-display flag.

**Tech Stack:** Java, Android Keystore, SharedPreferences, Bash/Expect/OpenSSH, JUnit 4, Robolectric, Gradle.

**Spec:** `docs/superpowers/specs/2026-12-15-connection-modes-design.md`

## Global Constraints

- Never persist plaintext AD or target passwords.
- Never put credentials, TOTP values, private keys or cookies in logs or Intent extras.
- Bastion machine names use `[A-Za-z0-9][A-Za-z0-9._-]{0,127}` and the jump command is fixed to `s`.
- Bastion mode never installs a device key or attempts target password authentication.
- Ordinary target passwords remain terminal-only and are never stored.
- Existing untyped shortcuts migrate to ordinary `SSH` behavior.

## Review Focus

- Saved Relay credential rejection must delete only the Relay password and prompt again without deleting TOTP or target keys.
- Existing Relay masters must bypass credential decryption and password prompts.
- Bastion names containing whitespace, shell metacharacters, leading dashes or path separators must be rejected in Java and shell.
- macOS key installation must retain the Linux symlink/file safety and rollback guarantees.
- Keyboard forcing must apply only to Mobile Relay sessions and must not alter Advanced Terminal startup.

---

### Task 1: Typed Connection Shortcuts

**Files:**
- Modify: `app/src/main/java/com/termux/app/mobile/shortcut/ConnectionShortcut.java`
- Modify: `app/src/main/java/com/termux/app/mobile/shortcut/ConnectionShortcutRepository.java`
- Modify: `app/src/test/java/com/termux/app/mobile/shortcut/ConnectionShortcutRepositoryTest.java`
- Modify: `app/src/main/java/com/termux/app/mobile/MobileRelayActivity.java`
- Modify: `app/src/main/res/values/strings.xml`

**Interfaces:**
- Produces: `ConnectionShortcut.Type { BASTION, SSH }`, `getType()`, conditional host/user validation, and JSON migration defaulting missing `type` to `SSH`.

- [x] Write failing model/repository tests for a bastion without user, an ordinary SSH shortcut with host/user, legacy JSON migration, and injection rejection.
- [x] Run the focused shortcut tests and verify RED.
- [x] Implement the typed model, persistence and type-aware add/edit dialog.
- [x] Run focused and full unit tests.
- [x] Commit with `feat: add typed mobile relay shortcuts`.

### Task 2: Encrypted Relay Credential Store

**Files:**
- Create: `app/src/main/java/com/termux/app/mobile/credential/RelayCredentialStore.java`
- Create: `app/src/main/java/com/termux/app/mobile/credential/AndroidKeystoreRelayCredentialStore.java`
- Create: `app/src/test/java/com/termux/app/mobile/credential/AndroidKeystoreRelayCredentialStoreTest.java`
- Modify: `app/src/main/java/com/termux/app/mobile/enrollment/TotpEnrollmentActivity.java`
- Modify: `app/src/main/res/layout/activity_totp_enrollment.xml`
- Modify: `app/src/test/java/com/termux/app/mobile/enrollment/TotpEnrollmentActivityTest.java`
- Modify: `app/src/main/res/values/strings.xml`

**Interfaces:**
- Produces: `put(String account, char[] password)`, `get(String account): char[]`, and `delete(String account)` backed by a dedicated Keystore alias.

- [ ] Write failing store tests for encrypted round-trip, deletion, corrupt ciphertext and input-array isolation.
- [ ] Run the store tests and verify RED.
- [ ] Implement the credential store with AES-GCM and explicit byte/char buffer clearing.
- [ ] Add failing enrollment tests for opt-in save, unchecked deletion during reconfiguration and no save after failed enrollment.
- [ ] Implement the enrollment checkbox and persist/delete only after successful TOTP enrollment.
- [ ] Run focused and full unit tests.
- [ ] Commit with `feat: save relay credentials securely`.

### Task 3: Relay Authentication Before Terminal Launch

**Files:**
- Create: `app/src/main/java/com/termux/app/mobile/runtime/RelayAuthenticator.java`
- Create: `app/src/test/java/com/termux/app/mobile/runtime/RelayAuthenticatorTest.java`
- Modify: `app/src/main/java/com/termux/app/mobile/MobileRelayActivity.java`
- Modify: `app/src/test/java/com/termux/app/mobile/MobileRelayActivityTest.java`
- Modify: `app/src/main/res/values/strings.xml`

**Interfaces:**
- Consumes: encrypted `RelayCredentialStore`, current TOTP configuration and installed `relay` script.
- Produces: `RelayAuthenticator.Result { CONNECTED, REJECTED, ERROR }` and main-activity retry dialog behavior.

- [ ] Write failing authenticator tests for live-master bypass, stdin credential delivery, rejected credentials and process errors.
- [ ] Run focused tests and verify RED.
- [ ] Implement a background ProcessBuilder authenticator with Termux environment and bounded wait.
- [ ] Write failing activity tests for missing credential prompt, saved credential success, rejection deletion/prompt and save-only-after-success.
- [ ] Integrate authentication before terminal launch and add manual update/delete credential action.
- [ ] Run focused and full unit tests.
- [ ] Commit with `feat: authenticate relay before opening terminal`.

### Task 4: One-Tap Bastion Connection

**Files:**
- Create: `app/src/main/assets/mobile-relay/bin/connect-bastion`
- Create: `scripts/test-connect-bastion.sh`
- Modify: `app/src/main/assets/mobile-relay/runtime-manifest.json`
- Modify: `app/src/main/java/com/termux/app/mobile/runtime/RuntimeProvisioner.java`
- Modify: `app/src/test/java/com/termux/app/mobile/runtime/RuntimeProvisionerTest.java`
- Modify: `app/src/main/assets/mobile-relay/bin/connect-target`

**Interfaces:**
- Consumes: an already-live Relay control master and a validated bastion machine name.
- Produces: `connect-bastion <machine>` and type-aware `getConnectionCommand/Arguments`.

- [ ] Write failing shell tests for menu detection, exact `s <machine>` send, interactive handoff, missing Relay master, EOF/timeout and malicious names.
- [ ] Write failing RuntimeProvisioner tests for bastion routing without target config or device-key staging.
- [ ] Run focused shell/JVM tests and verify RED.
- [ ] Implement `connect-bastion`, manifest checksum, type-aware provisioning and remove Relay authentication fallback from `connect-target`.
- [ ] Run shell syntax, manifest checksum, focused and full suites.
- [ ] Commit with `feat: enter company bastions through relay menu`.

### Task 5: Ordinary macOS Key Enrollment

**Files:**
- Modify: `app/src/main/assets/mobile-relay/bin/target-key-enroll`
- Modify: `app/src/main/assets/mobile-relay/bin/target-key-authorize`
- Modify: `scripts/test-target-key-enroll.sh`
- Modify: `docs/superpowers/specs/2026-12-11-target-key-enrollment-design.md`

**Interfaces:**
- Extends automatic device-key installation from `Linux` to `Linux|Darwin` without changing authorization-file safety.

- [ ] Add failing Darwin approval, idempotency, verification and rollback cases.
- [ ] Run the target-key suite and verify RED.
- [ ] Permit `Darwin` in enrollment and authorization scripts while preserving all existing safety checks.
- [ ] Run target-key and all shell suites.
- [ ] Commit with `feat: support mac target key enrollment`.

### Task 6: Mobile Relay Terminal Keyboard

**Files:**
- Modify: `app/src/main/java/com/termux/app/TermuxActivity.java`
- Modify: `app/src/main/java/com/termux/app/mobile/MobileRelayActivity.java`
- Create or modify: focused Robolectric tests for Mobile Relay terminal launch behavior.

**Interfaces:**
- Produces: `EXTRA_MOBILE_RELAY_SHOW_KEYBOARD` and delayed keyboard display after the requested session becomes current.

- [ ] Add a failing test that Mobile Relay terminal intents request the keyboard while Advanced Terminal intents do not.
- [ ] Run the focused test and verify RED.
- [ ] Implement terminal focus plus `KeyboardUtils.showSoftKeyboard()` after session selection.
- [ ] Run focused and full unit tests.
- [ ] Commit with `fix: show keyboard for mobile relay terminals`.

### Task 7: Full Verification And Emulator Acceptance

**Files:**
- Modify: `README.md` with the two shortcut types and credential behavior.

**Interfaces:**
- Consumes all previous tasks; produces a verified arm64 debug APK.

- [ ] Run `:app:testDebugUnitTest`, `:app:lintDebug`, `:app:assembleDebug`, shell syntax checks, runtime manifest verification and all shell suites.
- [ ] Install on the API 34 arm64 emulator without clearing data.
- [ ] Verify saved Relay credential automatically establishes the master; rejected credential prompts and can be saved again.
- [ ] Verify a bastion shortcut reaches the Relay menu, sends `s <machine>`, opens the bastion and shows the keyboard without target password/key enrollment.
- [ ] Verify an ordinary Linux target retains password bootstrap and second-connect key login; verify a disposable macOS target if available.
- [ ] Commit docs and final fixes with `docs: explain mobile relay connection modes`.
