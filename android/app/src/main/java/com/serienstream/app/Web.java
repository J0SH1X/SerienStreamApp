package com.serienstream.app;

import android.net.Uri;

/** What the hosters expect to see in requests for their pages and videos. */
final class Web {
    private Web() {}

    static final String UA = "Mozilla/5.0 (Linux; Android 14; SM-S926B) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36";
    static final String FALLBACK_REFERER = "https://arianathankspecial.com/";

    static String refererFor(String pageUrl, String embedUrl) {
        for (String u : new String[]{pageUrl, embedUrl}) {
            try {
                Uri p = Uri.parse(u);
                if (p.getScheme() != null && p.getHost() != null) return p.getScheme() + "://" + p.getHost() + "/";
            } catch (Exception ignored) {}
        }
        return FALLBACK_REFERER;
    }
}
