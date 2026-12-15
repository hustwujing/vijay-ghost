# Enrollment Reset Return Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Let the user retry Dashboard enrollment after the second WeCom QR flow returns to the trusted Dashboard login page, and reopen enrollment from the completed-state reconfigure action.

**Architecture:** Extend the pure `EnrollmentWebFlow` state machine with one narrow transition. The UI already maps `READY_TO_RETRY` to an enabled retry button, and the Dashboard API remains responsible for proving success and supplying the seed.

**Tech Stack:** Java, JUnit 4, Android WebView, Gradle.

**Spec:** `docs/superpowers/specs/2026-12-14-enrollment-reset-return-design.md`

## Global Constraints

- Do not treat navigation as a successful enrollment or persist a seed.
- Do not relax `EnrollmentUrlPolicy` or accept lookalike hosts.
- Do not log credentials, cookies, callback values, or TOTP data.
- Preserve existing login, reset callback, and explicit-success transitions.

## Review Focus

- Initial Dashboard login page must still return `WAIT` before reset starts.
- Returning to the exact Dashboard login page after reset starts must return `READY_TO_RETRY` once.
- A lookalike Dashboard hostname after reset must remain `WAIT`.
- API retry, not the WebView transition, must remain the only path that saves enrollment.
- The rebuilt APK must expose the enabled retry action on the emulator without crashes or ANRs.
- A completed-state reconfigure click must open enrollment without deleting the current working TOTP secret.
- First-time success must close enrollment and leave a `RELAY` state that triggers runtime provisioning on the main screen.
- Reconfiguration success must close enrollment and preserve the previous `COMPLETE` runtime state.

---

### Task 1: Handle Dashboard Login Return After Reset

**Files:**
- Modify: `app/src/main/java/com/termux/app/mobile/enrollment/EnrollmentWebFlow.java`
- Modify: `app/src/test/java/com/termux/app/mobile/enrollment/EnrollmentWebFlowTest.java`

**Interfaces:**
- Consumes: `resetOpened` state and the current WebView URL passed to `EnrollmentWebFlow.onPage(String, String)`.
- Produces: `EnrollmentWebFlow.Action.READY_TO_RETRY` for the exact trusted login-page return after reset.

- [x] **Step 1: Add the failing navigation regression test**

Add `allowsApiRetryWhenResetReturnsToDashboardLogin`. Mark reset opened, pass `https://dashboard-mng.bilibili.co/login.html`, and assert `READY_TO_RETRY`; also assert a second call returns `WAIT`.

- [x] **Step 2: Run the focused test and verify RED**

Run: `./gradlew --no-daemon :app:testDebugUnitTest --tests 'com.termux.app.mobile.enrollment.EnrollmentWebFlowTest.allowsApiRetryWhenResetReturnsToDashboardLogin'`

Expected: FAIL because the current state machine returns `WAIT`.

- [x] **Step 3: Implement the narrow state transition**

Add an exact HTTPS Dashboard login-page predicate. When `resetOpened` is true and this predicate matches, set `confirmationReceived` and return `READY_TO_RETRY`. Do not change URL policy or persistence.

- [x] **Step 4: Run focused and full verification**

Run the focused test, `:app:testDebugUnitTest`, `:app:lintDebug`, `:app:assembleDebug`, runtime shell syntax checks, and all five shell suites.

Expected: all tests and shell suites pass; lint and APK assembly succeed.

- [x] **Step 5: Install and verify on the emulator**

Install the rebuilt APK with `adb install -r`, relaunch enrollment, and verify no crash or ANR. The full live path requires the user to re-enter credentials and scan both QR codes; after the second return the retry button must be enabled.

### Task 2: Open Enrollment From Completed Reconfiguration

**Files:**
- Modify: `app/src/main/java/com/termux/app/mobile/MobileRelayActivity.java`
- Modify: `app/src/test/java/com/termux/app/mobile/MobileRelayActivityTest.java`

**Interfaces:**
- Consumes: `OnboardingState.isComplete()` and the existing setup-button click handler.
- Produces: an explicit `TotpEnrollmentActivity` launch for complete state while retaining runtime configuration for intermediate state.

- [x] **Step 1: Add a failing activity test**

Persist a complete onboarding state, launch `MobileRelayActivity`, click the setup button, and assert the next started activity is `TotpEnrollmentActivity`.

- [x] **Step 2: Run the focused test and verify RED**

Expected: FAIL because the current handler invokes runtime configuration instead of starting enrollment.

- [x] **Step 3: Implement the complete-state branch**

Open enrollment when TOTP is missing or `state.isComplete()` is true. Preserve the existing runtime-configuration behavior for TOTP-configured incomplete states.

- [x] **Step 4: Run focused and full verification**

Run the focused activity test, all unit tests, lint, APK assembly, shell suites, and emulator acceptance. Confirm “重新配置” opens the registration form and no crash or ANR is logged.

- [x] **Step 5: Commit both enrollment fixes**

Commit the implementation, tests, design, and plan with message `fix: resume enrollment configuration flow`.

### Task 3: Return Immediately After Enrollment Success

**Files:**
- Modify: `app/src/main/java/com/termux/app/mobile/enrollment/TotpEnrollmentActivity.java`
- Create: `app/src/test/java/com/termux/app/mobile/enrollment/TotpEnrollmentActivityTest.java`
- Modify: `docs/superpowers/specs/2026-12-14-enrollment-reset-return-design.md`

**Interfaces:**
- Consumes: the previous `OnboardingState`, the newly parsed `TotpConfiguration`, and `MobileRelayActivity.onResume()` state refresh.
- Produces: a finishing `TotpEnrollmentActivity`; `RELAY` for first-time enrollment and preserved `COMPLETE` for successful reconfiguration.

- [x] **Step 1: Add failing activity completion tests**

Add Robolectric tests that inject an in-memory `TotpSecretStore`, invoke the successful enrollment path, and assert:

- first-time enrollment finishes and persists `Step.RELAY`, `totpConfigured=true`, `runtimeProvisioned=false`;
- completed reconfiguration finishes and persists `Step.COMPLETE`, `totpConfigured=true`, `runtimeProvisioned=true`.

- [x] **Step 2: Run the focused test and verify RED**

Run: `./gradlew --no-daemon :app:testDebugUnitTest --tests 'com.termux.app.mobile.enrollment.TotpEnrollmentActivityTest'`

Expected: FAIL because the current activity remains visible and always persists `Step.RELAY`.

- [x] **Step 3: Implement immediate completion**

In `saveEnrollment(String account, String otpauth)`, preserve `COMPLETE` only when the previous state is complete; otherwise persist `RELAY` with the previous runtime flag. After persistence, clear the password field and pending password, set `RESULT_OK`, and call `finish()` without rendering a success state.

- [x] **Step 4: Run focused and full verification**

Run the focused test, `:app:testDebugUnitTest`, `:app:lintDebug`, and `:app:assembleDebug`. Install the APK and verify first-time success returns directly to the main screen, completed reconfiguration returns directly to a complete main screen, and no crash or ANR is logged.

- [x] **Step 5: Commit the complete enrollment flow**

Commit all enrollment changes, tests, design, and plan with message `fix: resume enrollment configuration flow`.
