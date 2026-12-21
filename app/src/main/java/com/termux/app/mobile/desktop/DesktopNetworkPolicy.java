package com.termux.app.mobile.desktop;

import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import static android.net.NetworkCapabilities.*;

/** Quality hints only. Never bind a socket or change VPN routing. */
final class DesktopNetworkPolicy {
    // VPNs may set their own metered flag independently of the physical bearer.
    // Match only an unambiguous, internet-capable physical link.
    static boolean conserve(boolean metered, boolean vpn, boolean wifi, boolean cellular,
                            int candidates, boolean physicalUnmetered) {
        if (!vpn) return metered;
        if (cellular) return true;
        if (!wifi || candidates != 1) return metered;
        return !physicalUnmetered;
    }

    @SuppressWarnings("deprecation")
    static boolean conserve(ConnectivityManager cm) {
        if (cm == null) return true;
        try {
            Network active = cm.getActiveNetwork();
            NetworkCapabilities route = active == null ? null : cm.getNetworkCapabilities(active);
            if (route == null) return true;
            boolean metered = cm.isActiveNetworkMetered();
            boolean vpn = route.hasTransport(TRANSPORT_VPN);
            boolean wifi = route.hasTransport(TRANSPORT_WIFI);
            boolean cellular = route.hasTransport(TRANSPORT_CELLULAR);
            int count = 0;
            boolean unmetered = false;
            if (vpn && wifi && !cellular) {
                for (Network n : cm.getAllNetworks()) {
                    NetworkCapabilities c = cm.getNetworkCapabilities(n);
                    if (c == null || c.hasTransport(TRANSPORT_VPN) || !c.hasTransport(TRANSPORT_WIFI)
                            || !c.hasCapability(NET_CAPABILITY_INTERNET)) continue;
                    count++;
                    unmetered = c.hasCapability(NET_CAPABILITY_NOT_METERED);
                }
            }
            return conserve(metered, vpn, wifi, cellular, count, unmetered);
        } catch (SecurityException unavailable) {
            return true;
        }
    }
}
