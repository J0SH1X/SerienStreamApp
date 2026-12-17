package com.serienstream.app;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Finds video URLs in the source of hosters' player pages, without running their scripts. */
final class HosterPage {
    private HosterPage() {}

    private static final Pattern STREAM = Pattern.compile("https?://[^\\s\"'<>\\\\]+?\\.(?:m3u8|mp4)(?:\\?[^\\s\"'<>\\\\]*)?(?=[\\s\"'<>\\\\]|$)");
    private static final Pattern PACKED = Pattern.compile(
            "\\}\\('(.*?)',\\s*(\\d+),\\s*(\\d+),\\s*'(.*?)'\\.split\\('\\|'\\)", Pattern.DOTALL);
    private static final Pattern VOE = Pattern.compile("<script type=\"application/json\">\\s*\\[\\s*\"(.*?)\"\\s*\\]\\s*</script>", Pattern.DOTALL);
    private static final Pattern JS_REDIRECT = Pattern.compile("(?:window\\.)?location(?:\\.href)?\\s*=\\s*['\"](https?://[^'\"]+)['\"]");

    /** The stream on this page (HLS preferred, or a plain file if preferFile), or null. */
    static String stream(String html, boolean preferFile) {
        List<String> found = new ArrayList<>();
        Matcher voe = VOE.matcher(html);
        if (voe.find()) {
            try {
                JSONObject o = new JSONObject(voe(voe.group(1).replace("\\/", "/")));
                for (String k : new String[]{"source", "direct_access_url", "file"}) {
                    String v = o.optString(k);
                    if (v.startsWith("http")) found.add(v);
                }
            } catch (Exception ignored) {} // not VOE after all
        }
        String text = html.replace("\\/", "/").replace("\\u0026", "&").replace("&amp;", "&");
        collect(text, found);
        Matcher m = PACKED.matcher(html);
        while (m.find()) {
            collect(unpack(m.group(1), Integer.parseInt(m.group(2)), m.group(4).split("\\|", -1)).replace("\\/", "/"), found);
        }
        String best = null;
        for (String u : found) {
            if (u.contains("test-videos") || u.contains("bigbuckbunny")) continue; // decoys
            if (best == null || (isFile(u) == preferFile && isFile(best) != preferFile)) best = u;
        }
        return best;
    }

    private static boolean isFile(String url) { return !url.contains(".m3u8"); }

    private static void collect(String text, List<String> found) {
        Matcher m = STREAM.matcher(text);
        while (m.find()) found.add(m.group());
    }

    /** Where a page without a player sends the browser by script, or null. */
    static String redirect(String html) {
        Matcher m = JS_REDIRECT.matcher(html);
        return m.find() ? m.group(1) : null;
    }

    /** VOE's configuration: rot13, junk between the letters, base64, shifted by 3, reversed, base64. */
    static String voe(String in) throws Exception {
        StringBuilder b = new StringBuilder();
        for (char c : in.toCharArray()) {
            if (c >= 'a' && c <= 'z') c = (char) ((c - 'a' + 13) % 26 + 'a');
            else if (c >= 'A' && c <= 'Z') c = (char) ((c - 'A' + 13) % 26 + 'A');
            if (Character.isLetterOrDigit(c) || c == '+' || c == '/' || c == '=') b.append(c);
        }
        byte[] d = base64(b.toString());
        for (int i = 0; i < d.length; i++) d[i] -= 3;
        for (int i = 0, j = d.length - 1; i < j; i++, j--) {
            byte t = d[i];
            d[i] = d[j];
            d[j] = t;
        }
        return new String(base64(new String(d, "ISO-8859-1")), "UTF-8");
    }

    /** Own decoder: android.util.Base64 is a stub in unit tests, java.util.Base64 needs Android 8. */
    static byte[] base64(String s) {
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream(s.length() * 3 / 4);
        int bits = 0, n = 0;
        for (char c : s.toCharArray()) {
            int v = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/".indexOf(c);
            if (v < 0) continue;
            bits = bits << 6 | v;
            if (++n % 4 != 1) out.write(bits >> (6 - 2 * ((n - 1) % 4)));
        }
        return out.toByteArray();
    }

    /** Dean Edwards' packer: words of the script are replaced by numbers in the given base. */
    static String unpack(String script, int radix, String[] words) {
        Matcher m = Pattern.compile("\\b\\w+\\b").matcher(script);
        StringBuffer out = new StringBuffer();
        while (m.find()) {
            int n = 0;
            for (char c : m.group().toCharArray()) {
                int d = c <= '9' ? c - '0' : c >= 'a' ? c - 'a' + 10 : c - 'A' + 36;
                if (d < 0 || d >= radix || n > 1 << 24) { n = -1; break; }
                n = n * radix + d;
            }
            String word = n >= 0 && n < words.length && words[n].length() > 0 ? words[n] : m.group();
            m.appendReplacement(out, Matcher.quoteReplacement(word));
        }
        return m.appendTail(out).toString();
    }
}
