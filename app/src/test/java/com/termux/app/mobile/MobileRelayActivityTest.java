package com.termux.app.mobile;

import android.app.AlertDialog;
import android.content.DialogInterface;
import android.content.Intent;

import com.termux.R;
import com.termux.app.mobile.desktop.credential.*;
import com.termux.app.mobile.shortcut.*;
import android.widget.EditText;
import android.view.View;
import org.robolectric.util.ReflectionHelpers;
import com.termux.app.mobile.enrollment.TotpEnrollmentActivity;

import org.junit.Assert;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowAlertDialog;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28, shadows = MobileRelayActivityTest.ReadyRuntime.class)
public class MobileRelayActivityTest {
    // These existing screen tests explicitly model an already prepared installation.
    @org.robolectric.annotation.Implements(com.termux.app.mobile.runtime.RuntimeReadiness.class)
    public static class ReadyRuntime {
        @org.robolectric.annotation.Implementation public static boolean isReady() { return true; }
    }

    @Test public void expiredSecretClipboardIsRetriedWhenWindowRegainsFocus() {
        MobileRelayActivity activity = Robolectric.buildActivity(MobileRelayActivity.class).setup().get();
        android.content.ClipboardManager clipboard = (android.content.ClipboardManager)
            activity.getSystemService(android.content.Context.CLIPBOARD_SERVICE);
        com.termux.app.mobile.totp.SensitiveClipboard.copy(activity,"TEST-ONLY");
        android.content.ClipData expired = clipboard.getPrimaryClip();
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(61,java.util.concurrent.TimeUnit.SECONDS);
        // Simulate a background cleanup denied by Android's clipboard focus policy.
        clipboard.setPrimaryClip(expired);
        activity.onWindowFocusChanged(true);
        Assert.assertFalse(clipboard.hasPrimaryClip());
    }

    @Test public void credentialActionFeedbackIsVisibleOnSettings() {
        new OnboardingStateRepository(RuntimeEnvironment.getApplication()).save(
            new OnboardingState(OnboardingState.Step.COMPLETE, "tester", 0, true, true));
        MobileRelayActivity activity = Robolectric.buildActivity(MobileRelayActivity.class).setup().get();
        activity.getWindow().getDecorView().findViewWithTag("open_settings").performClick();
        activity.findViewById(R.id.mobile_relay_credentials_button).performClick();
        Shadows.shadowOf(ShadowAlertDialog.getLatestAlertDialog()).clickOnItem(1);
        android.widget.TextView feedback = activity.getWindow().getDecorView().findViewWithTag("settings_feedback");
        Assert.assertNotNull(feedback);
        Assert.assertTrue(feedback.isShown());
        Assert.assertTrue(feedback.getText().toString().contains("已删除"));
    }

    @Test public void disabledSettingsActionCannotBeTriggeredThroughItsRow() {
        MobileRelayActivity activity = Robolectric.buildActivity(MobileRelayActivity.class).setup().get();
        activity.getWindow().getDecorView().findViewWithTag("open_settings").performClick();
        android.view.View button = activity.findViewById(R.id.mobile_relay_credentials_button);
        Assert.assertFalse(button.isEnabled());
        ((android.view.View) button.getParent()).performClick();
        Assert.assertNull(ShadowAlertDialog.getLatestAlertDialog());
    }

    @Test public void configuredEmptyHomeGuidesUserToAddFirstMachine() {
        new OnboardingStateRepository(RuntimeEnvironment.getApplication()).save(
            new OnboardingState(OnboardingState.Step.COMPLETE, "tester", 0, true, true));
        MobileRelayActivity activity = Robolectric.buildActivity(MobileRelayActivity.class).setup().get();
        android.view.View empty = activity.getWindow().getDecorView().findViewWithTag("empty_machines");
        Assert.assertNotNull(empty);
        Assert.assertEquals(android.view.View.VISIBLE, empty.getVisibility());
        android.view.View setup = activity.getWindow().getDecorView().findViewWithTag("setup_card");
        Assert.assertEquals(android.view.View.GONE, setup.getVisibility());
        empty.findViewWithTag("add_first_machine").performClick();
        Assert.assertTrue(ShadowAlertDialog.getLatestAlertDialog().isShowing());
    }

    @Test public void setupRequiredHomeShowsSetupActionAndSettingsReturnsHome() {
        MobileRelayActivity activity = Robolectric.buildActivity(MobileRelayActivity.class).setup().get();
        android.view.View setup = activity.getWindow().getDecorView().findViewWithTag("setup_card");
        Assert.assertNotNull(setup);
        Assert.assertEquals(android.view.View.VISIBLE, setup.getVisibility());
        activity.getWindow().getDecorView().findViewWithTag("open_settings").performClick();
        Assert.assertTrue(activity.getWindow().getDecorView().findViewWithTag("settings_page").isShown());
        activity.onBackPressed();
        Assert.assertTrue(activity.getWindow().getDecorView().findViewWithTag("home_page").isShown());
    }

    @Test
    public void connectionResultSurvivesRotationAndDeliversOnlyOnce() {
        new OnboardingStateRepository(RuntimeEnvironment.getApplication()).save(
            new OnboardingState(OnboardingState.Step.COMPLETE, "tester", 0, true, true));
        org.robolectric.android.controller.ActivityController<MobileRelayActivity> lifecycle =
            Robolectric.buildActivity(MobileRelayActivity.class).setup();
        MobileRelayActivity original = lifecycle.get();
        MobileRelayActivity.ConnectionOperation operation = original.connectionOperation;
        Assert.assertTrue(operation.begin());
        lifecycle.recreate();
        MobileRelayActivity replacement = lifecycle.get();
        Assert.assertNotSame(original, replacement);
        Assert.assertSame(operation, replacement.connectionOperation);
        Assert.assertFalse(replacement.findViewById(R.id.mobile_relay_credentials_button).isEnabled());
        java.util.List<MobileRelayActivity> recipients = new java.util.ArrayList<>();
        operation.complete(recipients::add, () -> Assert.fail("Rotating must not discard completion"));
        Assert.assertEquals(java.util.Collections.singletonList(replacement), recipients);
        Assert.assertTrue(replacement.findViewById(R.id.mobile_relay_credentials_button).isEnabled());
        lifecycle.pause().resume();
        Assert.assertEquals(1, recipients.size());
    }

    @Test
    public void backgroundCompletionWaitsForResume() {
        org.robolectric.android.controller.ActivityController<MobileRelayActivity> lifecycle =
            Robolectric.buildActivity(MobileRelayActivity.class).setup();
        MobileRelayActivity.ConnectionOperation operation = lifecycle.get().connectionOperation;
        Assert.assertTrue(operation.begin());
        lifecycle.pause();
        java.util.List<MobileRelayActivity> recipients = new java.util.ArrayList<>();
        operation.complete(recipients::add, () -> Assert.fail("Background is not cancellation"));
        Assert.assertTrue(recipients.isEmpty());
        lifecycle.resume();
        Assert.assertEquals(java.util.Collections.singletonList(lifecycle.get()), recipients);
    }

    @Test
    public void credentialDialogDoesNotPrefillPasswordOrOptIn() throws Exception {
        new OnboardingStateRepository(RuntimeEnvironment.getApplication()).save(
            new OnboardingState(OnboardingState.Step.COMPLETE, "tester", 0, true, true));
        MobileRelayActivity activity = Robolectric.buildActivity(MobileRelayActivity.class).setup().get();
        java.lang.reflect.Method show = MobileRelayActivity.class.getDeclaredMethod("showRelayCredentialDialog",
            com.termux.app.mobile.shortcut.ConnectionShortcut.class);
        show.setAccessible(true);
        show.invoke(activity, new Object[]{null});
        AlertDialog dialog = ShadowAlertDialog.getLatestAlertDialog();
        android.widget.EditText password = findChild(dialog.getWindow().getDecorView(), android.widget.EditText.class);
        android.widget.CheckBox save = findChild(dialog.getWindow().getDecorView(), android.widget.CheckBox.class);
        Assert.assertEquals(0, password.length());
        Assert.assertFalse(password.isSaveEnabled());
        Assert.assertFalse(save.isChecked());
        dialog.getButton(DialogInterface.BUTTON_POSITIVE).performClick();
        Assert.assertTrue(dialog.isShowing());
        Assert.assertNotNull(password.getError());
    }

    private static <T extends android.view.View> T findChild(android.view.View view, Class<T> type) {
        if (type.isInstance(view)) return type.cast(view);
        if (view instanceof android.view.ViewGroup) {
            android.view.ViewGroup group = (android.view.ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                T child = findChild(group.getChildAt(i), type);
                if (child != null) return child;
            }
        }
        return null;
    }

    @Test
    public void shortcutDialogUsesChineseCancelLabel() {
        MobileRelayActivity activity = Robolectric.buildActivity(MobileRelayActivity.class).setup().get();

        activity.findViewById(R.id.mobile_relay_add_shortcut_button).performClick();

        AlertDialog dialog = ShadowAlertDialog.getLatestAlertDialog();
        Assert.assertNotNull(dialog);
        Assert.assertEquals("取消",
            dialog.getButton(DialogInterface.BUTTON_NEGATIVE).getText().toString());
    }

    @Test
    public void completedReconfigureOpensEnrollment() {
        new OnboardingStateRepository(RuntimeEnvironment.getApplication()).save(
            new OnboardingState(OnboardingState.Step.COMPLETE, "tester", 0, true, true));
        MobileRelayActivity activity = Robolectric.buildActivity(MobileRelayActivity.class).setup().get();

        activity.findViewById(R.id.mobile_relay_setup_button).performClick();

        Intent started = Shadows.shadowOf(activity).getNextStartedActivity();
        Assert.assertNotNull(started);
        Assert.assertEquals(TotpEnrollmentActivity.class.getName(),
            started.getComponent().getClassName());
    }

    private final ConnectionShortcut machine = new ConnectionShortcut("mac","Office","host","user");

    private MobileRelayActivity home() {
        new OnboardingStateRepository(RuntimeEnvironment.getApplication()).save(
            new OnboardingState(OnboardingState.Step.COMPLETE, "tester", 0, true, true));
        new ConnectionShortcutRepository(RuntimeEnvironment.getApplication()).save(machine);
        return Robolectric.setupActivity(MobileRelayActivity.class);
    }

    @Test public void desktopSheetOpensCredentialSettingsForSelectedMachine() {
        MobileRelayActivity activity = home();
        activity.getWindow().getDecorView().findViewWithTag("desktop_mac").performClick();
        ShadowAlertDialog.getLatestAlertDialog().getWindow().getDecorView()
            .findViewWithTag("desktop_credentials").performClick();
        Intent next = Shadows.shadowOf(activity).getNextStartedActivity();
        Assert.assertTrue(next.getComponent().getClassName().endsWith(".DesktopCredentialSettingsActivity"));
        Assert.assertEquals("mac",next.getStringExtra("shortcut"));
    }

    private boolean edit(MobileRelayActivity activity,String name,String host,String user) {
        View card = activity.getWindow().getDecorView().findViewWithTag("machine_mac");
        ((android.view.ViewGroup)((android.view.ViewGroup)card).getChildAt(0)).getChildAt(2).performClick();
        AlertDialog dialog = ShadowAlertDialog.getLatestAlertDialog();
        View root = dialog.getWindow().getDecorView();
        ((EditText)root.findViewWithTag("shortcut_name")).setText(name);
        ((EditText)root.findViewWithTag("shortcut_host")).setText(host);
        ((EditText)root.findViewWithTag("shortcut_user")).setText(user);
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        boolean saved = !dialog.isShowing();
        dialog.dismiss();
        return saved;
    }

    @Test public void machineEditorCleansOnlyChangedIdentitiesAfterDurableSave() {
        MobileRelayActivity activity = home();
        CredentialFixture fixture = new CredentialFixture(activity);
        DesktopCredentialScope web = DesktopCredentialScope.from(machine, DesktopCredentialType.WEBRTC,null);
        DesktopCredentialScope mac = DesktopCredentialScope.from(machine, DesktopCredentialType.MAC_LOGIN,
            DesktopCredentialScope.MacAuth.ARD);
        fixture.seed(web);
        fixture.seed(mac);
        Assert.assertFalse(edit(activity,"Office","!invalid","user"));
        Assert.assertTrue(edit(activity,"Home","host","user"));
        Assert.assertEquals(DesktopCredentialStatus.VALID,fixture.vault.status(mac));
        Assert.assertTrue(edit(activity,"Home","host","other"));
        Assert.assertEquals(DesktopCredentialStatus.MISSING,fixture.vault.status(mac));
        Assert.assertEquals(DesktopCredentialStatus.VALID,fixture.vault.status(web));
        ConnectionShortcutRepository original = ReflectionHelpers.getField(activity,"shortcutRepository");
        ReflectionHelpers.setField(activity,"shortcutRepository",new ConnectionShortcutRepository(
            new ConnectionShortcutRepository.Storage() {
                public String get(String key,String fallback) {
                    return activity.getSharedPreferences("mobile_relay_shortcuts",0).getString(key,fallback);
                }
                public void put(String key,String value) { throw new IllegalStateException(); }
            }));
        Assert.assertFalse(edit(activity,"Home","other","other"));
        Assert.assertEquals(DesktopCredentialStatus.VALID,fixture.vault.status(web));
        ReflectionHelpers.setField(activity,"shortcutRepository",original);
        Assert.assertTrue(edit(activity,"Home","other","other"));
        Assert.assertEquals(DesktopCredentialStatus.MISSING,fixture.vault.status(web));
    }
}
