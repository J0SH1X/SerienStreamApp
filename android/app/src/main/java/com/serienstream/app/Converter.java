package com.serienstream.app;

import android.content.Context;
import android.media.MediaCodecInfo;
import android.media.MediaCodecList;
import android.media.MediaMetadataRetriever;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import androidx.media3.common.MediaItem;
import androidx.media3.transformer.Composition;
import androidx.media3.transformer.DefaultEncoderFactory;
import androidx.media3.transformer.ExportException;
import androidx.media3.transformer.ExportResult;
import androidx.media3.transformer.ProgressHolder;
import androidx.media3.transformer.Transformer;
import androidx.media3.transformer.VideoEncoderSettings;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/** Re-encodes a downloaded episode with one of the device's hardware video encoders. Main thread only. */
@androidx.annotation.OptIn(markerClass = androidx.media3.common.util.UnstableApi.class)
final class Converter {
    private static final String TAG = "Converter";

    interface Callback {
        void onProgress(double fraction);
        /** ok is false if the conversion failed; out must not be used then. */
        void onDone(boolean ok);
    }

    /** The formats worth offering: the ones this device can encode in hardware. Best first. */
    static List<String> available() {
        List<String> out = new ArrayList<>();
        for (String mime : new String[]{"video/av01", "video/hevc", "video/avc"}) {
            // the MP4 writer only takes AV1 from Android 14 on
            if (mime.equals("video/av01") && Build.VERSION.SDK_INT < 34) continue;
            if (hasHardwareEncoder(mime)) out.add(mime);
        }
        return out;
    }

    private static boolean hasHardwareEncoder(String mime) {
        for (MediaCodecInfo info : new MediaCodecList(MediaCodecList.REGULAR_CODECS).getCodecInfos()) {
            if (!info.isEncoder()) continue;
            boolean hardware;
            if (Build.VERSION.SDK_INT >= 29) {
                hardware = info.isHardwareAccelerated();
            } else {
                String n = info.getName();
                hardware = !n.startsWith("OMX.google.") && !n.startsWith("c2.android.");
            }
            if (!hardware) continue;
            for (String t : info.getSupportedTypes()) if (t.equalsIgnoreCase(mime)) return true;
        }
        return false;
    }

    static String label(String mime) {
        switch (mime) {
            case "video/av01": return "AV1";
            case "video/hevc": return "HEVC (H.265)";
            default: return "H.264";
        }
    }

    /** Video bitrate to aim for, given the source file and the fraction of its bitrate to keep. */
    static int targetBitrate(long bytes, long durationMs, double keep) {
        if (durationMs <= 0) return 900_000;
        long video = bytes * 8000 / durationMs - 200_000; // minus roughly the audio
        return (int) Math.max(250_000, Math.min(20_000_000, video * keep));
    }

    private final Handler main = new Handler(Looper.getMainLooper());
    private Transformer transformer;
    private Callback callback;

    private final Runnable poll = new Runnable() {
        @Override public void run() {
            if (transformer == null) return;
            ProgressHolder p = new ProgressHolder();
            if (transformer.getProgress(p) == Transformer.PROGRESS_STATE_AVAILABLE) callback.onProgress(p.progress / 100.0);
            main.postDelayed(this, 1000);
        }
    };

    void start(Context c, File in, File out, String mime, double keep, Callback cb) {
        callback = cb;
        long durationMs = 0;
        MediaMetadataRetriever r = new MediaMetadataRetriever();
        try {
            r.setDataSource(in.getPath());
            String d = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION);
            if (d != null) durationMs = Long.parseLong(d);
        } catch (RuntimeException e) {
            Log.w(TAG, "no duration", e);
        } finally {
            try { r.release(); } catch (IOException | RuntimeException ignored) {}
        }
        int bitrate = targetBitrate(in.length(), durationMs, keep);
        Log.i(TAG, "converting to " + mime + " at " + bitrate + " bit/s, " + in.length() + " bytes, " + durationMs + " ms");
        try {
            transformer = new Transformer.Builder(c)
                    .setVideoMimeType(mime)
                    .setEncoderFactory(new DefaultEncoderFactory.Builder(c)
                            .setRequestedVideoEncoderSettings(new VideoEncoderSettings.Builder().setBitrate(bitrate).build())
                            .build())
                    .addListener(new Transformer.Listener() {
                        @Override public void onCompleted(Composition composition, ExportResult result) {
                            finish(true);
                        }
                        @Override public void onError(Composition composition, ExportResult result, ExportException e) {
                            Log.w(TAG, "conversion failed", e);
                            finish(false);
                        }
                    })
                    .build();
            transformer.start(MediaItem.fromUri(Uri.fromFile(in)), out.getPath());
            main.postDelayed(poll, 1000);
        } catch (RuntimeException e) {
            Log.w(TAG, "could not start the conversion", e);
            main.post(() -> finish(false));
        }
    }

    private void finish(boolean ok) {
        main.removeCallbacks(poll);
        transformer = null;
        Callback cb = callback;
        callback = null;
        if (cb != null) cb.onDone(ok);
    }

    void cancel() {
        main.removeCallbacks(poll);
        callback = null;
        if (transformer != null) transformer.cancel();
        transformer = null;
    }
}
