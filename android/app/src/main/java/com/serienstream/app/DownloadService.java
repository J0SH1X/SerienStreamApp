package com.serienstream.app;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.util.Log;

import androidx.core.app.NotificationCompat;
import androidx.core.app.ServiceCompat;
import androidx.core.content.ContextCompat;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Downloads episodes one after the other, with a progress notification. The video URL is the
 * same one playback uses (hoster link + StreamExtractor); StreamSaver writes it to a file.
 */
public class DownloadService extends Service {
    private static final String TAG = "DownloadService";
    private static final String ACTION_CANCEL = "com.serienstream.app.CANCEL_DOWNLOAD";
    private static final String CH_PROGRESS = "downloads", CH_RESULT = "downloads_done";
    private static final int ID_PROGRESS = 7001, ID_RESULT = 7002;

    private static final class Job {
        String key, slug, series, episodeTitle;
        int season, episode, language;
        List<String> embeds; // hosters still to try
        StreamExtractor extractor;
        StreamSaver saver;
        volatile double fraction = -1; // below 0 until bytes are flowing
        Eta eta = new Eta();
        Converter converter;
        File converting; // output of the running conversion
        int lastError = R.string.download_err_no_link;
    }

    /** Waiting and running jobs, the first one is running. Changed on the main thread only. */
    private static final Map<String, Job> jobs = new LinkedHashMap<>();

    /** Progress in percent of a queued or running download, -1 if there is none. Main thread. */
    static int percentOf(String key) {
        Job j = jobs.get(key);
        return j == null ? -1 : (int) (Math.max(0, j.fraction) * 100);
    }

    static void enqueue(Context c, String slug, String series, int season, int episode,
                        String episodeTitle, int language) {
        ContextCompat.startForegroundService(c, new Intent(c, DownloadService.class)
                .putExtra("slug", slug).putExtra("series", series).putExtra("season", season)
                .putExtra("episode", episode).putExtra("episodeTitle", episodeTitle).putExtra("language", language));
    }

    static void cancel(Context c, String key) {
        if (!jobs.containsKey(key)) return;
        c.startService(new Intent(c, DownloadService.class).setAction(ACTION_CANCEL).putExtra("key", key));
    }

    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newCachedThreadPool();
    private NotificationManager nm;
    private PowerManager.WakeLock wake;
    private Job running;

    // re-posted every second: a notification posted before the permission was granted is dropped
    private final Runnable ticker = new Runnable() {
        @Override public void run() {
            if (running == null) return;
            nm.notify(ID_PROGRESS, progressNotification(running));
            main.postDelayed(this, 1000);
        }
    };

    @Override
    public void onCreate() {
        super.onCreate();
        nm = getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel(CH_PROGRESS,
                getString(R.string.download_channel), NotificationManager.IMPORTANCE_LOW));
        nm.createNotificationChannel(new NotificationChannel(CH_RESULT,
                getString(R.string.download_channel_done), NotificationManager.IMPORTANCE_DEFAULT));
        wake = getSystemService(PowerManager.class).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "SerienStream:download");
        wake.setReferenceCounted(false);
        File[] leftovers = tempDir().listFiles(); // from a run that was killed
        if (leftovers != null) for (File f : leftovers) f.delete();
    }

    private File tempDir() {
        File base = getExternalFilesDir(null);
        File dir = new File(base != null ? base : getCacheDir(), "partial");
        dir.mkdirs();
        return dir;
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent == null) { stopSelf(); return START_NOT_STICKY; }
        if (ACTION_CANCEL.equals(intent.getAction())) {
            Job j = jobs.remove(intent.getStringExtra("key"));
            if (j != null && j == running) {
                stopWork(j);
                running = null;
            }
            next();
            return START_NOT_STICKY;
        }
        Job j = new Job();
        j.slug = intent.getStringExtra("slug");
        j.series = intent.getStringExtra("series");
        j.season = intent.getIntExtra("season", 1);
        j.episode = intent.getIntExtra("episode", 1);
        j.episodeTitle = intent.getStringExtra("episodeTitle");
        j.language = intent.getIntExtra("language", 1);
        j.key = Prefs.seenKey(j.slug, j.season, j.episode);
        if (!jobs.containsKey(j.key)) jobs.put(j.key, j);
        // every startForegroundService must be answered with startForeground
        ServiceCompat.startForeground(this, ID_PROGRESS, progressNotification(running != null ? running : j),
                Build.VERSION.SDK_INT >= 29 ? ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC : 0);
        next();
        return START_NOT_STICKY;
    }

    private void next() {
        if (running != null) return;
        main.removeCallbacks(ticker);
        if (jobs.isEmpty()) {
            if (wake.isHeld()) wake.release();
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE);
            stopSelf();
            return;
        }
        wake.acquire(3 * 60 * 60 * 1000L);
        Job j = running = jobs.values().iterator().next();
        main.post(ticker);
        io.execute(() -> {
            List<String> embeds = new ArrayList<>();
            try {
                SerienStreamApi api = App.get().getApi();
                for (SerienStreamApi.HosterLink h : api.getHosterLinks(j.slug, j.season, j.episode)) {
                    if (h.languageId != j.language) continue;
                    try {
                        embeds.add(api.resolveStreamUrl(h.playUrl));
                    } catch (IOException e) {
                        Log.w(TAG, "could not resolve " + h.provider, e);
                    }
                }
            } catch (Exception e) {
                Log.w(TAG, "hoster lookup failed", e);
                j.lastError = R.string.download_err_network;
            }
            main.post(() -> {
                if (running != j) return; // cancelled meanwhile
                j.embeds = embeds;
                tryNextHoster(j);
            });
        });
    }

    private void tryNextHoster(Job j) {
        if (running != j) return;
        if (j.embeds.isEmpty()) {
            finish(j, getString(R.string.download_failed, getString(j.lastError)));
            return;
        }
        String embed = j.embeds.remove(0);
        Log.i(TAG, "extracting " + embed);
        j.fraction = -1;
        j.extractor = new StreamExtractor(this);
        StreamExtractor ex = j.extractor;
        ex.extract(embed, new StreamExtractor.Callback() {
            @Override public void onStreamFound(String url) {
                if (running != j || j.extractor != ex) return;
                j.extractor = null;
                transfer(j, url, PlayerActivity.refererFor(ex.getPageUrl(), embed));
            }

            @Override public void onError(String message) {
                if (running != j || j.extractor != ex) return;
                Log.w(TAG, "no stream: " + message);
                j.extractor = null;
                tryNextHoster(j);
            }
        });
    }

    private void transfer(Job j, String url, String referer) {
        Log.i(TAG, "saving " + url);
        StreamSaver saver = j.saver = new StreamSaver(referer, PlayerActivity.UA);
        File temp = new File(tempDir(), System.nanoTime() + ".part");
        io.execute(() -> {
            try {
                String ext = saver.save(url, temp, Mp4Muxer::mux, f -> j.fraction = f);
                main.post(() -> {
                    if (running != j) { temp.delete(); return; }
                    String format = Prefs.convertTo(this);
                    if (format.isEmpty()) publish(j, temp, ext, R.string.download_done);
                    else convert(j, temp, ext, format);
                });
            } catch (IOException | RuntimeException e) {
                temp.delete();
                Log.w(TAG, "transfer failed", e);
                main.post(() -> {
                    if (running != j) return;
                    j.lastError = R.string.download_err_transfer;
                    tryNextHoster(j);
                });
            }
        });
    }

    /** Re-encodes the downloaded file. Whatever goes wrong here, the original is kept. */
    private void convert(Job j, File original, String ext, String format) {
        File out = new File(tempDir(), System.nanoTime() + ".converted");
        j.converting = out;
        j.fraction = 0;
        j.eta = new Eta();
        j.converter = new Converter();
        j.converter.start(this, original, out, format, Prefs.convertKeep(this), new Converter.Callback() {
            @Override public void onProgress(double fraction) {
                j.fraction = fraction;
            }

            @Override public void onDone(boolean ok) {
                j.converter = null;
                if (running != j) { original.delete(); out.delete(); return; }
                Log.i(TAG, "conversion ok=" + ok + ", " + original.length() + " -> " + out.length() + " bytes");
                if (ok && out.length() > 0 && out.length() < original.length()) {
                    original.delete();
                    publish(j, out, "mp4", R.string.download_done);
                } else {
                    out.delete();
                    publish(j, original, ext, ok ? R.string.download_done_not_smaller : R.string.download_done_not_converted);
                }
            }
        });
    }

    private void publish(Job j, File file, String ext, int message) {
        io.execute(() -> {
            String text;
            try {
                Downloads.publish(this, file, j.key,
                        Downloads.relativePath(j.series, j.season, j.episode, j.episodeTitle, ext));
                text = getString(message);
            } catch (IOException e) {
                Log.w(TAG, "could not save the file", e);
                file.delete();
                text = getString(R.string.download_failed, getString(R.string.download_err_storage));
            }
            String result = text;
            main.post(() -> finish(j, result));
        });
    }

    private void stopWork(Job j) {
        if (j.converter != null) {
            j.converter.cancel();
            j.converter = null;
            File[] temps = tempDir().listFiles();
            if (temps != null) for (File f : temps) f.delete(); // one job at a time: these are all its files
        }
        if (j.extractor != null) j.extractor.destroy();
        j.extractor = null;
        StreamSaver s = j.saver;
        if (s != null) io.execute(s::cancel);
    }

    private void finish(Job j, String text) {
        if (running != j) return;
        Log.i(TAG, j.key + ": " + text);
        jobs.remove(j.key);
        running = null;
        nm.notify(j.key, ID_RESULT, new NotificationCompat.Builder(this, CH_RESULT)
                .setSmallIcon(android.R.drawable.stat_sys_download_done)
                .setContentTitle(title(j)).setContentText(text)
                .setStyle(new NotificationCompat.BigTextStyle().bigText(text))
                .setContentIntent(openApp()).setAutoCancel(true).build());
        next();
    }

    private Notification progressNotification(Job j) {
        double f = j.fraction;
        String text = getString(R.string.download_preparing);
        int percent = -1;
        if (f >= 0) {
            percent = (int) (f * 100);
            long left = j.eta.secondsLeft(SystemClock.elapsedRealtime(), (long) (f * 1e9), 1_000_000_000L);
            text = left < 0 ? percent + " %" : percent + " % · " + getString(R.string.download_left, Eta.format(left));
            if (j.converter != null) text = getString(R.string.download_converting, text);
        }
        PendingIntent cancel = PendingIntent.getService(this, 0,
                new Intent(this, DownloadService.class).setAction(ACTION_CANCEL).putExtra("key", j.key),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        int waiting = jobs.size() - 1;
        return new NotificationCompat.Builder(this, CH_PROGRESS)
                .setSmallIcon(android.R.drawable.stat_sys_download)
                .setContentTitle(title(j)).setContentText(text)
                .setSubText(waiting > 0 ? getString(R.string.download_queued, waiting) : null)
                .setProgress(100, Math.max(0, percent), percent < 0)
                .setOngoing(true).setOnlyAlertOnce(true)
                .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
                .setContentIntent(openApp())
                .addAction(0, getString(R.string.download_cancel_action), cancel)
                .build();
    }

    private PendingIntent openApp() {
        return PendingIntent.getActivity(this, 0, getPackageManager().getLaunchIntentForPackage(getPackageName()),
                PendingIntent.FLAG_IMMUTABLE);
    }

    private static String title(Job j) {
        return String.format(java.util.Locale.ROOT, "%s S%02dE%02d", j.series, j.season, j.episode);
    }

    @Override
    public void onDestroy() {
        super.onDestroy();
        main.removeCallbacksAndMessages(null);
        if (running != null) stopWork(running);
        running = null;
        jobs.clear();
        if (wake.isHeld()) wake.release();
        io.shutdown();
    }

    @Override
    public IBinder onBind(Intent intent) { return null; }
}
