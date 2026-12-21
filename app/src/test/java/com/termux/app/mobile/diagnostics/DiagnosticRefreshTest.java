package com.termux.app.mobile.diagnostics;
import android.content.Context;
import android.os.Looper;
import com.termux.app.mobile.runtime.*;
import com.termux.app.mobile.ui.StatusCard;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.*;
import org.robolectric.android.controller.ActivityController;
import java.util.concurrent.TimeUnit;
@RunWith(RobolectricTestRunner.class)
@Config(sdk=28,shadows={DiagnosticRefreshTest.Probe.class,DiagnosticRefreshTest.Service.class})
public class DiagnosticRefreshTest {
    @Test public void healthyTunnelDoesNotEnableMissingPasswordOrOverwriteLoginResult() throws Exception {
        Context context=RuntimeEnvironment.getApplication();
        new com.termux.app.mobile.OnboardingStateRepository(context).save(
            new com.termux.app.mobile.OnboardingState(com.termux.app.mobile.OnboardingState.Step.COMPLETE,"tester",0,true,true));
        Probe.healthy=true;
        Service.state=RelayMaintenance.State.CONNECTED;
        ActivityController<ConnectionDiagnosticsActivity> owner=Robolectric.buildActivity(ConnectionDiagnosticsActivity.class).setup();
        try {
            android.view.View root=owner.get().getWindow().getDecorView();
            android.widget.Button verify=root.findViewWithTag("verify_saved");
            android.widget.TextView result=root.findViewWithTag("login_result");
            Assert.assertNotNull(verify);
            Assert.assertFalse(verify.isEnabled());
            waitFor(findCard(root),"通过");
            Assert.assertTrue(result.getText().toString().contains("未保存 AD 密码"));
            context.getSharedPreferences("mobile_relay_secure_relay_credential",0)
                .edit().putString("tester","synthetic-ciphertext").commit();
            owner.pause().resume();
            Assert.assertTrue(verify.isEnabled());
            Assert.assertTrue(result.getText().toString().contains("尚未验证"));
        } finally { owner.pause().stop().destroy(); }
    }
    @Implements(ConnectionDiagnostics.class) public static class Probe {
        static volatile boolean healthy;
        @Implementation public static ConnectionDiagnostics.Report run(Context c){ConnectionDiagnostics.Report r=new ConnectionDiagnostics.Report();r.network=r.vpn=r.dns=r.tcp=true;r.reason=healthy?"verified":"forward_unavailable";r.health=new RelayHealthProbe.Snapshot(healthy?RelayHealthProbe.State.HEALTHY:RelayHealthProbe.State.PARTIAL,healthy?43210:0);return r;}
    }
    @Implements(RelayTunnelService.class) public static class Service {
        static RelayMaintenance.State state;
        static volatile boolean pending;
        static volatile long revision;
        @Implementation public static boolean retryPending(){return pending;}
        @Implementation public static long retryRevision(){return revision;}
        @Implementation public static void retryNow(Context c){pending=true;}
        @Implementation public static RelayMaintenance.State currentState(){return state;}
        @Implementation public static int retrySeconds(){return 0;}
        @Implementation public static boolean isPaused(Context c){return false;}
    }
    @Test public void recoveredServiceRefreshesTheVisibleCardWithoutReopeningPage() throws Exception {
        Probe.healthy=false;Service.state=RelayMaintenance.State.RETRYING;
        ActivityController<ConnectionDiagnosticsActivity> activity=Robolectric.buildActivity(ConnectionDiagnosticsActivity.class).setup();
        try{
            StatusCard card=findCard(activity.get().getWindow().getDecorView());
            waitFor(card,"关注");
            Probe.healthy=true;Service.state=RelayMaintenance.State.CONNECTED;
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(1,TimeUnit.SECONDS);
            waitFor(card,"通过");
        }finally{activity.pause().stop().destroy();}
    }
    @Test public void manualRetryWaitsForCompletionEvenWhenStateIsUnchanged() throws Exception {
        Probe.healthy=false;Service.state=RelayMaintenance.State.CONNECTED;
        ActivityController<ConnectionDiagnosticsActivity> activity=Robolectric.buildActivity(ConnectionDiagnosticsActivity.class).setup();
        try{
            android.view.View root=activity.get().getWindow().getDecorView();
            StatusCard card=findCard(root);
            waitFor(card,"关注");
            android.widget.Button retry=findRetry(root);
            Assert.assertNotNull(retry);
            retry.performClick();
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(1,TimeUnit.SECONDS);
            waitFor(card,"检测中");
            Assert.assertFalse(retry.isEnabled());
            Probe.healthy=true;
            Service.revision++;
            Service.pending=false;
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(1,TimeUnit.SECONDS);
            waitFor(card,"通过");
            Assert.assertTrue(retry.isEnabled());
        }finally{Service.pending=false;Service.revision=0;activity.pause().stop().destroy();}
    }

    private android.widget.Button findRetry(android.view.View v) {
        if(v instanceof android.widget.Button && "立即重试".contentEquals(((android.widget.Button)v).getText()))
            return (android.widget.Button)v;
        if(v instanceof android.view.ViewGroup) {
            android.view.ViewGroup group=(android.view.ViewGroup)v;
            for(int i=0;i<group.getChildCount();i++) {
                android.widget.Button found=findRetry(group.getChildAt(i));
                if(found!=null)return found;
            }
        }
        return null;
    }

    private StatusCard findCard(android.view.View v){
        if(v instanceof StatusCard&&v.getContentDescription().toString().startsWith("手机回连"))return (StatusCard)v;
        if(v instanceof android.view.ViewGroup){android.view.ViewGroup g=(android.view.ViewGroup)v;for(int i=0;i<g.getChildCount();i++){StatusCard c=findCard(g.getChildAt(i));if(c!=null)return c;}}
        return null;
    }
    private void waitFor(StatusCard card,String label)throws Exception{
        Assert.assertNotNull(card);long end=System.nanoTime()+TimeUnit.SECONDS.toNanos(3);
        while(System.nanoTime()<end){Shadows.shadowOf(Looper.getMainLooper()).idle();if(card.getContentDescription().toString().contains(label))return;Thread.sleep(10);}
        Assert.fail("Card did not refresh to "+label+": "+card.getContentDescription());
    }
}
