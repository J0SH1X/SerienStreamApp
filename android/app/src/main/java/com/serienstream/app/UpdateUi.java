package com.serienstream.app;

import android.app.Activity;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInstaller;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;
import android.widget.ProgressBar;
import android.widget.Toast;

import androidx.annotation.RequiresApi;
import androidx.appcompat.app.AlertDialog;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;

import okhttp3.Call;
import okhttp3.Request;

/** Android 5+: offers an update found by Updater and installs it through the PackageInstaller. */
@RequiresApi(21)
final class UpdateUi {
    private UpdateUi() {}

    /** How long after start the automatic check waits, so the series list comes first. */
    private static final long STARTUP_DELAY_MS = 5000;

    /** An update the user wants, waiting for "install unknown apps" to be allowed. */
    private static Updater.Info waitingForPermission;
    /** Asked once per app start, not on every return to the list. */
    private static boolean offeredThisRun;

    /**
     * On app start: a few seconds later, checks in the background and, if there is a newer
     * version, offers it. Nothing here runs before the series list is up.
     */
    static void offerIfAvailable(Activity a) {
        if (offeredThisRun) return;
        offeredThisRun = true;
        Updater.Main.H.postDelayed(() -> {
            if (a.isFinishing() || a.isDestroyed() || Sync.serverUrl(a) == null) return;
            Updater.check(a, (info, error) -> {
                if (info != null && !a.isFinishing() && !a.isDestroyed()) offer(a, info);
            });
        }, STARTUP_DELAY_MS);
    }

    /** From settings: says what it found either way. */
    static void checkNow(Activity a) {
        Toast.makeText(a, R.string.update_checking, Toast.LENGTH_SHORT).show();
        Updater.check(a, (info, error) -> {
            if (a.isFinishing() || a.isDestroyed()) return;
            if (info != null) offer(a, info);
            else if (error != null) Toast.makeText(a, a.getString(R.string.update_failed, error), Toast.LENGTH_LONG).show();
            else Toast.makeText(a, a.getString(R.string.update_none, Updater.installedVersion(a)), Toast.LENGTH_LONG).show();
        });
    }

    static void offer(Activity a, Updater.Info info) {
        AlertDialog d = new AlertDialog.Builder(a)
                .setTitle(R.string.update_title)
                .setMessage(a.getString(R.string.update_message, info.version, Updater.installedVersion(a)))
                .setPositiveButton(R.string.update_install, (x, w) -> install(a, info))
                .setNegativeButton(R.string.update_later, null)
                .show();
        d.getButton(AlertDialog.BUTTON_POSITIVE).requestFocus();
    }

    /** Call from onResume: continues an update that was waiting for the "unknown apps" permission. */
    static void resume(Activity a) {
        Updater.Info info = waitingForPermission;
        if (info != null && mayInstall(a)) {
            waitingForPermission = null;
            install(a, info);
        }
    }

    static void install(Activity a, Updater.Info info) {
        if (!mayInstall(a)) {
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
        Updater.io.execute(() -> {
            try {
                synchronized (call) {
                    if (cancelled[0]) return;
                    call[0] = Updater.Net.C.newCall(new Request.Builder().url(info.url).build());
                }
                Updater.download(call[0], apk, info.size, fraction -> Updater.Main.H.post(() -> bar.setProgress((int) (fraction * 1000))));
                Updater.Main.H.post(progress::dismiss);
                startSession(app, apk); // the system now asks the user to confirm
            } catch (Exception e) {
                apk.delete();
                Updater.Main.H.post(() -> {
                    progress.dismiss();
                    if (!cancelled[0])
                        Toast.makeText(app, app.getString(R.string.update_failed, e.getMessage()), Toast.LENGTH_LONG).show();
                });
            }
        });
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

    /** Per app since Android 8; before that the installer itself sends the user to the global setting. */
    private static boolean mayInstall(Activity a) {
        return Build.VERSION.SDK_INT < 26 || a.getPackageManager().canRequestPackageInstalls();
    }
}
