package com.termux.app.mobile.totp;

import java.nio.ByteBuffer;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

public final class TotpGenerator {

    private TotpGenerator() {}

    public static String generate(TotpConfiguration configuration, long epochSeconds) {
        try {
            long counter = epochSeconds / configuration.getPeriodSeconds();
            byte[] message = ByteBuffer.allocate(8).putLong(counter).array();
            Mac mac = Mac.getInstance(configuration.getMacAlgorithm());
            mac.init(new SecretKeySpec(configuration.getSecret(), configuration.getMacAlgorithm()));
            byte[] digest = mac.doFinal(message);
            int offset = digest[digest.length - 1] & 0x0f;
            int binary = ((digest[offset] & 0x7f) << 24) |
                ((digest[offset + 1] & 0xff) << 16) |
                ((digest[offset + 2] & 0xff) << 8) |
                (digest[offset + 3] & 0xff);
            int modulus = configuration.getDigits() == 8 ? 100_000_000 : 1_000_000;
            return String.format(LocaleHolder.ROOT, "%0" + configuration.getDigits() + "d", binary % modulus);
        } catch (Exception error) {
            throw new IllegalStateException("Unable to generate TOTP", error);
        }
    }

    private static final class LocaleHolder {
        private static final java.util.Locale ROOT = java.util.Locale.ROOT;
    }
}
