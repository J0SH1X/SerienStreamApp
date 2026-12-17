package com.serienstream.app;

import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.widget.Button;
import android.widget.EditText;
import android.widget.RadioGroup;
import android.widget.TextView;
import android.widget.Toast;

/** Settings on Android 2.3 - 4.4: the same as SettingsActivity, except re-encoding of downloads. */
public class LegacySettingsActivity extends LegacyActivity {
    private EditText syncUrl, syncProfile;

    private static String text(EditText e) { return e.getText().toString(); }

    private void saveSync() { Prefs.setSync(this, text(syncUrl), text(syncProfile)); }

    private void toast(String s) { Toast.makeText(this, s, Toast.LENGTH_LONG).show(); }

    @Override
    protected void onPause() {
        super.onPause();
        saveSync();
    }

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        setContentView(R.layout.legacy_settings);
        icon(R.id.back, LegacyIcon.Shape.BACK, 24, this::finish);

        RadioGroup lang = (RadioGroup) findViewById(R.id.langGroup);
        lang.check(Prefs.isGerman(this) ? R.id.langDe : R.id.langEn);
        lang.setOnCheckedChangeListener((g, id) -> {
            String l = id == R.id.langDe ? "de" : "en";
            if (l.equals(Prefs.lang(this))) return;
            Prefs.setLang(this, l);
            LegacyPlatform.applyLocale(App.get());
            finish(); // recreate() needs Android 3; the main screen rebuilds itself in onResume
            startActivity(new Intent(this, LegacySettingsActivity.class));
        });

        RadioGroup player = (RadioGroup) findViewById(R.id.playerGroup);
        player.check(Prefs.isExternalPlayer(this) ? R.id.playerExternal : R.id.playerInternal);
        player.setOnCheckedChangeListener((g, id) -> Prefs.setExternalPlayer(this, id == R.id.playerExternal));

        syncUrl = (EditText) findViewById(R.id.syncUrl);
        syncProfile = (EditText) findViewById(R.id.syncProfile);
        syncUrl.setText(Prefs.syncUrl(this));
        syncProfile.setText(Prefs.syncProfile(this));
        findViewById(R.id.syncButton).setOnClickListener(v -> {
            saveSync();
            syncProfile.setText(Prefs.syncProfile(this)); // show the cleaned-up name
            if (Prefs.syncUrl(this).length() == 0) toast(getString(R.string.sync_off));
            else Sync.run(ok -> toast(getString(ok ? R.string.sync_ok : R.string.sync_unavailable)));
        });
        Button update = (Button) findViewById(R.id.updateButton);
        update.setText(getString(R.string.update_check, Updater.installedVersion(this)));
        update.setOnClickListener(v -> {
            saveSync(); // a just-typed server address counts
            LegacyUpdateUi.checkNow(this);
        });

        TextView status = (TextView) findViewById(R.id.loginStatus);
        EditText email = (EditText) findViewById(R.id.email), password = (EditText) findViewById(R.id.password);
        Button login = (Button) findViewById(R.id.loginButton);
        status.setText(App.get().getApi().isLoggedIn() ? R.string.logged_in : R.string.not_logged_in);
        email.setText(Prefs.email(this));
        login.setOnClickListener(v -> {
            String e = text(email).trim(), p = text(password);
            if (e.length() == 0 || p.length() == 0) return;
            login.setEnabled(false);
            Handler h = new Handler();
            new Thread(() -> {
                boolean ok = false;
                String error = null;
                try {
                    ok = App.get().getApi().login(e, p);
                } catch (Exception x) {
                    error = String.valueOf(x.getMessage());
                }
                boolean success = ok;
                String failed = error;
                h.post(() -> {
                    login.setEnabled(true);
                    if (success) Prefs.setCredentials(this, e, p);
                    if (failed == null) status.setText(success ? R.string.logged_in : R.string.not_logged_in);
                    toast(failed != null ? getString(R.string.error_fmt, failed)
                            : getString(success ? R.string.login_success : R.string.login_failed));
                });
            }).start();
        });
    }
}
