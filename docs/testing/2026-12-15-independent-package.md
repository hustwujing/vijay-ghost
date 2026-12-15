# Independent package acceptance — 2026-12-15

Release: `vijay-ghost-0.1.2-release-arm64.apk`, application ID `com.vghost`, version code 3, ARM64, non-debuggable. Java/JNI namespace remains `com.termux`.

## Verified

- All 116 app unit tests pass; debug and release lint/build pass.
- Seven relocation tests pass, including a real compiled DEX fixture whose string ordering changes after package relocation. The helper is rebuilt with SDK D8, not merely byte-patched and rehashed.
- Bootstrap validation and phone-tunnel, relay, target routing/enrollment, dialogue and health suites pass.
- The final signed release installs beside existing `com.termux` on the Android 14/API 34 ARM64 emulator. Existing package UID remains 10193; new package UID is 10194. Existing Termux was not uninstalled or cleared.
- Fresh bootstrap starts from `/data/data/com.vghost/files/usr`. Native terminal UI starts Bash successfully under the app UID.
- `scripts/smoke-independent-runtime.sh` passes from the app's normal terminal: Bash, OpenSSH, autossh, Expect, Python SSL/SQLite/subprocess, tmux detached session on a private socket, Android `am` helper, and real loopback SSH authentication using disposable synthetic keys. No company credentials are needed or inspected.
- Native packaging regression: a previously cached APK contained the old source archive despite the new package identity. `verify-apk-runtime.py` rejects that APK and accepts the final APK by extracting the ELF `blob` and matching its SHA-256. The native compilation command now includes the validated bootstrap digest.
- Signed desktop APK payload matches the final build. APK v2/v3 signatures and 16 KB zip alignment pass.

APK SHA-256: `8ca5e9cd2bee27710f4b8ce6ae11cbb1608006cd81421407808401578989d50f`.

Bootstrap SHA-256: `6175a0463c37366c1afbecec03fddd06c7d10fc4d96cb075cc82f6e00e4c7d5f`.

Release certificate SHA-256: `a8fc6776c9788084249fef8a87a093a98a57bc9390c9d96048de70c908eb66a2` (unchanged from 0.1.1).

## Boundaries

- New app identity means a new sandbox and Android Keystore namespace. First setup is required; old Termux account data, files, passwords and TOTP seeds are not automatically migrated.
- Bundled runtime uses audited equal-length storage-prefix relocation. Native sizes/offsets remain unchanged; helper DEX is rebuilt separately. Unsupported package lengths fail closed.
- Runtime updates come with the APK. Official Termux `pkg`/`apt` binaries target a different prefix, so repositories are disabled and package installation is guarded. Use the separate Termux app for additional packages/plugins.
- Phone reverse tunnels use loopback port 8023, leaving Termux's default 8022 alone. Daemon reuse is restricted to the app UID. Manually running a different sshd port within this app is not supported by the reuse check.
- Huawei was disconnected during this acceptance run; physical-device installation and fresh company Relay authentication were not retested. Existing real credentials were not read for these checks.
