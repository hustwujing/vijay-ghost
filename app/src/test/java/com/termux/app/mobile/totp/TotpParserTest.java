package com.termux.app.mobile.totp;

import org.junit.Assert;
import org.junit.Test;

import java.nio.charset.StandardCharsets;

public class TotpParserTest {

    @Test
    public void parsesBase32WithSecureDefaults() {
        TotpConfiguration configuration = TotpParser.parse("JBSWY3DPEHPK3PXP");

        Assert.assertArrayEquals("Hello!\u00de\u00ad\u00be\u00ef".getBytes(StandardCharsets.ISO_8859_1),
            configuration.getSecret());
        Assert.assertEquals(6, configuration.getDigits());
        Assert.assertEquals(30, configuration.getPeriodSeconds());
        Assert.assertEquals("HmacSHA1", configuration.getMacAlgorithm());
    }

    @Test
    public void parsesOtpauthParameters() {
        TotpConfiguration configuration = TotpParser.parse(
            "otpauth://totp/wujing03%40dashboard?secret=JBSWY3DPEHPK3PXP&digits=8&period=45&algorithm=SHA256");

        Assert.assertEquals("wujing03@dashboard", configuration.getLabel());
        Assert.assertEquals(8, configuration.getDigits());
        Assert.assertEquals(45, configuration.getPeriodSeconds());
        Assert.assertEquals("HmacSHA256", configuration.getMacAlgorithm());
    }

    @Test
    public void rejectsInvalidConfiguration() {
        assertInvalid("not base32!");
        assertInvalid("otpauth://hotp/example?secret=JBSWY3DPEHPK3PXP");
        assertInvalid("otpauth://totp/example?digits=6");
        assertInvalid("otpauth://totp/example?secret=JBSWY3DPEHPK3PXP&digits=7");
        assertInvalid("otpauth://totp/example?secret=JBSWY3DPEHPK3PXP&period=0");
        assertInvalid("otpauth://totp/example?secret=JBSWY3DPEHPK3PXP&algorithm=MD5");
    }

    private static void assertInvalid(String value) {
        try {
            TotpParser.parse(value);
            Assert.fail("Expected invalid TOTP configuration: " + value);
        } catch (IllegalArgumentException expected) {
            Assert.assertNotNull(expected.getMessage());
        }
    }
}
