# Relay maintenance acceptance — 0.1.4

The reverse channel is now owned by a foreground service, independently of outbound machine sessions. Configured home resume, setup completion and explicit credential updates start maintenance. Healthy channels are verified every 15 seconds; failed attempts back off to at most 300 seconds. Password/OTP rejection suspends automatic authentication until an explicit credential update. Two failed forwarding repairs invalidate a stale master so the next attempt authenticates afresh. A shared lock serializes manual and background credential/OTP staging.

The home card explains that authorized devices require the channel to reach this phone. Details distinguish reverse access from outbound bastion access, explain credential/VPN requirements and Huawei background restrictions. Both full and compact indicators animate opposing traffic directions while retaining verified-health-only green state and respecting disabled animations.

## Validation

- 137 app unit tests passed; release lint/build passed.
- New policy tests cover healthy skip, independent initial connection, outage repair, bounded backoff/reset, credential suspension, false-green rejection and stale-master invalidation.
- Service tests cover configured startup without a machine, incomplete-runtime gating, and continued scheduling after storage failure. Review findings were reproduced with failing tests before fixing.
- Target-routing, phone-tunnel, real Expect dialogue (4) and reverse health (8) tests passed. Independent review addressed stale-master recovery and schedule-after-exception behavior.
- Signed ARM64 0.1.4 (version code 5) installed over 0.1.3 on Huawei ADY-AL00, retaining account and machine configuration. Opening home alone resulted in `通道已连通`, before an outbound machine selection. Android confirmed RelayTunnelService running in foreground with ongoing notification 10041.
- Subsequent GPU bastion session showed the correct target shell and a green bidirectional compact indicator.
- A planned controlled disconnection was not performed: Huawei rejected USB swipe injection with INJECT_EVENTS permission error. The user was offered a manual VPN cycle; automatic recovery after that real network interruption remains unverified until observed.

APK: `vijay-ghost-0.1.4-release-arm64.apk`.
SHA-256: `1a901ca71563d6aeb71a60f3ebbe526321a062cbab80473133bf7d17aaf414bb`.
Embedded bootstrap, APK v2/v3 signatures and 16 KB alignment verified. Signer unchanged.

## Limits

The foreground service cannot override Huawei force-stop or OS power restrictions. Reopening a configured app restarts maintenance. SSH sessions interrupted by transport replacement may need the machine card opened again; reverse-channel recovery does not recreate arbitrary remote shells. Keystore credentials are never printed; the TOTP seed stays in the existing encrypted store.
