# VNC 开发说明

## 数据路径

`VncActivity` 仅接收已保存的普通 SSH 机器 ID。配置文件与终端共用，连接强制校验主机密钥，禁止交互式 SSH 密码登录。目标固定为 Mac 回环地址的 5900 端口。SSH 命令只申请标准输入输出转发，不执行远端桌面脚本，也不在手机上启动 TCP 或 HTTP 监听。

查看器由 APK 通过虚拟 HTTPS 来源 `https://vnc.invalid/` 加载，拒绝其他页面和外部资源。Android WebMessagePort 传递二进制流的 Base64 编码，最多同时等待 8 个 32 KiB 数据块。SSH 标准错误单独处理，只映射到固定错误码。WebView 禁用文件访问、保存表单及自动填充，页面不写入浏览器存储。

## 依赖

源包 `https://registry.npmjs.org/@novnc/novnc/-/novnc-1.7.0.tgz`

完整性 `sha512-ucEJOx4T2avIRCleodk7YobZj5O2Ga2AeLfQ69A/yjG9HHba2+PDgwSkN3FttrmG+70ZGx21sElNFouK13RzyA==`

解压后将 core、vendor、AUTHORS、LICENSE.txt、package.json 和 docs/LICENSE* 原样放入 app/src/main/assets/vnc/novnc。升级时检查 viewer.js 中依赖内部实现的安全类型筛选、首帧检测和断开处理。不得移除对 RFB 3.3 服务端指定认证方式的检查。

## 测试

```sh
./gradlew :app:testDebugUnitTest --tests '*VncActivityTest' --tests '*RuntimeSetupActivityTest'
python3 scripts/test-vnc.py
uv run --python 3.12 scripts/test-vnc-transport.py
```

Python 用例需要安装 Playwright、pycryptodome 和 Chrome。用固定测试数据模拟 RFB 003.889，检查 ARD 优先选择、用户名预填、加密应答、传统 VNC 密码应答、分片帧像素、只读和控制模式、密码错误、拒绝无验证服务和重试。不会读取真实桌面。

实机验收应覆盖 Mac 开启屏幕共享、服务关闭、输入错误密码、锁屏和显示器休眠、断线恢复、经公司网络授权的 SSH 转发及蜂窝网络体验。测试前先确认目标电脑和共享范围。客户端只读选项无法替代服务端权限设置。
