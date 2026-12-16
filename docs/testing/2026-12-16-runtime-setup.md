# Runtime initialization repair — 0.1.3

The account flow previously installed connection scripts and SSH policy only, then saved COMPLETE before installing native tools. The terminal installer also mistook a policy-only prefix for a complete installation. The new account flow prepares the native runtime and verifies required tools before enabling connections. Existing false COMPLETE records are repaired without re-enrollment.

Validation:

- 127 app unit tests passed; release lint and build passed.
- Migration regression was mutation-tested: removing the readiness check fails with `Old COMPLETE cannot bypass a missing runtime`.
- Tests cover fresh enrollment waiting for setup, failed setup/retry, account and shortcut preservation, missing tools, incomplete initialization, and interrupted directory swaps.
- Signed 0.1.3 release installed over 0.1.2 on API 34 ARM64 emulator. A synthetic account marked COMPLETE and a prefix containing only SSH host keys reproduced the incomplete installation. Opening the home screen alone installed and initialized the runtime, installed connection scripts, saved COMPLETE and displayed readiness. No terminal activity was opened. Existing home data and the SSH host key compared equal after repair.
- APK embedded bootstrap digest, v2/v3 signature and 16 KB alignment verified. Application ID remains `com.vghost`, version code 4; signing certificate unchanged.
- Independent review identified interrupted initialization, directory swap recovery, child process timeout and missing-runtime health classification issues; all four were addressed and reviewed again.

APK: `vijay-ghost-0.1.3-release-arm64.apk`.
SHA-256: `fc398a765dd7b30239dcbab3ddba65b9fe944fdb1ef541c290db45310387a1e1`.

The emulator test used synthetic account state, without company credentials or remote Relay login.

## Huawei follow-up acceptance

On 2026-12-16, with explicit user authorization, the signed 0.1.3 APK was installed over 0.1.2 on Huawei ADY-AL00 (Android 12/API 31). The device installer required on-device confirmation. Package manager confirmed version code 4. Home initialization completed automatically while preserving the existing account and GPU bastion card.

The first connection after repair failed while the VPN was off, as subsequently confirmed by the user. After the user enabled the company VPN, retrying the existing card successfully opened the shell on `ali-sh-updream-gpu-dev-01`; the Relay health indicator reported `通道已连通` and rendered green. No password or TOTP secret was printed or re-entered during the retry. The remote session was left open for the user.

The separate authorized TOTP transfer targets Huawei's existing Termux, not the app's Keystore. Its reusable root script is `sync-bili-totp-to-huawei.sh`; eight synthetic integration tests passed.
