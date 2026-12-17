package com.serienstream.app;

import android.content.ContentUris;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.database.Cursor;
import android.media.tv.TvContract;
import android.media.tv.TvContract.WatchNextPrograms;
import android.net.Uri;
import android.util.Log;

import java.io.IOException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Puts the recently watched series into the "Continue watching" row of the TV's
 * own launcher, through Android's Watch Next table. Does nothing on phones.
 */
@androidx.annotation.RequiresApi(26)
public final class HomeRow {
    private HomeRow() {}

    private static final String TAG = "HomeRow";
    private static final ExecutorService worker = Executors.newSingleThreadExecutor();

    public static void update(Context context) { update(context, null); }

    /** Runs in the background; done (optional) is called from that thread. */
    public static void update(Context context, Runnable done) {
        Context c = context.getApplicationContext();
        if (!Tv.is(c)) {
            if (done != null) done.run();
            return;
        }
        worker.execute(() -> {
            try {
                publish(c);
            } catch (Exception e) {
                Log.w(TAG, "could not update the home screen row", e);
            }
            if (done != null) done.run();
        });
    }

    private static void publish(Context c) {
        // our rows that are there now: slug -> {row id, engagement time, visible}
        Map<String, long[]> existing = new HashMap<>();
        String[] columns = {WatchNextPrograms._ID, WatchNextPrograms.COLUMN_INTERNAL_PROVIDER_ID,
                WatchNextPrograms.COLUMN_LAST_ENGAGEMENT_TIME_UTC_MILLIS, "browsable"};
        try (Cursor cursor = c.getContentResolver().query(WatchNextPrograms.CONTENT_URI, columns, null, null, null)) {
            if (cursor == null) return;
            while (cursor.moveToNext()) {
                existing.put(cursor.getString(1), new long[]{cursor.getLong(0), cursor.getLong(2), cursor.getInt(3)});
            }
        }

        List<String[]> recent = Prefs.recent(c);
        long now = System.currentTimeMillis();
        for (int i = 0; i < recent.size(); i++) {
            String slug = recent.get(i)[0];
            Prefs.Latest latest = Prefs.latest(c, slug);
            if (latest == null) continue;
            long time = Math.max(latest.time, Prefs.recentTime(c, slug));
            if (time < 1_000_000_000_000L) time = now - (i + 1) * 60_000L; // from before timestamps existed

            long[] old = existing.get(slug);
            // removed from the row by the user: stays away until it is watched again
            if (old != null && old[2] == 0 && time <= old[1]) {
                existing.remove(slug);
                continue;
            }
            ContentValues values;
            try {
                values = describe(c, slug, recent.get(i)[1], latest, time);
            } catch (IOException e) {
                existing.remove(slug); // offline: keep what is there
                continue;
            }
            if (values == null) continue; // nothing left to watch, row gets deleted below
            existing.remove(slug);
            if (old != null && old[2] != 0) {
                c.getContentResolver().update(ContentUris.withAppendedId(WatchNextPrograms.CONTENT_URI, old[0]),
                        values, null, null);
            } else {
                if (old != null) delete(c, old[0]);
                c.getContentResolver().insert(WatchNextPrograms.CONTENT_URI, values);
            }
        }
        for (long[] stale : existing.values()) delete(c, stale[0]);
        try (Cursor cursor = c.getContentResolver().query(WatchNextPrograms.CONTENT_URI, columns, null, null, null)) {
            if (cursor == null) return;
            while (cursor.moveToNext()) {
                Log.i(TAG, "row " + cursor.getString(1) + " visible=" + cursor.getInt(3));
            }
            Log.i(TAG, cursor.getCount() + " entries from " + recent.size() + " recently watched");
        }
    }

    private static void delete(Context c, long id) {
        c.getContentResolver().delete(ContentUris.withAppendedId(WatchNextPrograms.CONTENT_URI, id), null, null);
    }

    /** The card for a series: the episode to resume, or the one after the last finished one. */
    private static ContentValues describe(Context c, String slug, String title, Prefs.Latest latest, long time)
            throws IOException {
        SerienStreamApi api = App.get().getApi();
        SerienStreamApi.SeasonInfo info = api.getSeriesInfo(slug);
        boolean resume = latest.duration > 0;

        int season = latest.season;
        SerienStreamApi.EpisodeItem episode = null;
        for (SerienStreamApi.EpisodeItem e : api.getEpisodes(slug, season)) {
            if (resume ? e.number == latest.episode : e.number > latest.episode) {
                episode = e;
                break;
            }
        }
        if (episode == null && !resume) {
            int next = info.seasons.indexOf(season) + 1;
            if (next > 0 && next < info.seasons.size()) {
                season = info.seasons.get(next);
                List<SerienStreamApi.EpisodeItem> episodes = api.getEpisodes(slug, season);
                if (!episodes.isEmpty()) episode = episodes.get(0);
            }
        }
        if (episode == null) return null;

        String episodeTitle = Prefs.isGerman(c) ? episode.titleDe : episode.titleEn;
        if (episodeTitle.isEmpty()) episodeTitle = Prefs.isGerman(c) ? episode.titleEn : episode.titleDe;

        Intent play = MainActivity.playIntent(c, slug, title, season, episode.number);
        ContentValues v = new ContentValues();
        v.put(WatchNextPrograms.COLUMN_INTERNAL_PROVIDER_ID, slug);
        v.put(WatchNextPrograms.COLUMN_TYPE, TvContract.PreviewPrograms.TYPE_TV_EPISODE);
        v.put(WatchNextPrograms.COLUMN_WATCH_NEXT_TYPE, resume
                ? WatchNextPrograms.WATCH_NEXT_TYPE_CONTINUE : WatchNextPrograms.WATCH_NEXT_TYPE_NEXT);
        v.put(WatchNextPrograms.COLUMN_LAST_ENGAGEMENT_TIME_UTC_MILLIS, time);
        v.put(WatchNextPrograms.COLUMN_TITLE, title);
        v.put(WatchNextPrograms.COLUMN_SEASON_DISPLAY_NUMBER, String.valueOf(season));
        v.put(WatchNextPrograms.COLUMN_EPISODE_DISPLAY_NUMBER, String.valueOf(episode.number));
        v.put(WatchNextPrograms.COLUMN_EPISODE_TITLE, episodeTitle);
        if (!info.backdrop.isEmpty()) {
            v.put(WatchNextPrograms.COLUMN_POSTER_ART_URI, PosterProvider.uri(info.backdrop).toString());
            v.put(WatchNextPrograms.COLUMN_POSTER_ART_ASPECT_RATIO, TvContract.PreviewPrograms.ASPECT_RATIO_16_9);
        }
        // zero for a "next episode" card, so an old progress bar does not stick
        v.put(WatchNextPrograms.COLUMN_DURATION_MILLIS, resume ? latest.duration : 0);
        v.put(WatchNextPrograms.COLUMN_LAST_PLAYBACK_POSITION_MILLIS, resume ? latest.position : 0);
        v.put(WatchNextPrograms.COLUMN_INTENT_URI, play.toUri(Intent.URI_INTENT_SCHEME));
        return v;
    }
}
