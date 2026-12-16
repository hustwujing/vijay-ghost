package com.termux.app.mobile.phonekey;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

/** Generates a computer-side installer from verified public connection data only. */
public final class PhoneLoginInstaller {
    private PhoneLoginInstaller() { }
    public static String create(String account, int port, String user, String hostPublicKey) {
        if (account == null || !account.matches("[A-Za-z0-9_][A-Za-z0-9._-]{0,63}") ||
            user == null || !user.matches("[A-Za-z0-9_][A-Za-z0-9._-]{0,63}") || port < 1 || port > 65535)
            throw new IllegalArgumentException("Invalid phone connection");
        if (hostPublicKey == null || hostPublicKey.contains("\n") || hostPublicKey.contains("\r"))
            throw new IllegalArgumentException("Invalid phone host public key");
        String key = hostPublicKey.trim();
        if (!key.matches("ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAI[A-Za-z0-9+/]{43}(?: [^\\p{Cntrl}]{1,128})?"))
            throw new IllegalArgumentException("Invalid phone host public key");
        String[] fields = key.split(" ", 3);
        key = fields[0] + " " + fields[1];
        final String hash;
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(key.getBytes(StandardCharsets.US_ASCII));
            StringBuilder hex = new StringBuilder();
            for (byte value : digest) hex.append(String.format(java.util.Locale.ROOT, "%02x", value & 255));
            hash = hex.toString();
        } catch (Exception unavailable) { throw new IllegalStateException(unavailable); }
        String alias = "vijay-phone-" + hash;
        return String.join("\n",
            "sh <<'VIJAY_PHONE_INSTALL'", "#!/bin/sh", "set -eu", "umask 077",
            "fail() { printf '%s\\n' \"$*\" >&2; exit 1; }",
            "case $(uname -s) in Linux|Darwin) ;; *) fail '仅支持 Linux / macOS';; esac",
            "command -v ssh >/dev/null 2>&1 || fail '请先安装 OpenSSH 客户端'",
            "command -v ssh-keygen >/dev/null 2>&1 || fail '请先安装 ssh-keygen'",
            "[ -n \"${HOME:-}\" ] || fail '未设置用户 HOME'",
            "base=\"$HOME/.config/vijay-phone\"", "dir=\"$base/" + hash + "\"",
            "bin=\"$HOME/.local/bin\"", "launcher=\"$bin/myphone\"",
            "[ ! -L \"$base\" ] && [ ! -L \"$dir\" ] && [ ! -L \"$bin\" ] && [ ! -L \"$launcher\" ] || fail '拒绝覆盖符号链接'",
            "if [ -e \"$launcher\" ]; then",
            "  [ -f \"$launcher\" ] && [ \"$(sed -n '2p' \"$launcher\")\" = '# myphone managed v1' ] || fail '已有非本工具管理的 myphone，未覆盖'", "fi",
            "mkdir -p \"$base\" \"$bin\"",
            "if [ -e \"$dir\" ]; then",
            "  [ -f \"$dir/.managed\" ] && [ ! -L \"$dir/.managed\" ] && [ \"$(cat \"$dir/.managed\")\" = 'vijay-phone-v1' ] || fail '配置目录不属于本工具，未覆盖'",
            "else mkdir \"$dir\"; printf '%s\\n' vijay-phone-v1 >\"$dir/.managed\"; fi",
            "chmod 700 \"$dir\"",
            "for file in id_ed25519 id_ed25519.pub known_hosts port; do [ ! -L \"$dir/$file\" ] || fail '拒绝覆盖符号链接'; done",
            "stage=$(mktemp -d \"$dir/.install.XXXXXX\")", "launch_tmp=''",
            "trap 'rm -rf \"$stage\"; [ -z \"$launch_tmp\" ] || rm -f \"$launch_tmp\"' EXIT HUP INT TERM",
            "if [ -e \"$dir/id_ed25519\" ] || [ -e \"$dir/id_ed25519.pub\" ]; then",
            "  [ -f \"$dir/id_ed25519\" ] && [ -f \"$dir/id_ed25519.pub\" ] || fail '专用密钥文件不完整，未覆盖'",
            "else",
            "  ssh-keygen -q -t ed25519 -N '' -C vijay-phone -f \"$stage/id_ed25519\"",
            "  ln \"$stage/id_ed25519\" \"$dir/id_ed25519\"",
            "  ln \"$stage/id_ed25519.pub\" \"$dir/id_ed25519.pub\"", "fi",
            "chmod 600 \"$dir/id_ed25519\" \"$dir/id_ed25519.pub\"",
            "printf '%s\\n' '" + alias + " " + key + "' >\"$stage/known_hosts\"",
            "chmod 600 \"$stage/known_hosts\"", "mv -f \"$stage/known_hosts\" \"$dir/known_hosts\"",
            "printf '%s\\n' '" + port + "' >\"$stage/port\"", "chmod 600 \"$stage/port\"", "mv -f \"$stage/port\" \"$dir/port\"",
            "launch_tmp=$(mktemp \"$bin/.myphone.XXXXXX\")",
            "cat >\"$launch_tmp\" <<'VIJAY_PHONE_COMMAND'",
            "#!/bin/sh", "# myphone managed v1", "set -u", "umask 077",
            "dir=\"$HOME/.config/vijay-phone/" + hash + "\"",
            "valid_port() { case $1 in ''|*[!0-9]*|??????*) return 1;; esac; [ \"$1\" -ge 1 ] && [ \"$1\" -le 65535 ]; }",
            "port=$(cat \"$dir/port\" 2>/dev/null) || port=''",
            "valid_port \"$port\" || { printf '%s\\n' '端口配置损坏，请回 App 重新复制安装脚本。' >&2; exit 1; }",
            "attempts=0", "while :; do",
            "ssh -F /dev/null -o StrictHostKeyChecking=yes -o HostKeyAlgorithms=ssh-ed25519 \\",
            "  -o HostKeyAlias=" + alias + " -o UserKnownHostsFile=\"$dir/known_hosts\" \\",
            "  -o GlobalKnownHostsFile=/dev/null -o IdentitiesOnly=yes -i \"$dir/id_ed25519\" \\",
            "  -J '" + account + "@relay.bilibili.co' -p \"$port\" '" + user + "@localhost' \"$@\"",
            "result=$?",
            "[ \"$result\" -eq 255 ] || exit \"$result\"",
            "printf '%s\\n' '连接失败不一定是端口变化，请先检查公司网络/VPN、Relay 认证和手机公钥授权。' '如端口已变化，请到 App 首页 → 访问这台手机 → 回连端口查看。主机密钥始终严格校验；只有手机主机密钥确实改变时才需从 App 重新复制安装脚本。' >&2",
            "[ -t 0 ] || { printf '%s\\n' '非交互运行无法输入端口，请在电脑终端运行 myphone 完成端口更新。' >&2; exit 255; }",
            "while :; do",
            "[ \"$attempts\" -lt 3 ] || { printf '%s\\n' '已尝试 3 次端口更新，请检查连接后重新运行 myphone。' >&2; exit 255; }",
            "attempts=$((attempts + 1))",
            "printf '%s' '输入新的回连端口（1–65535，Enter 取消）：' >&2",
            "IFS= read -r candidate || exit 255", "[ -n \"$candidate\" ] || exit 255",
            "if ! valid_port \"$candidate\"; then printf '%s\\n' '无效端口，未保存。' >&2; continue; fi",
            "[ ! -L \"$dir/port\" ] || { printf '%s\\n' '拒绝更新符号链接。' >&2; exit 1; }",
            "port_tmp=$(mktemp \"$dir/.port.XXXXXX\") || exit 1",
            "trap 'rm -f \"$port_tmp\"' EXIT HUP INT TERM",
            "printf '%s\\n' \"$candidate\" >\"$port_tmp\" && chmod 600 \"$port_tmp\" && mv -f \"$port_tmp\" \"$dir/port\" || exit 1",
            "trap - EXIT HUP INT TERM", "port=$candidate", "break",
            "done", "done", "VIJAY_PHONE_COMMAND",
            "chmod 700 \"$launch_tmp\"", "mv -f \"$launch_tmp\" \"$launcher\"", "launch_tmp=''",
            "printf '%s\\n' '已安装 myphone。首次使用：复制下面这行公钥，粘贴到手机 App 的“添加设备公钥”：'",
            "cat \"$dir/id_ed25519.pub\"",
            "printf '%s\\n' '授权后运行：myphone。Relay 首次登录仍需自行完成认证；脚本不包含密码或动态口令。'",
            "case :$PATH: in *:\"$bin\":*) ;; *) printf '%s\\n' '当前 PATH 未包含 ~/.local/bin。当前终端执行：export PATH=\"$HOME/.local/bin:$PATH\"；也可运行 ~/.local/bin/myphone。需长期生效时请自行加入 shell 配置。';; esac",
            "printf '%s\\n' '手机重连后端口可能变化。myphone 连接失败时可输入 App 显示的新端口，自动保存并重试，下次直接复用，无需重装。手机主机公钥已固定验证。'",
            "VIJAY_PHONE_INSTALL", "");
    }
}
