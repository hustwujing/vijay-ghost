# Remote desktop power matrix — 2026-12-18

**Release gate: BLOCKED — physical device acceptance is outstanding.**

The local run on 2026-12-18 used the existing test executables at implementation revision `ea343366`. The available host was the development Intel Mac mini. No dedicated test Mac, Apple Silicon Mac or phone was available for this matrix. The host remained in its existing state. No installation, real screen recording, power configuration change, lock, logout, sleep, restart or VNC login was performed.

## Observed baseline

| Read-only observation | Result |
|---|---|
| Architecture and model (`uname -m`, `sysctl -n hw.model`) | x86_64, Macmini8,1 |
| OS (`sw_vers`) | macOS 15.7.4 (24G517) |
| Power source (`pmset -g batt`) | AC Power |
| Idle policy (`pmset -g custom`) | `sleep=0`, `displaysleep=0`, `womp=1`, `tcpkeepalive=1`, `standby=1`, `autorestart=0` |
| FileVault (`fdesetup status`) | Off |
| Assertions (`pmset -g assertions`, at 19:01:02 +0800) | PreventUserIdleSystemSleep=0, PreventUserIdleDisplaySleep=0, PreventSystemSleep=0; no assertion named with the Vijay Ghost prefix. WindowServer reported UserIsActive and powerd reported a display-off delay. |
| Existing application binaries (`file desktop/.build/routing/app-{arm64,x86_64}`) | Mach-O arm64 and x86_64 executables present; arm64 execution unverified |

The current idle policy prevents observing ordinary idle sleep on this host during this run. The configured network wake setting and FileVault status alone do not establish remote recovery capability.

## Local executable evidence

All three existing x86_64 executables exited 0.

| Command from repository root | Result and covered behavior |
|---|---|
| `desktop/.build/routing/TestDesktopEnvironment` | PASS — injected ready, locked, unavailable display, supported and unsupported clamshell, battery/thermal critical, permissions and unknown probes. A low percentage alone does not block capture. |
| `desktop/.build/routing/TestDesktopPowerLease` | PASS — injected acquisition, sharing, partial failure, cancellation and release lifecycle. |
| `desktop/.build/routing/TestCaptureStartup` | PASS — injected authenticated wake, bounded deadline, shared leases, cancellation, live failures and source rebuild. |

The earlier Task 2 report records an Intel IOKit assertion smoke run with named assertion counts 0, 2, 2, 0 across idle, handshake, shared session and close. This is prior evidence and was not repeated in Task 4. The isolated tests use simulated hardware and capture sources. No phone first frame or input was observed.

## Physical device acceptance

Each row remains a release blocker. NOT RUN means the expected behavior still needs to be observed on the specified hardware. Status codes are expected outcomes based on the design and current diagnostic contract, not measured device outcomes.

| Intel Mac mini scenario | Expected outcome | Actual |
|---|---|---|
| Logged-in, display on | Authenticated WebRTC first frame and input | NOT RUN |
| Display off, system awake | Authenticated POWER_WAKING, then capture within 8 seconds or DISPLAY_UNAVAILABLE; explicit assertion failure POWER_WAKE_FAILED | NOT RUN |
| Idle system sleep with network wake available | Network path wakes host, then normal connection; bounded unreachable outcome if wake fails | NOT RUN |
| Locked session | USER_SESSION_LOCKED when diagnosed, VNC login recovery | NOT RUN |
| Login window | VNC system login, then WebRTC after readiness and first frame | NOT RUN |
| FileVault-off restart | VNC access at login window, log in and restore WebRTC | NOT RUN |
| FileVault-on restart before unlock | FILEVAULT_LOGIN_REQUIRED if state can be positively identified; local unlock required | NOT RUN |
| User-initiated sleep | Respect sleep and end or bound connection; no repeated wake loop | NOT RUN |

| Apple Silicon Mac mini scenario | Expected outcome | Actual |
|---|---|---|
| Logged-in, display on | Authenticated WebRTC first frame and input | NOT RUN |
| Display off, system awake | Authenticated POWER_WAKING, then capture within 8 seconds or DISPLAY_UNAVAILABLE; explicit assertion failure POWER_WAKE_FAILED | NOT RUN |
| Idle system sleep with network wake available | Network path wakes host, then normal connection; bounded unreachable outcome if wake fails | NOT RUN |
| Locked session | USER_SESSION_LOCKED when diagnosed, VNC login recovery | NOT RUN |
| Login window | VNC system login, then WebRTC after readiness and first frame | NOT RUN |
| FileVault-off restart | VNC access at login window, log in and restore WebRTC | NOT RUN |
| FileVault-on restart before unlock | FILEVAULT_LOGIN_REQUIRED if state can be positively identified; local unlock required | NOT RUN |
| User-initiated sleep | Respect sleep and end or bound connection; no repeated wake loop | NOT RUN |

No cross-architecture differences in power policy or status were measured.

| Apple Silicon MacBook scenario | Expected outcome | Actual |
|---|---|---|
| Lid open, battery power | Authenticated WebRTC first frame and input; lease only during handshake/session | NOT RUN |
| Lid open, external power | Authenticated WebRTC first frame and input | NOT RUN |
| Display off, awake | Bounded authenticated display wake and capture, or DISPLAY_UNAVAILABLE / POWER_WAKE_FAILED | NOT RUN |
| Supported closed-lid external desktop | First frame and input with a system-provided external active display | NOT RUN |
| Closed lid without usable external desktop | LID_CLOSED_NO_DISPLAY if diagnosed; respect system sleep | NOT RUN |
| Low battery, above system critical warning | Warning, normal operation if otherwise ready | NOT RUN |
| System critical battery or thermal state | BATTERY_CRITICAL, release session assertions | NOT RUN |
| Idle system sleep | Network wake depends on available system path and power policy; bounded failure if unavailable | NOT RUN |
| User-initiated sleep | Respect sleep and end or bound connection; no repeated wake loop | NOT RUN |
| Locked session or login window | USER_SESSION_LOCKED if diagnosed, VNC system login | NOT RUN |
| FileVault-off restart | VNC access at login window, log in and restore WebRTC | NOT RUN |
| FileVault-on restart before unlock | FILEVAULT_LOGIN_REQUIRED if positively identified; local unlock required | NOT RUN |

## Diagnostic and release gates

- When the desktop can report the relevant state, lock/incomplete login maps to USER_SESSION_LOCKED, unsupported closed lid to LID_CLOSED_NO_DISPLAY, no active display after bounded discovery to DISPLAY_UNAVAILABLE, explicit power failure to POWER_WAKE_FAILED, and critical battery/thermal state to BATTERY_CRITICAL. Permission revocations retain SCREEN_PERMISSION_REVOKED or ACCESSIBILITY_PERMISSION_REVOKED. A capture engine failure maps to CAPTURE_START_FAILED.
- A sleeping, powered-off or pre-unlock host can be unreachable. SYSTEM_ASLEEP and FILEVAULT_LOGIN_REQUIRED are protocol codes whose real-device detection remains unverified. With SSH connection failure alone, the observable result may be SSH_UNAVAILABLE. A transport timeout cannot identify the exact physical state.
- No support claims for untested physical scenarios. In particular, network wake, clamshell support and restart recovery are conditional on system availability and must pass on each applicable device.
- For every device row, record hardware, macOS build, network and actual system state; record the received stage/error, time to first frame, input success and assertion state before and after the session. Successful view/control requires a phone receiving its first frame and completing an input operation. For unsupported states verify the bounded stable error and absence of leaked assertions.
- Before release, verify authentication does not wake the display before password/device proof, the handshake assertion is bounded to 45 seconds, capture wake waits at most 8 seconds, shared viewers retain one lease, and assertions are gone on last disconnect, cancellation, capture failure and the 20-minute session limit. These lifecycle behaviors have local test evidence but require the physical checks as well.
- The wider design acceptance also includes same-network, VPN and UDP-restricted connections, wrong passwords, trust revocation, password changes and upgrades. These phone/device transitions were not run in Task 4.

Physical passes and measured unsupported-state errors must replace NOT RUN before this matrix can satisfy release acceptance.
