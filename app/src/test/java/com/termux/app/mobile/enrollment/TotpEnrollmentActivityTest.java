package com.termux.app.mobile.enrollment;

import android.content.Context;
import android.app.AlertDialog;
import org.robolectric.shadows.ShadowAlertDialog;
import android.content.Intent;
import android.content.ComponentName;
import android.content.pm.ActivityInfo;
import android.webkit.WebView;
import android.widget.CheckBox;
import android.widget.EditText;

import com.termux.R;
import com.termux.app.mobile.OnboardingState;
import com.termux.app.mobile.OnboardingStateRepository;
import com.termux.app.mobile.MobileRelayActivity;
import com.termux.app.mobile.credential.RelayCredentialStore;
import com.termux.app.mobile.totp.TotpConfiguration;
import com.termux.app.mobile.totp.TotpSecretStore;

import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;

import java.lang.reflect.Field;
import java.lang.reflect.Method;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28)
public class TotpEnrollmentActivityTest {

    private static final String OTPAUTH =
        "otpauth://totp/tester%40dashboard?secret=JBSWY3DPEHPK3PXP";

    @Before
    public void clearState() {
        RuntimeEnvironment.getApplication()
            .getSharedPreferences("mobile_relay_onboarding", Context.MODE_PRIVATE)
            .edit().clear().commit();
    }

    @Test
    public void firstEnrollmentFinishesAndRequestsRuntimeProvisioning() throws Exception {
        TotpEnrollmentActivity activity = createActivity();

        saveEnrollment(activity, "tester");

        OnboardingState state = repository().load();
        Assert.assertTrue(activity.isFinishing());
        Assert.assertEquals(OnboardingState.Step.RELAY, state.getStep());
        Assert.assertTrue(state.isTotpConfigured());
        Assert.assertFalse(state.isRuntimeProvisioned());
        assertReturnsToHomeWithoutOldEnrollmentScreens(activity);
    }

    @Test
    public void completedReconfigurationFinishesAndPreservesCompleteState() throws Exception {
        repository().save(new OnboardingState(
            OnboardingState.Step.COMPLETE, "tester", 0, true, true));
        TotpEnrollmentActivity activity = createActivity();

        saveEnrollment(activity, "tester");

        OnboardingState state = repository().load();
        Assert.assertTrue(activity.isFinishing());
        Assert.assertEquals(OnboardingState.Step.COMPLETE, state.getStep());
        Assert.assertTrue(state.isComplete());
        assertReturnsToHomeWithoutOldEnrollmentScreens(activity);
    }

    @Test
    public void enrollmentLaunchReusesTheExistingTopScreen() throws Exception {
        Context context = RuntimeEnvironment.getApplication();
        ActivityInfo info = context.getPackageManager().getActivityInfo(
            new ComponentName(context, TotpEnrollmentActivity.class), 0);
        Assert.assertEquals(ActivityInfo.LAUNCH_SINGLE_TOP, info.launchMode);
    }

    private static void assertReturnsToHomeWithoutOldEnrollmentScreens(TotpEnrollmentActivity activity) {
        Intent destination = Shadows.shadowOf(activity).getNextStartedActivity();
        Assert.assertNotNull("Success must return to the home screen, not expose an older form", destination);
        Assert.assertEquals(MobileRelayActivity.class.getName(), destination.getComponent().getClassName());
        Assert.assertTrue((destination.getFlags() & Intent.FLAG_ACTIVITY_CLEAR_TOP) != 0);
        Assert.assertTrue((destination.getFlags() & Intent.FLAG_ACTIVITY_SINGLE_TOP) != 0);
    }

    @Test
    public void ordinaryLoginAndInvalidCodeStayOnFormWithoutReset() throws Exception {
        TotpEnrollmentActivity activity = createActivity();
        Method handle = TotpEnrollmentActivity.class.getDeclaredMethod("handleResult", String.class, EnrollmentResult.class);
        handle.setAccessible(true);
        for (int code : new int[]{0, -602}) {
            handle.invoke(activity, "tester", DashboardResponseParser.parseLogin("{\"code\":" + code + "}", "tester"));
            Assert.assertNull(activity.findViewById(R.id.enrollment_webview));
            Assert.assertEquals(android.view.View.VISIBLE, activity.findViewById(R.id.mr_form).getVisibility());
            Assert.assertFalse(repository().load().isTotpConfigured());
        }
    }

    @Test
    public void importRequiresConfirmationAndLeavesPasswordAlone() throws Exception {
        MemoryRelayCredentialStore credentials = new MemoryRelayCredentialStore();
        TotpEnrollmentActivity activity = createActivity(credentials);
        ((EditText) activity.findViewById(R.id.enrollment_account)).setText("tester");
        activity.getWindow().getDecorView().findViewWithTag("import_totp").performClick();
        AlertDialog dialog = ShadowAlertDialog.getLatestAlertDialog();
        EditText input = dialog.getWindow().getDecorView().findViewWithTag("totp_import_value");
        Assert.assertFalse(input.isSaveEnabled());
        input.setText("123456");
        dialog.getButton(-1).performClick();
        Assert.assertNotNull(input.getError());
        input.setText(OTPAUTH + "&period=60&digits=8");
        dialog.getButton(-1).performClick();
        Assert.assertFalse(repository().load().isTotpConfigured());
        ShadowAlertDialog.getLatestAlertDialog().getButton(-1).performClick();
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
        Assert.assertEquals("tester", repository().load().getAccount());
        Assert.assertTrue(repository().load().needsRuntimeProvisioning());
        Assert.assertEquals(0, credentials.putCount + credentials.deleteCount);
        Assert.assertNull(activity.findViewById(R.id.enrollment_webview));
        assertReturnsToHomeWithoutOldEnrollmentScreens(activity);
    }

    @Test public void localImportPreservesParametersAndRejectsAnotherAccount() {
        TotpConfiguration config = LocalEnrollment.parse("tester", OTPAUTH + "&period=60&digits=8&algorithm=SHA256");
        Assert.assertEquals("HmacSHA256", config.getMacAlgorithm());
        Assert.assertEquals(60, config.getPeriodSeconds());
        Assert.assertEquals(8, config.getDigits());
        Assert.assertEquals(30, LocalEnrollment.parse("tester", "JBSW Y3DP EHPK 3PXP").getPeriodSeconds());
        Assert.assertThrows(IllegalArgumentException.class, () -> LocalEnrollment.parse("other", OTPAUTH));
        Assert.assertThrows(IllegalArgumentException.class, () -> LocalEnrollment.parse("tester", OTPAUTH + "&secret=other"));
        Assert.assertThrows(IllegalArgumentException.class, () -> LocalEnrollment.parse("tester", OTPAUTH + "A"));
    }

    @Test public void cancelResetDoesNotOpenWecomOrChangeBinding() throws Exception {
        TotpEnrollmentActivity activity = createActivity();
        ((EditText) activity.findViewById(R.id.enrollment_account)).setText("tester");
        setPendingPassword(activity, "synthetic");
        activity.getWindow().getDecorView().findViewWithTag("reset_totp").performClick();
        ShadowAlertDialog.getLatestAlertDialog().getButton(-2).performClick();
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
        Assert.assertNull(activity.findViewById(R.id.enrollment_webview));
        Assert.assertFalse(repository().load().isTotpConfigured());
    }

    @Test public void currentBindingCanReturnHomeWithoutPasswordOrWebView() throws Exception {
        repository().save(new OnboardingState(OnboardingState.Step.COMPLETE, "tester", 0, true, true));
        TotpEnrollmentActivity activity = createActivity();
        Field store = TotpEnrollmentActivity.class.getDeclaredField("secretStore");
        store.setAccessible(true);
        ((TotpSecretStore) store.get(activity)).put("tester", LocalEnrollment.parse("tester", OTPAUTH));
        activity.findViewById(R.id.enrollment_action).performClick();
        Assert.assertNull(activity.findViewById(R.id.enrollment_webview));
        assertReturnsToHomeWithoutOldEnrollmentScreens(activity);
    }

    @Test public void cancellingImportKeepsPreviousConfiguration() throws Exception {
        repository().save(new OnboardingState(OnboardingState.Step.COMPLETE, "tester", 0, true, true));
        TotpEnrollmentActivity activity = createActivity();
        Field field = TotpEnrollmentActivity.class.getDeclaredField("secretStore");
        field.setAccessible(true);
        TotpSecretStore store = (TotpSecretStore) field.get(activity);
        TotpConfiguration original = LocalEnrollment.parse("tester", OTPAUTH);
        store.put("tester", original);
        activity.getWindow().getDecorView().findViewWithTag("import_totp").performClick();
        AlertDialog dialog = ShadowAlertDialog.getLatestAlertDialog();
        EditText input = dialog.getWindow().getDecorView().findViewWithTag("totp_import_value");
        input.setText(OTPAUTH + "&digits=8");
        dialog.getButton(-1).performClick();
        ShadowAlertDialog.getLatestAlertDialog().getButton(-2).performClick();
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
        Assert.assertEquals(original, store.get("tester"));
        Assert.assertTrue(repository().isComplete());
        Assert.assertFalse(activity.isFinishing());
    }

    @Test
    public void openingEnrollmentDoesNotInitializeWebViewBeforeResetIsRequired() {
        TotpEnrollmentActivity activity = Robolectric
            .buildActivity(TotpEnrollmentActivity.class).setup().get();

        WebView webView = activity.findViewById(R.id.enrollment_webview);

        Assert.assertNull(webView);
    }

    @Test
    public void successfulEnrollmentDoesNotOverwriteBeforeRelayAuthentication() throws Exception {
        MemoryRelayCredentialStore credentials = new MemoryRelayCredentialStore();
        credentials.password = "old-secret".toCharArray();
        TotpEnrollmentActivity activity = createActivity(credentials);
        ((CheckBox) activity.findViewById(R.id.enrollment_save_password)).setChecked(true);
        setPendingPassword(activity, "relay-secret");

        saveEnrollment(activity, "tester");

        Assert.assertArrayEquals("old-secret".toCharArray(), credentials.password);
        Assert.assertEquals(0,credentials.putCount+credentials.deleteCount);
    }

    @Test
    public void uncheckedSuccessfulReconfigurationRetainsSavedRelayPassword() throws Exception {
        MemoryRelayCredentialStore credentials = new MemoryRelayCredentialStore();
        credentials.password = "old-secret".toCharArray();
        TotpEnrollmentActivity activity = createActivity(credentials);
        ((CheckBox) activity.findViewById(R.id.enrollment_save_password)).setChecked(false);
        setPendingPassword(activity, "new-secret");

        saveEnrollment(activity, "tester");

        Assert.assertArrayEquals("old-secret".toCharArray(),credentials.password);
        Assert.assertEquals(0, credentials.deleteCount);
    }

    @Test
    public void failedEnrollmentDoesNotChangeSavedRelayPassword() throws Exception {
        MemoryRelayCredentialStore credentials = new MemoryRelayCredentialStore();
        credentials.password = "old-secret".toCharArray();
        TotpEnrollmentActivity activity = createActivity(credentials);
        ((CheckBox) activity.findViewById(R.id.enrollment_save_password)).setChecked(true);
        setPendingPassword(activity, "new-secret");

        Method method = TotpEnrollmentActivity.class.getDeclaredMethod(
            "handleResult", String.class, EnrollmentResult.class);
        method.setAccessible(true);
        method.invoke(activity, "tester", EnrollmentResult.error("登录失败"));

        Assert.assertArrayEquals("old-secret".toCharArray(), credentials.password);
        Assert.assertEquals(0, credentials.putCount);
        Assert.assertEquals(0, credentials.deleteCount);
    }

    private TotpEnrollmentActivity createActivity() throws Exception {
        return createActivity(new MemoryRelayCredentialStore());
    }

    private TotpEnrollmentActivity createActivity(MemoryRelayCredentialStore credentials)
            throws Exception {
        TotpEnrollmentActivity activity = Robolectric
            .buildActivity(TotpEnrollmentActivity.class).setup().get();
        Field secretStore = TotpEnrollmentActivity.class.getDeclaredField("secretStore");
        secretStore.setAccessible(true);
        secretStore.set(activity, new MemorySecretStore());
        Field credentialStore = TotpEnrollmentActivity.class.getDeclaredField("credentialStore");
        credentialStore.setAccessible(true);
        credentialStore.set(activity, credentials);
        return activity;
    }

    private static void setPendingPassword(TotpEnrollmentActivity activity, String password)
            throws Exception {
        ((EditText) activity.findViewById(R.id.enrollment_password)).setText(password);
        Field pending = TotpEnrollmentActivity.class.getDeclaredField("pendingPassword");
        pending.setAccessible(true);
        pending.set(activity, password.toCharArray());
    }

    private static void saveEnrollment(TotpEnrollmentActivity activity, String account)
            throws Exception {
        Method method = TotpEnrollmentActivity.class.getDeclaredMethod(
            "saveEnrollment", String.class, String.class);
        method.setAccessible(true);
        method.invoke(activity, account, OTPAUTH);
    }

    private static OnboardingStateRepository repository() {
        return new OnboardingStateRepository(RuntimeEnvironment.getApplication());
    }

    private static final class MemorySecretStore implements TotpSecretStore {
        private TotpConfiguration value;
        @Override public void put(String account, TotpConfiguration configuration) { value = configuration; }
        @Override public TotpConfiguration get(String account) { return value; }
        @Override public void delete(String account) { }
    }

    private static final class MemoryRelayCredentialStore implements RelayCredentialStore {
        private char[] password;
        private int putCount;
        private int deleteCount;
        @Override public void put(String account, char[] value) {
            password = value.clone();
            putCount++;
        }
        @Override public char[] get(String account) {
            return password == null ? null : password.clone();
        }
        @Override public void delete(String account) {
            password = null;
            deleteCount++;
        }
    }
}
