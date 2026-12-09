package com.termux.app.mobile.enrollment;

import java.net.URI;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

public final class EnrollmentUrlPolicy {

    private static final Set<String> ALLOWED_HOSTS = new HashSet<>(Arrays.asList(
        "dashboard-mng.bilibili.co",
        "dashboard-mng.biliapi.net",
        "open.work.weixin.qq.com"
    ));

    private EnrollmentUrlPolicy() {}

    public static boolean isAllowed(String value) {
        if (value == null) return false;
        try {
            URI uri = URI.create(value);
            String host = uri.getHost();
            return "https".equalsIgnoreCase(uri.getScheme()) && host != null &&
                ALLOWED_HOSTS.contains(host.toLowerCase(Locale.ROOT));
        } catch (RuntimeException invalid) {
            return false;
        }
    }
}
