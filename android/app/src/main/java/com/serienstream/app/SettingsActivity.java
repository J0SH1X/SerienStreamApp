package com.serienstream.app;

import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.widget.RadioGroup;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AppCompatActivity;
import androidx.appcompat.app.AppCompatDelegate;
import androidx.core.graphics.Insets;
import androidx.core.os.LocaleListCompat;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;

import com.google.android.material.appbar.MaterialToolbar;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.textfield.TextInputEditText;

import java.util.concurrent.Executors;

public class SettingsActivity extends AppCompatActivity {

    private TextInputEditText syncUrlInput, syncProfileInput;

    private void saveSync() {
        Prefs.setSync(this, String.valueOf(syncUrlInput.getText()), String.valueOf(syncProfileInput.getText()));
    }

    @Override
    protected void onPause() {
        super.onPause();
        saveSync();
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_settings);

        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.settingsRoot), (v, insets) -> {
            Insets bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() | WindowInsetsCompat.Type.displayCutout());
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom);
            return WindowInsetsCompat.CONSUMED;
        });

        MaterialToolbar toolbar = findViewById(R.id.settingsToolbar);
        toolbar.setNavigationIcon(androidx.appcompat.R.drawable.abc_ic_ab_back_material);
        toolbar.setNavigationOnClickListener(v -> finish());

        RadioGroup group = findViewById(R.id.langGroup);
        group.check(Prefs.isGerman(this) ? R.id.langDe : R.id.langEn);
        group.setOnCheckedChangeListener((g, id) -> {
            String lang = id == R.id.langDe ? "de" : "en";
            if (lang.equals(Prefs.lang(this))) return;
            Prefs.setLang(this, lang);
            AppCompatDelegate.setApplicationLocales(LocaleListCompat.forLanguageTags(lang));
        });

        RadioGroup playerGroup = findViewById(R.id.playerGroup);
        playerGroup.check(Prefs.isExternalPlayer(this) ? R.id.playerExternal : R.id.playerInternal);
        playerGroup.setOnCheckedChangeListener((g, id) -> Prefs.setExternalPlayer(this, id == R.id.playerExternal));

        TextView loginStatus = findViewById(R.id.loginStatus);
        TextInputEditText emailInput = findViewById(R.id.emailInput);
        TextInputEditText passwordInput = findViewById(R.id.passwordInput);
        MaterialButton loginButton = findViewById(R.id.loginButton);

        loginStatus.setText(App.get().getApi().isLoggedIn() ? R.string.logged_in : R.string.not_logged_in);
        if (Prefs.hasCredentials(this)) {
            emailInput.setText(Prefs.email(this));
        }

        syncUrlInput = findViewById(R.id.syncUrlInput);
        syncProfileInput = findViewById(R.id.syncProfileInput);
        syncUrlInput.setText(Prefs.syncUrl(this));
        syncProfileInput.setText(Prefs.syncProfile(this));
        MaterialButton syncButton = findViewById(R.id.syncButton);
        syncButton.setOnClickListener(v -> {
            saveSync();
            syncProfileInput.setText(Prefs.syncProfile(this)); // show the cleaned-up name
            if (Prefs.syncUrl(this).isEmpty()) {
                Toast.makeText(this, R.string.sync_off, Toast.LENGTH_SHORT).show();
                return;
            }
            Sync.run(ok -> Toast.makeText(this, ok ? R.string.sync_ok : R.string.sync_unavailable,
                    Toast.LENGTH_LONG).show());
        });

        MaterialButton updateButton = findViewById(R.id.updateButton);
        updateButton.setText(getString(R.string.update_check, Updater.installedVersion(this)));
        updateButton.setOnClickListener(v -> {
            saveSync(); // a just-typed server address counts
            Updater.checkNow(this);
        });

        loginButton.setOnClickListener(v -> {
            String email = emailInput.getText() != null ? emailInput.getText().toString().trim() : "";
            String pass = passwordInput.getText() != null ? passwordInput.getText().toString() : "";
            if (email.isEmpty() || pass.isEmpty()) return;
            loginButton.setEnabled(false);
            Handler h = new Handler(Looper.getMainLooper());
            Executors.newSingleThreadExecutor().execute(() -> {
                try {
                    boolean ok = App.get().getApi().login(email, pass);
                    h.post(() -> {
                        loginButton.setEnabled(true);
                        if (ok) {
                            Prefs.setCredentials(this, email, pass);
                            loginStatus.setText(R.string.logged_in);
                            Toast.makeText(this, R.string.login_success, Toast.LENGTH_SHORT).show();
                        } else {
                            loginStatus.setText(R.string.not_logged_in);
                            Toast.makeText(this, R.string.login_failed, Toast.LENGTH_SHORT).show();
                        }
                    });
                } catch (Exception e) {
                    h.post(() -> {
                        loginButton.setEnabled(true);
                        Toast.makeText(this, getString(R.string.error_fmt, e.getMessage()), Toast.LENGTH_LONG).show();
                    });
                }
            });
        });
    }
}
