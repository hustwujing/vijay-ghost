package com.termux.app.mobile.runtime;

import org.junit.Test;
import org.junit.Assert;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class) @Config(sdk=28)
public class RelayHealthProbeTest {
    @Test public void absentNativeToolsAreReportedEvenBeforeScriptsHaveBeenProvisioned() {
        Assert.assertEquals("RUNTIME_UNAVAILABLE", new RelayHealthProbe().check().state.name());
    }
    @Test public void missingRuntimeIsNotReportedAsBrokenRelayTunnel() {
        Assert.assertEquals("RUNTIME_UNAVAILABLE", RelayHealthProbe.parse(
            "{\"state\":\"runtime_unavailable\",\"reason\":\"runtime_missing\",\"port\":0}").state.name());
    }
    @Test public void greenRequiresVerifiedIdentityAndValidPort() {
        Assert.assertEquals(RelayHealthProbe.State.HEALTHY, RelayHealthProbe.parse(
            "{\"state\":\"healthy\",\"reason\":\"verified\",\"port\":43127}").state);
        Assert.assertEquals(RelayHealthProbe.State.PARTIAL, RelayHealthProbe.parse(
            "{\"state\":\"healthy\",\"port\":43127}").state);
        Assert.assertEquals(RelayHealthProbe.State.PARTIAL, RelayHealthProbe.parse(
            "{\"state\":\"healthy\",\"reason\":\"verified\",\"port\":0}").state);
        Assert.assertEquals(RelayHealthProbe.State.PARTIAL, RelayHealthProbe.parse("not json").state);
    }
}
