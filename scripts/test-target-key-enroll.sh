#!/usr/bin/env bash
set -euo pipefail

repo_root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
test_root="$(mktemp -d)"
trap 'rm -rf -- "$test_root"' EXIT

script_dir="$test_root/scripts"
fake_bin="$test_root/bin"
state="$test_root/state"
runtime_root="$test_root/runtime"
mkdir -p "$script_dir" "$fake_bin" "$state" \
  "$runtime_root/config/mobile-relay/targets" "$runtime_root/state/mobile-relay"
cp "$repo_root/app/src/main/assets/mobile-relay/bin/target-key-enroll" "$script_dir/target-key-enroll"
cp "$repo_root/app/src/main/assets/mobile-relay/bin/target-key-authorize" "$script_dir/target-key-authorize"
cat >"$script_dir/target-connection-check" <<'FAKE_CHECK'
#!/usr/bin/env bash
printf '%s\n' "$1" >"$FAKE_STATE/diagnostic-config"
exit 1
FAKE_CHECK
chmod +x "$script_dir"/*

key='ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIJUX7VqzN8nZ0xQ2kYH7cX0mQn7eQw2m5p6r8s9t0u1 mobile-relay-device'
public_key="$runtime_root/state/mobile-relay/device-id_ed25519.pub"
private_key="${public_key%.pub}"
printf '%s\n' "$key" >"$public_key"
printf '%s\n' private >"$private_key"
printf '%s\n' 'Host relay' >"$runtime_root/config/mobile-relay/ssh_config"
printf '%s\n' 'Include base' 'Host target' >"$runtime_root/config/mobile-relay/targets/gpu-1.conf"

cat >"$fake_bin/flock" <<'FAKE_FLOCK'
#!/usr/bin/env bash
[[ "${FAKE_LOCKED:-0}" != 1 ]]
FAKE_FLOCK
cat >"$fake_bin/uname" <<'FAKE_UNAME'
#!/usr/bin/env bash
printf '%s\n' "${FAKE_UNAME:-Linux}"
FAKE_UNAME
cat >"$fake_bin/ssh" <<'FAKE_SSH'
#!/usr/bin/env bash
set -euo pipefail
printf '%s\n' "$*" >>"$FAKE_STATE/ssh.log"
args=" $* "
if [[ "$args" == *" -o BatchMode=yes "* && "$args" == *" target true "* ]]; then
  printf '%s\n' verify >>"$FAKE_STATE/events"
  [[ "${FAKE_VERIFY_FAIL:-0}" != 1 ]] || exit 1
  [[ -f "$FAKE_STATE/key-authorized" || -f "$FAKE_STATE/remote-key" ]]
  exit
fi
case "$args" in
  *" -G target "*)
    printf 'hostname %s\ncontrolpath %s\n' "${FAKE_TARGET_HOST:-gpu.internal}" "$FAKE_CONTROL_PATH"
    exit 0 ;;
  *" -O check target "*) [[ -f "$FAKE_STATE/master" ]]; exit ;;
  *" -O exit target "*) rm -f "$FAKE_STATE/master"; exit 0 ;;
  *" relay getent ahosts "*) echo "Relay command execution must not be used" >&2; exit 99 ;;
  *" target hostname -I "*)
    [[ "${FAKE_RESOLVE:-normal}" != unresolved ]] || exit 2
    if [[ "${FAKE_RESOLVE:-normal}" == alias ]]; then
      printf '%s\n' '10.0.0.1 STREAM'
    else
      printf '%s\n' '10.0.0.2 STREAM'
    fi
    exit 0 ;;
  *" target getent ahosts relay.bilibili.co "*)
    [[ "${FAKE_RESOLVE:-normal}" != unresolved ]] || exit 2
    printf '%s\n' '10.0.0.1 STREAM'
    exit 0 ;;
  *" target ifconfig -a "*)
    [[ "${FAKE_RESOLVE:-normal}" != unresolved ]] || exit 2
    if [[ "${FAKE_RESOLVE:-normal}" == alias ]]; then
      printf '\tinet 10.0.0.1 netmask 0xffffff00\n'
    else
      printf '\tinet 10.0.0.2 netmask 0xffffff00\n'
    fi
    exit 0 ;;
  *" target dscacheutil -q host -a name relay.bilibili.co "*)
    [[ "${FAKE_RESOLVE:-normal}" != unresolved ]] || exit 2
    printf 'ip_address: 10.0.0.1\n'
    exit 0 ;;
  *" -MNf target "*)
    if [[ "${FAKE_AUTH_FAIL:-0}" == 1 ]]; then
      echo 'Connection closed by UNKNOWN port 65535' >&2
      exit 1
    fi
    touch "$FAKE_STATE/master"
    printf '%s\n' master >>"$FAKE_STATE/events"
    exit 0 ;;
  *" target uname -s "*) printf '%s\n' "${FAKE_UNAME:-Linux}"; exit 0 ;;
  *" target sh -s -- install "*)
    while IFS= read -r _; do :; done
    [[ "${FAKE_UNSAFE_AUTH:-0}" != 1 ]] || exit 73
    if [[ -f "$FAKE_STATE/remote-key" ]]; then printf '%s\n' existing; else touch "$FAKE_STATE/remote-key"; printf '%s\n' added; fi
    printf '%s\n' install >>"$FAKE_STATE/events"
    exit 0 ;;
  *" target sh -s -- remove "*)
    while IFS= read -r _; do :; done
    rm -f "$FAKE_STATE/remote-key"
    printf '%s\n' remove >>"$FAKE_STATE/events"
    exit 0 ;;
  *" -t target "*)
    touch "$FAKE_STATE/shell-opened"
    if [[ "${FAKE_RUN_REMOTE:-false}" == true ]]; then
      PATH="$FAKE_REMOTE_PATH" /bin/bash -c "${@: -1}"
      exit
    fi
    exit "${FAKE_SHELL_EXIT:-0}" ;;
esac
echo "unexpected fake ssh call: $*" >&2
exit 64
FAKE_SSH
chmod +x "$fake_bin"/*

export MOBILE_RELAY_ROOT="$runtime_root"
export FAKE_STATE="$state"
export FAKE_CONTROL_PATH="$test_root/target-control.sock"
export PATH="$fake_bin:/usr/bin:/bin"
config="$runtime_root/config/mobile-relay/targets/gpu-1.conf"

reset_case() {
  rm -f "$state"/* "$FAKE_CONTROL_PATH"
  printf '%s\n' private >"$private_key"
}

# Exercise the real remote authorizer against a temporary HOME.
authorizer_home="$test_root/authorizer-home"
mkdir -p "$authorizer_home"
test "$(HOME="$authorizer_home" FAKE_UNAME=Linux PATH="$fake_bin:/usr/bin:/bin" sh "$script_dir/target-key-authorize" install "$key")" = added
test "$(HOME="$authorizer_home" FAKE_UNAME=Linux PATH="$fake_bin:/usr/bin:/bin" sh "$script_dir/target-key-authorize" install "$key")" = existing
test "$(grep -cF -- "$key" "$authorizer_home/.ssh/authorized_keys")" = 1
test "$(stat -f '%Lp' "$authorizer_home/.ssh")" = 700
test "$(stat -f '%Lp' "$authorizer_home/.ssh/authorized_keys")" = 600
printf '%s\n' 'ssh-ed25519 AAAAunrelated keep' >>"$authorizer_home/.ssh/authorized_keys"
HOME="$authorizer_home" FAKE_UNAME=Linux PATH="$fake_bin:/usr/bin:/bin" sh "$script_dir/target-key-authorize" remove "$key"
grep -qF 'AAAAunrelated keep' "$authorizer_home/.ssh/authorized_keys"
! grep -qF -- "$key" "$authorizer_home/.ssh/authorized_keys"
rm -f "$authorizer_home/.ssh/authorized_keys"
ln -s "$test_root/elsewhere" "$authorizer_home/.ssh/authorized_keys"
if HOME="$authorizer_home" FAKE_UNAME=Linux PATH="$fake_bin:/usr/bin:/bin" sh "$script_dir/target-key-authorize" install "$key" >/dev/null 2>&1; then
  echo "unsafe authorized_keys symlink was accepted" >&2
  exit 1
fi
if HOME="$authorizer_home" FAKE_UNAME=Windows PATH="$fake_bin:/usr/bin:/bin" sh "$script_dir/target-key-authorize" install "$key" >/dev/null 2>&1; then
  echo "unsupported OS was accepted" >&2
  exit 1
fi

reset_case
touch "$state/key-authorized"
printf '\n' | bash "$script_dir/target-key-enroll" gpu-1 "$config" "$public_key"
test -e "$state/shell-opened"
test ! -e "$private_key"
! grep -q '^install$' "$state/events"

reset_case
printf 'n\n' | bash "$script_dir/target-key-enroll" gpu-1 "$config" "$public_key"
test -e "$state/master" && test -e "$state/shell-opened"
test ! -e "$state/remote-key" && test ! -e "$private_key"

reset_case
printf 'y\n' | bash "$script_dir/target-key-enroll" gpu-1 "$config" "$public_key"
test -e "$state/remote-key" && test -e "$state/shell-opened"
test "$(grep -c '^install$' "$state/events")" = 1
grep -q -- '-S none -o ControlMaster=no -o ControlPath=none -o BatchMode=yes target true' "$state/ssh.log"
test ! -e "$private_key"

# A repeat run sees key auth and does not reinstall.
printf '%s\n' private >"$private_key"
rm -f "$state/events" "$state/shell-opened"
bash "$script_dir/target-key-enroll" gpu-1 "$config" "$public_key"
test -e "$state/shell-opened"
! grep -q '^install$' "$state/events"

reset_case
if FAKE_UNAME=Windows bash "$script_dir/target-key-enroll" gpu-1 "$config" "$public_key" </dev/null; then exit 1; else test "$?" = 65; fi
test -e "$state/shell-opened" && test ! -e "$state/remote-key"

reset_case
if FAKE_TARGET_HOST=relay.bilibili.co bash "$script_dir/target-key-enroll" gpu-1 "$config" "$public_key" </dev/null; then exit 1; else test "$?" = 66; fi
test -e "$state/shell-opened" && test ! -e "$state/remote-key"

reset_case
if FAKE_RESOLVE=alias bash "$script_dir/target-key-enroll" gpu-1 "$config" "$public_key" </dev/null; then exit 1; else test "$?" = 66; fi
test -e "$state/shell-opened"

reset_case
if FAKE_RESOLVE=unresolved bash "$script_dir/target-key-enroll" gpu-1 "$config" "$public_key" </dev/null; then exit 1; else test "$?" = 66; fi
test -e "$state/shell-opened"

reset_case
if FAKE_VERIFY_FAIL=1 bash "$script_dir/target-key-enroll" gpu-1 "$config" "$public_key" <<<'y'; then exit 1; else test "$?" = 74; fi
test ! -e "$state/remote-key"
grep -q '^remove$' "$state/events"
test -e "$state/shell-opened"

reset_case
if FAKE_UNSAFE_AUTH=1 bash "$script_dir/target-key-enroll" gpu-1 "$config" "$public_key" <<<'y'; then exit 1; else test "$?" = 73; fi
test -e "$state/shell-opened" && test ! -e "$state/remote-key"

reset_case
if FAKE_AUTH_FAIL=1 bash "$script_dir/target-key-enroll" gpu-1 "$config" "$public_key" </dev/null >"$state/connect-output" 2>&1; then exit 1; else test "$?" = 67; fi
test ! -e "$state/shell-opened" && test ! -e "$private_key"
test ! -e "$state/remote-key"
! grep -q '^install$' "$state/events"
grep -q 'Connection closed by UNKNOWN port 65535' "$state/connect-output"
grep -q '正在建立目标 SSH 连接，需要认证时会提示输入账号密码' "$state/connect-output"
grep -q '目标 SSH 连接未建立' "$state/connect-output"
grep -q 'Relay.*22' "$state/connect-output"
! grep -qi 'password authentication failed\|wrong password\|密码错误' "$state/connect-output"
test "$(cat "$state/diagnostic-config")" = "$config"

reset_case
printf '%s\n' '  HostKeyAlias vg-lan-192.168.43.17' >>"$config"
if FAKE_AUTH_FAIL=1 bash "$script_dir/target-key-enroll" gpu-1 "$config" "$public_key" </dev/null >"$state/connect-output" 2>&1; then exit 1; else test "$?" = 67; fi
grep -q '局域网直连失败' "$state/connect-output"
test ! -e "$state/diagnostic-config" && test ! -e "$private_key"
printf '%s\n' 'Include base' 'Host target' >"$config"

reset_case
touch "$state/master"
printf 'n\n' | bash "$script_dir/target-key-enroll" gpu-1 "$config" "$public_key"
test "$(grep -c '^master$' "$state/events" 2>/dev/null || true)" = 0

reset_case
python3 - "$FAKE_CONTROL_PATH" <<'PY'
import socket, sys
s = socket.socket(socket.AF_UNIX)
s.bind(sys.argv[1])
s.close()
PY
printf 'n\n' | bash "$script_dir/target-key-enroll" gpu-1 "$config" "$public_key"
test ! -S "$FAKE_CONTROL_PATH"

reset_case
if FAKE_LOCKED=1 bash "$script_dir/target-key-enroll" gpu-1 "$config" "$public_key" >/dev/null 2>&1; then
  echo "lock contention was ignored" >&2
  exit 1
else
  test "$?" = 75
fi

# Darwin uses native address discovery and otherwise the same safe key flow.
reset_case
printf 'y\n' | FAKE_UNAME=Darwin bash "$script_dir/target-key-enroll" gpu-1 "$config" "$public_key"
test -e "$state/remote-key" && test -e "$state/shell-opened"
reset_case
if FAKE_UNAME=Darwin FAKE_VERIFY_FAIL=1 bash "$script_dir/target-key-enroll" gpu-1 "$config" "$public_key" <<<'y'; then exit 1; else test "$?" = 74; fi
test ! -e "$state/remote-key"
reset_case
if FAKE_UNAME=Darwin FAKE_RESOLVE=alias bash "$script_dir/target-key-enroll" gpu-1 "$config" "$public_key" <<<'y'; then exit 1; else test "$?" = 66; fi
test ! -e "$state/remote-key"
reset_case
if FAKE_UNAME=Darwin FAKE_RESOLVE=unresolved bash "$script_dir/target-key-enroll" gpu-1 "$config" "$public_key" <<<'y'; then exit 1; else test "$?" = 66; fi
test ! -e "$state/remote-key"
mac_test_home="$test_root/mac-authorizer"
mkdir -p "$mac_test_home"
test "$(HOME="$mac_test_home" FAKE_UNAME=Darwin sh "$script_dir/target-key-authorize" install "$key")" = added
test "$(HOME="$mac_test_home" FAKE_UNAME=Darwin sh "$script_dir/target-key-authorize" install "$key")" = existing
HOME="$mac_test_home" FAKE_UNAME=Darwin sh "$script_dir/target-key-authorize" remove "$key"
test ! -s "$mac_test_home/.ssh/authorized_keys"
echo "target key enrollment tests passed"

# Opt-in resume must apply even to already-authorized keys, only on verified targets.
reset_case
touch "$state/key-authorized"
bash "$script_dir/target-key-enroll" gpu-1 "$config" "$public_key" true
grep -q 'tmux new-session -A -s mr-' "$state/ssh.log"
test ! -e "$private_key"
reset_case
touch "$state/key-authorized"
FAKE_TARGET_HOST=relay.bilibili.co bash "$script_dir/target-key-enroll" gpu-1 "$config" "$public_key" true </dev/null || test "$?" = 66
! grep -q tmux "$state/ssh.log"
remote_bin="$test_root/remote-bin"
mkdir -p "$remote_bin"
cat >"$remote_bin/tmux" <<'FAKE_TMUX'
#!/bin/bash
printf '%s\n' "$*" >>"$FAKE_STATE/tmux-args"
FAKE_TMUX
cat >"$remote_bin/login-shell" <<'FAKE_SHELL'
#!/bin/bash
printf '%s\n' "$*" >"$FAKE_STATE/login-shell-args"
FAKE_SHELL
chmod +x "$remote_bin"/*
reset_case
touch "$state/key-authorized"
FAKE_RUN_REMOTE=true FAKE_REMOTE_PATH="$remote_bin" bash "$script_dir/target-key-enroll" gpu-1 "$config" "$public_key" true
FAKE_RUN_REMOTE=true FAKE_REMOTE_PATH="$remote_bin" bash "$script_dir/target-key-enroll" gpu-1 "$config" "$public_key" true
test "$(sort -u "$state/tmux-args")" = 'new-session -A -s mr-6770752d31'
test "$(wc -l <"$state/tmux-args" | tr -d ' ')" = 2
rm "$remote_bin/tmux"
FAKE_RUN_REMOTE=true FAKE_REMOTE_PATH="$remote_bin" SHELL="$remote_bin/login-shell" bash "$script_dir/target-key-enroll" gpu-1 "$config" "$public_key" true >"$state/fallback-output"
test "$(cat "$state/login-shell-args")" = '-l'
grep -q 'tmux 未安装' "$state/fallback-output"
reset_case
touch "$state/key-authorized"
FAKE_RESOLVE=alias bash "$script_dir/target-key-enroll" gpu-1 "$config" "$public_key" true </dev/null || test "$?" = 66
! grep -q tmux "$state/ssh.log"
