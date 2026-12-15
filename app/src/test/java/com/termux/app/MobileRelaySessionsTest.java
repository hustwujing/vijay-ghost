package com.termux.app;

import com.termux.terminal.TerminalSession;
import org.junit.Test;
import org.junit.Assert;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import java.util.Arrays;

@RunWith(RobolectricTestRunner.class) @Config(sdk=28)
public class MobileRelaySessionsTest {
    @Test public void reusesOnlyRunningSessionsForTheSameConnectionIdentity() {
        TerminalSession live = session(true), ended = session(false);
        MobileRelaySessions.remember(live,"account|id|host-a");
        MobileRelaySessions.remember(ended,"account|id|host-b");
        Assert.assertSame(live,MobileRelaySessions.find(Arrays.asList(live,ended),"account|id|host-a"));
        Assert.assertNull(MobileRelaySessions.find(Arrays.asList(live,ended),"account|id|host-b"));
        Assert.assertNull(MobileRelaySessions.find(Arrays.asList(live,ended),"other-account|id|host-a"));
        Assert.assertNull(MobileRelaySessions.find(Arrays.asList(live,ended),null));
    }
    private TerminalSession session(boolean running) {
        TerminalSession session = new TerminalSession("/test","/",new String[0],new String[0],100,null);
        org.robolectric.util.ReflectionHelpers.setField(session,"mShellPid",running ? 123 : -1);
        return session;
    }
}
