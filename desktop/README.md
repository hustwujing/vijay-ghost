# Vijay Ghost Desktop 实验版

Mac 端常驻菜单栏，使用 Android 同款图标。WebRTC 使用本地 ICE 候选地址，视频和操作消息直接传输。未配置 STUN 或 TURN，双方网络不互通时会失败。只应在允许桌面共享的网络和已授权的设备上使用。

## Mac 菜单栏

构建目标为 macOS 13 及以上的 Apple 芯片和 Intel Mac。打包使用 Swift、macOS SDK、uv 和 Python 3.12，媒体程序依赖由 runtime/requirements.lock 固定。macOS 13 兼容性、Apple 芯片运行时和正式签名包仍待验证。开发时运行 setup-signing.sh 创建本地签名身份，保留登录钥匙串中的身份和证书指纹文件。重建前退出旧版。

本地签名只用于开发验证，未做 Apple 公证。请勿向其他人分发开发私钥。安装器同时更新 SSH 启动器和应用内的离线运行时。需要 Xcode 命令行工具提供的 Python 3。先在两个原生架构的 Mac 上分别运行 `desktop/runtime/build-worker.sh`，将各自的 `desktop/.build/runtime/<架构>/` 连同摘要汇集到构建机同一路径。仅构建本机运行时时可显式使用 `VG_LOCAL_DEVELOPMENT=1`，该选项也会显示开发专用的仅密码模式开关，请勿用于常规部署。

```sh
desktop/setup-signing.sh
desktop/build-mac.sh
open "$HOME/Applications/Vijay Ghost Desktop.app"
```

点菜单栏幽灵图标查看状态。登录时自动启动和允许手机申请控制默认关闭。每次共享都需要连接密码，首次通过完整验证后 Mac 自动登记手机。控制模式另需辅助功能权限。关闭「允许手机申请控制」会断开当前控制会话。登录项由 macOS 管理，系统可能要求在「登录项」中批准。

### 状态与系统设置

打开菜单、切换应用或唤醒 Mac 时会重新读取系统状态。菜单打开或会话进行期间每秒刷新。当前进程只有同时通过录屏、辅助功能检查并允许手机申请控制时才显示「已开启」。如果已经允许申请但任一权限缺失，显示「未生效」。共享过程中系统返回录屏权限失效时会断开。控制会话在失去辅助功能授权时也会断开。

从菜单栏打开「远程连接设置」，按检查结果配置屏幕录制、连接密码、手机信任和登录启动，检查运行环境、SSH 启动器、供电和显示器，再点「重新检查」。在系统「共享」中限制远程登录和屏幕共享用户。远程登录服务已加载无法证明手机的具体 SSH 公钥已获授权，请在手机终端核验主机并测试该密钥。VNC 恢复状态仍需实测。

点击「允许手机申请控制」会同时检查录屏和辅助功能。缺少权限时只显示缺失项，不打开系统设置，也不自动继续之前的操作。手机发起连接时缺少权限，同样只提示。新申请需要补齐权限后再次点击。原先已开启的偏好在权限被撤销时显示未生效，仍可选择「关闭控制请求」。登录项需用户批准时，点击「待批准」进入系统设置。

打开菜单或等待授权期间，应用会对未生效的权限使用同一个可执行文件的新进程做只读复核。只有新进程已获权限、当前进程尚未生效时才提示「待重启」。可以点击「重新启动以应用权限」，共享时需先结束会话。重启后再次按系统返回结果显示状态。

登录项使用 SMAppService 查询，分别显示已开启、已关闭、待批准或未找到。手动加入的登录项会额外按应用路径检查，匹配时显示「已添加」，这不保证系统一定执行。该兼容检查使用已弃用的系统接口，无法读取列表时显示「未确认」。如果同名条目对应旧版应用，系统设置中的开关可能与当前进程获得的权限不同。

可用以下命令查看新进程读到的授权结果，不修改系统设置。

```sh
out=$(mktemp)
open -ngW "$HOME/Applications/Vijay Ghost Desktop.app" --stdout "$out" --args --check
cat "$out"
```

共享时菜单区分 Android App 和手机浏览器。设备类型表示接入方式，不能用作身份凭据。发送速率为每秒统计的视频 RTP 载荷，未计协议开销。延迟取自 RTCP 往返时间，建立连接后需要等首份报告。没有报告时显示「测量中」。屏幕最长边限制为 1024 像素，最高 20 fps，VP8 编码的目标码率上限为 850 kbps。

## 从手机 App 连接

请先按上方说明安装 Mac 应用并配置录屏。安装器写入 `~/.local/bin/vijay-desktop`，无需另装 uv 或保留源码即可连接。更新时一起替换应用和启动器，两者之间的本地采集协议要求 `VG-FRAMES 1`。

在 Mac 菜单栏选择「设置连接密码」，输入两次独立的 8 至 128 字符密码。请勿使用 SSH、Relay 或系统登录密码。要修改请验证旧密码。忘记时通过「忘记连接密码」验证 Mac 本机用户并重置，重置会撤销手机信任。更改密码前请先结束正在进行的共享。

在手机普通 SSH 机器卡片选择「远程桌面」，再选「仅查看」或「控制桌面」。首次使用请先通过终端验证目标主机并授权手机 SSH 公钥。WebRTC 连接要求 Relay 在线、Mac 处于唤醒状态且有可用的图形登录会话。手机和 Mac 都需要升级至支持密码的版本。旧版浏览器不再提供真实桌面共享。

1. 手机通过现有 SSH 会话或已授权的 SSH 密钥连接 Mac。堡垒机卡片没有桌面入口。
2. 每次 WebRTC 连接均需密码证明。Mac 发出随机挑战，手机用 PBKDF2-HMAC-SHA256 派生密钥并计算本次证明，设备密钥签署包含请求模式、挑战和设备公钥的消息。Mac 钥匙串保存随机盐和派生密钥。手机设置锁屏后可选择验证成功再安全保存。连续验证失败 5 次后，运行中的 Mac 应用暂停受理 60 秒。
3. 验证通过后，Mac 会自动登记手机，并以本机通知显示配对码和权限。只读设备申请控制时需重新验密、签名，并通过 Mac 控制开关和辅助功能权限检查。Mac 可同时记住多台手机。「已信任手机」按设备配对码列出权限范围，撤销信任会断开该设备。仍能通过 SSH 访问且知道当前密码的设备可再次通过验证并重新登记。要阻止访问，请更换连接密码并移除对应 SSH 公钥，另行检查系统共享授权。信任和连接密码是独立条件。
4. 手机显示 WebRTC 连接及首帧接收进度。点「断开」或在 Mac 菜单栏断开。每次共享最多 20 分钟。失败时可复制不含主机名、密码和连接报文的诊断信息。

手机自动选择通道。系统登录窗口或锁屏时可尝试通过 SSH 隧道使用 Mac 屏幕共享，按提示使用获准的 Mac 账号。传统 VNC 密码与 Mac 登录密码分开。恢复图形会话后，等待低延迟画面就绪，必要时点「切换到低延迟连接」。切换前请确认当前操作已完成。

在「管理桌面密码」分别管理密码。使用已保存密码前按提示解锁手机。明确拒绝后停止自动重试，请手动输入新密码并选择验证后更新。未设置手机锁屏时可仅本次输入。

如果手机提示 Mac 钥匙串未授权，请点 Mac 菜单栏的幽灵图标。选择菜单中显示的「授权读取连接密码」「授权读取已信任手机」或「授权保存已信任手机」，按系统提示完成授权，再从手机重新连接。授权保存时只会写回当前的信任记录，失败的登记或权限升级需要重新验证。

## 开发版连接策略

普通构建强制设备授权。只有显式设置 `VG_LOCAL_DEVELOPMENT=1` 构建的本地版本提供「仅密码验证 · 开发版」开关。开启后每次连接仍需通过 SSH、口令证明、设备签名和 Mac 系统权限检查。当前模式不要求设备已在信任列表，不会将新手机自动加入信任列表。此时撤销信任不会阻止持有正确密码的设备重新连接。如需限制访问，应关闭该模式并修改密码。关闭此模式后恢复设备授权。

## 多设备与连接记录

多台手机可同时观看，Mac 只采集一次屏幕并分别向各端发送。画面传输与编码按连接独立运行，慢速连接允许丢帧。控制席位只有一个，连接建立期间会预留。占用时手机可选择「改为仅查看」，按新会话重新验密。控制端断开后不会自动把权限转给其他手机。

在「当前连接」中查看每个会话的配对码、模式、时长、视频发送速率和往返延迟。点「断开」只结束这一条会话，不改变设备信任。菜单栏可以单独断开控制端，其他观看端继续工作。「连接记录」在本机保留最近 50 条已结束的连接尝试，可手动清空。不记录密码、桌面内容和输入消息。

## 电源与远程恢复

已验证的手机通过密码证明和设备签名后，客户端才尝试唤醒桌面，握手阶段空闲系统休眠断言最长 45 秒，等待显示器和可共享内容最长 8 秒。活跃共享期间持有空闲系统及显示器休眠断言，最后一个会话结束时释放。整机睡眠后的远程可达性依赖 macOS 的网络唤醒和现有网络路径。

MacBook 开盖使用或由 macOS 提供可用外接桌面的合盖场景属于待实机验收范围。已检测到不支持的合盖状态报告 `LID_CLOSED_NO_DISPLAY`，系统临界电量或温度保护报告 `BATTERY_CRITICAL`。锁屏状态报告 `USER_SESSION_LOCKED`，需通过系统屏幕共享登录。FileVault 解锁前的远程恢复无保证。

2026-12-18 在 Intel Mac mini 上通过了隔离的电源租约、环境分类和采集启动测试。实际显示器唤醒、整机睡眠、锁屏、重启后 VNC 恢复及 Apple Silicon 实机尚未验收，均为发布阻塞项。详见[发布验收表](../docs/testing/2026-12-18-zero-touch-remote-desktop.md)和[实机电源测试矩阵](../docs/testing/2026-12-18-remote-desktop-power-matrix.md)。

## 合成视频测试

在 desktop 目录执行以下命令，只播放测试画面，不采集真实桌面。

```sh
uv run --python 3.12 share.py --demo --local
swiftc -parse-as-library ConnectionPassword.swift TrustedPhone.swift DesktopStatusProtocol.swift TestTrustedPhone.swift -o .build/test-phone
.build/test-phone
swiftc -parse-as-library Screen.swift TrustedPhone.swift ConnectionPassword.swift DesktopStatusProtocol.swift DesktopEnvironment.swift DesktopPowerLease.swift Sessions.swift DesktopLog*.swift DesktopSessionLog.swift TestSessions.swift -o .build/test-sessions
.build/test-sessions
swiftc -parse-as-library Screen.swift TrustedPhone.swift ConnectionPassword.swift DesktopStatusProtocol.swift DesktopEnvironment.swift DesktopPowerLease.swift Sessions.swift DesktopLog*.swift DesktopSessionLog.swift TestCaptureStartup.swift -o .build/test-capture
.build/test-capture
```

## 本地检查

安装 Python Playwright 和 Chrome 后运行 `python3 test_desktop.py`，无需手机或录屏权限。测试覆盖合成视频、双向消息、错误来源拒绝、一次性页面与断开。页面里的 ms 是数据通道往返用时，无法代表画面端到端延迟。


## 签名升级与恢复

退出旧版后运行 `VG_BUILD_NUMBER=12 desktop/build-mac.sh`，每次升级使用高于已安装版本的整数构建号。目标固定为 `~/Applications/Vijay Ghost Desktop.app`。首次安装允许密码、信任和系统权限待设置。升级时须在新进程中通过密码、信任钥匙串、录屏以及运行时和启动器检查。升级前已有的辅助功能授权必须保留，仅查看且此前未授权的用户无需新增授权。失败时恢复旧应用和启动器。若安装进程中断，重新运行安装器会先处理 `~/Applications/.vijay-recovery`。遇到恢复冲突请保留目录，核对目标，避免覆盖其他文件。

正式构建在两个原生构建机均设置 `VG_RELEASE=1` 和 `VG_DEVELOPER_ID`（Developer ID Application 身份），重新生成两份媒体程序。打包机还需导出独立核实的十位 `VG_TEAM_ID`、已配置的 `VG_NOTARY_PROFILE` 和递增的 `VG_BUILD_NUMBER`。运行 `desktop/build-mac.sh` 将向 Apple 提交签名包、等待公证并装订票据，然后在本机安装。已有公证包可用 `VG_RELEASE=1 VG_TEAM_ID=已核实的团队编号 desktop/install-app.sh /完整路径/应用.app` 安装。不同签名身份之间禁止自动覆盖。
