package com.serienstream.app;

import java.io.ByteArrayOutputStream;
import java.io.IOException;

/**
 * Writes one HLS segment as a transport stream with picture and sound, the only kind the players of
 * Android 3.0 - 4.4 know. The timestamps stay those of the sources. No Android classes.
 */
final class TsWriter {
    private static final int PMT = 0x1000, VIDEO = 0x100, AUDIO = 0x101, SIZE = 188;
    /** Edit lists can move the first pictures before zero; the same for all segments, so it does no harm. */
    private static final long START = 10 * 90000;

    private final ByteArrayOutputStream out = new ByteArrayOutputStream(1 << 20);
    private final int[] counter = new int[2]; // continuity of video and audio packets

    /** sources: one with both, or the picture first and then the sound (which may be null: silence). */
    static byte[] segment(SampleReader... sources) throws IOException { return new TsWriter().write(sources); }

    private byte[] write(SampleReader[] in) throws IOException {
        table(0, new byte[]{0x00, (byte) 0xb0, 13, 0, 1, (byte) 0xc1, 0, 0, 0, 1, (byte) (0xe0 | PMT >> 8), (byte) PMT});
        table(PMT, new byte[]{0x02, (byte) 0xb0, 23, 0, 1, (byte) 0xc1, 0, 0,
                (byte) (0xe0 | VIDEO >> 8), (byte) VIDEO, (byte) 0xf0, 0, // the clock is in the video packets
                0x1b, (byte) (0xe0 | VIDEO >> 8), (byte) VIDEO, (byte) 0xf0, 0,
                0x0f, (byte) (0xe0 | AUDIO >> 8), (byte) AUDIO, (byte) 0xf0, 0});
        // each stream's last one is held back, as it is written differently
        byte[][] held = new byte[2][];
        SampleReader.Sample[] last = new SampleReader.Sample[2];
        while (true) {
            SampleReader pick = null;
            for (SampleReader r : in) {
                if (r != null && r.peek() != null && (pick == null || r.peek().dts < pick.peek().dts)) pick = r;
            }
            if (pick == null) break;
            SampleReader.Sample s = pick.next();
            int k = s.video ? 0 : 1;
            if (held[k] != null) packets(k, held[k], last[k], false);
            held[k] = pes(s, pick);
            last[k] = s;
        }
        for (int k = 0; k < 2; k++) if (held[k] != null) packets(k, held[k], last[k], true);
        return out.toByteArray();
    }

    private static byte[] pes(SampleReader.Sample s, SampleReader r) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream(s.data.length + 256);
        byte[] adts = null;
        int length = 0; // allowed for video: unknown
        boolean both = s.video && s.dts != s.pts;
        if (!s.video) {
            int n = s.data.length + 7;
            adts = new byte[]{(byte) 0xff, (byte) 0xf1, (byte) (r.audioObjectType - 1 << 6 | r.audioRateIndex << 2 | r.audioChannels >> 2),
                    (byte) (r.audioChannels << 6 | n >> 11), (byte) (n >> 3), (byte) (n << 5 | 0x1f), (byte) 0xfc};
            length = n + 8;
        }
        b.write(new byte[]{0, 0, 1, (byte) (s.video ? 0xe0 : 0xc0), (byte) (length >> 8), (byte) length,
                (byte) 0x84, (byte) (both ? 0xc0 : 0x80), (byte) (both ? 10 : 5)});
        time(b, both ? 3 : 2, s.pts + START);
        if (both) time(b, 1, s.dts + START);
        if (!s.video) {
            b.write(adts);
            b.write(s.data);
            return b.toByteArray();
        }
        byte[] d = s.data;
        b.write(new byte[]{0, 0, 0, 1, 9, (byte) 0xf0}); // access unit delimiter
        if (s.sync && r.sps != null && r.pps != null) {
            nal(b, r.sps, 0, r.sps.length);
            nal(b, r.pps, 0, r.pps.length);
        }
        for (int i = 0; i + 4 <= d.length; ) {
            int n = (d[i] & 0xff) << 24 | (d[i + 1] & 0xff) << 16 | (d[i + 2] & 0xff) << 8 | d[i + 3] & 0xff;
            i += 4;
            if (n < 0 || n > d.length - i) throw new IOException("broken H.264 sample");
            if (n > 0 && (d[i] & 0x1f) != 9) nal(b, d, i, n);
            i += n;
        }
        return b.toByteArray();
    }

    private static void nal(ByteArrayOutputStream b, byte[] d, int at, int n) {
        b.write(0); b.write(0); b.write(0); b.write(1);
        b.write(d, at, n);
    }

    private static void time(ByteArrayOutputStream b, int mark, long t) {
        b.write(mark << 4 | (int) (t >> 29) & 0x0e | 1);
        b.write((int) (t >> 22));
        b.write((int) (t >> 14) | 1);
        b.write((int) (t >> 7));
        b.write((int) (t << 1) | 1);
    }

    /**
     * last: spread over as many packets as it takes for the counter to end a round. Every segment starts
     * at 0, so that way it goes on without a gap, whichever segment comes next.
     */
    private void packets(int stream, byte[] pes, SampleReader.Sample s, boolean last) {
        int pid = stream == 0 ? VIDEO : AUDIO;
        int clock = stream == 0 ? 8 : 0; // the first packet of a picture carries the time
        int count = (pes.length + clock + 183) / 184;
        if (last) while ((counter[stream] + count) % 16 != 0) count++;
        for (int i = 0, at = 0; i < count; i++) {
            int field = i == 0 ? clock : 0;
            int left = pes.length - at, n = Math.min(184 - field, left);
            int after = count - i - 1;
            if (left - n < after) n = left - after; // leave a byte for each packet to come
            field = 184 - n; // what is not payload is adaptation field
            byte[] p = new byte[SIZE];
            p[0] = 0x47;
            p[1] = (byte) ((i == 0 ? 0x40 : 0) | pid >> 8);
            p[2] = (byte) pid;
            p[3] = (byte) ((field > 0 ? 0x30 : 0x10) | counter[stream]++ & 15);
            if (field > 0) {
                p[4] = (byte) (field - 1);
                for (int j = 6; j < 4 + field; j++) p[j] = (byte) 0xff;
                if (i == 0 && clock > 0) {
                    long t = s.dts + START - 9000; // a little ahead of the picture
                    p[5] = (byte) (0x10 | (s.sync ? 0x40 : 0));
                    p[6] = (byte) (t >> 25);
                    p[7] = (byte) (t >> 17);
                    p[8] = (byte) (t >> 9);
                    p[9] = (byte) (t >> 1);
                    p[10] = (byte) ((t & 1) << 7 | 0x7e);
                    p[11] = 0;
                }
            }
            System.arraycopy(pes, at, p, 4 + field, n);
            at += n;
            out.write(p, 0, SIZE);
        }
    }

    private void table(int pid, byte[] section) {
        byte[] p = new byte[SIZE];
        java.util.Arrays.fill(p, (byte) 0xff);
        p[0] = 0x47;
        p[1] = (byte) (0x40 | pid >> 8);
        p[2] = (byte) pid;
        p[3] = 0x10;
        p[4] = 0; // the section starts right here
        System.arraycopy(section, 0, p, 5, section.length);
        int crc = crc(section);
        for (int i = 0; i < 4; i++) p[5 + section.length + i] = (byte) (crc >> (24 - 8 * i));
        out.write(p, 0, SIZE);
    }

    private static int crc(byte[] d) {
        int c = -1;
        for (byte b : d) {
            c ^= b << 24;
            for (int i = 0; i < 8; i++) c = c < 0 ? c << 1 ^ 0x04c11db7 : c << 1;
        }
        return c;
    }
}
