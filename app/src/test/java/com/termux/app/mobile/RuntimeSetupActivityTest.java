package com.termux.app.mobile;

import android.os.Looper;
import android.widget.TextView;
import com.termux.R;
import com.termux.app.mobile.runtime.RuntimeReadiness;
import com.termux.app.mobile.runtime.RuntimeSetup;
import com.termux.app.mobile.shortcut.ConnectionShortcut;
import com.termux.app.mobile.shortcut.ConnectionShortcutRepository;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.*;
import org.robolectric.android.controller.ActivityController;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=28, shadows={RuntimeSetupActivityTest.Readiness.class, RuntimeSetupActivityTest.Setup.class})
public class RuntimeSetupActivityTest {
    private ActivityController<MobileRelayActivity> lifecycle;
    private OnboardingStateRepository states;
    @Before public void reset() {
        Readiness.ready = false;
        Setup.started = new CountDownLatch(1);
        Setup.release = new CountDownLatch(1);
        Setup.fail = false;
        states = new OnboardingStateRepository(RuntimeEnvironment.getApplication());
    }
    @After public void close() {
        Setup.release.countDown();
        if (lifecycle != null) lifecycle.pause().stop().destroy();
    }

    @Test public void desktopIsOfferedOnlyForSshMachines() {
        Readiness.ready = true;
        new ConnectionShortcutRepository(RuntimeEnvironment.getApplication()).save(
            new ConnectionShortcut("mac", "Office Mac", "office", "tester"));
        open(OnboardingState.Step.COMPLETE, true);
        android.view.View root = lifecycle.get().getWindow().getDecorView();
        Assert.assertNull(root.findViewWithTag("desktop_test"));
        Assert.assertTrue(root.findViewWithTag("desktop_mac").isEnabled());
        root.findViewWithTag("desktop_mac").performClick();
        android.app.AlertDialog choices=org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog();
        android.view.View panel=choices.getWindow().getDecorView();
        android.widget.RadioButton vnc=panel.findViewWithTag("method_vnc");
        android.widget.RadioButton rtc=panel.findViewWithTag("method_webrtc");
        Assert.assertTrue(vnc.isChecked());
        rtc.performClick();
        Assert.assertFalse(vnc.isChecked());
        Assert.assertTrue(rtc.isChecked());
        vnc.performClick();
        panel.findViewWithTag("desktop_view").performClick();
        Shadows.shadowOf(Looper.getMainLooper()).idle();
        android.content.Intent request=Shadows.shadowOf(lifecycle.get()).getNextStartedActivity();
        Assert.assertEquals("VNC", request.getStringExtra("transport"));
        Assert.assertEquals(com.termux.app.mobile.desktop.RemoteDesktopActivity.class.getName(), request.getComponent().getClassName());
        Assert.assertEquals("mac",request.getStringExtra("shortcut"));
        Assert.assertFalse(request.getBooleanExtra("control",true));
        root.findViewWithTag("desktop_mac").performClick();
        panel=org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog().getWindow().getDecorView();
        panel.findViewWithTag("method_webrtc").performClick();
        panel.findViewWithTag("desktop_control").performClick();
        request=Shadows.shadowOf(lifecycle.get()).getNextStartedActivity();
        Assert.assertEquals("WEBRTC", request.getStringExtra("transport"));
        Assert.assertEquals(com.termux.app.mobile.desktop.RemoteDesktopActivity.class.getName(), request.getComponent().getClassName());
        Assert.assertTrue(request.getBooleanExtra("control",false));
    }

    @Test public void freshEnrollmentWaitsForNativeSetupBeforeEnablingConnection() throws Exception {
        open(OnboardingState.Step.RUNTIME, false);
        Assert.assertTrue("Home must start native setup without visiting a terminal", Setup.started.await(3, TimeUnit.SECONDS));
        Assert.assertFalse(states.isComplete());
        Assert.assertFalse(lifecycle.get().findViewById(R.id.mobile_relay_connect_button).isEnabled());
        Setup.release.countDown();
        awaitCompletion(true);
        Assert.assertTrue(lifecycle.get().findViewById(R.id.mobile_relay_connect_button).isEnabled());
    }

    @Test public void oldFalseCompleteStateRepairsWithoutLosingAccountOrMachine() throws Exception {
        open(OnboardingState.Step.COMPLETE, true);
        Assert.assertTrue("Old COMPLETE cannot bypass a missing runtime", Setup.started.await(3, TimeUnit.SECONDS));
        Assert.assertFalse(states.isComplete());
        Assert.assertEquals("tester", states.load().getAccount());
        Assert.assertTrue(states.load().isTotpConfigured());
        Setup.release.countDown();
        awaitCompletion(true);
        Assert.assertEquals("dev-01", new ConnectionShortcutRepository(RuntimeEnvironment.getApplication()).list().get(0).getHost());
    }

    @Test public void failedSetupStaysIncompleteAndOffersRetryInsteadOfReenrollment() throws Exception {
        Setup.fail = true;
        open(OnboardingState.Step.RUNTIME, false);
        Assert.assertTrue(Setup.started.await(3, TimeUnit.SECONDS));
        Setup.release.countDown();
        awaitCompletion(false);
        Assert.assertFalse(states.isComplete());
        Assert.assertTrue(states.load().isTotpConfigured());
        Assert.assertFalse(lifecycle.get().findViewById(R.id.mobile_relay_connect_button).isEnabled());
        Setup.started = new CountDownLatch(1);
        Setup.release = new CountDownLatch(1);
        Setup.fail = false;
        lifecycle.get().findViewById(R.id.mr_setup_primary).performClick();
        Assert.assertTrue("Retry must prepare components, not open enrollment", Setup.started.await(3, TimeUnit.SECONDS));
        Assert.assertNull(Shadows.shadowOf(lifecycle.get()).getNextStartedActivity());
        Setup.release.countDown();
        awaitCompletion(true);
    }

    private void open(OnboardingState.Step step, boolean provisioned) {
        states.save(new OnboardingState(step, "tester", 0, true, provisioned));
        new ConnectionShortcutRepository(RuntimeEnvironment.getApplication()).save(new ConnectionShortcut(
            "test", "test", ConnectionShortcut.Type.BASTION, "dev-01", ""));
        lifecycle = Robolectric.buildActivity(MobileRelayActivity.class).setup();
    }
    private void awaitCompletion(boolean success) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
        do {
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            String message = ((TextView) lifecycle.get().findViewById(R.id.mobile_relay_status)).getText().toString();
            if (success ? states.isComplete() && message.contains("已就绪") : message.contains("准备失败")) return;
            Thread.sleep(10);
        } while (System.nanoTime() < deadline);
        Assert.fail("Setup result was not delivered to the home screen");
    }

    // Only the native Android/filesystem boundary is replaced. Activity state and UI are real.
    @Implements(RuntimeReadiness.class) public static class Readiness {
        static volatile boolean ready;
        @Implementation public static boolean isReady() { return ready; }
    }
    @Implements(RuntimeSetup.class) public static class Setup {
        static CountDownLatch started, release;
        static volatile boolean fail;
        @Implementation public void prepare(String account) {
            if (!"tester".equals(account)) throw new AssertionError("Wrong setup account");
            started.countDown();
            try { if (!release.await(5, TimeUnit.SECONDS)) throw new IllegalStateException("Test gate timeout"); }
            catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new IllegalStateException(e); }
            if (fail) throw new IllegalStateException("Synthetic native setup failure");
            Readiness.ready = true;
        }
    }
}
