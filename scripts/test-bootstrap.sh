#!/usr/bin/env bash
set -euo pipefail

bootstrap="${1:-app/src/main/cpp/bootstrap-aarch64.zip}"
required_packages=(openssh autossh tmux expect python coreutils util-linux procps)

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

for executable in ssh sshd autossh tmux expect python flock pgrep; do
  executable_pattern="^bin/${executable}$"
  [[ "$executable" == "python" ]] && executable_pattern='^bin/python3([.0-9]*)?$'
  if ! grep -Eq "$executable_pattern" <<<"$entries" &&
     ! grep -q "←bin/${executable}$" <<<"$symlinks"; then
    echo "missing required executable: ${executable}" >&2
    exit 1
  fi
done

echo "bootstrap verification passed: ${bootstrap}"
