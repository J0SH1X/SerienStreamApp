package com.serienstream.app;

import static org.junit.Assert.*;

import org.junit.Test;

public class EtaTest {
    @Test public void steadySpeed() {
        Eta e = new Eta();
        assertEquals(-1, e.secondsLeft(0, 0, 10_000_000));
        assertEquals(9, e.secondsLeft(1000, 1_000_000, 10_000_000));
        assertEquals(8, e.secondsLeft(2000, 2_000_000, 10_000_000));
    }

    @Test public void noEstimateWithoutProgress() {
        Eta e = new Eta();
        e.secondsLeft(0, 0, 1000);
        assertEquals(-1, e.secondsLeft(1000, 0, 1000));
    }

    @Test public void formatting() {
        assertEquals("42 s", Eta.format(42));
        assertEquals("3 min", Eta.format(121));
        assertEquals("1 h 05 min", Eta.format(3900));
    }
}
