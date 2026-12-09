package com.termux.app.mobile.totp;

import org.junit.Assert;
import org.junit.Test;

import java.nio.charset.StandardCharsets;

public class TotpCodeWindowTest {

    @Test
    public void emitsCurrentAndTwoFutureCodesWithoutSecretMaterial() {
        TotpConfiguration configuration = new TotpConfiguration("account",
            "12345678901234567890".getBytes(StandardCharsets.US_ASCII), 6, 30, "HmacSHA1");

        String payload = TotpCodeWindow.create(configuration, 59);

        Assert.assertEquals("30=" + TotpGenerator.generate(configuration, 30) + "\n" +
            "60=" + TotpGenerator.generate(configuration, 60) + "\n" +
            "90=" + TotpGenerator.generate(configuration, 90) + "\n", payload);
        Assert.assertFalse(payload.contains("12345678901234567890"));
    }
}
