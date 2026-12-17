package com.termux.app.mobile.runtime;

import org.junit.Test;
import static org.junit.Assert.*;

public class RelayPortSettingsTest {
    @Test public void dynamicIgnoresFieldAndFixedValidatesRange() {
        assertEquals(0, RelayPortSettings.parse(false,"bogus"));
        assertEquals(1, RelayPortSettings.parse(true,"1"));
        assertEquals(65535, RelayPortSettings.parse(true," 65535 "));
        for(String value:new String[]{"0","-1","","007","65536","123:45","99999999999999999"}) {
            try { RelayPortSettings.parse(true,value); fail(value); }
            catch(IllegalArgumentException expected) {}
        }
    }
    @Test public void conflictReasonIsPreserved() {
        assertEquals("port_unavailable",new RelayHealthProbe.Snapshot(RelayHealthProbe.State.PARTIAL,0,"port_unavailable").reason);
    }
}
