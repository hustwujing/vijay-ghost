# Target SSH Key Enrollment Design

**2026-12-15 extension:** Ordinary SSH targets now support Linux and macOS (`Darwin`) with the same consent, verification and rollback rules below. Darwin address checks use `ifconfig` and `dscacheutil`. Company bastions use the separate Relay menu route and never enter this key-enrollment flow; see [Connection Modes](2026-12-15-connection-modes-design.md).

## Intent

Make a new phone easy to use after company TOTP enrollment. The first time a user connects to a non-Relay Linux target, the user enters that target account's password. After authentication, the APK asks for explicit consent to authorize this phone's public key. Later connections use the phone key without asking for the target password.

Relay authentication remains unchanged: company account, password, TOTP, and a reusable Relay control connection. The APK must never install its device key on `relay.bilibili.co`.

## Goals

- Generate one revocable ED25519 identity per APK installation/device.
- Never upload, display, or copy the private key.
- Never persist a target password; the user types it directly into OpenSSH's terminal prompt.
- Install the public key only after successful target authentication and explicit consent.
- Support normal Linux users and `root` without hard-coded home paths.
- Preserve existing `authorized_keys` content and avoid duplicate entries.
- Verify that a fresh key-only connection works before reporting enrollment success.
- Keep current Relay routing and dynamic phone-port behavior intact.

## Non-goals

- Installing a key on the Relay host.
- Windows OpenSSH, network appliances, Kubernetes exec, or proprietary bastion protocols in the first version.
- Centrally distributing keys to fleets of servers.
- Copying the Mac's existing private key onto the phone.

## Approaches Considered

### 1. Enroll through the authenticated SSH connection — selected

Open a reusable target SSH control connection with the user's password, ask for consent locally, and use that same authenticated connection to append the phone public key. This keeps the password inside OpenSSH, requires no server component, provides precise failure messages, and avoids a second password prompt.

### 2. Bundle `ssh-copy-id`

This is smaller initially but is difficult to control as a user-facing workflow, gives weaker machine-type/error handling, and does not naturally provide verification and rollback semantics.

### 3. Server-side key enrollment service

This offers centralized policy and auditing but requires a privileged company service, host inventory integration, and a separate authorization model. It remains a possible later evolution.

## User Flow

1. The user completes TOTP enrollment and creates/selects a target shortcut.
2. On connect, the APK ensures a device ED25519 key exists and stages its private portion for the SSH process.
3. The existing flow authenticates Relay and establishes the dynamic reverse forward.
4. The target flow first probes key authentication in batch mode.
5. If the key already works, the APK opens the target shell immediately.
6. Otherwise OpenSSH asks the user for the target account password and creates a target control master.
7. After authentication, the terminal asks: `是否为本手机启用免密登录？[Y/n]`.
8. On approval, a multiplexed command detects Linux and installs the public key in the authenticated account's `$HOME/.ssh/authorized_keys`.
9. While the password-authenticated target control master remains available for recovery, a fresh batch-mode key login explicitly disables multiplexing (`ControlMaster=no`, `ControlPath=none`). This proves that the key itself works rather than accidentally reusing password authentication.
10. Success closes the password-authenticated master, establishes a key-authenticated target master, deletes the staged plaintext private key, opens the shell through that master, and reports that future connections are passwordless. Decline, unsupported systems, and verification failure delete the staged private key before opening the shell through the password master.
11. If the user declines, the current password-authenticated connection opens a shell and no remote file is changed.

The password is never captured by Android code, written to a file, or stored in preferences.

## Device Key Storage

- Java generates the ED25519 key using bundled `ssh-keygen` on first use.
- The private key is encrypted with a dedicated AES-GCM key held in Android Keystore and stored only as ciphertext in app-private preferences.
- The public key is stored in app-private runtime state and may be displayed/copied.
- Immediately before connecting, Java decrypts the private key into an owner-only (`0600`) ephemeral runtime file.
- `connect-target` deletes the plaintext file as soon as either a key-authenticated or password-authenticated target master can carry the interactive shell. An `EXIT`/signal trap is a fallback. App startup and the next connection also remove stale plaintext before staging a new copy.
- Android backup remains disabled (`android:allowBackup="false"`).
- TOTP and SSH key material use different Keystore aliases.
- If ciphertext, the Keystore alias, or the key format is invalid, the app fails closed and offers an explicit “reset this phone key” confirmation. It never silently generates a replacement, because that would orphan previously authorized public keys without telling the user.

This design uses a temporary OpenSSH-compatible file because stock OpenSSH cannot directly sign with an Android Keystore key. A future SSH-agent bridge could remove that temporary file entirely.

## Linux Public-Key Installation

The remote command runs under the already-authenticated target account and uses `$HOME`; therefore it naturally resolves `/root` for root and the correct home directory for ordinary users.

It performs the equivalent of:

```sh
umask 077
mkdir -p "$HOME/.ssh"
chmod 700 "$HOME/.ssh"
touch "$HOME/.ssh/authorized_keys"
grep -qxF "$PHONE_PUBLIC_KEY" "$HOME/.ssh/authorized_keys" ||
  printf '%s\n' "$PHONE_PUBLIC_KEY" >>"$HOME/.ssh/authorized_keys"
chmod 600 "$HOME/.ssh/authorized_keys"
```

The generated public key is strictly validated before use. The command must not replace `authorized_keys`, follow an unsafe non-regular target, or modify unrelated lines. Repeated enrollment is idempotent.

## Relay and Target Control Connections

- Relay keeps its existing control path and TOTP/password behavior.
- Each shortcut gets an immutable config/state path derived from its validated shortcut ID, rather than sharing the mutable global target config. Target uses a separate control path derived from that same ID, not user-provided shell text.
- A stale target control socket is removed only when it is a Unix socket and `ssh -O check target` fails.
- Target controls are short-lived for enrollment. Key verification keeps the password master available for rollback but explicitly bypasses its socket.
- Relay exclusion first compares normalized hostnames, then resolves both the target and `relay.bilibili.co` and skips enrollment if their current A/AAAA address sets intersect. Failure to perform this safety check disables automatic key installation while leaving password login available.
- A per-shortcut lock rejects concurrent enrollment attempts for the same target. Different shortcuts may connect concurrently because their configs and control paths are separate. Once enrollment has completed, ordinary key-authenticated sessions do not hold the enrollment lock.

## Code Changes

- Add a Keystore-backed device SSH key store and key lifecycle manager under `app/mobile/sshkey/`.
- Stage the key in `MobileRelayActivity.launchConnection()` before opening `TermuxActivity`.
- Generate per-shortcut SSH configuration with a dedicated target identity and target control path.
- Add a runtime `target-key-enroll` script and update `connect-target` to probe, authenticate, ask consent, install, verify, and clean up.
- Add localized status/error strings. Shortcut data does not need an `authorized` flag: each connection probes the target, so server-side revocation is detected automatically.
- Update the runtime manifest and packaged dependency checks.

## Failure and Recovery

- Relay failure: unchanged; no target operation occurs.
- Target password failure: report authentication failure; no key is installed.
- Unsupported OS: keep the password session available and explain that automatic enrollment currently supports Linux only.
- Unsafe `$HOME/.ssh/authorized_keys` type or permissions: refuse to modify it and keep password login available.
- Installation succeeds but verification fails: do not claim success. The exact generated key line is removed through the still-valid password control connection only if this run added it; pre-existing lines are never removed. The user may continue through that password-authenticated connection.
- Process death: stale decrypted private-key files are deleted on next app start/connect; stale control sockets are health-checked before removal.
- Keystore loss or corrupt ciphertext: block key use and offer an explicit reset confirmation. App reinstall naturally creates a new identity. Previously installed public keys remain harmless but should be removable by an administrator or future key-management UI.

## Testing and Acceptance

- JVM tests for encrypted key persistence, first-use generation, staging permissions abstraction, and corrupt ciphertext behavior.
- Shell tests with fake SSH for key-already-authorized, password bootstrap, decline, idempotent install, unsupported OS, Relay alias/address exclusion, unsafe file, failed verification and rollback, cleanup, locking, and stale control sockets.
- Runtime manifest checksum and shell syntax checks.
- Existing unit tests, lint, and APK assembly.
- Emulator end-to-end against a disposable Linux account:
  - first connection asks for password and consent;
  - public key is appended once;
  - second connection does not ask for the target password;
  - Relay still uses TOTP and the phone reverse-forward port remains valid.

## Later Extensions

- Windows OpenSSH paths and ACL handling.
- A screen that shows/copies the phone's target public key and rotates/revokes the device key.
- Central inventory-backed enrollment and audit events.
- Android-Keystore SSH-agent bridge with no transient private-key file.
