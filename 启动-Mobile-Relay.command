#!/opt/homebrew/bin/bash
set -euo pipefail

repo_dir="$(cd "$(dirname "$0")" && pwd)"
android_sdk="${ANDROID_SDK_ROOT:-/Users/wujingvijay/Library/Android/sdk}"
adb_bin="${ADB_BIN:-/Users/wujingvijay/platform-tools/adb}"
avd_name="${MOBILE_RELAY_AVD:-Pixel_7_API_34}"
jdk_home="${JAVA_HOME:-/Users/wujingvijay/Library/Java/JavaVirtualMachines/jbr-17.0.14/Contents/Home}"
apk_path="$repo_dir/app/build/outputs/apk/debug/mobile-relay_apt-android-7-debug_arm64-v8a.apk"
emulator_log="/tmp/mobile-relay-emulator.log"
dns_servers="${MOBILE_RELAY_DNS:-$(scutil --dns 2>/dev/null | awk '/nameserver\[[0-9]+\]/{print $3}' | awk '!seen[$0]++' | paste -sd, -)}"

fail() {
  echo
  echo "启动失败：$*" >&2
  if [[ -t 0 ]]; then read -r -p "按回车关闭窗口…"; fi
  exit 1
}

[[ -x "$adb_bin" ]] || fail "找不到 adb：$adb_bin"
[[ -x "$android_sdk/emulator/emulator" ]] || fail "找不到 Android Emulator"

cd "$repo_dir"

if [[ ! -f "$apk_path" ]]; then
  echo "没有找到 APK，正在构建…"
  [[ -f app/src/main/cpp/bootstrap-aarch64.zip ]] ||
    fail "缺少自定义 bootstrap，请先执行 scripts/build-mobile-relay-bootstrap.sh"
  JAVA_HOME="$jdk_home" ./gradlew :app:assembleDebug --no-daemon
fi

if ! "$adb_bin" devices | awk 'NR>1 && $2 == "device" { found=1 } END { exit !found }'; then
  echo "正在启动模拟器：$avd_name"
  dns_arguments=()
  [[ -n "$dns_servers" ]] && dns_arguments=(-dns-server "$dns_servers")
  launchctl remove com.hustwujing.mobile-relay.emulator >/dev/null 2>&1 || true
  launchctl submit -l com.hustwujing.mobile-relay.emulator \
    -o "$emulator_log" -e "$emulator_log" -- \
    /usr/bin/env ANDROID_SDK_ROOT="$android_sdk" "$android_sdk/emulator/emulator" \
    -avd "$avd_name" -no-audio -gpu swiftshader_indirect \
    "${dns_arguments[@]}"
fi

echo "等待 Android 启动…"
"$adb_bin" wait-for-device
deadline=$((SECONDS + 180))
until [[ "$("$adb_bin" shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" == "1" ]]; do
  (( SECONDS < deadline )) || fail "模拟器 180 秒内未完成启动，日志：$emulator_log"
  sleep 2
done

echo "正在安装 APK…"
"$adb_bin" install -r "$apk_path"
"$adb_bin" shell am force-stop com.termux

echo "正在打开 Mobile Relay…"
"$adb_bin" shell am start -W -n com.termux/com.termux.app.mobile.MobileRelayActivity

echo
echo "Mobile Relay 已启动。"
if [[ -t 0 ]]; then read -r -p "按回车关闭此窗口…"; fi
