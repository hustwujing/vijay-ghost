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

    @Test(expected = IllegalStateException.class)
    public void refusesAStalePortWhenChannelIsNotVerified() {
        PhoneLoginCommand.createVerified(false, "wujing03", 43127, "u0_a193");
    }

    @Test public void usesCurrentVerifiedPortAfterReallocation() {
        Assert.assertTrue(PhoneLoginCommand.createVerified(true, "wujing03", 44001, "u0_a193").contains("-p 44001 "));
    }

    @Test public void dedicatedKeyUsesShellAppropriateQuotedPath() {
        Assert.assertEquals("ssh -i ~/.ssh/id_vijay_phone -J tester@relay.bilibili.co -p 44001 phone@localhost",
            PhoneLoginCommand.createVerified(true, "tester", 44001, "phone", true, false));
        Assert.assertEquals("ssh -i \"$env:USERPROFILE/.ssh/id_vijay_phone\" -J tester@relay.bilibili.co -p 44001 phone@localhost",
            PhoneLoginCommand.createVerified(true, "tester", 44001, "phone", true, true));
        Assert.assertEquals("ssh -J tester@relay.bilibili.co -p 44001 phone@localhost",
            PhoneLoginCommand.createVerified(true, "tester", 44001, "phone", false, true));
    }

    @Test(expected = IllegalStateException.class) public void dedicatedKeyCannotBypassHealthVerification() {
        PhoneLoginCommand.createVerified(false, "tester", 44001, "phone", true, true);
    }
}
