package com.serienstream.app;

import org.jsoup.Jsoup;
import org.jsoup.parser.Parser;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.select.Elements;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.Charset;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import okhttp3.Cookie;
import okhttp3.CookieJar;
import okhttp3.FormBody;
import okhttp3.HttpUrl;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;

public class SerienStreamApi {
    private static final Charset UTF_8 = Charset.forName("UTF-8"); // StandardCharsets needs Android 4.4

    private static final String BASE = "https://serienstream.to";
    private static final String UA = "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36";

    private final java.util.concurrent.ConcurrentHashMap<String, List<Cookie>> cookieStore = new java.util.concurrent.ConcurrentHashMap<>();
    private volatile boolean loggedIn = false;

    private final OkHttpClient client = new OkHttpClient.Builder()
            .dns(Doh.DNS)
            .followRedirects(false)
            .followSslRedirects(false)
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(40, TimeUnit.SECONDS)
            .cookieJar(new CookieJar() {
                @Override
                public void saveFromResponse(HttpUrl url, List<Cookie> cookies) {
                    List<Cookie> merged = new java.util.ArrayList<>();
                    List<Cookie> old = cookieStore.get(url.host());
                    long now = System.currentTimeMillis();
                    if (old != null) {
                        for (Cookie o : old) {
                            boolean replaced = false;
                            for (Cookie n : cookies) if (n.name().equals(o.name())) { replaced = true; break; }
                            if (!replaced && o.expiresAt() > now) merged.add(o);
                        }
                    }
                    for (Cookie n : cookies) if (n.expiresAt() > now) merged.add(n);
                    cookieStore.put(url.host(), merged);
                }
                @Override
                public List<Cookie> loadForRequest(HttpUrl url) {
                    List<Cookie> cookies = cookieStore.get(url.host());
                    return cookies != null ? cookies : Collections.emptyList();
                }
            })
            .build();

    public boolean isLoggedIn() { return loggedIn; }

    public boolean login(String email, String password) throws IOException {
        cookieStore.clear(); // with an old session the site redirects away from the form and the login fails
        Request getLogin = new Request.Builder().url(BASE + "/login").header("User-Agent", UA).build();
        String csrfToken;
        try (Response resp = client.newCall(getLogin).execute()) {
            String html = resp.body() != null ? resp.body().string() : "";
            Matcher m = Pattern.compile("name=\"csrf-token\"\\s+content=\"([^\"]*)\"").matcher(html);
            if (m.find()) {
                csrfToken = m.group(1);
            } else {
                m = Pattern.compile("name=\"_token\"\\s+value=\"([^\"]*)\"").matcher(html);
                csrfToken = m.find() ? m.group(1) : "";
            }
        }

        FormBody form = new FormBody.Builder()
                .add("_token", csrfToken)
                .add("email", email)
                .add("password", password)
                .build();
        Request post = new Request.Builder().url(BASE + "/login")
                .header("User-Agent", UA).header("Referer", BASE + "/login")
                .post(form).build();
        try (Response resp = client.newCall(post).execute()) {
            String loc = resp.header("Location", "");
            loggedIn = resp.code() == 302 && loc.contains("/account");
            return loggedIn;
        }
    }

    private Document fetch(String url) throws IOException {
        return Jsoup.parse(fetchString(url), url);
    }

    private String fetchString(String url) throws IOException {
        Request req = new Request.Builder().url(url).header("User-Agent", UA).build();
        try (Response resp = client.newCall(req).execute()) {
            return resp.body() != null ? resp.body().string() : "";
        }
    }

    // One <li class="series-item" data-search="..."><a href="/serie/slug">Title</a></li> per series.
    private static final java.util.regex.Pattern SERIES_CLASS = java.util.regex.Pattern.compile(
            "\\bclass=\"[^\"]*\\bseries-item\\b", java.util.regex.Pattern.CASE_INSENSITIVE);
    private static final java.util.regex.Pattern DATA_SEARCH = java.util.regex.Pattern.compile(
            "\\bdata-search=\"([^\"]*)\"", java.util.regex.Pattern.CASE_INSENSITIVE);
    private static final java.util.regex.Pattern SERIES_A = java.util.regex.Pattern.compile(
            "<a\\b[^>]*\\bhref=\"/serie/([^\"]+)\"[^>]*>(.*?)</a>",
            java.util.regex.Pattern.DOTALL | java.util.regex.Pattern.CASE_INSENSITIVE);
    private static final java.util.regex.Pattern TAG = java.util.regex.Pattern.compile("<[^>]*>");
    // whitespace, plus the invisible characters (zero-width space, soft hyphen) Jsoup's text() drops
    private static final java.util.regex.Pattern SPACES = java.util.regex.Pattern.compile("[\\s\\u00A0]+");
    private static final java.util.regex.Pattern INVISIBLE = java.util.regex.Pattern.compile("[\\u200B\\u00AD]");

    /**
     * The A-Z page, unsorted. It is ~2.5 MB with 11k series: a full Jsoup parse of it takes a
     * minute on an older phone (and a regex over the whole page still ~15 s), so the simple,
     * regular list markup is scanned with indexOf, and
     * Jsoup is only used if that finds nothing (the site changed its markup).
     */
    /**
     * HTML entities as the list uses them (&amp;amp; &amp;#039; &amp;quot; ...), decoded by hand: Jsoup's
     * unescapeEntities sets up a fresh 32 KB reader per call, far too slow for 22k short strings.
     * Anything unusual still goes to Jsoup.
     */
    static String unescape(String in, boolean attribute) {
        int amp = in.indexOf('&');
        if (amp < 0) return in;
        StringBuilder out = new StringBuilder(in.length());
        out.append(in, 0, amp);
        for (int i = amp; i < in.length(); i++) {
            char ch = in.charAt(i);
            if (ch != '&') { out.append(ch); continue; }
            int semi = in.indexOf(';', i);
            String name = semi > i && semi - i <= 10 ? in.substring(i + 1, semi) : null;
            String rep = name == null ? null : name.equals("amp") ? "&" : name.equals("quot") ? "\""
                    : name.equals("lt") ? "<" : name.equals("gt") ? ">" : name.equals("apos") ? "'"
                    : name.equals("nbsp") ? "\u00A0" : null;
            if (rep == null && name != null && name.startsWith("#")) {
                try {
                    int cp = name.length() > 1 && (name.charAt(1) == 'x' || name.charAt(1) == 'X')
                            ? Integer.parseInt(name.substring(2), 16) : Integer.parseInt(name.substring(1));
                    rep = new String(Character.toChars(cp));
                } catch (RuntimeException ignored) {}
            }
            if (rep == null) return Parser.unescapeEntities(in, attribute); // rare: let Jsoup do all of it
            out.append(rep);
            i = semi;
        }
        return out.toString();
    }

    static List<SeriesItem> parseSeriesList(String html) {
        List<SeriesItem> list = new ArrayList<>();
        // a plain scan for the <li> tags; regexes only run on each item's few hundred characters
        int i = 0;
        while ((i = html.indexOf("<li", i)) >= 0) {
            int gt = html.indexOf('>', i);
            if (gt < 0) break;
            char after = i + 3 < html.length() ? html.charAt(i + 3) : '>';
            String open = html.substring(i, gt + 1);
            i = gt + 1;
            if (!(after == '>' || Character.isWhitespace(after)) || !open.contains("series-item")
                    || !SERIES_CLASS.matcher(open).find()) continue; // not <link>, <list...>, or another <li>
            int end = html.indexOf("</li>", gt);
            if (end < 0) break;
            String inner = html.substring(gt + 1, end);
            i = end + 5;
            java.util.regex.Matcher a = SERIES_A.matcher(inner);
            if (!a.find()) continue;
            String slug = a.group(1);
            String text = unescape(TAG.matcher(a.group(2)).replaceAll(""), false);
            String title = SPACES.matcher(INVISIBLE.matcher(text).replaceAll("")).replaceAll(" ").trim();
            java.util.regex.Matcher ds = DATA_SEARCH.matcher(open);
            String search = ds.find() ? unescape(ds.group(1), true) : "";
            if (title.isEmpty() || slug.isEmpty()) continue;
            list.add(new SeriesItem(title, slug, search.toLowerCase()));
        }
        if (!list.isEmpty()) return list;
        Document doc = Jsoup.parse(html, BASE + "/serien");
        for (Element li2 : doc.select("li.series-item")) {
            Element a = li2.selectFirst("a[href^=/serie/]");
            if (a == null) continue;
            String slug = a.attr("href").replace("/serie/", "");
            String title = a.text().trim();
            if (title.isEmpty() || slug.isEmpty()) continue;
            list.add(new SeriesItem(title, slug, li2.attr("data-search").toLowerCase()));
        }
        return list;
    }

    public static class SeriesItem {
        private static final java.util.regex.Pattern MARKS = java.util.regex.Pattern.compile("\\p{M}");
        public final String title;
        public final String slug;
        public final String search;
        public final char group;
        public final String sortKey;

        public SeriesItem(String title, String slug, String search) {
            this.title = title;
            this.slug = slug;
            this.search = search;
            this.sortKey = MARKS.matcher(Normalizer.normalize(title, Normalizer.Form.NFD))
                    .replaceAll("").toLowerCase();
            char c = sortKey.isEmpty() ? '#' : sortKey.charAt(0);
            this.group = (c >= 'a' && c <= 'z') ? Character.toUpperCase(c) : '#';
        }

        // search keys, made on the first search rather than for all 11k series at startup
        private String compactTitle, compactSearch;

        String compactTitle() {
            if (compactTitle == null) compactTitle = Search.compact(title);
            return compactTitle;
        }

        String compactSearch() {
            if (compactSearch == null) compactSearch = Search.compact(search);
            return compactSearch;
        }
    }

    public static class SeasonInfo {
        public String backdrop = ""; // wide artwork, absolute URL
        public String title;
        public String description;
        public List<Integer> seasons = new ArrayList<>();
    }

    public static class EpisodeItem {
        public final int number;
        public final String titleDe;
        public final String titleEn;
        public EpisodeItem(int number, String titleDe, String titleEn) {
            this.number = number;
            this.titleDe = titleDe;
            this.titleEn = titleEn;
        }
    }

    public static class HosterLink {
        public final String provider;
        public final String language;
        public final int languageId;
        public final String playUrl;
        public HosterLink(String provider, String language, int languageId, String playUrl) {
            this.provider = provider;
            this.language = language;
            this.languageId = languageId;
            this.playUrl = playUrl;
        }
    }

    // ---------- full series list (A-Z), cached on disk ----------

    /** Slugs as the site makes them: letters, digits, '-', '_', '.', and %-escapes (e.g. "25%20Years%20of%20You"). */
    public static boolean isValidSlug(String slug) {
        return slug != null && slug.matches("[A-Za-z0-9_.%-]+") && !slug.contains("..");
    }

    /** The list saved by the last successful fetch; empty when there is none. Does no network I/O. */
    public List<SeriesItem> getCachedSeries(File cacheFile) {
        return cacheFile.exists() ? readCache(cacheFile) : new ArrayList<>();
    }

    /** Fetches the list from the site and saves it for {@link #getCachedSeries}. */
    public List<SeriesItem> fetchAllSeries(File cacheFile) throws IOException {
        List<SeriesItem> list = parseSeriesList(fetchString(BASE + "/serien"));
        if (list.isEmpty()) throw new IOException("empty series list");
        sort(list);
        writeCache(cacheFile, list);
        return list;
    }

    /** Same series, titles and search text in the same order. */
    public static boolean sameSeries(List<SeriesItem> a, List<SeriesItem> b) {
        if (a.size() != b.size()) return false;
        for (int i = 0; i < a.size(); i++) {
            SeriesItem x = a.get(i), y = b.get(i);
            if (!x.slug.equals(y.slug) || !x.title.equals(y.title) || !x.search.equals(y.search)) return false;
        }
        return true;
    }

    private static void sort(List<SeriesItem> list) {
        Collections.sort(list, (x, y) -> {
            if (x.group != y.group) return Character.compare(x.group, y.group);
            return x.sortKey.compareTo(y.sortKey);
        });
    }

    private static List<SeriesItem> readCache(File f) {
        List<SeriesItem> list = new ArrayList<>();
        try (BufferedReader r = new BufferedReader(new InputStreamReader(new FileInputStream(f), UTF_8))) {
            String line;
            while ((line = r.readLine()) != null) {
                String[] p = line.split("\t", 3);
                if (p.length < 2) continue;
                list.add(new SeriesItem(p[1], p[0], p.length > 2 ? p[2] : p[1].toLowerCase()));
            }
        } catch (IOException ignored) {}
        return list;
    }

    private static void writeCache(File f, List<SeriesItem> list) {
        // via a temp file: the cache is shown before any network call, so it must never be half written
        File tmp = new File(f.getPath() + ".tmp");
        try (Writer w = new OutputStreamWriter(new FileOutputStream(tmp), UTF_8)) {
            for (SeriesItem s : list) {
                w.write(s.slug + "\t" + s.title.replace('\t', ' ') + "\t" + s.search.replace('\t', ' ') + "\n");
            }
        } catch (IOException e) {
            tmp.delete();
            return;
        }
        if (!tmp.renameTo(f)) tmp.delete();
    }

    // ---------- series / seasons / episodes ----------

    public SeasonInfo getSeriesInfo(String slug) throws IOException {
        Document doc = fetch(BASE + "/serie/" + slug);
        SeasonInfo info = new SeasonInfo();

        Element titleEl = doc.selectFirst("h1, [itemprop=name]");
        info.title = titleEl != null ? titleEl.text() : slug;

        Element descEl = doc.selectFirst(".seri_des, [itemprop=description], .series-description, .description-text");
        if (descEl != null) info.description = descEl.text();

        Element art = doc.selectFirst("[data-src*=/backdrop/desktop/" + "]");
        if (art != null) info.backdrop = BASE + art.attr("data-src");

        for (Element el : doc.select("a[data-season-pill]")) {
            try {
                int s = Integer.parseInt(el.attr("data-season-pill").trim());
                if (!info.seasons.contains(s)) info.seasons.add(s);
            } catch (NumberFormatException ignored) {}
        }
        if (info.seasons.isEmpty()) {
            Pattern p = Pattern.compile("/serie/" + Pattern.quote(slug) + "/staffel-(\\d+)");
            for (Element el : doc.select("a[href*='/staffel-']")) {
                Matcher m = p.matcher(el.attr("href"));
                if (m.find()) {
                    int s = Integer.parseInt(m.group(1));
                    if (!info.seasons.contains(s)) info.seasons.add(s);
                }
            }
        }
        if (info.seasons.isEmpty()) info.seasons.add(1);
        Collections.sort(info.seasons);
        return info;
    }

    public List<EpisodeItem> getEpisodes(String slug, int season) throws IOException {
        List<EpisodeItem> episodes = new ArrayList<>();
        Document doc = fetch(BASE + "/serie/" + slug + "/staffel-" + season);

        for (Element row : doc.select("tr.episode-row")) {
            Element th = row.selectFirst(".episode-number-cell");
            if (th == null) continue;
            int num;
            try { num = Integer.parseInt(th.text().trim()); } catch (NumberFormatException e) { continue; }
            episodes.add(new EpisodeItem(num, titleOf(row, ".episode-title-ger"), titleOf(row, ".episode-title-eng")));
        }

        if (episodes.isEmpty()) {
            Pattern p = Pattern.compile("/staffel-" + season + "/episode-(\\d+)");
            java.util.Set<Integer> seen = new java.util.TreeSet<>();
            Elements links = doc.select("a[href*='/episode-']");
            for (Element link : links) {
                Matcher m = p.matcher(link.attr("href"));
                if (m.find()) seen.add(Integer.parseInt(m.group(1)));
            }
            for (int n : seen) episodes.add(new EpisodeItem(n, "", ""));
        }
        return episodes;
    }

    private static String titleOf(Element row, String selector) {
        Element el = row.selectFirst(selector);
        if (el == null) return "";
        String t = el.attr("title");
        return (t.isEmpty() ? el.text() : t).trim();
    }

    public List<HosterLink> getHosterLinks(String slug, int season, int episode) throws IOException {
        List<HosterLink> hosters = new ArrayList<>();
        Document doc = fetch(BASE + "/serie/" + slug + "/staffel-" + season + "/episode-" + episode);

        for (Element btn : doc.select("[data-link-id]")) {
            if (!"1".equals(btn.attr("data-auto-embed"))) continue;
            String provider = btn.attr("data-provider-name");
            String lang = btn.attr("data-language-label");
            String playUrl = btn.attr("data-play-url");
            int langId;
            try { langId = Integer.parseInt(btn.attr("data-language-id")); } catch (NumberFormatException e) { langId = 0; }
            if (provider.isEmpty()) provider = "?";
            if (!playUrl.isEmpty()) hosters.add(new HosterLink(provider, lang, langId, playUrl));
        }
        return hosters;
    }

    public String resolveStreamUrl(String playUrl) throws IOException {
        String fullUrl = playUrl.startsWith("http") ? playUrl : BASE + playUrl;
        Request req = new Request.Builder()
                .url(fullUrl)
                .header("User-Agent", UA)
                .header("Referer", BASE + "/")
                .build();
        try (Response resp = client.newCall(req).execute()) {
            String location = resp.header("Location");
            if (location != null && !location.isEmpty()) return location;
            return resp.request().url().toString();
        }
    }
}
