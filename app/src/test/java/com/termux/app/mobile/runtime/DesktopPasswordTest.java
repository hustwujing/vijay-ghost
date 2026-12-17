package com.termux.app.mobile.runtime;

import java.nio.charset.StandardCharsets;
import java.util.Locale;
import org.junit.Test;
import static org.junit.Assert.*;

public class DesktopPasswordTest {
    @Test public void proofAgreesWithMacForUnicodePassword() throws Exception {
        byte[] salt=new byte[16];
        for(int i=0;i<salt.length;i++) salt[i]=(byte)i;
        byte[] tag=DesktopIdentity.passwordProof("Example测试123".toCharArray(),salt,
            "test-message".getBytes(StandardCharsets.US_ASCII));
        StringBuilder value=new StringBuilder();
        for(byte b:tag)value.append(String.format(Locale.ROOT,"%02x",b));
        assertEquals("51a7c1086cffa41b5f23a8887bf4ca8cb24c74fe5b0c946c5b44581693044480",value.toString());
    }
}
