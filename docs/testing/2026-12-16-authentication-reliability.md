# Authentication reliability — 0.2.3

The prior dialogue mapped generic `Permission denied` before OTP to password rejection, and the controller deleted saved credentials. A synthetic rejection before any password prompt reproduced exit 77. The new flow distinguishes generic auth denial (80), explicit password rejection (77), explicit OTP rejection (78), missing credential (81), unavailable OTP provider (82), transport error and timeout. Failures preserve saved passwords and suspend automated auth as appropriate.

App manual and service flows share the connection lock and block gate. Existing masters are reused for ordinary connections. A blocked service may repair a reverse channel using an existing master without resubmitting credentials, but reverse failure alone no longer invalidates a responsive master. New SSH masters retain ServerAlive probes.

Challenge-time OTP uses a private process stdin/stdout protocol. The Expect script emits only fixed stage labels and an OTP request; Java generates the current code from the active account's Keystore configuration on request. Raw SSH transcript, password, OTP and seed are not retained. The last sequence contains only allowlisted stage codes and timestamps. An explicit UI action always uses a separate verification socket, closes it afterwards, and does not replace or stop existing terminal connections.

The UI shows event-driven nodes: password prompt, password submitted, OTP prompt, current OTP submitted, authenticated. Only observed steps are green. Public-key authentication can skip prompts; skipped nodes are not fabricated as complete.

## Controlled Huawei/Termux comparison

The standalone `herdr-gpu` delegates to `gpu --tty /root/.local/bin/herdr`. `gpu` ensures a Relay master and then SSH-proxies to the target; the app's bastion shortcut instead enters Relay's menu and sends `s <host>` as previously requested by the user. These outbound routes intentionally remain distinct.

A fresh Termux control socket was tested without borrowing its existing master. The shell environment must match Termux's `.bashrc`, including `BILI_TOTP_ACCOUNT=wujing03`; initial diagnostic invocations without it did not establish a master despite the wrapper exiting zero. With the correct account environment, the original script completed real password and OTP authentication and a new master responded to `-O check`.

The new App Expect script, run with the same Termux credential/OTP providers and a separate temporary socket, also completed all stages and created a fresh verified master. Each temporary master was closed; the user's original master and files were not modified. Credential values and raw SSH output were never printed. This validates dialogue compatibility with known-good providers, not equality with the App's separate encrypted credential store.

## Verification

- 187 app tests pass, including credential preservation, shared block gates, on-demand OTP subprocess exchange, separate verification socket, stage allowlisting and truthful UI nodes.
- Eight real Expect tests pass, covering generic/explicit rejection, repeated prompts, dynamic stdin OTP, public-key success, timeouts and suppression even when the stand-in SSH echoes synthetic credentials.
- Independent review found missing manual block persistence and working-master invalidation; both were fixed. The master-preservation regression failed before its fix and passed afterwards.
- Historical password-rejection blocks from older versions are reclassified as generic auth rejection; they do not automatically trigger another login attempt.

0.2.3 installed on Huawei; the user explicitly ran the independent verification and reported all authentication nodes passed. Foreground service presence was observed afterwards. This is evidence of fresh App-side success, in addition to the isolated Termux comparisons. An older version may already have deleted a saved password; no other application's private credential file was imported into the App.

## 0.2.4 follow-up

The user observed diagnosis cards retaining the earlier warning after pause/resume recovered. A lifecycle regression reproduced that a service transition to CONNECTED did not update the visible card. The page now rechecks on service transitions and every 15 seconds while foreground, without repeatedly flashing the cards into checking state.

The user then cancelled the myphone installer feature. Both installer generators and their tests were removed from the App/repository; existing user-installed computer scripts were not removed. The phone page now has three adjacent guided steps: prepare public key, authorize computer, copy SSH login command. macOS/Linux and PowerShell public-key commands remain, with TTY-aware green/blue/yellow/cyan summaries and a plain-text public-key line. A dedicated-key checkbox adds the correct system-specific `-i` path when the preparation command generated a non-default key. The page documents company VPN, Relay authentication versus phone public-key authentication, changing ports and key authorization.

Final 0.2.4 verification: 192 app tests pass, release lint/build pass, signed APK installed on Huawei (version code 10). Actual phone view showed three-step manual instructions and the existing authorized device. In the same diagnostic screen, pause removed the foreground maintenance service; resume restarted it. After an 18-second wait, the phone round-trip card was green without leaving the screen or pressing Check. Screenshot and service inspection confirmed recovery. Existing installed computer-side clients were untouched.
