package com.termux.app.mobile.desktop.credential;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.KeyguardManager;
import android.content.Context;
import android.content.Intent;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.TextView;

import com.termux.app.mobile.desktop.RemoteDesktopActivity;
import com.termux.app.mobile.shortcut.ConnectionShortcut;
import com.termux.app.mobile.shortcut.ConnectionShortcutRepository;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowAlertDialog;
import org.robolectric.util.ReflectionHelpers;

import static com.termux.app.mobile.desktop.credential.DesktopCredentialScope.MacAuth.*;
import static com.termux.app.mobile.desktop.credential.DesktopCredentialStatus.*;
import static com.termux.app.mobile.desktop.credential.DesktopCredentialType.*;
import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28, application = android.app.Application.class)
public class DesktopCredentialSettingsActivityTest {
    private final Context context = RuntimeEnvironment.getApplication();
    private final ConnectionShortcut machine = new ConnectionShortcut("mac","Office","host","user");
    private final DesktopCredentialScope web = DesktopCredentialScope.from(machine, WEBRTC, null);
    private final DesktopCredentialScope mac = DesktopCredentialScope.from(machine, MAC_LOGIN, ARD);
    private final DesktopCredentialScope vnc = DesktopCredentialScope.from(machine, MAC_LOGIN, VNC);
    private final CredentialFixture fixture = new CredentialFixture(Robolectric.setupActivity(Activity.class));
    private final DesktopCredentialRepository vault = fixture.vault;
    private Activity activity;
    private DesktopCredentialUnlock.Completion auth;

    @Before public void setup() {
        new ConnectionShortcutRepository(context).save(machine);
    }

    private void open() throws Exception {
        Class<? extends Activity> settings = DesktopCredentialSettingsActivity.class;
        activity = Robolectric.buildActivity(settings, new Intent(context,settings)
            .putExtra("shortcut","mac")).setup().get();
        CredentialFixture.awaitVault();
        assertTrue((activity.getWindow().getAttributes().flags & WindowManager.LayoutParams.FLAG_SECURE)!=0);
        assertFalse(context.getPackageManager().getActivityInfo(activity.getComponentName(),0).exported);
    }

    private View view(String tag) {
        return activity.getWindow().getDecorView().findViewWithTag(tag);
    }

    private String content(View v) {
        StringBuilder text = new StringBuilder(v.toString()).append(v.getContentDescription());
        if (v instanceof TextView) text.append(((TextView)v).getText());
        if (v instanceof ViewGroup) {
            ViewGroup group = (ViewGroup)v;
            for (int i = 0; i < group.getChildCount(); i++) text.append(content(group.getChildAt(i)));
        }
        return text.toString();
    }

    @Test public void twoScopedRowsNeverRenderSecretCiphertextOrIdentity() throws Exception {
        fixture.seed(web);
        assertTrue(vault.saveVerified(vnc,"secret42".toCharArray()));
        assertTrue(vault.markRejected(vnc));
        open();
        String first = content(view("WEBRTC"));
        String second = content(view("MAC_LOGIN"));
        assertTrue(first.contains("低延迟连接密码") && first.contains("已保存"));
        assertTrue(second.contains("Mac 登录 / 屏幕共享密码") && second.contains("独立屏幕共享密码"));
        assertTrue(second.contains("需要更新") && second.contains("验证成功后"));
        assertFalse(first.contains("需要更新") || second.contains("已保存"));
        String all = content(activity.getWindow().getDecorView()) + activity;
        assertFalse(all.contains("secret42") || all.contains(vault.readCiphertext(web))
            || all.contains(vault.readCiphertext(vnc)) || all.contains(web.id()) || all.contains(vnc.id()));
        view("update_MAC_LOGIN").performClick();
        Intent next = shadowOf(activity).getNextStartedActivity();
        assertEquals("VNC", next.getStringExtra("transport"));
        assertEquals(RemoteDesktopActivity.class.getName(), next.getComponent().getClassName());
        assertEquals("mac", next.getStringExtra("shortcut"));
        assertTrue(next.getBooleanExtra("updateCredential", false));
        assertEquals("VNC", next.getStringExtra("credentialAuth"));
        assertFalse(next.getBooleanExtra("control",true));
        assertEquals(NEEDS_UPDATE, vault.status(vnc));
    }

    @Test public void insecurePhoneCanStillSaveWebButMacOnlyConnectsOnce() throws Exception {
        shadowOf(context.getSystemService(KeyguardManager.class)).setIsDeviceSecure(false);
        open();
        assertTrue(content(view("WEBRTC")).contains("未保存"));
        assertNull(view("delete_WEBRTC"));
        assertTrue(content(view("MAC_LOGIN")).contains("先设置手机锁屏"));
        assertFalse(view("update_MAC_LOGIN").isEnabled());
        assertTrue(view("update_WEBRTC").isEnabled());
        view("update_WEBRTC").performClick();
        Intent next = shadowOf(activity).getNextStartedActivity();
        assertEquals("WEBRTC", next.getStringExtra("transport"));
        assertEquals(RemoteDesktopActivity.class.getName(), next.getComponent().getClassName());
        assertTrue(next.getBooleanExtra("updateCredential",false));
        assertEquals(MISSING,vault.status(web));
    }

    private void choose(int action) {
        ShadowAlertDialog.getLatestAlertDialog().getButton(action).performClick();
        shadowOf(Looper.getMainLooper()).idle();
        CredentialFixture.awaitVault();
    }

    @Test public void macDeletionRequiresConfirmationAndPreservesWeb() throws Exception {
        fixture.seed(web);
        fixture.seed(mac);
        open();
        view("delete_MAC_LOGIN").performClick();
        choose(AlertDialog.BUTTON_NEGATIVE);
        assertEquals(VALID, vault.status(mac));
        view("delete_MAC_LOGIN").performClick();
        choose(AlertDialog.BUTTON_POSITIVE);
        assertEquals(MISSING,vault.status(mac));
        assertEquals(VALID,vault.status(web));
        assertTrue(content(view("MAC_LOGIN")).contains("未保存"));
    }

    @Test public void webDeletionPreservesIndependentVnc() throws Exception {
        fixture.seed(web);
        fixture.seed(vnc);
        open();
        view("delete_WEBRTC").performClick();
        CredentialFixture.awaitVault();
        assertEquals(MISSING,vault.status(web));
        assertEquals(VALID,vault.status(vnc));
    }

    @Test public void interruptedSharedResetNamesAffectedMachinesAndOffersResumption() throws Exception {
        context.getSharedPreferences("desktop_credentials",0).edit().putString("key.WEBRTC","RESETTING").commit();
        open();
        String row = content(view("WEBRTC"));
        assertTrue(row.contains("继续重置") && row.contains("所有机器"));
        assertNull(view("update_WEBRTC"));
        assertNull(view("delete_WEBRTC"));
        assertNotNull(view("update_MAC_LOGIN"));
    }

    @Test public void retryableFailureKeepsSavedStateAndProvidesNormalRetry() throws Exception {
        fixture.seed(web);
        DesktopCredentialRepository retry = new DesktopCredentialRepository(context,new DesktopCredentialCrypto(
            context,(spec,create)->{ throw new java.security.UnrecoverableKeyException(); }));
        assertFalse(retry.saveVerified(web,new char[]{'x'}));
        open();
        String row = content(view("WEBRTC"));
        assertTrue(row.contains("已保存") && row.contains("暂不可用"));
        assertNull(view("reset_WEBRTC"));
        assertNull(view("advanced_WEBRTC"));
        view("retry_WEBRTC").performClick();
        Intent next = shadowOf(activity).getNextStartedActivity();
        assertFalse(next.hasExtra("updateCredential"));
        assertFalse(next.hasExtra("credentialAuth"));
        assertFalse(next.hasExtra("transport"));
        assertFalse(next.getBooleanExtra("control",true));
        assertEquals("mac", next.getStringExtra("shortcut"));
        assertEquals(RemoteDesktopActivity.class.getName(),next.getComponent().getClassName());
        assertEquals(VALID,vault.status(web));
        fixture.seed(web);
    }

    @Test public void ambiguousAliasStaysRetryableUntilSeparateManualResetIsConfirmed() throws Exception {
        fixture.seed(web);
        fixture.seed(mac);
        DesktopCredentialScope other = new DesktopCredentialScope("orphan","host","user",WEBRTC);
        fixture.seed(other);
        DesktopCredentialRepository retry = new DesktopCredentialRepository(context,new DesktopCredentialCrypto(
            context,new DesktopCredentialCrypto.Keys() {
                @Override public javax.crypto.SecretKey get(android.security.keystore.KeyGenParameterSpec spec,
                        boolean create) { return null; }
                @Override public void reset(String alias) { assertEquals("vghost_desktop_webrtc_v1",alias); }
            }));
        for (int attempt = 0; attempt < 5; attempt++) {
            assertFalse(retry.saveVerified(web,new char[]{'x'}));
            assertEquals(VALID,retry.status(web));
            assertEquals(DesktopCredentialRepository.Recovery.NONE,retry.diagnose(web).recovery);
        }
        open();
        ReflectionHelpers.setField(activity,"vault",retry);
        ReflectionHelpers.setField(activity,"gate",new DesktopCredentialUnlock((host,signal,done)->auth=done));
        assertNotNull(view("retry_WEBRTC"));
        assertNull(view("reset_WEBRTC"));
        assertNotNull(view("advanced_WEBRTC"));
        view("advanced_WEBRTC").performClick();
        String warning = content(ShadowAlertDialog.getLatestAlertDialog().getWindow().getDecorView());
        assertTrue(warning.contains("所有机器") && warning.contains("暂时") && warning.contains("无法撤销"));
        choose(AlertDialog.BUTTON_NEGATIVE);
        assertNull(auth);
        view("advanced_WEBRTC").performClick();
        choose(AlertDialog.BUTTON_POSITIVE);
        auth.finish(DesktopCredentialUnlock.Failure.CANCELLED);
        CredentialFixture.awaitVault();
        assertEquals(VALID,vault.status(web));
        assertEquals(VALID,vault.status(other));
        view("advanced_WEBRTC").performClick();
        choose(AlertDialog.BUTTON_POSITIVE);
        auth.finish(null);
        CredentialFixture.awaitVault();
        assertEquals(MISSING,vault.status(web));
        assertEquals(MISSING,vault.status(other));
        assertEquals(VALID,vault.status(mac));
    }

    @Test public void sharedResetWarningNamesAllMachinesAndCancelKeepsRecords() throws Exception {
        fixture.seed(web);
        fixture.seed(mac);
        DesktopCredentialRepository failed = new DesktopCredentialRepository(context, new DesktopCredentialCrypto(
            context, (spec,create) -> { throw new android.security.keystore.KeyPermanentlyInvalidatedException(); }));
        assertFalse(failed.saveVerified(web,new char[]{'x'}));
        open();
        view("reset_WEBRTC").performClick();
        String warning = content(ShadowAlertDialog.getLatestAlertDialog().getWindow().getDecorView());
        assertTrue(warning.contains("所有机器") && warning.contains("低延迟连接密码") && warning.contains("无法撤销"));
        choose(AlertDialog.BUTTON_NEGATIVE);
        assertTrue(context.getSharedPreferences("desktop_credentials",0).contains(web.storageKey()));
        assertEquals(VALID,vault.status(mac));
        assertEquals(RECOVERY_REQUIRED,vault.status(web));
    }

    @Test public void corruptRecordNeedsWarningAndSuccessfulPhoneAuthentication() throws Exception {
        fixture.seed(mac);
        context.getSharedPreferences("desktop_credentials",0).edit()
            .putString(web.storageKey(),web.id()+":BROKEN:value").commit();
        open();
        ReflectionHelpers.setField(activity,"gate",new DesktopCredentialUnlock((host,signal,done)->auth=done));
        assertTrue(content(view("WEBRTC")).contains("需要恢复"));
        assertNull(view("delete_WEBRTC"));
        view("reset_WEBRTC").performClick();
        assertTrue(content(ShadowAlertDialog.getLatestAlertDialog().getWindow().getDecorView()).contains("无法撤销"));
        choose(AlertDialog.BUTTON_POSITIVE);
        assertEquals(RECOVERY_REQUIRED,vault.status(web));
        auth.finish(DesktopCredentialUnlock.Failure.CANCELLED);
        CredentialFixture.awaitVault();
        assertEquals(RECOVERY_REQUIRED,vault.status(web));
        view("reset_WEBRTC").performClick();
        choose(AlertDialog.BUTTON_POSITIVE);
        auth.finish(null);
        CredentialFixture.awaitVault();
        assertEquals(MISSING,vault.status(web));
        assertEquals(VALID,vault.status(mac));
    }
}
