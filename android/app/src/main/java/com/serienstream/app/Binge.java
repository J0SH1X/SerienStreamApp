package com.serienstream.app;

import java.util.List;

/**
 * Hand-off between the player and MainActivity for binge mode: at ~80% of an episode the
 * player asks MainActivity to resolve the next episode's hoster links, then extracts the
 * stream of the first one so the next episode starts without the extraction wait.
 */
final class Binge {
    private Binge() {}

    interface Preloader {
        /** Resolve the next episode; calls back on the main thread with its embed URLs (never with an empty list). */
        void preload(Done done);
        /** The player went on to the preloaded episode by itself: make it the current one. */
        void advance();
    }

    interface Done { void onNext(List<String> embedUrls, int season, int episode, String title); }

    /** Set by MainActivity while it is alive. */
    static Preloader preloader;

    private static final long MAX_AGE_MS = 30 * 60 * 1000L;
    private static String embed, stream, referer;
    private static long at;

    static synchronized void putStream(String embedUrl, String streamUrl, String ref) {
        embed = embedUrl;
        stream = streamUrl;
        referer = ref;
        at = System.currentTimeMillis();
    }

    /** The pre-extracted {stream, referer} for this embed URL, consumed on read. */
    static synchronized String[] takeStream(String embedUrl) {
        if (stream == null || !embedUrl.equals(embed) || System.currentTimeMillis() - at > MAX_AGE_MS) return null;
        String[] r = {stream, referer};
        embed = stream = referer = null;
        return r;
    }
}
