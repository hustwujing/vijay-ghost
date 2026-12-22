package com.termux.app.mobile.ui;

import android.net.Network;
import android.os.Looper;
import android.widget.TextView;
import com.termux.R;
import com.termux.app.mobile.desktop.DesktopRoutePlanner.ProbeResult;
import com.termux.app.mobile.shortcut.ConnectionShortcut;
import com.termux.app.mobile.ui.MachineStatusMonitor.Status;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.*;
import org.robolectric.shadows.ShadowNetwork;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=28,application=android.app.Application.class)
@LooperMode(LooperMode.Mode.PAUSED)
public class MachineStatusMonitorTest {
    @Test public void colorsAndTime() {
        assertEquals(R.color.mr_green, Status.from(ProbeResult.LOCKED,false).color);
        assertEquals(R.color.mr_green, Status.from(ProbeResult.READY,false).color);
        assertEquals(R.color.mr_orange, Status.from(ProbeResult.PERMISSION_UNAVAILABLE,false).color);
        assertEquals(R.color.mr_secondary, Status.from(ProbeResult.TIMEOUT,false).color);
        assertEquals(R.color.mr_secondary, Status.from(ProbeResult.UNAVAILABLE,false).color);
        assertEquals(R.color.mr_danger, Status.from(ProbeResult.UNAVAILABLE,true).color);
        assertEquals("30 秒前",MachineStatusMonitor.age(30000));
    }
    @Test public void manualAndPeriodicChecksStopOffscreenAndRecoverOnNetworkChange() throws Exception {
        MachineStatusMonitor monitor = new MachineStatusMonitor();
        TextView label = new TextView(RuntimeEnvironment.getApplication());
        AtomicInteger calls = new AtomicInteger();
        Network[] link = {ShadowNetwork.newInstance(42)};
        monitor.bind(new ConnectionShortcut("office","Office","host","user"),label);
        try {
            monitor.start(()->link[0], target->{calls.incrementAndGet();return Status.READY;});
            assertTrue(label.getText().toString().contains("检查中"));
            label.performClick();
            awaitResult(label);
            assertEquals(1,calls.get());
            advance(30);
            assertTrue(label.getText().toString().contains("30 秒前"));
            advance(30);
            awaitResult(label);
            assertEquals(2,calls.get());
            label.performClick();
            awaitResult(label);
            assertEquals(3,calls.get());
            link[0]=null;
            advance(2);
            assertTrue(label.getText().toString().contains("手机网络不可用"));
            link[0]=ShadowNetwork.newInstance(43);
            advance(2);
            awaitResult(label);
            monitor.stop();
            advance(90);
            label.performClick();
            assertEquals(4,calls.get());
        } finally {monitor.close();}
    }
    @Test public void bastionNeverOpensDesktopProbeOrAssumesRelayImpliesSuccess(){
        MachineStatusMonitor monitor=new MachineStatusMonitor();
        TextView label=new TextView(RuntimeEnvironment.getApplication());
        String id="test|jump|BASTION|dev|";
        AtomicInteger calls=new AtomicInteger();
        try {
            monitor.bindBastion(new ConnectionShortcut("jump","Jump",ConnectionShortcut.Type.BASTION,"dev",""),id,label);
            monitor.start(()->ShadowNetwork.newInstance(42),target->{calls.incrementAndGet();return Status.READY;});
            assertTrue(label.getText().toString().contains("状态未知"));
            com.termux.app.mobile.runtime.BastionSessions.starting(id);
            advance(2);
            assertTrue(label.getText().toString().contains("连接中"));
            com.termux.app.mobile.runtime.BastionSessions.failed(id);
            advance(2);
            assertTrue(label.getText().toString().contains("连接失败"));
            advance(60);
            assertEquals(0,calls.get());
        } finally {monitor.close();}
    }

    @Test public void manualBastionCheckIsDeduplicatedExpiresAndNeverCreatesConnectedState() throws Exception{
        MachineStatusMonitor monitor=new MachineStatusMonitor();
        TextView label=new TextView(RuntimeEnvironment.getApplication());
        String id="demo|manual|BASTION|dev-01|";
        AtomicInteger calls=new AtomicInteger();
        Network net=ShadowNetwork.newInstance(7);
        monitor.manualProbe=(app,target,identity)->{
            calls.incrementAndGet();
            return com.termux.app.mobile.runtime.BastionProbe.Result.REACHABLE;
        };
        try{
            monitor.bindBastion(new ConnectionShortcut("manual","Jump",ConnectionShortcut.Type.BASTION,"dev-01",""),id,label);
            monitor.start(()->net,target->{fail("Desktop probe called");return Status.UNKNOWN;});
            advance(90);
            assertEquals(0,calls.get());
            assertTrue(label.performClick());label.performClick();
            assertTrue(label.getText().toString().contains("检测中"));
            for(int i=0;i<100&&!label.getText().toString().contains("可连接");i++){
                Shadows.shadowOf(Looper.getMainLooper()).idle();Thread.sleep(5);
            }
            assertTrue(label.getText().toString().contains("可连接"));
            assertEquals(1,calls.get());
            assertEquals(0,com.termux.app.mobile.runtime.BastionSessions.lastConnected(label.getContext(),id));
            advance(62);
            assertTrue(label.getText().toString().contains("状态未知"));
            assertEquals(1,calls.get());
        }finally{monitor.close();}
    }

    void advance(int seconds) {
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(seconds,TimeUnit.SECONDS);
    }
    void awaitResult(TextView label) throws Exception {
        for(int i=0;i<100;i++){
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            if(label.getText().toString().contains("在线"))return;
            Thread.sleep(5);
        }
        fail(label.getText().toString());
    }
}
