#!/bin/bash
# Called from desktop/build-mac.sh before signing the outer app.
set -euo pipefail
dest=$1
identity=$2
arches=(arm64 x86_64)
if [[ ${VG_LOCAL_DEVELOPMENT:-0} == 1 ]]; then arches=("$(uname -m)"); fi
for arch in "${arches[@]}"; do
    for file in vijay-share vijay-share.sha256; do
        path=".build/runtime/$arch/$file"
        [[ -f "$path" ]] || { echo "Missing $path" >&2; exit 1; }
    done
done
mkdir -p "$dest"
install -m 644 probe-supervisor.pl "$dest/"
manifest="$dest/runtime-manifest.json"
cp runtime/runtime-manifest.json "$manifest"
for arch in "${arches[@]}"; do
    src=".build/runtime/$arch"
    worker="$dest/$arch/vijay-share"
    mkdir -p "$dest/$arch"
    install -m 755 "$src/vijay-share" "$worker"
    expected=$(cat "$src/vijay-share.sha256")
    actual=$(cd "$dest/$arch" && shasum -a 256 vijay-share)
    [[ "$expected" == "$actual" && $(lipo -archs "$worker") == "$arch" ]] ||
        { echo "Invalid $arch media worker" >&2; exit 1; }
    codesign --force --sign "$identity" --timestamp=none "$worker"
    codesign --verify --strict "$worker"
    digest=$(shasum -a 256 "$worker")
    plutil -insert "workers.$arch" -string "${digest%% *}" "$manifest"
    plutil -convert json "$manifest"
done
