package com.serienstream.app;

import static org.junit.Assert.*;

import org.junit.Test;

public class HosterPageTest {
    @Test public void plainSources() {
        assertEquals("https://c.example/a/master.m3u8?t=1&e=2", HosterPage.stream(
                "<script>sources: [{file:\"https:\\/\\/c.example\\/a\\/master.m3u8?t=1&amp;e=2\"}]</script>", false));
        assertEquals("https://c.example/v.mp4", HosterPage.stream("<source src=\"https://c.example/v.mp4\" type='video/mp4'>", false));
        assertNull(HosterPage.stream("<a href=\"https://c.example/v.html\">", false));
    }

    @Test public void prefersWhatTheDeviceCanPlay() {
        String both = "'https://c.example/v.mp4' 'https://c.example/v.m3u8'";
        assertEquals("https://c.example/v.m3u8", HosterPage.stream(both, false));
        assertEquals("https://c.example/v.mp4", HosterPage.stream(both, true));
        assertEquals("https://c.example/v.m3u8", HosterPage.stream("'https://x.example/test-videos/a.mp4' 'https://c.example/v.m3u8'", true));
    }

    @Test public void packedScript() {
        String js = "eval(function(p,a,c,k,e,d){while(c--)if(k[c])p=p.replace();return p}('0(\"1://2.3/4.5\");',36,6,'setup|https|cdn|example|index|m3u8'.split('|'),0,{}))";
        assertEquals("https://cdn.example/index.m3u8", HosterPage.stream(js, false));
    }

    @Test public void base64() {
        assertEquals("a", new String(HosterPage.base64("YQ==")));
        assertEquals("ab", new String(HosterPage.base64("YWI=")));
        assertEquals("abcd", new String(HosterPage.base64("YWJjZA==")));
    }

    @Test public void voeConfiguration() throws Exception {
        // the steps of HosterPage.voe backwards
        byte[] b = java.util.Base64.getEncoder().encode("{\"source\":\"https://c.example/m.m3u8\"}".getBytes("UTF-8"));
        byte[] r = new byte[b.length];
        for (int i = 0; i < b.length; i++) r[i] = (byte) (b[b.length - 1 - i] + 3);
        StringBuilder s = new StringBuilder();
        for (char c : java.util.Base64.getEncoder().encodeToString(r).toCharArray()) {
            s.append(c >= 'a' && c <= 'z' ? (char) ((c - 'a' + 13) % 26 + 'a') : c >= 'A' && c <= 'Z' ? (char) ((c - 'A' + 13) % 26 + 'A') : c);
            if (s.length() % 9 == 0) s.append("@$");
        }
        assertEquals("{\"source\":\"https://c.example/m.m3u8\"}", HosterPage.voe(s.toString()));
    }

    @Test public void scriptRedirect() {
        assertEquals("https://x.example/e/1", HosterPage.redirect("<script>window.location.href = 'https://x.example/e/1';</script>"));
        assertNull(HosterPage.redirect("<p>nothing</p>"));
    }
}
