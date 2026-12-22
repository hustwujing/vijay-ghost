package com.termux.app.mobile.desktop;

import android.content.Context;
import com.termux.app.mobile.shortcut.*;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.Config;
import org.json.JSONObject;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class) @Config(sdk=28)
public class DesktopInsightsTest {
    @Test public void samplesUseMatchingSessionAndAccumulateAcrossTransports() throws Exception {
        Context c=RuntimeEnvironment.getApplication();
        new ConnectionShortcutRepository(c).save(new ConnectionShortcut("mini","Studio","host","demo"));
        DesktopInsights a=new DesktopInsights(c,"mini","session-a");
        JSONObject info=new JSONObject().put("version","0.5.2").put("build","31")
            .put("update","无本机更新包").put("screen",true).put("access",true).put("protocol",1);
        a.accept(info.put("session","other").toString());
        assertFalse(a.report().contains("0.5.2"));
        a.accept(info.put("session","session-a").toString());
        assertTrue(a.report().contains("0.5.2 (31)"));
        a.add(21);a.add(-1);a.add(42);a.flush();
        assertTrue(c.getSharedPreferences("desktop_usage",0).getAll().containsValue(63L));
        a.accept(info.put("update","unknown-host-name").toString());
        assertFalse(a.report().contains("unknown-host-name"));
    }
}
