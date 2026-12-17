package com.termux.app.mobile.enrollment;

public final class EnrollmentResult {

    public enum Status { SUCCESS, SIGNED_IN, OTP_REQUIRED, ERROR }

    private final Status status;
    private final String otpauth;
    private final String message;

    private EnrollmentResult(Status status, String otpauth, String message) {
        this.status = status;
        this.otpauth = otpauth;
        this.message = message;
    }

    public static EnrollmentResult success(String otpauth) {
        return new EnrollmentResult(Status.SUCCESS, otpauth, "TOTP registration succeeded");
    }

    public static EnrollmentResult signedIn() {
        return new EnrollmentResult(Status.SIGNED_IN, null,
            "Dashboard 已登录，未返回新的绑定配置。可沿用本机配置或导入已有动态口令。");
    }

    public static EnrollmentResult otpRequired() {
        return new EnrollmentResult(Status.OTP_REQUIRED, null,
            "Dashboard 需要有效的动态口令。已有配置请直接导入，丢失配置时才需要重置。");
    }

    public static EnrollmentResult error(String safeMessage) {
        return new EnrollmentResult(Status.ERROR, null, safeMessage);
    }

    public Status getStatus() {
        return status;
    }

    public String getOtpauth() {
        return otpauth;
    }

    public String getMessage() {
        return message;
    }
}
