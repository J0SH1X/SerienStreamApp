package com.serienstream.app;

import android.app.Application;
import android.content.res.Configuration;

import java.util.concurrent.Executors;

public class App extends Application {

    private static App instance;
    private final SerienStreamApi api = new SerienStreamApi();
    private final Platform platform = Platform.create();

    public static App get() { return instance; }
    public SerienStreamApi getApi() { return api; }
    Platform platform() { return platform; }

    @Override
    public void onCreate() {
        super.onCreate();
        instance = this;
        platform.onAppCreated(this);

        if (Prefs.hasCredentials(this)) {
            Executors.newSingleThreadExecutor().execute(() -> {
                try {
                    api.login(Prefs.email(this), Prefs.password(this));
                } catch (Exception ignored) {}
            });
        }
    }

    @Override
    public void onConfigurationChanged(Configuration c) {
        super.onConfigurationChanged(c);
        // before Android 5 nothing else keeps the language chosen in the app
        if (platform instanceof LegacyPlatform) LegacyPlatform.applyLocale(this);
    }
}
