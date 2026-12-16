package com.termux.app.mobile.phonekey;

import android.content.ClipboardManager;
import android.content.Context;
import android.os.Looper;
import android.widget.Spinner;
import android.widget.CheckBox;
import com.termux.app.mobile.OnboardingState;
import com.termux.app.mobile.OnboardingStateRepository;
import com.termux.app.mobile.runtime.RelayHealthProbe;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowToast;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28)
public class PhoneKeyManagerActivityTest {
    private ActivityController<PhoneKeyManagerActivity> lifecycle;
    @Before public void reset() {
        RuntimeEnvironment.getApplication().getSharedPreferences("phone_access_computer", Context.MODE_PRIVATE).edit().clear().commit();
    }
    @After public void close() { if (lifecycle != null) lifecycle.stop().destroy(); }

    @Test public void onePublicKeyActionCopiesTheSelectedSystemsCommandAndShowsFeedback() {
        open();
        copyPublicKey();
        assertEquals(PhonePublicKeyHelper.unixCommand(), copied());
        assertTrue(ShadowToast.getTextOfLatestToast().contains("macOS / Linux"));
        selection().setSelection(1);
        Shadows.shadowOf(Looper.getMainLooper()).idle();
        copyPublicKey();
        assertEquals(PhonePublicKeyHelper.windowsCommand(), copied());
        assertTrue(ShadowToast.getTextOfLatestToast().contains("Windows PowerShell"));
    }

    @Test public void publicKeyAndSshActionsAreDirectlyAvailableWithoutAnInstaller() {
        open();
        assertNull(tagged("phone_copy_installer"));
        View publicKey = tagged("phone_copy_public_key");
        View ssh = lifecycle.get().findViewById(com.termux.R.id.phone_key_copy_command);
        assertSame(tagged("phone_step_prepare"), publicKey.getParent());
        assertSame(tagged("phone_step_login"), ssh.getParent());
        assertEquals(View.VISIBLE, ((View) publicKey.getParent()).getVisibility());
        assertFalse(ssh.isEnabled()); // A fresh, unchecked connection cannot copy stale SSH parameters.
        publicKey.performClick();
        assertEquals(PhonePublicKeyHelper.unixCommand(), copied());
    }

    @Test public void dedicatedKeyCheckboxUpdatesThePreviewForBothComputerSystems() throws Exception {
        new OnboardingStateRepository(RuntimeEnvironment.getApplication()).save(
            new OnboardingState(OnboardingState.Step.COMPLETE, "tester", 0, true, true));
        open();
        java.lang.reflect.Field snapshot = PhoneKeyManagerActivity.class.getDeclaredField("lastSnapshot");
        snapshot.setAccessible(true);
        snapshot.set(lifecycle.get(), new RelayHealthProbe.Snapshot(RelayHealthProbe.State.HEALTHY, 44001));
        CheckBox dedicated = (CheckBox) tagged("phone_dedicated_key");
        assertFalse(dedicated.isChecked());
        dedicated.performClick();
        assertTrue(((TextView) tagged("phone_command_preview")).getText().toString().contains("-i ~/.ssh/id_vijay_phone"));
        selection().setSelection(1);
        Shadows.shadowOf(Looper.getMainLooper()).idle();
        assertTrue(((TextView) tagged("phone_command_preview")).getText().toString().contains("-i \"$env:USERPROFILE/.ssh/id_vijay_phone\""));
        dedicated.performClick();
        assertFalse(((TextView) tagged("phone_command_preview")).getText().toString().contains(" -i "));
        assertTrue(((TextView) tagged("phone_command_preview")).getText().toString().contains("-p 44001"));
    }

    @Test public void computerSystemSelectionSurvivesClosingAndReopeningPage() {
        open(); selection().setSelection(1);
        Shadows.shadowOf(Looper.getMainLooper()).idle();
        lifecycle.stop().destroy(); lifecycle = null;
        open();
        assertEquals(1, selection().getSelectedItemPosition());
        copyPublicKey(); assertEquals(PhonePublicKeyHelper.windowsCommand(), copied());
    }

    @Test public void backIsBeforeTitleAndFinishesThePage() {
        open();
        View back = tagged("phone_back");
        View title = tagged("phone_title");
        ViewGroup toolbar = (ViewGroup) back.getParent();
        assertSame(toolbar, title.getParent());
        assertTrue(toolbar.indexOfChild(back) < toolbar.indexOfChild(title));
        assertEquals(28f, ((TextView) title).getTextSize() / lifecycle.get().getResources().getDisplayMetrics().scaledDensity, 0.1f);
        back.performClick();
        assertTrue(lifecycle.get().isFinishing());
    }

    @Test public void secondaryDetailsStartCollapsedAndCanExpandWithoutChangingSystem() {
        open(); selection().setSelection(1);
        Shadows.shadowOf(Looper.getMainLooper()).idle();
        String[][] panels = {{"phone_login_details", "phone_toggle_login_details"},
            {"phone_key_management", "phone_toggle_key_management"}, {"phone_recent_details", "phone_toggle_recent"},
            {"phone_help_details", "phone_toggle_help"}};
        for (String[] panel : panels) {
            assertEquals(View.GONE, tagged(panel[0]).getVisibility());
            tagged(panel[1]).performClick();
            assertEquals(View.VISIBLE, tagged(panel[0]).getVisibility());
            tagged(panel[1]).performClick();
            assertEquals(View.GONE, tagged(panel[0]).getVisibility());
        }
        assertEquals(1, selection().getSelectedItemPosition());
        copyPublicKey();
        assertEquals(PhonePublicKeyHelper.windowsCommand(), copied());
        assertTrue(ShadowToast.getTextOfLatestToast().contains("Windows PowerShell"));
    }

    private void open() {
        // Do not resume: this UI-only test never checks native services or reads any keys.
        lifecycle = Robolectric.buildActivity(PhoneKeyManagerActivity.class).create().start();
        Shadows.shadowOf(Looper.getMainLooper()).idle();
    }
    private Spinner selection() { return lifecycle.get().getWindow().getDecorView().findViewWithTag("phone_computer_system"); }
    private View tagged(String tag) { return lifecycle.get().getWindow().getDecorView().findViewWithTag(tag); }
    private void copyPublicKey() {
        tagged("phone_copy_public_key").performClick();
    }
    private String copied() {
        ClipboardManager manager = (ClipboardManager) lifecycle.get().getSystemService(Context.CLIPBOARD_SERVICE);
        return manager.getPrimaryClip().getItemAt(0).getText().toString();
    }
}
