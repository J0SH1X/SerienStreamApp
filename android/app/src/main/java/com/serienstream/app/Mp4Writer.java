package com.serienstream.app;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.util.Arrays;

/**
 * Turns what HLS delivers (H.264 + AAC in transport streams or fragmented MP4, together or in two
 * files) into one plain MP4, without re-encoding. Android has had a muxer of its own only since 4.3, and one that gets B-frames
 * right since 7.0; before that this is also what makes a download seekable. No Android classes.
 */
final class Mp4Writer {
    private Mp4Writer() {}

    static void remux(File out, File... sources) throws IOException {
        SampleReader[] in = new SampleReader[sources.length];
        boolean ok = false;
        try {
            for (int i = 0; i < in.length; i++)
                in[i] = SampleReader.open(new FileInputStream(sources[i]));
            write(out, in);
            ok = true;
        } finally {
            for (SampleReader d : in) if (d != null) d.close();
            if (!ok) out.delete();
        }
    }

    /** Whether an MP4 file is in fragments, which Android plays only since 4.3. */
    static boolean isFragmented(File file) throws IOException {
        RandomAccessFile f = new RandomAccessFile(file, "r");
        try {
            for (long at = 0; at + 16 <= f.length(); ) {
                f.seek(at);
                long size = f.readInt() & 0xffffffffL;
                int type = f.readInt();
                if (type == 0x6d6f6f66) return true; // moof
                if (size == 1) size = f.readLong();
                if (size < 8) return false;
                at += size;
            }
            return false;
        } finally {
            f.close();
        }
    }

    private static void write(File out, SampleReader[] in) throws IOException {
        Track video = new Track(), audio = new Track();
        SampleReader videoIn = null, audioIn = null;
        RandomAccessFile f = new RandomAccessFile(out, "rw");
        try {
            f.setLength(0);
            f.write(box("ftyp", ascii("isom"), int32(512), ascii("isomiso2avc1mp41")));
            long mdat = f.getFilePointer();
            f.write(cat(int32(1), ascii("mdat"), int64(0))); // the size is filled in at the end
            long pos = f.getFilePointer();
            ByteArrayOutputStream buf = new ByteArrayOutputStream(1 << 20);

            while (true) {
                if (Thread.currentThread().isInterrupted()) throw new IOException("cancelled");
                SampleReader pick = null; // the source that is further behind goes next
                for (SampleReader d : in) {
                    if (d.peek() != null && (pick == null || d.peek().dts < pick.peek().dts)) pick = d;
                }
                if (pick == null) break;
                SampleReader.Sample s = pick.next();
                if (s.video) {
                    if (videoIn == null) videoIn = pick;
                    if (videoIn != pick) continue;
                    if (video.count == 0 && !s.sync) continue; // a decoder cannot start here
                    video.add(pos, s.data.length, s.dts, (int) Math.max(0, s.pts - s.dts), s.sync);
                } else {
                    if (audioIn == null) audioIn = pick;
                    if (audioIn != pick) continue;
                    audio.add(pos, s.data.length, s.dts * pick.audioRate / 90000, 0, true);
                }
                buf.write(s.data);
                pos += s.data.length;
                if (buf.size() >= 1 << 20) { buf.writeTo(new Raf(f)); buf.reset(); }
            }
            buf.writeTo(new Raf(f));
            if (video.count == 0) throw new IOException("no H.264 video in the downloaded stream");

            f.seek(mdat + 8);
            f.write(int64(pos - mdat));
            f.seek(pos);

            // both tracks count from the earlier of their first samples, so they stay in sync
            long start = video.time[0];
            if (audio.count > 0) start = Math.min(start, audio.time[0] * 90000 / audioIn.audioRate);
            video.close(start, 1);
            byte[] videoTrak = trak(1, video, 90000, videoIn, true), audioTrak = new byte[0];
            long ms = video.duration / 90;
            if (audio.count > 0) {
                audio.close(start * audioIn.audioRate / 90000, 1024);
                audioTrak = trak(2, audio, audioIn.audioRate, audioIn, false);
                ms = Math.max(ms, audio.duration * 1000 / audioIn.audioRate);
            }
            f.write(box("moov", full("mvhd", 0, int32(0), int32(0), int32(1000), int32((int) ms), int32(0x10000),
                    int16(0x100), new byte[10], MATRIX, new byte[24], int32(3)), videoTrak, audioTrak));
        } finally {
            f.close();
        }
    }

    private static final class Raf extends java.io.OutputStream {
        private final RandomAccessFile f;
        Raf(RandomAccessFile f) { this.f = f; }
        @Override public void write(int b) throws IOException { f.write(b); }
        @Override public void write(byte[] b, int off, int len) throws IOException { f.write(b, off, len); }
    }

    /** Sample table of one track. */
    private static final class Track {
        int count;
        long[] offset = new long[4096], time = new long[4096];
        int[] size = new int[4096], shift = new int[4096], delta;
        boolean[] sync = new boolean[4096];
        long duration;

        void add(long pos, int bytes, long at, int ctsShift, boolean key) {
            if (count == size.length) {
                int n = count * 2;
                offset = Arrays.copyOf(offset, n);
                time = Arrays.copyOf(time, n);
                size = Arrays.copyOf(size, n);
                shift = Arrays.copyOf(shift, n);
                sync = Arrays.copyOf(sync, n);
            }
            offset[count] = pos;
            size[count] = bytes;
            time[count] = at;
            shift[count] = ctsShift;
            sync[count++] = key;
        }

        /** Turns times into durations. frame: 1024 for audio, whose timestamps jitter by rounding. */
        void close(long start, int frame) {
            long at = start; // the first sample is stretched to cover a later start
            delta = new int[count];
            long t = time[0];
            for (int i = 0; i < count; i++) {
                long next;
                if (i + 1 == count) next = t + (frame > 1 ? frame : i > 0 ? delta[i - 1] : 3600);
                else if (frame > 1) {
                    next = t + frame;
                    // follow the stream's clock again after a real gap, not for every rounding error
                    if (time[i + 1] - next > 4 * frame) next = time[i + 1];
                } else next = Math.max(t + 1, time[i + 1]);
                delta[i] = (int) (next - at);
                at = t = next;
            }
            duration = at - start;
        }
    }

    // ---- boxes ----

    private static final byte[] MATRIX = cat(int32(0x10000), new byte[12], int32(0x10000), new byte[12], int32(0x40000000));

    private static byte[] trak(int id, Track t, int timescale, SampleReader in, boolean video) throws IOException {
        int[] size = video ? dimensions(in.sps) : new int[2];
        int ms = (int) (t.duration * 1000 / timescale);
        byte[] entry = video ? avc1(in, size) : mp4a(in);
        return box("trak",
                full("tkhd", 3, int32(0), int32(0), int32(id), int32(0), int32(ms), new byte[8], int16(0), int16(0),
                        int16(video ? 0 : 0x100), int16(0), MATRIX, int32(size[0] << 16), int32(size[1] << 16)),
                box("mdia",
                        full("mdhd", 0, int32(0), int32(0), int32(timescale), int32((int) t.duration), int16(0x55c4), int16(0)),
                        full("hdlr", 0, int32(0), ascii(video ? "vide" : "soun"), new byte[12], ascii(video ? "Video\0" : "Sound\0")),
                        box("minf",
                                video ? full("vmhd", 1, new byte[8]) : full("smhd", 0, new byte[4]),
                                box("dinf", full("dref", 0, int32(1), full("url ", 1))),
                                box("stbl", full("stsd", 0, int32(1), entry), runs("stts", t.delta, t.count),
                                        video ? runs("ctts", t.shift, t.count) : new byte[0],
                                        video ? stss(t) : new byte[0],
                                        full("stsc", 0, int32(1), int32(1), int32(1), int32(1)), // one sample per chunk
                                        stsz(t), chunks(t)))));
    }

    private static byte[] avc1(SampleReader in, int[] size) {
        byte[] avcC = box("avcC", new byte[]{1, in.sps[1], in.sps[2], in.sps[3], (byte) 0xff, (byte) 0xe1},
                int16(in.sps.length), in.sps, new byte[]{1}, int16(in.pps.length), in.pps);
        return box("avc1", new byte[6], int16(1), new byte[16], int16(size[0]), int16(size[1]),
                int32(0x480000), int32(0x480000), int32(0), int16(1), new byte[32], int16(24), int16(-1), avcC);
    }

    private static byte[] mp4a(SampleReader in) {
        int config = in.audioObjectType << 11 | in.audioRateIndex << 7 | in.audioChannels << 3;
        byte[] decoder = cat(new byte[]{0x40, 0x15, 0, 0, 0}, int32(0), int32(0), new byte[]{5, 2}, int16(config));
        byte[] es = cat(int16(0), new byte[]{0, 4, (byte) decoder.length}, decoder, new byte[]{6, 1, 2});
        return box("mp4a", new byte[6], int16(1), new byte[8], int16(Math.max(1, in.audioChannels)), int16(16), int32(0),
                int32(in.audioRate << 16), full("esds", 0, new byte[]{3, (byte) es.length}, es));
    }

    private static byte[] runs(String type, int[] v, int n) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        DataOutputStream d = new DataOutputStream(b);
        int entries = 0;
        for (int i = 0; i < n; ) {
            int j = i;
            while (j < n && v[j] == v[i]) j++;
            d.writeInt(j - i);
            d.writeInt(v[i]);
            entries++;
            i = j;
        }
        return full(type, 0, int32(entries), b.toByteArray());
    }

    private static byte[] stss(Track t) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        DataOutputStream d = new DataOutputStream(b);
        for (int i = 0; i < t.count; i++) if (t.sync[i]) d.writeInt(i + 1);
        return full("stss", 0, int32(b.size() / 4), b.toByteArray());
    }

    private static byte[] stsz(Track t) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream(4 * t.count);
        DataOutputStream d = new DataOutputStream(b);
        for (int i = 0; i < t.count; i++) d.writeInt(t.size[i]);
        return full("stsz", 0, int32(0), int32(t.count), b.toByteArray());
    }

    private static byte[] chunks(Track t) throws IOException {
        boolean big = t.offset[t.count - 1] > 0x7fffffffL;
        ByteArrayOutputStream b = new ByteArrayOutputStream(8 * t.count);
        DataOutputStream d = new DataOutputStream(b);
        for (int i = 0; i < t.count; i++) if (big) d.writeLong(t.offset[i]); else d.writeInt((int) t.offset[i]);
        return full(big ? "co64" : "stco", 0, int32(t.count), b.toByteArray());
    }

    /** {width, height} from a sequence parameter set. */
    static int[] dimensions(byte[] sps) {
        Bits b = new Bits(sps);
        int profile = b.read(8);
        b.read(16);
        b.ue();
        int chroma = 1;
        if (profile == 100 || profile == 110 || profile == 122 || profile == 244 || profile == 44
                || profile == 83 || profile == 86 || profile == 118 || profile == 128) {
            chroma = b.ue();
            if (chroma == 3) b.read(1);
            b.ue();
            b.ue();
            b.read(1);
            if (b.read(1) == 1) {
                for (int i = 0; i < (chroma == 3 ? 12 : 8); i++) {
                    if (b.read(1) == 0) continue;
                    int last = 8, next = 8;
                    for (int j = 0; j < (i < 6 ? 16 : 64); j++) {
                        if (next != 0) next = (last + b.se() + 256) % 256;
                        if (next != 0) last = next;
                    }
                }
            }
        }
        b.ue();
        int poc = b.ue();
        if (poc == 0) b.ue();
        else if (poc == 1) {
            b.read(1);
            b.se();
            b.se();
            for (int i = b.ue(); i > 0; i--) b.se();
        }
        b.ue();
        b.read(1);
        int w = (b.ue() + 1) * 16, h = (b.ue() + 1) * 16;
        int frames = b.read(1); // 0: the height is in fields
        h *= 2 - frames;
        if (frames == 0) b.read(1);
        b.read(1);
        if (b.read(1) == 1) {
            int cx = chroma == 1 || chroma == 2 ? 2 : 1, cy = (chroma == 1 ? 2 : 1) * (2 - frames);
            w -= cx * (b.ue() + b.ue());
            h -= cy * (b.ue() + b.ue());
        }
        return new int[]{w, h};
    }

    /** Bit reader over a NAL unit, past its header byte and without the emulation prevention bytes. */
    private static final class Bits {
        private final byte[] d;
        private int pos;

        Bits(byte[] nal) {
            ByteArrayOutputStream o = new ByteArrayOutputStream();
            for (int i = 1; i < nal.length; i++) {
                if (i > 2 && nal[i] == 3 && nal[i - 1] == 0 && nal[i - 2] == 0) continue;
                o.write(nal[i]);
            }
            d = o.toByteArray();
        }

        int read(int n) {
            int v = 0;
            for (; n > 0; n--, pos++) v = v << 1 | (pos / 8 < d.length ? d[pos / 8] >> (7 - pos % 8) & 1 : 0);
            return v;
        }

        int ue() {
            int zeros = 0;
            while (zeros < 31 && read(1) == 0) zeros++;
            return (1 << zeros) - 1 + read(zeros);
        }

        int se() {
            int v = ue();
            return (v & 1) == 1 ? (v + 1) / 2 : -(v / 2);
        }
    }

    private static byte[] box(String type, byte[]... parts) {
        byte[] body = cat(parts);
        return cat(int32(body.length + 8), ascii(type), body);
    }

    private static byte[] full(String type, int flags, byte[]... parts) { return box(type, int32(flags), cat(parts)); }

    private static byte[] ascii(String s) {
        byte[] b = new byte[s.length()];
        for (int i = 0; i < b.length; i++) b[i] = (byte) s.charAt(i);
        return b;
    }

    private static byte[] int16(int v) { return new byte[]{(byte) (v >> 8), (byte) v}; }
    private static byte[] int32(int v) { return new byte[]{(byte) (v >> 24), (byte) (v >> 16), (byte) (v >> 8), (byte) v}; }
    private static byte[] int64(long v) { return cat(int32((int) (v >> 32)), int32((int) v)); }

    private static byte[] cat(byte[]... parts) {
        int n = 0;
        for (byte[] p : parts) n += p.length;
        byte[] out = new byte[n];
        n = 0;
        for (byte[] p : parts) {
            System.arraycopy(p, 0, out, n, p.length);
            n += p.length;
        }
        return out;
    }
}
