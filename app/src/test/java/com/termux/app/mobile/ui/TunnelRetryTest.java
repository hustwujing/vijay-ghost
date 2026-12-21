package com.termux.app.mobile.ui;
import android.app.AlertDialog;
import android.content.*;
import com.termux.app.mobile.runtime.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowAlertDialog;
@RunWith(RobolectricTestRunner.class) @Config(sdk=28)
public class TunnelRetryTest {
    @Test public void offlinePrimaryActionActuallyRequestsReconnect(){
        android.app.Activity activity=Robolectric.buildActivity(android.app.Activity.class).setup().get();
        TunnelStatusView view=new TunnelStatusView(activity);view.setSnapshot(new RelayHealthProbe.Snapshot(RelayHealthProbe.State.OFFLINE,0));activity.setContentView(view);
        view.performClick();AlertDialog dialog=ShadowAlertDialog.getLatestAlertDialog();
        Assert.assertEquals("立即重试",dialog.getButton(DialogInterface.BUTTON_POSITIVE).getText().toString());
        dialog.getButton(DialogInterface.BUTTON_POSITIVE).performClick();
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
        Assert.assertTrue(dialog.isShowing());
        Assert.assertFalse(dialog.getButton(DialogInterface.BUTTON_POSITIVE).isEnabled());
        Intent started=Shadows.shadowOf(RuntimeEnvironment.getApplication()).getNextStartedService();
        Assert.assertNotNull(started);Assert.assertEquals("retry",started.getAction());
        Assert.assertEquals(RelayTunnelService.class.getName(),started.getComponent().getClassName());
    }
}
