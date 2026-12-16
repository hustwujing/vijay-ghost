# Relay channel maintenance

User-approved goal: automatically establish the phone reverse channel independently of machine cards, continuously check it, reconnect on failure, and explain its purpose to users.

Use an Android foreground service started after setup and whenever the configured home screen resumes. It owns one serialized maintenance loop. Existing terminal sessions remain under TermuxService. A foreground-only observer cannot meet background reachability; an external scheduler would not own the phone process. The foreground service is the implementation choice.

Check pinned-host reverse-path health every 15 seconds. On failure, authenticate using saved credentials and fresh temporary TOTP codes, rebuild forwarding, and verify again. Retry delay grows 15/30/60/120/240/300 seconds. Missing/rejected credentials suspend authentication until updated. Authentication/code staging and manual connection share a lock. Use SSH server-alive probes to expire dead control masters. Never fabricate green state.

Show ongoing notification and explanatory channel text: other devices can reach this phone through Relay only while this channel is connected, and must have an authorized SSH key. This differs from outbound bastion sessions. Huawei force-stop cannot be bypassed; reopening the app restarts maintenance. Do not silently change battery settings.

Preserve credentials, machine cards, existing Termux isolation, and release signer. No raw credentials/OTP in logs. Ship a signed update and verify on Huawei if available.
