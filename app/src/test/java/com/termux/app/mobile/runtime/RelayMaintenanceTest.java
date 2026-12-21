package com.termux.app.mobile.runtime;

import org.junit.*;

public class RelayMaintenanceTest {
    @Test public void manualRetriesNeverIncreaseBackoffOrUnblockCredentials() {
        Backend b = new Backend(); b.auth = RelayMaintenance.Auth.RETRY;
        RelayMaintenance m = new RelayMaintenance(b);
        Assert.assertEquals(15,m.tick());
        Assert.assertEquals(30,m.tick());
        for(int i=0;i<5;i++) Assert.assertEquals(15,m.tick(true));
        Assert.assertEquals(15,m.tick());
        b.auth = RelayMaintenance.Auth.CREDENTIAL_REQUIRED;
        m.tick();
        int calls = b.auths;
        m.tick(true);
        Assert.assertEquals(calls,b.auths);
        Assert.assertEquals(RelayMaintenance.State.CREDENTIAL_REQUIRED,m.state());
    }
    static class Backend implements RelayMaintenance.Backend {
        boolean healthy, repaired, reusable;
        int auths, repairs, resets;
        RelayMaintenance.Auth auth = RelayMaintenance.Auth.CONNECTED;
        public boolean healthy() { return healthy; }
        public RelayMaintenance.Auth connect() { auths++; return auth; }
        public void repair() { repairs++; healthy = repaired; }
        public void invalidate() { resets++; }
        public boolean canReuse() { return reusable; }
    }
    @Test public void healthyChannelNeverReauthenticates() {
        Backend b = new Backend(); b.healthy = true;
        RelayMaintenance m = new RelayMaintenance(b);
        Assert.assertEquals(15, m.tick());
        Assert.assertEquals(0, b.auths);
        Assert.assertEquals(RelayMaintenance.State.CONNECTED, m.state());
    }
    @Test public void disconnectedChannelIsEstablishedWithoutMachineSelection() {
        Backend b = new Backend(); b.repaired = true;
        RelayMaintenance m = new RelayMaintenance(b);
        m.tick();
        Assert.assertEquals(1, b.auths); Assert.assertEquals(1, b.repairs);
        Assert.assertEquals(RelayMaintenance.State.CONNECTED, m.state());
        b.healthy = false;
        m.tick();
        Assert.assertEquals(2, b.repairs);
    }
    @Test public void retryBackoffIsBoundedAndResetsAfterRecovery() {
        Backend b = new Backend(); b.auth = RelayMaintenance.Auth.RETRY;
        RelayMaintenance m = new RelayMaintenance(b);
        for (int delay : new int[]{15,30,60,120,240,300,300}) Assert.assertEquals(delay, m.tick());
        b.healthy = true; Assert.assertEquals(15, m.tick());
        b.healthy = false; Assert.assertEquals(15, m.tick());
    }
    @Test public void rejectedCredentialSuspendsRetriesUntilExplicitUpdate() {
        Backend b = new Backend(); b.auth = RelayMaintenance.Auth.CREDENTIAL_REQUIRED;
        RelayMaintenance m = new RelayMaintenance(b);
        m.tick(); m.tick(); m.tick();
        Assert.assertEquals(1, b.auths); Assert.assertEquals(0, b.repairs);
        Assert.assertEquals(RelayMaintenance.State.CREDENTIAL_REQUIRED, m.state());
        m.credentialsChanged(); b.auth = RelayMaintenance.Auth.CONNECTED; b.repaired = true;
        m.tick(); Assert.assertEquals(RelayMaintenance.State.CONNECTED, m.state());
    }
    @Test public void forwardingSuccessWithoutVerifiedHealthIsNotGreen() {
        Backend b = new Backend();
        RelayMaintenance m = new RelayMaintenance(b); m.tick();
        Assert.assertEquals(RelayMaintenance.State.RETRYING, m.state());
    }
    @Test public void repeatedFailedRepairsDiscardStaleMasterInsteadOfLoopingForever() {
        Backend b = new Backend(); RelayMaintenance m = new RelayMaintenance(b);
        m.tick(); Assert.assertEquals(0,b.resets);
        m.tick(); Assert.assertEquals(1,b.resets);
        b.repaired=true; m.tick();
        Assert.assertEquals(RelayMaintenance.State.CONNECTED,m.state());
    }
    @Test public void reverseChannelFailureMustNotKillReusableTerminalMaster() {
        Backend b=new Backend();b.reusable=true;
        RelayMaintenance m=new RelayMaintenance(b);m.tick();m.tick();m.tick();
        Assert.assertEquals(0,b.resets);
    }

    @Test public void delayedForwardIsVerifiedOnFirstClickWithoutAnotherLogin() {
        Backend b=new Backend(){
            int probes;
            public boolean healthy(){return ++probes==3;}
            public boolean awaitVerification(int round){return true;}
        };
        RelayMaintenance m=new RelayMaintenance(b);
        m.tick(true);
        Assert.assertEquals(RelayMaintenance.State.CONNECTED,m.state());
        Assert.assertEquals(1,b.auths);
        Assert.assertEquals(1,b.repairs);
    }
    @Test public void repeatedPartialResultsStayUnverifiedWithBoundedProbes() {
        int[] probes={0};
        Backend b=new Backend(){
            public boolean healthy(){probes[0]++;return false;}
            public boolean awaitVerification(int round){return true;}
        };
        RelayMaintenance m=new RelayMaintenance(b);
        m.tick(true);
        Assert.assertEquals(RelayMaintenance.State.RETRYING,m.state());
        Assert.assertEquals(4,probes[0]);
        Assert.assertEquals(1,b.repairs);
    }

    @Test public void recoveryDuringBackoffDoesNotRebuildOrExtendDeadline(){
        Backend b=new Backend();
        RelayMaintenance m=new RelayMaintenance(b);
        Assert.assertEquals(15,m.tick());
        Assert.assertFalse(m.verifyOnly());
        Assert.assertEquals(RelayMaintenance.State.RETRYING,m.state());
        b.healthy=true;
        Assert.assertTrue(m.verifyOnly());
        Assert.assertEquals(RelayMaintenance.State.CONNECTED,m.state());
        Assert.assertEquals(1,b.auths);
        Assert.assertEquals(1,b.repairs);
        b.healthy=false;
        Assert.assertEquals(15,m.tick());
    }
}
