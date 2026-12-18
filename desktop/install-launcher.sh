#!/bin/bash
set -eu
cd "$(dirname "$0")"
case "$*" in
    "") source_mode=0;;
    --source) source_mode=1; uv=$(command -v uv);;
    *) exit 2;;
esac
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
    if [[ $source_mode == 0 ]]; then
        cat <<'BUNDLED'
runtime="$HOME/Applications/Vijay Ghost Desktop.app/Contents/Resources/runtime"
unavailable() {
    if [[ $1 == --probe ]]; then
        echo 'VG-PROBE 1 RUNTIME_UNAVAILABLE'
        exit 0
    fi
    echo RUNTIME_UNAVAILABLE >&2
    exit 1
}
arch=$(/usr/bin/uname -m)
case "$arch" in arm64|x86_64) ;; *) unavailable "$1";; esac
worker="$runtime/$arch/vijay-share"
[[ -x "$worker" ]] || unavailable "$1"
/usr/bin/perl -MJSON::PP -MDigest::SHA -e '
    open my $manifest, "<", $ARGV[0] or die;
    my $data = decode_json(do { local $/; <$manifest> });
    open my $worker, "<", $ARGV[1] or die;
    die unless $data->{v} == 1 && $data->{workers}{$ARGV[2]} eq
        Digest::SHA->new(256)->addfile($worker)->hexdigest;
' "$runtime/runtime-manifest.json" "$worker" "$arch" 2>/dev/null || unavailable "$1"
if [[ $1 == --probe ]]; then
    [[ -f "$runtime/probe-supervisor.pl" ]] || unavailable "$1"
    exec /usr/bin/perl "$runtime/probe-supervisor.pl" "$worker" --stdio "$@" 2>/dev/null
fi
exec "$worker" --stdio "$@"
BUNDLED
    else
        printf 'if [[ $1 == --probe ]]; then exec /usr/bin/perl %q %q run --offline --python 3.12 %q --stdio "$@" 2>/dev/null; fi\n' "$PWD/probe-supervisor.pl" "$uv" "$PWD/share.py"
        printf 'exec %q run --offline --python 3.12 %q --stdio "$@"\n' "$uv" "$PWD/share.py"
    fi
} > "$target"
chmod 700 "$target"
