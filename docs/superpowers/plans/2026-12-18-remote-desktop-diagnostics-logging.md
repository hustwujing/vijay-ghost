# Remote Desktop Diagnostics Logging Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Produce correlated, privacy-safe Android and Mac diagnostics for every remote-desktop stage, with bounded storage, automatic cleanup, and user-controlled sanitized export.

**Architecture:** Both platforms emit allowlisted version-1 JSONL events into small rotating private stores. A random per-entry `sessionId` correlates routing, VNC, WebRTC and hot switching; logging APIs accept typed metadata rather than free text, aggregate high-frequency activity, and re-sanitize every exported event.

**Tech Stack:** Java/Android private storage and Keystore utilities, Swift/Foundation/AppKit, JSON Lines, JUnit/Robolectric and Swift executable tests

**Spec:** `docs/superpowers/specs/2026-12-18-zero-touch-remote-desktop-design.md`

## Global Constraints

- Never persist passwords, TOTP, keys, full fingerprints, usernames, hosts, addresses, SSH stderr, SDP/ICE candidates, pixels, typed text, key values, coordinates, clipboard, files, or raw system errors.
- I/O logs contain only direction, allowlisted type, length, sequence, duration, and result.
- Rotate at 2 MiB; keep at most 5 files, 7 days, and 10 MiB per platform.
- Cleanup runs at startup, session end, and after 24 hours; failures never break a connection.
- Detailed mode expires after 30 minutes and never loosens redaction.
- Aggregate frame/network/input statistics at most once per 5 seconds.

## Review Focus

- Malicious strings containing passwords/SDP/newlines must be rejected or represented only by safe length/type metadata; Task 1 scanner tests.
- Concurrent rotation and session-end cleanup must not lose the active file or exceed limits; Task 2/3 filesystem tests.
- Clock rollback and malformed old files must not retain data past seven days; Task 2/3 cleanup tests.
- Export must parse and rewrite allowlisted fields instead of copying source files; Task 2/3 export tests.
- Logging failures, full disk, and denied permissions must not alter connection state; Task 2/3 fault-injection tests.

---

### Task 1: Shared event schema and privacy contract

**Files:**
- Create: `app/src/main/java/com/termux/app/mobile/desktop/log/DesktopLogEvent.java`
- Create: `app/src/main/java/com/termux/app/mobile/desktop/log/DesktopLogPolicy.java`
- Create: `app/src/test/java/com/termux/app/mobile/desktop/log/DesktopLogPolicyTest.java`
- Create: `desktop/DesktopLogEvent.swift`
- Create: `desktop/TestDesktopLogEvent.swift`
- Modify: `desktop/build-mac.sh`

**Interfaces:**
- Typed schema fields: `v`, `time`, `monoMs`, `level`, `component`, `event`, `sessionId`, optional `targetTag`, `stage`, `outcome`, `code`, `durationMs`, `bytesIn`, `bytesOut`, `frames`, `width`, `height`, `count`.
- Event/component/stage/outcome/code values are enums or allowlists; arbitrary maps/messages are forbidden.
- `DesktopLogPolicy.encode(event)` returns one bounded JSON line or rejects the event.
- `targetTag(installSalt, shortcutId)` returns a short HMAC-derived pseudonym without persisting shortcut/host/user text.

- [ ] Write failing cross-platform schema, size, newline, allowlist, pseudonym and forbidden-content tests.
- [ ] Run focused Swift/Java tests and capture RED.
- [ ] Implement identical encoders and safe-value validation; cap one event at 4 KiB.
- [ ] Run tests, compare canonical fixtures byte-for-byte where field ordering is fixed, and commit.

### Task 2: Android rotating store, session logger, and export

**Files:**
- Create: `app/src/main/java/com/termux/app/mobile/desktop/log/DesktopLogStore.java`
- Create: `app/src/main/java/com/termux/app/mobile/desktop/log/DesktopSessionLog.java`
- Create: `app/src/main/java/com/termux/app/mobile/desktop/log/DesktopLogExporter.java`
- Create: `app/src/test/java/com/termux/app/mobile/desktop/log/DesktopLogStoreTest.java`
- Create: `app/src/test/java/com/termux/app/mobile/desktop/log/DesktopLogExporterTest.java`
- Modify: `app/src/main/AndroidManifest.xml`

**Interfaces:**
- `DesktopSessionLog.start()` generates a 32-lowercase-hex session ID and owns INFO/detail expiry plus 5-second aggregators.
- Store writes under private `files/diagnostics/remote-desktop`, rotates/cleans with injected clock/filesystem, and swallows typed storage failures after incrementing an in-memory dropped counter.
- Exporter parses each line, validates through `DesktopLogPolicy`, rewrites a manifest + JSONL into a user-selected archive, and excludes invalid records.

- [ ] Write failing rotation/age/size/concurrency/clock-rollback/disk-full/detail-expiry/export tests.
- [ ] Implement store and session lifecycle; verify `allowBackup=false` and no logs in saved state.
- [ ] Implement sanitized export and clear-all with explicit confirmation.
- [ ] Run focused/full Android tests and commit.

### Task 3: Mac rotating store, diagnostics controls, and export

**Files:**
- Create: `desktop/DesktopLogStore.swift`
- Create: `desktop/DesktopSessionLog.swift`
- Create: `desktop/DesktopLogExporter.swift`
- Create: `desktop/TestDesktopLogStore.swift`
- Modify: `desktop/Menu.swift`
- Modify: `desktop/build-mac.sh`

**Interfaces:**
- Same retention and event policy as Android; directory mode 0700 and files 0600.
- Menu actions: “开启详细诊断（30 分钟）”, “导出诊断…”, “清空诊断日志…”.
- Export uses NSSavePanel but writes only a newly parsed/sanitized archive.

- [ ] Write failing permissions/rotation/cleanup/fault/export/detail-expiry tests.
- [ ] Implement store/session logger with serial writer and injected clock/filesystem.
- [ ] Add menu controls, export and clear confirmation.
- [ ] Run Swift/AppKit tests, both-architecture build, and commit.

### Task 4: Instrument critical paths and correlate sessions

**Files:**
- Modify: `app/src/main/java/com/termux/app/mobile/runtime/DesktopActivity.java`
- Modify: `app/src/main/java/com/termux/app/mobile/runtime/VncActivity.java`
- Modify: `app/src/main/java/com/termux/app/mobile/desktop/RemoteDesktopActivity.java` when present
- Modify: `desktop/Menu.swift`
- Modify: `desktop/Sessions.swift`
- Modify: `desktop/share.py`
- Modify: relevant Android, Swift and Python integration tests

**Interfaces:**
- Android generates one session ID before routing; WebRTC launcher validates and carries it to the Mac request; VNC remains phone-only but uses the same ID during fallback/handoff.
- Instrument only typed lifecycle, status, sizes, counters and durations from the spec; no per-frame/input writes.
- Python writes structured metadata through the Mac logger boundary or bounded stderr-to-classifier path, never free-form sensitive diagnostics.

- [ ] Write failing end-to-end correlation and sensitive-scanner tests covering WebRTC, VNC fallback and hot switch.
- [ ] Carry validated session ID through the private launch/request channel without changing authentication semantics.
- [ ] Instrument Android/Mac/Python critical events and 5-second aggregation.
- [ ] Inject write failures and prove connection behavior is unchanged.
- [ ] Run all desktop/mobile tests plus a generated export scan for forbidden patterns, then commit.
