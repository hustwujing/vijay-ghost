package com.termux.app.mobile.totp;

import org.junit.Assert;
import org.junit.Test;

import java.nio.charset.StandardCharsets;

public class TotpGeneratorTest {

    @Test
    public void matchesRfc6238VectorsAt59Seconds() {
        assertCode("12345678901234567890", "HmacSHA1", "94287082");
        assertCode("12345678901234567890123456789012", "HmacSHA256", "46119246");
        assertCode("1234567890123456789012345678901234567890123456789012345678901234",
            "HmacSHA512", "90693936");
    }

    @Test
    public void padsSixDigitCodes() {
        TotpConfiguration configuration = new TotpConfiguration(
            "example", "12345678901234567890".getBytes(StandardCharsets.US_ASCII), 6, 30, "HmacSHA1");

        Assert.assertEquals("287082", TotpGenerator.generate(configuration, 59));
    }

    private static void assertCode(String secret, String algorithm, String expected) {
        TotpConfiguration configuration = new TotpConfiguration(
            "example", secret.getBytes(StandardCharsets.US_ASCII), 8, 30, algorithm);
        Assert.assertEquals(expected, TotpGenerator.generate(configuration, 59));
    }
}
