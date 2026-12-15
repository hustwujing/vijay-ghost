# Enrollment Reset Return Design

## Intent

Unblock TOTP enrollment when the second WeCom confirmation flow returns the embedded WebView to the trusted Dashboard login page, and make the completed-state “重新配置” action reopen enrollment.
After a valid TOTP seed is stored, return directly to the main screen instead of retaining a redundant success form.

## Constraints

- A page transition must never be treated as proof that a TOTP seed exists.
- Only the existing Dashboard API retry may confirm reset success and return the new seed.
- Untrusted hosts and lookalike Dashboard URLs must remain rejected.
- Password, cookies, callback codes, and TOTP data must not be logged.
- Starting reconfiguration must preserve the existing working TOTP configuration until a replacement succeeds.
- A successful replacement must preserve a previously complete runtime state; first-time enrollment must still continue into runtime provisioning.

## Approaches

1. **Enable API retry after a trusted login-page return (selected):** when reset has already opened and navigation returns to the exact HTTPS Dashboard login page, emit `READY_TO_RETRY`. The user retries the API, which remains the source of truth.
2. Treat any Dashboard page as confirmation: rejected because it is broader than the observed navigation and could hide unrelated redirects.
3. Parse or replay WeCom callback parameters: rejected because the current postMessage redirect does not expose a stable main-frame callback and would increase credential-handling risk.

For the completed-state action, route `COMPLETE` directly to `TotpEnrollmentActivity`. Keep the existing `RELAY` path mapped to runtime configuration so a successful replacement can still finish automatic configuration.

For enrollment completion, close `TotpEnrollmentActivity` immediately after the secret and onboarding state are persisted. First-time enrollment records `RELAY` with runtime provisioning incomplete, so `MobileRelayActivity.onResume()` starts provisioning. Reconfiguration of an already complete installation records `COMPLETE` with the existing runtime state intact, because replacing the TOTP secret does not require reprovisioning the runtime.

## Design

Add a narrow Dashboard login-page predicate to `EnrollmentWebFlow`. Before the authenticated-page branch, recognize an exact trusted login-page return only when `resetOpened` is already true, set `confirmationReceived`, and return `READY_TO_RETRY`. Cover the observed login → first QR → reset QR → login sequence and retain lookalike-host rejection tests.

In `MobileRelayActivity.continueSetup()`, open `TotpEnrollmentActivity` when TOTP is missing or the state is already complete. Only an incomplete state with an existing TOTP configuration continues to `configureRuntime()`.

In `TotpEnrollmentActivity.saveEnrollment()`, derive the next state from the previous state, persist it, clear the one-time password, set `RESULT_OK`, and call `finish()`. Do not render a success message or repurpose the action button as a separate completion step.
