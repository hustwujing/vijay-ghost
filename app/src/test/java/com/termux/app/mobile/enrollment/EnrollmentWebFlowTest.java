package com.termux.app.mobile.enrollment;

import org.junit.Assert;
import org.junit.Test;

public class EnrollmentWebFlowTest {

    @Test
    public void waitsWhileDashboardLoginIsStillVisible() {
        EnrollmentWebFlow flow = new EnrollmentWebFlow();

        Assert.assertEquals(EnrollmentWebFlow.Action.WAIT,
            flow.onPage("https://dashboard-mng.bilibili.co/login.html", "扫码登录"));
    }

    @Test
    public void opensResetWhenExistingSessionRedirectsToDashboard() {
        EnrollmentWebFlow flow = new EnrollmentWebFlow();

        Assert.assertEquals(EnrollmentWebFlow.Action.OPEN_RESET,
            flow.onPage("https://dashboard-mng.bilibili.co/list.html", "Dashboard"));
        Assert.assertEquals(EnrollmentWebFlow.Action.WAIT,
            flow.onPage("https://dashboard-mng.bilibili.co/list.html", "Dashboard"));
    }

    @Test
    public void opensResetAfterUserCompletesQrLogin() {
        EnrollmentWebFlow flow = new EnrollmentWebFlow();

        flow.onPage("https://dashboard-mng.bilibili.co/login.html", "扫码登录");
        Assert.assertEquals(EnrollmentWebFlow.Action.OPEN_RESET,
            flow.onPage("https://dashboard-mng.bilibili.co/", "管理后台"));
    }

    @Test
    public void acceptsWecomCallbackEvenWhenBodySaysUserNotLogin() {
        EnrollmentWebFlow flow = new EnrollmentWebFlow();
        flow.markResetOpened();

        Assert.assertEquals(EnrollmentWebFlow.Action.READY_TO_RETRY,
            flow.onPage("https://dashboard-mng.biliapi.net/api/v4/user/wechat_reset_token" +
                "?wechat_reset_token=abc&code=123&appid=wx0833", "User Not Login"));
    }

    @Test
    public void acceptsExplicitResetSuccessPage() {
        EnrollmentWebFlow flow = new EnrollmentWebFlow();
        flow.markResetOpened();

        Assert.assertEquals(EnrollmentWebFlow.Action.READY_TO_RETRY,
            flow.onPage("https://dashboard-mng.bilibili.co/", "动态口令重置成功"));
    }
}
