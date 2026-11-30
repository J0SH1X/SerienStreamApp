package com.serienstream.app;

import android.app.Application;

import androidx.appcompat.app.AppCompatDelegate;
import androidx.core.os.LocaleListCompat;

import java.util.concurrent.Executors;

public class App extends Application {

    private static App instance;
    private final SerienStreamApi api = new SerienStreamApi();

    public static App get() { return instance; }
    public SerienStreamApi getApi() { return api; }

    @Override
    public void onCreate() {
        super.onCreate();
        instance = this;
        if (Tv.is(this)) HomeRowJob.schedule(this);
        AppCompatDelegate.setApplicationLocales(LocaleListCompat.forLanguageTags(Prefs.lang(this)));

        if (Prefs.hasCredentials(this)) {
            Executors.newSingleThreadExecutor().execute(() -> {
                try {
                    api.login(Prefs.email(this), Prefs.password(this));
                } catch (Exception ignored) {}
            });
        }
    }
}
