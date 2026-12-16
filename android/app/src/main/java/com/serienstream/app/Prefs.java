package com.serienstream.app;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.Locale;

public final class Prefs {
    private Prefs() {}

    private static SharedPreferences sp(Context c) {
        return c.getSharedPreferences("settings", Context.MODE_PRIVATE);
    }

    // ---- sync profile: watch state is kept per profile, the default one uses the plain file names ----
    public static final String DEFAULT_PROFILE = "default";
    /** Sync is opt-in: nothing leaves the device until the user enters a server address. */
    public static final String DEFAULT_SYNC_URL = "";

    /** Removals are kept this long so they reach the other devices, then forgotten. */
    static final long TOMBSTONE_MAX_AGE_MS = 60L * 24 * 60 * 60 * 1000;

    private static final String[] STATE_FILES = {"seen", "progress", "recent", "favorites", "synctime"};

    public static String syncUrl(Context c) { return sp(c).getString("syncUrl", DEFAULT_SYNC_URL); }

    public static String syncProfile(Context c) { return sp(c).getString("syncProfile", DEFAULT_PROFILE); }

    public static void setSync(Context c, String url, String profile) {
        String p = profile.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9_-]", "");
        if (p.length() > 32) p = p.substring(0, 32);
        if (p.isEmpty()) p = DEFAULT_PROFILE;
        String old = syncProfile(c);
        if (!old.equals(p)) carryOver(c, old, p);
        sp(c).edit().putString("syncUrl", url.trim()).putString("syncProfile", p).apply();
    }

    private static String fileName(String name, String profile) {
        return DEFAULT_PROFILE.equals(profile) ? name : name + "@" + profile;
    }

    private static SharedPreferences state(Context c, String name) {
        return c.getSharedPreferences(fileName(name, syncProfile(c)), Context.MODE_PRIVATE);
    }

    /**
     * Switching to a profile this device has never used takes the current watch state along,
     * so it shows up there and the first sync uploads it. A profile that already has data is
     * left alone: its own state (and the server's) wins.
     */
    private static void carryOver(Context c, String from, String to) {
        for (String name : STATE_FILES) {
            if (!c.getSharedPreferences(fileName(name, to), Context.MODE_PRIVATE).getAll().isEmpty()) return;
        }
        for (String name : STATE_FILES) {
            SharedPreferences src = c.getSharedPreferences(fileName(name, from), Context.MODE_PRIVATE);
            SharedPreferences.Editor e = c.getSharedPreferences(fileName(name, to), Context.MODE_PRIVATE).edit();
            for (java.util.Map.Entry<String, ?> en : src.getAll().entrySet()) {
                Object v = en.getValue();
                if (v instanceof Boolean) e.putBoolean(en.getKey(), (Boolean) v);
                else if (v instanceof Long) e.putLong(en.getKey(), (Long) v);
                else if (v instanceof Integer) e.putInt(en.getKey(), (Integer) v);
                else if (v instanceof Float) e.putFloat(en.getKey(), (Float) v);
                else if (v instanceof String) e.putString(en.getKey(), (String) v);
            }
            e.commit(); // before the profile switch, so nothing reads a half-copied profile
        }
    }

    private static SharedPreferences seen(Context c) { return state(c, "seen"); }

    /** When each fact last changed on any device, so that sync can tell which side is newer. */
    private static SharedPreferences times(Context c) { return state(c, "synctime"); }

    private static void touch(Context c, String category, String key) {
        times(c).edit().putLong(category + "|" + key, System.currentTimeMillis()).apply();
    }

    public static String lang(Context c) {
        String l = sp(c).getString("lang", null);
        if (l == null) {
            l = Locale.getDefault().getLanguage().equals("de") ? "de" : "en";
        }
        return l;
    }

    public static void setLang(Context c, String lang) {
        sp(c).edit().putString("lang", lang).apply();
    }

    public static boolean isGerman(Context c) {
        return "de".equals(lang(c));
    }

    public static boolean binge(Context c) {
        return sp(c).getBoolean("binge", false);
    }

    public static void setBinge(Context c, boolean on) {
        sp(c).edit().putBoolean("binge", on).apply();
    }

    public static boolean isExternalPlayer(Context c) {
        return "external".equals(sp(c).getString("player", "internal"));
    }

    public static void setExternalPlayer(Context c, boolean external) {
        sp(c).edit().putString("player", external ? "external" : "internal").apply();
    }

    // ---- re-encoding of downloads: "" keeps the file as it was downloaded ----
    public static String convertTo(Context c) { return sp(c).getString("convertTo", ""); }
    public static void setConvertTo(Context c, String mime) { sp(c).edit().putString("convertTo", mime).apply(); }
    /** Fraction of the source's video bitrate to keep. */
    public static float convertKeep(Context c) { return sp(c).getFloat("convertKeep", 0.5f); }
    public static void setConvertKeep(Context c, float keep) { sp(c).edit().putFloat("convertKeep", keep).apply(); }

    public static String email(Context c) { return sp(c).getString("email", ""); }
    public static String password(Context c) { return sp(c).getString("password", ""); }
    public static boolean hasCredentials(Context c) { return !email(c).isEmpty() && !password(c).isEmpty(); }

    public static void setCredentials(Context c, String email, String password) {
        sp(c).edit().putString("email", email).putString("password", password).apply();
    }

    public static String seenKey(String slug, int season, int episode) {
        return slug + "|" + season + "|" + episode;
    }

    public static boolean isSeen(Context c, String slug, int season, int episode) {
        return seen(c).getBoolean(seenKey(slug, season, episode), false);
    }

    public static void setSeen(Context c, String slug, int season, int episode, boolean on) {
        if (isSeen(c, slug, season, episode) == on) return;
        seen(c).edit().putBoolean(seenKey(slug, season, episode), on).apply();
        touch(c, "seen", seenKey(slug, season, episode));
    }

    // ---- resume progress ----
    private static SharedPreferences prog(Context c) { return state(c, "progress"); }

    /** returns {positionMs, durationMs} or null */
    public static long[] getProgress(Context c, String slug, int season, int episode) {
        String v = prog(c).getString(seenKey(slug, season, episode), null);
        if (v == null) return null;
        try {
            String[] p = v.split(",");
            return new long[]{Long.parseLong(p[0]), Long.parseLong(p[1])};
        } catch (Exception e) { return null; }
    }

    public static void setProgress(Context c, String slug, int season, int episode, long pos, long dur) {
        String key = seenKey(slug, season, episode), value = pos + "," + dur;
        if (value.equals(prog(c).getString(key, null))) return; // paused: not a change
        prog(c).edit().putString(key, value).apply();
        touch(c, "progress", key);
    }

    public static void clearProgress(Context c, String slug, int season, int episode) {
        String key = seenKey(slug, season, episode);
        if (!prog(c).contains(key)) return;
        prog(c).edit().remove(key).apply();
        touch(c, "progress", key);
    }

    // ---- recently watched (last 10, newest first) ----
    private static SharedPreferences rec(Context c) { return state(c, "recent"); }

    public static java.util.List<String[]> recent(Context c) {
        java.util.List<String[]> out = new java.util.ArrayList<>();
        try {
            org.json.JSONArray a = new org.json.JSONArray(rec(c).getString("list", "[]"));
            for (int i = 0; i < a.length(); i++) {
                org.json.JSONArray e = a.getJSONArray(i);
                out.add(new String[]{e.getString(0), e.getString(1)});
            }
        } catch (Exception ignored) {}
        return out;
    }

    public static void addRecent(Context c, String slug, String title) {
        java.util.List<String[]> l = recent(c);
        for (java.util.Iterator<String[]> it = l.iterator(); it.hasNext();) if (it.next()[0].equals(slug)) it.remove();
        l.add(0, new String[]{slug, title});
        touch(c, "recent", slug);
        saveRecent(c, l);
    }

    private static void saveRecent(Context c, java.util.List<String[]> l) {
        org.json.JSONArray a = new org.json.JSONArray();
        for (int i = 0; i < l.size() && i < 10; i++) a.put(new org.json.JSONArray().put(l.get(i)[0]).put(l.get(i)[1]));
        rec(c).edit().putString("list", a.toString()).apply();
    }

    // ---- favorites (slug -> title) ----
    private static SharedPreferences fav(Context c) { return state(c, "favorites"); }

    public static boolean isFavorite(Context c, String slug) { return fav(c).contains(slug); }

    public static void setFavorite(Context c, String slug, String title, boolean on) {
        if (isFavorite(c, slug) == on) return;
        touch(c, "favorite", slug);
        if (on) fav(c).edit().putString(slug, title).apply(); else fav(c).edit().remove(slug).apply();
    }

    public static java.util.Set<String> favoriteSlugs(Context c) { return new java.util.HashSet<>(fav(c).getAll().keySet()); }

    // ---- continue watching ----

    /** The newest thing that happened in a series: a resume point, or an episode marked as seen. */
    public static class Latest {
        public int season, episode;
        public long time, position, duration; // duration 0: the episode was finished
    }

    public static Latest latest(Context c, String slug) {
        Latest best = null;
        String prefix = slug + "|";
        for (String category : new String[]{"progress", "seen"}) {
            SharedPreferences store = category.equals("progress") ? prog(c) : seen(c);
            for (String key : store.getAll().keySet()) {
                if (!key.startsWith(prefix) || (category.equals("seen") && !seen(c).getBoolean(key, false))) continue;
                try {
                    String[] parts = key.split("\\|");
                    Latest l = new Latest();
                    l.season = Integer.parseInt(parts[1]);
                    l.episode = Integer.parseInt(parts[2]);
                    l.time = times(c).getLong(category + "|" + key, 1);
                    if (category.equals("progress")) {
                        // an episode that is already marked as seen is not "in progress"
                        if (seen(c).getBoolean(key, false)) continue;
                        long[] p = getProgress(c, slug, l.season, l.episode);
                        if (p == null) continue;
                        l.position = p[0];
                        l.duration = p[1];
                    }
                    // newest wins; between equally old entries the later episode
                    if (best == null || l.time > best.time || (l.time == best.time
                            && (l.season > best.season || (l.season == best.season && l.episode > best.episode)))) {
                        best = l;
                    }
                } catch (RuntimeException ignored) {}
            }
        }
        return best;
    }

    /** When the series was last opened for playback (unix ms), 0 if unknown. */
    public static long recentTime(Context c, String slug) { return times(c).getLong("recent|" + slug, 0); }

    // ---- sync: the wire format is {category: {key: {t, on, title?, pos?, dur?}}} ----

    /** Everything this device knows, including removals. Data from before sync existed gets a tiny t. */
    public static JSONObject exportState(Context c) throws JSONException {
        pruneTombstones(c);
        JSONObject seenOut = new JSONObject();
        for (String key : seen(c).getAll().keySet()) {
            seenOut.put(key, item(c, "seen", key, 1).put("on", seen(c).getBoolean(key, false)));
        }

        JSONObject progressOut = new JSONObject();
        for (String key : keys(c, "progress", prog(c))) {
            String[] p = prog(c).getString(key, "").split(",");
            JSONObject o = item(c, "progress", key, 1).put("on", p.length == 2);
            if (p.length == 2) o.put("pos", Long.parseLong(p[0])).put("dur", Long.parseLong(p[1]));
            progressOut.put(key, o);
        }

        JSONObject recentOut = new JSONObject();
        java.util.List<String[]> list = recent(c);
        for (int i = 0; i < list.size(); i++) {
            String slug = list.get(i)[0];
            // without a timestamp, keep the list order
            recentOut.put(slug, item(c, "recent", slug, list.size() - i).put("on", true).put("title", list.get(i)[1]));
        }

        JSONObject favoriteOut = new JSONObject();
        for (String slug : keys(c, "favorite", fav(c))) {
            JSONObject o = item(c, "favorite", slug, 1).put("on", fav(c).contains(slug));
            if (fav(c).contains(slug)) o.put("title", fav(c).getString(slug, slug));
            favoriteOut.put(slug, o);
        }

        return new JSONObject().put("seen", seenOut).put("progress", progressOut)
                .put("recent", recentOut).put("favorite", favoriteOut);
    }

    /** Takes over everything in the server's state that is newer than ours. Returns true if something changed. */
    public static boolean importState(Context c, JSONObject remote) throws JSONException {
        boolean changed = false;
        for (String category : new String[]{"seen", "progress", "favorite"}) {
            JSONObject items = remote.optJSONObject(category);
            if (items == null) continue;
            SharedPreferences store = category.equals("seen") ? seen(c)
                    : category.equals("progress") ? prog(c) : fav(c);
            for (java.util.Iterator<String> it = items.keys(); it.hasNext();) {
                String key = it.next();
                JSONObject o = items.getJSONObject(key);
                long local = times(c).getLong(category + "|" + key, store.contains(key) ? 1 : 0);
                if (o.getLong("t") <= local) continue;
                boolean on = o.optBoolean("on");
                // an old removal of something we don't have: nothing to do, and no tombstone to keep
                if (!on && local == 0 && o.getLong("t") < System.currentTimeMillis() - TOMBSTONE_MAX_AGE_MS) continue;
                SharedPreferences.Editor e = store.edit();
                if (category.equals("seen")) e.putBoolean(key, on);
                else if (!on) e.remove(key);
                else if (category.equals("progress")) e.putString(key, o.optLong("pos") + "," + o.optLong("dur"));
                else e.putString(key, o.optString("title", key));
                e.apply();
                times(c).edit().putLong(category + "|" + key, o.getLong("t")).apply();
                changed = true;
            }
        }
        return importRecent(c, remote.optJSONObject("recent")) | changed;
    }

    private static boolean importRecent(Context c, JSONObject remote) throws JSONException {
        if (remote == null) return false;
        // slug -> title and time, starting from our list
        java.util.Map<String, String> titles = new java.util.HashMap<>();
        java.util.Map<String, Long> when = new java.util.HashMap<>();
        java.util.List<String[]> before = recent(c);
        for (int i = 0; i < before.size(); i++) {
            String slug = before.get(i)[0];
            titles.put(slug, before.get(i)[1]);
            when.put(slug, times(c).getLong("recent|" + slug, before.size() - i));
        }
        for (java.util.Iterator<String> it = remote.keys(); it.hasNext();) {
            String slug = it.next();
            JSONObject o = remote.getJSONObject(slug);
            Long local = when.get(slug);
            if (local != null && o.getLong("t") <= local) continue;
            titles.put(slug, o.optString("title", slug));
            when.put(slug, o.getLong("t"));
        }
        java.util.List<String> slugs = new java.util.ArrayList<>(when.keySet());
        java.util.Collections.sort(slugs, (a, b) -> Long.compare(when.get(b), when.get(a)));
        java.util.List<String[]> after = new java.util.ArrayList<>();
        SharedPreferences.Editor e = times(c).edit();
        for (String slug : slugs.subList(0, Math.min(10, slugs.size()))) {
            after.add(new String[]{slug, titles.get(slug)});
            e.putLong("recent|" + slug, when.get(slug));
        }
        e.apply();
        String old = rec(c).getString("list", "[]");
        saveRecent(c, after);
        return !old.equals(rec(c).getString("list", "[]"));
    }

    private static JSONObject item(Context c, String category, String key, long fallbackTime) throws JSONException {
        return new JSONObject().put("t", times(c).getLong(category + "|" + key, fallbackTime));
    }

    /**
     * Forgets removals older than TOMBSTONE_MAX_AGE_MS: the "not seen" marks, cleared resume points
     * and removed favorites. Without this every episode ever watched stays in every sync forever.
     * A device that was offline for longer than that may bring an old entry back; that is the trade-off.
     */
    static void pruneTombstones(Context c) {
        long horizon = System.currentTimeMillis() - TOMBSTONE_MAX_AGE_MS;
        SharedPreferences.Editor t = times(c).edit(), s = seen(c).edit();
        boolean any = false;
        for (java.util.Map.Entry<String, ?> en : times(c).getAll().entrySet()) {
            if (!(en.getValue() instanceof Long) || (Long) en.getValue() >= horizon) continue;
            String k = en.getKey();
            int bar = k.indexOf('|');
            if (bar < 0) continue;
            String category = k.substring(0, bar), key = k.substring(bar + 1);
            boolean removed;
            if (category.equals("seen")) {
                removed = !seen(c).getBoolean(key, false);
                if (removed) s.remove(key);
            } else if (category.equals("progress")) {
                removed = !prog(c).contains(key);
            } else if (category.equals("favorite")) {
                removed = !fav(c).contains(key);
            } else if (category.equals("recent")) {
                boolean listed = false;
                for (String[] r : recent(c)) if (r[0].equals(key)) { listed = true; break; }
                removed = !listed;
            } else continue;
            if (removed) { t.remove(k); any = true; }
        }
        if (any) { t.apply(); s.apply(); }
    }

    /** Keys that exist now plus keys that were removed at some point. */
    private static java.util.Set<String> keys(Context c, String category, SharedPreferences store) {
        java.util.Set<String> out = new java.util.HashSet<>(store.getAll().keySet());
        for (String k : times(c).getAll().keySet()) {
            if (k.startsWith(category + "|")) out.add(k.substring(category.length() + 1));
        }
        return out;
    }
}
