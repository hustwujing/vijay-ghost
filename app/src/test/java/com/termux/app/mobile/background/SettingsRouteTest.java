package com.termux.app.mobile.background;
import android.content.*;
import android.content.pm.*;
import android.provider.Settings;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.Config;
import java.util.*;
@RunWith(RobolectricTestRunner.class) @Config(sdk=28)
public class SettingsRouteTest {
    @Test public void restrictedOemTargetsFallBackWithoutOpeningResolver() {
        Context c=RuntimeEnvironment.getApplication();
        Intent oem=new Intent("test.OEM"),fallback=new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS);
        ResolveInfo denied=target("vendor","PrivateSettings");denied.activityInfo.permission="vendor.PRIVATE";
        Shadows.shadowOf(c.getPackageManager()).addResolveInfoForIntent(oem,denied);
        ResolveInfo safe=target("android.settings","AppDetails");
        Shadows.shadowOf(c.getPackageManager()).addResolveInfoForIntent(fallback,safe);
        Intent actual=SettingsRoute.available(c,Arrays.asList(oem,fallback)).get(0);
        Assert.assertEquals(new ComponentName("android.settings","AppDetails"),actual.getComponent());
        Assert.assertEquals(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,actual.getAction());
    }
    @Test public void nonexportedAndDisabledPagesAreNeverOffered() {
        Context c=RuntimeEnvironment.getApplication();Intent oem=new Intent("test.UNAVAILABLE");
        ResolveInfo hidden=target("vendor","Hidden");hidden.activityInfo.exported=false;
        Shadows.shadowOf(c.getPackageManager()).addResolveInfoForIntent(oem,hidden);
        Assert.assertTrue(SettingsRoute.available(c,Collections.singletonList(oem)).isEmpty());
    }
    private ResolveInfo target(String pkg,String name){ResolveInfo r=new ResolveInfo();r.activityInfo=new ActivityInfo();r.activityInfo.packageName=pkg;r.activityInfo.name=name;r.activityInfo.exported=true;r.activityInfo.enabled=true;r.activityInfo.applicationInfo=new ApplicationInfo();r.activityInfo.applicationInfo.enabled=true;return r;}
}
