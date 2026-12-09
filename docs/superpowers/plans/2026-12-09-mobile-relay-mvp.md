# Mobile Relay MVP Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Build an arm64, single-APK Termux fork with native onboarding, embedded company TOTP enrollment, Keystore-backed secrets, prebuilt runtime dependencies, tunnel lifecycle controls, and CI packaging.

**Architecture:** Keep the upstream Java namespace and `com.termux` application id for bootstrap compatibility, replace the launcher with a product activity, and preserve `TermuxActivity` behind an advanced-terminal action. A native domain layer owns onboarding, TOTP, configuration and runtime provisioning; a pinned `termux-packages` build produces the dependency-complete bootstrap.

**Tech Stack:** Java 8, AndroidX/AppCompat, Android Keystore, WebView, Robolectric/JUnit 4, Gradle, Bash, GitHub Actions.

**Spec:** `docs/superpowers/specs/2026-12-09-mobile-relay-design.md`

## Global Constraints

- Android 7+ and arm64 only for MVP.
- Application id remains `com.termux` for the first release.
- No first-run `pkg install`; required packages are in the APK bootstrap.
- TOTP seed never appears in plaintext files, logs, intents or saved instance state.
- AD password is never persisted.
- No signing key, password, cookie, private key or TOTP seed enters git.
- Prefer Aliyun Maven and Termux mirrors for downloads in China while preserving upstream commit and checksum verification.

## Review Focus

- Existing official Termux installation must produce a clear signature-conflict warning in release documentation and onboarding copy.
- Invalid Base32, unsupported algorithm and malformed `otpauth://` input must be rejected without persistence.
- Process death during enrollment must not restore a password or seed from a Bundle.
- Boot recovery with incomplete onboarding must not start the tunnel.
- Runtime manifest/package mismatch must fail provisioning before any partial configuration is written.

---

### Task 1: Product shell and onboarding state

**Files:**
- Create: `app/src/main/java/com/termux/app/mobile/OnboardingState.java`
- Create: `app/src/main/java/com/termux/app/mobile/OnboardingStateRepository.java`
- Create: `app/src/main/java/com/termux/app/mobile/MobileRelayActivity.java`
- Create: `app/src/main/res/layout/activity_mobile_relay.xml`
- Modify: `app/src/main/AndroidManifest.xml`
- Modify: `app/src/main/res/values/strings.xml`
- Test: `app/src/test/java/com/termux/app/mobile/OnboardingStateRepositoryTest.java`

**Interfaces:**
- Produces: `OnboardingStateRepository.load(): OnboardingState`, `save(OnboardingState): void`, `isComplete(): boolean`.

- [ ] Write repository tests for fresh, partially configured and complete states, including corrupt preference values.
- [ ] Run `./gradlew :app:testDebugUnitTest --tests '*OnboardingStateRepositoryTest'` and confirm the missing classes fail the tests.
- [ ] Implement the state classes and launcher activity with setup, status and advanced-terminal actions.
- [ ] Re-run the focused tests and commit.

### Task 2: TOTP parser, generator and encrypted secret store

**Files:**
- Create: `app/src/main/java/com/termux/app/mobile/totp/TotpConfiguration.java`
- Create: `app/src/main/java/com/termux/app/mobile/totp/TotpParser.java`
- Create: `app/src/main/java/com/termux/app/mobile/totp/TotpGenerator.java`
- Create: `app/src/main/java/com/termux/app/mobile/totp/TotpSecretStore.java`
- Create: `app/src/main/java/com/termux/app/mobile/totp/AndroidKeystoreTotpSecretStore.java`
- Test: `app/src/test/java/com/termux/app/mobile/totp/TotpParserTest.java`
- Test: `app/src/test/java/com/termux/app/mobile/totp/TotpGeneratorTest.java`

**Interfaces:**
- Produces: `TotpParser.parse(String): TotpConfiguration`, `TotpGenerator.generate(TotpConfiguration, long): String`, `TotpSecretStore.put/get/delete`.

- [ ] Write parser tests for Base32 and `otpauth://`, plus invalid secret, digits, period and algorithm cases.
- [ ] Write RFC 6238 SHA-1/SHA-256/SHA-512 vector tests and run them red.
- [ ] Implement minimal parser and generator, then run focused and app suites green.
- [ ] Implement AES/GCM Android Keystore storage with injectable crypto boundary and tests that assert plaintext is not stored.
- [ ] Commit.

### Task 3: Company TOTP enrollment

**Files:**
- Create: `app/src/main/java/com/termux/app/mobile/enrollment/DashboardApi.java`
- Create: `app/src/main/java/com/termux/app/mobile/enrollment/EnrollmentResult.java`
- Create: `app/src/main/java/com/termux/app/mobile/enrollment/EnrollmentUrlPolicy.java`
- Create: `app/src/main/java/com/termux/app/mobile/enrollment/TotpEnrollmentActivity.java`
- Create: `app/src/main/res/layout/activity_totp_enrollment.xml`
- Test: `app/src/test/java/com/termux/app/mobile/enrollment/EnrollmentUrlPolicyTest.java`
- Test: `app/src/test/java/com/termux/app/mobile/enrollment/DashboardResponseParserTest.java`

**Interfaces:**
- Consumes: `TotpParser`, `TotpSecretStore`.
- Produces: `DashboardApi.beginEnrollment(account, password)`, restricted WebView enrollment and `EnrollmentResult`.

- [ ] Test allowed Dashboard/biliapi/WeCom hosts and rejection of lookalike or non-HTTPS URLs.
- [ ] Test parsing of key/login/seed responses and safe errors; run red.
- [ ] Implement API-first enrollment matching the existing `bili-totp` endpoint contract.
- [ ] Implement WebView reset/confirmation fallback with no password/seed Bundle persistence.
- [ ] Store successful enrollment in Keystore and clear sensitive references.
- [ ] Run tests and commit.

### Task 4: Runtime manifest, scripts and boot lifecycle

**Files:**
- Create: `app/src/main/assets/mobile-relay/runtime-manifest.json`
- Create: `app/src/main/assets/mobile-relay/bin/phone-tunnel`
- Create: `app/src/main/assets/mobile-relay/bin/relay-proxy`
- Create: `app/src/main/java/com/termux/app/mobile/runtime/RuntimeManifest.java`
- Create: `app/src/main/java/com/termux/app/mobile/runtime/RuntimeProvisioner.java`
- Create: `app/src/main/java/com/termux/app/mobile/runtime/MobileRelayBootReceiver.java`
- Modify: `app/src/main/AndroidManifest.xml`
- Test: `app/src/test/java/com/termux/app/mobile/runtime/RuntimeManifestTest.java`
- Test: `app/src/test/java/com/termux/app/mobile/runtime/RuntimeProvisionerTest.java`

**Interfaces:**
- Consumes: completed `OnboardingState` and current OTP command bridge.
- Produces: idempotent `provision()`, `start()`, `stop()`, `status()` and boot recovery.

- [ ] Test manifest validation, checksum mismatch, idempotent provisioning and incomplete-onboarding boot behavior; run red.
- [ ] Implement atomic asset installation and permissions.
- [ ] Port the verified tunnel behavior with parameters rather than personal literals.
- [ ] Add boot receiver and status rendering, run tests and commit.

### Task 5: Dependency-complete bootstrap and APK build

**Files:**
- Create: `scripts/build-mobile-relay-bootstrap.sh`
- Create: `.github/workflows/build-apk.yml`
- Modify: `app/build.gradle`
- Modify: `README.md`
- Create: `docs/upstream-sync.md`

**Interfaces:**
- Produces: pinned arm64 bootstrap containing `openssh autossh tmux expect python coreutils util-linux procps` and mobile-relay assets; produces debug/release APK artifacts.

- [ ] Add a bootstrap manifest test that asserts every required binary exists in the archive.
- [ ] Implement a pinned `termux-packages` bootstrap build using the official build scripts.
- [ ] Restrict APK output to arm64 and make Gradle consume the generated bootstrap with SHA-256 verification.
- [ ] Add CI, license/source notices and internal signing instructions.
- [ ] Run unit tests, lint, `assembleDebug`, inspect the APK contents, and commit.

### Task 6: Publish

**Files:**
- Modify: git remotes only.

**Interfaces:**
- Produces: a `hustwujing/mobile-relay` GitHub repository with upstream remote documented and branch pushed.

- [ ] Create the GitHub repository using available authenticated GitHub access.
- [ ] Push the implementation branch and default branch as appropriate.
- [ ] Verify the remote commit, Actions run visibility and repository URL.
