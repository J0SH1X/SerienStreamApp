package com.serienstream.app;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.widget.Toast;

import org.json.JSONObject;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;

/**
 * Best-effort sync of the watch state with the backend (see backend/ in the repo).
 * The app never waits for it: if the server is away, a toast says so once and
 * everything keeps working from local storage until a later sync succeeds.
 */
public final class Sync {
    private Sync() {}

    public interface Result { void done(boolean ok); }

    private static final Handler main = new Handler(Looper.getMainLooper());
    private static final ExecutorService network = Executors.newSingleThreadExecutor();
    private static final OkHttpClient http = new OkHttpClient.Builder()
            .connectTimeout(3, TimeUnit.SECONDS)
            .callTimeout(8, TimeUnit.SECONDS)
            .build();

    private static Runnable onChanged;
    private static boolean warned;
    private static final Runnable pending = () -> run(null);

    /** Called on the main thread when a sync brought in changes from another device. */
    public static void setOnChanged(Runnable r) { onChanged = r; }

    /** Syncs shortly; several calls in a row become one. */
    public static void request() {
        main.removeCallbacks(pending);
        main.postDelayed(pending, 500);
    }

    /** The backend's base URL without a trailing slash, or null when no server is set (sync off). */
    public static String serverUrl(Context c) {
        String url = Prefs.syncUrl(c).trim();
        if (url.isEmpty()) return null;
        if (!url.contains("://")) url = "http://" + url;
        return url.replaceAll("/+$", "");
    }

    /** Syncs immediately. Main thread only. An empty server address turns sync off. */
    public static void run(Result result) {
        Context c = App.get();
        String url = serverUrl(c);
        String profile = Prefs.syncProfile(c);
        if (url == null) {
            if (result != null) result.done(false);
            return;
        }
        String endpoint = url + "/api/sync/" + profile;
        String body;
        try {
            body = Prefs.exportState(c).toString();
        } catch (Exception e) {
            finish(c, result, false);
            return;
        }
        network.execute(() -> {
            try {
                Request request = new Request.Builder().url(endpoint)
                        .post(RequestBody.create(MediaType.get("application/json"), body))
                        .build();
                JSONObject remote;
                try (Response response = http.newCall(request).execute()) {
                    if (!response.isSuccessful() || response.body() == null) {
                        throw new java.io.IOException("HTTP " + response.code());
                    }
                    remote = new JSONObject(response.body().string());
                }
                main.post(() -> {
                    try {
                        // the profile may have been switched while we were waiting
                        if (profile.equals(Prefs.syncProfile(c)) && Prefs.importState(c, remote)) {
                            if (onChanged != null) onChanged.run();
                            App.get().platform().updateHomeRow(c);
                        }
                        finish(c, result, true);
                    } catch (Exception e) {
                        finish(c, result, false);
                    }
                });
            } catch (Exception e) { // also covers a malformed address
                main.post(() -> finish(c, result, false));
            }
        });
    }

    private static void finish(Context c, Result result, boolean ok) {
        if (result != null) { // the caller reports it; background jobs stay silent
            result.done(ok);
            return;
        }
        if (!ok && !warned) Toast.makeText(c, R.string.sync_unavailable, Toast.LENGTH_LONG).show();
        warned = !ok;
    }
}
