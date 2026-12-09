package com.termux.app.mobile.runtime;

import org.junit.Assert;
import org.junit.Test;

public class AuthorizedSshKeyTest {

    private static final String KEY = "ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIJUX7VqzN8nZ0xQ2kYH7cX0mQn7eQw2m5p6r8s9t0u1 test@host";

    @Test
    public void acceptsSinglePlainPublicKeyAndNormalizesWhitespace() {
        Assert.assertEquals(KEY, AuthorizedSshKey.normalize("  " + KEY + "  "));
    }

    @Test(expected = IllegalArgumentException.class)
    public void rejectsAuthorizedKeysCommandOptions() {
        AuthorizedSshKey.normalize("command=evil " + KEY);
    }

    @Test(expected = IllegalArgumentException.class)
    public void rejectsMultipleLines() {
        AuthorizedSshKey.normalize(KEY + "\n" + KEY);
    }

    @Test
    public void mergePreservesManualKeysAndReplacesOnlyManagedKeys() {
        String manual = "ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIMUX7VqzN8nZ0xQ2kYH7cX0mQn7eQw2m5p6r8s9t0u3 manual";
        String oldManaged = KEY.substring(0, KEY.lastIndexOf(' ') + 1) + "mobile-relay:old";
        String replacement = KEY.substring(0, KEY.lastIndexOf(' ')) + " mobile-relay:new";

        String merged = PhoneSshAuthorizer.mergeManagedKeys(manual + "\n" + oldManaged + "\n",
            java.util.Collections.singletonList(replacement));

        Assert.assertTrue(merged.contains(manual));
        Assert.assertFalse(merged.contains("mobile-relay:old"));
        Assert.assertTrue(merged.contains("mobile-relay:new"));
    }
}
