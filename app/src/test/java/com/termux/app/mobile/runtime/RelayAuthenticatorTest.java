package com.termux.app.mobile.runtime;

import org.junit.Assert;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.HashMap;
import java.util.Map;

public class RelayAuthenticatorTest {

    @Rule public final TemporaryFolder temporary = new TemporaryFolder();

    @Test
    public void liveMasterBypassesCredentialUse() {
        FakeRunner runner = new FakeRunner();
        runner.connected = true;
        RelayAuthenticator authenticator = new RelayAuthenticator(runner);

        Assert.assertEquals(RelayAuthenticator.Result.CONNECTED,
            authenticator.ensureConnected(null));
        Assert.assertEquals(0, runner.authenticationCount);
    }

    @Test
    public void passesCredentialToRunnerAndClearsWorkingCopy() {
        FakeRunner runner = new FakeRunner();
        runner.result = RelayAuthenticator.Result.CONNECTED;
        RelayAuthenticator authenticator = new RelayAuthenticator(runner);
        char[] password = "secret".toCharArray();

        Assert.assertEquals(RelayAuthenticator.Result.CONNECTED,
            authenticator.ensureConnected(password));

        Assert.assertArrayEquals("secret".toCharArray(), password);
        Assert.assertArrayEquals(new char[6], runner.receivedAfterReturn);
    }

    @Test
    public void reportsRejectedAndProcessErrors() {
        FakeRunner rejected = new FakeRunner();
        rejected.result = RelayAuthenticator.Result.REJECTED;
        FakeRunner broken = new FakeRunner();
        broken.result = RelayAuthenticator.Result.ERROR;

        Assert.assertEquals(RelayAuthenticator.Result.REJECTED,
            new RelayAuthenticator(rejected).ensureConnected("bad".toCharArray()));
        Assert.assertEquals(RelayAuthenticator.Result.ERROR,
            new RelayAuthenticator(broken).ensureConnected("secret".toCharArray()));
    }

    @Test
    public void processRunnerWritesPasswordOnlyToStdin() throws Exception {
        File output = temporary.newFile("credential.txt");
        File connected = new File(temporary.getRoot(), "connected");
        File relay = executable("relay", "#!/bin/sh\nIFS= read -r password\nprintf %s \"$password\" >\"$TEST_OUTPUT\"\ntouch \"$TEST_CONNECTED\"\n");
        File ssh = executable("ssh", "#!/bin/sh\n[ -f \"$TEST_CONNECTED\" ]\n");
        File config = temporary.newFile("ssh_config");
        Map<String, String> environment = new HashMap<>();
        environment.put("TEST_OUTPUT", output.getAbsolutePath());
        environment.put("TEST_CONNECTED", connected.getAbsolutePath());
        RelayAuthenticator.ProcessRunner runner = new RelayAuthenticator.ProcessRunner(
            relay, ssh, config, environment);

        Assert.assertEquals(RelayAuthenticator.Result.CONNECTED,
            runner.authenticate("relay-secret".toCharArray()));
        Assert.assertEquals("relay-secret",
            new String(Files.readAllBytes(output.toPath()), StandardCharsets.UTF_8));
    }

    @Test public void otpRejectionIsNotRetriedAsANetworkFailure() throws Exception {
        File relay = executable("otp-reject", "#!/bin/sh\nread ignored\nexit 78\n");
        File ssh = executable("offline", "#!/bin/sh\nexit 1\n");
        RelayAuthenticator.ProcessRunner runner = new RelayAuthenticator.ProcessRunner(
            relay, ssh, temporary.newFile("config"), new HashMap<>());
        Assert.assertEquals("VERIFICATION_REQUIRED", runner.authenticate("synthetic".toCharArray()).name());
    }

    private File executable(String name, String body) throws Exception {
        File file = temporary.newFile(name);
        Files.write(file.toPath(), body.getBytes(StandardCharsets.UTF_8));
        Assert.assertTrue(file.setExecutable(true));
        return file;
    }

    private static final class FakeRunner implements RelayAuthenticator.Runner {
        private boolean connected;
        private int authenticationCount;
        private RelayAuthenticator.Result result;
        private char[] receivedAfterReturn;

        @Override public boolean isConnected() { return connected; }

        @Override public RelayAuthenticator.Result authenticate(char[] password) {
            authenticationCount++;
            receivedAfterReturn = password;
            return result;
        }
    }
}
