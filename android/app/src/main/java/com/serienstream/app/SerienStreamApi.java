package com.serienstream.app;

import org.jsoup.Jsoup;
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
import java.nio.charset.StandardCharsets;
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

    private static final String BASE = "https://serienstream.to";
    private static final String UA = "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36";
    private static final long CACHE_MAX_AGE_MS = 24L * 60 * 60 * 1000;

    private final java.util.concurrent.ConcurrentHashMap<String, List<Cookie>> cookieStore = new java.util.concurrent.ConcurrentHashMap<>();
    private volatile boolean loggedIn = false;

    private final OkHttpClient client = new OkHttpClient.Builder()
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
        Request req = new Request.Builder().url(url).header("User-Agent", UA).build();
        try (Response resp = client.newCall(req).execute()) {
            String body = resp.body() != null ? resp.body().string() : "";
            return Jsoup.parse(body, url);
        }
    }

    public static class SeriesItem {
        public final String title;
        public final String slug;
        public final String search;
        public final char group;
        public final String sortKey;

        public SeriesItem(String title, String slug, String search) {
            this.title = title;
            this.slug = slug;
            this.search = search;
            this.sortKey = Normalizer.normalize(title, Normalizer.Form.NFD)
                    .replaceAll("\\p{M}", "").toLowerCase();
            char c = sortKey.isEmpty() ? '#' : sortKey.charAt(0);
            this.group = (c >= 'a' && c <= 'z') ? Character.toUpperCase(c) : '#';
        }
    }

    public static class SeasonInfo {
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

    public List<SeriesItem> getAllSeries(File cacheFile) throws IOException {
        if (cacheFile.exists() && System.currentTimeMillis() - cacheFile.lastModified() < CACHE_MAX_AGE_MS) {
            List<SeriesItem> cached = readCache(cacheFile);
            if (!cached.isEmpty()) return cached;
        }
        try {
            Document doc = fetch(BASE + "/serien");
            List<SeriesItem> list = new ArrayList<>();
            for (Element li : doc.select("li.series-item")) {
                Element a = li.selectFirst("a[href^=/serie/]");
                if (a == null) continue;
                String slug = a.attr("href").replace("/serie/", "");
                String title = a.text().trim();
                if (title.isEmpty() || slug.isEmpty()) continue;
                list.add(new SeriesItem(title, slug, li.attr("data-search").toLowerCase()));
            }
            if (list.isEmpty()) throw new IOException("empty series list");
            sort(list);
            writeCache(cacheFile, list);
            return list;
        } catch (IOException e) {
            if (cacheFile.exists()) {
                List<SeriesItem> stale = readCache(cacheFile);
                if (!stale.isEmpty()) return stale;
            }
            throw e;
        }
    }

    private static void sort(List<SeriesItem> list) {
        Collections.sort(list, (x, y) -> {
            if (x.group != y.group) return Character.compare(x.group, y.group);
            return x.sortKey.compareTo(y.sortKey);
        });
    }

    private static List<SeriesItem> readCache(File f) {
        List<SeriesItem> list = new ArrayList<>();
        try (BufferedReader r = new BufferedReader(new InputStreamReader(new FileInputStream(f), StandardCharsets.UTF_8))) {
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
        try (Writer w = new OutputStreamWriter(new FileOutputStream(f), StandardCharsets.UTF_8)) {
            for (SeriesItem s : list) {
                w.write(s.slug + "\t" + s.title.replace('\t', ' ') + "\t" + s.search.replace('\t', ' ') + "\n");
            }
        } catch (IOException ignored) {}
    }

    // ---------- series / seasons / episodes ----------

    public SeasonInfo getSeriesInfo(String slug) throws IOException {
        Document doc = fetch(BASE + "/serie/" + slug);
        SeasonInfo info = new SeasonInfo();

        Element titleEl = doc.selectFirst("h1, [itemprop=name]");
        info.title = titleEl != null ? titleEl.text() : slug;

        Element descEl = doc.selectFirst(".seri_des, [itemprop=description], .series-description, .description-text");
        if (descEl != null) info.description = descEl.text();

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
