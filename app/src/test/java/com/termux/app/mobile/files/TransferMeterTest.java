package com.termux.app.mobile.files;

import org.junit.Test;
import static org.junit.Assert.*;

public class TransferMeterTest {
    @Test public void resumeDoesNotCountAlreadySavedBytesAsSpeed() {
        TransferMeter meter = new TransferMeter();
        assertEquals(0, meter.sample(700, 1000));
        assertEquals(0, meter.sample(710, 1100));
        assertEquals(100, meter.sample(800, 2000));
        assertEquals(12, TransferMeter.seconds(800, 1000, 100, true));
        assertEquals(2, TransferMeter.seconds(800, 1000, 100, false));
        assertEquals(-1, TransferMeter.seconds(500, 1000, 0, false));
        assertEquals(0, TransferMeter.seconds(1000, 1000, 100, false));
    }

    @Test public void remainingRoundsUpAndZeroLengthIsSafe() {
        assertEquals(1, TransferMeter.seconds(999, 1000, 100, false));
        assertEquals(100, TransferMeter.percent(0, 0));
        assertEquals(99, TransferMeter.percent(999, 1000));
        assertEquals(50, TransferMeter.percent(Long.MAX_VALUE/2, Long.MAX_VALUE));
        assertEquals("1 分 05 秒", TransferMeter.duration(65));
    }
}
