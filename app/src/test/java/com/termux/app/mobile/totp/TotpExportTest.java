package com.termux.app.mobile.totp;

import org.junit.Assert;
import org.junit.Test;
import java.nio.charset.StandardCharsets;

public class TotpExportTest {
    @Test public void base32MatchesIndependentRfc4648Vectors() {
        String[][] vectors={{"f","MY"},{"fo","MZXQ"},{"foo","MZXW6"},{"foob","MZXW6YQ"},{"fooba","MZXW6YTB"},{"foobar","MZXW6YTBOI"}};
        for(String[] pair:vectors){
            TotpConfiguration c=new TotpConfiguration("",pair[0].getBytes(StandardCharsets.US_ASCII),6,30,"HmacSHA1");
            Assert.assertEquals(pair[1],TotpExport.secret(c));
            Assert.assertArrayEquals(pair[0].getBytes(StandardCharsets.US_ASCII),c.getSecret());
        }
    }
    @Test public void fullConfigurationPreservesParametersAndEncodedAccount() {
        TotpConfiguration c=new TotpConfiguration("",new byte[]{102,111,111,98,97,114},8,60,"HmacSHA256");
        String uri=TotpExport.uri("test user@example",c);
        Assert.assertEquals("otpauth://totp/test%20user%40example?secret=MZXW6YTBOI&algorithm=SHA256&digits=8&period=60",uri);
        TotpConfiguration restored=TotpParser.parse(uri);
        Assert.assertArrayEquals(c.getSecret(),restored.getSecret());
        Assert.assertEquals(8,restored.getDigits());Assert.assertEquals(60,restored.getPeriodSeconds());
        Assert.assertEquals("HmacSHA256",restored.getMacAlgorithm());
    }
}
