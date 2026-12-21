package com.termux.app.mobile.runtime;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.os.Looper;
import com.termux.app.mobile.OnboardingState;
import com.termux.app.mobile.OnboardingStateRepository;
import com.termux.app.mobile.ui.TunnelStatusView;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.*;
import org.robolectric.shadows.ShadowAlertDialog;
import java.util.concurrent.TimeUnit;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=28,shadows={RelayRecoveryTest.Runtime.class,RelayRecoveryTest.Ready.class,
    RelayRecoveryTest.Probe.class,RelayRecoveryTest.Session.class})
public class RelayRecoveryTest {
    @Implements(RuntimeReadiness.class) public static class Ready {
        @Implementation public static boolean isReady(){return true;}
    }
    @Implements(RuntimeProvisioner.class) public static class Runtime {
        static int starts;
        @Implementation public void provision(){}
        @Implementation public void configureRelay(String account){}
        @Implementation public void stop(){}
        @Implementation public boolean start(){starts++;return true;}
    }
    @Implements(RelayAuthenticator.class) public static class Session {
        @Implementation public boolean isConnected(){return true;}
    }
    @Implements(RelayHealthProbe.class) public static class Probe {
        static int checks;
        @Implementation public RelayHealthProbe.Snapshot check(){
            if(++checks<3)return new RelayHealthProbe.Snapshot(RelayHealthProbe.State.PARTIAL,23456,"verification_failed");
            return new RelayHealthProbe.Snapshot(RelayHealthProbe.State.HEALTHY,23456);
        }
    }

    public static void previewVerification(){
        android.os.SystemClock.sleep(5000);long now=android.os.SystemClock.elapsedRealtime();
        RelayProgress verifying=RelayProgress.begin(2,now-5000,0)
            .advance(RelayProgress.Step.RELAY,now-4900)
            .advance(RelayProgress.Step.FORWARD,now-3500)
            .advance(RelayProgress.Step.VERIFY,now-1600);
        org.robolectric.util.ReflectionHelpers.setStaticField(RelayTunnelService.class,"published",verifying);
    }

    @Test public void openSheetFollowsOneRetryAndIgnoresStalePartial() throws Exception {
        Context c=RuntimeEnvironment.getApplication();
        new OnboardingStateRepository(c).save(new OnboardingState(OnboardingState.Step.COMPLETE,"tester",0,true,true));
        Activity a=Robolectric.buildActivity(Activity.class).setup().get();
        TunnelStatusView view=new TunnelStatusView(a);
        a.setContentView(view);
        org.robolectric.android.controller.ServiceController<RelayTunnelService> owner=Robolectric.buildService(RelayTunnelService.class).create();
        try {
            view.start();
            view.performClick();
            AlertDialog sheet=ShadowAlertDialog.getLatestAlertDialog();
            sheet.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
            RelayTunnelService.retryNow(c);
            Intent retry=Shadows.shadowOf(RuntimeEnvironment.getApplication()).getNextStartedService();
            assertNull(Shadows.shadowOf(RuntimeEnvironment.getApplication()).getNextStartedService());
            owner.get().onStartCommand(retry,0,1);
            for(int i=0;i<250 && RelayTunnelService.retryPending();i++)Thread.sleep(10);
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(1,TimeUnit.SECONDS);
            assertEquals(1,Runtime.starts);
            assertEquals(3,Probe.checks);
            assertEquals(RelayMaintenance.State.CONNECTED,RelayTunnelService.currentState());
            assertEquals(23456,RelayTunnelService.progress().health.port);
            assertEquals(-1,RelayTunnelService.progress().duration(RelayProgress.Step.PASSWORD,1000));
            assertTrue(sheet.isShowing());
            assertEquals("重新检查",sheet.getButton(AlertDialog.BUTTON_POSITIVE).getText().toString());
            view.setSnapshot(new RelayHealthProbe.Snapshot(RelayHealthProbe.State.PARTIAL,0));
            assertEquals(RelayHealthProbe.State.HEALTHY,view.getState());
            assertTrue(view.getContentDescription().toString().contains("通道已连通"));
            sheet.dismiss();
        } finally {view.stop();owner.destroy();}
    }
}
