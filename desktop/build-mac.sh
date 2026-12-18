#!/bin/bash
set -euo pipefail
cd "$(dirname "$0")"
app="${VG_APP:-$HOME/Applications/Vijay Ghost Desktop.app}"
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
requirement="identifier \"com.vghost.desktop\" and certificate leaf = H\"$identity\""
mkdir -p .build
destination=$app
stage=$(mktemp -d "$PWD/.build/stage.XXXXXX")
app="$stage/Vijay Ghost Desktop.app"
trap 'rm -rf "$stage"' EXIT
flavor=VG_STANDARD
if [[ "${VG_LOCAL_DEVELOPMENT:-0}" == 1 ]]; then flavor=VG_LOCAL_DEVELOPMENT; fi
bash runtime/stage.sh "$app/Contents/Resources/runtime" "$identity"
for arch in arm64 x86_64; do
    swiftc -D "$flavor" -target "$arch-apple-macos13.0" -parse-as-library -O Screen.swift Sessions.swift Permissions.swift DesktopReadiness.swift PermissionGuide.swift RemoteSetupWindow.swift ConnectionPassword.swift TrustedPhone.swift DesktopStatusProtocol.swift DesktopEnvironment.swift DesktopProbe.swift DesktopPowerLease.swift DesktopLogEvent.swift DesktopLogStore.swift DesktopSessionLog.swift DesktopLogExporter.swift DesktopDiagnosticsMenu.swift Menu.swift -framework IOKit -o ".build/VijayGhost-$arch"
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
<key>CFBundleVersion</key><string>10</string>
<key>CFBundleShortVersionString</key><string>0.2.7</string>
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
/usr/bin/codesign --force --sign "$identity" --timestamp=none "$app"
/usr/bin/codesign --verify --all-architectures --strict -R="$requirement" "$app"
mkdir -p "$(dirname "$destination")"
if [[ -e "$destination" ]]; then
    [[ -d "$destination" && ! -L "$destination" && "$(plutil -extract CFBundleIdentifier raw "$destination/Contents/Info.plist")" == com.vghost.desktop ]] ||
        { echo "目标不是 Vijay Ghost Desktop，未替换。" >&2; exit 1; }
    backup=$(mktemp -d "$PWD/.build/previous.XXXXXX")
    mv "$destination" "$backup/Vijay Ghost Desktop.app"
fi
if ! mv "$app" "$destination"; then
    if [[ -n "${backup:-}" ]]; then mv "$backup/Vijay Ghost Desktop.app" "$destination"; fi
    exit 1
fi
echo "已安装 $destination"
