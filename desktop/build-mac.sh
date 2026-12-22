#!/bin/bash
set -euo pipefail
cd "$(dirname "$0")"
[[ -z ${VG_APP:-} || $VG_APP == "$HOME/Applications/Vijay Ghost Desktop.app" ]] ||
    { echo "Only the standard per-user install path is supported" >&2; exit 1; }
[[ ${VG_STAGE_UPDATE-0} =~ ^[01]$ ]] || { echo "VG_STAGE_UPDATE must be 0 or 1" >&2; exit 2; }
signing=(--timestamp=none)
if [[ ${VG_RELEASE:-0} == 1 ]]; then
    [[ -n ${VG_DEVELOPER_ID:-} && $VG_DEVELOPER_ID != - &&
       ${VG_TEAM_ID:-} =~ ^[A-Z0-9]{10}$ && -n ${VG_NOTARY_PROFILE:-} &&
       ${VG_LOCAL_DEVELOPMENT:-0} != 1 ]] ||
        { echo "Release requires VG_DEVELOPER_ID, VG_TEAM_ID and VG_NOTARY_PROFILE with local development disabled" >&2; exit 1; }
    identity=$VG_DEVELOPER_ID
    security find-identity -v -p codesigning | grep -F "Developer ID Application:" |
        grep -F "($VG_TEAM_ID)" | grep -F -- "$identity" >/dev/null ||
        { echo "VG_DEVELOPER_ID must identify a valid Developer ID Application for VG_TEAM_ID" >&2; exit 1; }
    signing=(--timestamp --options runtime)
    pin=$VG_TEAM_ID
else
    echo "Development only — local signature, no notarization" >&2
    pin="$HOME/Library/Application Support/Vijay Ghost Desktop/signing.sha1"
    if [[ ! -f "$pin" ]]; then
        echo "请先运行 desktop/setup-signing.sh 创建本机专用签名。" >&2
        exit 1
    fi
    identity=$(cat "$pin")
    if [[ ! "$identity" =~ ^[0-9A-F]{40}$ ]] ||
       ! security find-identity -p codesigning | grep -F "$identity" >/dev/null; then
        echo "本机签名身份不可用。请检查登录钥匙串和签名指纹，构建已停止。" >&2
        exit 1
    fi
    pin=$identity
fi
requirement=$(/usr/bin/python3 -c 'import install_app,sys; print(install_app.requirement(sys.argv[1]))' "$pin")
mkdir -p .build
stage=$(mktemp -d "$PWD/.build/stage.XXXXXX")
app="$stage/Vijay Ghost Desktop.app"
trap 'rm -rf "$stage"' EXIT
flavor=VG_STANDARD
if [[ ${VG_RELEASE:-0} == 1 ]]; then flavor=VG_RELEASE; fi
if [[ "${VG_LOCAL_DEVELOPMENT:-0}" == 1 ]]; then flavor=VG_LOCAL_DEVELOPMENT; fi
bash runtime/stage.sh "$app/Contents/Resources/runtime" "$identity"
for arch in arm64 x86_64; do
    swiftc -D "$flavor" -target "$arch-apple-macos13.0" -parse-as-library -O SlideScene.swift Screen.swift Sessions.swift Permissions.swift DesktopReadiness.swift PermissionGuide.swift RemoteSetupWindow.swift ConnectionPassword.swift TrustedPhone.swift DesktopStatusProtocol.swift DesktopEnvironment.swift DesktopProbe.swift DesktopPowerLease.swift DesktopLogEvent.swift DesktopLogStore.swift DesktopSessionLog.swift DesktopLogExporter.swift DesktopDiagnosticsMenu.swift DesktopClipboard.swift PrivacyCurtain.swift CurtainViews.swift DeviceManager.swift Menu.swift -framework IOKit -o ".build/VijayGhost-$arch"
done
lipo -create .build/VijayGhost-arm64 .build/VijayGhost-x86_64 -output .build/VijayGhost
icons=$(mktemp -d)
trap 'rm -rf "$icons" "$stage"' EXIT
src=../assets/branding/vijay-ghost-icon.png
mkdir -p "$icons/AppIcon.iconset" "$app/Contents/Resources"
for size in 16 32 128 256 512; do
    for factor in 1 2; do
        suffix=""
        if [[ $factor == 2 ]]; then suffix="@2x"; fi
        pixels=$((size*factor))
        sips -z "$pixels" "$pixels" "$src" --out "$icons/AppIcon.iconset/icon_${size}x${size}${suffix}.png" >/dev/null
    done
done
iconutil -c icns "$icons/AppIcon.iconset" -o "$app/Contents/Resources/AppIcon.icns"
sips -z 38 38 "$src" --out "$app/Contents/Resources/MenuGhost.png" >/dev/null
mkdir -p "$app/Contents/MacOS"
cat > "$app/Contents/Info.plist" <<'PLIST'
<?xml version="1.0" encoding="UTF-8"?>
<plist version="1.0"><dict>
<key>CFBundleIdentifier</key><string>com.vghost.desktop</string>
<key>CFBundleExecutable</key><string>Vijay Ghost Desktop</string>
<key>CFBundleName</key><string>Vijay Ghost Desktop</string>
<key>CFBundlePackageType</key><string>APPL</string>
<key>CFBundleVersion</key><string>31</string>
<key>CFBundleShortVersionString</key><string>0.5.2</string>
<key>CFBundleIconFile</key><string>AppIcon</string>
<key>LSUIElement</key><true/>
<key>CFBundleDocumentTypes</key><array><dict>
<key>CFBundleTypeExtensions</key><array><string>vgsession</string></array>
<key>CFBundleTypeName</key><string>Vijay Ghost Session</string>
<key>CFBundleTypeRole</key><string>Viewer</string>
<key>LSHandlerRank</key><string>Alternate</string>
</dict></array>
<key>LSMinimumSystemVersion</key><string>13.0</string>
<key>NSScreenCaptureUsageDescription</key><string>将主屏幕共享给已连接的手机。</string>
</dict></plist>
PLIST
install -m 755 .build/VijayGhost "$app/Contents/MacOS/Vijay Ghost Desktop"
install -m 644 install_app.py install-launcher.sh "$app/Contents/Resources/"
if [[ -n ${VG_VERSION:-} ]]; then
    [[ $VG_VERSION =~ ^[0-9]{1,9}([.][0-9]{1,9}){2}$ ]] || exit 2
    plutil -replace CFBundleShortVersionString -string "$VG_VERSION" "$app/Contents/Info.plist"
fi
if [[ -n ${VG_BUILD_NUMBER:-} ]]; then
    [[ $VG_BUILD_NUMBER =~ ^[1-9][0-9]{0,17}$ ]] || exit 2
    plutil -replace CFBundleVersion -string "$VG_BUILD_NUMBER" "$app/Contents/Info.plist"
fi
if [[ ${VG_RELEASE:-0} == 1 ]]; then
    plutil -insert VGDeveloperTeam -string "$VG_TEAM_ID" "$app/Contents/Info.plist"
fi
/usr/bin/codesign --force --sign "$identity" "${signing[@]}" -r="designated => $requirement" "$app"
/usr/bin/codesign --verify --deep --all-architectures --strict -R="$requirement" "$app"
if [[ ${VG_RELEASE:-0} == 1 ]]; then
    ditto -c -k --keepParent "$app" "$stage/submission.zip"
    xcrun notarytool submit "$stage/submission.zip" --keychain-profile "$VG_NOTARY_PROFILE" --wait
    xcrun stapler staple "$app"
fi
if [[ ${VG_STAGE_UPDATE:-0} == 1 ]]; then
    ./install-app.sh --stage-update "$app"
    exit 0
fi
./install-app.sh "$app"
echo "已安装 $HOME/Applications/Vijay Ghost Desktop.app"
