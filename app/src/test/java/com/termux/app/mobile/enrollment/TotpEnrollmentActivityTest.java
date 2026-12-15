package com.termux.app.mobile.enrollment;

import android.content.Context;
import android.webkit.WebView;

import com.termux.R;
import com.termux.app.mobile.OnboardingState;
import com.termux.app.mobile.OnboardingStateRepository;
import com.termux.app.mobile.totp.TotpConfiguration;
import com.termux.app.mobile.totp.TotpSecretStore;

import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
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
    }

    @Test
    public void openingEnrollmentDoesNotInitializeWebViewBeforeResetIsRequired() {
        TotpEnrollmentActivity activity = Robolectric
            .buildActivity(TotpEnrollmentActivity.class).setup().get();

        WebView webView = activity.findViewById(R.id.enrollment_webview);

        Assert.assertNull(webView);
    }

    private TotpEnrollmentActivity createActivity() throws Exception {
        TotpEnrollmentActivity activity = Robolectric
            .buildActivity(TotpEnrollmentActivity.class).setup().get();
        Field secretStore = TotpEnrollmentActivity.class.getDeclaredField("secretStore");
        secretStore.setAccessible(true);
        secretStore.set(activity, new MemorySecretStore());
        return activity;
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
        @Override public void put(String account, TotpConfiguration configuration) { }
        @Override public TotpConfiguration get(String account) { return null; }
        @Override public void delete(String account) { }
    }
}
