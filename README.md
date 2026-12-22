# vijay ghost

vijay ghost（原 Mobile Relay）是基于官方 Termux 的 Android SSH 客户端，用单个 APK 完成动态口令注册、Relay 反向 SSH 隧道配置、开机恢复和高级终端访问。也可以从手机控制 Mac 桌面，或通过 SFTP 传输文件。当前登录与 Relay 适配面向已有的公司服务，使用相关功能需要对应账号和网络访问权限。

项目仓库：[hustwujing/vijay-ghost](https://github.com/hustwujing/vijay-ghost)。基于 [termux/termux-app](https://github.com/termux/termux-app) 开发，保留上游许可证及版权说明。

> vijay ghost 使用独立包名 `com.vghost`，可与现有 Termux 共存，不需要卸载或清除 Termux。首次安装独立版需要重新配置，两个 App 的账号、密钥和文件互不共享。内置 SSH、Python、tmux 运行时随 APK 更新；请在原 Termux 中使用 `pkg`/`apt` 安装其他软件，独立版不兼容官方 Termux 软件包及插件。手机回连服务使用本机 8023 端口，避免占用 Termux 默认的 8022。

## 构建

要求 JDK 17、Android SDK/NDK 29、Bash 5 和常用归档工具。国内网络默认使用阿里云 Maven 与 Termux 镜像，但所有 bootstrap 仍由固定上游提交和 SHA-256 校验约束。

```bash
bash scripts/build-mobile-relay-bootstrap.sh
JAVA_HOME=/path/to/jdk17 ./gradlew :app:assembleDebug
```

bootstrap 在构建期预装 `openssh`、`autossh`、`tmux`、`expect`、Python、coreutils、util-linux 和 procps；首次启动不会运行联网的 `pkg install`。

## 安全

- TOTP seed 使用 Android Keystore 的 AES/GCM 密钥加密，不写入 Termux HOME。
- 用户勾选后，AD 密码使用独立 Android Keystore 密钥加密保存。Relay 连接失效时自动认证；认证被拒绝会暂停自动尝试并保留已保存密码。普通权限拒绝不被直接判定为密码错误。可在设置中更新或明确删除密码。
- 动态口令在收到认证提示时生成；诊断仅记录固定的认证阶段和时间，不记录密码、口令或密钥。独立登录验证使用临时连接，不打断已有终端。
- WebView 只允许 Dashboard、biliapi 和企微 OAuth 的固定 HTTPS 主机。
- 发布签名材料只能放在 CI secret 或离线签名环境，禁止提交到仓库。

## Mac 远程桌面（实验版）

在普通 SSH 机器卡片点「远程桌面」，选择「仅查看」或「控制桌面」。手机检查 Mac 状态，优先使用 [Vijay Ghost Desktop](desktop/README.md) 的 WebRTC。登录窗口、锁屏或主通道不可用时，可在支持的情况下通过系统屏幕共享（VNC）恢复。主机身份或 SSH 密钥校验失败时请先修复 SSH。

1. 仅在获得授权的 Mac 和网络上使用。按[苹果说明](https://support.apple.com/zh-cn/guide/mac-help/mh11848/mac)在「系统设置 → 通用 → 共享」配置远程登录和屏幕共享。限制允许访问的用户。若由公司远程管理，请先联系管理员确认策略。
2. 优先使用获准屏幕共享的 Mac 本机账号。若服务器支持 Apple Remote Desktop（ARD），不需要另设 VNC 密码。只有使用传统 VNC 认证时才设置独立的 8 位随机 ASCII 密码，不要复用系统、SSH 或 Relay 密码。传统 VNC 密码能力有限，开启系统共享可能使局域网其他设备也能访问该服务。请限制来源，不要将 5900 端口映射到公网。
3. 在手机上首次通过「终端」完成 SSH 主机核验和手机公钥授权。VNC 按机器选定的 SSH 路径登录该 Mac，在已认证的 SSH 隧道内访问目标机自身的 127.0.0.1:5900。要求目标 SSH 服务允许该转发。失败时不会切换 SSH 路径或直接连接 5900 端口。
4. WebRTC 使用单独设置的桌面连接密码。VNC 提示「登录 Mac」时，核对预填的用户名并输入该 Mac 账号的登录密码。若显示「独立 VNC 密码」，请勿在此输入 Mac 登录密码。仅查看是客户端输入限制。VNC 的授权和并发由 Mac 系统管理，不继承 WebRTC 端的信任设备、连接密码或单控制端规则。
5. 点悬浮球「☰」查看当前模式和连接详情。低延迟连接使用 WebRTC，兼容连接使用 VNC。兼容连接可用时，低延迟预检超时不代表当前桌面已经断开。解锁 Mac 后可保持连接，等待自动切换或从连接详情手动重试。切换成功后，画面和操作由 WebRTC 接管。为避免系统屏幕共享断开时立即锁屏，原 VNC 连接仅保留登录状态，随本次桌面会话一起关闭。退出后 Mac 可能自动锁屏。

手机可以截取远程桌面、连接详情、文件树和传输进度。截屏可能包含远端画面、文件名和路径，分享前请检查。应用内的桌面密码弹窗、凭据管理、动态口令密钥弹窗及备份页继续限制截屏。

### 用手机操作 Mac

首次控制默认使用触摸板。竖屏时触摸板在桌面下方，横屏时在右侧。手指在触摸板上操作鼠标，在桌面画面上调整视口。想直接点画面中的按钮时，请在「☰」切到「直接触摸」。

| 操作 | 触摸板模式 | 直接触摸模式 |
|---|---|---|
| 单击与双击 | 在触摸板上滑动定位，再单指轻点或双击 | 在画面上轻点或双击目标 |
| 右键 | 双指轻点触摸板 | 使用快捷栏的右键按钮 |
| 拖动窗口 | 长按触摸板约半秒，再滑动，松手释放 | 长按画面中的标题栏再拖动 |
| 平移放大的桌面 | 单指拖动画面 | 双指拖动画面 |

- 触摸板支持双指捏合和惯性滚动，三指横滑切回上个应用。点「☰ → 指针设置」调整灵敏度和加速。只有直接触摸模式显示独立的左右键按钮。
- 在画面上双指捏合缩放。放大后点小地图跳转，拖动方框微调，停止操作约 3 秒后小地图淡出。点「适应屏幕」恢复完整画面。仅查看模式也可单指平移画面。
- 小字看不清时打开「放大镜」。它跟随鼠标，两种连接都能使用。WebRTC 自动画质会在放大时请求文字优先，省流量模式保持原设置。
- 重连同一台 Mac 时会恢复操作模式、缩放比例和上次视口中心。快捷栏支持按横竖屏分别调整布局。

### 工作区与快速入口

新版首页可搜索机器、会话、文件任务和命令，在「我的机器 → 管理」整理分组、设置机器常用命令、添加手机桌面快捷方式。文件树长按可预览文件或下载文件夹，上传文件夹见「⋯」。应用更新页可查看各台 Mac 的最近版本报告。

构建 33 新增窗口聚焦、视口高清增强、鼠标定位、组合键、可调触摸板和显示器预览。操作入口、适用条件、传输冲突与验收步骤见[构建 33 工作区评审](docs/testing/2026-12-22-workspace-review.md)。

### 窗口与键盘

Mac 构建 31 配合新版手机端可在「☰ → 切换窗口」选择当前显示器上的应用窗口。点「更多」选择自动、视频、阅读或代码，快捷栏保持原三键位置。在「自定义快捷栏」中可置顶键盘快捷键。详见[本轮功能整合与真机验收](docs/testing/2026-12-22-integration-review.md)。

「连接详情」可查看桌面连接、回连和 Mac 状态。支持时可从「诊断日志」导出本次双端诊断。设置里的「连接与诊断」提供桌面客户端版本和近 30 天接收流量。

主界面快捷栏提供键盘、放大镜、原始大小和窗口三键。「☰」用于切换模式或调整设置，长按悬浮球可单独打开窗口菜单。触摸板模式下，「上个应用」切回最近使用的应用，「总览」打开 Mac 调度中心供你选择窗口。VNC 的「总览」使用 Control + ↑，效果取决于 Mac 的键盘设置。

低延迟控制时，先选中一个普通窗口。短按绿键最大化或还原，长按进入 macOS 原生全屏。全屏下绿键显示「退出全屏」，短按和长按都能退出全屏。黄键最小化，长按红键关闭，在触发前移出按钮可取消。全屏时关闭或最小化会先退出全屏。主界面与窗口菜单同步显示前台窗口的可用操作。显示「确认中」或「无窗口」时，先点选可操作的窗口。兼容连接通过 ⌘M 和 ⌘W 操作，部分应用会关闭当前标签页，最大化和全屏需低延迟连接。

**放映控制**需要配套的手机端和 Mac 构建 30。使用 WebRTC 控制时，手机约每秒检查一次当前共享屏幕上的前台窗口。识别到放映后，窗口三键自动变为「结束放映」「上一步」「下一步」，分别发送 Esc、左方向键和右方向键。退出放映或切回其他应用后，会根据前台窗口状态恢复按钮。请先确保放映画面有键盘焦点，按键效果由当前应用决定。

VNC 或未识别的放映可点「☰」或长按悬浮球，手动选择「放映控制」。选择「窗口控制」只切换按钮，不发送 Esc。手动选择在同一场景内优先，切换连接时保留。Mac 确认放映仍在前台时会阻止对底层文稿执行窗口操作。

低延迟连接识别到可编辑输入框后会尝试自动弹出键盘。兼容连接或应用未被识别时，点主界面快捷栏的「键盘」。直接输入英文，中文选词后上屏，回车和退格直接作用于 Mac。收起键盘后恢复原视口。

打开键盘时保留触摸板和快捷按钮，优先缩小远程画面。空间不足时触摸板会相应缩小。点「收起」、再点触摸板上方的「键盘」或通过系统收起输入法，均可恢复布局。VNC 安全输入有内容时，按回车发送后会自动收起键盘，无需等待切换到 WebRTC。这只表示已发送回车，登录结果请看 Mac 画面。

左右滑动快捷键栏可找到 ⌘C、⌘X、⌘V、⌘A、⌘Z 和 ⌘Tab。修饰键轻点一次作用于下一键，快速双击锁定，再点解除。低延迟连接收到 Mac 的操作确认后，会短暂显示「已复制」「已剪切」或「已粘贴」。部分应用无法确认粘贴结果，请查看输入框后再决定是否重试。

VNC 优先协商 ARD 账号认证，仅在未提供 ARD 时使用标准 VNC 密码认证，不会把账号密码转交第二种认证方式。只提供无密码认证的服务会被拒绝。休眠、锁屏、注销和重启后的登录行为取决于系统状态，尚未完成真实 Mac 验证。连接失败可复制不含主机地址和密码的诊断码。

在「管理桌面密码」管理已保存的密码。保存和使用前按提示解锁手机，密码被明确拒绝后需重新输入并验证。撤销手机信任会断开该设备，仍有 SSH 访问权且知道当前连接密码的手机可重新登记。设备遗失时请同时更换连接密码、移除对应 SSH 公钥并检查系统共享账号。

FileVault 开机解锁前、整机睡眠或合盖无可用桌面时，不能保证远程连接。最新实测范围见[真机验收记录](docs/testing/2026-12-21-device-acceptance.md)，发布前另查[发布验收表](docs/testing/2026-12-18-zero-touch-remote-desktop.md)。

## 手机与电脑互传文件

在普通 SSH 机器卡片点「文件」。先通过终端核验主机并授权手机公钥，目标账号还需要能使用 SFTP。无需电脑回连手机，也无需先连上远程桌面。

- 轻点文件夹展开或收起，可同时展开多个分支。顶部路径指向当前上传目录，点其中一级可返回并定位到该目录。长按已展开的文件夹可将其设为当前目录。
- 轻点文件可跨目录多选，再点一次取消。折叠目录会保留选择。长按文件查看完整路径，右上角「…」可查看已选文件、取消全部选择、刷新当前目录或显示隐藏文件。
- 选择要下载的文件并点「下载」。在「传输」页查看任务，点「文件树」返回。下载完成时文件保存在应用内。Android 10 及以上可点「保存并打开文件夹」，将副本保存到手机公共「下载」目录并进入该目录。再次点「打开下载文件夹」可查看已保存的文件。要自行选择位置或使用较早版本的 Android，请点「另存为」。点「删除应用内副本」会先显示文件名和删除范围。确认后只移除应用内副本和传输记录，无需等待其他下载完成。远端原件与另存的文件都会保留。若尚未另存，请先保存到手机。打开 APK 前请核对来源、大小和 SHA-256，确认签名与现有版本一致后再安装。

点「上传」可以多选本机文件。传输卡片显示进度条、百分比、已传大小、总大小、速度和预计剩余时间。下载估时按剩余数据量和近期速度计算。达到 100% 后，文件页和通知栏会单独显示校验阶段。请等到「已完成」再打开文件。

在「传输」按状态筛选，再点「批量操作」暂停、继续、重试或清理。删除已完成记录也会删除应用内副本，未另存的文件需重新下载。多个任务可以并发运行。

暂停后点「继续」。正常暂停的下载会先在手机核对断点，再从缺失位置请求数据。进程异常结束后，尚未保存校验记录的部分需要与远端重新比对。校验中断后需重新校验。后台中断后回到同一机器的文件页点「继续」，上传时可能需要重新选择原文件。任务和应用内下载副本从任务创建起保留 24 小时，到期在下次打开文件页时清理。无法确认归属的远端临时文件会保留并提示核对。

### 快速校验与后台传输

手机在接收文件时计算 SHA-256。对于至少 256 KiB 的下载，应用优先通过第二条严格核验主机的 SSH 连接，在目标机运行固定的只读校验程序。它使用目标机已有的 `/usr/bin/python3`，无需安装 Mac 客户端。相对路径通过标准输入传入，程序只回传进度和摘要。小文件或不支持该程序的主机会经原 SFTP 连接再次读取文件比对，可能额外消耗相当于文件大小的流量。摘要不匹配时不会发布文件。

校验期间继续使用前台服务，并按进度续期有时限的 CPU 唤醒锁，不要求屏幕常亮。普通切后台不会主动取消任务。若系统强制停止应用或网络中断，回到「文件 → 传输」查看任务状态。

### 文件夹提示「缺少访问权限」

轻点「查看解决办法」。如果只需互传文件，可选「改用传输目录」，确认顶部路径是「主目录 › Vijay-Transfer」再点「上传」。这个操作不会重定向之前的任务。没有这个目录时，在 Mac 菜单栏选择 Vijay Ghost →「检查文件访问…」→「准备传输文件夹」，用同一个账号回到手机文件树主目录，在「…」里刷新。

如果必须访问 Mac 的下载、桌面或文稿，先核对 SSH 账号和目录权限。macOS 还可能限制远程登录服务对这些目录的访问。按 [Mac 文件访问说明](desktop/README.md#远程文件访问)检查后再选「重试原操作」。其他 SSH 主机请检查远端文件系统权限。

## 连接恢复与剪贴板

桌面已连接时，手机检测到网络中断会暂停输入并尝试恢复，最多 5 次。原来使用 VPN 时请先恢复 VPN。认证或主机校验失败需要手动处理。出现无法判定原因的断开时，请检查网络再手动重连。

低延迟控制会话默认开启双向纯文本同步，可在「☰」中按机器关闭。仅查看和兼容连接不自动同步。同步只更新剪贴板，粘贴仍需你主动操作。

- **手机到 Mac**。在手机其他应用复制文字，回到同一条仍在线的远程桌面，看到「已同步到 Mac」后按 ⌘V。
- **Mac 到手机**。在 Mac 复制文字，保持手机远程桌面在前台，看到「已同步到手机」后再切到手机应用粘贴。若使用手机快捷键复制，界面会合并相邻提示，看到「已复制」后请多等一两秒。
- **两端都复制过**。提示卡会问「同步哪一端的剪贴板？」选择手机或 Mac 会替换另一端的内容。「跳过，分别保留」让两边维持原样。卡片不显示正文。
- **关闭或重连**。手机在后台时暂停传输。回到同一控制会话会比较两端的变化。重新连接、切换机器或重新开启同步时，只记录当前状态，不补发旧内容。

仅同步不超过 64 KiB 的 UTF-8 普通文本。部分 Mac 办公软件复制时会附带 RTF 等格式，客户端只取可识别的纯文本副本。文件、独立链接和不支持的格式不会自动传输。

系统敏感标记和常见秘密格式会被过滤，仍可能漏掉未标记的敏感文字。处理保密内容前请关闭同步。两端客户端和 Mac 媒体程序需要一起更新。

## 设置与页面导航

设置分为「账号与安全」「连接与会话」「数据与应用」。手机回连、诊断、后台运行与终端设置在「连接与会话」中，备份和应用更新在「数据与应用」中。详见[Android 逐页说明与验收](docs/testing/2026-12-21-android-interface.md)。

## 手机回连端口

打开「设置 → 连接与诊断 → 手机回连端口」。默认动态分配。选择固定端口后输入 1 至 65535 的端口号，点「检测并保存」。检测使用当前已登录的 Relay 会话申请该端口，并验证转发后的手机 SSH 主机身份。申请失败或验证未通过时保留原配置。固定端口在回连断开期间不会被预留，再次连接时可能被占用或被 Relay 拒绝。此时可改用其他端口或恢复动态分配。切换成功后记得更新电脑使用的端口。

手动重试期间页面显示正在验证，等本轮回连检查完成后再显示结果。未检测到 VPN 但回连已验证时，VPN 状态仅供参考。

## 连接方式

注册动态口令后新增快捷方式，明确选择类型：

- **公司堡垒机**：仅支持终端，不提供远程桌面、桌面探测或文件入口，不在堡垒机安装桌面客户端。填写名称和堡垒机机器名。应用登录 Relay 后自动执行 `s 机器名` 并交还交互终端。无需填写目标账号密码，也不会向堡垒机安装手机公钥。
- **普通 Linux / Mac**：填写主机地址和目标登录账号。经 Relay 转发连接，首次输入目标密码；同意后安装本手机公钥并验证免密连接。Mac 需启用“远程登录”，目标机必须允许当前账号 SSH 登录。目标密码不会保存。
- **局域网直连（SSH）** 适用于手机开热点、电脑连接热点，或两者在可互访的局域网。建议单独新增机器，保留已有的 Relay 卡片。填写电脑的局域网 IPv4 地址和登录账号。支持 10.0.0.0/8、172.16.0.0/12、192.168.0.0/16、100.64.0.0/10、169.254.0.0/16，以及手机当前 Wi-Fi、热点或以太网接口的其他直连子网。其他直连子网在连接前重新检查，离开该网络后卡片仍保留。先打开终端，对照电脑上的主机公钥指纹确认身份。热点重新分配地址后请重新核对，指纹不符时停止连接。

直连模式仍要求手机登录 Relay，手机回连和堡垒机照常使用 Relay。选中直连机器时，手机直接向电脑的 22 端口建立 SSH，终端、文件和桌面预检均使用这条路径。VPN 需要允许设备间通信，WebRTC 媒体还需要双方网络可达。切换已有机器的连接方式会改变凭据对应的目标，建议保留原卡片并另建直连卡片。

堡垒机卡片显示终端会话状态。发起连接时显示蓝色「连接中」，识别到包含目标机器名的常见 Shell 提示符且终端仍运行时显示绿色「已连接」，并记录最近成功连接时间。连接失败显示红色，会话结束或无法确认时显示灰色「状态未知」。新会话同时检查终端渲染后的可见提示符。约 15 秒内无法确认时显示「状态未知」，不阻塞实际登录。自定义提示符或机器别名可能无法匹配，仍可正常使用终端。状态仅供操作参考，无法证明主机实时在线或身份可信。刷新首页不会为堡垒机发起额外登录或执行探测命令。

点按堡垒机状态可手动检测一次。已有已确认终端时仅检查该会话是否仍运行。没有已确认会话时，复用当前 Relay 主连接，临时进入堡垒机菜单并发送一次 `s 机器名`。识别到目标提示符后即关闭测试通道，不向目标 Shell 发送命令。这次连接可能出现在公司登录审计中。绿色「可连接」只保留约一分钟，不计入正式连接历史。退回菜单、访问受限、需要交互、检测超时、目标未响应分别提示。检测过程不记录终端文本，无法核对目标机器名时不会显示绿色。

首页以机器卡片展示连接，点击右上角“＋”添加机器，卡片“⋯”编辑。旧快捷方式保留为普通 SSH 类型；原先填成普通主机的堡垒机，请在编辑页改成“公司堡垒机”。

账号成功连接后，首页显示当前动态口令、剩余秒数和进度条，按口令配置周期自动更新。可一键复制当前口令用于其他设备；进入后台或设置页时清除显示，返回首页按当前时间刷新。断线弹窗的“立即重试”会请求后台重连；认证被拒绝时需先查看诊断，不会无限提交同一份凭据。

Relay 密码与注册时 AD 密码相同。若之前没有选择保存，第一次建立 Relay 连接会在应用内询问，可勾选加密保存。右上角设置中可管理登录凭证、重新配置账号、管理登录手机的公钥和打开高级终端。更换账号需重新注册对应动态口令。终端打开时自动显示键盘，底部“显示 / 收起键盘”可随时再次唤起。

账号“已配置”与通道在线状态独立。首页和终端的连线图标只有在经 Relay 回连并验证手机 SSH 主机身份后才亮绿；灰色表示未连接，橙色表示检测未通过。点按图标查看最近检测和分配端口。检测仅在界面位于前台时进行，不读取密码。同一账号、目标和快捷方式再次连接时可复用仍在运行的终端会话。

“管理登录手机的公钥”用于授权电脑反向登录手机，与手机登录目标机器的公钥相互独立。

设置 → 账号与安全 → 动态口令密钥，可在确认后复制 Base32 密钥，或复制包含算法、位数和时间间隔的完整 `otpauth://` 配置。电脑端 `bili-totp setup --manual -a <账号>` 可接收这两种形式。密钥不在页面上显示，复制内容标记为敏感；应用会尝试在 60 秒后清除自身复制的内容，并在返回应用时补做过期清理，不会覆盖用户后来复制的其他内容。系统可能限制后台剪贴板访问，不能依赖定时清理代替自行保管密钥。

## 上游与许可证

VNC 页面使用 [noVNC 1.7.0](https://www.npmjs.com/package/@novnc/novnc/v/1.7.0)，APK 内含未修改的 core、vendor、作者与[许可证](app/src/main/assets/vnc/novnc/LICENSE.txt)。来源和验证说明见 [VNC 开发说明](docs/vnc.md)。

本项目继承 Termux 的 GPLv3 许可。上游源码、版权声明和许可证保留在仓库中；修改版本分发时必须同时提供对应源码。上游同步流程见 [`docs/upstream-sync.md`](docs/upstream-sync.md)。

---

# Termux application

[![Build status](https://github.com/termux/termux-app/workflows/Build/badge.svg)](https://github.com/termux/termux-app/actions)
[![Testing status](https://github.com/termux/termux-app/workflows/Unit%20tests/badge.svg)](https://github.com/termux/termux-app/actions)
[![Join the chat at https://gitter.im/termux/termux](https://badges.gitter.im/termux/termux.svg)](https://gitter.im/termux/termux)
[![Join the Termux discord server](https://img.shields.io/discord/641256914684084234.svg?label=&logo=discord&logoColor=ffffff&color=5865F2)](https://discord.gg/HXpF69X)
[![Termux library releases at Jitpack](https://jitpack.io/v/termux/termux-app.svg)](https://jitpack.io/#termux/termux-app)


[Termux](https://termux.dev) is an Android terminal application and Linux environment.

Note that this repository is for the app itself (the user interface and the terminal emulation). For the packages installable inside the app, see [termux/termux-packages](https://github.com/termux/termux-packages).

Quick how-to about Termux package management is available at [Package Management](https://github.com/termux/termux-packages/wiki/Package-Management). It also has info on how to fix **`repository is under maintenance or down`** errors when running `apt` or `pkg` commands.

**We are looking for Termux Android application maintainers.**

***

**NOTICE: Termux may be unstable on Android 12+.** Android OS will kill any (phantom) processes greater than 32 (limit is for all apps combined) and also kill any processes using excessive CPU. You may get `[Process completed (signal 9) - press Enter]` message in the terminal without actually exiting the shell process yourself. Check the related issue [#2366](https://github.com/termux/termux-app/issues/2366), [issue tracker](https://issuetracker.google.com/u/1/issues/205156966), [phantom cached and empty processes docs](https://github.com/agnostic-apollo/Android-Docs/blob/master/en/docs/apps/processes/phantom-cached-and-empty-processes.md) and [this TLDR comment](https://github.com/termux/termux-app/issues/2366#issuecomment-1237468220) on how to disable trimming of phantom and excessive cpu usage processes. A proper docs page will be added later. An option to disable the killing should be available in Android 12L or 13, so upgrade at your own risk if you are on Android 11, specially if you are not rooted.

***

## Contents
- [Termux App and Plugins](#termux-app-and-plugins)
- [Installation](#installation)
- [Uninstallation](#uninstallation)
- [Important Links](#important-links)
- [Debugging](#debugging)
- [For Maintainers and Contributors](#for-maintainers-and-contributors)
- [Forking](#forking)
- [Sponsors and Funders](#sponsors-and-funders)
##



## Termux App and Plugins

The core [Termux](https://github.com/termux/termux-app) app comes with the following optional plugin apps.

- [Termux:API](https://github.com/termux/termux-api)
- [Termux:Boot](https://github.com/termux/termux-boot)
- [Termux:Float](https://github.com/termux/termux-float)
- [Termux:Styling](https://github.com/termux/termux-styling)
- [Termux:Tasker](https://github.com/termux/termux-tasker)
- [Termux:Widget](https://github.com/termux/termux-widget)
##



## Installation

Latest version is `v0.118.3`.

**NOTICE: It is highly recommended that you update to `v0.118.0` or higher ASAP for various bug fixes, including a critical world-readable vulnerability reported [here](https://termux.github.io/general/2022/02/15/termux-apps-vulnerability-disclosures.html). See [below](#google-play-store-experimental-branch) for information regarding Termux on Google Play.**

Termux can be obtained through various sources listed below for **only** Android `>= 7` with full support for apps and packages.

Support for both app and packages was dropped for Android `5` and `6` on [2020-01-01](https://www.reddit.com/r/termux/comments/dnzdbs/end_of_android56_support_on_20200101/) at `v0.83`, however it was re-added just for the app *without any support for package updates* on [2022-05-24](https://github.com/termux/termux-app/pull/2740) via the [GitHub](#github) sources. Check [here](https://github.com/termux/termux-app/wiki/Termux-on-android-5-or-6) for the details.

The APK files of different sources are signed with different signature keys. The `Termux` app and all its plugins use the same [`sharedUserId`](https://developer.android.com/guide/topics/manifest/manifest-element) `com.termux` and so all their APKs installed on a device must have been signed with the same signature key to work together and so they must all be installed from the same source. Do not attempt to mix them together, i.e do not try to install an app or plugin from `F-Droid` and another one from a different source like `GitHub`. Android Package Manager will also normally not allow installation of APKs with different signatures and you will get errors on installation like `App not installed`, `Failed to install due to an unknown error`, `INSTALL_FAILED_UPDATE_INCOMPATIBLE`, `INSTALL_FAILED_SHARED_USER_INCOMPATIBLE`, `signatures do not match previously installed version`, etc. This restriction can be bypassed with root or with custom roms.

If you wish to install from a different source, then you must **uninstall any and all existing Termux or its plugin app APKs** from your device first, then install all new APKs from the same new source. Check [Uninstallation](#uninstallation) section for details. You may also want to consider [Backing up Termux](https://wiki.termux.dev/wiki/Backing_up_Termux) before the uninstallation so that you can restore it after re-installing from Termux different source.

In the following paragraphs, *"bootstrap"* refers to the minimal packages that are shipped with the `termux-app` itself to start a working shell environment. Its zips are built and released [here](https://github.com/termux/termux-packages/releases).

### F-Droid

Termux application can be obtained from `F-Droid` from [here](https://f-droid.org/en/packages/com.termux/).

You **do not** need to download the `F-Droid` app (via the `Download F-Droid` link) to install Termux. You can download the Termux APK directly from the site by clicking the `Download APK` link at the bottom of each version section.

It usually takes a few days (or even a week or more) for updates to be available on `F-Droid` once an update has been released on `GitHub`. The `F-Droid` releases are built and published by `F-Droid` once they [detect](https://gitlab.com/fdroid/fdroiddata/-/blob/master/metadata/com.termux.yml) a new `GitHub` release. The Termux maintainers **do not** have any control over the building and publishing of the Termux apps on `F-Droid`. Moreover, the Termux maintainers also do not have access to the APK signing keys of `F-Droid` releases, so we cannot release an APK ourselves on `GitHub` that would be compatible with `F-Droid` releases.

The `F-Droid` app often may not notify you of updates and you will manually have to do a pull down swipe action in the `Updates` tab of the app for it to check updates. Make sure battery optimizations are disabled for the app, check https://dontkillmyapp.com/ for details on how to do that.

Only a universal APK is released, which will work on all supported architectures. The APK and bootstrap installation size will be `~180MB`. `F-Droid` does [not support](https://github.com/termux/termux-app/pull/1904) architecture specific APKs.

### GitHub

Termux application can be obtained on `GitHub` either from [`GitHub Releases`](https://github.com/termux/termux-app/releases) for version `>= 0.118.0` or from [`GitHub Build Action`](https://github.com/termux/termux-app/actions/workflows/debug_build.yml?query=branch%3Amaster+event%3Apush) workflows. **For android `>= 7`, only install `apt-android-7` variants. For android `5` and `6`, only install `apt-android-5` variants.**

The APKs for `GitHub Releases` will be listed under `Assets` drop-down of a release. These are automatically attached when a new version is released.

The APKs for `GitHub Build` action workflows will be listed under `Artifacts` section of a workflow run. These are created for each commit/push done to the repository and can be used by users who don't want to wait for releases and want to try out the latest features immediately or want to test their pull requests. Note that for action workflows, you need to be [**logged into a `GitHub` account**](https://github.com/login) for the `Artifacts` links to be enabled/clickable. If you are using the [`GitHub` app](https://github.com/mobile), then make sure to open workflow link in a browser like Chrome or Firefox that has your GitHub account logged in since the in-app browser may not be logged in.

The APKs for both of these are [`debuggable`](https://developer.android.com/studio/debug) and are compatible with each other but they are not compatible with other sources.

Both universal and architecture specific APKs are released. The APK and bootstrap installation size will be `~180MB` if using universal and `~120MB` if using architecture specific. Check [here](https://github.com/termux/termux-app/issues/2153) for details.

**Security warning**: APK files on GitHub are signed with a test key that has been [shared with community](https://github.com/termux/termux-app/blob/master/app/testkey_untrusted.jks). This IS NOT an official developer key and everyone can use it to generate releases for own testing. Be very careful when using Termux GitHub builds obtained elsewhere except https://github.com/termux/termux-app. Everyone is able to use it to forge a malicious Termux update installable over the GitHub build. Think twice about installing Termux builds distributed via Telegram or other social media. If your device get caught by malware, we will not be able to help you.

The [test key](https://github.com/termux/termux-app/blob/master/app/testkey_untrusted.jks) shall not be used to impersonate @termux and can't be used for this anyway. This key is not trusted by us and it is quite easy to detect its use in user generated content.

<details>
<summary>Keystore information</summary>

```
Alias name: alias
Creation date: Oct 4, 2019
Entry type: PrivateKeyEntry
Certificate chain length: 1
Certificate[1]:
Owner: CN=APK Signer, OU=Earth, O=Earth
Issuer: CN=APK Signer, OU=Earth, O=Earth
Serial number: 29be297b
Valid from: Wed Sep 04 02:03:24 EEST 2019 until: Tue Oct 26 02:03:24 EEST 2049
Certificate fingerprints:
         SHA1: 51:79:55:EA:BF:69:FC:05:7C:41:C7:D3:79:DB:BC:EF:20:AD:85:F2
         SHA256: B6:DA:01:48:0E:EF:D5:FB:F2:CD:37:71:B8:D1:02:1E:C7:91:30:4B:DD:6C:4B:F4:1D:3F:AA:BA:D4:8E:E5:E1
Signature algorithm name: SHA1withRSA (disabled)
Subject Public Key Algorithm: 2048-bit RSA key
Version: 3
```

</details>

### Google Play Store **(Experimental branch)**

There is currently a build of Termux available on Google Play for Android 11+ devices, with extensive adjustments in order to pass policy requirements there. This is under development and has missing functionality and bugs (see [here](https://github.com/termux-play-store/) for status updates) compared to the stable F-Droid build, which is why most users who can should still use F-Droid or GitHub build as mentioned above.

Currently, Google Play will try to update installations away from F-Droid ones. Updating will still fail as [sharedUserId](https://developer.android.com/guide/topics/manifest/manifest-element#uid) has been removed. A planned 0.118.1 F-Droid release will fix this by setting a higher version code than used for the PlayStore app. Meanwhile, to prevent Google Play from attempting to download and then fail to install the Google Play releases over existing installations, you can open the Termux apps pages on Google Play and then click on the 3 dots options button in the top right and then disable the Enable auto update toggle. However, the Termux apps updates will still show in the PlayStore app updates list.

If you want to help out with testing the Google Play build (or cannot install Termux from other sources), be aware that it's built from a separate repository (https://github.com/termux-play-store/) - be sure to report issues [there](https://github.com/termux-play-store/termux-issues/issues/new/choose), as any issues encountered might very well be specific to that repository.

## Uninstallation

Uninstallation may be required if a user doesn't want Termux installed in their device anymore or is switching to a different [install source](#installation). You may also want to consider [Backing up Termux](https://wiki.termux.com/wiki/Backing_up_Termux) before the uninstallation.

To uninstall Termux completely, you must uninstall **any and all existing Termux or its plugin app APKs** listed in [Termux App and Plugins](#termux-app-and-plugins).

Go to `Android Settings` -> `Applications` and then look for those apps. You can also use the search feature if it’s available on your device and search `termux` in the applications list.

Even if you think you have not installed any of the plugins, it's strongly suggested to go through the application list in Android settings and double-check.
##



## Important Links

### Community
All community links are available [here](https://wiki.termux.com/wiki/Community).

The main ones are the following.

- [Termux Reddit community](https://reddit.com/r/termux)
- [Termux User Matrix Channel](https://matrix.to/#/#termux_termux:gitter.im) ([Gitter](https://gitter.im/termux/termux))
- [Termux Dev Matrix Channel](https://matrix.to/#/#termux_dev:gitter.im) ([Gitter](https://gitter.im/termux/dev))
- [Termux X (Twitter)](https://twitter.com/termuxdevs)
- [Termux Support Email](mailto:support@termux.dev)

### Wikis

- [Termux Wiki](https://wiki.termux.com/wiki/)
- [Termux App Wiki](https://github.com/termux/termux-app/wiki)
- [Termux Packages Wiki](https://github.com/termux/termux-packages/wiki)

### Miscellaneous
- [FAQ](https://wiki.termux.com/wiki/FAQ)
- [Termux File System Layout](https://github.com/termux/termux-packages/wiki/Termux-file-system-layout)
- [Differences From Linux](https://wiki.termux.com/wiki/Differences_from_Linux)
- [Package Management](https://wiki.termux.com/wiki/Package_Management)
- [Remote Access](https://wiki.termux.com/wiki/Remote_Access)
- [Backing up Termux](https://wiki.termux.com/wiki/Backing_up_Termux)
- [Terminal Settings](https://wiki.termux.com/wiki/Terminal_Settings)
- [Touch Keyboard](https://wiki.termux.com/wiki/Touch_Keyboard)
- [Android Storage and Sharing Data with Other Apps](https://wiki.termux.com/wiki/Internal_and_external_storage)
- [Android APIs](https://wiki.termux.com/wiki/Termux:API)
- [Moved Termux Packages Hosting From Bintray to IPFS](https://github.com/termux/termux-packages/issues/6348)
- [Running Commands in Termux From Other Apps via `RUN_COMMAND` intent](https://github.com/termux/termux-app/wiki/RUN_COMMAND-Intent)
- [Termux and Android 10](https://github.com/termux/termux-packages/wiki/Termux-and-Android-10)


### Terminal

<details>
<summary></summary>

### Terminal resources

- [XTerm control sequences](https://invisible-island.net/xterm/ctlseqs/ctlseqs.html)
- [vt100.net](https://vt100.net/)
- [Terminal codes (ANSI and terminfo equivalents)](https://wiki.bash-hackers.org/scripting/terminalcodes)

### Terminal emulators

- VTE (libvte): Terminal emulator widget for GTK+, mainly used in gnome-terminal. [Source](https://github.com/GNOME/vte), [Open Issues](https://bugzilla.gnome.org/buglist.cgi?quicksearch=product%3A%22vte%22+), and [All (including closed) issues](https://bugzilla.gnome.org/buglist.cgi?bug_status=RESOLVED&bug_status=VERIFIED&chfield=resolution&chfieldfrom=-2000d&chfieldvalue=FIXED&product=vte&resolution=FIXED).

- iTerm 2: OS X terminal application. [Source](https://github.com/gnachman/iTerm2), [Issues](https://gitlab.com/gnachman/iterm2/issues) and [Documentation](https://iterm2.com/documentation.html) (which includes [iTerm2 proprietary escape codes](https://iterm2.com/documentation-escape-codes.html)).

- Konsole: KDE terminal application. [Source](https://projects.kde.org/projects/kde/applications/konsole/repository), in particular [tests](https://projects.kde.org/projects/kde/applications/konsole/repository/revisions/master/show/tests), [Bugs](https://bugs.kde.org/buglist.cgi?bug_severity=critical&bug_severity=grave&bug_severity=major&bug_severity=crash&bug_severity=normal&bug_severity=minor&bug_status=UNCONFIRMED&bug_status=NEW&bug_status=ASSIGNED&bug_status=REOPENED&product=konsole) and [Wishes](https://bugs.kde.org/buglist.cgi?bug_severity=wishlist&bug_status=UNCONFIRMED&bug_status=NEW&bug_status=ASSIGNED&bug_status=REOPENED&product=konsole).

- hterm: JavaScript terminal implementation from Chromium. [Source](https://github.com/chromium/hterm), including [tests](https://github.com/chromium/hterm/blob/master/js/hterm_vt_tests.js), and [Google group](https://groups.google.com/a/chromium.org/forum/#!forum/chromium-hterm).

- xterm: The grandfather of terminal emulators. [Source](https://invisible-island.net/datafiles/release/xterm.tar.gz).

- Connectbot: Android SSH client. [Source](https://github.com/connectbot/connectbot)

- Android Terminal Emulator: Android terminal app which Termux terminal handling is based on. Inactive. [Source](https://github.com/jackpal/Android-Terminal-Emulator).
</details>

##



### Debugging

You can help debug problems of the `Termux` app and its plugins by setting appropriate `logcat` `Log Level` in `Termux` app settings -> `<APP_NAME>` -> `Debugging` -> `Log Level` (Requires `Termux` app version `>= 0.118.0`). The `Log Level` defaults to `Normal` and log level `Verbose` currently logs additional information. Its best to revert log level to `Normal` after you have finished debugging since private data may otherwise be passed to `logcat` during normal operation and moreover, additional logging increases execution time.

The plugin apps **do not execute the commands themselves** but send execution intents to `Termux` app, which has its own log level which can be set in `Termux` app settings -> `Termux` -> `Debugging` -> `Log Level`. So you must set log level for both `Termux` and the respective plugin app settings to get all the info.

Once log levels have been set, you can run the `logcat` command in `Termux` app terminal to view the logs in realtime (`Ctrl+c` to stop) or use `logcat -d > logcat.txt` to take a dump of the log. You can also view the logs from a PC over `ADB`. For more information, check official android `logcat` guide [here](https://developer.android.com/studio/command-line/logcat).

Moreover, users can generate termux files `stat` info and `logcat` dump automatically too with terminal's long hold options menu `More` -> `Report Issue` option and selecting `YES` in the prompt shown to add debug info. This can be helpful for reporting and debugging other issues. If the report generated is too large, then `Save To File` option in context menu (3 dots on top right) of `ReportActivity` can be used and the file viewed/shared instead.

Users must post complete report (optionally without sensitive info) when reporting issues. Issues opened with **(partial) screenshots of error reports** instead of text will likely be automatically closed/deleted.

##### Log Levels

- `Off` - Log nothing.
- `Normal` - Start logging error, warn and info messages and stacktraces.
- `Debug` - Start logging debug messages.
- `Verbose` - Start logging verbose messages.
##



## For Maintainers and Contributors

The [termux-shared](termux-shared) library was added in [`v0.109`](https://github.com/termux/termux-app/releases/tag/v0.109). It defines shared constants and utils of the Termux app and its plugins. It was created to allow for the removal of all hardcoded paths in the Termux app. Some of the termux plugins are using this as well and rest will in future. If you are contributing code that is using a constant or a util that may be shared, then define it in `termux-shared` library if it currently doesn't exist and reference it from there. Update the relevant changelogs as well. Pull requests using hardcoded values **will/should not** be accepted. Termux app and plugin specific classes must be added under `com.termux.shared.termux` package and general classes outside it. The [`termux-shared` `LICENSE`](termux-shared/LICENSE.md) must also be checked and updated if necessary when contributing code. The licenses of any external library or code must be honoured.

The main Termux constants are defined by [`TermuxConstants`](https://github.com/termux/termux-app/blob/master/termux-shared/src/main/java/com/termux/shared/termux/TermuxConstants.java) class. It also contains information on how to fork Termux or build it with your own package name. Changing the package name will require building the bootstrap zip packages and other packages with the new `$PREFIX`, check [Building Packages](https://github.com/termux/termux-packages/wiki/Building-packages) for more info.

Check [Termux Libraries](https://github.com/termux/termux-app/wiki/Termux-Libraries) for how to import termux libraries in plugin apps and [Forking and Local Development](https://github.com/termux/termux-app/wiki/Termux-Libraries#forking-and-local-development) for how to update termux libraries for plugins.

The `versionName` in `build.gradle` files of Termux and its plugin apps must follow the [semantic version `2.0.0` spec](https://semver.org/spec/v2.0.0.html) in the format `major.minor.patch(-prerelease)(+buildmetadata)`. When bumping `versionName` in `build.gradle` files and when creating a tag for new releases on GitHub, make sure to include the patch number as well, like `v0.1.0` instead of just `v0.1`. The `build.gradle` files and `attach_debug_apks_to_release` workflow validates the version as well and the build/attachment will fail if `versionName` does not follow the spec.

### Commit Messages Guidelines

Commit messages **must** use the [Conventional Commits](https://www.conventionalcommits.org) spec so that chagelogs as per the [Keep a Changelog](https://github.com/olivierlacan/keep-a-changelog) spec can automatically be generated by the [`create-conventional-changelog`](https://github.com/termux/create-conventional-changelog) script, check its repo for further details on the spec. **The first letter for `type` and `description` must be capital and description should be in the present tense.** The space after the colon `:` is necessary. For a breaking change, add an exclamation mark `!` before the colon `:`, so that it is highlighted in the chagelog automatically.

```
<type>[optional scope]: <description>

[optional body]

[optional footer(s)]
```

**Only the `types` listed below must be used exactly as they are used in the changelog headings.** For example, `Added: Add foo`, `Added|Fixed: Add foo and fix bar`, `Changed!: Change baz as a breaking change`, etc. You can optionally add a scope as well, like `Fixed(terminal): Fix some bug`. **Do not use anything else as type, like `add` instead of `Added`, etc.**

- **Added** for new features.
- **Changed** for changes in existing functionality.
- **Deprecated** for soon-to-be removed features.
- **Removed** for now removed features.
- **Fixed** for any bug fixes.
- **Security** in case of vulnerabilities.
##



## Forking

- Check [`TermuxConstants`](https://github.com/termux/termux-app/blob/master/termux-shared/src/main/java/com/termux/shared/termux/TermuxConstants.java) javadocs for instructions on what changes to make in the app to change package name.
- You also need to recompile bootstrap zip for the new package name. Check [building bootstrap](https://github.com/termux/termux-packages/wiki/For-maintainers#build-bootstrap-archives), [here](https://github.com/termux/termux-app/issues/1983) and [here](https://github.com/termux/termux-app/issues/2081#issuecomment-865280111).
- Currently, not all plugins use `TermuxConstants` from `termux-shared` library and have hardcoded `com.termux` values and will need to be manually patched.
- If forking termux plugins, check [Forking and Local Development](https://github.com/termux/termux-app/wiki/Termux-Libraries#forking-and-local-development) for info on how to use termux libraries for plugins.
##



## Sponsors and Funders

[<img alt="GitHub Accelerator" width="25%" src="site/assets/sponsors/github.png" />](https://github.com)  
*[GitHub Accelerator](https://github.com/accelerator) ([1](https://github.blog/2023-04-12-github-accelerator-our-first-cohort-and-whats-next))*

&nbsp;

[<img alt="GitHub Secure Open Source Fund" width="25%" src="site/assets/sponsors/github.png" />](https://github.com)  
*[GitHub Secure Open Source Fund](https://resources.github.com/github-secure-open-source-fund) ([1](https://github.blog/open-source/maintainers/securing-the-supply-chain-at-scale-starting-with-71-important-open-source-projects), [2](https://termux.dev/en/posts/general/2025/08/11/termux-selected-for-github-secure-open-source-fund-session-2.html))*

&nbsp;

[<img alt="NLnet NGI Mobifree" width="25%" src="site/assets/sponsors/nlnet-ngi-mobifree.png" />](https://nlnet.nl/mobifree)  
*[NLnet NGI Mobifree](https://nlnet.nl/mobifree) ([1](https://nlnet.nl/news/2024/20241111-NGI-Mobifree-grants.html), [2](https://termux.dev/en/posts/general/2024/11/11/termux-selected-for-nlnet-ngi-mobifree-grant.html))*

&nbsp;

[<img alt="Cloudflare" width="25%" src="site/assets/sponsors/cloudflare.png" />](https://www.cloudflare.com)  
*[Cloudflare](https://www.cloudflare.com) ([1](https://packages-cf.termux.dev))*
