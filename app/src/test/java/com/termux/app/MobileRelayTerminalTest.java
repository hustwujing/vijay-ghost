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

    @Test public void relayTerminalUsesNativeKeyboardAndModifierKeys() {
        Intent intent = new Intent(RuntimeEnvironment.getApplication(), TermuxActivity.class)
            .putExtra(TermuxActivity.EXTRA_MOBILE_RELAY_SHOW_KEYBOARD, true);
        TermuxActivity activity = Robolectric.buildActivity(TermuxActivity.class, intent).create().get();
        Assert.assertEquals(View.VISIBLE,activity.findViewById(R.id.terminal_toolbar_view_pager).getVisibility());
        com.termux.shared.termux.extrakeys.ExtraKeyButton[][] keys=activity.getTermuxTerminalExtraKeys().getExtraKeysInfo().getMatrix();
        Assert.assertEquals(1,keys.length);
        java.util.List<String> actual=new java.util.ArrayList<>();for(com.termux.shared.termux.extrakeys.ExtraKeyButton key:keys[0])actual.add(key.getKey());
        Assert.assertEquals(java.util.Arrays.asList("ESC","CTRL","ALT","LEFT","DOWN","UP","RIGHT","KEYBOARD","TAB"),actual);
    }

    @Test public void footerContainsStatusOnlyAndActionsLiveInDrawer() {
        Intent intent=new Intent(RuntimeEnvironment.getApplication(),TermuxActivity.class).putExtra(TermuxActivity.EXTRA_MOBILE_RELAY_SHOW_KEYBOARD,true);
        TermuxActivity activity=Robolectric.buildActivity(TermuxActivity.class,intent).create().get();
        View controls=activity.findViewById(R.id.mr_terminal_controls);
        float density=activity.getResources().getDisplayMetrics().density;
        controls.measure(View.MeasureSpec.makeMeasureSpec((int)(320*density),View.MeasureSpec.EXACTLY),View.MeasureSpec.makeMeasureSpec((int)(52*density),View.MeasureSpec.EXACTLY));
        controls.layout(0,0,controls.getMeasuredWidth(),controls.getMeasuredHeight());
        Assert.assertNull(controls.findViewById(R.id.mr_terminal_commands));
        Assert.assertNotNull(activity.findViewById(R.id.left_drawer).findViewById(R.id.mr_terminal_commands));
        Assert.assertTrue(controls.isClickable());
    }

    @Test public void advancedTerminalPreservesUpstreamLayout() {
        TermuxActivity activity = Robolectric.buildActivity(TermuxActivity.class).create().get();
        Assert.assertEquals(View.GONE, activity.findViewById(R.id.mr_terminal_controls).getVisibility());
    }
}
