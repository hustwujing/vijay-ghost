package com.termux.app.mobile.runtime;

import org.junit.Test;
import java.io.File;
import java.util.List;
import static org.junit.Assert.*;

public class VncActivityTest {
    @Test public void onlyApkAssetsAreServed() {
        assertEquals("vnc/index.html",VncActivity.assetPath("https://vnc.invalid/"));
        assertEquals("vnc/novnc/core/rfb.js",VncActivity.assetPath("https://vnc.invalid/novnc/core/rfb.js"));
        for(String url:new String[]{"https://vnc.invalid.evil/a.js","https://vnc.invalid/../bad.js",
            "https://vnc.invalid/%2e%2e/a.js","file:///a.js","https://vnc.invalid/foo.json","https://example.org/"})
            assertNull(VncActivity.assetPath(url));
    }

    @Test public void tunnelIsBoundToTargetLoopbackWithoutServerExecution() {
        ProcessBuilder builder=VncActivity.command(new File("/tmp/machine.conf"));
        List<String> args=builder.command();
        assertEquals("127.0.0.1:5900",args.get(args.indexOf("-W")+1));
        assertEquals("target",args.get(args.size()-1));
        assertTrue(args.contains("StrictHostKeyChecking=yes"));
        assertTrue(args.contains("BatchMode=yes"));
        assertFalse(builder.redirectErrorStream());
    }

    @Test public void diagnosticsDistinguishSshAndScreenSharing() {
        assertEquals("POLICY",VncActivity.classify("open failed: administratively prohibited"));
        assertEquals("SERVICE",VncActivity.classify("connect failed: Connection refused"));
        assertEquals("KEY",VncActivity.classify("Permission denied (publickey)"));
        assertEquals("HOST",VncActivity.classify("Host key verification failed."));
        assertNull(VncActivity.classify("unrecognized diagnostic"));
    }
}
