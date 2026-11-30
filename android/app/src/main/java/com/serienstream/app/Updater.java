package com.serienstream.app;

import android.app.Activity;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInstaller;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.widget.ProgressBar;
import android.widget.Toast;

import androidx.appcompat.app.AlertDialog;

import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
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
    private static final class Main { static final Handler H = new Handler(Looper.getMainLooper()); }
    private static final ExecutorService io = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "updater");
        t.setPriority(Thread.MIN_PRIORITY); // never compete with the list for the CPU
        return t;
    });

    /** Built on the updater thread on first use: setting up OkHttp/TLS is not free on old devices. */
    private static final class Net {
        static final OkHttpClient C = new OkHttpClient.Builder()
                .connectTimeout(5, TimeUnit.SECONDS)
                .readTimeout(30, TimeUnit.SECONDS)
                .build();
    }

    /** How long after start the automatic check waits, so the series list comes first. */
    private static final long STARTUP_DELAY_MS = 5000;

    /** An update the user wants, waiting for "install unknown apps" to be allowed. */
    private static Info waitingForPermission;
    /** Asked once per app start, not on every return to the list. */
    private static boolean offeredThisRun;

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

    /**
     * On app start: a few seconds later, checks in the background and, if there is a newer
     * version, offers it. Nothing here runs before the series list is up.
     */
    static void offerIfAvailable(Activity a) {
        if (offeredThisRun) return;
        offeredThisRun = true;
        Main.H.postDelayed(() -> {
            if (a.isFinishing() || a.isDestroyed() || Sync.serverUrl(a) == null) return;
            check(a, (info, error) -> {
                if (info != null && !a.isFinishing() && !a.isDestroyed()) offer(a, info);
            });
        }, STARTUP_DELAY_MS);
    }

    /** From settings: says what it found either way. */
    static void checkNow(Activity a) {
        Toast.makeText(a, R.string.update_checking, Toast.LENGTH_SHORT).show();
        check(a, (info, error) -> {
            if (a.isFinishing() || a.isDestroyed()) return;
            if (info != null) offer(a, info);
            else if (error != null) Toast.makeText(a, a.getString(R.string.update_failed, error), Toast.LENGTH_LONG).show();
            else Toast.makeText(a, a.getString(R.string.update_none, installedVersion(a)), Toast.LENGTH_LONG).show();
        });
    }

    static void offer(Activity a, Info info) {
        AlertDialog d = new AlertDialog.Builder(a)
                .setTitle(R.string.update_title)
                .setMessage(a.getString(R.string.update_message, info.version, installedVersion(a)))
                .setPositiveButton(R.string.update_install, (x, w) -> install(a, info))
                .setNegativeButton(R.string.update_later, null)
                .show();
        d.getButton(AlertDialog.BUTTON_POSITIVE).requestFocus();
    }

    /** Call from onResume: continues an update that was waiting for the "unknown apps" permission. */
    static void resume(Activity a) {
        Info info = waitingForPermission;
        if (info != null && a.getPackageManager().canRequestPackageInstalls()) {
            waitingForPermission = null;
            install(a, info);
        }
    }

    static void install(Activity a, Info info) {
        if (!a.getPackageManager().canRequestPackageInstalls()) {
            waitingForPermission = info;
            Toast.makeText(a, R.string.update_allow_unknown, Toast.LENGTH_LONG).show();
            try {
                a.startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:" + a.getPackageName())));
            } catch (Exception e) { // some TV builds have no such screen
                waitingForPermission = null;
                Toast.makeText(a, a.getString(R.string.update_failed, e.getMessage()), Toast.LENGTH_LONG).show();
            }
            return;
        }

        ProgressBar bar = new ProgressBar(a, null, android.R.attr.progressBarStyleHorizontal);
        bar.setIndeterminate(info.size <= 0);
        bar.setMax(1000);
        int pad = (int) (24 * a.getResources().getDisplayMetrics().density);
        bar.setPadding(pad, pad / 2, pad, 0);
        Call[] call = new Call[1]; // made on the updater thread
        boolean[] cancelled = new boolean[1];
        AlertDialog progress = new AlertDialog.Builder(a)
                .setTitle(a.getString(R.string.update_downloading, info.version))
                .setView(bar)
                .setNegativeButton(android.R.string.cancel, (x, w) -> {
                    synchronized (call) {
                        cancelled[0] = true;
                        if (call[0] != null) call[0].cancel();
                    }
                })
                .setCancelable(false)
                .show();

        File apk = new File(a.getCacheDir(), "update.apk");
        Context app = a.getApplicationContext();
        io.execute(() -> {
            try {
                synchronized (call) {
                    if (cancelled[0]) return;
                    call[0] = Net.C.newCall(new Request.Builder().url(info.url).build());
                }
                download(call[0], apk, info.size, fraction -> Main.H.post(() -> bar.setProgress((int) (fraction * 1000))));
                Main.H.post(progress::dismiss);
                startSession(app, apk); // the system now asks the user to confirm
            } catch (Exception e) {
                apk.delete();
                Main.H.post(() -> {
                    progress.dismiss();
                    if (!cancelled[0])
                        Toast.makeText(app, app.getString(R.string.update_failed, e.getMessage()), Toast.LENGTH_LONG).show();
                });
            }
        });
    }

    private interface Progress { void at(double fraction); }

    private static void download(Call call, File to, long expected, Progress p) throws IOException {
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

    private static void startSession(Context c, File apk) throws IOException {
        PackageInstaller installer = c.getPackageManager().getPackageInstaller();
        PackageInstaller.SessionParams params =
                new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
        params.setAppPackageName(c.getPackageName());
        params.setSize(apk.length());
        if (Build.VERSION.SDK_INT >= 31) {
            // no prompt where the system allows it (we installed ourselves before); otherwise it asks
            params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED);
        }
        int id = installer.createSession(params);
        try (PackageInstaller.Session session = installer.openSession(id)) {
            try (InputStream in = new FileInputStream(apk); OutputStream out = session.openWrite("app.apk", 0, apk.length())) {
                byte[] buf = new byte[64 * 1024];
                for (int n; (n = in.read(buf)) > 0; ) out.write(buf, 0, n);
                session.fsync(out);
            }
            int flags = PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 31 ? PendingIntent.FLAG_MUTABLE : 0);
            PendingIntent done = PendingIntent.getBroadcast(c, id,
                    new Intent(c, UpdateReceiver.class).setPackage(c.getPackageName()), flags);
            session.commit(done.getIntentSender());
        } catch (IOException | RuntimeException e) {
            installer.abandonSession(id);
            throw e;
        } finally {
            apk.delete(); // the session has its own copy
        }
    }
}
