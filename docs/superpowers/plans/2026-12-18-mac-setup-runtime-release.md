# Mac Setup, Runtime, and Release Reliability Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Give users one readiness setup flow and ship a self-contained, safely upgradable Mac client that does not depend on the source checkout or online first-run installation.

**Architecture:** A pure readiness model aggregates permission, keychain, runtime, power, login, VNC, SSH, and recovery checks for one AppKit setup window and menu summary. Build per-architecture frozen media workers in native CI, bundle both behind a fixed launcher, and verify the new signed app before atomic replacement.

**Tech Stack:** Swift/AppKit, ServiceManagement, Security, IOKit, shell, Python/PyInstaller, existing Swift/Python tests

**Spec:** `docs/superpowers/specs/2026-12-18-zero-touch-remote-desktop-design.md`

## Global Constraints

- macOS 13+, Intel and Apple Silicon are release-blocking.
- Runtime and launcher must not reference the repository, user `uv`, or network at connection time.
- Never silently change FileVault, automatic login, network wake, Remote Login, Screen Sharing, or energy settings.
- Developer ID signature continuity and notarization are release gates; local identity is development-only.
- Upgrade must preserve and verify TCC permissions, connection password, and trusted phones before deleting the previous app.

## Review Focus

- A missing/corrupt architecture runtime must mark readiness failed and preserve the old app on upgrade; covered by Task 3/4 manifest tests.
- A keychain item readable only with UI interaction must not be shown ready for unattended access; covered by Task 1 fresh-process test.
- FileVault-on restart recovery must be labeled local-unlock-required, never green VNC recovery; covered by Task 1 recovery matrix.
- A manual or pending login item must not be reported as enabled; covered by Task 1 ServiceManagement matrix.
- Moving/deleting the source repository after install must not affect a demo session; covered by Task 3 isolated-install smoke test.

---

### Task 1: Readiness model and probes

**Files:**
- Create: `desktop/DesktopReadiness.swift`
- Create: `desktop/TestDesktopReadiness.swift`
- Modify: `desktop/Permissions.swift`
- Modify: `desktop/Menu.swift`
- Modify: `desktop/build-mac.sh`

**Interfaces:**
- Produces `enum ReadinessItem` for install/signature, screen, accessibility, password, trusted-keychain, login-item, runtime, graphical-session, display, lid, battery, network-wake, FileVault, Remote Login, Screen Sharing, VNC recovery.
- Produces `ReadinessResult(item, severity: REQUIRED|RECOMMENDED|LIMIT, state: PASS|ACTION|UNAVAILABLE, detail, action)`.
- Produces `DesktopReadinessService.checkAll() async -> [ReadinessResult]` with injected probe protocols.

- [ ] **Step 1: Write failing readiness and recovery matrix tests**

Assert required vs recommended semantics, fresh-process TCC, noninteractive keychain reads, all `SMAppService.Status` values, FileVault/VNC restart matrix, Mac mini vs MacBook power copy, clamshell states, missing runtime, and unavailable probes shown as limits rather than false pass.

- [ ] **Step 2: Run and verify failure**

Run the dedicated Swift test compile command and existing `TestPermissions.swift`.

- [ ] **Step 3: Implement probe adapters and pure aggregation**

System-setting actions open the exact System Settings pane; they never execute privileged mutation commands.

- [ ] **Step 4: Add `--readiness-json` for test/diagnostic use**

Output only enum IDs/states and product copy; exclude paths, usernames, addresses, keychain contents, and raw errors.

- [ ] **Step 5: Run tests and commit**

```bash
git add desktop/DesktopReadiness.swift desktop/TestDesktopReadiness.swift desktop/Permissions.swift desktop/Menu.swift desktop/build-mac.sh
git commit -m "feat: assess Mac remote desktop readiness"
```

### Task 2: Unified first-run setup window and menu status

**Files:**
- Create: `desktop/RemoteSetupWindow.swift`
- Create: `desktop/TestRemoteSetupWindow.swift`
- Modify: `desktop/Menu.swift`
- Modify: `desktop/PermissionGuide.swift`
- Modify: `desktop/TestGuide.swift`

**Interfaces:**
- `RemoteSetupWindow.update([ReadinessResult])` renders required, recommended, and limit sections.
- Completion is enabled only when every REQUIRED item is PASS.
- Menu header summarizes `远程连接已就绪`, `需要完成设置`, or `系统限制`, plus WebRTC primary and VNC recovery state.

- [ ] **Step 1: Write failing AppKit action/layout tests**

Assert all required rows, exact action routing, no green state for unknown wake capability, FileVault warning without disable suggestion, MacBook battery explanation, recheck behavior, and completion gating.

- [ ] **Step 2: Run and verify failure**

Run new window test and existing guide test.

- [ ] **Step 3: Implement the window and replace the permission-only first run**

Keep system typography, accessibility labels, keyboard navigation, and dark/light appearances.

- [ ] **Step 4: Run AppKit tests and commit**

```bash
git add desktop/RemoteSetupWindow.swift desktop/TestRemoteSetupWindow.swift desktop/Menu.swift desktop/PermissionGuide.swift desktop/TestGuide.swift
git commit -m "feat: guide Mac remote desktop setup"
```

### Task 3: Self-contained dual-architecture media runtime

**Files:**
- Create: `desktop/runtime/requirements.lock`
- Create: `desktop/runtime/build-worker.sh`
- Create: `desktop/runtime/runtime-manifest.json`
- Modify: `desktop/build-mac.sh`
- Modify: `desktop/install-launcher.sh`
- Modify: `desktop/share.py`
- Create: `desktop/test_runtime_bundle.py`

**Interfaces:**
- Native CI produces `desktop/.build/runtime/{arm64,x86_64}/vijay-share` plus SHA-256 manifest entries.
- App layout is `Contents/Resources/runtime/<arch>/vijay-share` and `Contents/Resources/runtime/runtime-manifest.json`.
- Fixed launcher at `~/.local/bin/vijay-desktop` resolves `~/Applications/Vijay Ghost Desktop.app`, selects `uname -m`, verifies the manifest entry, and execs the bundled worker.

- [ ] **Step 1: Write failing bundle/launcher tests**

Assert architecture selection, manifest mismatch refusal, missing runtime stable error, no repository/uv reference, no network access in offline demo, and signal/stdio compatibility with the existing worker.

- [ ] **Step 2: Run and verify failure**

Run: `python3 desktop/test_runtime_bundle.py`; expected FAIL for missing bundle tooling.

- [ ] **Step 3: Pin worker dependencies and build native PyInstaller artifacts**

Lock aiortc, platform-appropriate PyAV, cryptography, and PyInstaller with hashes. Build each architecture on matching native CI; do not cross-compile extension modules.

- [ ] **Step 4: Bundle and sign nested workers before signing the outer app**

`build-mac.sh` refuses release output unless both artifacts and checksums exist. Local development may build only the current architecture but readiness must label the missing architecture.

- [ ] **Step 5: Replace the repository launcher and run isolated smoke tests**

Copy the installed app and launcher to a temporary clean home with no repository and no `uv`; run demo offer/stop entirely offline.

- [ ] **Step 6: Run existing desktop Playwright tests against the bundled worker**

Expected: video, stats, control, and disconnect tests PASS.

- [ ] **Step 7: Commit**

```bash
git add desktop/runtime desktop/build-mac.sh desktop/install-launcher.sh desktop/share.py desktop/test_runtime_bundle.py
git commit -m "build: bundle Mac desktop media runtime"
```

### Task 4: Safe signed upgrade and rollback

**Files:**
- Create: `desktop/install-app.sh`
- Create: `desktop/test_install_app.py`
- Modify: `desktop/build-mac.sh`
- Modify: `desktop/README.md`
- Modify: `SECURITY.md`

**Interfaces:**
- Installer verifies Bundle ID, exact expected designated requirement, nested code, runtime manifest, version monotonicity, and `--check`/`--readiness-json` before finalizing.
- Existing app moves to a private recovery directory; deletion happens only after new-process password/trust/TCC probes pass.
- Release mode requires Developer ID identity and notarization ticket; local mode explicitly labels output development-only.

- [ ] **Step 1: Write failing installer transaction tests**

Use fake app bundles to assert wrong ID/signature/version/runtime rejection, interrupted move recovery, failed keychain/TCC probe rollback, successful atomic install, and previous version retention until validation.

- [ ] **Step 2: Run and verify failure**

Run: `python3 desktop/test_install_app.py`; expected FAIL for missing installer.

- [ ] **Step 3: Implement transaction and recovery**

Never remove an unknown destination. Keep all paths explicit and validate ownership/permissions before moving.

- [ ] **Step 4: Add release signing/notarization gates**

If credentials are unavailable, local builds still work but release verification exits with a stable actionable error.

- [ ] **Step 5: Run installer, code-sign, offline-runtime, and readiness tests**

Expected: all pass; a deliberately corrupted update restores the original runnable app.

- [ ] **Step 6: Commit**

```bash
git add desktop/install-app.sh desktop/test_install_app.py desktop/build-mac.sh desktop/README.md SECURITY.md
git commit -m "build: verify and roll back Mac desktop upgrades"
```

### Task 5: End-to-end release acceptance

**Files:**
- Create: `docs/testing/2026-12-18-zero-touch-remote-desktop.md`
- Modify: `README.md`
- Modify: `desktop/README.md`

**Interfaces:**
- Consumes all preceding plans.
- Produces a release checklist with recorded APK, Mac app, OS, architecture, FileVault, power, and network variants.

- [ ] **Step 1: Run automated suites**

Run Android remote desktop unit tests, all Swift executable tests, desktop Playwright tests, VNC/noVNC tests, runtime isolation tests, installer transaction tests, APK runtime verification, and code-sign verification.

- [ ] **Step 2: Run the complete real-device matrix from the spec**

Record first frame and one successful input for each supported Mac mini/MacBook state; record stable expected errors for unsupported boundaries.

- [ ] **Step 3: Verify unified recovery journey**

Restart with FileVault off → VNC login → saved-credential unlock → background WebRTC first frame → atomic hot switch → VNC closure.

- [ ] **Step 4: Verify credential update journey**

Change WebRTC and Mac passwords independently; assert explicit rejection, `NEEDS_UPDATE`, no automatic retry, successful verify-before-replace, and next one-tap connection.

- [ ] **Step 5: Update user documentation and commit**

```bash
git add docs/testing/2026-12-18-zero-touch-remote-desktop.md README.md desktop/README.md
git commit -m "docs: validate zero-touch remote desktop"
```
