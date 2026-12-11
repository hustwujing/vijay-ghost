#!/usr/bin/env bash
set -euo pipefail

repo_root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
test_root="$(mktemp -d)"
trap 'rm -rf -- "$test_root"' EXIT

runtime_root="$test_root/runtime"
script_dir="$test_root/scripts"
fake_bin="$test_root/bin"
state_dir="$runtime_root/state/mobile-relay"
mkdir -p "$runtime_root/config/mobile-relay/targets" "$state_dir" "$script_dir" "$fake_bin"
cp "$repo_root/app/src/main/assets/mobile-relay/bin/connect-target" "$script_dir/connect-target"
printf '%s\n' 'Host relay' >"$runtime_root/config/mobile-relay/ssh_config"
printf '%s\n' 'Host target' '  HostName gpu.internal' >"$runtime_root/config/mobile-relay/targets/gpu-1.conf"

cat >"$script_dir/relay" <<'FAKE_RELAY'
#!/usr/bin/env bash
set -euo pipefail
touch "$FAKE_STATE/relay-called"
FAKE_RELAY
cat >"$script_dir/phone-tunnel" <<'FAKE_TUNNEL'
#!/usr/bin/env bash
set -euo pipefail
printf '%s\n' "$*" >"$FAKE_STATE/tunnel-args"
FAKE_TUNNEL
cat >"$fake_bin/ssh" <<'FAKE_SSH'
#!/usr/bin/env bash
set -euo pipefail
case " $* " in
  *" -O check relay "*) exit 0 ;;
esac
printf '%s\n' "$*" >"$FAKE_STATE/target-args"
if [[ "${FAKE_TARGET_MODE:-success}" == signal ]]; then
  kill -TERM "$PPID"
  sleep 1
fi
exit "${FAKE_TARGET_EXIT:-0}"
FAKE_SSH
chmod +x "$script_dir"/* "$fake_bin/ssh"

export MOBILE_RELAY_ROOT="$runtime_root"
export FAKE_STATE="$test_root"
export PATH="$fake_bin:/usr/bin:/bin"

stage_key() { printf '%s\n' private >"$state_dir/device-id_ed25519"; }

stage_key
bash "$script_dir/connect-target" gpu-1
grep -q -- "-F $runtime_root/config/mobile-relay/targets/gpu-1.conf -t target" "$test_root/target-args"
test ! -e "$state_dir/device-id_ed25519"
test "$(<"$test_root/tunnel-args")" = start

stage_key
if FAKE_TARGET_EXIT=23 bash "$script_dir/connect-target" gpu-1; then
  echo "target failure was ignored" >&2
  exit 1
else
  test "$?" = 23
fi
test ! -e "$state_dir/device-id_ed25519"

stage_key
if bash "$script_dir/connect-target" ../escape >/dev/null 2>&1; then
  echo "unsafe shortcut id was accepted" >&2
  exit 1
fi
test ! -e "$state_dir/device-id_ed25519"

stage_key
if FAKE_TARGET_MODE=signal bash "$script_dir/connect-target" gpu-1 >/dev/null 2>&1; then
  echo "signal did not stop connection" >&2
  exit 1
fi
test ! -e "$state_dir/device-id_ed25519"

echo "connect-target routing tests passed"
