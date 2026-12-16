# Authentication reliability

Approved: stop deleting credentials on failed authentication; distinguish explicit password/OTP rejection from generic auth denial; retain allowlisted stages only; request current TOTP at the actual challenge; expose an isolated fresh-login test without interrupting existing sessions; align default SSH auth order with standalone Termux while keeping sandboxes separate.

- [x] Regression tests for preserved credentials and exact failure categories.
- [x] Shared Expect dialogue emits only fixed stage codes and requests TOTP over private stdin/stdout; Java responds with freshly generated codes, never stores the seed in runtime files.
- [x] Separate temporary control socket for explicit fresh verification, always cleaned up; saved credentials remain unchanged; generic denial pauses background auth.
- [x] In-app diagnostics show last authentication stage/time, with manual revalidation entry and recovery that does not bypass failed-auth safeguards automatically.
- [x] Full tests/release build, signed Desktop package and Huawei install/verification within available credential state.

Follow-up user changes completed: visible authentication nodes, automatic diagnostic refresh after channel recovery, removal of myphone installers in favor of manual three-step instructions, TTY-aware colored public-key helper output. See acceptance document for actual Huawei observations.

Do not change the standalone Termux installation or kill its working master. A cached master is not evidence of fresh password success. No raw prompts/credentials/OTP stored in logs. Existing old-block reasons are historical and cannot establish the present failure cause.
