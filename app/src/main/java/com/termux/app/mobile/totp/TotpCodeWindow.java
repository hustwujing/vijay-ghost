package com.termux.app.mobile.totp;

/** Serializes only short-lived TOTP codes; the underlying seed never leaves Android Keystore. */
public final class TotpCodeWindow {

    private static final int WINDOW_SIZE = 3;

    private TotpCodeWindow() {}

    public static String create(TotpConfiguration configuration, long epochSeconds) {
        long period = configuration.getPeriodSeconds();
        long firstSlot = epochSeconds / period * period;
        StringBuilder result = new StringBuilder();
        for (int index = 0; index < WINDOW_SIZE; index++) {
            long slot = firstSlot + index * period;
            result.append(slot).append('=').append(TotpGenerator.generate(configuration, slot)).append('\n');
        }
        return result.toString();
    }
}
