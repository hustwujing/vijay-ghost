package com.termux.app.mobile.sshkey;

public final class DeviceKeyRecoveryRequiredException extends IllegalStateException {
    public DeviceKeyRecoveryRequiredException(String message, Throwable cause) {
        super(message, cause);
    }
}
