package com.termux.app.mobile.enrollment;

import org.junit.Assert;
import org.junit.Test;

public class DashboardResponseParserTest {

    @Test
    public void parsesPublicKeyResponse() {
        String json = "{\"code\":0,\"data\":{\"key\":\"PUBLIC_KEY_BODY\"}}";

        Assert.assertEquals("PUBLIC_KEY_BODY", DashboardResponseParser.parsePublicKey(json));
    }

    @Test
    public void parsesNewSeedFromLoginResponse() {
        String json = "{\"code\":-601,\"data\":{\"seed\":\"JBSWY3DPEHPK3PXP\",\"userType\":1}}";

        EnrollmentResult result = DashboardResponseParser.parseLogin(json, "wujing03");

        Assert.assertEquals(EnrollmentResult.Status.SUCCESS, result.getStatus());
        Assert.assertEquals("otpauth://totp/wujing03%40op-jumper?secret=JBSWY3DPEHPK3PXP", result.getOtpauth());
    }

    @Test
    public void requestsResetWhenLoginSucceedsWithoutSeed() {
        EnrollmentResult result = DashboardResponseParser.parseLogin(
            "{\"code\":0,\"message\":\"ok\",\"data\":{}}", "wujing03");

        Assert.assertEquals(EnrollmentResult.Status.RESET_REQUIRED, result.getStatus());
        Assert.assertNull(result.getOtpauth());
    }

    @Test
    public void requestsResetWhenExistingTokenIsRequired() {
        EnrollmentResult result = DashboardResponseParser.parseLogin(
            "{\"code\":-602,\"message\":\"token required\"}", "wujing03");

        Assert.assertEquals(EnrollmentResult.Status.RESET_REQUIRED, result.getStatus());
        Assert.assertNull(result.getOtpauth());
    }

    @Test
    public void returnsSafeErrorWithoutEchoingSensitiveResponse() {
        String sensitive = "{\"code\":-1,\"message\":\"bad password SECRET_VALUE\"}";

        EnrollmentResult result = DashboardResponseParser.parseLogin(sensitive, "wujing03");

        Assert.assertEquals(EnrollmentResult.Status.ERROR, result.getStatus());
        Assert.assertTrue(result.getMessage().contains("-1"));
        Assert.assertFalse(result.getMessage().contains("SECRET_VALUE"));
    }

    @Test
    public void rejectsMalformedResponses() {
        Assert.assertEquals(EnrollmentResult.Status.ERROR,
            DashboardResponseParser.parseLogin("not-json", "wujing03").getStatus());
        Assert.assertNull(DashboardResponseParser.parsePublicKey("{\"code\":0,\"data\":{}}"));
    }
}
