# Unified Remote Desktop Routing and Hot Switch Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Replace the VNC/WebRTC picker with one remote-desktop experience that chooses the best transport, falls back safely, and hot-upgrades VNC to WebRTC after login.

**Architecture:** A single Android Activity owns UI, credentials, and a pure route state machine. VNC and WebRTC become transport controllers that can run concurrently only during a bounded handoff; a lightweight SSH probe reports whether WebRTC is ready before credentials or capture are started.

**Tech Stack:** Java/Android WebView, Swift/AppKit probe endpoint, SSH stdio, noVNC, WebRTC/aiortc, Robolectric/Playwright

**Spec:** `docs/superpowers/specs/2026-12-18-zero-touch-remote-desktop-design.md`

## Global Constraints

- The user sees one “远程桌面” entry and no protocol picker.
- UI names are “低延迟连接” and “兼容连接”; VNC/WebRTC appear only in details.
- Never reuse WebRTC credentials as Mac/VNC credentials.
- VNC remains visible and interactive until WebRTC receives its first frame.
- Handoff pauses input, clears key/touch state, preserves view/control and geometry, then closes the old transport.
- WebRTC preparation timeout during hot upgrade is exactly 10 seconds; failure leaves VNC uninterrupted.

## Review Focus

- Probe timeout while VNC is available must choose compatible mode without a blank screen; covered by Task 1 route tests.
- A WebRTC first frame arriving after the 10-second handoff timeout must be discarded; covered by Task 4 generation test.
- Activity rotation/backgrounding during dual transport must not duplicate input or leak credentials; covered by Task 2 lifecycle test.
- Reverse fallback without a saved Mac credential must prompt once and keep the last WebRTC frame visible; covered by Task 3 fallback test.
- VNC authentication failure must not trigger an infinite WebRTC/VNC loop; covered by Task 3 retry-budget test.

---

### Task 1: Read-only Mac readiness probe and pure route planner

**Files:**
- Create: `desktop/DesktopProbe.swift`
- Create: `desktop/TestDesktopProbe.swift`
- Modify: `desktop/Menu.swift`
- Modify: `desktop/share.py`
- Modify: `desktop/install-launcher.sh`
- Create: `app/src/main/java/com/termux/app/mobile/desktop/DesktopProbeClient.java`
- Create: `app/src/main/java/com/termux/app/mobile/desktop/DesktopRoutePlanner.java`
- Create: `app/src/test/java/com/termux/app/mobile/desktop/DesktopRoutePlannerTest.java`

**Interfaces:**
- Mac produces one line: `VG-PROBE 1 READY`, `LOCKED`, `LOGIN_WINDOW`, `CLIENT_UNAVAILABLE`, `RUNTIME_UNAVAILABLE`, or `PERMISSION_UNAVAILABLE`.
- Probe is read-only, accepts no credential, starts no capture, and times out in 5 seconds.
- Android produces `DesktopRoutePlanner.initial(ProbeResult) -> WEBRTC|VNC` and `fallback(current, failure, credentialAvailability) -> RouteDecision`.

- [ ] **Step 1: Write failing Swift probe and Java route matrix tests**

Assert READY→WebRTC; locked/login/client/runtime/permission/probe-timeout→VNC; password/device-proof failures do not silently route; capture/ICE failures may route to VNC; a repeated failure consumes the route retry budget and stops.

- [ ] **Step 2: Run tests and verify failure**

Run the new Swift test command and `./gradlew :app:testDebugUnitTest --tests '*DesktopRoutePlannerTest'`.

- [ ] **Step 3: Implement the local probe endpoint and SSH client**

Reuse the private `.vgsession` directory/socket validation; add a distinct `probe.vgsession` request that cannot enter authentication or capture paths.

- [ ] **Step 4: Implement the pure planner and run tests**

Expected: all probe and route matrix cases PASS.

- [ ] **Step 5: Commit**

```bash
git add desktop app/src/main/java/com/termux/app/mobile/desktop app/src/test/java/com/termux/app/mobile/desktop
git commit -m "feat: probe and select remote desktop transport"
```

### Task 2: Single Activity and transport controller boundary

**Files:**
- Create: `app/src/main/java/com/termux/app/mobile/desktop/RemoteDesktopActivity.java`
- Create: `app/src/main/java/com/termux/app/mobile/desktop/RemoteDesktopTransport.java`
- Create: `app/src/main/java/com/termux/app/mobile/desktop/VncTransport.java`
- Create: `app/src/main/java/com/termux/app/mobile/desktop/WebRtcTransport.java`
- Create: `app/src/test/java/com/termux/app/mobile/desktop/RemoteDesktopActivityTest.java`
- Modify: `app/src/main/java/com/termux/app/mobile/runtime/VncActivity.java`
- Modify: `app/src/main/java/com/termux/app/mobile/runtime/DesktopActivity.java`
- Modify: `app/src/main/AndroidManifest.xml`

**Interfaces:**
- `RemoteDesktopTransport` exposes `View view()`, `start(Listener)`, `setInputEnabled(boolean)`, `clearInputState()`, and `close()`.
- `Listener` emits allowlisted `CONNECTING`, `AUTH_REQUIRED`, `AUTHENTICATED`, `DESKTOP_READY`, `FIRST_FRAME`, `LIVE`, `FAILED`, `CLOSED` events tagged with a monotonically increasing generation.
- Old Activities are removed as manifest entry points after their logic is extracted; this unpublished build keeps no forwarding compatibility layer.

- [ ] **Step 1: Write failing fake-transport Activity tests**

Assert one root Activity, one visible transport, generation filtering, exactly-once close, secure-window flag, lifecycle cleanup, no saved credential state, and rotation does not duplicate transport start or input.

Also assert credential request generation is captured synchronously before worker enqueue, and each outbound WebRTC/VNC credential write revalidates a revocable repository attempt token so machine edits and phone device-key reset invalidate already delivered attempts.

- [ ] **Step 2: Run and verify failure**

Run: `./gradlew :app:testDebugUnitTest --tests '*RemoteDesktopActivityTest'`.

- [ ] **Step 3: Extract VNC and WebRTC logic behind the interface**

Preserve each WebView origin policy, message size limits, binary flow control, SSH host checking, and security flags.

- [ ] **Step 4: Implement the Activity with injected transport factories**

It owns credential leases from the credential-vault plan and wipes them in every terminal lifecycle path.

- [ ] **Step 5: Run existing and new tests**

Run RemoteDesktop, VncActivity, DesktopActivity, VNC Python transport, and desktop Playwright tests.

- [ ] **Step 6: Commit**

```bash
git add app/src/main/java/com/termux/app/mobile/desktop app/src/main/java/com/termux/app/mobile/runtime app/src/test/java/com/termux/app/mobile app/src/main/AndroidManifest.xml
git commit -m "refactor: unify remote desktop session host"
```

### Task 3: Unified entry, tips, and safe fallback

**Files:**
- Modify: `app/src/main/java/com/termux/app/mobile/MobileRelayActivity.java`
- Modify: `app/src/main/java/com/termux/app/mobile/ui/DesktopSheet.java`
- Modify: `app/src/main/java/com/termux/app/mobile/desktop/RemoteDesktopActivity.java`
- Create: `app/src/main/java/com/termux/app/mobile/desktop/ConnectionTipView.java`
- Modify: `app/src/test/java/com/termux/app/mobile/MobileRelayActivityTest.java`
- Modify: `app/src/test/java/com/termux/app/mobile/desktop/RemoteDesktopActivityTest.java`

**Interfaces:**
- `DesktopSheet.show` retains only view/control choice; remove method radio buttons.
- `ConnectionTipView.show(Tip, durationMillis)` uses `SELECTING`, `LOW_LATENCY`, `COMPATIBLE`, `OPTIMIZING`; normal tip duration is 2500 ms and never blocks input.

- [ ] **Step 1: Write failing unified-entry and fallback tests**

Assert no `method_vnc`/`method_webrtc` controls, one Activity intent, exact tip copy, probe-driven initial route, capture/ICE fallback, Mac credential prompt only when needed, and one retry budget.

- [ ] **Step 2: Run and verify failure**

Run MobileRelay and RemoteDesktop Activity tests.

- [ ] **Step 3: Implement unified entry and tips**

Technical transport names remain available under a connection-details action for diagnostics.

- [ ] **Step 4: Implement reverse fallback**

Use an unlocked saved Mac credential when available; otherwise retain the last safe frame and prompt. Never submit a stale `NEEDS_UPDATE` credential automatically.

- [ ] **Step 5: Run focused tests and commit**

```bash
git add app/src/main/java/com/termux/app/mobile app/src/test/java/com/termux/app/mobile
git commit -m "feat: choose remote desktop connection automatically"
```

### Task 4: VNC-to-WebRTC hot upgrade

**Files:**
- Create: `app/src/main/java/com/termux/app/mobile/desktop/DesktopHandoff.java`
- Create: `app/src/test/java/com/termux/app/mobile/desktop/DesktopHandoffTest.java`
- Modify: `app/src/main/java/com/termux/app/mobile/desktop/RemoteDesktopActivity.java`
- Modify: `app/src/main/java/com/termux/app/mobile/desktop/VncTransport.java`
- Modify: `app/src/main/java/com/termux/app/mobile/desktop/WebRtcTransport.java`
- Modify: `app/src/main/assets/vnc/viewer.js`
- Modify: `app/src/main/assets/desktop/index.html`

**Interfaces:**
- `DesktopHandoff` states: `VNC_ACTIVE`, `WEBRTC_PREPARING`, `SWITCHING`, `WEBRTC_ACTIVE`, `ABORTED`.
- `begin(generation, credentialLease)`, `onFirstFrame(generation)`, `onTimeout(generation)`, and `cancel()` are pure/testable transitions.
- Both pages accept `pause-input`, `clear-input`, and `resume-input`; both acknowledge before the coordinator changes ownership.

- [ ] **Step 1: Write failing handoff state tests**

Cover first-frame success, 10-second timeout, stale generation, activity finish, WebRTC error, input pause/clear/resume order, VNC retained on abort, and exactly-once old transport close after successful switch.

- [ ] **Step 2: Run and verify failure**

Run: `./gradlew :app:testDebugUnitTest --tests '*DesktopHandoffTest' --tests '*RemoteDesktopActivityTest'`.

- [ ] **Step 3: Implement background readiness polling and credential acquisition**

While VNC is live, poll the read-only probe at a bounded interval. When READY, request/unlock the saved WebRTC credential or prompt over the still-visible VNC screen.

- [ ] **Step 4: Implement first-frame atomic cutover and JS input acknowledgements**

Do not cross-fade untrusted frames. Preserve mode, fit/original scale preference, and orientation.

- [ ] **Step 5: Extend Playwright tests**

Simulate delayed first frame, timeout, duplicate keydown, composition input, and old transport closure. Assert no duplicate click/key events.

- [ ] **Step 6: Run full remote desktop suite and commit**

```bash
git add app/src/main/java/com/termux/app/mobile/desktop app/src/test/java/com/termux/app/mobile/desktop app/src/main/assets/vnc app/src/main/assets/desktop
git commit -m "feat: hot switch VNC sessions to WebRTC"
```
