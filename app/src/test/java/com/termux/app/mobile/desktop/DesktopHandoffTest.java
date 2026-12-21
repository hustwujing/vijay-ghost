package com.termux.app.mobile.desktop;

import com.termux.app.mobile.desktop.credential.CredentialFixture;
import com.termux.app.mobile.desktop.credential.DesktopCredentialLease;
import org.junit.Test;
import static org.junit.Assert.*;
import static com.termux.app.mobile.desktop.DesktopHandoff.State.*;

public class DesktopHandoffTest {
    final DesktopHandoff handoff = new DesktopHandoff();

    @Test public void onlyCurrentFrameThenBothAcknowledgementsCanCommitOnce() {
        assertEquals(VNC_ACTIVE, handoff.state());
        assertFalse(handoff.begin(4, null));
        try (DesktopCredentialLease lease = CredentialFixture.lease()) {
            assertTrue(handoff.begin(4, lease));
        }
        assertFalse(handoff.onFirstFrame(3));
        handoff.onTimeout(3);
        assertEquals(WEBRTC_PREPARING, handoff.state());
        assertFalse(handoff.resumeAcknowledged(4));
        assertTrue(handoff.onFirstFrame(4));
        assertFalse(handoff.onFirstFrame(4));
        assertFalse(handoff.resumeAcknowledged(4));
        assertTrue(handoff.cleared(4));
        assertTrue(handoff.resumeAcknowledged(4));
        assertFalse(handoff.resumeAcknowledged(4));
        handoff.cancel();
        assertEquals(WEBRTC_ACTIVE, handoff.state());
    }

    @Test public void timeoutOrCancellationRetainsVnc() {
        assertTrue(DesktopHandoff.PREPARE_MS > 12000);
        assertTrue(DesktopHandoff.INPUT_TRANSFER_MS <= 2000);
        try (DesktopCredentialLease lease = CredentialFixture.lease()) {
            assertTrue(handoff.begin(7, lease));
        }
        handoff.onFirstFrame(7);
        handoff.onTimeout(7);
        assertFalse(handoff.cleared(7));
        assertEquals(ABORTED, handoff.state());
        handoff.cancel();
        assertFalse(handoff.onFirstFrame(7));
    }
}
