package com.termux.app.mobile.phonekey;

public final class PhoneLoginCommand {

    private PhoneLoginCommand() {}

    public static String createVerified(boolean healthy, String account, int port, String user) {
        if (!healthy) throw new IllegalStateException("Phone channel has not been verified");
        return create(account, port, user);
    }

    public static String createVerified(boolean healthy, String account, int port, String user,
                                        boolean dedicatedKey, boolean windows) {
        String command = createVerified(healthy, account, port, user);
        if (!dedicatedKey) return command;
        return "ssh -i " + (windows ? "\"$env:USERPROFILE/.ssh/id_vijay_phone\"" : "~/.ssh/id_vijay_phone") + command.substring(3);
    }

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
