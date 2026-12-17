package com.serienstream.app;

import android.os.Build;
import android.util.Log;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.security.SecureRandom;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import okhttp3.Call;
import okhttp3.Response;

/**
 * Feeds the MediaPlayer of Android 2.3 - 4.4. That one does its networking in native code, with the
 * TLS of its time and no way to set a Referer everywhere, so it gets plain http://127.0.0.1 URLs and
 * this fetches the real ones. HLS becomes one long transport stream in a single quality: the HLS
 * player of Android 4.0 does not get along with every hardware decoder, the one for files does.
 */
final class LocalProxy {
    private static final String TAG = "LocalProxy";
    private static LocalProxy instance;

    static synchronized LocalProxy get() throws IOException {
        if (instance == null) instance = new LocalProxy();
        return instance;
    }

    private static final class Session {
        final String url;
        final StreamSaver net;
        StreamSaver.Playlist playlist; // null: a plain video file
        final Map<Integer, Future<byte[]>> segments = new HashMap<>(); // the current one and the next
        final java.util.Set<Socket> sockets = new java.util.HashSet<>();

        Session(String url, StreamSaver net) {
            this.url = url;
            this.net = net;
        }
    }

    private final ServerSocket server = new ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"));
    private final ExecutorService pool = Executors.newCachedThreadPool();
    // the path is a secret, so that other apps on the device cannot use the proxy
    private final SecureRandom random = new SecureRandom();
    private final Map<String, Session> sessions = new HashMap<>();

    private LocalProxy() throws IOException {
        Thread t = new Thread(() -> {
            while (true) {
                try {
                    Socket s = server.accept();
                    pool.execute(() -> serve(s));
                } catch (IOException e) {
                    Log.w(TAG, "accept failed", e);
                }
            }
        }, "proxy");
        t.setDaemon(true);
        t.start();
    }

    /** Blocking: loads playlists. Returns the address to play; fails if this stream cannot be played here. */
    String open(String url, String referer, int maxHeight) throws IOException {
        Session s = new Session(url, new StreamSaver(referer, Web.UA, maxHeight));
        boolean hls = url.toLowerCase(Locale.ROOT).contains(".m3u8");
        if (hls) {
            if (Build.VERSION.SDK_INT < 11) throw new IOException(App.get().getString(R.string.legacy_no_hls));
            s.playlist = s.net.playableHere(url);
        }
        String token = Long.toHexString(random.nextLong()) + Long.toHexString(random.nextLong());
        synchronized (sessions) { sessions.put(token, s); }
        return "http://127.0.0.1:" + server.getLocalPort() + "/" + token + (hls ? "/0.ts" : "/video.mp4");
    }

    /** Ends everything that is being served for this address, so the MediaPlayer stops waiting for it. */
    void close(String local) {
        hangUp(local);
        String[] p = local.split("/");
        Session s;
        synchronized (sessions) { s = p.length > 3 ? sessions.remove(p[3]) : null; }
        if (s != null) pool.execute(s.net::cancel);
    }

    private void serve(Socket socket) {
        Session s = null;
        try {
            BufferedReader in = new BufferedReader(new InputStreamReader(socket.getInputStream(), "ISO-8859-1"), 1024);
            String request = in.readLine(), range = null;
            for (String line; (line = in.readLine()) != null && line.length() > 0; ) {
                if (line.toLowerCase(Locale.ROOT).startsWith("range:")) range = line.substring(6).trim();
            }
            OutputStream out = socket.getOutputStream();
            String[] path = request == null ? new String[0] : request.split(" ")[1].split("/");
            synchronized (sessions) { s = path.length == 3 ? sessions.get(path[1]) : null; }
            if (s != null) synchronized (s.sockets) { s.sockets.add(socket); }
            if (s == null) head(out, "404 Not Found", "text/plain", 0, null);
            else if (s.playlist != null) {
                if (range != null && !range.startsWith("bytes=0-")) { // its length is not known, so there are no parts
                    head(out, "416 Requested Range Not Satisfiable", "text/plain", 0, null);
                    return;
                }
                int n = Integer.parseInt(path[2].substring(0, path[2].length() - 3));
                byte[] data = segment(s, n); // before the header: a failure should not look like an empty video
                head(out, "200 OK", "video/mp2t", -1, null);
                while (true) {
                    out.write(data);
                    if (++n >= s.playlist.segments.size()) break;
                    data = segment(s, n);
                }
            } else relay(s, range, out);
            out.flush();
        } catch (Exception e) { // the player hanging up, for a seek or at the end, is normal
            Log.d(TAG, "connection ended: " + e);
        } finally {
            if (s != null) synchronized (s.sockets) { s.sockets.remove(socket); }
            try { socket.close(); } catch (IOException ignored) {}
        }
    }

    private static void head(OutputStream out, String status, String type, long length, String range) throws IOException {
        out.write(("HTTP/1.1 " + status + "\r\nContent-Type: " + type + "\r\n"
                + (length >= 0 ? "Content-Length: " + length + "\r\n" : "")
                + (range != null ? "Content-Range: " + range + "\r\n" : "")
                + (length >= 0 ? "Accept-Ranges: bytes\r\n" : "") + "Connection: close\r\n\r\n").getBytes("UTF-8"));
    }

    /** Where each segment begins, in ms, and at last where the final one ends. */
    static int[] starts(StreamSaver.Playlist p) {
        int[] r = new int[p.segments.size() + 1];
        double at = 0;
        for (int i = 0; i < r.length; i++) {
            r[i] = (int) Math.round(at * 1000);
            if (i < p.segments.size()) at += p.segments.get(i).seconds;
        }
        return r;
    }

    /** For HLS: where playback can begin, see starts(). Null for a plain file, in which the player seeks itself. */
    int[] starts(String local) {
        Session s = session(local);
        return s == null || s.playlist == null ? null : starts(s.playlist);
    }

    /** The address of the same HLS stream, beginning with segment n. */
    static String from(String local, int n) { return local.substring(0, local.lastIndexOf('/') + 1) + n + ".ts"; }

    private Session session(String local) {
        String[] p = local.split("/");
        synchronized (sessions) { return p.length > 3 ? sessions.get(p[3]) : null; }
    }

    /** Ends the connections of this address, so the MediaPlayer stops waiting for data. It stays valid. */
    void hangUp(String local) {
        Session s = session(local);
        if (s == null) return;
        synchronized (s.sockets) {
            for (Socket k : s.sockets) try { k.close(); } catch (IOException ignored) {}
            s.sockets.clear();
        }
    }

    /** Loads the next segment along with this one, as the old players only ask once they need it. */
    private byte[] segment(Session s, int n) throws Exception {
        Future<byte[]> f;
        synchronized (s.segments) {
            for (Iterator<Map.Entry<Integer, Future<byte[]>>> it = s.segments.entrySet().iterator(); it.hasNext(); ) {
                Map.Entry<Integer, Future<byte[]>> e = it.next();
                if (e.getKey() < n || e.getKey() > n + 1) it.remove();
            }
            f = load(s, n);
            if (n + 1 < s.playlist.segments.size()) load(s, n + 1);
        }
        return f.get();
    }

    private Future<byte[]> load(Session s, int n) {
        Future<byte[]> f = s.segments.get(n);
        if (f == null) {
            f = pool.submit(() -> s.net.playableSegment(s.playlist, n));
            s.segments.put(n, f);
        }
        return f;
    }

    /** A plain file, with the player's Range; picks up again where a dropped connection left off. */
    private void relay(Session s, String range, OutputStream out) throws IOException {
        long from = 0, left = -1;
        String to = "";
        if (range != null && range.matches("bytes=\\d+-\\d*")) {
            int dash = range.indexOf('-');
            from = Long.parseLong(range.substring(6, dash));
            to = range.substring(dash + 1);
        }
        boolean started = false;
        for (int tries = 0; ; tries++) {
            Call call = s.net.call(s.url, started || range != null ? "bytes=" + from + "-" + to : null);
            try (Response r = call.execute()) {
                if (!r.isSuccessful() || r.body() == null || (started && r.code() != 206)) throw new IOException("HTTP " + r.code());
                if (!started) {
                    left = r.body().contentLength();
                    head(out, r.code() == 206 ? "206 Partial Content" : "200 OK", "video/mp4", left, r.header("Content-Range"));
                    started = true;
                }
                InputStream in = r.body().byteStream();
                byte[] buf = new byte[32 * 1024];
                while (true) {
                    int n;
                    try {
                        n = in.read(buf);
                    } catch (IOException e) {
                        Log.d(TAG, "upstream dropped at " + from + ": " + e);
                        break;
                    }
                    if (n < 0) break;
                    try {
                        out.write(buf, 0, n);
                    } catch (IOException e) { // the player is gone: do not try again
                        call.cancel();
                        return;
                    }
                    from += n;
                    if (left >= 0) left -= n;
                    tries = 0;
                }
            } catch (IOException e) {
                if (!started || tries >= 3) throw e;
            }
            boolean open;
            synchronized (sessions) { open = sessions.containsValue(s); }
            if (left <= 0 || !open) return;
            if (tries >= 3) throw new IOException("upstream keeps dropping");
        }
    }
}
