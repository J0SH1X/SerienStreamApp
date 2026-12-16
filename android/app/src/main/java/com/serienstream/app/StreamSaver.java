package com.serienstream.app;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.io.OutputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;

import okhttp3.Call;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;

/** Saves a stream URL (a plain video file, or HLS) into one local file. Blocking, no Android classes. */
final class StreamSaver {

    interface Muxer {
        void mux(File video, File audio, File out) throws IOException;
    }

    interface Progress {
        /** fraction is 0..1 */
        void at(double fraction);
    }

    private static final int PARALLEL = 4, TRIES = 4;

    private final OkHttpClient http = new OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS).build();
    private final String referer, userAgent;
    private volatile boolean cancelled;

    StreamSaver(String referer, String userAgent) {
        this.referer = referer;
        this.userAgent = userAgent;
    }

    void cancel() {
        cancelled = true;
        http.dispatcher().cancelAll();
        for (Call c : calls()) c.cancel();
    }

    private final List<Call> active = new ArrayList<>();
    private synchronized List<Call> calls() { return new ArrayList<>(active); }
    private synchronized void track(Call c, boolean on) { if (on) active.add(c); else active.remove(c); }

    /** Writes the video to out and returns the file extension that fits it. */
    String save(String url, File out, Muxer muxer, Progress progress) throws IOException {
        if (!url.toLowerCase().contains(".m3u8")) {
            saveFile(url, out, progress);
            return Downloads.extensionOf(url);
        }
        String text = text(url);
        Variant variant = bestVariant(text, url);
        if (variant == null) return savePlaylist(parse(text, url), out, progress);

        Playlist video = parse(text(variant.video), variant.video);
        if (variant.audio == null) return savePlaylist(video, out, progress);

        // picture and sound come as two streams: fetch both, then put them into one mp4
        Playlist audio = parse(text(variant.audio), variant.audio);
        double share = video.segments.size() / (double) (video.segments.size() + audio.segments.size());
        File v = new File(out.getPath() + ".video"), a = new File(out.getPath() + ".audio");
        try {
            savePlaylist(video, v, f -> progress.at(0.99 * share * f));
            savePlaylist(audio, a, f -> progress.at(0.99 * (share + (1 - share) * f)));
            muxer.mux(v, a, out);
            progress.at(1);
            return "mp4";
        } finally {
            v.delete();
            a.delete();
        }
    }

    private String text(String url) throws IOException {
        return new String(bytes(url), StandardCharsets.UTF_8);
    }

    private String savePlaylist(Playlist p, File out, Progress progress) throws IOException {
        try (OutputStream os = new FileOutputStream(out)) {
            if (p.init != null) os.write(bytes(p.init));
            saveSegments(p, os, progress);
        }
        return p.init != null ? "mp4" : "ts";
    }

    private void saveFile(String url, File out, Progress progress) throws IOException {
        Call call = call(url);
        track(call, true);
        try (Response r = call.execute()) {
            if (!r.isSuccessful() || r.body() == null) throw new IOException("HTTP " + r.code());
            String type = String.valueOf(r.body().contentType());
            if (type.startsWith("text/")) throw new IOException("got " + type + " instead of a video");
            long total = r.body().contentLength(), got = 0;
            try (InputStream in = r.body().byteStream(); OutputStream os = new FileOutputStream(out)) {
                byte[] buf = new byte[64 * 1024];
                for (int n; (n = in.read(buf)) >= 0; ) {
                    if (cancelled) throw new InterruptedIOException("cancelled");
                    os.write(buf, 0, n);
                    got += n;
                    if (total > 0) progress.at(got / (double) total);
                }
            }
            if (got == 0 || (total > 0 && got != total)) throw new IOException("incomplete file");
        } finally {
            track(call, false);
        }
    }

    /** A few segments at a time, written in playlist order. */
    private void saveSegments(Playlist p, OutputStream os, Progress progress) throws IOException {
        ExecutorService pool = Executors.newFixedThreadPool(PARALLEL);
        Deque<Future<byte[]>> window = new ArrayDeque<>();
        Map<String, byte[]> keys = new HashMap<>();
        try {
            int next = 0, done = 0, count = p.segments.size();
            while (done < count) {
                while (next < count && window.size() < PARALLEL * 2) {
                    Segment s = p.segments.get(next++);
                    byte[] key = null;
                    if (s.keyUrl != null) {
                        key = keys.get(s.keyUrl);
                        if (key == null) keys.put(s.keyUrl, key = bytes(s.keyUrl));
                    }
                    byte[] k = key;
                    window.add(pool.submit(() -> k == null ? bytes(s.url) : decrypt(bytes(s.url), k, s.iv)));
                }
                os.write(window.remove().get());
                progress.at(++done / (double) count);
            }
        } catch (ExecutionException e) {
            throw e.getCause() instanceof IOException ? (IOException) e.getCause() : new IOException(e.getCause());
        } catch (InterruptedException e) {
            throw new InterruptedIOException("cancelled");
        } finally {
            pool.shutdownNow();
        }
    }

    private Call call(String url) {
        Request.Builder b = new Request.Builder().url(url).header("User-Agent", userAgent);
        if (referer != null) b.header("Referer", referer).header("Origin", referer.replaceAll("/$", ""));
        return http.newCall(b.build());
    }

    private byte[] bytes(String url) throws IOException {
        IOException last = null;
        for (int i = 0; i < TRIES; i++) {
            if (cancelled) throw new InterruptedIOException("cancelled");
            Call call = call(url);
            track(call, true);
            try (Response r = call.execute()) {
                if (r.isSuccessful() && r.body() != null) return r.body().bytes();
                last = new IOException("HTTP " + r.code());
            } catch (IOException e) {
                last = e;
            } finally {
                track(call, false);
            }
            try { Thread.sleep(1000L * (i + 1)); } catch (InterruptedException e) { throw new InterruptedIOException("cancelled"); }
        }
        throw last;
    }

    static byte[] decrypt(byte[] data, byte[] key, byte[] iv) throws IOException {
        try {
            Cipher c = Cipher.getInstance("AES/CBC/PKCS5Padding");
            c.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"), new IvParameterSpec(iv));
            return c.doFinal(data);
        } catch (GeneralSecurityException e) {
            throw new IOException("segment decryption failed", e);
        }
    }

    // ---- playlists ----

    static final class Segment {
        String url, keyUrl;
        byte[] iv;
    }

    static final class Playlist {
        String init;
        final List<Segment> segments = new ArrayList<>();
    }

    private static String attr(String line, String name) {
        Matcher m = Pattern.compile("[:,]" + name + "=(?:\"([^\"]*)\"|([^,]*))").matcher(line);
        if (!m.find()) return null;
        return m.group(1) != null ? m.group(1) : m.group(2);
    }

    private static String resolve(String base, String ref) {
        return URI.create(base).resolve(ref.trim().replace(" ", "%20")).toString();
    }

    static final class Variant {
        String video, audio; // audio is null when it is part of the video stream
    }

    /** The highest bandwidth variant of a master playlist, or null if this already is a media playlist. */
    static Variant bestVariant(String text, String url) {
        Variant best = null;
        String group = null, bestGroup = null, info = null;
        Map<String, String> audio = new HashMap<>(); // group -> playlist, the default rendition if marked
        long bestRate = -1;
        for (String raw : text.split("\\r?\\n")) {
            String line = raw.trim();
            if (line.startsWith("#EXT-X-MEDIA:") && "AUDIO".equals(attr(line, "TYPE")) && attr(line, "URI") != null) {
                String g = attr(line, "GROUP-ID");
                if (!audio.containsKey(g) || "YES".equals(attr(line, "DEFAULT"))) audio.put(g, resolve(url, attr(line, "URI")));
            } else if (line.startsWith("#EXT-X-STREAM-INF:")) {
                info = line;
            } else if (info != null && !line.isEmpty() && !line.startsWith("#")) {
                String b = attr(info, "BANDWIDTH");
                long rate = b == null ? 0 : Long.parseLong(b);
                group = attr(info, "AUDIO");
                if (rate > bestRate) {
                    bestRate = rate;
                    bestGroup = group;
                    best = new Variant();
                    best.video = resolve(url, line);
                }
                info = null;
            }
        }
        if (best != null && bestGroup != null) best.audio = audio.get(bestGroup);
        return best;
    }

    static Playlist parse(String text, String url) throws IOException {
        if (!text.trim().startsWith("#EXTM3U")) throw new IOException("not a playlist");
        if (!text.contains("#EXT-X-ENDLIST")) throw new IOException("playlist is live or incomplete");
        Playlist p = new Playlist();
        long sequence = 0;
        String keyUrl = null, keyIv = null;
        for (String raw : text.split("\\r?\\n")) {
            String line = raw.trim();
            if (line.startsWith("#EXT-X-MEDIA-SEQUENCE:")) {
                sequence = Long.parseLong(line.substring(line.indexOf(':') + 1).trim());
            } else if (line.startsWith("#EXT-X-BYTERANGE")) {
                throw new IOException("byte range playlists are not supported");
            } else if (line.startsWith("#EXT-X-MAP:")) {
                if (p.init != null || keyUrl != null) throw new IOException("unsupported init segment");
                p.init = resolve(url, attr(line, "URI"));
            } else if (line.startsWith("#EXT-X-KEY:")) {
                String method = attr(line, "METHOD");
                if ("NONE".equals(method)) {
                    keyUrl = keyIv = null;
                } else if ("AES-128".equals(method)) {
                    keyUrl = resolve(url, attr(line, "URI"));
                    keyIv = attr(line, "IV");
                } else {
                    throw new IOException("unsupported encryption " + method);
                }
            } else if (!line.isEmpty() && !line.startsWith("#")) {
                Segment s = new Segment();
                s.url = resolve(url, line);
                if (keyUrl != null) {
                    s.keyUrl = keyUrl;
                    s.iv = iv(keyIv, sequence);
                }
                p.segments.add(s);
                sequence++;
            }
        }
        if (p.segments.isEmpty()) throw new IOException("empty playlist");
        return p;
    }

    /** The explicit IV, or per the HLS spec the media sequence number as a 128 bit big endian value. */
    static byte[] iv(String hex, long sequence) {
        byte[] iv = new byte[16];
        if (hex == null) {
            for (int i = 0; i < 8; i++) iv[15 - i] = (byte) (sequence >>> (8 * i));
        } else {
            String h = hex.substring(2);
            while (h.length() < 32) h = "0" + h;
            for (int i = 0; i < 16; i++) iv[i] = (byte) Integer.parseInt(h.substring(2 * i, 2 * i + 2), 16);
        }
        return iv;
    }
}
