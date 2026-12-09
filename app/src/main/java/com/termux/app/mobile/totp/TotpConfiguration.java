package com.termux.app.mobile.totp;

import java.util.Arrays;
import java.util.Objects;

public final class TotpConfiguration {

    private final String label;
    private final byte[] secret;
    private final int digits;
    private final int periodSeconds;
    private final String macAlgorithm;

    public TotpConfiguration(String label, byte[] secret, int digits, int periodSeconds, String macAlgorithm) {
        this.label = label == null ? "" : label;
        this.secret = Objects.requireNonNull(secret, "secret").clone();
        this.digits = digits;
        this.periodSeconds = periodSeconds;
        this.macAlgorithm = Objects.requireNonNull(macAlgorithm, "macAlgorithm");
    }

    public String getLabel() {
        return label;
    }

    public byte[] getSecret() {
        return secret.clone();
    }

    public int getDigits() {
        return digits;
    }

    public int getPeriodSeconds() {
        return periodSeconds;
    }

    public String getMacAlgorithm() {
        return macAlgorithm;
    }

    @Override
    public boolean equals(Object other) {
        if (this == other) return true;
        if (!(other instanceof TotpConfiguration)) return false;
        TotpConfiguration that = (TotpConfiguration) other;
        return digits == that.digits && periodSeconds == that.periodSeconds &&
            label.equals(that.label) && Arrays.equals(secret, that.secret) &&
            macAlgorithm.equals(that.macAlgorithm);
    }

    @Override
    public int hashCode() {
        int result = Objects.hash(label, digits, periodSeconds, macAlgorithm);
        return 31 * result + Arrays.hashCode(secret);
    }
}
