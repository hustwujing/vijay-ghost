package com.termux.app.mobile.runtime;

import org.junit.*;
import org.junit.rules.TemporaryFolder;
import java.io.File;
import java.nio.file.Files;

public class BootstrapInstallTransactionTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();
    @Test public void crashBetweenRenamesRestoresOriginalBeforeStagingCleanup() throws Exception {
        File prefix = temporary.newFolder("usr");
        Files.write(new File(prefix, "host-key").toPath(), new byte[]{1, 2, 3});
        Assert.assertTrue(prefix.renameTo(new File(prefix.getPath() + ".pending-repair")));
        BootstrapInstallTransaction.recover(prefix);
        Assert.assertArrayEquals(new byte[]{1, 2, 3}, Files.readAllBytes(new File(prefix, "host-key").toPath()));
    }
    @Test public void successfulSwapPreservesOldFilesInBackup() throws Exception {
        File prefix = temporary.newFolder("usr");
        Files.write(new File(prefix, "user-data").toPath(), new byte[]{42});
        File staging = temporary.newFolder("staging");
        Files.write(new File(staging, "new-runtime").toPath(), new byte[]{24});
        BootstrapInstallTransaction.commit(staging, prefix);
        Assert.assertTrue(new File(prefix, "new-runtime").isFile());
        File[] backups = temporary.getRoot().listFiles((dir, name) -> name.startsWith("usr.before-repair-"));
        Assert.assertEquals(1, backups.length);
        Assert.assertArrayEquals(new byte[]{42}, Files.readAllBytes(new File(backups[0], "user-data").toPath()));
    }
    @Test public void failedPromotionRestoresOriginal() throws Exception {
        File prefix = temporary.newFolder("usr");
        Files.write(new File(prefix, "user-data").toPath(), new byte[]{42});
        try {
            BootstrapInstallTransaction.commit(new File(temporary.getRoot(), "missing-stage"), prefix);
            Assert.fail("Missing stage cannot succeed");
        } catch (java.io.IOException expected) { }
        Assert.assertTrue(new File(prefix, "user-data").isFile());
    }
}
