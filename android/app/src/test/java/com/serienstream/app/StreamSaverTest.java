package com.serienstream.app;

import static org.junit.Assert.*;

import java.io.IOException;

import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;

import org.junit.Test;

public class StreamSaverTest {
    private static final String URL = "https://cdn.example/a/index.m3u8?t=1";

    @Test public void picksTheBestVariant() throws Exception {
        String master = "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=800000,CODECS=\"avc1,mp4a\"\nlow.m3u8\n"
                + "#EXT-X-STREAM-INF:AVERAGE-BANDWIDTH=9,BANDWIDTH=2500000\n/b/high.m3u8?k=2\n";
        assertEquals("https://cdn.example/b/high.m3u8?k=2", StreamSaver.bestVariant(master, URL).video);
        assertNull(StreamSaver.bestVariant(master, URL).audio);
        assertNull(StreamSaver.bestVariant("#EXTM3U\n#EXTINF:4,\nseg0.ts\n#EXT-X-ENDLIST", URL));
    }

    @Test public void findsSeparateAudio() {
        String master = "#EXTM3U\n#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"a\",NAME=\"x\",URI=\"other.m3u8\"\n"
                + "#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"a\",DEFAULT=YES,NAME=\"de\",URI=\"index-a1.m3u8?t=1\"\n"
                + "#EXT-X-STREAM-INF:BANDWIDTH=2500000,AUDIO=\"a\"\nindex-v1.m3u8?t=1\n";
        StreamSaver.Variant v = StreamSaver.bestVariant(master, URL);
        assertEquals("https://cdn.example/a/index-v1.m3u8?t=1", v.video);
        assertEquals("https://cdn.example/a/index-a1.m3u8?t=1", v.audio);
    }

    @Test public void segmentsInOrder() throws Exception {
        StreamSaver.Playlist p = StreamSaver.parse("#EXTM3U\r\n#EXTINF:4,\r\nseg0.ts\r\n#EXTINF:4,\r\nhttps://o.example/1.ts\r\n#EXT-X-ENDLIST\r\n", URL);
        assertEquals(2, p.segments.size());
        assertEquals("https://cdn.example/a/seg0.ts", p.segments.get(0).url);
        assertEquals("https://o.example/1.ts", p.segments.get(1).url);
        assertNull(p.init);
    }

    @Test public void initSegment() throws Exception {
        assertEquals("https://cdn.example/a/init.mp4",
                StreamSaver.parse("#EXTM3U\n#EXT-X-MAP:URI=\"init.mp4\"\ns.m4s\n#EXT-X-ENDLIST", URL).init);
    }

    @Test public void keysAndIvs() throws Exception {
        StreamSaver.Playlist p = StreamSaver.parse("#EXTM3U\n#EXT-X-MEDIA-SEQUENCE:258\n#EXT-X-KEY:METHOD=AES-128,URI=\"k.key\"\na.ts\n"
                + "#EXT-X-KEY:METHOD=AES-128,URI=\"k.key\",IV=0xff\nb.ts\n#EXT-X-KEY:METHOD=NONE\nc.ts\n#EXT-X-ENDLIST", URL);
        assertEquals("https://cdn.example/a/k.key", p.segments.get(0).keyUrl);
        assertEquals(1, p.segments.get(0).iv[14]);
        assertEquals(2, p.segments.get(0).iv[15]);
        assertEquals((byte) 0xff, p.segments.get(1).iv[15]);
        assertNull(p.segments.get(2).keyUrl);
    }

    @Test public void decrypts() throws Exception {
        byte[] key = "0123456789abcdef".getBytes(), iv = StreamSaver.iv(null, 7), plain = "a transport stream".getBytes();
        Cipher c = Cipher.getInstance("AES/CBC/PKCS5Padding");
        c.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "AES"), new IvParameterSpec(iv));
        assertArrayEquals(plain, StreamSaver.decrypt(c.doFinal(plain), key, iv));
    }

    @Test(expected = IOException.class) public void refusesLivePlaylists() throws Exception {
        StreamSaver.parse("#EXTM3U\n#EXTINF:4,\nseg0.ts\n", URL);
    }

    @Test public void variantThatFitsTheDevice() {
        String master = "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=5000000,RESOLUTION=1920x1080\nfhd.m3u8\n"
                + "#EXT-X-STREAM-INF:BANDWIDTH=2500000,RESOLUTION=1280x720\nhd.m3u8\n";
        assertEquals("https://cdn.example/a/fhd.m3u8", StreamSaver.bestVariant(master, URL, 1080).video);
        assertEquals("https://cdn.example/a/hd.m3u8", StreamSaver.bestVariant(master, URL, 720).video);
        assertEquals("https://cdn.example/a/hd.m3u8", StreamSaver.bestVariant(master, URL, 480).video); // nothing fits
    }

    @Test public void soundGoesWithItsPicture() throws Exception {
        StreamSaver.Playlist p = StreamSaver.parse("#EXTM3U\n#EXTINF:10,\nv0\n#EXTINF:10,\nv1\n#EXT-X-ENDLIST", URL);
        p.audio = StreamSaver.parse("#EXTM3U\n#EXTINF:5.1,\na0\n#EXTINF:5.1,\na1\n#EXTINF:5.1,\na2\n#EXTINF:4.7,\na3\n#EXTINF:1,\na4\n#EXT-X-ENDLIST", URL);
        assertEquals(2, StreamSaver.soundFor(p, 0).size());
        assertEquals(3, StreamSaver.soundFor(p, 1).size());
    }

    @Test public void placesToSeekTo() throws Exception {
        StreamSaver.Playlist p = StreamSaver.parse("#EXTM3U\n#EXTINF:4.4,\na\n#EXTINF:4.4,\nb\n#EXT-X-ENDLIST", URL);
        assertArrayEquals(new int[]{0, 4400, 8800}, LocalProxy.starts(p));
        assertEquals("http://127.0.0.1:1/abc/7.ts", LocalProxy.from("http://127.0.0.1:1/abc/0.ts", 7));
    }
}
