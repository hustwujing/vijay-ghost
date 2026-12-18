#!/bin/bash
# Called from desktop/build-mac.sh before signing the outer app.
set -euo pipefail
dest=$1
identity=$2
arches=(arm64 x86_64)
signing=(--timestamp=none)
if [[ ${VG_RELEASE:-0} == 1 ]]; then
    [[ -n $identity && $identity != - && ${VG_LOCAL_DEVELOPMENT:-0} != 1 ]] ||
        { echo "Developer ID Application signing required for both release architectures" >&2; exit 1; }
    signing=(--timestamp --options runtime)
elif [[ ${VG_LOCAL_DEVELOPMENT:-0} == 1 ]]; then
    arches=("$(uname -m)")
fi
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
    if [[ ${VG_RELEASE:-0} == 1 ]]; then
        # Re-signing a development bootloader cannot sign the libraries inside its archive.
        requirement='anchor apple generic and certificate leaf[field.1.2.840.113635.100.6.1.13] exists'
        codesign --verify --strict -R="$requirement" "$worker"
        team=$(codesign -dv "$worker" 2>&1 | sed -n 's/^TeamIdentifier=//p')
        [[ $team =~ ^[A-Z0-9]{10}$ ]] || exit 1
    fi
    codesign --force --sign "$identity" "${signing[@]}" "$worker"
    codesign --verify --strict "$worker"
    if [[ ${VG_RELEASE:-0} == 1 ]]; then
        codesign --verify --strict -R="$requirement and certificate leaf[subject.OU] = \"$team\"" "$worker"
    fi
    digest=$(shasum -a 256 "$worker")
    plutil -insert "workers.$arch" -string "${digest%% *}" "$manifest"
    plutil -convert json "$manifest"
done
