package com.termux.app.mobile.enrollment;

import java.net.URI;
import java.util.Locale;

/** Decides the next enrollment step without depending on WebView or Android state. */
public final class EnrollmentWebFlow {

    public enum Action { WAIT, OPEN_RESET, READY_TO_RETRY }

    private boolean resetOpened;
    private boolean confirmationReceived;

    public Action onPage(String url, String bodyText) {
        if (confirmationReceived) return Action.WAIT;

        if (isConfirmationCallback(url) || (resetOpened && isResetSuccess(bodyText))) {
            confirmationReceived = true;
            return Action.READY_TO_RETRY;
        }

        if (resetOpened && isDashboardLoginPage(url)) {
            confirmationReceived = true;
            return Action.READY_TO_RETRY;
        }

        if (isCompanyDashboardCallback(url)) {
            if (resetOpened) {
                confirmationReceived = true;
                return Action.READY_TO_RETRY;
            }
            resetOpened = true;
            return Action.OPEN_RESET;
        }

        if (!resetOpened && isAuthenticatedDashboardPage(url)) {
            resetOpened = true;
            return Action.OPEN_RESET;
        }

        return Action.WAIT;
    }

    private static boolean isDashboardLoginPage(String value) {
        try {
            URI uri = URI.create(value);
            return "https".equalsIgnoreCase(uri.getScheme()) &&
                "dashboard-mng.bilibili.co".equalsIgnoreCase(uri.getHost()) &&
                "/login.html".equalsIgnoreCase(uri.getPath());
        } catch (RuntimeException invalid) {
            return false;
        }
    }

    public void markResetOpened() {
        resetOpened = true;
    }

    private static boolean isAuthenticatedDashboardPage(String value) {
        try {
            URI uri = URI.create(value);
            if (!"https".equalsIgnoreCase(uri.getScheme()) ||
                !"dashboard-mng.bilibili.co".equalsIgnoreCase(uri.getHost())) return false;
            String path = uri.getPath() == null ? "" : uri.getPath().toLowerCase(Locale.ROOT);
            return !path.contains("login");
        } catch (RuntimeException invalid) {
            return false;
        }
    }

    private static boolean isConfirmationCallback(String value) {
        try {
            URI uri = URI.create(value);
            if (!"dashboard-mng.biliapi.net".equalsIgnoreCase(uri.getHost()) ||
                !uri.getPath().contains("wechat_reset_token")) return false;
            String query = uri.getRawQuery();
            return query != null && hasParameter(query, "wechat_reset_token") &&
                hasParameter(query, "code") && hasParameter(query, "appid");
        } catch (RuntimeException invalid) {
            return false;
        }
    }

    private static boolean isCompanyDashboardCallback(String value) {
        try {
            URI uri = URI.create(value);
            return "https".equalsIgnoreCase(uri.getScheme()) &&
                "dashboard-mng.biligame.com".equalsIgnoreCase(uri.getHost());
        } catch (RuntimeException invalid) {
            return false;
        }
    }

    private static boolean hasParameter(String query, String name) {
        for (String item : query.split("&")) {
            int separator = item.indexOf('=');
            if (name.equals(separator < 0 ? item : item.substring(0, separator))) return true;
        }
        return false;
    }

    private static boolean isResetSuccess(String bodyText) {
        if (bodyText == null) return false;
        String text = bodyText.toLowerCase(Locale.ROOT);
        return text.contains("重置成功") || text.contains("重置口令成功") ||
            text.contains("动态口令绑定") || text.contains("本地绑定");
    }
}
