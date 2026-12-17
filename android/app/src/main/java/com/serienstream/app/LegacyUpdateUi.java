package com.serienstream.app;

import android.app.AlertDialog;
import android.app.ProgressDialog;
import android.content.Intent;
import android.net.Uri;
import android.widget.Toast;

import java.io.File;

import okhttp3.Call;
import okhttp3.Request;

/** Android 2.3 - 4.4: offers an update found by Updater and opens it in the system's installer. */
final class LegacyUpdateUi {
    private LegacyUpdateUi() {}

    private static boolean offeredThisRun;

    static void offerIfAvailable(LegacyActivity a) {
        if (offeredThisRun) return;
        offeredThisRun = true;
        Updater.Main.H.postDelayed(() -> { // the series list comes first
            if (a.gone() || Sync.serverUrl(a) == null) return;
            Updater.check(a, (info, error) -> {
                if (info != null && !a.gone()) offer(a, info);
            });
        }, 5000);
    }

    /** From settings: says what it found either way. */
    static void checkNow(LegacyActivity a) {
        Toast.makeText(a, R.string.update_checking, Toast.LENGTH_SHORT).show();
        Updater.check(a, (info, error) -> {
            if (a.gone()) return;
            if (info != null) offer(a, info);
            else Toast.makeText(a, error != null ? a.getString(R.string.update_failed, error)
                    : a.getString(R.string.update_none, Updater.installedVersion(a)), Toast.LENGTH_LONG).show();
        });
    }

    private static void offer(LegacyActivity a, Updater.Info info) {
        new AlertDialog.Builder(a)
                .setTitle(R.string.update_title)
                .setMessage(a.getString(R.string.update_message, info.version, Updater.installedVersion(a)))
                .setPositiveButton(R.string.update_install, (d, w) -> install(a, info))
                .setNegativeButton(R.string.update_later, null)
                .show();
    }

    private static void install(LegacyActivity a, Updater.Info info) {
        File dir = a.getExternalCacheDir(); // the installer cannot read our internal storage
        if (dir == null) {
            Toast.makeText(a, a.getString(R.string.update_failed, a.getString(R.string.download_err_storage)), Toast.LENGTH_LONG).show();
            return;
        }
        File apk = new File(dir, "update.apk");
        Call call = Updater.Net.C.newCall(new Request.Builder().url(info.url).build());
        ProgressDialog p = new ProgressDialog(a);
        p.setTitle(a.getString(R.string.update_downloading, info.version));
        p.setProgressStyle(ProgressDialog.STYLE_HORIZONTAL);
        p.setMax(100);
        p.setCancelable(false);
        p.setButton(AlertDialog.BUTTON_NEGATIVE, a.getString(android.R.string.cancel), (d, w) -> new Thread(call::cancel).start());
        p.show();
        Updater.io.execute(() -> {
            String error = null;
            try {
                Updater.download(call, apk, info.size, f -> Updater.Main.H.post(() -> p.setProgress((int) (f * 100))));
            } catch (Exception e) {
                apk.delete();
                error = String.valueOf(e.getMessage());
            }
            String failed = error;
            Updater.Main.H.post(() -> {
                if (a.gone()) return;
                p.dismiss();
                if (call.isCanceled()) return;
                if (failed != null) {
                    Toast.makeText(a, a.getString(R.string.update_failed, failed), Toast.LENGTH_LONG).show();
                    return;
                }
                a.startActivity(new Intent(Intent.ACTION_VIEW)
                        .setDataAndType(Uri.fromFile(apk), "application/vnd.android.package-archive"));
            });
        });
    }
}
