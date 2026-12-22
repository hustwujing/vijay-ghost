package com.termux.app;

import android.content.Intent;
import android.view.View;
import com.termux.R;
import com.termux.app.mobile.terminal.TerminalPreferences;
import com.termux.app.mobile.terminal.TerminalSettingsData;
import org.junit.Assert;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = {24,28,33})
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

    @Test public void footerOpensCommandsAndRetainsDrawerShortcut() {
        Intent intent=new Intent(RuntimeEnvironment.getApplication(),TermuxActivity.class).putExtra(TermuxActivity.EXTRA_MOBILE_RELAY_SHOW_KEYBOARD,true);
        TermuxActivity activity=Robolectric.buildActivity(TermuxActivity.class,intent).create().get();
        View controls=activity.findViewById(R.id.mr_terminal_controls);
        float density=activity.getResources().getDisplayMetrics().density;
        controls.measure(View.MeasureSpec.makeMeasureSpec((int)(320*density),View.MeasureSpec.EXACTLY),View.MeasureSpec.makeMeasureSpec((int)(32*density),View.MeasureSpec.EXACTLY));
        controls.layout(0,0,controls.getMeasuredWidth(),controls.getMeasuredHeight());
        View shortcut = controls.findViewById(R.id.mr_footer_commands);
        Assert.assertTrue(shortcut.getWidth() > 0);
        Assert.assertTrue(shortcut.getRight() <= controls.getWidth());
        new TerminalPreferences(activity).save(new TerminalSettingsData(14, TerminalSettingsData.DEFAULT_KEYS,
            "git status\npwd", false, "查看状态\n"));
        Assert.assertTrue(shortcut.performClick());
        android.widget.ListView list = org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog().getListView();
        Assert.assertEquals("查看状态", list.getItemAtPosition(0));
        Assert.assertEquals("pwd", list.getItemAtPosition(1));
        Assert.assertTrue(org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog().isShowing());
        Assert.assertNotNull(activity.findViewById(R.id.left_drawer).findViewById(R.id.mr_terminal_commands));
        Assert.assertTrue(controls.isClickable());
    }

    @Test public void advancedTerminalPreservesUpstreamLayout() {
        TermuxActivity activity = Robolectric.buildActivity(TermuxActivity.class).create().get();
        Assert.assertEquals(View.GONE, activity.findViewById(R.id.mr_terminal_controls).getVisibility());
    }
}
