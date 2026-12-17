package com.termux.app.mobile.terminal;

import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.TextView;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28)
public class TerminalSettingsActivityTest {
    private TextView lookup(View view, String text) {
        if (view instanceof TextView) {
            TextView item = (TextView)view;
            if (text.equals(item.getText().toString()) || text.equals(item.getHint())) return item;
        }
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup)view;
            for (int i = 0; i < group.getChildCount(); i++) {
                TextView match = lookup(group.getChildAt(i), text);
                if (match != null) return match;
            }
        }
        return null;
    }

    @Test public void editingAliasPreservesCommandAfterReopening() {
        TerminalSettingsActivity activity = Robolectric.buildActivity(TerminalSettingsActivity.class).setup().get();
        View root = activity.getWindow().getDecorView();
        ((EditText)lookup(root, "显示名称（选填）")).setText("列出文件");
        lookup(root, "保存").performClick();
        assertTrue(activity.isFinishing());
        TerminalSettingsActivity reopened = Robolectric.buildActivity(TerminalSettingsActivity.class).setup().get();
        View next = reopened.getWindow().getDecorView();
        assertNotNull(lookup(next, "列出文件"));
        assertNotNull(lookup(next, "ls -a"));
        assertNotNull(lookup(next, "codex --dangerously-bypass-approvals-and-sandbox"));
        assertNotNull(lookup(next, "herdr"));
    }
}
