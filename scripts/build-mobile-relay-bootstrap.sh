#!/usr/bin/env bash
set -euo pipefail

# The upstream scripts use /usr/bin/env bash, including when this script
# was started with an absolute path to Homebrew Bash.
if (( BASH_VERSINFO[0] < 5 )); then
  if command -v brew >/dev/null 2>&1; then
    brew_bash="$(brew --prefix bash)/bin/bash"
    if [[ -x "$brew_bash" ]] && "$brew_bash" -c '(( BASH_VERSINFO[0] >= 5 ))'; then
      exec "$brew_bash" "$0" "$@"
    fi
  fi
  echo "Bash 5 or newer is required to generate the bootstrap" >&2
  exit 2
fi
export PATH="$(dirname "$BASH"):$PATH"

repo_root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
packages_commit="${TERMUX_PACKAGES_COMMIT:-0a9997e8bc5955c2a3a441fb222836c26b6faa2f}"
packages_git_url="${TERMUX_PACKAGES_GIT_URL:-https://github.com/termux/termux-packages.git}"
termux_mirror="${TERMUX_APT_MIRROR:-https://mirrors.aliyun.com/termux/termux-main}"
build_root="$(mktemp -d "${TMPDIR:-/tmp}/mobile-relay-bootstrap.XXXXXXXX")"

cleanup() {
  rm -rf "$build_root"
}
trap cleanup EXIT

if command -v brew >/dev/null 2>&1; then
  coreutils_prefix="$(brew --prefix coreutils 2>/dev/null || true)"
  gnu_sed_prefix="$(brew --prefix gnu-sed 2>/dev/null || true)"
  gnu_tar_prefix="$(brew --prefix gnu-tar 2>/dev/null || true)"
  binutils_prefix="$(brew --prefix binutils 2>/dev/null || true)"
  export PATH="${coreutils_prefix:+$coreutils_prefix/libexec/gnubin:}${gnu_sed_prefix:+$gnu_sed_prefix/libexec/gnubin:}${gnu_tar_prefix:+$gnu_tar_prefix/libexec/gnubin:}${binutils_prefix:+$binutils_prefix/bin:}$PATH"
fi

for command_name in git curl jq zip unzip xz md5sum python3; do
  command -v "$command_name" >/dev/null 2>&1 || {
    echo "missing build command: $command_name" >&2
    exit 2
  }
done

git clone --filter=blob:none --no-checkout "$packages_git_url" "$build_root/termux-packages"
git -C "$build_root/termux-packages" fetch --depth 1 origin "$packages_commit"
git -C "$build_root/termux-packages" checkout --detach FETCH_HEAD

cd "$build_root/termux-packages"
./scripts/generate-bootstraps.sh \
  --architectures aarch64 \
  --add openssh,autossh,expect,python,coreutils,util-linux,procps,tmux \
  --pm apt \
  --repository "$termux_mirror"

bootstrap="$build_root/termux-packages/bootstrap-aarch64.zip"
candidate="$repo_root/app/src/main/cpp/bootstrap-aarch64.candidate.zip"
source_checksum="$(shasum -a 256 "$bootstrap" | awk '{print $1}')"
python3 "$repo_root/scripts/relocate-bootstrap.py" --source "$bootstrap" --output "$candidate" \
  --source-sha256 "$source_checksum" --package com.vghost
bash "$repo_root/scripts/test-bootstrap.sh" "$candidate"
mv -f "$candidate" "$repo_root/app/src/main/cpp/bootstrap-aarch64.zip"
checksum="$(shasum -a 256 "$repo_root/app/src/main/cpp/bootstrap-aarch64.zip" | awk '{print $1}')"
printf '%s\n' "$checksum" > "$repo_root/app/src/main/cpp/bootstrap-aarch64.sha256"
echo "installed custom bootstrap: $checksum"
