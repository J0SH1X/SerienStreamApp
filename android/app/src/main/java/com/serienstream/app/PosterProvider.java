package com.serienstream.app;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.util.Log;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.concurrent.TimeUnit;

import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;

/**
 * Image proxy for the Google TV launcher. The launcher cannot fetch poster art
 * directly from serienstream.to (Cloudflare, wrong UA, etc.), so HomeRow writes
 * content://com.serienstream.app.poster/<url-encoded original URL> into the
 * poster-art column. When the launcher opens that URI, this provider downloads
 * the image with the app's own HTTP client and returns a file descriptor.
 *
 * Images are cached on disk for 7 days.
 */
public class PosterProvider extends ContentProvider {
    static final String AUTHORITY = "com.serienstream.app.poster";
    private static final String TAG = "PosterProvider";
    private static final long CACHE_MAX_AGE_MS = 7L * 24 * 60 * 60 * 1000;
    private static final String UA = "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36";

    private static final OkHttpClient http = new OkHttpClient.Builder()
            .dns(Doh.DNS)
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .build();

    static Uri uri(String imageUrl) {
        return new Uri.Builder()
                .scheme("content")
                .authority(AUTHORITY)
                .path("img")
                .appendQueryParameter("url", imageUrl)
                .build();
    }

    @Override public boolean onCreate() { return true; }

    @Override
    public ParcelFileDescriptor openFile(Uri uri, String mode) {
        String imageUrl = uri.getQueryParameter("url");
        if (imageUrl == null || imageUrl.isEmpty()) {
            imageUrl = uri.getPath();
            if (imageUrl != null && imageUrl.startsWith("/")) imageUrl = imageUrl.substring(1);
            if (imageUrl != null) imageUrl = imageUrl.replaceFirst("^(https?):/(\\w)", "$1://$2");
        }
        if (imageUrl == null || imageUrl.isEmpty()) return null;

        File cacheDir = new File(getContext().getCacheDir(), "posters");
        cacheDir.mkdirs();
        String safe = imageUrl.replaceAll("[^a-zA-Z0-9._-]", "_");
        if (safe.length() > 120) safe = safe.substring(safe.length() - 120);
        File cached = new File(cacheDir, safe);

        if (cached.exists() && System.currentTimeMillis() - cached.lastModified() < CACHE_MAX_AGE_MS) {
            try {
                return ParcelFileDescriptor.open(cached, ParcelFileDescriptor.MODE_READ_ONLY);
            } catch (IOException e) {
                Log.w(TAG, "cached file unreadable", e);
            }
        }

        try {
            download(imageUrl, cached);
            return ParcelFileDescriptor.open(cached, ParcelFileDescriptor.MODE_READ_ONLY);
        } catch (IOException e) {
            Log.w(TAG, "download failed: " + imageUrl, e);
            if (cached.exists()) {
                try {
                    return ParcelFileDescriptor.open(cached, ParcelFileDescriptor.MODE_READ_ONLY);
                } catch (IOException ignored) {}
            }
            return null;
        }
    }

    private static void download(String url, File dest) throws IOException {
        Request req = new Request.Builder()
                .url(url)
                .header("User-Agent", UA)
                .header("Referer", "https://serienstream.to/")
                .build();
        try (Response resp = http.newCall(req).execute()) {
            if (!resp.isSuccessful() || resp.body() == null) {
                throw new IOException("HTTP " + resp.code());
            }
            File tmp = new File(dest.getParent(), dest.getName() + ".tmp");
            try (InputStream in = resp.body().byteStream();
                 FileOutputStream out = new FileOutputStream(tmp)) {
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) != -1) out.write(buf, 0, n);
            }
            tmp.renameTo(dest);
        }
    }

    @Override public String getType(Uri uri) { return "image/*"; }
    @Override public Cursor query(Uri u, String[] p, String s, String[] a, String o) { return null; }
    @Override public Uri insert(Uri u, ContentValues v) { return null; }
    @Override public int delete(Uri u, String s, String[] a) { return 0; }
    @Override public int update(Uri u, ContentValues v, String s, String[] a) { return 0; }
}
