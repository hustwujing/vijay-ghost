#!/usr/bin/env bash
set -euo pipefail

repo_root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
script="$repo_root/app/src/main/assets/mobile-relay/bin/phone-tunnel"
test_root="$(mktemp -d)"
trap 'rm -rf -- "$test_root"' EXIT

if ! grep -q 'MOBILE_RELAY_ROOT' "$script"; then
  echo "phone-tunnel must support isolated MOBILE_RELAY_ROOT" >&2
  exit 1
fi

runtime_root="$test_root/runtime"
fake_bin="$test_root/bin"
mkdir -p "$runtime_root/config/mobile-relay" "$runtime_root/state/mobile-relay" "$fake_bin"

printf '%s\n' "AD_ACCOUNT='tester'" >"$runtime_root/config/mobile-relay/config.env"
printf '%s\n' 'Host relay' >"$runtime_root/config/mobile-relay/ssh_config"

cat >"$fake_bin/ssh" <<'FAKE_SSH'
#!/usr/bin/env bash
set -euo pipefail
case " $* " in
  *" -O check "*) [[ -f "$FAKE_STATE/relay-live" ]] ;;
  *" -O forward "*)
    [[ " $* " == *" -R 0:127.0.0.1:8023 "* ]] || exit 65
    count=0
    [[ -r "$FAKE_STATE/forward-count" ]] && count="$(<"$FAKE_STATE/forward-count")"
    printf '%s\n' "$((count + 1))" >"$FAKE_STATE/forward-count"
    printf '%s\n' "${FAKE_ALLOCATED_OUTPUT:-43127}"
    ;;
  *" -O cancel "*)
    printf '%s\n' cancelled >"$FAKE_STATE/cancelled"
    ;;
  *) exit 64 ;;
esac
FAKE_SSH
cat >"$fake_bin/sshd" <<'FAKE_SSHD'
#!/usr/bin/env bash
printf '%s\n' "$*" >"$FAKE_STATE/sshd-args"
exit 0
FAKE_SSHD
cat >"$fake_bin/pgrep" <<'FAKE_PGREP'
#!/usr/bin/env bash
[[ " $* " == *" -u "* ]] || exit 64
exit 1
FAKE_PGREP
chmod +x "$fake_bin/ssh" "$fake_bin/sshd" "$fake_bin/pgrep"

export MOBILE_RELAY_ROOT="$runtime_root"
export FAKE_STATE="$test_root"
export PATH="$fake_bin:/usr/bin:/bin"

touch "$test_root/relay-live"
bash "$script" start >/dev/null
test "$(<"$runtime_root/state/mobile-relay/allocated-port")" = "43127"
test "$(<"$test_root/forward-count")" = "1"
test "$(<"$test_root/sshd-args")" = "-p 8023 -o ListenAddress=127.0.0.1"

bash "$script" start >/dev/null
test "$(<"$test_root/forward-count")" = "1"

rm -f "$runtime_root/state/mobile-relay/allocated-port" "$test_root/forward-count"
if FAKE_ALLOCATED_OUTPUT=not-a-port bash "$script" start >/dev/null 2>&1; then
  echo "malformed allocated port was accepted" >&2
  exit 1
fi
test ! -e "$runtime_root/state/mobile-relay/allocated-port"

printf '%s\n' 43127 >"$runtime_root/state/mobile-relay/allocated-port"
rm -f "$test_root/relay-live"
if bash "$script" status >/dev/null 2>&1; then
  echo "stale port reported as running" >&2
  exit 1
fi

rm -f "$runtime_root/state/mobile-relay/allocated-port"
bash "$script" stop >/dev/null
bash "$script" stop >/dev/null

echo "phone-tunnel tests passed"
