# Independent vijay ghost installation

User approved making vijay ghost coexist with the already installed Termux. Existing Termux data, TOTP keys and environment must remain untouched.

## Identity and runtime

- Android application ID/shared UID/authorities/permissions: `com.vghost`.
- Keep Java/JNI namespaces `com.termux`; component class names and BuildConfig reflection must explicitly use this code namespace rather than the application ID.
- Runtime root: `/data/data/com.vghost/files`. Credentials and preferences live in the new app sandbox; no automatic copying from another app.
- Keep the existing release certificate, bump to 0.1.2 / versionCode 3.

## Bootstrap approach

The existing verified bootstrap has 879 files with the old storage prefix. `com.vghost` has the same byte length as `com.termux`, allowing audited fixed-length storage-prefix relocation without moving ELF string/section offsets. The relocation tool validates the input hash, rejects unsupported length changes, preserves archive modes/symlinks, updates installed-file checksum records, and records provenance. Application ID literals in helper scripts and the standalone termux-am DEX constant require targeted handling, with DEX integrity fields regenerated. Java class names stay unchanged.

This is a bundled application runtime, not an official Termux package distribution. Clear upstream apt sources, block apt install hooks and explain via `pkg` that runtime updates arrive with the APK. The user's separate Termux remains the general-purpose package environment. Rebuilding all packages under a custom prefix remains an alternative if unrestricted local package installation becomes a requirement.

## Validation and acceptance

Unit-test archive relocation, invariants, checksum/provenance and component/application-ID separation. Verify all manifest providers/permissions/shared IDs are independent. Install debug and release candidates beside existing com.termux without uninstalling it. Bootstrap from a fresh new app sandbox and exercise bash, coreutils, Python ssl/sqlite/subprocess, OpenSSH/key generation, expect, tmux, autossh and phone runtime scripts. Existing authentication logic remains unchanged; new sandbox starts unconfigured. Deliver a signed ARM64 release APK to Desktop only after these checks pass.
