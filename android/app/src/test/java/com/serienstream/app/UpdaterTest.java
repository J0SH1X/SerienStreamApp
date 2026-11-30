package com.serienstream.app;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class UpdaterTest {
    @Test public void comparesVersionsNumerically() {
        assertTrue(Updater.isNewer("1.3.0", "1.2.9"));
        assertTrue(Updater.isNewer("1.10.0", "1.9.2"));
        assertTrue(Updater.isNewer("v2", "1.99"));
        assertTrue(Updater.isNewer("1.2.1", "1.2"));
        assertFalse(Updater.isNewer("1.2", "1.2.0"));
        assertFalse(Updater.isNewer("1.2.3", "1.2.3"));
        assertFalse(Updater.isNewer("1.2.3", "1.3.0"));
        assertFalse(Updater.isNewer("1.3.0-beta", "1.3.0"));
        assertFalse(Updater.isNewer("garbage", "1.0"));
    }
}
