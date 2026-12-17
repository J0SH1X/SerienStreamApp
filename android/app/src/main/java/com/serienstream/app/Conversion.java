package com.serienstream.app;

/** A running re-encode of a downloaded file. */
interface Conversion {
    interface Callback {
        void onProgress(double fraction);
        /** ok is false if the conversion failed; the output must not be used then. */
        void onDone(boolean ok);
    }

    void cancel();
}
