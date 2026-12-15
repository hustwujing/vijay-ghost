# Independent Package Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Install and run vijay ghost independently alongside Termux.
**Architecture:** Distinct Android identity plus an audited same-length relocation of the bundled runtime; retain Java/JNI namespaces and existing auth data model.
**Tech Stack:** Java/XML, Python zip/DEX relocation, OpenSSH/Termux bootstrap, Gradle/Android SDK.
**Spec:** `docs/superpowers/specs/2026-12-15-independent-package-design.md`

## Global Constraints
- Never uninstall, overwrite, reset or migrate the existing Termux app/data.
- No reads or prints of real keys/OTP/passwords during verification.
- Native ELF size/offsets cannot change; unsupported package lengths fail closed.
- Official com.termux binary upgrades must not silently replace the independent runtime.

## Review Focus
- Shared UID/provider authority or explicit component targeting accidentally points to Termux.
- Bootstrap symbolic links/helper DEX or dynamically constructed paths retain the old app directory.
- Fresh install cannot bootstrap/execute required tools even though manifest installs.
- Desktop artifact signer/application ID/version metadata are inconsistent.
- UI security boundary accidentally accepts external executable command intents after rename.

### Task 1: Bootstrap relocation
Files: new `scripts/relocate-bootstrap.py`, `scripts/test-relocate-bootstrap.py`; update bootstrap build/test scripts and archive checksum.
- [x] Test same-length byte relocation, archive safety, DEX checksum correctness, symlinks, package guards and idempotency rejection; verify RED.
- [x] Implement and test relocation/provenance; preserve the original verified source under ignored build storage.
- [x] Relocate the actual bootstrap and verify no old runtime storage prefix remains. Rebuild helper DEX using SDK D8 and validate UTF-16 string ordering.

### Task 2: Independent application identity
Files: app Gradle/manifest resources, TermuxConstants, shell assets and manifest, tests.
- [x] Add identity/component isolation tests; verify RED.
- [x] Set com.vghost identity, separate class namespace, retarget runtime scripts and Android shortcuts.
- [x] Run app tests, lint and debug build; fix regressions.

### Task 3: Device verification and release
- [x] Install new app alongside com.termux on API 34 and verify isolated UIDs/data roots.
- [x] Bootstrap fresh and exercise required native tools, Python standard modules and terminal UI.
- [x] Obtain one independent review and fix material findings with regression coverage.
- [x] Build/sign release, verify package/ABI/signer, preserve existing apps, deliver Desktop APK and record limits.

Device testing also caught stale `.incbin` native objects. The bootstrap digest now participates in native compilation, and `verify-apk-runtime.py` compares the APK's actual ELF blob with the validated archive. The stale APK fails this check; the final release passes.

Validation and remaining limits: `docs/testing/2026-12-15-independent-package.md`.
