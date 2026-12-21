# VNC 开发说明

## 数据路径

`RemoteDesktopActivity` 仅接受已保存的普通 SSH 机器 ID，并在兼容连接时使用 `VncTransport`。配置文件与终端共用，连接强制校验主机密钥，禁止交互式 SSH 密码登录。目标固定为 Mac 回环地址的 5900 端口。SSH 命令只申请标准输入输出转发，不执行远端桌面脚本，也不在手机上启动 TCP 或 HTTP 监听。

查看器由 APK 通过虚拟 HTTPS 来源 `https://vnc.invalid/` 加载，拒绝其他页面和外部资源。Android WebMessagePort 传递二进制流的 Base64 编码，最多同时等待 8 个 32 KiB 数据块。SSH 标准错误单独处理，只映射到固定错误码。WebView 禁用文件访问、保存表单及自动填充，页面不写入浏览器存储。

## 兼容连接的操作范围

兼容连接可在低延迟连接暂不可用时提供画面和输入。连接详情显示当前通道，预检失败时仍可继续使用原连接。两条通道共享触摸板、直接触摸、缩放、小地图和放大镜。仅查看模式不发送鼠标或键盘输入。

点主界面快捷栏的「键盘」手动打开键盘。文字实时输入，中文选词完成后才发送。快捷键栏的 ⌘C、⌘X、⌘V 操作 Mac 本地剪贴板。VNC 不提供双向自动同步、远端编辑结果确认或输入框自动识别。窗口最小化和关闭使用 ⌘M、⌘W，完整的窗口管理需要低延迟控制。

## 从 VNC 切换到 WebRTC

在部分 Mac 上，结束最后一个系统屏幕共享连接会触发立即锁屏，已经收到首帧的 WebRTC 会话也会中断。手机在首帧、旧通道输入释放和新通道恢复均确认后保留原 SSH 转发。本机继续显示系统屏幕共享指示，手机连接详情说明原因。

原 VNC 页面和消息端口会被销毁。写入端丢弃排队请求，并在已启用连续更新时发送停推指令。读取端丢弃在途数据，不再解码画面或转发输入。保留的连接归当前 WebRTC 会话所有，退出、会话失效或到期时一并释放。它不参与下次登录。系统锁屏、认证和授权规则保持不变。

## 输入与暂停

页面向 Android 发送的协议数据、用户输入和松键或松开鼠标分别带有 `protocol`、`input` 和 `release` 标签以及当前输入代次。认证应答使用独立的 `auth-response` 和本次认证标识。传输暂停时，Android 先关闭输入、推进代次并清空未发送的用户输入。写入线程只放行与已发送按键或鼠标按下动作匹配的释放操作，暂停中的鼠标释放沿用最后写出的坐标。协议流量仍可传输。

noVNC 1.7 的 `GestureHandler.detach()` 会取消定时器，但会保留已跟踪的触点。应用在暂停时解绑旧识别器，清除延迟鼠标移动并重建识别器。恢复后，`SessionGestures` 忽略上一轮手势迟到的抬手事件，防止影响下一次点击。

## 凭据与认证结果

查看器只接受 ARD（30）或独立 VNC 密码（2）。协商完成后，页面通过当前 WebMessagePort 发送一次 `credential-request:ARD` 或 `credential-request:VNC`。Android 原生对话框负责输入和保存选择。ARD 预填机器的用户名，改用其他账号时只允许本次连接。使用已保存的密码或选择保存新密码都需要本次会话的手机认证。未设置安全锁屏时仍可手动输入一次。

凭据只通过同一端口发给 APK 内的页面。页面在发出认证应答后清空 noVNC 的凭据对象。收到完整 RFB SecurityResult 后，状态码 0 触发 `credential-accepted`，状态码 1 触发 `credential-rejected`。前者允许提交用户勾选的保存或更新，后者将已使用的保存记录标为需要更新。其他状态、握手失败、网络断开和超时都保留原记录。服务端返回的失败原文不得写入日志或诊断。

## 依赖

源包 `https://registry.npmjs.org/@novnc/novnc/-/novnc-1.7.0.tgz`

完整性 `sha512-ucEJOx4T2avIRCleodk7YobZj5O2Ga2AeLfQ69A/yjG9HHba2+PDgwSkN3FttrmG+70ZGx21sElNFouK13RzyA==`

解压后将 core、vendor、AUTHORS、LICENSE.txt、package.json 和 docs/LICENSE* 原样放入 app/src/main/assets/vnc/novnc。升级时检查 viewer.js 中依赖内部实现的安全类型筛选、`_handleSecurityResult`、凭据清理、首帧检测、手势识别器、按键与指针报文边界和断开处理。不得移除对 RFB 3.3 服务端指定认证方式的检查。

## 测试

```sh
./gradlew :app:testDebugUnitTest --tests '*VncTransportTest' --tests '*RemoteDesktopActivityTest' --tests '*RuntimeSetupActivityTest'
python3 scripts/test-vnc.py
uv run --python 3.12 scripts/test-vnc-transport.py
```

Python 用例需要安装 Playwright、pycryptodome 和 Chrome。用固定测试数据模拟 RFB 003.889，检查 ARD 优先选择、加密应答、传统 VNC 密码应答、分片帧像素、只读和控制模式、密码错误、拒绝无验证服务、诊断脱敏和手动重试。不会读取真实桌面。用户名预填、切换账号和手机认证由 Android 测试覆盖。

实机验收应覆盖 Mac 开启屏幕共享、服务关闭、输入错误密码、锁屏和显示器休眠、断线恢复、经公司网络授权的 SSH 转发及蜂窝网络体验。测试前先确认目标电脑和共享范围。客户端只读选项无法替代服务端权限设置。
