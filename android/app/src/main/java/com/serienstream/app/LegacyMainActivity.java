package com.serienstream.app;

import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.text.Editable;
import android.text.TextWatcher;
import android.util.Log;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.InputMethodManager;
import android.widget.AbsListView;
import android.widget.BaseAdapter;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * The main screen on Android 2.3 - 4.4, with framework widgets only: series list, episodes and
 * hosters, as in MainActivity. Everything behind it (API, search, sync, downloads) is shared.
 */
public class LegacyMainActivity extends LegacyActivity {
    private enum Screen { LIST, SERIES, HOSTERS }

    private static final int REQUEST_PLAY = 1;

    private final ExecutorService executor = Executors.newCachedThreadPool();
    private final Handler handler = new Handler();
    private SerienStreamApi api;

    private View screenList, screenSeries, screenHosters, progress, titles;
    private TextView title, subtitle, empty, description, hosterTitle, binge;
    private EditText search;
    private ImageView back, searchButton, favorite, settings;
    private LinearLayout tabs, seasonChips;
    private ListView seriesList, episodeList, hosterList;
    private AlphabetBar alphabet;

    private Screen screen = Screen.LIST;
    private int loadingCount;
    private String shownLanguage;

    private List<SerienStreamApi.SeriesItem> allSeries = new ArrayList<>();
    private List<Object> rows = new ArrayList<>(); // String: a letter, SeriesItem: a series
    private final Map<Character, Integer> letters = new HashMap<>();
    private int listMode; // 0 all, 1 recent, 2 favorites
    private String query = "";
    private int searchGeneration;

    private String slug, seriesTitle;
    private int season;
    private List<Integer> seasons = new ArrayList<>();
    private List<SerienStreamApi.EpisodeItem> episodes = new ArrayList<>();
    private SerienStreamApi.EpisodeItem episode;
    private List<SerienStreamApi.HosterLink> hosters = new ArrayList<>();

    private interface Job<T> { T run() throws Exception; }
    private interface Then<T> { void run(T result); }

    /** Runs job in the background with the spinner on, then the rest on the main thread, if the screen still exists. */
    private <T> void load(Job<T> job, Then<T> then) {
        spinner(1);
        executor.execute(() -> {
            T result = null;
            Exception error = null;
            try {
                result = job.run();
            } catch (Exception e) {
                Log.w("SerienStream", "loading failed", e);
                error = e;
            }
            T r = result;
            Exception x = error;
            handler.post(() -> {
                if (destroyed) return;
                spinner(-1);
                if (x == null) then.run(r);
                else toast(getString(R.string.error_fmt, String.valueOf(x.getMessage())));
            });
        });
    }

    private void spinner(int change) {
        loadingCount += change;
        progress.setVisibility(loadingCount > 0 ? View.VISIBLE : View.GONE);
    }

    private void toast(String s) { Toast.makeText(this, s, Toast.LENGTH_LONG).show(); }

    static String time(long ms) {
        long s = Math.max(0, ms) / 1000;
        return s >= 3600 ? String.format(Locale.ROOT, "%d:%02d:%02d", s / 3600, (s / 60) % 60, s % 60)
                : String.format(Locale.ROOT, "%d:%02d", s / 60, s % 60);
    }

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        api = App.get().getApi();
        setContentView(R.layout.legacy_main);
        screenList = findViewById(R.id.screenList);
        screenSeries = findViewById(R.id.screenSeries);
        screenHosters = findViewById(R.id.screenHosters);
        progress = findViewById(R.id.progress);
        titles = findViewById(R.id.titles);
        title = (TextView) findViewById(R.id.title);
        subtitle = (TextView) findViewById(R.id.subtitle);
        empty = (TextView) findViewById(R.id.empty);
        description = (TextView) findViewById(R.id.description);
        hosterTitle = (TextView) findViewById(R.id.hosterTitle);
        tabs = (LinearLayout) findViewById(R.id.tabs);
        seasonChips = (LinearLayout) findViewById(R.id.seasons);
        seriesList = (ListView) findViewById(R.id.series);
        episodeList = (ListView) findViewById(R.id.episodes);
        hosterList = (ListView) findViewById(R.id.hosters);
        alphabet = (AlphabetBar) findViewById(R.id.alphabet);

        back = icon(R.id.back, LegacyIcon.Shape.BACK, 24, this::goBack);
        searchButton = icon(R.id.searchButton, LegacyIcon.Shape.SEARCH, 24, () -> setSearching(true));
        favorite = icon(R.id.favorite, LegacyIcon.Shape.STAR_EMPTY, 26, this::toggleFavorite);
        settings = icon(R.id.settings, LegacyIcon.Shape.SETTINGS, 26, () -> startActivity(new Intent(this, LegacySettingsActivity.class)));
        binge = (TextView) findViewById(R.id.binge);
        binge.setSelected(Prefs.binge(this));
        binge.setOnClickListener(v -> {
            boolean on = !Prefs.binge(this);
            Prefs.setBinge(this, on);
            binge.setSelected(on);
        });

        seriesList.setAdapter(seriesAdapter);
        seriesList.setOnItemClickListener((p, v, i, id) -> {
            Object row = rows.get(i);
            if (row instanceof SerienStreamApi.SeriesItem) openSeries((SerienStreamApi.SeriesItem) row);
        });
        episodeList.setAdapter(episodeAdapter);
        episodeList.setOnItemClickListener((p, v, i, id) -> openEpisode(episodes.get(i)));
        hosterList.setAdapter(hosterAdapter);
        hosterList.setOnItemClickListener((p, v, i, id) -> {
            SerienStreamApi.HosterLink h = hosters.get(i);
            load(() -> api.resolveStreamUrl(h.playUrl), url -> play(Collections.singletonList(url)));
        });
        alphabet.setListener(letter -> {
            String order = "#ABCDEFGHIJKLMNOPQRSTUVWXYZ";
            for (int i = order.indexOf(letter); i < order.length(); i++) {
                Integer at = letters.get(order.charAt(i));
                if (at != null) {
                    seriesList.setSelection(at);
                    return;
                }
            }
        });

        search = (EditText) findViewById(R.id.search);
        search.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void afterTextChanged(Editable e) {
                handler.removeCallbacks(runSearch);
                handler.postDelayed(runSearch, 250);
            }
        });
        search.setOnEditorActionListener((v, action, e) -> {
            keyboard(false);
            return true;
        });
        seriesList.setOnScrollListener(new AbsListView.OnScrollListener() {
            @Override public void onScrollStateChanged(AbsListView v, int s) {
                if (s == SCROLL_STATE_TOUCH_SCROLL && search.getVisibility() == View.VISIBLE) keyboard(false);
            }
            @Override public void onScroll(AbsListView v, int a, int b, int c) {}
        });

        labels();
        show(Screen.LIST);
        loadSeries();
        LegacyUpdateUi.offerIfAvailable(this);
    }

    /** Everything that depends on the language and is not set again by show(). */
    private void labels() {
        shownLanguage = Prefs.lang(this);
        search.setHint(R.string.search_hint);
        tabs.removeAllViews();
        int[] names = {R.string.tab_all, R.string.tab_recent, R.string.tab_favorites};
        for (int i = 0; i < names.length; i++) {
            int mode = i;
            tabs.addView(chip(getString(names[i]), i == listMode, v -> {
                listMode = mode;
                select(tabs, v);
                filter();
                seriesList.setSelection(0);
            }));
        }
    }

    private TextView chip(String text, boolean selected, View.OnClickListener onClick) {
        float d = getResources().getDisplayMetrics().density;
        TextView v = new TextView(this);
        v.setText(text);
        v.setTextColor(WHITE);
        v.setTextSize(14);
        v.setGravity(android.view.Gravity.CENTER);
        v.setBackgroundResource(R.drawable.legacy_chip);
        v.setPadding(Math.round(14 * d), 0, Math.round(14 * d), 0);
        v.setFocusable(true);
        v.setSelected(selected);
        v.setOnClickListener(onClick);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, Math.round(34 * d));
        lp.rightMargin = Math.round(8 * d);
        v.setLayoutParams(lp);
        return v;
    }

    private static void select(LinearLayout group, View chosen) {
        for (int i = 0; i < group.getChildCount(); i++) group.getChildAt(i).setSelected(group.getChildAt(i) == chosen);
    }

    // ==================== navigation ====================

    private void show(Screen s) {
        screen = s;
        if (s != Screen.LIST) keyboard(false);
        boolean searching = search.getVisibility() == View.VISIBLE;
        screenList.setVisibility(s == Screen.LIST ? View.VISIBLE : View.GONE);
        screenSeries.setVisibility(s == Screen.SERIES ? View.VISIBLE : View.GONE);
        screenHosters.setVisibility(s == Screen.HOSTERS ? View.VISIBLE : View.GONE);
        if (s != Screen.LIST && searching) { // the query stays for coming back
            search.setVisibility(View.GONE);
            titles.setVisibility(View.VISIBLE);
            searching = false;
        } else if (s == Screen.LIST && query.length() > 0) {
            search.setVisibility(View.VISIBLE);
            titles.setVisibility(View.GONE);
            searching = true;
        }
        back.setVisibility(s != Screen.LIST || searching ? View.VISIBLE : View.GONE);
        searchButton.setVisibility(s == Screen.LIST && !searching ? View.VISIBLE : View.GONE);
        settings.setVisibility(s == Screen.LIST && !searching ? View.VISIBLE : View.GONE);
        favorite.setVisibility(s == Screen.SERIES ? View.VISIBLE : View.GONE);
        String sub = null;
        if (s == Screen.LIST) {
            title.setText(R.string.app_name);
            if (!allSeries.isEmpty()) sub = getString(R.string.series_count, allSeries.size());
        } else if (s == Screen.SERIES) {
            title.setText(seriesTitle);
            updateFavorite();
        } else {
            title.setText(getString(R.string.season_n, season) + " · " + getString(R.string.episode_short, episode.number));
            sub = seriesTitle;
        }
        subtitle.setText(sub);
        subtitle.setVisibility(sub == null ? View.GONE : View.VISIBLE);
    }

    private void goBack() {
        if (screen == Screen.HOSTERS) show(Screen.SERIES);
        else if (screen == Screen.SERIES) {
            show(Screen.LIST);
            if (listMode != 0) filter(); // favorites or the order may have changed
        } else if (search.getVisibility() == View.VISIBLE) setSearching(false);
        else finish();
    }

    @Override public void onBackPressed() { goBack(); }

    @Override public boolean onSearchRequested() { // the search key of older devices
        if (screen == Screen.LIST) setSearching(true);
        return true;
    }

    private void toggleFavorite() {
        Prefs.setFavorite(this, slug, seriesTitle, !Prefs.isFavorite(this, slug));
        Sync.request();
        updateFavorite();
    }

    private void updateFavorite() {
        boolean on = Prefs.isFavorite(this, slug);
        favorite.setImageDrawable(new LegacyIcon(this, on ? LegacyIcon.Shape.STAR : LegacyIcon.Shape.STAR_EMPTY, 26, on ? ACCENT : WHITE));
    }

    private final Runnable downloadTicker = new Runnable() {
        @Override public void run() {
            if (screen == Screen.SERIES) episodeAdapter.notifyDataSetChanged();
            handler.postDelayed(this, 1500);
        }
    };

    @Override
    protected void onResume() {
        super.onResume();
        if (!Prefs.lang(this).equals(shownLanguage)) { // changed in the settings
            LegacyPlatform.applyLocale(this);
            labels();
            show(screen);
        }
        filterKeepingPlace();
        episodeAdapter.notifyDataSetChanged();
        Sync.setOnChanged(() -> {
            filterKeepingPlace();
            episodeAdapter.notifyDataSetChanged();
            if (screen == Screen.SERIES) updateFavorite();
        });
        Sync.request();
        handler.removeCallbacks(downloadTicker);
        handler.post(downloadTicker);
    }

    @Override
    protected void onPause() {
        super.onPause();
        Sync.setOnChanged(null);
        handler.removeCallbacks(downloadTicker);
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        if (Binge.preloader == preloader) Binge.preloader = null;
        handler.removeCallbacksAndMessages(null);
        executor.shutdown();
    }

    // ==================== series list ====================

    /** Shows the saved list at once and swaps in the current one if it differs. */
    private void loadSeries() {
        File cache = new File(getCacheDir(), "series.tsv");
        spinner(1);
        executor.execute(() -> {
            List<SerienStreamApi.SeriesItem> cached = api.getCachedSeries(cache);
            if (!cached.isEmpty()) handler.post(() -> setSeries(cached));
            List<SerienStreamApi.SeriesItem> fresh = null;
            String error = null;
            try {
                fresh = api.fetchAllSeries(cache);
            } catch (Exception e) {
                Log.w("SerienStream", "series list refresh failed", e);
                error = String.valueOf(e.getMessage());
            }
            List<SerienStreamApi.SeriesItem> list = fresh;
            String failed = error;
            handler.post(() -> {
                if (destroyed) return;
                spinner(-1);
                if (list != null) {
                    if (!SerienStreamApi.sameSeries(cached, list)) setSeries(list);
                } else if (cached.isEmpty()) toast(getString(R.string.error_fmt, failed));
            });
        });
    }

    private void setSeries(List<SerienStreamApi.SeriesItem> list) {
        if (destroyed) return;
        int first = seriesList.getFirstVisiblePosition();
        View top = seriesList.getChildAt(0);
        Object at = first < rows.size() ? rows.get(first) : null;
        allSeries = list;
        if (query.length() > 0) runSearch.run(); else filter();
        if (at instanceof SerienStreamApi.SeriesItem && top != null) { // same series stays on top
            String s = ((SerienStreamApi.SeriesItem) at).slug;
            for (int i = 0; i < rows.size(); i++) {
                Object r = rows.get(i);
                if (r instanceof SerienStreamApi.SeriesItem && ((SerienStreamApi.SeriesItem) r).slug.equals(s)) {
                    seriesList.setSelectionFromTop(i, top.getTop());
                    break;
                }
            }
        }
        if (screen == Screen.LIST) show(Screen.LIST);
    }

    private void filterKeepingPlace() { if (listMode != 0 && query.length() == 0) filter(); }

    /** The list for the chosen tab; searches go through runSearch. */
    private void filter() {
        if (query.length() > 0) return;
        List<Object> out = new ArrayList<>();
        letters.clear();
        if (listMode == 0) {
            char last = 0;
            for (SerienStreamApi.SeriesItem s : allSeries) {
                if (s.group != last) {
                    last = s.group;
                    letters.put(last, out.size());
                    out.add(String.valueOf(last));
                }
                out.add(s);
            }
        } else {
            Map<String, SerienStreamApi.SeriesItem> bySlug = new HashMap<>();
            for (SerienStreamApi.SeriesItem s : allSeries) bySlug.put(s.slug, s);
            if (listMode == 1) {
                for (String[] r : Prefs.recent(this)) {
                    SerienStreamApi.SeriesItem s = bySlug.get(r[0]);
                    out.add(s != null ? s : new SerienStreamApi.SeriesItem(r[1], r[0], ""));
                }
            } else {
                List<SerienStreamApi.SeriesItem> favorites = new ArrayList<>();
                for (String f : Prefs.favoriteSlugs(this)) if (bySlug.get(f) != null) favorites.add(bySlug.get(f));
                Collections.sort(favorites, (a, b) -> a.sortKey.compareTo(b.sortKey));
                out.addAll(favorites);
            }
        }
        setRows(out);
    }

    private void setRows(List<Object> list) {
        rows = list;
        seriesAdapter.notifyDataSetChanged();
        boolean plain = query.length() == 0;
        tabs.setVisibility(plain ? View.VISIBLE : View.GONE);
        alphabet.setVisibility(plain && listMode == 0 ? View.VISIBLE : View.GONE);
        empty.setText(plain && listMode == 1 ? R.string.empty_recent : plain && listMode == 2 ? R.string.empty_favorites : R.string.no_results);
        empty.setVisibility(list.isEmpty() && (!allSeries.isEmpty() || listMode != 0) ? View.VISIBLE : View.GONE);
    }

    private void setSearching(boolean on) {
        search.setVisibility(on ? View.VISIBLE : View.GONE);
        titles.setVisibility(on ? View.GONE : View.VISIBLE);
        if (on) search.requestFocus();
        keyboard(on);
        if (!on) {
            search.setText("");
            handler.removeCallbacks(runSearch);
            searchGeneration++;
            query = "";
            filter();
            seriesList.setSelection(0);
        }
        show(Screen.LIST);
    }

    private void keyboard(boolean on) {
        InputMethodManager m = (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
        if (on) m.showSoftInput(search, 0);
        else m.hideSoftInputFromWindow(search.getWindowToken(), 0);
    }

    private final Runnable runSearch = new Runnable() {
        @Override public void run() {
            int g = ++searchGeneration;
            String q = search.getText().toString().trim().toLowerCase(Locale.ROOT);
            if (q.length() == 0) {
                boolean changed = query.length() > 0;
                query = "";
                if (changed) filter();
                return;
            }
            List<SerienStreamApi.SeriesItem> all = allSeries;
            executor.execute(() -> {
                List<Object> found = new ArrayList<>(Search.filter(all, q));
                handler.post(() -> {
                    if (g != searchGeneration || destroyed) return; // the user typed on
                    boolean changed = !q.equals(query);
                    query = q;
                    setRows(found);
                    if (changed) seriesList.setSelection(0);
                });
            });
        }
    };

    private final BaseAdapter seriesAdapter = new BaseAdapter() {
        @Override public int getCount() { return rows.size(); }
        @Override public Object getItem(int i) { return rows.get(i); }
        @Override public long getItemId(int i) { return i; }
        @Override public int getViewTypeCount() { return 2; }
        @Override public int getItemViewType(int i) { return rows.get(i) instanceof String ? 0 : 1; }
        @Override public boolean areAllItemsEnabled() { return false; }
        @Override public boolean isEnabled(int i) { return i < rows.size() && !(rows.get(i) instanceof String); }
        @Override public View getView(int i, View v, ViewGroup parent) {
            Object row = rows.get(i);
            if (v == null) v = inflate(row instanceof String ? R.layout.legacy_header : R.layout.legacy_row, parent);
            ((TextView) v).setText(row instanceof String ? (String) row : ((SerienStreamApi.SeriesItem) row).title);
            return v;
        }
    };

    private View inflate(int layout, ViewGroup parent) { return LayoutInflater.from(this).inflate(layout, parent, false); }

    // ==================== series ====================

    private void openSeries(SerienStreamApi.SeriesItem s) {
        slug = s.slug;
        seriesTitle = s.title;
        season = -1;
        description.setVisibility(View.GONE);
        seasonChips.removeAllViews();
        setEpisodes(new ArrayList<>());
        show(Screen.SERIES);
        load(() -> api.getSeriesInfo(s.slug), info -> {
            if (!s.slug.equals(slug)) return;
            description.setText(info.description);
            description.setVisibility(info.description == null || info.description.length() == 0 ? View.GONE : View.VISIBLE);
            seasons = info.seasons;
            for (int n : info.seasons) {
                TextView c = chip(n == 0 ? getString(R.string.season_specials) : getString(R.string.season_n, n), false, v -> openSeason(n));
                c.setTag(n);
                seasonChips.addView(c);
            }
            if (!info.seasons.isEmpty()) openSeason(info.seasons.get(0));
        });
    }

    private void showSeason(int n, List<SerienStreamApi.EpisodeItem> list) {
        season = n;
        select(seasonChips, seasonChips.findViewWithTag(n));
        setEpisodes(list);
    }

    private void setEpisodes(List<SerienStreamApi.EpisodeItem> list) {
        episodes = list;
        episodeAdapter.notifyDataSetChanged();
    }

    private void openSeason(int n) {
        if (n == season) return;
        String s = slug;
        showSeason(n, new ArrayList<>());
        load(() -> api.getEpisodes(s, n), list -> {
            if (!s.equals(slug) || n != season) return;
            setEpisodes(list);
            int first = 0; // the first one not seen yet
            while (first < list.size() - 1 && Prefs.isSeen(this, s, n, list.get(first).number)) first++;
            episodeList.setSelection(first);
        });
    }

    private String episodeTitle(SerienStreamApi.EpisodeItem e) {
        String a = Prefs.isGerman(this) ? e.titleDe : e.titleEn, b = Prefs.isGerman(this) ? e.titleEn : e.titleDe;
        return a.length() > 0 ? a : b.length() > 0 ? b : getString(R.string.episode_fallback, e.number);
    }

    private final BaseAdapter episodeAdapter = new BaseAdapter() {
        @Override public int getCount() { return episodes.size(); }
        @Override public Object getItem(int i) { return episodes.get(i); }
        @Override public long getItemId(int i) { return i; }
        @Override public View getView(int i, View v, ViewGroup parent) {
            Context c = LegacyMainActivity.this;
            if (v == null) v = inflate(R.layout.legacy_episode, parent);
            SerienStreamApi.EpisodeItem e = episodes.get(i);
            String s = slug;
            int n = season;
            boolean seen = Prefs.isSeen(c, s, n, e.number);
            ((TextView) v.findViewById(R.id.number)).setText(getString(R.string.episode_short, e.number));
            TextView main = (TextView) v.findViewById(R.id.main);
            main.setText(episodeTitle(e));
            main.setTextColor(seen ? 0x80FFFFFF : WHITE);
            String other = Prefs.isGerman(c) ? e.titleEn : e.titleDe;
            optional(v, R.id.other, other.equals(episodeTitle(e)) ? "" : other);
            long[] at = seen ? null : Prefs.getProgress(c, s, n, e.number);
            optional(v, R.id.resume, at == null ? "" : getString(R.string.resume_badge, time(at[0]) + " / " + time(at[1])));

            CheckBox box = (CheckBox) v.findViewById(R.id.seen);
            box.setOnCheckedChangeListener(null);
            box.setChecked(seen);
            box.setOnCheckedChangeListener((b, on) -> {
                Prefs.setSeen(c, s, n, e.number, on);
                main.setTextColor(on ? 0x80FFFFFF : WHITE);
                Sync.request();
            });

            int state = Downloads.state(c, s, n, e.number);
            boolean running = state != Downloads.NONE && state != Downloads.DONE;
            ((TextView) v.findViewById(R.id.downloadText)).setText(running ? state + "%" : "");
            ImageView icon = (ImageView) v.findViewById(R.id.downloadIcon);
            if (icon.getTag() == null || (Integer) icon.getTag() != (running ? 0 : state)) {
                icon.setTag(running ? 0 : state);
                icon.setImageDrawable(running ? null : new LegacyIcon(c,
                        state == Downloads.DONE ? LegacyIcon.Shape.CHECK : LegacyIcon.Shape.DOWNLOAD, 24, ACCENT));
            }
            v.findViewById(R.id.download).setOnClickListener(x -> onDownload(s, n, e));
            return v;
        }
    };

    private static void optional(View row, int id, String text) {
        TextView t = (TextView) row.findViewById(id);
        t.setText(text);
        t.setVisibility(text.length() == 0 ? View.GONE : View.VISIBLE);
    }

    private void onDownload(String s, int n, SerienStreamApi.EpisodeItem e) {
        int state = Downloads.state(this, s, n, e.number);
        if (state == Downloads.NONE) {
            DownloadService.enqueue(this, s, seriesTitle, n, e.number, episodeTitle(e), language());
            return;
        }
        boolean done = state == Downloads.DONE;
        new AlertDialog.Builder(this)
                .setTitle(done ? R.string.download_delete : R.string.download_cancel)
                .setPositiveButton(done ? R.string.download_delete_yes : R.string.download_cancel_yes, (d, w) -> {
                    DownloadService.cancel(this, Prefs.seenKey(s, n, e.number));
                    Downloads.remove(this, s, n, e.number);
                    episodeAdapter.notifyDataSetChanged();
                })
                .setNegativeButton(R.string.download_keep, null)
                .show();
    }

    // ==================== playback ====================

    private int language() { return Prefs.isGerman(this) ? 1 : 2; }

    private void openEpisode(SerienStreamApi.EpisodeItem e) {
        episode = e;
        String s = slug;
        int n = season;
        File local = Downloads.file(this, s, n, e.number);
        if (local != null) {
            play(Collections.singletonList(Uri.fromFile(local).toString()));
            return;
        }
        boolean direct = Prefs.binge(this);
        load(() -> {
            List<SerienStreamApi.HosterLink> all = hostersFor(s, n, e.number);
            return new Object[]{all, direct ? resolve(all) : null};
        }, r -> {
            if (!s.equals(slug) || n != season || episode != e || screen == Screen.LIST) return;
            @SuppressWarnings("unchecked") List<SerienStreamApi.HosterLink> all = (List<SerienStreamApi.HosterLink>) r[0];
            @SuppressWarnings("unchecked") List<String> urls = (List<String>) r[1];
            if (urls != null && !urls.isEmpty()) {
                play(urls);
                return;
            }
            hosters = all;
            hosterAdapter.notifyDataSetChanged();
            hosterTitle.setText(episodeTitle(e) + "\n" + (all.isEmpty() ? getString(R.string.no_hosters_lang,
                    getString(Prefs.isGerman(this) ? R.string.dub_german : R.string.dub_english)) : getString(R.string.choose_hoster)));
            show(Screen.HOSTERS);
        });
    }

    private List<SerienStreamApi.HosterLink> hostersFor(String s, int n, int e) throws IOException {
        List<SerienStreamApi.HosterLink> out = new ArrayList<>();
        for (SerienStreamApi.HosterLink h : api.getHosterLinks(s, n, e)) if (h.languageId == language()) out.add(h);
        return out;
    }

    private List<String> resolve(List<SerienStreamApi.HosterLink> links) {
        List<String> urls = new ArrayList<>();
        for (SerienStreamApi.HosterLink h : links) {
            if (urls.size() == 3) break;
            try {
                urls.add(api.resolveStreamUrl(h.playUrl));
            } catch (IOException ignored) {}
        }
        return urls;
    }

    private final BaseAdapter hosterAdapter = new BaseAdapter() {
        @Override public int getCount() { return hosters.size(); }
        @Override public Object getItem(int i) { return hosters.get(i); }
        @Override public long getItemId(int i) { return i; }
        @Override public View getView(int i, View v, ViewGroup parent) {
            if (v == null) v = inflate(R.layout.legacy_row, parent);
            ((TextView) v).setText(hosters.get(i).provider);
            return v;
        }
    };

    private void play(List<String> urls) {
        long[] at = Prefs.getProgress(this, slug, season, episode.number);
        if (at == null) {
            launch(urls, 0);
            return;
        }
        new AlertDialog.Builder(this)
                .setTitle(R.string.resume_title)
                .setPositiveButton(getString(R.string.resume_at, time(at[0])), (d, w) -> launch(urls, at[0]))
                .setNegativeButton(R.string.restart, (d, w) -> {
                    Prefs.clearProgress(this, slug, season, episode.number);
                    launch(urls, 0);
                })
                .show();
    }

    private String playerTitle(int n, int e) { return seriesTitle + " — S" + n + " E" + e; }

    private void launch(List<String> urls, long startMs) {
        Prefs.addRecent(this, slug, seriesTitle);
        preloaded = null;
        if (Prefs.binge(this)) Binge.preloader = preloader;
        startActivityForResult(LegacyPlayerActivity.newIntent(this, new ArrayList<>(urls),
                playerTitle(season, episode.number), slug, season, episode.number, startMs), REQUEST_PLAY);
    }

    @Override
    protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request != REQUEST_PLAY || result != RESULT_OK || data == null
                || !data.getBooleanExtra(LegacyPlayerActivity.EXTRA_ENDED, false) || episode == null) return;
        Prefs.setSeen(this, slug, season, episode.number, true);
        Sync.request();
        episodeAdapter.notifyDataSetChanged();
        if (!Prefs.binge(this)) return;
        // not preloaded in time: find the next episode now
        Next from = here();
        load(() -> findNext(from), n -> {
            if (!from.slug.equals(slug)) return;
            if (n == null) {
                toast(getString(R.string.binge_end));
                return;
            }
            if (n.season != season) showSeason(n.season, n.episodes);
            openEpisode(n.episode);
        });
    }

    /** An episode with what is needed to find the one after it. */
    private static final class Next {
        String slug;
        int season;
        SerienStreamApi.EpisodeItem episode;
        List<SerienStreamApi.EpisodeItem> episodes;
        List<Integer> seasons;
    }

    private Next preloaded;

    private Next here() {
        Next n = new Next();
        n.slug = slug;
        n.season = season;
        n.episode = episode;
        n.episodes = episodes;
        n.seasons = seasons;
        return n;
    }

    /** Background thread. Null when the series has no further episode. */
    private Next findNext(Next from) throws IOException {
        Next n = new Next();
        n.slug = from.slug;
        n.seasons = from.seasons;
        n.season = from.season;
        n.episodes = from.episodes;
        for (int i = 0; i + 1 < from.episodes.size(); i++) {
            if (from.episodes.get(i).number == from.episode.number) {
                n.episode = from.episodes.get(i + 1);
                return n;
            }
        }
        int at = from.seasons.indexOf(from.season);
        if (at < 0 || at + 1 >= from.seasons.size()) return null;
        n.season = from.seasons.get(at + 1);
        n.episodes = api.getEpisodes(n.slug, n.season);
        if (n.episodes.isEmpty()) return null;
        n.episode = n.episodes.get(0);
        return n;
    }

    private final Binge.Preloader preloader = new Binge.Preloader() {
        @Override public void preload(Binge.Done done) {
            Next from = here();
            executor.execute(() -> {
                try {
                    Next n = findNext(from);
                    if (n == null) return;
                    File local = Downloads.file(LegacyMainActivity.this, n.slug, n.season, n.episode.number);
                    List<String> urls = local != null ? Collections.singletonList(Uri.fromFile(local).toString())
                            : resolve(hostersFor(n.slug, n.season, n.episode.number));
                    if (urls.isEmpty()) return;
                    handler.post(() -> {
                        preloaded = n;
                        done.onNext(urls, n.season, n.episode.number, playerTitle(n.season, n.episode.number));
                    });
                } catch (Exception e) { // the normal way is tried when the episode is over
                    Log.w("SerienStream", "preloading the next episode failed", e);
                }
            });
        }

        /** The player is already playing the preloaded episode. */
        @Override public void advance() {
            Next n = preloaded;
            preloaded = null;
            if (n == null || !n.slug.equals(slug)) return;
            Prefs.setSeen(LegacyMainActivity.this, slug, season, episode.number, true);
            Prefs.addRecent(LegacyMainActivity.this, slug, seriesTitle);
            if (n.season != season) showSeason(n.season, n.episodes);
            episode = n.episode;
            episodeAdapter.notifyDataSetChanged();
            Sync.request();
        }
    };
}
