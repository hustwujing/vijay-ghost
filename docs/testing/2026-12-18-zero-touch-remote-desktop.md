# 远程桌面发布验收 · 2026-12-18

**暂停发布。** 当前仅有自动化与本机隔离测试结果。以下 NOT RUN 项均阻塞发布。测试基线为 acdd8d83，Intel x86_64，macOS 15.7.4 (24G517)。

## 已执行

|对象|结果与范围|
|---|---|
|Android 0.2.7 (13) arm64-v8a debug|复用最近一次 `./gradlew --offline --max-workers=3 test :app:assembleDebug` 成功记录，每个变体 app 527、terminal-emulator 145。重新执行 verify-apk-runtime.py 通过|
|Mac 客户端源码|13 个 Test*.swift 分别编译并运行通过，覆盖设置、权限、认证、会话、日志、探针、状态、电源和采集启动|
|Intel vijay-share|摘要与 codesign --verify --strict 通过。隔离运行时 5 项、临时目录安装事务 14 项通过，含真实 Intel 媒体程序。隔离测试对临时副本使用临时签名|
|Python 与 Chrome Playwright|合成视频 1280×720、模拟输入、ICE 故障、保留画面、状态桥、关联标识、探针、帧间隔与统计通过。未采集真实桌面|
|VNC|本地 SSH 隧道通过 RFB 版本和 65536 字节传输。noVNC 模拟 ARD 与传统认证、首帧、输入限制、断开及错误处理通过|

SHA-256 核对值

- `vijay-ghost_apt-android-7-debug_arm64-v8a.apk` 为 `ededaad4e7ebcb72041cf370d8d6b356db8fd6e31499a969008c47a5ad243f27`
- APK 内嵌运行时为 `6175a0463c37366c1afbecec03fddd06c7d10fc4d96cb075cc82f6e00e4c7d5f`
- Intel 媒体程序为 `57bcf0394af31f3a629392119cca40676bc56c690cbcc0972ac954833a3d5c94`

## 实机与发布门槛

每项逐组合记录 APK 版本与摘要、手机型号及 Android 版本、Mac 应用构建号及签名团队、机型与芯片、macOS 版本、FileVault、供电与盖板、显示与会话、网络、实际通道、首帧耗时、一次输入的可见结果或错误码。未执行项暂无首帧、输入或错误实测值。控制必须同时收到首帧且成功输入，仅查看应收到首帧并阻止输入。服务加载、SSH 可达、预检通过或生成 offer 均不足以验收。

|状态|组合与预期|
|---|---|
|NOT RUN|正式 APK 与 Mac 应用，原生 Intel 和 Apple Silicon 两套媒体程序，macOS 13 及更新系统。核验 Developer ID、团队、嵌套签名、公证、票据和 Gatekeeper，干净安装及升级后复查权限、密码、手机信任、启动器和回滚|
|NOT RUN|Intel 与 Apple Silicon Mac mini 接电，Apple Silicon MacBook 开盖电池、开盖接电、系统支持的合盖外接桌面。每种都测亮屏、熄屏、空闲睡眠、主动睡眠，分别覆盖已登录、锁屏、登录窗口。睡眠时记录网络唤醒能力和实际可达性|
|NOT RUN|上述组合分别测同网、公司 VPN 和 UDP 受限网络。验证手机指定密钥实际认证，主机身份或密钥拒绝时停止。验证 ICE 失败后兼容连接及 SSH 转发受限时安全失败|
|NOT RUN|各机型分别在 FileVault 开、关时重启。开机尚未解密时记录不可达状态，不承诺远程解锁。关闭时执行下方恢复流程|
|NOT RUN|核对可检测的合盖无显示器 LID_CLOSED_NO_DISPLAY、临界电量 BATTERY_CRITICAL、锁屏 USER_SESSION_LOCKED。锁屏应尝试系统共享恢复，无法连接时记录实际阶段|
|NOT RUN|错误密码、撤销信任、改密、手机与 Mac 升级、多观看端及单控制端。撤销应断开会话，仍持当前密码和有效 SSH 访问权的设备可重新登记。更换密码后再验证旧密码失效|

更多电源场景见[电源验收矩阵](2026-12-18-remote-desktop-power-matrix.md)。

### 恢复流程 · NOT RUN

1. 预先配置受限的远程登录、系统屏幕共享、登录项和手机保存的两类密码。在 FileVault 关闭的测试机重启至登录窗口。
2. 选择控制桌面，验证手机身份后使用已保存的 Mac 凭据经 VNC 登录，确认画面及一次输入。检查系统登录后 Mac 应用启动。
3. 保留 VNC 画面，后台验证 WebRTC。新通道首帧到达后检查画面和输入一起切换，输入只生效一次，旧 VNC 和隧道关闭。另测首帧前失败时原连接仍可操作。

### 改密流程 · NOT RUN

分别只更换 WebRTC 连接密码和 Mac 登录密码，各执行一轮。确认旧值被明确拒绝后仅对应记录进入 `NEEDS_UPDATE`，无自动重试。取消或提交错误新值不得覆盖原记录。验证正确新值后再替换，下次一键连接按提示解锁手机，确认首帧与输入。网络中断不应判为密码失效。
