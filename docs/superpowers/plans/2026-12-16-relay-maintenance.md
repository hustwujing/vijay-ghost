# Relay maintenance implementation plan

> **For agentic workers:** Use superpowers:executing-plans inline; preserve the established checkout.

**Goal:** Maintain phone reachability without requiring an outbound machine connection.
**Architecture:** Foreground service, serialized authentication, tested retry policy, existing pinned reverse-path verification.
**Tech Stack:** Java, Android Service/Notification, OpenSSH shell assets.
**Spec:** `docs/superpowers/specs/2026-12-16-relay-maintenance-design.md`

## Global constraints
Never print credentials or change other Termux data; retain APK signer. Green requires verified reverse-path health. Force-stop recovery starts on app reopen.

## Review focus
Concurrent manual/background authentication, stale forwarding, rejected credentials, service lifecycle, and false-positive UI state.

- [x] Add failing maintenance tests for healthy skip, outage recovery, exponential retry and credential suspension.
- [x] Implement maintenance engine/service and shared connection lock; add SSH keepalives and bounded tunnel actions.
- [x] Wire setup/home start, credential refresh, foreground notification and user-facing explanation.
- [x] Run tests, lint, build; independent review; sign and install release; verify home-only connection.
- [ ] Controlled physical-device reconnect: USB input injection blocked by Huawei; manual VPN cycle offered. See acceptance record for exact verified scope.

Acceptance: `docs/testing/2026-12-16-relay-maintenance.md`.
