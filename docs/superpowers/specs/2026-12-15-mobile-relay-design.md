# Mobile Relay visual redesign

Approved direction: user chose Apple-inspired machine cards for a small machine collection, a visual green Relay tunnel indicator, and explicitly said “好，开始”. Configuration readiness must also be visible and distinct from tunnel health.

## Experience

- Home: large “连接” title, compact add/settings actions, account readiness, a visual phone-to-Relay status card, then one-column machine cards. Empty collection explains “添加第一台机器”. Each machine shows its name, type, host, edit action and one connect action.
- Settings: a separate navigable screen with grouped account/login, phone-access public keys and advanced terminal entries. Existing credentials and key workflows remain available.
- Enrollment: a clean account setup page with labeled rounded fields, explicit password-saving opt-in and one primary action. Preserve WebView confirmation and return-home behavior.
- Editors and public-key page use the same spacing, rounded surfaces, labeled fields and calm color palette.
- Terminal remains dark, with a compact tunnel indicator and a persistent keyboard toggle. Preserve actual terminal input, resizing and existing sessions.

## Visual language

Light neutral grouped background, white surfaces, blue primary actions, restrained borders, 20dp cards, 16dp fields, 24dp page gutters, 32sp home title, 20sp card titles, readable 14–16sp body text, 48dp touch targets. Custom vector icons instead of emoji. Android system typography and system dark mode. Green is exclusively verified connectivity; orange means a partial/failed check; grey is offline. Respect reduced/disabled animation and accessibility descriptions.

## State semantics

Configuration: unconfigured → prominent setup card; configured → small account checkmark and detailed settings summary. Never infer connectivity from configuration.

Tunnel: checking, offline, partial, healthy. Probe through the existing Relay master to its allocated loopback reverse port and verify the phone sshd host key. No credentials or TOTP are read by monitoring. A stale port file or master PID alone cannot produce healthy. Bounded foreground polling, stop in background, reset stale health on return. Details sheet offers refresh and displays the latest result/port. No automatic credential retries from a status poll.

Machine cards do not claim the target is connected merely because Relay is healthy. Reuse a matching live Termux session when reconnecting to the same shortcut; call the action “连接” unless live session knowledge is available.

## Alternatives and boundaries

Discussed dense Files-style lists vs larger device cards: user chose cards because there are few machines. Settings use grouped lists. Entirely dark utility UI was considered; calm light/dark system UI with a dark terminal is the chosen approach.

Use existing Java/XML/Material Components, Android API 24 minimum. No database migration, key replacement, new network service, or desktop key copying. No new shortcut deletion feature. Current branch and repository remain the implementation workspace, as in the existing development session.
