package com.serienstream.app;

import android.app.Activity;
import android.content.Context;
import android.os.Build;

import androidx.annotation.Keep;
import androidx.annotation.RequiresApi;
import androidx.appcompat.app.AppCompatDelegate;
import androidx.core.os.LocaleListCompat;

import java.io.File;
import java.io.IOException;

/** Android 5 and up. Created by name in Platform.create(). */
@Keep
@RequiresApi(21)
final class ModernPlatform extends Platform {
    @Override void onAppCreated(App app) {
        if (Build.VERSION.SDK_INT >= 26 && Tv.is(app)) HomeRowJob.schedule(app);
        AppCompatDelegate.setApplicationLocales(LocaleListCompat.forLanguageTags(Prefs.lang(app)));
    }

    @Override Class<? extends Activity> mainActivity() { return MainActivity.class; }

    @Override Extractor extractor(Context c) { return new StreamExtractor(c); }

    @Override int maxVideoHeight(Context c) { return Integer.MAX_VALUE; }

    @Override void mux(File video, File audio, File out) throws IOException { Mp4Muxer.mux(video, audio, out); }

    @Override String finishDownload(File file, String ext) { return ext; }

    @Override Conversion convert(Context c, File in, File out, String format, double keep, Conversion.Callback cb) {
        Converter converter = new Converter();
        converter.start(c, in, out, format, keep, cb);
        return converter;
    }

    @Override void updateHomeRow(Context c) {
        if (Build.VERSION.SDK_INT >= 26) HomeRow.update(c);
    }
}
