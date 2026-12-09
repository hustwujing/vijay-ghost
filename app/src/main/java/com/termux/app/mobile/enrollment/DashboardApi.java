package com.termux.app.mobile.enrollment;

import android.util.Base64;
import android.util.Log;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.spec.X509EncodedKeySpec;
import java.util.Arrays;

import javax.crypto.Cipher;

public final class DashboardApi {

    private static final String DASHBOARD = "https://dashboard-mng.bilibili.co";
    private static final String LOG_TAG = "MobileRelay.DashboardApi";

    public EnrollmentResult beginEnrollment(String account, char[] password) {
        if (account == null || account.trim().isEmpty() || password == null || password.length == 0) {
            return EnrollmentResult.error("Account and password are required");
        }
        String stage = "key";
        try {
            long timestamp = System.currentTimeMillis();
            String keyJson = request("GET", DASHBOARD + "/web/key.do?caller=&ts=" + timestamp, null);
            String publicKey = DashboardResponseParser.parsePublicKey(keyJson);
            String passwordValue = new String(password);
            boolean encoded = publicKey != null;
            if (encoded) {
                stage = "encrypt";
                passwordValue = encryptPassword(publicKey, passwordValue);
            }
            String body = form("username", account) + "&" + form("password", passwordValue) +
                "&token=&caller=&path=&redirect=&ts=" + timestamp + (encoded ? "&encode=true" : "");
            stage = "login";
            String loginJson = request("POST", DASHBOARD + "/web/login.do", body);
            return DashboardResponseParser.parseLogin(loginJson, account);
        } catch (Exception error) {
            Log.e(LOG_TAG, "Enrollment failed at stage=" + stage + " type=" + error.getClass().getSimpleName());
            return EnrollmentResult.error("注册失败阶段：" + stage + "（" + error.getClass().getSimpleName() + "）");
        } finally {
            Arrays.fill(password, '\0');
        }
    }

    private static String request(String method, String endpoint, String body) throws Exception {
        HttpURLConnection connection = (HttpURLConnection) new URL(endpoint).openConnection();
        connection.setRequestMethod(method);
        connection.setConnectTimeout(15_000);
        connection.setReadTimeout(15_000);
        connection.setRequestProperty("Accept", "application/json");
        connection.setRequestProperty("User-Agent", "MobileRelay/1.0");
        connection.setRequestProperty("Origin", DASHBOARD);
        connection.setRequestProperty("Referer", DASHBOARD + "/list.html");
        if (body != null) {
            connection.setDoOutput(true);
            connection.setRequestProperty("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8");
            try (OutputStream output = connection.getOutputStream()) {
                output.write(body.getBytes(StandardCharsets.UTF_8));
            }
        }
        int status = connection.getResponseCode();
        InputStream stream = status >= 200 && status < 400 ? connection.getInputStream() : connection.getErrorStream();
        if (stream == null) throw new IllegalStateException("Dashboard response body is empty");
        StringBuilder response = new StringBuilder();
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(stream, StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) response.append(line);
        } finally {
            connection.disconnect();
        }
        return response.toString();
    }

    private static String form(String name, String value) throws Exception {
        return URLEncoder.encode(name, StandardCharsets.UTF_8.name()) + "=" +
            URLEncoder.encode(value, StandardCharsets.UTF_8.name());
    }

    private static String encryptPassword(String publicKey, String password) throws Exception {
        String normalized = publicKey.replace("-----BEGIN PUBLIC KEY-----", "")
            .replace("-----END PUBLIC KEY-----", "").replaceAll("\\s+", "");
        byte[] encodedKey = Base64.decode(normalized, Base64.DEFAULT);
        Cipher cipher = Cipher.getInstance("RSA/ECB/PKCS1Padding");
        cipher.init(Cipher.ENCRYPT_MODE,
            KeyFactory.getInstance("RSA").generatePublic(new X509EncodedKeySpec(encodedKey)));
        return Base64.encodeToString(cipher.doFinal(password.getBytes(StandardCharsets.UTF_8)), Base64.NO_WRAP);
    }
}
