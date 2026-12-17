package com.serienstream.app;

import android.app.Activity;
import android.content.res.Configuration;
import android.os.Bundle;
import android.widget.ImageView;

/** Base of the Android 2.3 - 4.4 screens: keeps the language chosen in the app. */
abstract class LegacyActivity extends Activity {
    static final int WHITE = 0xFFFFFFFF, ACCENT = 0xFFFF6B35;

    /** Activity.isDestroyed() only exists since 4.2. */
    boolean destroyed;

    boolean gone() { return destroyed || isFinishing(); }

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        LegacyPlatform.applyLocale(this);
    }

    @Override
    public void onConfigurationChanged(Configuration c) {
        super.onConfigurationChanged(c);
        LegacyPlatform.applyLocale(this);
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        destroyed = true;
    }

    ImageView icon(int id, LegacyIcon.Shape shape, int sizeDp, Runnable onClick) {
        ImageView v = (ImageView) findViewById(id);
        v.setImageDrawable(new LegacyIcon(this, shape, sizeDp, WHITE));
        v.setOnClickListener(x -> onClick.run());
        return v;
    }
}
