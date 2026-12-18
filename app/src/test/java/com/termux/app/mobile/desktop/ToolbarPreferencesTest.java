package com.termux.app.mobile.desktop;

import org.junit.Test;
import static org.junit.Assert.*;
import static com.termux.app.mobile.desktop.DesktopWebView.ToolbarPreferences.valid;

public class ToolbarPreferencesTest {
    @Test public void acceptsOnlyFixedBoundedSettings() {
        assertTrue(valid("1,1,100,1,30"));
        assertTrue(valid("0,0,0,0,5"));
        for (String bad : new String[]{null, "", "0,1,101,1,10", "0,1,50,1,31",
                "1,1,40,2,10", "1,1,0,0,4", "1,1,0,0,5,extra"}) assertFalse(valid(bad));
    }
}
