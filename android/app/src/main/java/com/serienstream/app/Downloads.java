package com.serienstream.app;

import android.content.Context;
import android.content.SharedPreferences;
import android.media.MediaScannerConnection;
import android.net.Uri;
import android.os.Environment;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.Charset;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Episodes saved for offline playback, under Movies/SerienStream/<Series>/Season-01/.
 * DownloadService fetches them; this remembers which finished file belongs to which episode.
 * Local to the device, never synced.
 */
final class Downloads {
    private static final Charset UTF_8 = Charset.forName("UTF-8"); // StandardCharsets needs Android 4.4
    private Downloads() {}

    static final int NONE = -1, DONE = 101; // anything in between is the progress in percent

    private static final String ROOT = "SerienStream";

    /** Episode key -> absolute path. */
    private static SharedPreferences files(Context c) {
        return c.getSharedPreferences("downloaded_files", Context.MODE_PRIVATE);
    }

    /** Episode key -> MediaStore URI, for handing the file to an external player. */
    private static SharedPreferences uris(Context c) {
        return c.getSharedPreferences("downloaded_uris", Context.MODE_PRIVATE);
    }

    /** NONE, DONE, or the progress (0..100) of a queued or running download. */
    static int state(Context c, String slug, int season, int episode) {
        String key = Prefs.seenKey(slug, season, episode);
        int running = DownloadService.percentOf(key);
        if (running >= 0) return running;
        String path = files(c).getString(key, null);
        if (path == null) return NONE;
        if (new File(path).isFile()) return DONE;
        files(c).edit().remove(key).apply(); // deleted with a file manager
        return NONE;
    }

    /** The finished file of this episode, or null. */
    static File file(Context c, String slug, int season, int episode) {
        if (slug == null || state(c, slug, season, episode) != DONE) return null;
        return new File(files(c).getString(Prefs.seenKey(slug, season, episode), ""));
    }

    /** A content:// URI other apps can read, or null. */
    static Uri shareUri(Context c, String slug, int season, int episode) {
        String v = uris(c).getString(Prefs.seenKey(slug, season, episode), null);
        return v == null ? null : Uri.parse(v);
    }

    /** Moves a completely downloaded temp file to its place in Movies/. */
    static void publish(Context c, File temp, String key, String relativePath) throws IOException {
        File target = new File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MOVIES), relativePath);
        File dir = target.getParentFile();
        if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException("cannot create " + dir);
        String name = target.getName();
        int dot = name.lastIndexOf('.');
        for (int i = 2; target.exists(); i++) { // never overwrite something that is already there
            target = new File(dir, name.substring(0, dot) + "-" + i + name.substring(dot));
        }
        if (!temp.renameTo(target)) {
            try (InputStream in = new FileInputStream(temp); OutputStream out = new FileOutputStream(target)) {
                byte[] buf = new byte[256 * 1024];
                for (int n; (n = in.read(buf)) >= 0; ) out.write(buf, 0, n);
            } catch (IOException e) {
                target.delete();
                throw e;
            }
            temp.delete();
        }
        files(c).edit().putString(key, target.getPath()).apply();
        Context app = c.getApplicationContext();
        MediaScannerConnection.scanFile(app, new String[]{target.getPath()}, null, (path, uri) -> {
            if (uri != null) uris(app).edit().putString(key, uri.toString()).apply();
        });
    }

    static void remove(Context c, String slug, int season, int episode) {
        String key = Prefs.seenKey(slug, season, episode);
        String path = files(c).getString(key, null);
        if (path != null && new File(path).delete()) {
            MediaScannerConnection.scanFile(c.getApplicationContext(), new String[]{path}, null, null);
        }
        files(c).edit().remove(key).apply();
        uris(c).edit().remove(key).apply();
    }

    // ---- naming (no Android classes below, so it is unit tested) ----

    static String relativePath(String series, int season, int episode, String episodeTitle, String ext) {
        String s = clean(series, 80);
        if (s.isEmpty()) s = "Unknown";
        String t = clean(episodeTitle, 100);
        String dir = season == 0 ? "Specials" : String.format(Locale.ROOT, "Season-%02d", season);
        String name = s + String.format(Locale.ROOT, "S%02dE%02d", season, episode) + (t.isEmpty() ? "" : "-" + t);
        return ROOT + "/" + s + "/" + dir + "/" + name + "." + ext;
    }

    /** Safe as one path component on FAT/exFAT too, and short enough for the 255 byte name limit. */
    static String clean(String in, int maxBytes) {
        if (in == null) return "";
        String s = in.replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]", " ").replaceAll("[\\s\\p{Z}-]+", "-"); // no spaces in names, and "A - B" becomes A-B
        while (s.getBytes(UTF_8).length > maxBytes) s = s.substring(0, s.offsetByCodePoints(s.length(), -1));
        return s.replaceAll("^[.-]+|[.-]+$", "");
    }

    static String extensionOf(String url) {
        Matcher m = Pattern.compile("\\.(mp4|mkv|webm)(?:[?#]|$)", Pattern.CASE_INSENSITIVE).matcher(url);
        return m.find() ? m.group(1).toLowerCase(Locale.ROOT) : "mp4";
    }
}
