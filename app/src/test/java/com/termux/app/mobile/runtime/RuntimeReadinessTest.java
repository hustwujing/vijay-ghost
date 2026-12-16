package com.termux.app.mobile.runtime;

import org.junit.Assert;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import java.io.File;
import java.nio.file.Files;

public class RuntimeReadinessTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    @Test public void interruptedInitializationRequiresFreshRepairUntilMarkedReady() throws Exception {
        File prefix = temporary.newFolder("attempt");
        Assert.assertFalse(RuntimeReadiness.hasIncompleteInitialization(prefix));
        RuntimeReadiness.beginInitialization(prefix);
        Assert.assertTrue(RuntimeReadiness.hasIncompleteInitialization(prefix));
        RuntimeReadiness.markReady(prefix);
        Assert.assertFalse(RuntimeReadiness.hasIncompleteInitialization(prefix));
    }

    @Test public void policyOnlyDirectoryIsNotAnInstalledRuntime() throws Exception {
        File prefix = temporary.newFolder("usr");
        File policy = new File(prefix, "etc/ssh/sshd_config.d/mobile-relay.conf");
        Assert.assertTrue(policy.getParentFile().mkdirs());
        Files.write(policy.toPath(), "PasswordAuthentication no\n".getBytes());
        Assert.assertFalse(RuntimeReadiness.hasExecutables(prefix));
        Assert.assertFalse(RuntimeReadiness.isReady(prefix));
    }

    @Test public void readyRequiresExecutableToolsAndSuccessfulInitialization() throws Exception {
        File prefix = temporary.newFolder("usr");
        for (String name : new String[]{"bash", "sh", "ssh", "sshd", "ssh-keygen", "expect", "python3", "tmux", "autossh", "timeout"}) {
            File binary = new File(prefix, "bin/" + name);
            binary.getParentFile().mkdirs();
            Files.write(binary.toPath(), "test executable".getBytes());
            Assert.assertTrue(binary.setExecutable(true));
        }
        Assert.assertTrue(RuntimeReadiness.hasExecutables(prefix));
        Assert.assertFalse(RuntimeReadiness.isReady(prefix));
        RuntimeReadiness.markReady(prefix);
        Assert.assertTrue(RuntimeReadiness.isReady(prefix));
        Assert.assertTrue(new File(prefix, "bin/ssh").delete());
        Assert.assertFalse(RuntimeReadiness.isReady(prefix));
    }
}
