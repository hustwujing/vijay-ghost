package com.termux.app.mobile.totp;
import org.junit.*;
import java.nio.charset.StandardCharsets;
public class TotpDisplayTest {
    private TotpConfiguration config(int period){return new TotpConfiguration("test","12345678901234567890".getBytes(StandardCharsets.US_ASCII),8,period,"HmacSHA1");}
    @Test public void boundarySwitchesCodeWithoutDisplayingExpiredZero(){
        TotpDisplay before=TotpDisplay.at(config(30),59999);
        Assert.assertEquals("94287082",before.code);Assert.assertEquals(1,before.remainingSeconds);
        TotpDisplay after=TotpDisplay.at(config(30),60000);
        Assert.assertEquals("37359152",after.code);Assert.assertEquals(30,after.remainingSeconds);
    }
    @Test public void customPeriodAndReturningFromBackgroundUseWallClock(){
        Assert.assertEquals(1,TotpDisplay.at(config(60),59999).remainingSeconds);
        TotpDisplay next=TotpDisplay.at(config(60),60000);
        Assert.assertEquals("94287082",next.code);Assert.assertEquals(60,next.remainingSeconds);
        Assert.assertEquals(60,TotpDisplay.at(config(60),180000).remainingSeconds);
    }
}
