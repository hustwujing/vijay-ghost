package com.termux.app.mobile.enrollment;

import org.json.JSONObject;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;

public final class DashboardResponseParser {

    private DashboardResponseParser() {}

    public static String parsePublicKey(String json) {
        try {
            JSONObject root = new JSONObject(json);
            if (!"0".equals(String.valueOf(root.opt("code")))) return null;
            String key = root.optJSONObject("data") == null ? null : root.optJSONObject("data").optString("key", null);
            return key == null || key.trim().isEmpty() ? null : key;
        } catch (Exception invalid) {
            return null;
        }
    }

    public static EnrollmentResult parseLogin(String json, String account) {
        try {
            JSONObject root = new JSONObject(json);
            String code = String.valueOf(root.opt("code"));
            JSONObject data = root.optJSONObject("data");
            if ("-601".equals(code) && data != null && !data.optString("seed", "").isEmpty()) {
                String suffix = data.optInt("userType", 0) == 1 ? "%40op-jumper" : "%40dashboard";
                String encodedAccount = URLEncoder.encode(account, StandardCharsets.UTF_8.name()).replace("+", "%20");
                return EnrollmentResult.success("otpauth://totp/" + encodedAccount + suffix +
                    "?secret=" + data.optString("seed"));
            }
            if ("0".equals(code)) return EnrollmentResult.signedIn();
            if ("-602".equals(code)) return EnrollmentResult.otpRequired();
            if ("-2".equals(code)) return EnrollmentResult.error("请检查 AD 账号和密码。");
            return EnrollmentResult.error(code.matches("-?[0-9]{1,6}")
                ? "Dashboard 拒绝注册请求（code=" + code + "）" : "Dashboard 返回了无法识别的结果。");
        } catch (Exception invalid) {
            return EnrollmentResult.error("Dashboard returned an invalid response");
        }
    }
}
