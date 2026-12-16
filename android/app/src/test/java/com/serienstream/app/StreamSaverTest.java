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
}
