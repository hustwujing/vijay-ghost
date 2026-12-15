# Mobile Relay Design Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Deliver the approved machine-card UI and truthful visual tunnel health on the emulator.
**Architecture:** Native Material/Java/XML surfaces retain existing controllers and persistence. A bounded Python/OpenSSH probe returns a public JSON health snapshot consumed by lifecycle-aware native status views.
**Tech Stack:** Java, Android API 24+, XML/Material Components, Python stdlib/OpenSSH, JUnit/Robolectric, Gradle.
**Spec:** `docs/superpowers/specs/2026-12-15-mobile-relay-design.md`

## Global Constraints

- Preserve stored credentials, shortcuts, TOTP and SSH keys.
- No credentials in health probes, logs, Intent extras or screenshots.
- Green requires verified traffic through Relay to this phone's SSH host key.
- Configuration readiness and tunnel health remain independent.
- Existing Android/Termux keyboard, back navigation and security boundaries remain intact.

## Review Focus

- Offline/stale port or a different SSH endpoint must not appear healthy.
- Monitoring must stop while backgrounded and be bounded under network failures.
- Empty/setup-required home must offer a clear next action.
- Long hostnames, large text and dark mode must remain readable.
- Returning to an existing terminal must not create duplicate sessions or lose keyboard access.

### Task 1: Verified tunnel status

**Files:** new `app/src/main/assets/mobile-relay/bin/relay-health`, `scripts/test-relay-health.py`, `mobile/runtime/RelayHealthProbe.java`; modify runtime manifest.
**Interfaces:** probe returns JSON `{state: offline|partial|healthy, reason: code, port: number}`. Java snapshot also has CHECKING state and check timestamp. Monitoring never creates/authenticates a Relay master.

- [x] Add failing fixtures for dead master, missing/stale port, different host key, nested Relay failure, valid phone rejection after host verification, and timeout.
- [x] Run `python3 scripts/test-relay-health.py`; confirm RED.
- [x] Implement bounded probe using pinned phone host key and existing-master ProxyCommand; implement Java parser/runner.
- [x] Run fixture tests and Java tests; expected PASS. Update manifest hashes.

### Task 2: Cards, settings and visual status

**Files:** `MobileRelayActivity.java`, new `mobile/ui/RelayUi.java`, `TunnelStatusView.java`, `TunnelMonitor.java`, home/card/settings layouts and design colors/themes/icons.
**Interfaces:** `TunnelStatusView` presents/checks `RelayHealthProbe.Snapshot`; explicit refresh/details; Main retains connection controller and typed shortcut persistence.

- [x] Add failing home tests for setup banner, configured-empty action, settings/back navigation and account readiness; verify populated cards on the emulator.
- [x] Implement themed home, grouped settings, card rendering and bottom-sheet shortcut/credential editors.
- [x] Add lifecycle-bound visual tunnel polling and verify no green for checking/offline/partial.
- [x] Run relevant Robolectric tests and full app suite; expected PASS.

### Task 3: Consistent secondary screens and terminal

**Files:** enrollment/public-key layouts and activities, `TermuxActivity.java`, terminal layout, UI tests.
**Interfaces:** retain all existing view IDs that controllers rely on, enrollment save/finish behavior, phone key safety, terminal command guard. Reuse matching running terminal session by shortcut session name.

- [x] Restyle enrollment and phone-key management; retain all actions and validation.
- [x] Add compact dark terminal tunnel indicator and keyboard control.
- [x] Test internal/external intent boundaries and session reuse behavior; run full app suite.

### Task 4: Review and emulator acceptance

- [x] Run app unit tests, lint, debug assembly, health fixtures and existing shell suites; expected PASS.
- [x] Obtain one independent whole-change review and address material findings.
- [x] Install with `adb install -r` and inspect light/dark home, settings, editor, registration and terminal at actual emulator size.
- [x] Verify live tunnel healthy via pinned phone identity and offline transitions using isolated fixtures; reconnect to the known bastion and verify keyboard.
- [x] Record results, commit scoped changes and leave the app ready for user testing.

## Results

109 JVM/Robolectric tests passed; lintDebug and assembleDebug passed. Eight health subprocess fixtures, four Expect tests and five shell suites passed. All 11 runtime hashes verified. API 34 live probe returned `healthy/verified`; the expected bastion shell and green terminal indicator were observed. Both saved machine cards and account credentials were preserved. Inspected normal and 1.3x text on the enrollment screen and restored original system settings. Existing enterprise enrollment was not resubmitted during visual QA.

Review fixes: disabled settings-row taps no longer bypass disabled buttons; status feedback is visible in settings and on the selected machine card; edited target/account gets a distinct SSH control socket, preventing stale transport reuse. New UI is composed with native Java views sharing RelayUi tokens rather than separate static XML for every dynamic form.
