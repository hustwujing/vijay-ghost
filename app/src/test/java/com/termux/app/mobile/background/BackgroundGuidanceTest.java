package com.termux.app.mobile.background;
import org.junit.*;
public class BackgroundGuidanceTest {
    @Test public void manufacturerAliasesSelectActionableGuides() {
        Assert.assertEquals("HUAWEI",BackgroundGuidance.family("HUAWEI","HUAWEI"));
        Assert.assertEquals("HONOR",BackgroundGuidance.family("HONOR","HONOR"));
        Assert.assertEquals("XIAOMI",BackgroundGuidance.family("Xiaomi","POCO"));
        Assert.assertEquals("OPPO",BackgroundGuidance.family("OnePlus","oneplus"));
        Assert.assertEquals("VIVO",BackgroundGuidance.family("vivo","iQOO"));
        Assert.assertEquals("SAMSUNG",BackgroundGuidance.family("samsung","samsung"));
        Assert.assertEquals("ANDROID",BackgroundGuidance.family("Google","google"));
    }
}
