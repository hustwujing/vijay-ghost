package com.termux.app;

import android.content.Intent;
import android.view.View;
import com.termux.R;
import org.junit.Assert;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28)
public class MobileRelayTerminalTest {
    @Test public void externalHomeAliasCannotSupplyConnectionCommands() {
        Intent external = new Intent().setClassName(RuntimeEnvironment.getApplication().getPackageName(), "com.termux.HomeActivity")
            .putExtra(TermuxActivity.EXTRA_MOBILE_RELAY_COMMAND, "/unexpected/command");
        Assert.assertFalse(TermuxActivity.isMobileRelayCommand(external));
        Intent internal = new Intent(RuntimeEnvironment.getApplication(), TermuxActivity.class)
            .putExtra(TermuxActivity.EXTRA_MOBILE_RELAY_COMMAND, "/connection/command");
        Assert.assertTrue(TermuxActivity.isMobileRelayCommand(internal));
    }

    @Test public void relayTerminalHasAlwaysReachableKeyboardButton() {
        Intent intent = new Intent(RuntimeEnvironment.getApplication(), TermuxActivity.class)
            .putExtra(TermuxActivity.EXTRA_MOBILE_RELAY_SHOW_KEYBOARD, true);
        TermuxActivity activity = Robolectric.buildActivity(TermuxActivity.class, intent).create().get();
        Assert.assertEquals(View.VISIBLE, activity.findViewById(R.id.mobile_relay_keyboard).getVisibility());
        Assert.assertTrue(activity.findViewById(R.id.mobile_relay_keyboard).isClickable());
    }

    @Test public void advancedTerminalPreservesUpstreamLayout() {
        TermuxActivity activity = Robolectric.buildActivity(TermuxActivity.class).create().get();
        Assert.assertEquals(View.GONE, activity.findViewById(R.id.mobile_relay_keyboard).getVisibility());
    }
}
