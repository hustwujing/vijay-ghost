# Vijay Ghost 验收交接 · Apple 芯片 Mac

2026-12-22 暂停于三指切换后的手势复验。上一台机器是 Intel Mac mini，下一台是 Apple 芯片 Mac。旧机已结束测试会话、退出临时测试窗口、移除本轮手机端临时多指测试 JAR。没有卸载手机应用，也没有清除用户数据。

**进度以[回归工作表](2026-12-22-regression-checklist.md)为准。** 共 102 条编号流程，43 条通过、59 条未关闭。未关闭包括部分验证、环境受限和已修待复测。先读工作表末尾的记录，顶部另列的基线检查不计入 102 条。不要从头重跑。

## 给下一台 Codex 的提示词

> 请接手 Vijay Ghost 真机验收。先读项目 AGENTS.md、docs/testing/2026-12-22-apple-silicon-handoff.md 和 docs/testing/2026-12-22-regression-checklist.md。确认在 codex/zero-touch-remote-desktop，包含 24bd44bc。先检查 Apple 芯片原生环境、USB 授权、手机 com.vgtest 的 APK 摘要、实际被控 Mac 和当前连接。优先复验 R02/L056，比较三指切换前后的双指滚动和右击。候选包不在 Git，没拿到先做不依赖它的项目。不要卸载、清数据、改密码或用 com.vghost 覆盖测试包。只操作隔离测试窗口和测试文件。每两分钟用中文汇报，即使没进展也汇报。需要本人做的系统验证请提前提醒。逐项记录证据，修复后复测并提交推送，自动化和真机分开统计。

## 1. 取代码及核对手机

新目录可直接执行以下命令。已有工作区先看 git status，保留本地修改，干净且分支匹配时才用 git pull --ff-only。使用原生终端，uname -m 应为 arm64。

```sh
git clone --branch codex/zero-touch-remote-desktop git@github.com:hustwujing/vijay-ghost.git
cd vijay-ghost
git status -sb
git merge-base --is-ancestor 24bd44bc HEAD
uname -m
export ANDROID_HOME="${ANDROID_HOME:-$HOME/Library/Android/sdk}"
export PATH="$ANDROID_HOME/platform-tools:$ANDROID_HOME/build-tools/36.0.0:$PATH"
adb devices -l
```

华为 ADY-AL00，上一轮 Android 12 / API 31。新电脑需要在手机上允许 USB 调试，状态应为 device。多设备时先用 export ANDROID_SERIAL 选定用户的华为手机，不把序列号写进 Git。上轮分辨率 1256×2760、密度 540，横竖屏和不同输入法会改变布局，每次用实时控件位置，不复用固定坐标。

```sh
adb shell wm size
adb shell wm density
adb shell dumpsys package com.vgtest | grep -E 'versionCode=|versionName='
adb shell 'sha256sum "$(pm path com.vgtest | head -1 | cut -d: -f2)"'
adb shell am start -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -f 0x10200000 -n com.vgtest/com.termux.app.mobile.MobileRelayActivity
```

### 安装包与签名

两个包都显示 0.5.2 (15)，请比较 SHA-256。安装包仅在**旧 Mac 的 ~/Vijay-Transfer**，未提交二进制。可用原来的文件传输功能取到新 Mac，或由本人通过可信方式传送。先核对来源和摘要。

| 文件 | SHA-256 | 用途 |
| --- | --- | --- |
| VG-TransferResult.apk | 59a3eca3c203d98d6422921199e2e0aa61c7d9ad36f7094de086aea04e729719 | 交接时手机实装版，已验证替换失败状态 |
| VG-Touch-Reset.apk | f59c7720073b1801cf89372d5df4dc0f19761dca243edb464e8c166299d83091 | 24bd44bc 候选，包含终端表单调整，签名、运行时和内嵌资源已核验，尚未在手机安装 |

测试包签名证书 SHA-256 为 `a985fa32979ff7a18554899d2343876db60b76bcbc26593a7869051341fe789f`。确认没有正在传输或使用的会话，且包名、签名、摘要都符合再覆盖安装。安装器的风险确认、指纹和系统授权由本人操作。安装后再查机内摘要，确认无误才算新版验收。

```sh
apk="$HOME/Vijay-Transfer/VG-Touch-Reset.apk"
shasum -a 256 "$apk"
aapt dump badging "$apk" | head -1
apksigner verify --print-certs "$apk"
# 核对后运行
adb install -r "$apk"
```

Git 主工程包名 com.vghost、手机本地端口 8023。实装测试包 com.vgtest、手机本地端口 8024，远端回连端口另看首页。旧机独立测试构建树位于该工作区 .gradle/v52-test，含定制包名、进程和路径、运行时、签名及校验工具。新 clone 不包含这棵树、密钥和本地配置。直接 assembleDebug 无法覆盖实装包。需要新测试包时优先在原构建环境打包，经可信途径取回签名 APK。不要提交密钥、密码、原始日志、账号、屏幕截图或整个 .gradle 目录。签名不匹配就停止安装，保留原应用。

## 2. 区分测试机与被控 Mac

仅用新 Mac 接 USB、驱动手机测试时，仍可在手机上选择原 Intel Mac 作为目标。先核对目标名称与归属。若要验收新 Mac 的桌面端，单独添加 SSH 机器，保留原机器和凭据。不要把堡垒机当成有桌面的 Mac。原机已装 0.5.2 构建 33；后续部分 Mac 弹窗源码已更新，不能据此宣称原机已安装最新源码。

新 Mac 本机部署参考 [desktop/README.md](../../desktop/README.md)。需要 macOS 13+、Xcode 命令行工具、uv、Python 3.12、原生 arm64。仅在新 Mac 确实作为被控目标且已获授权安装时，先退出其旧客户端并确认无活动会话。以下是单架构开发构建路径，build-mac.sh 默认安装并更新本机 SSH 启动器。

```sh
xcode-select -p
uv --version
desktop/setup-signing.sh
desktop/runtime/build-worker.sh
VG_LOCAL_DEVELOPMENT=1 desktop/build-mac.sh
open "$HOME/Applications/Vijay Ghost Desktop.app"
```

新机使用自己的本地签名和钥匙串。已有签名固定记录时不要重建或删除。系统弹窗先核对应用身份；确需持续访问时选择「始终允许」。仅点「允许」只对本次有效。检查远程登录、屏幕共享、允许的用户、屏幕录制、辅助功能、手机控制开关、供电和网络。首次先用手机终端确认 SSH 主机身份和连接。桌面连接密码、Mac 登录密码和 Relay 凭据分开；只在验证成功后保存更新，禁止因网络故障清除凭据。手机读取已保存的 Mac 登录密码可能需要 60 秒内完成系统验证。

## 3. 优先复验 R02 与 L056

1. 在 Mac 打开两个可丢弃的测试窗口，能区分左右点击、记录滚动和前台切换。只在自己的测试内容上操作。确认手机是 WebRTC 控制模式，触摸板已开启且前台窗口正确。先记录原偏好。
2. 每轮单击、双击、双指轻点、双指滑动、长按拖动、松开。确认单击为左键，双指轻点为右键；滑动后有短暂惯性且新触摸能停止惯性。直接点画面只提示使用触摸板。切直接模式测两枚鼠标键，再切回来。
3. 重点交替做三指横扫切换应用，松开后立刻双指滚动、双指右击；再切回来重复。记录手机输入时间、Mac 前台窗口变化及实际收到的事件数，至少三轮。不要只看自动化工具的 OK。核对单击、双击、拖动未串扰，最后恢复偏好并退出测试窗口。
4. 实装版普通双指轻点和滚动单独成功，三指也能来回切换。但部分切换后的滚动没有抵达 Mac，偶发右击遗漏。正常浏览器序列通过；人为漏掉最后一个触点的结束事件可复现。候选包发现新一轮触点全部为新接触时重置旧状态。这个模拟解释仍需真机证据。若仍失败，分别核对触点生命周期、WebView 发送和 Mac 接收，不记录按键内容。临时 UIAutomator JAR、Mac 事件窗口、OCR 辅助脚本没有随仓库分发。旧机 UIAutomator 运行时还需系统 /system/framework/android.test.base.jar，缺少依赖时可同时打印 OK 和 ClassNotFoundException。
5. 本次 VNC 锁屏收起键盘两次成功，系统安全键盘禁止截图。20:17 同一页面自动升级到 WebRTC，随后保持约 12 分钟无意外锁屏，续连成功。D02 仍需现场确认安全键盘弹起期间快捷按钮完整；L028 尚需同一会话下连续预检失败恢复、键盘缩放指针及播放模式交接。不要主动锁定无人可解锁的 Mac。

## 4. 其余项目和验证方式

- 优先 D01、L011、L029、L116。区分手机回连与桌面 SSH。一次 READY 后失败曾是 PREPARE_TIMEOUT；当前分阶段计时。旧版还观察到 SSH_UNAVAILABLE，不能直接判定密码错。保留 VNC，不用反复点击掩盖自动恢复问题。
- 再测 I05、I10、I13、I16、W04、R03。剪贴板用双方约定的无敏感内容，分享只发给明确许可的接收端。只操作 QA 文件。旧机 ~/Vijay-Transfer/VGQA-1222 有前期样本，迁移到新目标时另建隔离目录。W12/W14 临时样本已清理。
- 多屏、外接鼠标、休眠重启、权限撤销、账号和密码修改、24 小时自然过期、真实备份导入等需相应设备与恢复条件。提前协调，勿为造故障破坏用户原配置。手机系统触觉反馈上次为关闭，保留原设置。详见[电源矩阵](2026-12-18-remote-desktop-power-matrix.md)和[弹窗清单](2026-12-22-dialog-review.md)。
- 按编号更新工作表，保留日期、版本、设备、实测证据与失败状态。跨机回归需写明被控端。每两分钟汇报，单项受阻就先做其他可测项。

### 可在新机先跑的检查

浏览器测试使用模拟对端和真实前端代码，需要 Chrome、Python 3、Playwright 和 PyCryptodome。Android 构建详见[项目 README](../../README.md)，使用 JDK 17、SDK 36、NDK 29.0.14206865、Bash 5。首次构建需准备 bootstrap 和联网拉取依赖，别直接照抄旧机的离线参数。

```sh
python3 -m venv .gradle/qa-python
.gradle/qa-python/bin/python -m pip install playwright pycryptodome
.gradle/qa-python/bin/python scripts/test-control-tray.py
.gradle/qa-python/bin/python scripts/test-vnc.py
# 已准备好 Android 构建环境和 bootstrap 后
./gradlew --max-workers=3 :app:testDebugUnitTest \
  --tests 'com.termux.app.mobile.*' \
  --tests 'com.termux.app.MobileRelayTerminalTest' \
  --tests 'com.termux.app.MobileRelaySessionsTest'
git diff --check
git status -sb
```

旧机 Android 全量范围 680 项通过。本轮触控改动后重跑了控制条和 VNC 浏览器脚本，均通过。推送使用 SSH origin，分支为 codex/zero-touch-remote-desktop，提交时只暂存本次改动。推送后用 git ls-remote origin refs/heads/codex/zero-touch-remote-desktop 核对远程提交。
