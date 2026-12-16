package com.termux.app.mobile.runtime;

import android.content.Context;
import android.content.Intent;
import com.termux.app.mobile.OnboardingState;
import com.termux.app.mobile.OnboardingStateRepository;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=28, shadows={RelayTunnelServiceTest.Readiness.class, RelayTunnelServiceTest.UnavailableStorage.class})
public class RelayTunnelServiceTest {
    @Implements(RuntimeProvisioner.class) public static class UnavailableStorage {
        @Implementation public void provision() { throw new IllegalStateException("Synthetic storage failure"); }
    }
    @Implements(RuntimeReadiness.class) public static class Readiness {
        static boolean ready;
        @Implementation public static boolean isReady() { return ready; }
    }
    @Test public void homeCanStartMaintenanceWithoutAnyMachineOrTerminal() {
        Context context=RuntimeEnvironment.getApplication();
        new OnboardingStateRepository(context).save(new OnboardingState(OnboardingState.Step.COMPLETE,"tester",0,true,true));
        Readiness.ready=true;
        RelayTunnelService.ensureStarted(context,false);
        Intent started=Shadows.shadowOf(RuntimeEnvironment.getApplication()).getNextStartedService();
        Assert.assertNotNull(started);
        Assert.assertEquals(RelayTunnelService.class.getName(),started.getComponent().getClassName());
    }
    @Test public void incompleteRuntimeDoesNotStartAnAuthenticationLoop() {
        Context context=RuntimeEnvironment.getApplication();
        new OnboardingStateRepository(context).save(new OnboardingState(OnboardingState.Step.COMPLETE,"tester",0,true,true));
        Readiness.ready=false;
        RelayTunnelService.ensureStarted(context,false);
        Assert.assertNull(Shadows.shadowOf(RuntimeEnvironment.getApplication()).getNextStartedService());
    }
    @Test public void storageFailureDoesNotSilentlyStopTheMaintenanceLoop() throws Exception {
        Context context=RuntimeEnvironment.getApplication();
        new OnboardingStateRepository(context).save(new OnboardingState(OnboardingState.Step.COMPLETE,"tester",0,true,true));
        Readiness.ready=true;
        org.robolectric.android.controller.ServiceController<RelayTunnelService> lifecycle =
            Robolectric.buildService(RelayTunnelService.class).create();
        try {
            java.lang.reflect.Method check=RelayTunnelService.class.getDeclaredMethod("check");
            check.setAccessible(true);check.invoke(lifecycle.get());
            Assert.assertEquals(RelayMaintenance.State.RETRYING,RelayTunnelService.currentState());
            java.lang.reflect.Field next=RelayTunnelService.class.getDeclaredField("next");next.setAccessible(true);
            Assert.assertNotNull("A failed setup must still schedule recovery",next.get(lifecycle.get()));
        } finally { lifecycle.destroy(); }
    }
}
