package com.serienstream.app;

import java.io.BufferedInputStream;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayDeque;

/**
 * Reads H.264 pictures and AAC frames, in stored order, out of what HLS delivers: a transport stream
 * or fragmented MP4. For Android 2.3 - 4.4, which have no MediaExtractor that could. No Android classes.
 */
abstract class SampleReader implements Closeable {

    static final class Sample {
        boolean video, sync;
        long pts, dts; // 90 kHz
        byte[] data;   // video: NAL units with 4 byte lengths; audio: one raw AAC frame
    }

    static final int[] RATES = {96000, 88200, 64000, 48000, 44100, 32000, 24000, 22050, 16000, 12000, 11025, 8000, 7350};

    final InputStream in;
    final ArrayDeque<Sample> ready = new ArrayDeque<>();
    boolean ended;

    // known once the first sample of the kind was read
    byte[] sps, pps;
    int audioObjectType, audioRateIndex, audioChannels, audioRate;

    SampleReader(InputStream in) { this.in = in; }

    /** The right reader for this data; it closes in when it is closed. */
    static SampleReader open(InputStream in) throws IOException {
        BufferedInputStream b = new BufferedInputStream(in, 188 * 1024);
        b.mark(16);
        int first = b.read();
        b.reset();
        return first == 0x47 ? new TsReader(b) : new Fmp4Reader(b);
    }

    /** Reads on; adds to ready, or sets ended. */
    abstract void more() throws IOException;

    /** The next sample without taking it, null at the end. */
    final Sample peek() throws IOException {
        while (ready.isEmpty() && !ended) more();
        return ready.peek();
    }

    final Sample next() throws IOException {
        peek();
        return ready.poll();
    }

    final void setAudioRate(int index) throws IOException {
        if (index >= RATES.length) throw new IOException("unusual AAC sound is not supported here");
        audioRateIndex = index;
        audioRate = RATES[index];
    }

    @Override public final void close() throws IOException { in.close(); }
}
