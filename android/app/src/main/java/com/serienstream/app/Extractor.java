package com.serienstream.app;

/** Finds the actual video URL behind a hoster's embed page. One use per object; callbacks on the main thread. */
interface Extractor {
    interface Callback {
        void onStreamFound(String url);
        void onError(String message);
    }

    void extract(String embedUrl, Callback callback);

    /** URL of the page the stream was found on (used for Referer/Origin), or null. */
    String getPageUrl();

    void destroy();
}
