## Local privacy curtain

RED from desktop before implementation. `swiftc -parse-as-library TestPrivacyCurtain.swift -o /tmp/v5curtain-test` failed with missing CurtainState.

GREEN from desktop. Both release compiles and the synthetic tests passed. Existing deprecation warnings remain.

```sh
swiftc -parse-as-library PrivacyCurtain.swift TestPrivacyCurtain.swift -o .build/curtain-test && .build/curtain-test
for t in TestCaptureStartup TestSessions; do
  swiftc -parse-as-library Screen.swift TrustedPhone.swift ConnectionPassword.swift DesktopStatusProtocol.swift DesktopEnvironment.swift DesktopPowerLease.swift Sessions.swift DesktopLog*.swift DesktopSessionLog.swift "$t.swift" -o ".build/curtain-$t" && ".build/curtain-$t"
done
for arch in arm64 x86_64; do
  swiftc -D VG_RELEASE -target "$arch-apple-macos13.0" -parse-as-library $(ls *.swift | grep -v '^Test') -framework IOKit -o .build/curtain-$arch
done
export PATH=$HOME/.local/bin:$PATH UV_OFFLINE=1
for t in test_audio.py test_clipboard.py test_pacing.py test_status_bridge.py test_stats.py; do .build/freeze-x86_64/bin/python "$t"; done
for t in test_audio_browser.py test_clipboard_browser.py; do ../../../.gradle/dev-tools/bin/python "$t"; done
git diff --check
```

From desktop, `../../../.gradle/dev-tools/bin/python test_desktop.py` failed the launcher drag assertion on line 113. From worktree root, `PATH=$HOME/.local/bin:$PATH UV_OFFLINE=1 ../../.gradle/dev-tools/bin/python desktop/test_desktop.py` passed at 1280×720, 30 fps with the existing libvpx unused option warning. Cause of the first failure is unconfirmed.

Only the sole connected authenticated controller qualifies. Additional session sockets receive busy during activation and use. The Mac menu requires a mouse-up event with source PID zero and fresh owner authentication. Remote commands are dropped and any held drag released during confirmation and filter setup. Only the retained black panel's own ID and PID are matched. The floating controls remain visible in the video at bottom center. Reveal requires a local click. Either side can stop sharing. Black areas pass clicks through. Menu bar, Dock, system indicators, higher windows and other displays can remain visible. This is a visual aid with no security or lock guarantees.

Detach and rebuild synchronously call reset. Session resignation, sleep, Space and display notifications also reset. External lock, permission and stream failures rely on the existing one-second refresh and OS signal availability. A missing optional lock flag alone does not establish lock. An eight-second filter setup timeout restores input and leaves retry disabled until the OS request returns. Unsupported exclusion leaves the desktop visible and reports failure in the menu. The hidden panel stays retained for reuse with the same filter.

No live display capture, window presentation, authentication, installation or hardware tests. WindowServer event PID, hidden panel discovery, visual stacking and real SCK exclusion require on-device validation. Tests cover state transitions, stale completions, denied approval and exclusion, multi-viewer rejection, synthetic display rebuild, lock and detach.
