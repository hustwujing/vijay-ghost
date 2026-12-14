# JDK 17 Build Toolchain Design

## Intent

Allow developers and CI to invoke the project while their system-default Java is newer (including JDK 27), while keeping the supported Mobile Relay build and Robolectric test runtime on JDK 17.

## Goals

- Make the repository select JDK 17 for the Gradle Daemon, compilation, and unit tests.
- Keep Java source and target compatibility at Java 8 for Android 7 support.
- Produce the same APK and preserve all existing application behavior.
- Fail clearly when no matching JDK can be resolved.

## Non-goals

- Native JDK 27 execution of Robolectric tests.
- Upgrading Gradle, Android Gradle Plugin, Robolectric, ASM, or application dependencies.
- Changing Android API support or application code.

## Approaches

1. **Repository-selected JDK 17 (selected):** check in Gradle Daemon JVM criteria and Java toolchain declarations. This isolates the build from the shell's default Java with the smallest dependency risk.
2. **Native JDK 27 toolchain:** upgrade Gradle, AGP, and Robolectric together. This is a larger migration and is intentionally deferred.
3. **Force a newer ASM under Robolectric 4.10:** small but unsupported as a complete compatibility solution, so rejected.

## Design

- Add `gradle/gradle-daemon-jvm.properties` with `toolchainVersion=17`, generated in the format Gradle expects and committed to the repository.
- Declare a Java 17 toolchain in every Android module so compilation and unit-test tasks do not inherit the launcher JVM.
- Retain all existing `sourceCompatibility` and `targetCompatibility` values at `JavaVersion.VERSION_1_8`.
- Verify from the machine's default JDK 27 that Gradle reports a JDK 17 Daemon and the previously failing Robolectric test passes, then run the complete unit-test, lint, APK, and shell verification suites.

