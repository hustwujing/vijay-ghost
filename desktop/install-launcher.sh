#!/bin/bash
set -eu
cd "$(dirname "$0")"
uv=$(command -v uv)
target="$HOME/.local/bin/vijay-desktop"
mkdir -p "$(dirname "$target")"
if [[ -e $target ]] && ! grep -q '^# Vijay Ghost Desktop launcher$' "$target"; then
    echo "已有同名文件，安装已停止" >&2
    exit 1
fi
{
    echo '#!/bin/bash'
    echo '# Vijay Ghost Desktop launcher'
    echo 'case "$1" in --password-control) set -- --control --password;; --password-view) set -- --view --password;; --view|--control|--demo) set -- "$1";; *) exit 2;; esac'
    printf 'exec %q run --offline --python 3.12 %q --stdio "$@"\n' "$uv" "$PWD/share.py"
} > "$target"
chmod 700 "$target"
