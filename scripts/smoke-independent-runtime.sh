#!/data/data/com.vghost/files/usr/bin/bash
# Run inside the independent app terminal. Uses only disposable synthetic keys.
set -euo pipefail
test "$PREFIX" = /data/data/com.vghost/files/usr
test "$HOME" = /data/data/com.vghost/files/home
test "$(id -u)" -ne 0
umask 077
check_dir="$(mktemp -d "$HOME/.vghost-check.XXXXXX")"
sshd_pid=""
cleanup() {
  [[ -z "$sshd_pid" ]] || kill "$sshd_pid" 2>/dev/null || true
  tmux -S "$check_dir/tmux.sock" kill-server 2>/dev/null || true
  rm -rf -- "$check_dir"
}
trap cleanup EXIT
printf 'Independent app UID: %s\n' "$(id -u)"
bash --version | head -1
ssh -V
autossh -V
expect -v
python - <<'PY'
import ssl, sqlite3, subprocess, sys
assert sqlite3.connect(':memory:').execute('select 42').fetchone() == (42,)
assert subprocess.check_output(['bash','-c','printf child']).decode() == 'child'
print('Python', sys.version.split()[0], 'SSL/SQLite/subprocess OK')
PY
tmux -V
tmux -S "$check_dir/tmux.sock" new-session -d -s smoke 'sleep 30'
tmux -S "$check_dir/tmux.sock" has-session -t smoke
tmux -S "$check_dir/tmux.sock" kill-server
termux-reload-settings
printf 'tmux session and Android am helper OK\n'
ssh-keygen -q -t ed25519 -N '' -f "$check_dir/host"
ssh-keygen -q -t ed25519 -N '' -f "$check_dir/client"
local_port="$(python -c 'import socket; s=socket.socket(); s.bind(("127.0.0.1",0)); print(s.getsockname()[1]); s.close()')"
sshd -D -e -f /dev/null -h "$check_dir/host" -p "$local_port" \
  -o ListenAddress=127.0.0.1 -o PasswordAuthentication=no -o KbdInteractiveAuthentication=no \
  -o "AuthorizedKeysFile=$check_dir/client.pub" -o "PidFile=$check_dir/sshd.pid" \
  >"$check_dir/sshd.log" 2>&1 &
sshd_pid=$!
connected=false
for attempt in 1 2 3 4 5; do
  if ssh -F /dev/null -p "$local_port" -i "$check_dir/client" \
    -o IdentitiesOnly=yes -o IdentityAgent=none \
    -o BatchMode=yes -o StrictHostKeyChecking=accept-new -o ConnectTimeout=2 \
    -o "UserKnownHostsFile=$check_dir/known_hosts" 127.0.0.1 \
    'test "$HOME" = /data/data/com.vghost/files/home' >"$check_dir/ssh.log" 2>&1; then
    connected=true; break
  fi
  sleep 1
done
if ! $connected; then
  printf 'Synthetic local SSH login failed\n' >&2
  cat "$check_dir/sshd.log" "$check_dir/ssh.log" >&2
  exit 1
fi
printf 'Synthetic local SSH key login OK\nRUNTIME_SMOKE_PASS\n'
