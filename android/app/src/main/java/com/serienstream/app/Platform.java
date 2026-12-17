package com.serienstream.app;

import android.app.Activity;
import android.content.Context;

import java.io.File;
import java.io.IOException;

/**
 * What differs between the AndroidX/media3 app (Android 5+) and the framework-only one (2.3 - 4.4).
 * Shared code goes through this and never names a class of the modern side: those live in
 * classes2.dex, which old Android versions do not load.
 */
abstract class Platform {
    static Platform create() {
        if (android.os.Build.VERSION.SDK_INT < 21) return new LegacyPlatform();
        try {
            // by name on purpose: a direct reference would pull the modern UI into classes.dex,
            // and so would a constant string, which the dexer recognizes
            String name = Platform.class.getName().replace("Platform", "ModernPlatform");
            return (Platform) Class.forName(name).newInstance();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    abstract void onAppCreated(App app);

    abstract Class<? extends Activity> mainActivity();

    abstract Extractor extractor(Context c);

    /** The tallest video worth fetching from a stream that comes in several sizes. */
    abstract int maxVideoHeight(Context c);

    /** Puts a video-only and an audio-only file into one MP4, without re-encoding. */
    abstract void mux(File video, File audio, File out) throws IOException;

    /** Makes a finished download playable here; returns its file extension. May replace the contents of file. */
    abstract String finishDownload(File file, String ext) throws IOException;

    /** Re-encodes in to out. Only called if the user picked a format in the settings. */
    abstract Conversion convert(Context c, File in, File out, String format, double keep, Conversion.Callback cb);

    /** The "continue watching" row of Android TV. */
    abstract void updateHomeRow(Context c);
}
