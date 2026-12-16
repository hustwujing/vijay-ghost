package com.termux.app.mobile.diagnostics;
import org.junit.*;
public class ConnectionDiagnosisTest {
    @Test public void reportOnlyIncludesWhitelistedCodesNotArbitraryDiagnostics() {
        Assert.assertFalse(ConnectionDiagnosis.message("password=real-secret").contains("real-secret"));
        Assert.assertTrue(ConnectionDiagnosis.message("otp_rejected").contains("动态口令"));
        Assert.assertTrue(ConnectionDiagnosis.message("dns_failed").contains("域名"));
        Assert.assertTrue(ConnectionDiagnosis.message("tcp_failed").contains("VPN"));
    }
}
