package com.termux.app.mobile.phonekey;

import org.junit.Assert;
import org.junit.Test;

public class PhoneLoginCommandTest {

    @Test
    public void buildsProxyJumpCommandForAllocatedPort() {
        Assert.assertEquals("ssh -J wujing03@relay.bilibili.co -p 43127 u0_a193@localhost",
            PhoneLoginCommand.create("wujing03", 43127, "u0_a193"));
    }

    @Test(expected = IllegalStateException.class)
    public void rejectsUnallocatedPort() {
        PhoneLoginCommand.create("wujing03", 0, "u0_a193");
    }
}
