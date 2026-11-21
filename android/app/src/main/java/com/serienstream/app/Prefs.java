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
}
