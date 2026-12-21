package com.termux.app.mobile.runtime;

import com.termux.app.mobile.credential.RelayCredentialStore;

import org.junit.Assert;
import org.junit.Test;

public class RelayConnectionControllerTest {
    @Test public void deletingPasswordKeepsSessionButForbidsFreshVerification() {
        FakeStore store = new FakeStore();
        FakeRunner runner = new FakeRunner();
        runner.connected = true;
        runner.result = RelayAuthenticator.Result.CONNECTED;
        RelayConnectionController controller = controller(store, runner);
        store.put("tester","synthetic".toCharArray());
        store.delete("tester");
        Assert.assertEquals(RelayConnectionController.Outcome.CONNECTED, controller.connectSaved("tester"));
        Assert.assertEquals(RelayConnectionController.Outcome.NEEDS_CREDENTIAL, controller.verifySaved("tester"));
        Assert.assertEquals("credential_missing",controller.failureReason());
        Assert.assertEquals(0,runner.calls);
        Assert.assertNull(store.password);
    }

    @Test public void deletedDuringVerificationInvalidatesEvenSuccessfulReply() {
        FakeStore store = new FakeStore();
        store.put("tester","synthetic".toCharArray());
        RelayAuthenticator.Runner runner = new RelayAuthenticator.Runner() {
            public boolean isConnected() { return true; }
            public RelayAuthenticator.Result authenticate(char[] password) {
                PendingRelayPassword.clear();
                store.delete("tester");
                return RelayAuthenticator.Result.CONNECTED;
            }
        };
        RelayConnectionController controller = new RelayConnectionController(store,new RelayAuthenticator(runner));
        Assert.assertEquals(RelayConnectionController.Outcome.ERROR,controller.verifySaved("tester"));
        Assert.assertEquals("credential_superseded",controller.failureReason());
    }
    @Test public void enrollmentAndImportRequireRealPasswordSuccessEvenWithLiveMaster() {
        FakeStore store=new FakeStore();
        store.password="old".toCharArray();
        FakeRunner runner=new FakeRunner();
        runner.connected=true;
        RelayConnectionController controller=controller(store,runner);
        for (RelayAuthenticator.Result result : RelayAuthenticator.Result.values()) {
            if(result==RelayAuthenticator.Result.CONNECTED)continue;
            runner.result=result;
            PendingRelayPassword.stage("tester","candidate".toCharArray());
            Assert.assertFalse(PendingRelayPassword.has("other"));
            controller.connectPending("tester");
            Assert.assertFalse(PendingRelayPassword.has("tester"));
            Assert.assertArrayEquals("old".toCharArray(),store.password);
            Assert.assertEquals(0,store.putCount+store.deleteCount);
        }
        runner.result=RelayAuthenticator.Result.CONNECTED;
        PendingRelayPassword.stage("tester","new".toCharArray());
        Assert.assertEquals(RelayConnectionController.Outcome.CONNECTED, controller.connectPending("tester"));
        Assert.assertArrayEquals("new".toCharArray(),store.password);
        Assert.assertEquals(1,store.putCount);
    }

    @Test public void explicitDeletionSupersedesLateSuccess() {
        FakeStore store = new FakeStore();
        RelayAuthenticator.Runner runner = new RelayAuthenticator.Runner() {
            public boolean isConnected() {return false;}
            public RelayAuthenticator.Result authenticate(char[] p) {
                PendingRelayPassword.clear();
                return RelayAuthenticator.Result.CONNECTED;
            }
        };
        new RelayConnectionController(store,new RelayAuthenticator(runner))
            .connectProvided("tester","late".toCharArray(),true);
        Assert.assertEquals(0,store.putCount);
    }

    @Test public void transientReadFailureNeverRequestsPasswordOrBlocksAuthentication() {
        FakeStore store = new FakeStore();
        store.unavailable=true;
        FakeRunner runner=new FakeRunner();
        RelayConnectionController c=controller(store,runner);
        Assert.assertEquals(RelayConnectionController.Outcome.ERROR,c.connectSaved("tester"));
        Assert.assertEquals(RelayConnectionController.Outcome.ERROR,c.verifySaved("tester"));
        Assert.assertEquals("credential_unavailable",c.failureReason());
        Assert.assertEquals(0,runner.calls+store.putCount+store.deleteCount);
    }
    @Test public void onceOnlyAndAllFailedUpdatesLeaveOldPasswordUntouched() {
        FakeStore store=new FakeStore();
        store.password="old".toCharArray();
        FakeRunner runner=new FakeRunner();
        RelayConnectionController c=controller(store,runner);
        for (RelayAuthenticator.Result result : RelayAuthenticator.Result.values()) {
            runner.result=result;
            c.connectProvided("tester","candidate".toCharArray(),result!=RelayAuthenticator.Result.CONNECTED);
            Assert.assertArrayEquals("old".toCharArray(),store.password);
            Assert.assertEquals(0,store.deleteCount+store.putCount);
        }
        runner.result=RelayAuthenticator.Result.CONNECTED;
        c.connectProvided("tester","new".toCharArray(),true);
        Assert.assertEquals(1,store.putCount);
        Assert.assertArrayEquals("new".toCharArray(),store.password);
    }
    @Test public void blockedManualAndBackgroundConnectionsShareTheSameGate() {
        FakeStore store=new FakeStore();store.password="saved".toCharArray();FakeRunner runner=new FakeRunner();
        Assert.assertEquals(RelayConnectionController.Outcome.AUTH_REJECTED,controller(store,runner).connectSaved("tester",true));
        Assert.assertEquals(0,runner.calls);Assert.assertEquals(0,store.deleteCount);
        runner.connected=true;
        Assert.assertEquals(RelayConnectionController.Outcome.CONNECTED,controller(store,runner).connectSaved("tester",true));
    }
    @Test public void genericDenialNeverBecomesWrongPasswordOrDeletesCredentials() {
        FakeStore store=new FakeStore();store.password="saved".toCharArray();FakeRunner runner=new FakeRunner();runner.result=RelayAuthenticator.Result.AUTH_REJECTED;
        RelayConnectionController c=controller(store,runner);
        Assert.assertEquals(RelayConnectionController.Outcome.AUTH_REJECTED,c.connectSaved("tester"));
        Assert.assertEquals("auth_rejected",c.failureReason());Assert.assertEquals(0,store.deleteCount);
        c.connectProvided("tester","new-candidate".toCharArray(),true);
        Assert.assertArrayEquals("saved".toCharArray(),store.password);
    }
    @Test public void diagnosticDistinguishesMissingAndRejectedPassword() {
        FakeStore store=new FakeStore();FakeRunner runner=new FakeRunner();runner.result=RelayAuthenticator.Result.REJECTED;
        RelayConnectionController c=controller(store,runner);c.connectSaved("tester");
        Assert.assertEquals("credential_missing",c.failureReason());
        store.password="synthetic".toCharArray();c.connectSaved("tester");
        Assert.assertEquals("password_rejected",c.failureReason());
    }

    @Test
    public void liveMasterDoesNotReadSavedPassword() {
        FakeStore store = new FakeStore();
        FakeRunner runner = new FakeRunner();
        runner.connected = true;
        Assert.assertEquals(RelayConnectionController.Outcome.CONNECTED,
            controller(store, runner).connectSaved("tester"));
        Assert.assertEquals(0, store.getCount);
    }

    @Test
    public void updatingPasswordMustAuthenticateEvenWithLiveMaster() {
        FakeStore store = new FakeStore();
        FakeRunner runner = new FakeRunner();
        runner.connected = true;
        runner.result = RelayAuthenticator.Result.REJECTED;
        Assert.assertEquals(RelayConnectionController.Outcome.NEEDS_CREDENTIAL,
            controller(store, runner).connectProvided("tester", "invalid".toCharArray(), true));
        Assert.assertEquals(1, runner.calls);
        Assert.assertEquals(0, store.putCount);
    }

    @Test
    public void networkFailureKeepsSavedCredential() {
        FakeStore store = new FakeStore();
        store.password = "valid".toCharArray();
        FakeRunner runner = new FakeRunner();
        runner.result = RelayAuthenticator.Result.ERROR;
        Assert.assertEquals(RelayConnectionController.Outcome.ERROR,
            controller(store, runner).connectSaved("tester"));
        Assert.assertEquals(0, store.deleteCount);
    }

    @Test
    public void missingCredentialRequestsInputWithoutAuthenticating() {
        FakeStore store = new FakeStore();
        FakeRunner runner = new FakeRunner();
        RelayConnectionController controller = controller(store, runner);

        Assert.assertEquals(RelayConnectionController.Outcome.NEEDS_CREDENTIAL,
            controller.connectSaved("wujing03"));
        Assert.assertEquals(0, runner.calls);
    }

    @Test
    public void savedCredentialConnectsAndIsClearedFromWorkingMemory() {
        FakeStore store = new FakeStore();
        store.password = "secret".toCharArray();
        FakeRunner runner = new FakeRunner();
        runner.result = RelayAuthenticator.Result.CONNECTED;

        Assert.assertEquals(RelayConnectionController.Outcome.CONNECTED,
            controller(store, runner).connectSaved("wujing03"));
        Assert.assertArrayEquals(new char[6], runner.receivedAfterReturn);
        Assert.assertEquals(0, store.deleteCount);
    }

    @Test
    public void rejectedSavedCredentialIsPreservedAndRequestsInput() {
        FakeStore store = new FakeStore();
        store.password = "expired".toCharArray();
        FakeRunner runner = new FakeRunner();
        runner.result = RelayAuthenticator.Result.REJECTED;

        Assert.assertEquals(RelayConnectionController.Outcome.NEEDS_CREDENTIAL,
            controller(store, runner).connectSaved("wujing03"));
        Assert.assertArrayEquals("expired".toCharArray(),store.password);
        Assert.assertEquals(0, store.deleteCount);
    }

    @Test
    public void newCredentialIsSavedOnlyAfterSuccessfulAuthentication() {
        FakeStore successStore = new FakeStore();
        FakeRunner successRunner = new FakeRunner();
        successRunner.result = RelayAuthenticator.Result.CONNECTED;
        FakeStore rejectedStore = new FakeStore();
        FakeRunner rejectedRunner = new FakeRunner();
        rejectedRunner.result = RelayAuthenticator.Result.REJECTED;

        Assert.assertEquals(RelayConnectionController.Outcome.CONNECTED,
            controller(successStore, successRunner).connectProvided(
                "wujing03", "new-secret".toCharArray(), true));
        Assert.assertArrayEquals("new-secret".toCharArray(), successStore.password);
        Assert.assertEquals(RelayConnectionController.Outcome.NEEDS_CREDENTIAL,
            controller(rejectedStore, rejectedRunner).connectProvided(
                "wujing03", "bad".toCharArray(), true));
        Assert.assertNull(rejectedStore.password);
        Assert.assertEquals(0, rejectedStore.putCount);
    }

    private static RelayConnectionController controller(FakeStore store, FakeRunner runner) {
        return new RelayConnectionController(store, new RelayAuthenticator(runner));
    }

    private static final class FakeStore implements RelayCredentialStore {
        private char[] password;
        private int putCount;
        private int deleteCount;
        private int getCount;
        boolean unavailable;
        @Override public void put(String account, char[] value) {
            password = value.clone();
            putCount++;
        }
        @Override public char[] get(String account) {
            if (unavailable) throw new IllegalStateException();
            getCount++;
            return password == null ? null : password.clone();
        }
        @Override public void delete(String account) {
            password = null;
            deleteCount++;
        }
    }

    private static final class FakeRunner implements RelayAuthenticator.Runner {
        private RelayAuthenticator.Result result;
        private int calls;
        private boolean connected;
        private char[] receivedAfterReturn;
        @Override public boolean isConnected() { return connected; }
        @Override public RelayAuthenticator.Result authenticate(char[] password) {
            calls++;
            receivedAfterReturn = password;
            return result;
        }
    }
}
