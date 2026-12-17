package com.serienstream.app;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;

import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import okhttp3.Call;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;

/**
 * App updates, offered when the sync backend is set up: the backend reports the newest GitHub
 * release (GET /api/update/android), the APK is downloaded from there and handed to the system
 * installer, which asks the user to confirm. Without a backend address nothing is checked.
 * This is the part both UIs share; the dialogs and the installing are in UpdateUi and LegacyUpdateUi.
 */
final class Updater {
    private Updater() {}

    static final class Info {
        final String version, url;
        final long size;

        Info(String version, String url, long size) {
            this.version = version;
            this.url = url;
            this.size = size;
        }
    }

    interface Checked {
        /** Main thread. info is null when the app is up to date; error is set when the check failed. */
        void done(Info info, String error);
    }

    /** Made on first use, so the version logic can be unit tested without Android's main looper. */
    static final class Main { static final Handler H = new Handler(Looper.getMainLooper()); }
    static final ExecutorService io = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "updater");
        t.setPriority(Thread.MIN_PRIORITY); // never compete with the list for the CPU
        return t;
    });

    /** Built on the updater thread on first use: setting up OkHttp/TLS is not free on old devices. */
    static final class Net {
        static final OkHttpClient C = new OkHttpClient.Builder()
                .connectTimeout(5, TimeUnit.SECONDS)
                .readTimeout(30, TimeUnit.SECONDS)
                .build();
    }

    static String installedVersion(Context c) {
        try {
            String v = c.getPackageManager().getPackageInfo(c.getPackageName(), 0).versionName;
            return v != null ? v : "0";
        } catch (Exception e) {
            return "0";
        }
    }

    /** "1.10.0" > "1.9.2"; missing parts count as 0, anything after a '-' is ignored. */
    static boolean isNewer(String remote, String local) {
        int[] a = parts(remote), b = parts(local);
        for (int i = 0; i < Math.max(a.length, b.length); i++) {
            int x = i < a.length ? a[i] : 0, y = i < b.length ? b[i] : 0;
            if (x != y) return x > y;
        }
        return false;
    }

    private static int[] parts(String v) {
        String core = v == null ? "" : v.trim().replaceFirst("^[vV]", "").split("[-+ ]", 2)[0];
        String[] p = core.split("\\.");
        int[] out = new int[p.length];
        for (int i = 0; i < p.length; i++) {
            try { out[i] = Integer.parseInt(p[i].replaceAll("\\D.*$", "")); } catch (NumberFormatException e) { out[i] = 0; }
        }
        return out;
    }

    static void check(Context c, Checked cb) {
        String server = Sync.serverUrl(c);
        if (server == null) {
            cb.done(null, c.getString(R.string.update_needs_server));
            return;
        }
        Context app = c.getApplicationContext();
        io.execute(() -> {
            try {
                String installed = installedVersion(app);
                Request req = new Request.Builder().url(server + "/api/update/android").build();
                JSONObject o;
                try (Response resp = Net.C.newCall(req).execute()) {
                    if (!resp.isSuccessful() || resp.body() == null) throw new IOException("HTTP " + resp.code());
                    o = new JSONObject(resp.body().string());
                }
                String version = o.getString("version"), url = o.getString("url");
                Info info = isNewer(version, installed) && url.startsWith("https://")
                        ? new Info(version, url, o.optLong("size")) : null;
                Main.H.post(() -> cb.done(info, null));
            } catch (Exception e) {
                Main.H.post(() -> cb.done(null, String.valueOf(e.getMessage())));
            }
        });
    }

    interface Progress { void at(double fraction); }

    /** Blocking; the size is verified if the release states it. */
    static void download(Call call, File to, long expected, Progress p) throws IOException {
        try (Response resp = call.execute()) {
            if (!resp.isSuccessful() || resp.body() == null) throw new IOException("HTTP " + resp.code());
            long total = expected > 0 ? expected : resp.body().contentLength();
            try (InputStream in = resp.body().byteStream(); OutputStream out = new FileOutputStream(to)) {
                byte[] buf = new byte[64 * 1024];
                long done = 0, lastReport = 0;
                for (int n; (n = in.read(buf)) > 0; ) {
                    out.write(buf, 0, n);
                    done += n;
                    if (total > 0 && done - lastReport > total / 100) {
                        lastReport = done;
                        p.at((double) done / total);
                    }
                }
                if (expected > 0 && done != expected) throw new IOException("incomplete download");
            }
        }
    }
}
