package com.termux.app.mobile.runtime;

import org.junit.Assert;
import org.junit.Test;

public class RuntimeManifestTest {

    @Test
    public void parsesVersionPackagesAndFiles() {
        RuntimeManifest manifest = RuntimeManifest.parse("{" +
            "\"version\":1," +
            "\"requiredPackages\":[\"openssh\",\"autossh\",\"tmux\"]," +
            "\"files\":[{\"path\":\"bin/phone-tunnel\",\"sha256\":\"" + sixtyFour('a') +
            "\",\"executable\":true}]}" );

        Assert.assertEquals(1, manifest.getVersion());
        Assert.assertEquals(3, manifest.getRequiredPackages().size());
        Assert.assertEquals("bin/phone-tunnel", manifest.getFiles().get(0).getPath());
        Assert.assertTrue(manifest.getFiles().get(0).isExecutable());
    }

    @Test
    public void rejectsUnsupportedOrUnsafeManifest() {
        assertInvalid("{\"version\":2,\"requiredPackages\":[],\"files\":[]}");
        assertInvalid("{\"version\":1,\"requiredPackages\":[],\"files\":[]}");
        assertInvalid("{\"version\":1,\"requiredPackages\":[\"openssh\"],\"files\":[{" +
            "\"path\":\"../escape\",\"sha256\":\"" + sixtyFour('a') + "\",\"executable\":true}]}");
        assertInvalid("{\"version\":1,\"requiredPackages\":[\"openssh\"],\"files\":[{" +
            "\"path\":\"bin/tool\",\"sha256\":\"short\",\"executable\":true}]}");
    }

    private static void assertInvalid(String json) {
        try {
            RuntimeManifest.parse(json);
            Assert.fail("Expected invalid runtime manifest");
        } catch (IllegalArgumentException expected) {
            Assert.assertNotNull(expected.getMessage());
        }
    }

    private static String sixtyFour(char value) {
        return new String(new char[64]).replace('\0', value);
    }
}
