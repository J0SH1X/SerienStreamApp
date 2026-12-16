package com.serienstream.app;

import java.util.Locale;

/** Remaining time of a transfer, from a smoothed download speed. */
final class Eta {
    private long lastAt = -1, lastBytes;
    private double bytesPerMs;

    /** Seconds left, or -1 while there is nothing to base an estimate on. */
    long secondsLeft(long nowMs, long got, long total) {
        if (lastAt < 0) {
            lastAt = nowMs;
            lastBytes = got;
            return -1;
        }
        if (nowMs > lastAt) {
            double speed = Math.max(0, got - lastBytes) / (double) (nowMs - lastAt);
            bytesPerMs = bytesPerMs == 0 ? speed : 0.8 * bytesPerMs + 0.2 * speed;
            lastAt = nowMs;
            lastBytes = got;
        }
        if (bytesPerMs < 0.001 || total <= 0) return -1;
        return (long) Math.ceil(Math.max(0, total - got) / bytesPerMs / 1000);
    }

    static String format(long seconds) {
        if (seconds < 60) return seconds + " s";
        if (seconds < 3600) return (seconds + 59) / 60 + " min";
        return String.format(Locale.ROOT, "%d h %02d min", seconds / 3600, seconds % 3600 / 60);
    }
}
