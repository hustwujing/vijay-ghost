package com.termux.app.mobile.enrollment;

public final class EnrollmentResult {

    public enum Status { SUCCESS, RESET_REQUIRED, ERROR }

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

    public static EnrollmentResult resetRequired() {
        return new EnrollmentResult(Status.RESET_REQUIRED, null, "Existing TOTP registration must be reset");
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
