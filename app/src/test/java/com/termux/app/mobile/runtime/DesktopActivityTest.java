package com.termux.app.mobile.runtime;

import org.json.JSONObject;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.widget.EditText;
import com.termux.app.mobile.shortcut.ConnectionShortcut;
import com.termux.app.mobile.shortcut.ConnectionShortcutRepository;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.shadows.ShadowAlertDialog;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=28)
public class DesktopActivityTest {
    @Test public void passwordComesBeforeAnySshOrMacResponse() {
        Context context=RuntimeEnvironment.getApplication();
        new ConnectionShortcutRepository(context).save(new ConnectionShortcut("office","Office","host","tester"));
        for(boolean control:new boolean[]{false,true}) {
            Intent intent=new Intent(context,DesktopActivity.class)
                .putExtra("shortcut","office").putExtra("control",control);
            org.robolectric.android.controller.ActivityController<DesktopActivity> activity=
                Robolectric.buildActivity(DesktopActivity.class,intent).setup();
            AlertDialog dialog=ShadowAlertDialog.getLatestAlertDialog();
            assertTrue(dialog.isShowing());
            EditText field=dialog.getWindow().getDecorView().findViewWithTag("desktop_password");
            assertNotNull(field);
            assertFalse(field.isSaveEnabled());
            assertEquals(0,field.length());
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
            assertTrue(dialog.isShowing());
            assertNotNull(field.getError());
            dialog.cancel();
            activity.pause().stop().destroy();
        }
    }

    private String offer(boolean control) throws Exception {
        return new JSONObject().put("control",control).put("offer",new JSONObject()
            .put("type","offer").put("sdp","</script><script>unexpected()</script>")).toString();
    }
    @Test public void pageKeepsRemoteDataOutOfExecutableMarkup() throws Exception {
        DesktopActivity activity = Robolectric.buildActivity(DesktopActivity.class).create().get();
        String page = activity.buildPage(offer(false),false);
        assertFalse(page.contains("unexpected()"));
        assertFalse(page.contains("__CONFIG__"));
        assertTrue(page.contains("RTCPeerConnection"));
    }
    @Test(expected=java.io.IOException.class)
    public void rejectsControlWhenOnlyViewing() throws Exception {
        DesktopActivity activity = Robolectric.buildActivity(DesktopActivity.class).create().get();
        activity.buildPage(offer(true),false);
    }
}
