package com.termux.app.mobile.phonekey;

public final class PhoneLoginCommand {

    private PhoneLoginCommand() {}

    public static String create(String relayAccount, int allocatedPort, String phoneUser) {
        if (relayAccount == null || !relayAccount.matches("[A-Za-z0-9._-]{1,64}") ||
            phoneUser == null || !phoneUser.matches("[A-Za-z0-9._-]{1,64}")) {
            throw new IllegalArgumentException("Invalid SSH account");
        }
        if (allocatedPort < 1 || allocatedPort > 65535) {
            throw new IllegalStateException("Relay port has not been allocated");
        }
        return "ssh -J " + relayAccount + "@relay.bilibili.co -p " + allocatedPort +
            " " + phoneUser + "@localhost";
    }
}
