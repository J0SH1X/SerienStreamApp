package com.serienstream.app;

import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Fragmented MP4 (CMAF): an init segment followed by media segments. No Android classes. */
final class Fmp4Reader extends SampleReader {

    private static final class Track {
        boolean video;
        int timescale, lengthSize = 4;
        int duration, size, flags; // defaults from trex
        long shift;                // edit list: media time that is shown at 0
        long next;                 // decode time, should a fragment not state it
        long reorder = -1;         // keeps decode times before display times if offsets are negative
    }

    private static final class Entry {
        Track track;
        long offset, dts, pts;
        int size;
        boolean sync;
    }

    private final Map<Integer, Track> tracks = new HashMap<>();
    private final List<Entry> fragment = new ArrayList<>();
    private long pos;

    Fmp4Reader(InputStream in) { super(in); }

    @Override
    void more() throws IOException {
        byte[] head = new byte[8];
        int n = in.read(head);
        if (n < 0) { ended = true; return; }
        fill(head, n);
        long start = pos, size = int32(head, 0) & 0xffffffffL, skip = 8;
        String type = name(head, 4);
        if (size == 1) {
            byte[] large = new byte[8];
            fill(large, 0);
            size = int64(large, 0);
            skip = 16;
        }
        if (size < skip || size - skip > 256 << 20) throw new IOException("not a fragmented MP4 (" + type + ")");
        byte[] body = null;
        int length = (int) (size - skip);
        if (type.equals("moov") || type.equals("moof") || (type.equals("mdat") && !fragment.isEmpty())) {
            body = new byte[length];
            fill(body, 0);
        } else for (int left = length; left > 0; ) {
            long s = in.skip(left);
            if (s <= 0) {
                if (in.read() < 0) throw new EOFException("cut off " + type);
                s = 1;
            }
            left -= s;
        }
        pos = start + size;
        if (type.equals("moov")) moov(body);
        else if (type.equals("moof")) moof(body, start);
        else if (type.equals("mdat") && body != null) samples(body, start + skip);
    }

    private void fill(byte[] b, int at) throws IOException {
        while (at < b.length) {
            int n = in.read(b, at, b.length - at);
            if (n < 0) throw new EOFException("cut off segment");
            at += n;
        }
    }

    // ---- structure ----

    private static int int32(byte[] b, int i) { return b[i] << 24 | (b[i + 1] & 0xff) << 16 | (b[i + 2] & 0xff) << 8 | b[i + 3] & 0xff; }
    private static long int64(byte[] b, int i) { return (long) int32(b, i) << 32 | int32(b, i + 4) & 0xffffffffL; }
    private static int int16(byte[] b, int i) { return (b[i] & 0xff) << 8 | b[i + 1] & 0xff; }
    private static String name(byte[] b, int i) {
        return "" + (char) (b[i] & 0xff) + (char) (b[i + 1] & 0xff) + (char) (b[i + 2] & 0xff) + (char) (b[i + 3] & 0xff);
    }

    /** {start, end} of the contents of each box of this type between from and to. */
    private static List<int[]> boxes(byte[] b, int from, int to, String type) throws IOException {
        List<int[]> out = new ArrayList<>();
        while (from + 8 <= to) {
            int size = int32(b, from);
            if (size < 8 || size > to - from) throw new IOException("broken MP4 structure");
            if (name(b, from + 4).equals(type)) out.add(new int[]{from + 8, from + size});
            from += size;
        }
        return out;
    }

    /** The first box at this path, or null. */
    private static int[] find(byte[] b, int from, int to, String... path) throws IOException {
        int[] at = {from, to};
        for (String p : path) {
            List<int[]> l = boxes(b, at[0], at[1], p);
            if (l.isEmpty()) return null;
            at = l.get(0);
        }
        return at;
    }

    private void moov(byte[] b) throws IOException {
        tracks.clear(); // an init segment may be repeated
        try {
            for (int[] t : boxes(b, 0, b.length, "trak")) {
                int[] tkhd = find(b, t[0], t[1], "tkhd"), mdhd = find(b, t[0], t[1], "mdia", "mdhd"),
                        hdlr = find(b, t[0], t[1], "mdia", "hdlr"), stsd = find(b, t[0], t[1], "mdia", "minf", "stbl", "stsd"),
                        elst = find(b, t[0], t[1], "edts", "elst");
                if (tkhd == null || mdhd == null || hdlr == null || stsd == null) continue;
                String kind = name(b, hdlr[0] + 8);
                if (!kind.equals("vide") && !kind.equals("soun")) continue;
                Track k = new Track();
                k.video = kind.equals("vide");
                k.timescale = int32(b, mdhd[0] + (b[mdhd[0]] == 1 ? 20 : 12));
                if (k.timescale <= 0) throw new IOException("broken MP4 structure");
                for (int i = 0, at = elst == null ? 0 : elst[0] + 8, n = elst == null ? 0 : int32(b, elst[0] + 4); i < n; i++) {
                    boolean large = b[elst[0]] == 1;
                    long media = large ? int64(b, at + 8) : int32(b, at + 4);
                    if (media >= 0) { k.shift = media; break; } // negative: an empty edit
                    at += large ? 20 : 12;
                }
                if (k.video) video(b, stsd, k); else audio(b, stsd);
                tracks.put(int32(b, tkhd[0] + (b[tkhd[0]] == 1 ? 20 : 12)), k);
            }
            int[] mvex = find(b, 0, b.length, "mvex");
            if (mvex != null) for (int[] x : boxes(b, mvex[0], mvex[1], "trex")) {
                Track k = tracks.get(int32(b, x[0] + 4));
                if (k == null) continue;
                k.duration = int32(b, x[0] + 12);
                k.size = int32(b, x[0] + 16);
                k.flags = int32(b, x[0] + 20);
            }
        } catch (ArrayIndexOutOfBoundsException e) {
            throw new IOException("broken MP4 structure");
        }
    }

    private void video(byte[] b, int[] stsd, Track k) throws IOException {
        String codec = name(b, stsd[0] + 12);
        int end = stsd[0] + 8 + int32(b, stsd[0] + 8);
        if (!codec.equals("avc1") && !codec.equals("avc3")) throw new IOException(codec + " video is not supported here");
        int[] c = find(b, stsd[0] + 8 + 86, end, "avcC");
        if (c == null) throw new IOException("no H.264 configuration");
        k.lengthSize = (b[c[0] + 4] & 3) + 1;
        int at = c[0] + 6;
        for (int i = b[c[0] + 5] & 0x1f; i > 0; i--) {
            int n = int16(b, at);
            if (sps == null) sps = copy(b, at + 2, n);
            at += 2 + n;
        }
        for (int i = b[at++] & 0xff; i > 0; i--) {
            int n = int16(b, at);
            if (pps == null) pps = copy(b, at + 2, n);
            at += 2 + n;
        }
    }

    private void audio(byte[] b, int[] stsd) throws IOException {
        String codec = name(b, stsd[0] + 12);
        int end = stsd[0] + 8 + int32(b, stsd[0] + 8);
        int[] e = codec.equals("mp4a") ? find(b, stsd[0] + 8 + 36, end, "esds") : null;
        if (e == null) throw new IOException(codec + " sound is not supported here");
        int at = e[0] + 4;
        while (at < e[1]) { // descriptors: ES (3) and decoder configuration (4) contain the AAC one (5)
            int tag = b[at++], size = 0, part;
            do {
                part = b[at++];
                size = size << 7 | part & 0x7f;
            } while ((part & 0x80) != 0);
            if (tag == 3) {
                int flags = b[at + 2];
                at += 3;
                if ((flags & 0x80) != 0) at += 2;
                if ((flags & 0x40) != 0) at += 1 + (b[at] & 0xff);
                if ((flags & 0x20) != 0) at += 2;
            } else if (tag == 4) {
                if (b[at] != 0x40) throw new IOException("only AAC sound is supported here");
                at += 13;
            } else if (tag == 5) {
                int config = int16(b, at);
                int type = config >> 11, rate = config >> 7 & 15, channels = config >> 3 & 15;
                // HE-AAC: the plain AAC core is type 2 at the stated rate, decoders find the rest themselves
                audioObjectType = type == 5 || type == 29 ? 2 : type;
                audioChannels = channels;
                if (audioObjectType < 1 || audioObjectType > 4) throw new IOException("unusual AAC sound is not supported here");
                setAudioRate(rate);
                return;
            } else at += size;
        }
        throw new IOException("no AAC configuration");
    }

    private void moof(byte[] b, long moofStart) throws IOException {
        fragment.clear();
        try {
            for (int[] t : boxes(b, 0, b.length, "traf")) {
                int[] h = find(b, t[0], t[1], "tfhd"), d = find(b, t[0], t[1], "tfdt");
                if (h == null) continue;
                Track k = tracks.get(int32(b, h[0] + 4));
                if (k == null) continue;
                int f = int32(b, h[0]) & 0xffffff, at = h[0] + 8;
                long base = moofStart;
                int duration = k.duration, size = k.size, flags = k.flags;
                if ((f & 1) != 0) { base = int64(b, at); at += 8; }
                if ((f & 2) != 0) at += 4;
                if ((f & 8) != 0) { duration = int32(b, at); at += 4; }
                if ((f & 0x10) != 0) { size = int32(b, at); at += 4; }
                if ((f & 0x20) != 0) flags = int32(b, at);
                if (d != null) k.next = b[d[0]] == 1 ? int64(b, d[0] + 4) : int32(b, d[0] + 4) & 0xffffffffL;
                long offset = base;
                for (int[] r : boxes(b, t[0], t[1], "trun")) offset = trun(b, r[0], k, base, offset, duration, size, flags);
            }
        } catch (ArrayIndexOutOfBoundsException e) {
            throw new IOException("broken MP4 fragment");
        }
    }

    private long trun(byte[] b, int at, Track k, long base, long offset, int duration, int size, int flags) {
        int f = int32(b, at) & 0xffffff, n = int32(b, at + 4), first = flags;
        at += 8;
        if ((f & 1) != 0) { offset = base + int32(b, at); at += 4; }
        if ((f & 4) != 0) { first = int32(b, at); at += 4; }
        int width = 4 * Integer.bitCount(f & 0xf00);
        if (k.reorder < 0) {
            k.reorder = 0;
            if ((f & 0x800) != 0) for (int i = 1; i <= n; i++) k.reorder = Math.max(k.reorder, -(long) int32(b, at + width * i - 4));
        }
        for (int i = 0; i < n; i++) {
            int d = duration, s = size, g = i == 0 ? first : flags, shift = 0;
            if ((f & 0x100) != 0) { d = int32(b, at); at += 4; }
            if ((f & 0x200) != 0) { s = int32(b, at); at += 4; }
            if ((f & 0x400) != 0) { g = int32(b, at); at += 4; }
            if ((f & 0x800) != 0) { shift = int32(b, at); at += 4; }
            Entry e = new Entry();
            e.track = k;
            e.offset = offset;
            e.size = s;
            e.sync = !k.video || (g & 0x10000) == 0;
            e.pts = (k.next + shift - k.shift) * 90000 / k.timescale;
            e.dts = Math.min(e.pts, (k.next - k.reorder - k.shift) * 90000 / k.timescale);
            fragment.add(e);
            k.next += d;
            offset += s;
        }
        return offset;
    }

    private void samples(byte[] data, long start) throws IOException {
        List<Entry> later = new ArrayList<>();
        List<Sample> out = new ArrayList<>();
        for (Entry e : fragment) {
            long at = e.offset - start;
            if (at < 0 || at >= data.length) { later.add(e); continue; } // in another mdat
            if (at + e.size > data.length) throw new IOException("broken MP4 fragment");
            Sample s = new Sample();
            s.video = e.track.video;
            s.sync = e.sync;
            s.pts = e.pts;
            s.dts = e.dts;
            s.data = s.video && e.track.lengthSize != 4 ? lengths(data, (int) at, e.size, e.track.lengthSize) : copy(data, (int) at, e.size);
            out.add(s);
        }
        fragment.clear();
        fragment.addAll(later);
        java.util.Collections.sort(out, (a, b) -> Long.compare(a.dts, b.dts)); // stable: one track keeps its order
        ready.addAll(out);
    }

    /** NAL units with 1 or 2 byte lengths to 4 byte ones. */
    private static byte[] lengths(byte[] d, int at, int size, int lengthSize) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream(size + 32);
        int end = at + size;
        while (at + lengthSize <= end) {
            int n = 0;
            for (int i = 0; i < lengthSize; i++) n = n << 8 | d[at++] & 0xff;
            if (n < 0 || at + n > end) throw new IOException("broken H.264 sample");
            out.write(n >>> 24); out.write(n >>> 16); out.write(n >>> 8); out.write(n);
            out.write(d, at, n);
            at += n;
        }
        return out.toByteArray();
    }

    private static byte[] copy(byte[] d, int at, int n) {
        byte[] r = new byte[n];
        System.arraycopy(d, at, r, 0, n);
        return r;
    }
}
