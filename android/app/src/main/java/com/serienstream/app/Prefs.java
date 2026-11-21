package com.serienstream.app;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.Locale;

public final class Prefs {
    private Prefs() {}

    private static SharedPreferences sp(Context c) {
        return c.getSharedPreferences("settings", Context.MODE_PRIVATE);
    }

    private static SharedPreferences seen(Context c) {
        return c.getSharedPreferences("seen", Context.MODE_PRIVATE);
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
        seen(c).edit().putBoolean(seenKey(slug, season, episode), on).apply();
    }

    // ---- resume progress ----
    private static SharedPreferences prog(Context c) { return c.getSharedPreferences("progress", Context.MODE_PRIVATE); }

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
        prog(c).edit().putString(seenKey(slug, season, episode), pos + "," + dur).apply();
    }

    public static void clearProgress(Context c, String slug, int season, int episode) {
        prog(c).edit().remove(seenKey(slug, season, episode)).apply();
    }

    // ---- recently watched (last 10, newest first) ----
    private static SharedPreferences rec(Context c) { return c.getSharedPreferences("recent", Context.MODE_PRIVATE); }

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
        org.json.JSONArray a = new org.json.JSONArray();
        for (int i = 0; i < l.size() && i < 10; i++) a.put(new org.json.JSONArray().put(l.get(i)[0]).put(l.get(i)[1]));
        rec(c).edit().putString("list", a.toString()).apply();
    }

    // ---- favorites (slug -> title) ----
    private static SharedPreferences fav(Context c) { return c.getSharedPreferences("favorites", Context.MODE_PRIVATE); }

    public static boolean isFavorite(Context c, String slug) { return fav(c).contains(slug); }

    public static void setFavorite(Context c, String slug, String title, boolean on) {
        if (on) fav(c).edit().putString(slug, title).apply(); else fav(c).edit().remove(slug).apply();
    }

    public static java.util.Set<String> favoriteSlugs(Context c) { return new java.util.HashSet<>(fav(c).getAll().keySet()); }
}
