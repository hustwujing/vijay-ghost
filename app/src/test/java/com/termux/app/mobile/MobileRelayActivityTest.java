package com.termux.app.mobile;

import android.app.AlertDialog;
import android.content.DialogInterface;
import android.content.Intent;

import com.termux.R;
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
@Config(sdk = 28)
public class MobileRelayActivityTest {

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
}
