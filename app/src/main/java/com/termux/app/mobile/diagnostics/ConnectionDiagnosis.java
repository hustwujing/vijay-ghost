package com.termux.app.mobile.diagnostics;
public final class ConnectionDiagnosis {
    private ConnectionDiagnosis() { }
    public static String message(String reason) {
        switch(reason==null?"":reason) {
            case "verified":return "手机回连通道已验证，已授权设备可访问手机。";
            case "runtime_missing":return "连接环境未就绪，请返回首页完成初始化。";
            case "runtime_error":return "连接组件执行异常，请打开连接诊断检查运行环境后重试。";
            case "network_offline":return "手机没有可用网络，请检查 Wi-Fi 或移动数据。";
            case "dns_failed":return "无法解析 Relay 域名，请检查公司 VPN 和 DNS 设置。";
            case "tcp_failed":return "无法连接 Relay SSH 端口，请确认公司 VPN 已开启且允许此应用联网。";
            case "password_rejected":return "Relay 拒绝了登录密码，请到设置更新登录凭证。";
            case "auth_rejected":return "Relay 认证未通过，但未明确指出原因。已保留密码；请查看认证阶段，并使用“重新验证登录”检查。";
            case "otp_unavailable":return "收到动态口令提示后无法生成当前口令，请检查 App 中的动态口令配置。";
            case "credential_missing":return "没有可用的已保存登录密码，自动重连需要先保存登录凭证。";
            case "credential_unavailable":return "暂时无法读取已保存的 AD 密码，原记录已保留。请解锁手机后重试。";
            case "credential_save_failed":return "登录成功，但未能保存新密码，请检查手机安全存储。";
            case "credential_superseded":return "凭据设置已变化，本次未保存密码。";
            case "password_not_checked":return "已连接，但 Relay 未要求提交 AD 密码，原凭据未更改。";
            case "otp_rejected":return "动态口令未通过或已过期，请检查手机自动时间及动态口令配置；不会继续自动尝试认证。";
            case "port_unavailable":return "固定回连端口申请失败，可能被占用或被 Relay 拒绝。请更换端口或改用动态分配。";
            case "forward_unavailable":return "已登录 Relay，但手机回连端口尚未建立。";
            case "listener_start_failed":return "手机 SSH 监听无法启动，可能被旧进程占用。请在系统应用详情中强制停止 vijay ghost 后重新打开；已有终端会话会断开，配置和密钥会保留。";
            case "verification_failed":return "回连路径未通过手机身份验证，请检查网络和公司 VPN。";
            case "timeout":return "检查超时，请确认网络和公司 VPN 稳定。";
            case "paused":return "手机回连已暂停；其他设备暂时无法通过此通道访问手机。";
            case "relay_unavailable":return "Relay 尚未登录或连接已断开。";
            default:return "连接尚未通过检查，请运行诊断获取更多信息。";
        }
    }
}
