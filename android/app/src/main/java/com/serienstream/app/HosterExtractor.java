package com.serienstream.app;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import okhttp3.Call;
import okhttp3.Cookie;
import okhttp3.CookieJar;
import okhttp3.HttpUrl;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;

/**
 * Android 2.3 - 4.4: reads the stream out of the hoster's page source. StreamExtractor's way, letting
 * the page run in a WebView, fails there: those engines know neither today's JavaScript nor TLS.
 */
final class HosterExtractor implements Extractor {
    private static final String TAG = "HosterExtractor";
    private static final ExecutorService io = Executors.newCachedThreadPool();
    private static final Pattern DOOD = Pattern.compile("/pass_md5/[\\w./-]+");

    private final Context context;
    private final Handler main = new Handler(Looper.getMainLooper());
    private volatile boolean destroyed;
    private volatile String pageUrl;
    private volatile Call call;

    private final OkHttpClient http = new OkHttpClient.Builder().dns(Doh.DNS)
            .connectTimeout(15, TimeUnit.SECONDS).readTimeout(20, TimeUnit.SECONDS)
            .cookieJar(new CookieJar() {
                private final ConcurrentHashMap<String, List<Cookie>> store = new ConcurrentHashMap<>();
                @Override public void saveFromResponse(HttpUrl url, List<Cookie> c) { store.put(url.host(), new ArrayList<>(c)); }
                @Override public List<Cookie> loadForRequest(HttpUrl url) {
                    List<Cookie> c = store.get(url.host());
                    return c != null ? c : Collections.<Cookie>emptyList();
                }
            }).build();

    HosterExtractor(Context context) { this.context = context; }

    @Override public String getPageUrl() { return pageUrl; }

    @Override
    public void extract(String embedUrl, Callback callback) {
        io.execute(() -> {
            String stream = null, error = context.getString(R.string.legacy_hoster_unsupported);
            try {
                stream = find(embedUrl);
            } catch (Exception e) {
                Log.w(TAG, "could not read " + embedUrl, e);
                error = String.valueOf(e.getMessage());
            }
            String found = stream, message = error;
            main.post(() -> {
                if (destroyed) return;
                if (found != null) callback.onStreamFound(found); else callback.onError(message);
            });
        });
    }

    private String find(String url) throws IOException {
        String referer = "https://serienstream.to/";
        for (int hop = 0; hop < 4; hop++) {
            String html = get(url, referer);
            String stream = HosterPage.stream(html, android.os.Build.VERSION.SDK_INT < 11); // 2.3 has no HLS
            if (stream != null) return stream;
            Matcher dood = DOOD.matcher(html);
            if (dood.find()) return dood(dood.group());
            String next = HosterPage.redirect(html);
            if (next == null || next.equals(url)) {
                Log.w(TAG, "no stream on " + pageUrl + ", " + html.length() + " chars");
                return null;
            }
            referer = pageUrl;
            url = next;
        }
        return null;
    }

    private String dood(String path) throws IOException {
        String base = get(HttpUrl.get(pageUrl).resolve(path).toString(), pageUrl).trim();
        if (!base.startsWith("http")) throw new IOException("no video link");
        StringBuilder b = new StringBuilder(base);
        Random r = new Random();
        for (int i = 0; i < 10; i++) b.append((char) ('a' + r.nextInt(26)));
        return b + "?token=" + path.substring(path.lastIndexOf('/') + 1) + "&expiry=" + System.currentTimeMillis();
    }

    private String get(String url, String referer) throws IOException {
        if (destroyed) throw new IOException("cancelled");
        call = http.newCall(new Request.Builder().url(url).header("User-Agent", Web.UA).header("Referer", referer)
                .header("Accept", "text/html,*/*").header("Accept-Language", "de,en;q=0.8").build());
        try (Response r = call.execute()) {
            String body = r.body() == null ? "" : r.body().string();
            if (!url.contains("/pass_md5/")) pageUrl = r.request().url().toString();
            Log.i(TAG, "HTTP " + r.code() + " " + r.request().url().host());
            if (!r.isSuccessful()) throw new IOException("HTTP " + r.code());
            return body;
        }
    }

    @Override
    public void destroy() {
        destroyed = true;
        Call c = call;
        if (c != null) io.execute(c::cancel); // closing a TLS socket is network I/O
    }
}
