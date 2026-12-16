package com.termux.app.mobile.terminal;

import org.junit.Test;
import static org.junit.Assert.*;

public class TerminalSettingsDataTest {
    @Test public void acceptsNativeKeyboardAndDrawerActions() {
        assertArrayEquals(new String[]{"KEYBOARD", "DRAWER"},
            new TerminalSettingsData(14, "KEYBOARD,DRAWER", "", false).keys());
    }
    @Test public void preservesCommandsForInsertionWithoutEnter() {
        TerminalSettingsData data = new TerminalSettingsData(18, "TAB,ESC,LEFT", "git status\nls -la", true);
        assertArrayEquals(new String[]{"git status", "ls -la"}, data.commandList());
        assertArrayEquals(new String[]{"TAB", "ESC", "LEFT"}, data.keys());
    }
    @Test(expected=IllegalArgumentException.class) public void rejectsCarriageReturnExecution() {
        new TerminalSettingsData(14, "TAB", "ls\rwhoami", false);
    }
    @Test(expected=IllegalArgumentException.class) public void rejectsEscapeSequence() {
        new TerminalSettingsData(14, "TAB", "ls\u001b[20~", false);
    }
    @Test(expected=IllegalArgumentException.class) public void rejectsUnknownKey() {
        new TerminalSettingsData(14, "ENTER", "", false);
    }
    @Test(expected=IllegalArgumentException.class) public void rejectsDuplicateModifierButtons() {
        new TerminalSettingsData(14, "CTRL,TAB,CTRL", "", false);
    }
    @Test(expected=IllegalArgumentException.class) public void rejectsUnusableFont() {
        new TerminalSettingsData(1000, "TAB", "", false);
    }
}
