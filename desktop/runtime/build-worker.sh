#!/bin/bash
set -euo pipefail
cd "$(dirname "$0")/.."
arch=$(uname -m)
[[ $(uname) == Darwin && ( $arch == arm64 || $arch == x86_64 ) ]] || exit 2
[[ $(sysctl -in sysctl.proc_translated) != 1 ]] || { echo "Use a native runner" >&2; exit 2; }
out=".build/runtime/$arch"
venv=".build/freeze-$arch"
uv venv --clear --python 3.12 "$venv"
python="$venv/bin/python"
[[ $("$python" -c 'import platform; print(platform.machine())') == "$arch" ]]
uv pip sync --python "$python" --require-hashes --only-binary av runtime/requirements.lock
"$python" -m PyInstaller --clean --noconfirm --onefile --name vijay-share \
    --target-arch "$arch" --collect-all av --collect-submodules aiortc \
    --hidden-import phone --add-data "../phone.py:." --add-data "../../app/src/main/assets/desktop/index.html:." \
    --distpath "$out" --specpath .build --workpath .build/freeze-work share.py
(cd "$out"; shasum -a 256 vijay-share > vijay-share.sha256)
