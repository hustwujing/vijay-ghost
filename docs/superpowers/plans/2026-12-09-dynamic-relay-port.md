# Dynamic Relay Port Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Remove manual Relay port entry and automatically allocate, persist, display, and revoke the phone's reverse-forward port.

**Architecture:** The existing Relay SSH control master owns a dynamically allocated remote forward created with `ssh -O forward -R 0:127.0.0.1:8022`. The shell runtime persists the allocated port in app-private storage; Java reads that state for status and copy-command UI. TOTP completion provisions the runtime automatically, while the first target connection performs authenticated allocation.

**Tech Stack:** Android Java, Bash, OpenSSH 10.6 control sockets, JUnit 4, Gradle/AGP.

**Spec:** `docs/superpowers/specs/2026-12-09-dynamic-relay-port-design.md`

## Global Constraints

- Port `0` means unallocated and must never appear in a copied SSH command.
- Accept only allocated ports in the range `1–65535`.
- Persist the port at `~/.local/state/mobile-relay/allocated-port` with owner-only permissions.
- TOTP seeds remain in Android Keystore; no credentials are written with port state.
- A lost Relay control master makes the saved port stale until the next allocation.
- Preserve manually maintained `authorized_keys` entries.

## Review Focus

- `ssh -O forward` returning whitespace or nonnumeric output must fail without replacing the last valid state.
- A stale port file with no live Relay master must report stopped and must not produce a copy command.
- Repeated `start` calls on the same live master must reuse the current allocation, not leak forwards.
- `stop` with no active allocation must be idempotent.
- TOTP completion and repeated `onResume` calls must provision once without spawning duplicate work.

---

### Task 1: Dynamic Forward Runtime

**Files:**
- Modify: `app/src/main/assets/mobile-relay/bin/phone-tunnel`
- Modify: `app/src/main/assets/mobile-relay/bin/connect-target`
- Modify: `app/src/main/assets/mobile-relay/runtime-manifest.json`
- Create: `scripts/test-phone-tunnel.sh`

**Interfaces:**
- Consumes: Relay control master alias `relay` and SSH config at `~/.local/config/mobile-relay/ssh_config`.
- Produces: `phone-tunnel {start|stop|restart|status}` and `~/.local/state/mobile-relay/allocated-port`.

- [ ] **Step 1: Write a failing shell test** covering valid allocation, malformed output, idempotent start, stale master status, and idempotent stop using fake `ssh`/`sshd` executables.
- [ ] **Step 2: Run `bash scripts/test-phone-tunnel.sh` and verify it fails on the fixed-port implementation.**
- [ ] **Step 3: Implement dynamic allocation** with `ssh -O forward -R 0:127.0.0.1:8022 relay`, atomic owner-only port persistence, validation, status, and cancellation.
- [ ] **Step 4: Make `connect-target` call `phone-tunnel start` after Relay authentication and before target SSH.**
- [ ] **Step 5: Update runtime asset hashes, run the shell test and manifest checksum verification, and verify both pass.**
- [ ] **Step 6: Commit with `feat: allocate relay ports dynamically`.**

### Task 2: Android Port State and Automatic Provisioning

**Files:**
- Modify: `app/src/main/java/com/termux/app/mobile/OnboardingState.java`
- Modify: `app/src/main/java/com/termux/app/mobile/MobileRelayActivity.java`
- Modify: `app/src/main/java/com/termux/app/mobile/runtime/RuntimeProvisioner.java`
- Modify: `app/src/main/java/com/termux/app/mobile/phonekey/PhoneKeyManagerActivity.java`
- Modify: `app/src/main/res/values/strings.xml`
- Modify tests under `app/src/test/java/com/termux/app/mobile/`

**Interfaces:**
- Consumes: allocated-port file from Task 1.
- Produces: `RuntimeProvisioner.getAllocatedPort(): int`, onboarding completion with port `0`, and copy-command gating.

- [ ] **Step 1: Write failing JUnit tests** proving port `0` can represent a complete provisioned onboarding state, allocated-port parsing accepts only `1–65535`, and stale/unallocated state returns `0`.
- [ ] **Step 2: Run focused tests and verify failures.**
- [ ] **Step 3: Implement `RuntimeProvisioner.getAllocatedPort()`** over `RuntimeFiles.read("state/mobile-relay/allocated-port")` with strict parsing.
- [ ] **Step 4: Remove the port dialog** and automatically provision once after TOTP succeeds; persist `relayPort=0` until runtime allocation.
- [ ] **Step 5: Update phone-key copy UI** to read the runtime port, refuse port `0`, and show a “connect once first” message.
- [ ] **Step 6: Run focused tests, lint, and assemble; verify all pass.**
- [ ] **Step 7: Commit with `feat: remove manual relay port setup`.**

### Task 3: Emulator End-to-End Verification

**Files:**
- Modify: `.superpowers/sdd/2026-12-09-mobile-relay-mvp/progress.md`

**Interfaces:**
- Consumes: Tasks 1–2 APK and runtime.
- Produces: installed debug APK plus recorded verification evidence.

- [ ] **Step 1: Run shell syntax, asset checksum, focused unit tests, lint, and assemble from a clean command invocation.**
- [ ] **Step 2: Install the APK on `emulator-5554` and verify the manual port dialog is gone after TOTP completion.**
- [ ] **Step 3: Establish one Relay connection, verify `allocated-port` is `1–65535`, and verify the copied ProxyJump command uses it rather than `0`.**
- [ ] **Step 4: Record the server-side dependency for a future device-name lease registry and commit verification notes.**
