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
    cat <<'LAUNCHER'
[[ $# == 1 ]] || exit 2
if [[ $1 != --password-* || ! ${VG_SESSION_ID:-} =~ ^[0-9a-f]{32}$ ]]; then
    unset VG_SESSION_ID
fi
case "$1" in
    --probe-control) set -- --probe --control;;
    --probe-view) set -- --probe --view;;
    --password-control) set -- --control --password;;
    --password-view) set -- --view --password;;
    --view|--control|--demo) set -- "$1";;
    *) exit 2;;
esac
LAUNCHER
    printf 'if [[ $1 == --probe ]]; then exec /usr/bin/perl %q %q run --offline --python 3.12 %q --stdio "$@" 2>/dev/null; fi\n' "$PWD/probe-supervisor.pl" "$uv" "$PWD/share.py"
    printf 'exec %q run --offline --python 3.12 %q --stdio "$@"\n' "$uv" "$PWD/share.py"
} > "$target"
chmod 700 "$target"
