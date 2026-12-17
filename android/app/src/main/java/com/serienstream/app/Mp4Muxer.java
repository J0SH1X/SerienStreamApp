package com.serienstream.app;

import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.media.MediaMuxer;
import android.util.Log;

import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;

/** Puts a video-only and an audio-only file (MPEG-TS or fMP4) into one MP4, without re-encoding. */
@androidx.annotation.RequiresApi(21)
final class Mp4Muxer {
    private Mp4Muxer() {}

    static void mux(File video, File audio, File out) throws IOException {
        MediaExtractor v = new MediaExtractor(), a = new MediaExtractor();
        MediaMuxer muxer = null;
        try {
            v.setDataSource(video.getPath());
            a.setDataSource(audio.getPath());
            muxer = new MediaMuxer(out.getPath(), MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
            MediaExtractor[] in = {v, a};
            int[] track = {muxer.addTrack(select(v, "video/")), muxer.addTrack(select(a, "audio/"))};
            muxer.start();

            long base = Long.MAX_VALUE;
            for (MediaExtractor e : in) if (e.getSampleTime() >= 0) base = Math.min(base, e.getSampleTime());
            ByteBuffer buf = ByteBuffer.allocate(8 * 1024 * 1024);
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            while (true) {
                if (Thread.currentThread().isInterrupted()) throw new IOException("cancelled");
                // the track that is further behind goes next, so the file is interleaved
                int pick = -1;
                for (int i = 0; i < 2; i++) {
                    if (in[i].getSampleTrackIndex() < 0) continue;
                    if (pick < 0 || in[i].getSampleTime() < in[pick].getSampleTime()) pick = i;
                }
                if (pick < 0) break;
                int size = in[pick].readSampleData(buf, 0);
                if (size >= 0) {
                    boolean key = (in[pick].getSampleFlags() & MediaExtractor.SAMPLE_FLAG_SYNC) != 0;
                    info.set(0, size, Math.max(0, in[pick].getSampleTime() - base), key ? MediaCodec.BUFFER_FLAG_KEY_FRAME : 0);
                    muxer.writeSampleData(track[pick], buf, info);
                }
                in[pick].advance();
            }
            muxer.stop();
        } catch (RuntimeException e) {
            throw new IOException("muxing failed", e);
        } finally {
            v.release();
            a.release();
            if (muxer != null) {
                try { muxer.release(); } catch (RuntimeException e) { Log.w("Mp4Muxer", e); }
            }
        }
    }

    private static MediaFormat select(MediaExtractor e, String kind) throws IOException {
        for (int i = 0; i < e.getTrackCount(); i++) {
            MediaFormat f = e.getTrackFormat(i);
            String mime = f.getString(MediaFormat.KEY_MIME);
            if (mime != null && mime.startsWith(kind)) {
                e.selectTrack(i);
                Log.i("Mp4Muxer", kind + " track: " + f);
                return f;
            }
        }
        throw new IOException("no " + kind + " track in the downloaded stream");
    }
}
