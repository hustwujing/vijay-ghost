# JDK 17 Build Toolchain Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Make Mobile Relay builds automatically use JDK 17 even when `./gradlew` is launched from a system-default JDK 27.

**Architecture:** Gradle Daemon JVM criteria select JDK 17 for the build process, and module-level Java toolchains select JDK 17 for compilation and unit tests. Existing Java 8 source/target compatibility remains unchanged for Android 7 support.

**Tech Stack:** Gradle 9.2.1, Android Gradle Plugin 8.13.2, Java toolchains, Groovy Gradle DSL.

**Spec:** `docs/superpowers/specs/2026-12-14-jdk17-build-toolchain-design.md`

## Global Constraints

- Do not upgrade Gradle, AGP, Robolectric, ASM, or application dependencies.
- Keep every module's Java source and target compatibility at Java 8.
- Do not change application or test behavior.
- The build must be invokable while the shell default is JDK 27.

## Review Focus

- A default JDK 27 must not become the Gradle Daemon or test-worker JVM.
- All four Android modules must use the same JDK 17 toolchain.
- Java 8 source and target compatibility must remain intact.
- A missing local JDK 17 must produce an actionable toolchain-resolution failure, not silently fall back to JDK 27.
- Android unit tests, lint, APK assembly, runtime checksums, and shell suites must remain green.

---

### Task 1: Pin the Repository Build Runtime

**Files:**
- Create: `gradle/gradle-daemon-jvm.properties`
- Modify: `app/build.gradle`
- Modify: `terminal-emulator/build.gradle`
- Modify: `terminal-view/build.gradle`
- Modify: `termux-shared/build.gradle`

**Interfaces:**
- Consumes: a locally installed JDK 17 discoverable by Gradle toolchain detection.
- Produces: a JDK 17 Gradle Daemon, Java compiler, and unit-test launcher regardless of the shell-default JDK.

- [x] **Step 1: Verify the current failure from default JDK 27**

Run: `./gradlew --no-daemon :app:testDebugUnitTest --tests 'com.termux.app.api.file.FileReceiverActivityTest.testIsSharedTextAnUrl' --stacktrace`

Expected: FAIL with `Unsupported class file major version 71`, proving the build inherited JDK 27.

- [x] **Step 2: Add Gradle Daemon JVM criteria for Java 17**

Generate or add `gradle/gradle-daemon-jvm.properties` with `toolchainVersion=17` and no machine-specific absolute paths.

- [x] **Step 3: Add Java 17 toolchains to every Android module**

Add a top-level `java { toolchain { languageVersion = JavaLanguageVersion.of(17) } }` block to all four module build files. Preserve their existing Java 8 `compileOptions` exactly.

- [x] **Step 4: Verify selection and the original regression from default JDK 27**

Run: `./gradlew --version` and the focused test from Step 1 without setting `JAVA_HOME`.

Expected: `Launcher JVM` may be 27, `Daemon JVM` resolves to JDK 17, and the focused test passes.

- [x] **Step 5: Run complete verification**

Run: `./gradlew --no-daemon :app:testDebugUnitTest :app:lintDebug :app:assembleDebug`, all runtime shell syntax checks, `scripts/test-bootstrap.sh`, `scripts/test-relay.sh`, `scripts/test-phone-tunnel.sh`, `scripts/test-connect-target.sh`, and `scripts/test-target-key-enroll.sh`.

Expected: 67 Android tests pass, lint and APK assembly succeed, bootstrap verification passes, and every shell suite prints `passed`.

- [x] **Step 6: Review the change**

Run: `git diff --check && git diff --stat && git status --short`

Expected: only the two planning documents and five build/toolchain configuration files are changed; no application code or generated artifacts are tracked.
