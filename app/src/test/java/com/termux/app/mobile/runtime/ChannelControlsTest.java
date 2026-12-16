package com.termux.app.mobile.runtime;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.Config;
@RunWith(RobolectricTestRunner.class) @Config(sdk=28)
public class ChannelControlsTest {
    @Test public void authCauseSurvivesRestartAndIsScopedToAccount() {
        android.content.Context context=RuntimeEnvironment.getApplication();
        com.termux.app.mobile.OnboardingStateRepository states=new com.termux.app.mobile.OnboardingStateRepository(context);
        states.save(new com.termux.app.mobile.OnboardingState(com.termux.app.mobile.OnboardingState.Step.COMPLETE,"alice",0,true,true));
        ChannelControls first=new ChannelControls(context);first.blockAuth("password_rejected");
        ChannelControls recreated=new ChannelControls(context);
        Assert.assertEquals("password_rejected",recreated.blockReason());
        states.save(new com.termux.app.mobile.OnboardingState(com.termux.app.mobile.OnboardingState.Step.COMPLETE,"bob",0,true,true));
        Assert.assertFalse(recreated.isAuthBlocked());
    }
    @Test public void pauseSurvivesNewControlInstanceAndCredentialBlockSurvivesResume() {
        ChannelControls a=new ChannelControls(RuntimeEnvironment.getApplication());
        a.setPaused(true);a.setAuthBlocked(true);
        ChannelControls b=new ChannelControls(RuntimeEnvironment.getApplication());
        Assert.assertTrue(b.isPaused());Assert.assertTrue(b.isAuthBlocked());
        b.setPaused(false);Assert.assertTrue(b.isAuthBlocked());
        b.setAuthBlocked(false);Assert.assertFalse(a.isAuthBlocked());
    }
}
