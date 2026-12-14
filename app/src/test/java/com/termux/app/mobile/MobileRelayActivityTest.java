package com.termux.app.mobile;

import android.app.AlertDialog;
import android.content.DialogInterface;

import com.termux.R;

import org.junit.Assert;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowAlertDialog;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28)
public class MobileRelayActivityTest {

    @Test
    public void shortcutDialogUsesChineseCancelLabel() {
        MobileRelayActivity activity = Robolectric.buildActivity(MobileRelayActivity.class).setup().get();

        activity.findViewById(R.id.mobile_relay_add_shortcut_button).performClick();

        AlertDialog dialog = ShadowAlertDialog.getLatestAlertDialog();
        Assert.assertNotNull(dialog);
        Assert.assertEquals("取消",
            dialog.getButton(DialogInterface.BUTTON_NEGATIVE).getText().toString());
    }
}
