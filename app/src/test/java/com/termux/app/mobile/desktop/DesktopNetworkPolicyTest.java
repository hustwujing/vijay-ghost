package com.termux.app.mobile.desktop;

import static com.termux.app.mobile.desktop.DesktopNetworkPolicy.conserve;
import static org.junit.Assert.*;
import org.junit.Test;

public class DesktopNetworkPolicyTest {
    @Test public void vpnOnUnmeteredWifiIgnoresMeteredTunnel() {
        assertFalse(conserve(true,true,true,false,1,true));
    }
    @Test public void meteredWifiAndMobileVpnConserveData() {
        assertTrue(conserve(false,true,true,false,1,false));
        assertTrue(conserve(true,true,false,true,0,false));
        assertTrue(conserve(false,true,true,true,1,true));
    }
    @Test public void ambiguousOrHiddenUnderlyingRouteKeepsSystemDecision() {
        assertTrue(conserve(true,true,true,false,0,false));
        assertTrue(conserve(true,true,true,false,2,true));
        assertTrue(conserve(true,true,false,false,1,true));
        assertFalse(conserve(false,true,false,false,0,false));
    }
    @Test public void directLinksKeepSystemDecision() {
        assertFalse(conserve(false,false,true,false,0,false));
        assertTrue(conserve(true,false,true,false,0,false));
        assertTrue(conserve(true,false,false,true,0,false));
    }
}
