package com.serienstream.app;

import android.app.Activity;
import android.content.Context;
import android.content.res.Configuration;
import android.content.res.Resources;
import android.os.Build;
import android.util.DisplayMetrics;

import java.io.File;
import java.io.IOException;
import java.util.Locale;

/** Android 2.3 - 4.4: framework widgets, MediaPlayer, and nothing from a library that needs more. */
final class LegacyPlatform extends Platform {
    @Override void onAppCreated(App app) { applyLocale(app); }

    /** Switches the resources to the language chosen in the app; the system resets this on rotation. */
    static void applyLocale(Context c) {
        Resources r = c.getResources();
        Configuration cfg = new Configuration(r.getConfiguration());
        cfg.locale = new Locale(Prefs.lang(c));
        r.updateConfiguration(cfg, r.getDisplayMetrics());
    }

    @Override Class<? extends Activity> mainActivity() { return LegacyMainActivity.class; }

    @Override Extractor extractor(Context c) { return new HosterExtractor(c); }

    /** About what the display can show, as these devices often decode no more than that. */
    @Override int maxVideoHeight(Context c) {
        DisplayMetrics m = c.getResources().getDisplayMetrics();
        int side = Math.min(m.widthPixels, m.heightPixels);
        if (Build.VERSION.SDK_INT < 14) return Math.max(480, Math.min(720, side));
        return Math.max(720, Math.min(1080, side));
    }

    @Override void mux(File video, File audio, File out) throws IOException { Mp4Writer.remux(out, video, audio); }

    /** These MediaPlayers cannot seek in a transport stream file, and know no fragmented MP4. */
    @Override String finishDownload(File file, String ext) throws IOException {
        if (!ext.equals("ts") && !(ext.equals("mp4") && Mp4Writer.isFragmented(file))) return ext;
        File mp4 = new File(file.getPath() + ".mp4");
        try {
            Mp4Writer.remux(mp4, file);
            if (!file.delete() || !mp4.renameTo(file)) throw new IOException("cannot replace " + file);
        } finally {
            mp4.delete();
        }
        return "mp4";
    }

    @Override Conversion convert(Context c, File in, File out, String format, double keep, Conversion.Callback cb) {
        throw new UnsupportedOperationException(); // no setting for it here, so never asked for
    }

    @Override void updateHomeRow(Context c) {} // Android TV only exists from 5.0 on
}
