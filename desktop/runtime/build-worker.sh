#!/bin/bash
set -euo pipefail
cd "$(dirname "$0")/.."
set --
if [[ ${VG_RELEASE:-0} == 1 ]]; then
    [[ -n ${VG_DEVELOPER_ID:-} && $VG_DEVELOPER_ID != - ]] ||
        { echo "Developer ID Application signing identity required" >&2; exit 1; }
    set -- --codesign-identity "$VG_DEVELOPER_ID"
fi
arch=$(uname -m)
[[ $(uname) == Darwin && ( $arch == arm64 || $arch == x86_64 ) ]] || exit 2
[[ $(/usr/sbin/sysctl -in sysctl.proc_translated) != 1 ]] || { echo "Use a native runner" >&2; exit 2; }
out=".build/runtime/$arch"
venv=".build/freeze-$arch"
uv venv --clear --python 3.12 "$venv"
python="$venv/bin/python"
[[ $("$python" -c 'import platform; print(platform.machine())') == "$arch" ]]
uv pip sync --python "$python" --require-hashes --only-binary av runtime/requirements.lock
"$python" -m PyInstaller "$@" --clean --noconfirm --onefile --name vijay-share \
    --target-arch "$arch" --collect-all av --collect-submodules aiortc \
    --hidden-import phone --add-data "../phone.py:." --add-data "../../app/src/main/assets/desktop/index.html:." \
    --distpath "$out" --specpath .build --workpath .build/freeze-work share.py
(cd "$out"; shasum -a 256 vijay-share > vijay-share.sha256)
