#!/usr/bin/env bash
set -euo pipefail

repo_root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
test_root="$(mktemp -d)"
trap 'rm -rf -- "$test_root"' EXIT

runtime_root="$test_root/runtime"
fake_bin="$test_root/bin"
script_dir="$test_root/scripts"
socket_path="$test_root/stale-control-socket"
mkdir -p "$runtime_root/config/mobile-relay" "$fake_bin" "$script_dir" "$test_root/home"
cp "$repo_root/app/src/main/assets/mobile-relay/bin/relay" "$script_dir/relay"
printf '%s\n' '#!/usr/bin/env bash' 'printf "%s\n" 123456' >"$script_dir/bili-totp"
chmod +x "$script_dir/relay" "$script_dir/bili-totp"
printf '%s\n' 'Host relay' >"$runtime_root/config/mobile-relay/ssh_config"

python3 - "$socket_path" <<'PY'
import socket
import sys
s = socket.socket(socket.AF_UNIX)
s.bind(sys.argv[1])
s.close()
PY

cat >"$fake_bin/ssh" <<'FAKE_SSH'
#!/usr/bin/env bash
set -euo pipefail
case " $* " in
  *" -G relay "*) printf 'controlpath %s\n' "$FAKE_CONTROL_PATH" ;;
  *" -O check relay "*) exit 1 ;;
  *) exit 64 ;;
esac
FAKE_SSH
cat >"$fake_bin/expect" <<'FAKE_EXPECT'
#!/usr/bin/env bash
set -euo pipefail
if [[ -e "$FAKE_CONTROL_PATH" ]]; then
  echo "stale control socket was not removed" >&2
  exit 1
fi
FAKE_EXPECT
chmod +x "$fake_bin/ssh" "$fake_bin/expect"

export HOME="$test_root/home"
export MOBILE_RELAY_ROOT="$runtime_root"
export FAKE_CONTROL_PATH="$socket_path"
export PATH="$fake_bin:/usr/bin:/bin"
printf '%s\n' password | bash "$script_dir/relay" -MNf relay >/dev/null

test ! -e "$socket_path"
echo "relay stale-socket test passed"
