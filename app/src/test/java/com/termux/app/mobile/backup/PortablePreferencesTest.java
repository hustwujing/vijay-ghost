package com.termux.app.mobile.backup;
import android.content.Context;
import com.termux.app.mobile.shortcut.ConnectionShortcut;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;
@RunWith(RobolectricTestRunner.class) @Config(sdk=28,application=android.app.Application.class)
public class PortablePreferencesTest {
    @Test public void boundedPreferencesExcludeSecretsAndDesktopPins()throws Exception{
        Context c=RuntimeEnvironment.getApplication();
        ConnectionShortcut m=new ConnectionShortcut("demo","Work","host","user");
        c.getSharedPreferences("desktop_toolbar.demo",0).edit().putInt("padTall",60)
            .putString("combos","Cmd+Shift+S").putString("password","do-not-copy").apply();
        c.getSharedPreferences("machine_home",0).edit().putString("group.demo","工作")
            .putString("pinLaunch.demo.0","never").apply();
        JSONObject data=PortablePreferences.capture(c,m);
        assertEquals("工作",data.getString("group"));assertEquals(60,data.getInt("padTall"));
        assertFalse(data.toString().contains("never"));assertFalse(data.toString().contains("do-not-copy"));
        c.getSharedPreferences("desktop_toolbar.demo",0).edit().clear().apply();
        PortablePreferences.restore(c,m,data);
        assertEquals("Cmd+Shift+S",c.getSharedPreferences("desktop_toolbar.demo",0).getString("combos",""));
        assertThrows(IllegalArgumentException.class,()->PortablePreferences.validate(data.put("padTall",99),m));
        assertThrows(IllegalArgumentException.class,()->PortablePreferences.validate(new JSONObject().put("password","bad"),m));
        ConnectionShortcut jump=new ConnectionShortcut("j","Jump",ConnectionShortcut.Type.BASTION,"gateway","");
        assertThrows(IllegalArgumentException.class,()->PortablePreferences.validate(new JSONObject().put("padWide",35),jump));
    }
}
