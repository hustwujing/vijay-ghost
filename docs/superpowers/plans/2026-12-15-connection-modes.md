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

- [x] Write failing store tests for encrypted round-trip, deletion, corrupt ciphertext and input-array isolation.
- [x] Run the store tests and verify RED.
- [x] Implement the credential store with AES-GCM and explicit byte/char buffer clearing.
- [x] Add failing enrollment tests for opt-in save, unchecked deletion during reconfiguration and no save after failed enrollment.
- [x] Implement the enrollment checkbox and persist/delete only after successful TOTP enrollment.
- [x] Run focused and full unit tests.
- [x] Commit with `feat: save relay credentials securely`.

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

- [x] Write failing authenticator tests for live-master bypass, stdin credential delivery, rejected credentials and process errors.
- [x] Run focused tests and verify RED.
- [x] Implement a background ProcessBuilder authenticator with Termux environment and bounded wait.
- [x] Cover missing/saved/rejected credentials and save-only-after-success through controller tests; cover dialog validation and Activity recreation with Robolectric.
- [x] Integrate authentication before terminal launch and add manual update/delete credential action.
- [x] Run focused and full unit tests.
- [x] Include in the integrated connection-modes implementation commit (Tasks 3–6 share routing and manifest changes).

### Task 4: One-Tap Bastion Connection

**Files:**
- Create: `app/src/main/assets/mobile-relay/bin/connect-bastion`
- Create: `scripts/test-relay-dialogue.py` (real Expect with a local SSH fixture)
- Modify: `app/src/main/assets/mobile-relay/runtime-manifest.json`
- Modify: `app/src/main/java/com/termux/app/mobile/runtime/RuntimeProvisioner.java`
- Modify: `app/src/test/java/com/termux/app/mobile/runtime/RuntimeProvisionerTest.java`
- Modify: `app/src/main/assets/mobile-relay/bin/connect-target`

**Interfaces:**
- Consumes: an already-live Relay control master and a validated bastion machine name.
- Produces: `connect-bastion <machine>` and type-aware `getConnectionCommand/Arguments`.

- [x] Test real Expect menu detection (including observed ANSI colors), exact jump, interactive handoff, returned menu, EOF/timeout and malicious names.
- [x] Write failing RuntimeProvisioner tests for bastion routing without target config.
- [x] Run focused shell/JVM tests and verify RED.
- [x] Implement `connect-bastion`, manifest checksum, type-aware provisioning and remove Relay authentication fallback from `connect-target`.
- [x] Run shell syntax, manifest checksum, focused and full suites.
- [x] Include in the integrated connection-modes implementation commit.

### Task 5: Ordinary macOS Key Enrollment

**Files:**
- Modify: `app/src/main/assets/mobile-relay/bin/target-key-enroll`
- Modify: `app/src/main/assets/mobile-relay/bin/target-key-authorize`
- Modify: `scripts/test-target-key-enroll.sh`
- Modify: `docs/superpowers/specs/2026-12-11-target-key-enrollment-design.md`

**Interfaces:**
- Extends automatic device-key installation from `Linux` to `Linux|Darwin` without changing authorization-file safety.

- [x] Add failing Darwin approval, idempotency, verification and rollback cases.
- [x] Run the target-key suite and verify RED.
- [x] Permit `Darwin` in enrollment and authorization scripts while preserving all existing safety checks.
- [x] Run target-key and all shell suites.
- [x] Include in the integrated connection-modes implementation commit.

### Task 6: Mobile Relay Terminal Keyboard

**Files:**
- Modify: `app/src/main/java/com/termux/app/TermuxActivity.java`
- Modify: `app/src/main/java/com/termux/app/mobile/MobileRelayActivity.java`
- Create or modify: focused Robolectric tests for Mobile Relay terminal launch behavior.

**Interfaces:**
- Produces: `EXTRA_MOBILE_RELAY_SHOW_KEYBOARD` and delayed keyboard display after the requested session becomes current.

- [x] Add a failing test that Mobile Relay terminal intents request the keyboard while Advanced Terminal intents do not.
- [x] Run the focused test and verify RED.
- [x] Implement terminal focus plus `KeyboardUtils.showSoftKeyboard()` after session selection and a persistent toggle button.
- [x] Run focused and full unit tests; verify auto-display and hide/show while a real tmux session is attached on API 34.
- [x] Include in the integrated connection-modes implementation commit.

### Task 7: Full Verification And Emulator Acceptance

**Files:**
- Modify: `README.md` with the two shortcut types and credential behavior.

**Interfaces:**
- Consumes all previous tasks; produces a verified arm64 debug APK.

- [x] Run `:app:testDebugUnitTest` (101 tests), `:app:lintDebug`, `:app:assembleDebug`, shell syntax checks, all 10 manifest checksums and all shell/Expect suites.
- [x] Install on the API 34 arm64 emulator with `adb install -r`, without clearing data.
- [x] Verify saved Relay credential automatically establishes the master on the API 34 emulator.
- [ ] Verify rejected credentials and replacement saving against real Relay (covered by local tests; no intentional invalid AD login attempted).
- [x] Verify a bastion shortcut reaches the Relay menu, sends `s <machine>`, opens the bastion and shows the keyboard without target password/key enrollment.
- [ ] Verify an ordinary Linux target retains password bootstrap and second-connect key login; verify a disposable macOS target if available.
- [x] Commit docs and final fixes with `docs: explain mobile relay connection modes`.

### Acceptance evidence and limits

- The shipped `bastion-session.exp` was run through the Mac's existing Relay master and automatically reached `ali-sh-updream-gpu-dev-01`, with no target password or key installation. Exiting the shell was detected as a return to Relay and closed only the test channel.
- API 34: tmux was attached; IME `mInputShown` changed true → false → true through the persistent bottom button. A temporary, isolated tmux test session was used and cleaned up.
- Review findings addressed: retained completion across screen rotation; explicit password rejection after OTP; returned-menu diagnostics. Live testing additionally covered ANSI-colored Relay prompts and corrected PTY resize handling. External HomeActivity alias command extras are rejected.
- The user completed enrollment; encrypted TOTP and Relay credential entries persisted and onboarding reached COMPLETE. Duplicate enrollment screens were fixed in `2c11326`; 102 unit tests, lint and assembly passed.
- API 34 live acceptance (2026-12-15 20:22): created and selected `Updream` as a company-bastion shortcut for `ali-sh-updream-gpu-dev-01`. One tap automatically authenticated Relay and entered the target shell without another password or OTP prompt. The expected remote shell prompt was visible, IME reported `mInputShown=true`, and the persistent keyboard button was present. The session was left open for the user. No password was requested in chat or taken from the desktop.
- Ordinary Linux/macOS bootstrap, fresh key verification and rollback passed local fixtures; no new key was installed on a real target for testing.

Implementation commit: `c16bae6`.
