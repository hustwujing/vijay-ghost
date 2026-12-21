package com.termux.app.mobile.files;

import android.app.Activity;
import android.app.AlertDialog;
import android.widget.TextView;
import com.termux.R;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowAlertDialog;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28, application = android.app.Application.class)
public class DeleteCopyTest {
    @Test public void cancelAndBackNeverDelete() {
        try (org.robolectric.android.controller.ActivityController<Activity> host =
                Robolectric.buildActivity(Activity.class).setup()) {
            Activity a = host.get();
            a.setTheme(R.style.Theme_MobileRelay);
            AtomicInteger calls = new AtomicInteger();
            for (int action : new int[]{AlertDialog.BUTTON_NEGATIVE, 0, AlertDialog.BUTTON_POSITIVE}) {
                RemoteFilesActivity.askDeleteCopy(a, "验收.txt", action != 0, calls::incrementAndGet);
                AlertDialog dialog = ShadowAlertDialog.getLatestAlertDialog();
                assertTrue(dialog.isShowing());
                String message = ((TextView) dialog.findViewById(android.R.id.message)).getText().toString();
                assertTrue(message.contains("验收.txt") && message.contains("传输记录"));
                assertTrue(message.contains("远端原件") && message.contains("另存"));
                if (action == 0) assertTrue(message.contains("重新下载"));
                assertEquals(0, calls.get());
                if (action == 0) dialog.cancel();
                else dialog.getButton(action).performClick();
                org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
                assertEquals(action == AlertDialog.BUTTON_POSITIVE ? 1 : 0, calls.get());
            }
        }
    }
}
