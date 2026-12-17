#!/usr/bin/env bash
set -euo pipefail

repo_root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
script="$repo_root/app/src/main/assets/mobile-relay/bin/phone-tunnel"
python_bin="$(command -v python3)"
test_root="$(mktemp -d)"
trap 'if [[ -f "$test_root/daemon-pids" ]]; then while read -r pid; do kill "$pid" 2>/dev/null || true; done <"$test_root/daemon-pids"; fi; rm -rf -- "$test_root"' EXIT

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
    printf '%s\n' "$*" >>"$FAKE_STATE/forwards"
    case " $* " in
      *" -R 31000:127.0.0.1:8023 "*) exit 255 ;;
      *" -R 32000:127.0.0.1:8023 "*|*" -R 33000:127.0.0.1:8023 "*) exit 0 ;;
      *" -R 0:127.0.0.1:8023 "*) ;;
      *) exit 65 ;;
    esac
    count=0
    [[ -r "$FAKE_STATE/forward-count" ]] && count="$(<"$FAKE_STATE/forward-count")"
    printf '%s\n' "$((count + 1))" >"$FAKE_STATE/forward-count"
    printf '%s\n' "${FAKE_ALLOCATED_OUTPUT:-43127}"
    ;;
  *" -O cancel "*)
    printf '%s\n' "$*" >>"$FAKE_STATE/cancels"
    printf '%s\n' cancelled >"$FAKE_STATE/cancelled"
    ;;
  *) exit 64 ;;
esac
FAKE_SSH
cat >"$fake_bin/sshd" <<'FAKE_SSHD'
#!/usr/bin/env bash
[[ "${FAKE_BIND_FAILURE:-0}" != 1 ]] || exit 1
printf '%s\n' "$*" >"$FAKE_STATE/sshd-args"
printf '%s\n' "$$" >>"$FAKE_STATE/daemon-pids"
echo 'Accepted publickey for tester from 127.0.0.1 port 40322 ssh2: ED25519 SHA256:abc' >&2
while :; do sleep 1; done
FAKE_SSHD
cat >"$fake_bin/pgrep" <<'FAKE_PGREP'
#!/usr/bin/env bash
[[ " $* " == *" -u "* ]] || exit 64
exit 0
FAKE_PGREP
chmod +x "$fake_bin/ssh" "$fake_bin/sshd" "$fake_bin/pgrep"

export MOBILE_RELAY_ROOT="$runtime_root"
export FAKE_STATE="$test_root"
export PATH="$fake_bin:/usr/bin:/bin"

touch "$test_root/relay-live"
# Existing bounded log rolls over before the next accepted access record.
head -c 131070 /dev/zero | tr '\0' 'x' >"$runtime_root/state/mobile-relay/sshd-access.log"
"$python_bin" - "$script" <<'CAPTURE_START'
import os
import pathlib
import subprocess
import sys

# Java's process reader also waits for EOF on the captured pipe. A logger
# inheriting stderr keeps that pipe open even after phone-tunnel exits.
try:
    result = subprocess.run(["bash", sys.argv[1], "start"], capture_output=True,
                            text=True, timeout=3, check=True)
except subprocess.TimeoutExpired:
    raise AssertionError("phone-tunnel start retained a captured output pipe")
assert result.stdout.strip() == "43127", result.stdout
assert result.stderr == "", result.stderr
pid_file = pathlib.Path(os.environ["MOBILE_RELAY_ROOT"]) / "state/mobile-relay/sshd.pid"
os.kill(int(pid_file.read_text().strip()), 0)  # listener survives command return
CAPTURE_START
test "$(<"$runtime_root/state/mobile-relay/allocated-port")" = "43127"
test "$(<"$test_root/forward-count")" = "1"
test -s "$test_root/sshd-args"
test -s "$runtime_root/state/mobile-relay/sshd.pid"
test -s "$runtime_root/state/mobile-relay/sshd-access.log"
test -s "$runtime_root/state/mobile-relay/sshd-access.log.1"
test "$(wc -c <"$runtime_root/state/mobile-relay/sshd-access.log" | tr -d ' ')" -lt 2048

bash "$script" start >/dev/null
test "$(<"$test_root/forward-count")" = "1"

# A stale pid must not hide a missing managed listener or reuse any other sshd.
printf '%s\n' 99999999 >"$runtime_root/state/mobile-relay/sshd.pid"
if bash "$script" status >/dev/null 2>&1; then
  echo "dead managed listener reported as running" >&2
  exit 1
fi
bash "$script" start >/dev/null
test "$(wc -l <"$test_root/daemon-pids" | tr -d ' ')" = 2
bash "$script" restart >/dev/null
test -f "$test_root/cancelled"
test "$(<"$test_root/forward-count")" = "2"
test "$(wc -l <"$test_root/daemon-pids" | tr -d ' ')" = 2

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

# A listener from an older runtime can still own the port without our pidfile.
# A failed bind must preserve it and its sessions and must not allocate a tunnel.
existing_listener="$(<"$runtime_root/state/mobile-relay/sshd.pid")"
rm -f "$runtime_root/state/mobile-relay/sshd.pid" "$test_root/forward-count"
touch "$test_root/relay-live"
if FAKE_BIND_FAILURE=1 bash "$script" start >/dev/null 2>&1; then
  echo "failed managed listener startup was accepted" >&2
  exit 1
fi
kill -0 "$existing_listener"
test ! -e "$test_root/forward-count"
test ! -e "$runtime_root/state/mobile-relay/allocated-port"
test ! -e "$runtime_root/state/mobile-relay/sshd.pid"
test "$(<"$runtime_root/state/mobile-relay/listener-error")" = "listener_start_failed"
# Recovery clears the fixed diagnostic; no stderr or credentials enter state.
bash "$script" start >/dev/null
test ! -e "$runtime_root/state/mobile-relay/listener-error"

mkdir -p "$runtime_root/bin"
cat > "$runtime_root/bin/relay-health" <<'FAKE_HEALTH'
#!/usr/bin/env bash
set -eu
[[ "$1" == --verify-candidate ]]
[[ "$MOBILE_RELAY_CANDIDATE_PORT" != 33000 ]]
FAKE_HEALTH
chmod +x "$runtime_root/bin/relay-health"
expect_code() {
  local expected="$1" actual=0
  shift
  bash "$script" "$@" >/dev/null || actual=$?
  [[ "$expected" == "$actual" ]] || { echo "expected $expected, got $actual" >&2; exit 1; }
}
state="$runtime_root/state/mobile-relay"
for value in '' 0008 -1 65536 '22:host' '1;false'; do expect_code 64 apply "$value"; done
expect_code 73 apply 31000
test "$(<"$state/allocated-port")" = 43127
test ! -e "$state/fixed-unavailable"
expect_code 74 apply 33000
test "$(<"$state/allocated-port")" = 43127
grep -q 'cancel -R 33000:' "$test_root/cancels"
test "$(bash "$script" apply 32000)" = 32000
test "$(<"$state/allocated-port")" = 32000
grep -q 'cancel -R 43127:' "$test_root/cancels"
# Re-checking the current port never releases its reservation.
test "$(bash "$script" apply 32000)" = 32000
test "$(grep -c 'forward -R 32000:' "$test_root/forwards")" = 1
printf "PHONE_RELAY_PORT='32000'\n" >>"$runtime_root/config/mobile-relay/config.env"
test "$(bash "$script" restart)" = 32000
test "$(bash "$script" apply 0)" = 43127
grep -q 'cancel -R 32000:' "$test_root/cancels"
printf "PHONE_RELAY_PORT='31000'\n" >>"$runtime_root/config/mobile-relay/config.env"
expect_code 73 restart
test "$(<"$state/fixed-unavailable")" = 31000
test ! -e "$state/allocated-port"
printf "PHONE_RELAY_PORT='32000'\n" >>"$runtime_root/config/mobile-relay/config.env"
test "$(bash "$script" start)" = 32000
test ! -e "$state/fixed-unavailable"

echo "phone-tunnel tests passed"
