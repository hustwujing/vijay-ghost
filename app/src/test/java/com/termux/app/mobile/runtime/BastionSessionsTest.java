package com.termux.app.mobile.runtime;

import com.termux.app.mobile.shortcut.ConnectionShortcut;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import static com.termux.app.mobile.runtime.BastionSessions.State.*;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=28)
public class BastionSessionsTest {
    @Test public void renderedPromptWorksAcrossWrappedRowsAndRejectsAmbiguousOutput(){
        assertTrue(BastionPrompt.matches("(env) (base) root@dev-\n01:~ # ","dev-01"));
        assertTrue(BastionPrompt.matches("[alice@DEV-01.example.org ~]$ ","dev-01"));
        assertFalse(BastionPrompt.matches("user@relay -> s dev-01","dev-01"));
        assertFalse(BastionPrompt.matches("alice@dev-012:~ #","dev-01"));
        assertFalse(BastionPrompt.matches("host:dev-01\n$","dev-01"));
    }

    @Test public void targetPromptAndLiveSessionAreBothRequired(){
        BastionSessions.Attempt attempt=new BastionSessions.Attempt();
        assertEquals(CONNECTING,attempt.update(false,true,0));
        assertEquals(CONNECTED,attempt.update(true,true,0));
        assertEquals(CONNECTED,attempt.update(false,true,0));
        assertEquals(UNKNOWN,attempt.update(false,false,69));
        assertEquals(FAILED,new BastionSessions.Attempt().update(false,false,69));
        assertEquals(UNKNOWN,new BastionSessions.Attempt().update(false,false,0));
        assertEquals(UNKNOWN,new BastionSessions.Attempt().update(false,false,-9));
    }
    @Test public void markerRecordsTimeOnceAndSessionExitClearsGreen() throws Exception {
        android.content.Context context=org.robolectric.RuntimeEnvironment.getApplication();
        com.termux.terminal.TerminalSession session=new com.termux.terminal.TerminalSession(
                "/test","/",new String[0],new String[0],100,null);
        org.robolectric.util.ReflectionHelpers.setField(session,"mShellPid",123);
        java.io.File marker=java.io.File.createTempFile("bastion","test",context.getCacheDir());
        long timestamp=marker.lastModified();
        String identity="demo|machine|BASTION|host|";
        BastionSessions.watchMarker(context,identity,marker,session);
        for(int i=0;i<100 && BastionSessions.state(identity)!=CONNECTED;i++)Thread.sleep(10);
        assertEquals(CONNECTED,BastionSessions.state(identity));
        assertFalse(marker.exists());
        assertTrue(timestamp>0);
        assertEquals(timestamp,BastionSessions.lastConnected(context,identity));
        assertEquals(0,BastionSessions.lastConnected(context,"other|machine|BASTION|host|"));
        org.robolectric.util.ReflectionHelpers.setField(session,"mShellPid",-1);
        assertEquals(UNKNOWN,BastionSessions.state(identity));
        BastionSessions.starting(identity);
        BastionSessions.failed(identity);
        assertEquals(FAILED,BastionSessions.state(identity));
        assertEquals(timestamp,BastionSessions.lastConnected(context,identity));
    }

    @Test public void connectionOutcomeIsScopedToAccountShortcutAndMachine(){
        ConnectionShortcut a=new ConnectionShortcut("jump","Demo",ConnectionShortcut.Type.BASTION,"dev-01","");
        ConnectionShortcut b=new ConnectionShortcut("jump","Demo",ConnectionShortcut.Type.BASTION,"dev-02","");
        String id=BastionSessions.identity("alice",a);
        BastionSessions.starting(id);
        assertEquals(CONNECTING,BastionSessions.state(id));
        BastionSessions.failed(id);
        assertEquals(FAILED,BastionSessions.state(id));
        assertEquals(UNKNOWN,BastionSessions.state(BastionSessions.identity("alice",b)));
        assertEquals(UNKNOWN,BastionSessions.state(BastionSessions.identity("bob",a)));
    }
}
