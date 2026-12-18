package com.termux.app.mobile.desktop;

import org.junit.Test;
import static org.junit.Assert.*;

public class DesktopReconnectTest {
    @Test public void onlyLiveAndBounded() {
        DesktopReconnect r = new DesktopReconnect(0);
        assertEquals(-1, r.next(0));
        r.live(100);
        for (long delay : new long[]{1000,2000,4000,8000,16000})
            assertEquals(delay,r.next(200));
        assertEquals(-1,r.next(201));
        r.live(300);
        assertEquals(-1,r.next(30299));
        r.live(300);
        assertEquals(1000,r.next(30300));
        assertEquals(-1,r.next(1199999));
        long generation = r.generation;
        r.cancel();
        assertNotEquals(generation,r.generation);
        assertEquals(-1,r.next(40000));
    }
    @Test public void grace() {
        assertEquals(3000, DesktopReconnect.GRACE);
    }
}
