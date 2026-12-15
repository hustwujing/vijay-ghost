#!/usr/bin/env bash
set -euo pipefail

bootstrap="${1:-app/src/main/cpp/bootstrap-aarch64.zip}"
required_packages=(openssh autossh expect python coreutils util-linux procps tmux)

if [[ ! -f "$bootstrap" ]]; then
  echo "bootstrap not found: $bootstrap" >&2
  exit 2
fi

status="$(unzip -p "$bootstrap" var/lib/dpkg/status)"
entries="$(unzip -Z1 "$bootstrap")"
symlinks="$(unzip -p "$bootstrap" SYMLINKS.txt)"
for package_name in "${required_packages[@]}"; do
  if ! grep -q "^Package: ${package_name}$" <<<"$status"; then
    echo "missing required package: ${package_name}" >&2
    exit 1
  fi
done

for executable in ssh sshd autossh expect python flock pgrep tmux; do
  executable_pattern="^bin/${executable}$"
  [[ "$executable" == "python" ]] && executable_pattern='^bin/python3([.0-9]*)?$'
  if ! grep -Eq "$executable_pattern" <<<"$entries" &&
     ! grep -q "←bin/${executable}$" <<<"$symlinks"; then
    echo "missing required executable: ${executable}" >&2
    exit 1
  fi
done

python3 - "$bootstrap" "$(dirname "${BASH_SOURCE[0]}")/relocate-bootstrap.py" <<'PY'
import importlib.util,io,json,sys,zipfile
spec=importlib.util.spec_from_file_location('relocation',sys.argv[2])
tool=importlib.util.module_from_spec(spec);spec.loader.exec_module(tool)
with zipfile.ZipFile(sys.argv[1]) as z:
    marker=json.loads(z.read('etc/vijay-ghost-runtime.json'))
    assert marker['package']=='com.vghost' and marker['managed_runtime']
    for entry in z.infolist():
        data=z.read(entry)
        assert b'/data/data/com.termux' not in data, entry.filename
        assert b'/data/user/0/com.termux' not in data, entry.filename
    assert b'DPkg::Pre-Invoke' in z.read('etc/apt/apt.conf.d/99vijay-ghost-managed-runtime')
    for name in ('termux-setup-storage','termux-reload-settings'):
        assert b'"com.termux"' not in z.read('bin/'+name)
    with zipfile.ZipFile(io.BytesIO(z.read('libexec/termux-am/am.apk'))) as helper:
        dex=helper.read('classes.dex');tool.validate_dex_strings(dex)
        assert b'\x0acom.vghost\0' in dex
print('Independent runtime prefix verified: com.vghost')
PY

echo "bootstrap verification passed: ${bootstrap}"
