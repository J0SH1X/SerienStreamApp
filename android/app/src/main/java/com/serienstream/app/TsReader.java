package com.serienstream.app;

import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;

/** An MPEG transport stream. No Android classes. */
final class TsReader extends SampleReader {

    private static final class Pes {
        final ByteArrayOutputStream buf = new ByteArrayOutputStream(64 * 1024);
        long pts = -1, dts = -1;
        boolean open;
    }

    private final byte[] packet = new byte[188];
    private final Pes videoPes = new Pes(), audioPes = new Pes();
    private int pmtPid = -1, videoPid = -1, audioPid = -1;
    private long lastRaw = -1, wraps;
    private byte[] adtsRest = new byte[0];

    TsReader(InputStream in) { super(in); }

    @Override
    void more() throws IOException {
        int got = 0;
        while (got < 188) {
            int n = in.read(packet, got, 188 - got);
            if (n < 0) {
                ended = true;
                finishVideo();
                finishAudio();
                return; // a cut off last packet is dropped
            }
            got += n;
            // segments may be glued together with junk in between: find the next packet start
            if (got == 188 && packet[0] != 0x47) {
                int s = 1;
                while (s < 188 && packet[s] != 0x47) s++;
                System.arraycopy(packet, s, packet, 0, 188 - s);
                got = 188 - s;
            }
        }
        int pid = (packet[1] & 0x1f) << 8 | packet[2] & 0xff;
        boolean start = (packet[1] & 0x40) != 0;
        if ((packet[3] & 0x10) == 0) return; // no payload
        int p = 4;
        if ((packet[3] & 0x20) != 0) p += 1 + (packet[4] & 0xff);
        if (p >= 188) return;
        if (pid == 0 && start) readPat(p);
        else if (pid == pmtPid && start) readPmt(p);
        else if (pid == videoPid) feed(videoPes, p, start, true);
        else if (pid == audioPid) feed(audioPes, p, start, false);
    }

    private void readPat(int p) {
        p += 1 + (packet[p] & 0xff);
        if (p + 12 > 188) return;
        int end = Math.min(188, p + 3 + sectionLength(p) - 4);
        for (int i = p + 8; i + 4 <= end; i += 4) {
            int program = (packet[i] & 0xff) << 8 | packet[i + 1] & 0xff;
            if (program != 0) {
                pmtPid = (packet[i + 2] & 0x1f) << 8 | packet[i + 3] & 0xff;
                return;
            }
        }
    }

    private int sectionLength(int p) { return (packet[p + 1] & 0x0f) << 8 | packet[p + 2] & 0xff; }

    private void readPmt(int p) throws IOException {
        p += 1 + (packet[p] & 0xff);
        if (p + 12 > 188) return;
        int end = Math.min(188, p + 3 + sectionLength(p) - 4);
        int i = p + 12 + ((packet[p + 10] & 0x0f) << 8 | packet[p + 11] & 0xff);
        for (; i + 5 <= end; i += 5 + ((packet[i + 3] & 0x0f) << 8 | packet[i + 4] & 0xff)) {
            int type = packet[i] & 0xff, pid = (packet[i + 1] & 0x1f) << 8 | packet[i + 2] & 0xff;
            if (type == 0x1b && videoPid < 0) videoPid = pid;
            else if (type == 0x0f && audioPid < 0) audioPid = pid;
            else if ((type == 3 || type == 4 || type == 0x81) && audioPid < 0) throw new IOException("only AAC sound is supported here");
            else if (type == 0x24 && videoPid < 0) throw new IOException("HEVC video is not supported here");
        }
    }

    private void feed(Pes pes, int p, boolean start, boolean video) throws IOException {
        if (start && p + 9 <= 188 && packet[p] == 0 && packet[p + 1] == 0 && packet[p + 2] == 1) {
            int flags = packet[p + 7] & 0xff, body = p + 9 + (packet[p + 8] & 0xff);
            if ((flags & 0x80) != 0) { // without a timestamp it continues the previous picture
                if (video) finishVideo(); else finishAudio();
                pes.open = true;
                pes.pts = unwrap(time(p + 9));
                pes.dts = (flags & 0x40) != 0 ? unwrap(time(p + 14)) : pes.pts;
            }
            p = body;
        }
        if (pes.open && p < 188) pes.buf.write(packet, p, 188 - p);
    }

    private long time(int p) {
        return (packet[p] & 0x0eL) << 29 | (packet[p + 1] & 0xffL) << 22 | (packet[p + 2] & 0xfeL) << 14
                | (packet[p + 3] & 0xffL) << 7 | (packet[p + 4] & 0xffL) >> 1;
    }

    /** The 33 bit clock starts over after 26.5 hours, and some streams begin shortly before that. */
    private long unwrap(long t) {
        if (lastRaw >= 0) {
            if (t - lastRaw < -(1L << 32)) wraps++;
            else if (t - lastRaw > 1L << 32) wraps--;
        }
        lastRaw = t;
        return t + (wraps << 33);
    }

    private void finishVideo() {
        if (!videoPes.open) return;
        byte[] d = videoPes.buf.toByteArray();
        videoPes.buf.reset();
        videoPes.open = false;
        ByteArrayOutputStream out = new ByteArrayOutputStream(d.length + 16);
        boolean sync = false, picture = false;
        int i = startCode(d, 0);
        while (i < d.length) {
            int from = i + 3, to = startCode(d, from), end = to;
            while (end > from && d[end - 1] == 0) end--; // zeros belong to the next start code
            if (end > from) {
                int type = d[from] & 0x1f;
                if (type == 7) { if (sps == null) sps = copy(d, from, end); }
                else if (type == 8) { if (pps == null) pps = copy(d, from, end); }
                else if (type != 9 && type != 12) { // access unit delimiters and filler are of no use in MP4
                    int n = end - from;
                    out.write(n >>> 24); out.write(n >>> 16); out.write(n >>> 8); out.write(n);
                    out.write(d, from, n);
                    if (type == 5) sync = true;
                    if (type >= 1 && type <= 5) picture = true;
                }
            }
            i = to;
        }
        if (!picture || sps == null || pps == null) return; // nothing a decoder could start with yet
        Sample s = new Sample();
        s.video = true;
        s.sync = sync;
        s.pts = videoPes.pts;
        s.dts = videoPes.dts;
        s.data = out.toByteArray();
        ready.add(s);
    }

    private static int startCode(byte[] d, int i) {
        for (; i + 3 <= d.length; i++) if (d[i] == 0 && d[i + 1] == 0 && d[i + 2] == 1) return i;
        return d.length;
    }

    private static byte[] copy(byte[] d, int from, int to) {
        byte[] r = new byte[to - from];
        System.arraycopy(d, from, r, 0, r.length);
        return r;
    }

    private void finishAudio() throws IOException {
        if (!audioPes.open) return;
        byte[] add = audioPes.buf.toByteArray();
        audioPes.buf.reset();
        audioPes.open = false;
        int carried = adtsRest.length; // the start of a frame that continues in this packet
        byte[] d = new byte[carried + add.length];
        System.arraycopy(adtsRest, 0, d, 0, carried);
        System.arraycopy(add, 0, d, carried, add.length);

        long pts = audioPes.pts;
        // the timestamp is that of the first frame that starts in this packet
        if (carried > 0 && audioRate > 0) pts -= 1024L * 90000 / audioRate;
        int i = 0;
        while (i + 7 <= d.length) {
            if ((d[i] & 0xff) != 0xff || (d[i + 1] & 0xf6) != 0xf0) { i++; continue; }
            int rate = d[i + 2] >> 2 & 0x0f;
            int len = (d[i + 3] & 3) << 11 | (d[i + 4] & 0xff) << 3 | (d[i + 5] & 0xff) >> 5;
            int header = (d[i + 1] & 1) != 0 ? 7 : 9;
            if (rate >= RATES.length || len <= header) { i++; continue; }
            if (i + len > d.length) break;
            if (audioRate == 0) {
                audioObjectType = (d[i + 2] >> 6 & 3) + 1;
                setAudioRate(rate);
                audioChannels = (d[i + 2] & 1) << 2 | d[i + 3] >> 6 & 3;
            }
            Sample s = new Sample();
            s.sync = true;
            s.pts = s.dts = pts;
            s.data = copy(d, i + header, i + len);
            ready.add(s);
            pts += 1024L * 90000 / audioRate;
            i += len;
        }
        adtsRest = copy(d, Math.min(i, d.length), d.length);
        if (adtsRest.length > 16 * 1024) throw new EOFException("no AAC frames in the audio stream");
    }
}
