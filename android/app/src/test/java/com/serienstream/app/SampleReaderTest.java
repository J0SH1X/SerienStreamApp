package com.serienstream.app;

import static org.junit.Assert.*;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.RandomAccessFile;

import org.junit.Test;

/** video: 2 s of 64 x 50 H.264 with B-frames at 25 fps; audio: 2 s of 44.1 kHz stereo AAC; as .ts and fragmented .mp4. */
public class SampleReaderTest {
    private static byte[] resource(String name) throws IOException {
        try (InputStream in = SampleReaderTest.class.getResourceAsStream("/" + name)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] b = new byte[4096];
            for (int n; (n = in.read(b)) >= 0; ) out.write(b, 0, n);
            return out.toByteArray();
        }
    }

    private static File file(byte[] data) throws IOException {
        File f = File.createTempFile("stream", null);
        f.deleteOnExit();
        try (FileOutputStream o = new FileOutputStream(f)) { o.write(data); }
        return f;
    }

    private static int[] count(byte[] ts) throws IOException {
        SampleReader d = SampleReader.open(new ByteArrayInputStream(ts));
        int[] n = new int[3]; // pictures, key frames, sounds
        for (SampleReader.Sample s; (s = d.next()) != null; ) {
            if (!s.video) n[2]++;
            else { n[0]++; if (s.sync) n[1]++; }
        }
        return n;
    }

    @Test public void readsEveryPictureAndSound() throws Exception {
        assertArrayEquals(new int[]{50, 2, 0}, count(resource("video.ts")));
        int sounds = count(resource("audio.ts"))[2];
        assertTrue(String.valueOf(sounds), sounds >= 86 && sounds <= 88);
    }

    private static SampleReader open(String name) throws IOException {
        return SampleReader.open(new ByteArrayInputStream(resource(name)));
    }

    @Test public void fragmentedMp4IsTheSame() throws Exception {
        for (String kind : new String[]{"video", "audio"}) {
            SampleReader ts = open(kind + ".ts"), mp4 = open(kind + ".mp4");
            SampleReader.Sample a, b;
            long offset = ts.peek().pts - mp4.peek().pts;
            while ((b = mp4.next()) != null) {
                a = ts.next();
                assertArrayEquals(a.data, b.data);
                assertEquals(a.sync, b.sync);
                assertEquals(a.pts - offset, b.pts, 3);
                assertTrue(b.dts <= b.pts);
            }
            assertArrayEquals(ts.sps, mp4.sps);
            assertArrayEquals(ts.pps, mp4.pps);
            assertEquals(ts.audioRate, mp4.audioRate);
            assertEquals(ts.audioChannels, mp4.audioChannels);
            assertEquals(ts.audioObjectType, mp4.audioObjectType);
        }
    }

    @Test public void segmentWithBothStreams() throws Exception {
        for (String type : new String[]{".ts", ".mp4"}) {
            byte[] joined = TsWriter.segment(open("video" + type), open("audio" + type));
            int[] counter = new int[8192];
            for (int i = 0; i < joined.length; i += 188) {
                assertEquals(0x47, joined[i]);
                int pid = (joined[i + 1] & 0x1f) << 8 | joined[i + 2] & 0xff;
                if (pid == 0x100 || pid == 0x101) assertEquals(counter[pid]++ & 15, joined[i + 3] & 15);
            }
            // the next segment starts at 0 again, so this has to come out even
            assertEquals(0, counter[0x100] % 16);
            assertEquals(0, counter[0x101] % 16);
            assertArrayEquals(new int[]{50, 2, count(resource("audio" + type))[2]}, count(joined));
            String keep = System.getenv("KEEP_MP4");
            if (keep != null) try (FileOutputStream o = new FileOutputStream(keep + "/joined" + type + ".ts")) { o.write(joined); }
        }
    }

    @Test public void dimensionsWithCropping() throws Exception {
        SampleReader d = SampleReader.open(new ByteArrayInputStream(resource("video.ts")));
        d.peek();
        assertArrayEquals(new int[]{64, 50}, Mp4Writer.dimensions(d.sps));
    }

    @Test public void remuxesOneFileOrTwo() throws Exception {
        File v = file(resource("video.ts")), a = file(resource("audio.ts"));
        File joined = file(TsWriter.segment(open("video.mp4"), open("audio.mp4")));
        for (File[] in : new File[][]{{v, a}, {joined}, {file(resource("video.mp4")), file(resource("audio.mp4")), }}) {
            File out = file(new byte[0]);
            Mp4Writer.remux(out, in);
            assertFalse(Mp4Writer.isFragmented(out));
            // ftyp, mdat and moov have to add up to the whole file
            try (RandomAccessFile f = new RandomAccessFile(out, "r")) {
                String types = "";
                for (long at = 0; at < f.length(); ) {
                    f.seek(at);
                    long size = f.readInt() & 0xffffffffL;
                    byte[] t = new byte[4];
                    f.readFully(t);
                    if (size == 1) size = f.readLong();
                    types += new String(t, "US-ASCII") + " ";
                    at += size;
                    assertTrue(at <= f.length());
                }
                assertEquals("ftyp mdat moov ", types);
            }
            String keep = System.getenv("KEEP_MP4"); // for a look at it with ffprobe
            if (keep != null) assertTrue(out.renameTo(new File(keep, out.length() + ".mp4")));
        }
    }

    @Test public void recognizesFragments() throws Exception {
        assertTrue(Mp4Writer.isFragmented(file(resource("video.mp4"))));
    }

    @Test(expected = IOException.class) public void refusesSoundOnly() throws Exception {
        Mp4Writer.remux(file(new byte[0]), file(resource("audio.ts")));
    }
}
