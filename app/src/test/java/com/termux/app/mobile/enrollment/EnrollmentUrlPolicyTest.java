package com.termux.app.mobile.enrollment;

import org.junit.Assert;
import org.junit.Test;

public class EnrollmentUrlPolicyTest {

    @Test
    public void allowsOnlyExpectedHttpsEnrollmentHosts() {
        Assert.assertTrue(EnrollmentUrlPolicy.isAllowed("https://dashboard-mng.bilibili.co/login.html"));
        Assert.assertTrue(EnrollmentUrlPolicy.isAllowed("https://dashboard-mng.biliapi.net/api/v4/user/wechat_reset_token"));
        Assert.assertTrue(EnrollmentUrlPolicy.isAllowed("https://open.work.weixin.qq.com/wwopen/sso/qrConnect"));
    }

    @Test
    public void rejectsLookalikeNonHttpsAndMalformedUrls() {
        Assert.assertFalse(EnrollmentUrlPolicy.isAllowed("http://dashboard-mng.bilibili.co/login.html"));
        Assert.assertFalse(EnrollmentUrlPolicy.isAllowed("https://dashboard-mng.bilibili.co.evil.example/login"));
        Assert.assertFalse(EnrollmentUrlPolicy.isAllowed("https://evil.example/?next=dashboard-mng.bilibili.co"));
        Assert.assertFalse(EnrollmentUrlPolicy.isAllowed("not a url"));
        Assert.assertFalse(EnrollmentUrlPolicy.isAllowed(null));
    }

    @Test
    public void upgradesOnlyExactDashboardHttpRedirects() {
        Assert.assertEquals("https://dashboard-mng.bilibili.co/list.html?from=wechat",
            EnrollmentUrlPolicy.secureDashboardRedirect(
                "http://dashboard-mng.bilibili.co/list.html?from=wechat"));
        Assert.assertNull(EnrollmentUrlPolicy.secureDashboardRedirect(
            "http://dashboard-mng.bilibili.co.evil.example/list.html"));
        Assert.assertNull(EnrollmentUrlPolicy.secureDashboardRedirect("http://evil.example/"));
    }
}
