# Mobile Relay 单 APK 设计

## 意图

把当前依赖 Termux、OpenSSH、autossh、`bili-totp` 和多份 shell 配置的手机回连方案，做成同事从企微安装一次即可完成配置的内部 Android 应用。

## 目标

- 基于官方 `termux/termux-app` 维护内部 fork。
- 单 APK，首版支持 Android 7+、arm64。
- 构建 APK 时把 `openssh`、`autossh`、`tmux`、`expect`、Python、coreutils、util-linux、procps 与应用脚本预置进 bootstrap，不在首次启动时联网执行 `pkg install`。
- 默认进入中文配置向导；原终端作为“高级终端”保留。
- 应用内完成公司 Dashboard/企微 TOTP 注册流程。
- TOTP seed 只通过 Android Keystore 加密存储，不写入 `~/.config/bili-totp/secrets.json`。
- 内置 SSH 密钥生成、Relay 配置、反向隧道启动、开机恢复、状态和逐跳诊断。

## 非目标

- 首版不支持官方 Termux 插件或与官方 Termux 共存。
- 首版不支持 x86、x86_64、armeabi-v7a。
- 不修改公司 Relay、VPN、ACL 或 TOTP 服务端。
- 不把 AD 密码、TOTP seed、私钥提交到仓库或日志。

## 约束与安全边界

- 首版保留 Android 包名 `com.termux`，因为上游 bootstrap 二进制硬编码了 `/data/data/com.termux`。使用自有签名后不能覆盖或与官方 Termux 共存；安装前必须明确提示。
- 发布 APK 使用独立内部签名；仓库只保存签名配置模板，不保存私钥和密码。
- AD 密码仅存在于当前注册流程内存中，完成或失败后清零引用。
- WebView 仅允许公司 Dashboard、biliapi 与企微 OAuth 域名；外部 URL 交给系统浏览器。
- WebView 检测到 `otpauth://` 或 seed 后立即写入 Keystore，加密后仅保存密文和非敏感元数据。
- 日志必须对密码、Cookie、seed、OTP 和私钥做脱敏。
- Android/Gradle 依赖默认优先使用阿里云 Maven 镜像；Termux 包默认使用阿里云 Termux 镜像。官方源和固定提交仍是完整性校验基准，镜像不可绕过 SHA-256 或签名校验。

## 方案比较

1. 官方 Termux + 引导应用：维护轻，但需要多个 APK 和额外授权，未满足单 APK。
2. 管理应用 + 定制 Runtime：安全分层好，但仍是两个 APK。
3. 深度定制 Termux 单 APK：用户门槛最低，代价是上游合并和自定义 bootstrap 维护成本更高。已选择此方案。

## 架构

### Android 层

- `MobileRelayActivity` 是 launcher，依据 `OnboardingState` 显示向导或状态首页。
- `AdvancedTerminalActivity` 复用原 `TermuxActivity`，仅从高级入口打开。
- `TotpEnrollmentActivity` 使用受限 WebView 完成账号密码、Dashboard 登录、企微确认和 seed 捕获。
- `AndroidKeystoreTotpSecretStore` 负责 seed 加密；`TotpGenerator` 只接收短生命周期明文。
- `RelayConfigRepository` 保存账号、分配端口、主机别名等非敏感配置。
- `RuntimeProvisioner` 安装应用内脚本、生成 SSH 配置并启动运行时。
- `MobileRelayBootReceiver` 在开机后恢复 sshd 和反向隧道前台服务。

### Termux 运行时

- 自定义 bootstrap 由 `termux-packages/scripts/build-bootstraps.sh` 在固定上游提交上构建。
- bootstrap 预装运行依赖及 `mobile-relay` 脚本包。
- 隧道继续使用 OpenSSH/autossh 的标准行为，首版复用已验证的 `phone-tunnel`、`relay`、`relay-proxy` 思路，但参数来自应用配置。
- 脚本获取 OTP 时调用应用内部命令桥；不直接读取 seed。

### TOTP 注册

1. 用户输入 AD 账号和本次使用的密码。
2. 优先调用现有 Dashboard `key.do` 与 `login.do` 协议获取未绑定账号 seed。
3. 已绑定账号进入受限 WebView，完成企微重置确认。
4. 回到 Dashboard 后重新调用账号密码接口获取 seed；WebView DOM/二维码检测作为兜底。
5. seed 写入 Keystore，并用固定时间向量验证生成结果。

## 错误处理

- 每一步返回可展示的结构化状态，不依赖解析终端文本。
- 网络、登录、企微确认、seed 缺失、端口冲突、Relay 转发拒绝分别显示不同修复建议。
- 向导可安全重试；已生成密钥和已保存 seed 不会被无提示覆盖。
- “恢复出厂配置”分开删除配置、seed 和 SSH 密钥，并逐项二次确认。

## 发布与维护

- GitHub Actions 构建固定 arm64 bootstrap 和 debug APK；release APK 需要仓库 secret 中的签名材料。
- 保存上游 remote，每次升级先 rebase，再运行单元测试、lint、APK 构建和 bootstrap 清单校验。
- README 明确许可证、上游来源、不可与官方 Termux 共存、内部用途和凭据安全要求。
