package com.termux.app.mobile.totp;

import android.content.ClipboardManager;
import android.content.ClipData;
import android.content.Context;
import android.os.Looper;
import java.util.concurrent.TimeUnit;
import org.junit.Assert;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class) @Config(sdk=28)
public class SensitiveClipboardTest {
    private final Context context=RuntimeEnvironment.getApplication();
    private final ClipboardManager clipboard=(ClipboardManager)context.getSystemService(Context.CLIPBOARD_SERVICE);
    @Test public void copyMarksSensitiveAndClearsOnlyItsOwnExpiredValue() {
        SensitiveClipboard.copy(context,"TEST-ONLY");
        Assert.assertEquals("TEST-ONLY",clipboard.getPrimaryClip().getItemAt(0).getText());
        Assert.assertTrue(clipboard.getPrimaryClipDescription().getExtras().getBoolean("android.content.extra.IS_SENSITIVE"));
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(61,TimeUnit.SECONDS);
        Assert.assertFalse(clipboard.hasPrimaryClip());
    }
    @Test public void laterUserClipboardIsNotErased() {
        SensitiveClipboard.copy(context,"TEST-ONLY");
        clipboard.setPrimaryClip(ClipData.newPlainText("note","keep this"));
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(61,TimeUnit.SECONDS);
        Assert.assertEquals("keep this",clipboard.getPrimaryClip().getItemAt(0).getText());
    }
}
