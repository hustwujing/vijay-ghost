# Target SSH Key Enrollment Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Let a new phone bootstrap passwordless SSH to non-Relay Linux targets by generating a device key, using one successful password login to install its public key with consent, and verifying fresh key authentication.

**Architecture:** Android owns a Keystore-encrypted device identity and stages its private key only for an SSH session. Per-shortcut SSH configs route through the existing Relay master. A shell enrollment state machine establishes a password-authenticated target control connection, asks for consent, installs the public key idempotently, verifies with multiplexing disabled, and rolls back safely on failure.

**Tech Stack:** Android Java, Android Keystore AES-GCM, Termux/OpenSSH, Bash/Expect, JUnit 4, Gradle/AGP.

**Spec:** `docs/superpowers/specs/2026-12-11-target-key-enrollment-design.md`

## Global Constraints

- Never install the device key on `relay.bilibili.co` or an alias resolving to the same Relay address.
- Never persist or capture a target password; it remains inside the interactive OpenSSH terminal.
- Store the device private key only as Android-Keystore ciphertext except for an owner-only ephemeral SSH staging file.
- Use one ED25519 identity per APK installation; never silently replace corrupt or undecryptable key material.
- First release supports Linux targets only; unsupported targets retain password login without remote modification.
- Preserve all unrelated `authorized_keys` lines and make repeated enrollment idempotent.
- A fresh verification connection must set `ControlMaster=no` and `ControlPath=none`.
- Android backup stays disabled and Relay/TOTP behavior stays unchanged.

## Review Focus

- Process death after private-key staging must not make stale plaintext the long-term source of truth; the next launch/connect removes it before restaging.
- A target hostname that is a Relay alias or current Relay address must skip enrollment while password login remains usable.
- A healthy password control master must not make key verification pass through multiplexing.
- Existing matching keys and unrelated `authorized_keys` content must survive both successful enrollment and failed-verification rollback.
- Concurrent enrollment of the same shortcut must fail clearly, while different shortcut configs cannot overwrite each other.

---

### Task 0: Seal the Dynamic-Port Baseline

**Files:**
- Modify: `.superpowers/sdd/2026-12-09-dynamic-relay-port/progress.md`
- Modify: `.superpowers/sdd/2026-12-09-mobile-relay-mvp/progress.md`
- Existing uncommitted files listed by `git status --short`

**Interfaces:**
- Consumes: the already emulator-verified lifecycle, status-environment, active-port gating, and stale Relay-socket fixes.
- Produces: a clean baseline commit on `codex/mobile-relay-mvp` before target-key work starts.

- [ ] **Step 1: Run the existing baseline verification in one command**

Run: shell syntax checks, `scripts/test-relay.sh`, `scripts/test-phone-tunnel.sh`, runtime manifest SHA-256 verification, `:app:testDebugUnitTest`, `:app:lintDebug`, and `:app:assembleDebug` with JDK 17.

Expected: both shell suites print `passed`, asset verification passes, and Gradle prints `BUILD SUCCESSFUL`.

- [ ] **Step 2: Review the complete baseline diff**

Run: `git diff --check && git diff --stat && git status --short`

Expected: only the verified dynamic-port/lifecycle files and ledgers are present; no credentials, generated build artifacts, or temporary debug receivers.

- [ ] **Step 3: Commit the baseline**

```bash
git add app/src/main/assets/mobile-relay app/src/main/java/com/termux/app/TermuxActivity.java \
  app/src/main/java/com/termux/app/mobile app/src/test/java/com/termux/app/mobile \
  scripts/test-relay.sh .superpowers/sdd
git commit -m "fix: complete dynamic relay connection flow"
```

### Task 1: Keystore-Encrypted Device Identity

**Files:**
- Create: `app/src/main/java/com/termux/app/mobile/sshkey/DeviceSshKeyMaterial.java`
- Create: `app/src/main/java/com/termux/app/mobile/sshkey/DeviceSshKeyStore.java`
- Create: `app/src/main/java/com/termux/app/mobile/sshkey/AndroidKeystoreDeviceSshKeyStore.java`
- Create: `app/src/main/java/com/termux/app/mobile/sshkey/DeviceKeyRecoveryRequiredException.java`
- Test: `app/src/test/java/com/termux/app/mobile/sshkey/AndroidKeystoreDeviceSshKeyStoreTest.java`

**Interfaces:**
- Consumes: Android `SharedPreferences` and a dedicated Android Keystore AES-GCM alias `mobile_relay_device_ssh_v1`.
- Produces: `DeviceSshKeyStore.get(): DeviceSshKeyMaterial`, `put(DeviceSshKeyMaterial): void`, `delete(): void`; immutable `DeviceSshKeyMaterial.getPrivateKey(): byte[]` and `getPublicKey(): String`.

- [ ] **Step 1: Write failing store tests**

Add tests named `roundTripsEncryptedIdentity`, `missingIdentityReturnsNull`, `corruptCiphertextRequiresExplicitRecovery`, and `invalidPublicKeyIsRejected`. Assert ciphertext contains neither the OpenSSH private-key header nor public key, missing returns `null`, corruption throws `DeviceKeyRecoveryRequiredException`, and only normalized ED25519 public keys are accepted.

- [ ] **Step 2: Run the focused test and verify failure**

Run: `./gradlew :app:testDebugUnitTest --tests 'com.termux.app.mobile.sshkey.AndroidKeystoreDeviceSshKeyStoreTest'`

Expected: FAIL because the device-key types do not exist.

- [ ] **Step 3: Implement the store interfaces and Android adapter**

Use versioned binary serialization, AES/GCM/NoPadding, a unique IV per write, app-private preferences `mobile_relay_secure_device_ssh`, and dependency-injected `Persistence`/`Crypto` test seams matching the existing TOTP store pattern. Clone private-key byte arrays at API boundaries.

- [ ] **Step 4: Run focused tests and verify pass**

Expected: all four device-key store tests pass.

- [ ] **Step 5: Commit**

```bash
git add app/src/main/java/com/termux/app/mobile/sshkey app/src/test/java/com/termux/app/mobile/sshkey
git commit -m "feat: store device ssh identity in Android Keystore"
```

### Task 2: Device-Key Generation, Staging, and Recovery

**Files:**
- Create: `app/src/main/java/com/termux/app/mobile/sshkey/DeviceSshKeyManager.java`
- Create: `app/src/main/java/com/termux/app/mobile/sshkey/SshKeygenDeviceKeyGenerator.java`
- Modify: `app/src/main/java/com/termux/app/mobile/MobileRelayActivity.java`
- Modify: `app/src/main/res/values/strings.xml`
- Test: `app/src/test/java/com/termux/app/mobile/sshkey/DeviceSshKeyManagerTest.java`

**Interfaces:**
- Consumes: `DeviceSshKeyStore` from Task 1 and bundled `$PREFIX/bin/ssh-keygen`.
- Produces: `DeviceSshKeyManager.prepareForConnection(): String` returning the normalized public key, `clearStagedPrivateKey(): void`, and `resetAfterConfirmation(): void`; staged private key at `~/.local/state/mobile-relay/device-id_ed25519` mode `0600` and public key at the adjacent `.pub` path.

- [ ] **Step 1: Write failing manager tests**

Cover `firstUseGeneratesEd25519AndStoresCiphertext`, `existingIdentityDoesNotRegenerate`, `prepareDeletesStalePlaintextBeforeStaging`, `stagedPrivateKeyIsOwnerOnly`, `generationFailureLeavesNoPartialIdentity`, and `recoveryRequiresExplicitReset` with fake generator/store/files.

- [ ] **Step 2: Run the focused test and verify failure**

Expected: FAIL because `DeviceSshKeyManager` and generator do not exist.

- [ ] **Step 3: Implement generation and staging**

`SshKeygenDeviceKeyGenerator.generate(): DeviceSshKeyMaterial` must run `ssh-keygen -q -t ed25519 -N ''` in an owner-only temporary app directory with the Termux `HOME/PREFIX/PATH/TMPDIR` environment, read both files, validate them, then delete temporary plaintext in `finally`.

- [ ] **Step 4: Integrate connection preparation and explicit recovery UI**

In `MobileRelayActivity.launchConnection()`, call `prepareForConnection()` before launching `TermuxActivity`. Catch `DeviceKeyRecoveryRequiredException` and show a confirmation dialog that explains old target authorizations will remain; only its positive action calls `resetAfterConfirmation()`. Do not reset automatically.

- [ ] **Step 5: Run focused tests and existing TOTP tests**

Run the new manager/store tests plus `com.termux.app.mobile.totp.*`.

Expected: PASS and TOTP behavior unchanged.

- [ ] **Step 6: Commit**

```bash
git add app/src/main/java/com/termux/app/mobile/sshkey \
  app/src/main/java/com/termux/app/mobile/MobileRelayActivity.java \
  app/src/main/res/values/strings.xml app/src/test/java/com/termux/app/mobile/sshkey
git commit -m "feat: generate and stage per-device ssh keys"
```

### Task 3: Per-Shortcut SSH Configuration

**Files:**
- Modify: `app/src/main/java/com/termux/app/mobile/runtime/RuntimeProvisioner.java`
- Modify: `app/src/main/java/com/termux/app/mobile/MobileRelayActivity.java`
- Modify: `app/src/test/java/com/termux/app/mobile/runtime/RuntimeProvisionerTest.java`
- Modify: `app/src/main/assets/mobile-relay/bin/connect-target`
- Test: `scripts/test-connect-target.sh`

**Interfaces:**
- Consumes: validated `ConnectionShortcut.getId()/getHost()/getUser()` and Task 2 staged-key path.
- Produces: base Relay config `config/mobile-relay/ssh_config`; per-shortcut config `config/mobile-relay/targets/<id>.conf`; `RuntimeProvisioner.getConnectionCommand(ConnectionShortcut): String`; `connect-target <shortcut-id>`.

- [ ] **Step 1: Write failing Java configuration tests**

Assert two shortcuts produce two distinct files, each includes the base Relay config, target host/user, staged `IdentityFile`, and target control path derived only from its validated ID. Assert generated command contains the exact ID and rejects unknown/unsafe IDs.

- [ ] **Step 2: Write a failing shell routing test**

In `scripts/test-connect-target.sh`, fake `relay`, `phone-tunnel`, and target enrollment. Assert `connect-target gpu-1` selects only `targets/gpu-1.conf`, rejects `../escape`, and removes the staged private key on success, failure, and signal-driven exit.

- [ ] **Step 3: Run both focused suites and verify failure**

Expected: current global target config and argument-free script fail the new assertions.

- [ ] **Step 4: Implement per-shortcut config and command generation**

Keep Relay/phone-tunnel on the stable base config. Write target files atomically, pass the validated shortcut ID as the terminal command argument, and trap staged-key cleanup in `connect-target`.

- [ ] **Step 5: Run focused Java and shell suites**

Expected: both pass, including the Review Focus concurrency/config-isolation cases.

- [ ] **Step 6: Commit**

```bash
git add app/src/main/java/com/termux/app/mobile app/src/test/java/com/termux/app/mobile/runtime \
  app/src/main/assets/mobile-relay/bin/connect-target scripts/test-connect-target.sh
git commit -m "feat: isolate target ssh configurations"
```

### Task 4: Linux Password-to-Key Enrollment State Machine

**Files:**
- Create: `app/src/main/assets/mobile-relay/bin/target-key-enroll`
- Modify: `app/src/main/assets/mobile-relay/bin/connect-target`
- Modify: `app/src/main/assets/mobile-relay/runtime-manifest.json`
- Create: `scripts/test-target-key-enroll.sh`

**Interfaces:**
- Consumes: `target-key-enroll <shortcut-id> <ssh-config> <public-key-file>` after Relay authentication, plus the staged key from Task 2.
- Produces: exit `0` after an interactive target shell; explicit nonzero errors for authentication, unsupported OS, unsafe authorization file, lock contention, verification failure, or Relay exclusion.

- [ ] **Step 1: Write the failing fake-SSH state-machine tests**

Cover: existing key skips password enrollment; first password master succeeds; decline changes no remote state; Linux approval appends once; repeat approval is idempotent; unsupported OS falls back to password; exact Relay name skips; Relay alias/address match skips; unresolved safety check skips; unsafe symlink/non-regular `authorized_keys` refuses modification; verification uses `ControlMaster=no`/`ControlPath=none`; failed verification removes only a line added by this run; healthy and stale target sockets; same-shortcut lock contention.

- [ ] **Step 2: Run the shell suite and verify failure**

Run: `bash scripts/test-target-key-enroll.sh`

Expected: FAIL because the enrollment script does not exist.

- [ ] **Step 3: Implement target authentication and consent flow**

Use a per-shortcut `flock`, key-only batch probe, interactive `ssh -MNf` password bootstrap, local `[Y/n]` consent, and the existing authenticated target control socket for installation/fallback. Never read the target password in shell code.

- [ ] **Step 4: Implement safe Linux installation and Relay exclusion**

Resolve target and Relay addresses through the authenticated Relay connection; fail closed for enrollment if comparison is unavailable. On target, require Linux, resolve `$HOME`, reject an existing non-regular/symlink authorization file, create with `umask 077`, preserve unrelated lines, and return whether this run added the key.

- [ ] **Step 5: Implement independent verification, rollback, and early plaintext cleanup**

Verify with `ssh -F <config> -S none -o ControlMaster=no -o ControlPath=none -o BatchMode=yes target true`. On success, replace the password master with a key-authenticated master and delete the staged private key before opening the shell through that master. On decline, unsupported OS, or failure, delete the staged private key before using the still-live password master; remove the exact key only when this run added it.

- [ ] **Step 6: Update the runtime manifest and run all shell checks**

Run: new enrollment suite, connect-target suite, Relay stale-socket suite, phone-tunnel suite, `bash -n` for every runtime script, and manifest SHA-256 verification.

Expected: all pass.

- [ ] **Step 7: Commit**

```bash
git add app/src/main/assets/mobile-relay scripts/test-target-key-enroll.sh scripts/test-connect-target.sh
git commit -m "feat: enroll phone keys on Linux targets"
```

### Task 5: Full Verification and Emulator Acceptance

**Files:**
- Modify: `.superpowers/sdd/2026-12-11-target-key-enrollment/progress.md`
- Modify: user-facing strings or tests only if acceptance exposes a defect

**Interfaces:**
- Consumes: Tasks 1–4 and a disposable Linux SSH account reachable through Relay.
- Produces: verified APK and recorded evidence for first-login enrollment, second-login passwordless behavior, and unchanged phone reverse tunnel.

- [ ] **Step 1: Run clean automated verification**

Run all shell suites, runtime checksum verification, focused SSH-key/TOTP/runtime tests, `:app:testDebugUnitTest`, `:app:lintDebug`, and `:app:assembleDebug` with JDK 17.

Expected: `BUILD SUCCESSFUL`; no lint errors; every shell suite passes.

- [ ] **Step 2: Install the APK on `emulator-5554` without clearing app data**

Expected: existing TOTP remains valid; no manual Relay-port setup returns; app starts normally.

- [ ] **Step 3: Verify first target enrollment**

Use a disposable Linux account without the phone key. Confirm one target-password prompt, consent prompt, one new `authorized_keys` line with correct permissions, fresh key-only verification, and an opened shell.

- [ ] **Step 4: Verify repeat connection and negative paths**

Confirm the second connection asks for neither target password nor consent; declining on another clean account modifies nothing; Relay alias and unsupported OS simulations never install a key.

- [ ] **Step 5: Verify existing phone ingress remains live**

Confirm the dynamically allocated port is `1–65535`, the copied phone-login command uses it, and `ssh huawei`/equivalent ingress is unaffected.

- [ ] **Step 6: Record evidence and review the branch**

Update the SDD ledger without credentials or key contents. Run `git diff --check`, inspect `git status --short`, and review changes against the approved spec.

- [ ] **Step 7: Commit acceptance notes**

```bash
git add .superpowers/sdd/2026-12-11-target-key-enrollment
git commit -m "test: verify target key enrollment flow"
```
