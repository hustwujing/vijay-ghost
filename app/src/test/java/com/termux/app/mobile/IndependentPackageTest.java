package com.termux.app.mobile;

import android.content.ComponentName;
import android.content.Context;
import android.content.pm.PackageManager;
import com.termux.BuildConfig;
import com.termux.app.TermuxActivity;
import com.termux.app.TermuxService;
import com.termux.shared.termux.TermuxConstants;
import org.junit.Assert;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class) @Config(sdk=28)
public class IndependentPackageTest {
    @Test public void androidIdentityAndStorageAreIndependentFromTermux() throws Exception {
        Context context=RuntimeEnvironment.getApplication();
        Assert.assertEquals("com.vghost",context.getPackageName());
        Assert.assertEquals("com.vghost",BuildConfig.APPLICATION_ID);
        Assert.assertEquals("com.vghost",TermuxConstants.TERMUX_PACKAGE_NAME);
        Assert.assertEquals("/data/data/com.vghost/files/usr",TermuxConstants.TERMUX_PREFIX_DIR_PATH);
        PackageManager packages=context.getPackageManager();
        Assert.assertEquals("com.vghost",packages.getPermissionInfo("com.vghost.permission.RUN_COMMAND",0).packageName);
        Assert.assertNotNull(packages.resolveContentProvider("com.vghost.files",0));
        Assert.assertNull(packages.resolveContentProvider("com.termux.files",0));
    }

    @Test public void componentAndReflectionNamesKeepTheCompiledJavaNamespace() throws Exception {
        Context context=RuntimeEnvironment.getApplication();
        Assert.assertEquals(BuildConfig.class.getName(),TermuxConstants.TERMUX_APP.BUILD_CONFIG_CLASS_NAME);
        Assert.assertEquals(TermuxActivity.class.getName(),TermuxConstants.TERMUX_APP.TERMUX_ACTIVITY_NAME);
        Assert.assertEquals(TermuxService.class.getName(),TermuxConstants.TERMUX_APP.TERMUX_SERVICE_NAME);
        Assert.assertNotNull(context.getPackageManager().getActivityInfo(new ComponentName(
            context.getPackageName(),TermuxConstants.TERMUX_APP.TERMUX_ACTIVITY_NAME),0));
    }
}
