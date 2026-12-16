# Product completeness acceptance — 0.2.2

## Delivered scope

- Connection diagnostics: network/VPN presence, bounded DNS and Relay TCP checks, actual pinned phone round trip, safe allowlisted reasons and copyable redacted report. Password rejection is distinct from missing credentials; persisted authentication blocks retain their account and reason.
- Persistent pause/resume, immediate retry and countdown; pause removes the reverse forward without deliberately terminating an outbound terminal. Paused diagnostics no longer retain a green phone result.
- Adaptive background guidance for Huawei/Honor, Xiaomi/Redmi/POCO, Oppo/OnePlus/Realme, Vivo/iQOO, Samsung and stock Android. Notification/battery observations use actual platform APIs; inaccessible OEM autostart state is explicitly manual. Routes require enabled exported components and granted component permission; no generic resolver is launched.
- Remote tmux opt-in for verified ordinary Linux/macOS SSH targets. Stable target-specific session names, safe missing-tmux fallback, no remote installs and no commands sent blindly to the Relay bastion menu.
- Terminal font, custom modifier/shortcut row, command insertion without execution, existing session drawer access.
- Phone access: verified current port, username/Relay metadata, authorized-device management and bounded accepted-publickey access records. Full instructions and logs are disclosed on demand. Return navigation is on the left.
- `myphone` installers for macOS/Linux and Windows PowerShell, selected once with matching public-key helper. Dedicated key pairs, pinned phone SSH host key, no password/TOTP embedded. Failed connection offers a bounded interactive port update, atomically saved for later runs. Existing files are not overwritten unless marked as managed. Success/failure copying is explicitly acknowledged.
- Public-key preparation commands detect and verify existing pairs or create a dedicated pair without overwriting existing keys. Only public material is output.
- SAF encrypted backup/import of machine cards and terminal settings, optional AD/TOTP opt-in, AES-GCM and bounded PBKDF2-SHA256 with API24/25 same-algorithm fallback. Full schema validation precedes writes; account switches serialize with Relay work and close old account's master. Device private keys are excluded.
- Target failure diagnostic follows the same Relay proxy route with target authentication disabled. Refused port includes Mac Remote Login instructions; timeout/routing/refused/auth errors are not all mislabeled as a wrong password.

## Local verification

- 180 application unit tests pass; release lint/build pass.
- Shell suites cover key authorization, target routing/remote tmux, managed listener reuse/errors and inherited-pipe regression. The start command returns while its detached listener remains alive.
- POSIX `myphone` installer executed in isolated synthetic HOME; PTY tests cover stale port, invalid input, cancellation, next-run reuse, unchanged pinned key and refusing unmanaged files.
- Official portable PowerShell 7.7.1 on macOS ran generated-script parser, synthetic installer/runtime and PTY recovery tests. The download checksum was checked against the official release. Windows-specific ACL/User PATH/cmd.exe and native PS5.1 were not executed on Windows.
- PBKDF2 fallback matches published vectors and JCE for Unicode and HMAC key-length boundaries. Real encrypted payload tamper/wrong-password/schema/merge tests pass.
- Settings routing tests reproduce a protected OEM activity and verify explicit accessible fallback; non-exported settings are excluded.
- Runtime asset hashes and embedded native bootstrap verified; Release signing certificate remains unchanged.

## Huawei observations

On Huawei ADY-AL00/API31, 0.2.0 and 0.2.1 installed over the preceding versions while preserving account and two machine cards. Home auto-connected and phone access displayed a verified current port. 0.2.1 phone-access and diagnostic layout were inspected on-screen, including left return, folded secondary content and semantic status cards.

Pause stopped RelayTunnelService; resume started a new foreground service and the connection returned to green. This tests explicit channel removal/recreation, not a Wi-Fi/cellular handover or VPN black-hole scenario.

Huawei's implicit startup-manager action produced an unusable resolver because both returned components require `com.huawei.permission.external_app_settings.USE_COMPONENT`. Neither was accessible. The 0.2.2 router filters these and falls back to app details; direct application-details launch succeeded on this device. No power policy was silently changed.

Final 0.2.2 (version code 8) was installed on Huawei and the same in-app button was exercised: window manager confirmed `com.android.settings/.applications.InstalledAppDetails`, not the prior resolver. Final diagnosis showed network, VPN presence, DNS and TCP checks passing, with persisted `password_rejected` authentication block. User was instructed to update credentials in-app; no repeated automated credential attempts were made. Final Relay authentication is therefore awaiting that user update, despite earlier 0.2.1 auto-connect/pause/resume success.

The reported Mac at `10.23.146.33:22` returned `Connection refused` from the developer Mac. This establishes refusal from that vantage, not direct observation of the Mac's listener or proof of Relay route reachability. App guidance uses the actual proxy route and states uncertainty. Mac instructions: System Settings → General → Sharing → Remote Login, allow the intended account.

## Remaining verification boundaries

- Windows native ACL/cmd/PS5.1 and OEM settings on brands other than Huawei need those devices.
- Encrypted restore spans separate repositories and is not an all-or-nothing transaction on storage/Keystore failure; errors explicitly allow idempotent retry.
- Actual remote tmux continuity uses synthetic SSH coverage; no arbitrary remote installation or user workload was started.
- Battery restrictions/force-stop cannot be overridden. Wi-Fi/cellular handover and VPN interruption were not toggled on the user's behalf.
- User-side `myphone` public-key authorization and full login require the selected computer's own Relay authentication; no secret-bearing credentials were printed or inserted for testing.

Reference for Mac setup: https://support.apple.com/guide/mac-help/allow-a-remote-computer-to-access-your-mac-mchlp1066/mac
Huawei guidance: https://consumer.huawei.com/cn/support/content/zh-cn00428704/
Samsung settings guidance: https://developer.samsung.com/mobile/app-management.html
