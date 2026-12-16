# Product completeness

User requests all previously proposed improvements: actionable connection diagnostics, physical reconnect scenarios, adaptive background guidance with common-brand settings links, reconnect countdown/retry/pause, remote tmux continuity, improved phone access view, terminal productivity, and secure backup/migration.

Implementation uses existing native Android UI and repositories. Independently owned modules: backup activity/crypto; terminal activity/preferences/remote SSH scripts; phone access/key UI/server logging; coordinator owns diagnostics, background settings routing and channel service controls. Shared entry points are integrated centrally. Preserve app identity, signer, current credentials and existing Termux sandbox.

Diagnostics distinguish missing runtime, offline network, VPN presence (presence is not proof of company routing), DNS/TCP reachability, authentication rejection, OTP rejection and reverse-path failure. Export only an allowlisted report, never terminal output/keys/OTP/passwords. Service exposes bounded status/retry metadata. Pause persists and disables background reconnection; resume is explicit. Immediate retry does not bypass an authentication rejection lockout.

Background guidance adapts to manufacturer and Android API. Include Huawei/Honor, Xiaomi/Redmi/POCO, Oppo/OnePlus/Realme, Vivo/iQOO, Samsung, and stock Android. Resolve OEM settings intents at runtime, with app-details fallback and actionable text. Show observable notification and battery-optimization state; never assert inaccessible OEM autostart state.

Terminal common commands insert without execution. Remote tmux is opt-in on ordinary SSH targets and falls back safely when absent; never treat Relay's bastion menu as a Unix command shell. Backup uses authenticated encryption and user passphrase; credentials/TOTP inclusion is explicit, off by default. Phone access recent events are bounded server authentication metadata, not command recording.

Verification: synthetic unit/shell tests, whole app test/lint/release, artifact verification and Huawei user-facing validation where USB permissions allow. Never silently toggle VPN, battery policy or security settings. If physical interruption testing requires user actions, state the unverified boundary clearly.
