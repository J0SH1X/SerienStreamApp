package com.serienstream.app;

import static org.junit.Assert.*;

import org.junit.Test;

public class ConverterTest {
    @Test public void halfOfTheSourceVideoBitrate() {
        // 40 min at 1.5 Mbit/s total -> 1.3 Mbit/s video
        assertEquals(650_000, Converter.targetBitrate(450_000_000L, 2_400_000L, 0.5));
    }

    @Test public void staysWatchable() {
        assertEquals(250_000, Converter.targetBitrate(50_000_000L, 2_400_000L, 0.35));
        assertEquals(900_000, Converter.targetBitrate(50_000_000L, 0, 0.5));
    }
}
