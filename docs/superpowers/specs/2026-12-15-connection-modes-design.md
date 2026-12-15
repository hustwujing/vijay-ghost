# Mobile Relay Connection Modes Design

## Intent

Make one tap enter a selected company bastion by authenticating Relay with the onboarding account, saved password and generated TOTP, then driving the Relay menu command `s <machine>`. Preserve a separate ordinary Linux/macOS flow that uses a target account and one-time password bootstrap before device-key login.

## Connection Types

Each shortcut has an explicit type:

- `BASTION`: stores a display name and validated company machine name. It never stores or asks for a target account or target password. After Relay authentication, an interactive Relay session sends the fixed command `s <machine>` and hands the terminal to the user.
- `SSH`: stores a display name, host and target account. It uses the existing Relay proxy, tries the phone device key, and on first use asks for the target password before installing the device key. Automatic key enrollment supports both `Linux` and `Darwin`.

Existing shortcuts without a type migrate to `SSH`.

## Relay Credential Lifecycle

The Dashboard enrollment password and Relay password are the same AD credential. Enrollment offers an explicit “在本机安全保存登录密码” checkbox. When selected, the password is encrypted with a dedicated Android Keystore AES-GCM key; only ciphertext is stored in app-private preferences.

Before opening a terminal, Android writes a fresh TOTP window and asks a background `RelayAuthenticator` to establish or verify the reusable Relay control master. The authenticator passes the password to the existing `relay` script through process stdin; no plaintext password is written to disk, placed in an Intent, or logged.

If the control master is already alive, no password is read. An explicit password rejection deletes the saved password and opens an AD password dialog with a save checkbox. Network failures and ambiguous failures after OTP preserve the password. A newly entered password is persisted only after Relay authentication succeeds. Manual updates use a temporary, separate control socket so an existing connection cannot falsely validate a replacement. The main screen also exposes update/delete credential actions and account re-enrollment.

The pending connection result survives Activity recreation and is delivered once to the resumed screen. No password is kept in the retained UI state or Android view-state bundle.

## Bastion Execution

Relay forces an interactive company menu and ignores ordinary remote commands. A new `connect-bastion` script therefore opens `ssh -tt relay`, waits for the stable Relay welcome/menu marker, sends `s <machine>`, and then enters `interact`. The machine name is validated in Java and shell with `[A-Za-z0-9][A-Za-z0-9._-]{0,127}`. Users cannot supply an arbitrary shell command.

Bastion mode never runs `target-key-enroll`, never creates a target SSH config and never installs the phone key on the bastion.

## Ordinary Linux And macOS

Ordinary SSH mode retains per-shortcut target config, password bootstrap, explicit consent, device-key installation and fresh key-only verification. Remote authorization accepts only `Linux` and `Darwin`; both use `$HOME/.ssh/authorized_keys`, preserve unrelated lines, reject unsafe symlinks/non-regular files and retain rollback behavior.

The target password remains terminal-only and is never stored by Android.

## Terminal UX

Mobile Relay launches mark terminal sessions with a `show keyboard` Intent flag. After the requested session becomes current, `TermuxActivity` focuses `TerminalView` and posts `KeyboardUtils.showSoftKeyboard()`. A persistent bottom button toggles the keyboard, including in tmux. An existing singleTask terminal accepts new connection intents. Advanced Terminal launches retain upstream behavior.

## Failure Behavior

- Relay credential missing or rejected: stay on the main activity, prompt for the AD password, and retry without opening a terminal.
- Bastion menu marker missing or `s` returns: show a stable terminal diagnostic without falling back to target password authentication.
- Ordinary target password rejected: keep the existing target-authentication failure; do not invalidate the Relay credential.
- Keystore credential cannot be decrypted: delete the unusable ciphertext and prompt for a replacement.
- Any credential, TOTP, cookie, private key or session secret remains absent from logs.

## Out Of Scope

- Automatically executing a second `s` command after entering the selected bastion.
- Importing or sharing a desktop private key.
- Arbitrary Relay menu commands other than the fixed physical-server command `s`.
- Server-side changes to Relay, Dashboard or bastion infrastructure.
