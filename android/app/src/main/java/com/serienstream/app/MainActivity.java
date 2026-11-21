package com.serienstream.app;

import android.content.Intent;
import android.content.res.ColorStateList;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.LayoutInflater;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.view.ViewGroup;
import android.widget.CheckBox;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.OnBackPressedCallback;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AppCompatActivity;
import androidx.appcompat.widget.SearchView;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.google.android.material.appbar.MaterialToolbar;
import com.google.android.material.chip.Chip;
import com.google.android.material.chip.ChipGroup;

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

public class MainActivity extends AppCompatActivity {

    private enum Screen { LIST, SERIES, HOSTERS }

    private SerienStreamApi api;
    private final ExecutorService executor = Executors.newCachedThreadPool();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    private MaterialToolbar toolbar;
    private ProgressBar progressBar;
    private View screenList, screenSeries, screenHosters;
    private RecyclerView seriesList, episodesList, hosterList;
    private AlphabetBar alphabetBar;
    private TextView emptyText, descriptionText, hosterTitle;
    private ChipGroup seasonChips;
    private SearchView searchView;

    private Screen screen = Screen.LIST;
    private List<SerienStreamApi.SeriesItem> allSeries = new ArrayList<>();
    private final Map<Character, Integer> letterPositions = new HashMap<>();
    private SeriesAdapter seriesAdapter;
    private LinearLayoutManager seriesLayout;

    private String currentSlug, currentTitle;
    private int currentSeason = 1;
    private SerienStreamApi.EpisodeItem currentEpisode;
    private boolean german;
    private boolean binge;
    private boolean ignoreChipEvents;
    private List<SerienStreamApi.EpisodeItem> currentEpisodes = new ArrayList<>();
    private List<Integer> currentSeasons = new ArrayList<>();
    private TextView hosterEmpty;
    private int listMode = 0; // 0 all, 1 recent, 2 favorites
    private ChipGroup listTabs;
    private MenuItem favItem;

    private final ActivityResultLauncher<Intent> playerLauncher = registerForActivityResult(
            new ActivityResultContracts.StartActivityForResult(), r -> {
                boolean ended = r.getResultCode() == RESULT_OK && r.getData() != null
                        && r.getData().getBooleanExtra(PlayerActivity.EXTRA_ENDED, false);
                if (ended && currentSlug != null && currentEpisode != null) {
                    Prefs.setSeen(this, currentSlug, currentSeason, currentEpisode.number, true);
                    if (episodesList.getAdapter() != null)
                        episodesList.getAdapter().notifyDataSetChanged();
                }
                if (binge && ended) {
                    playNext();
                }
            });

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);
        api = App.get().getApi();
        german = Prefs.isGerman(this);
        binge = Prefs.binge(this);

        toolbar = findViewById(R.id.toolbar);
        progressBar = findViewById(R.id.progressBar);
        screenList = findViewById(R.id.screenList);
        screenSeries = findViewById(R.id.screenSeries);
        screenHosters = findViewById(R.id.screenHosters);
        seriesList = findViewById(R.id.seriesList);
        alphabetBar = findViewById(R.id.alphabetBar);
        emptyText = findViewById(R.id.emptyText);
        descriptionText = findViewById(R.id.descriptionText);
        seasonChips = findViewById(R.id.seasonChips);
        episodesList = findViewById(R.id.episodesList);
        hosterList = findViewById(R.id.hosterList);
        hosterTitle = findViewById(R.id.hosterTitle);
        hosterEmpty = findViewById(R.id.hosterEmpty);
        listTabs = findViewById(R.id.listTabs);
        listTabs.setOnCheckedStateChangeListener((g, ids) -> {
            if (ids.isEmpty()) return;
            int id = ids.get(0);
            listMode = id == R.id.tabRecent ? 1 : id == R.id.tabFav ? 2 : 0;
            applyFilter(lastQuery);
            seriesList.scrollToPosition(0);
        });

        View root = findViewById(R.id.root);
        ViewCompat.setOnApplyWindowInsetsListener(root, (v, insets) -> {
            Insets bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() | WindowInsetsCompat.Type.displayCutout());
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom);
            return WindowInsetsCompat.CONSUMED;
        });

        setupToolbar();

        seriesLayout = new LinearLayoutManager(this);
        seriesList.setLayoutManager(seriesLayout);
        seriesAdapter = new SeriesAdapter(item -> openSeries(item.slug, item.title));
        seriesList.setAdapter(seriesAdapter);
        episodesList.setLayoutManager(new LinearLayoutManager(this));
        hosterList.setLayoutManager(new LinearLayoutManager(this));

        alphabetBar.setListener(this::jumpToLetter);

        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override
            public void handleOnBackPressed() {
                if (screen == Screen.HOSTERS) {
                    show(Screen.SERIES);
                } else if (screen == Screen.SERIES) {
                    show(Screen.LIST);
                } else if (searchView != null && !searchView.isIconified()) {
                    toolbar.getMenu().findItem(R.id.action_search).collapseActionView();
                } else {
                    setEnabled(false);
                    getOnBackPressedDispatcher().onBackPressed();
                }
            }
        });

        show(Screen.LIST);
        loadSeries();
    }

    // ==================== toolbar / navigation ====================

    private void setupToolbar() {
        toolbar.inflateMenu(R.menu.main);
        MenuItem searchItem = toolbar.getMenu().findItem(R.id.action_search);
        searchView = (SearchView) searchItem.getActionView();
        searchView.setQueryHint(getString(R.string.search_hint));
        searchView.setMaxWidth(Integer.MAX_VALUE);
        searchView.setOnQueryTextListener(new SearchView.OnQueryTextListener() {
            @Override public boolean onQueryTextSubmit(String q) { applyFilter(q); return true; }
            @Override public boolean onQueryTextChange(String q) { applyFilter(q); return true; }
        });
        favItem = toolbar.getMenu().findItem(R.id.action_fav);
        MenuItem bingeItem = toolbar.getMenu().findItem(R.id.action_binge);
        MenuItem settingsItem = toolbar.getMenu().findItem(R.id.action_settings);
        bingeItem.setChecked(binge);
        searchItem.setOnActionExpandListener(new MenuItem.OnActionExpandListener() {
            @Override
            public boolean onMenuItemActionExpand(MenuItem item) {
                bingeItem.setVisible(false);
                settingsItem.setVisible(false);
                return true;
            }

            @Override
            public boolean onMenuItemActionCollapse(MenuItem item) {
                applyFilter("");
                bingeItem.setVisible(true);
                settingsItem.setVisible(screen == Screen.LIST);
                return true;
            }
        });
        toolbar.setOnMenuItemClickListener(item -> {
            if (item.getItemId() == R.id.action_settings) {
                startActivity(new Intent(this, SettingsActivity.class));
                return true;
            }
            if (item.getItemId() == R.id.action_fav && currentSlug != null) {
                boolean on = !Prefs.isFavorite(this, currentSlug);
                Prefs.setFavorite(this, currentSlug, currentTitle != null ? currentTitle : currentSlug, on);
                updateFavIcon();
                return true;
            }
            if (item.getItemId() == R.id.action_binge) {
                binge = !item.isChecked();
                item.setChecked(binge);
                Prefs.setBinge(this, binge);
                return true;
            }
            return false;
        });
        toolbar.setNavigationOnClickListener(v -> getOnBackPressedDispatcher().onBackPressed());
    }

    private void show(Screen s) {
        screen = s;
        screenList.setVisibility(s == Screen.LIST ? View.VISIBLE : View.GONE);
        screenSeries.setVisibility(s == Screen.SERIES ? View.VISIBLE : View.GONE);
        screenHosters.setVisibility(s == Screen.HOSTERS ? View.VISIBLE : View.GONE);

        Menu menu = toolbar.getMenu();
        MenuItem searchItem = menu.findItem(R.id.action_search);
        if (s != Screen.LIST && searchItem.isActionViewExpanded()) searchItem.collapseActionView();
        searchItem.setVisible(s == Screen.LIST);
        menu.findItem(R.id.action_binge).setVisible(true);
        favItem.setVisible(s == Screen.SERIES);
        if (s == Screen.SERIES) updateFavIcon();
        menu.findItem(R.id.action_settings).setVisible(s == Screen.LIST);

        if (s == Screen.LIST) {
            toolbar.setNavigationIcon(null);
            toolbar.setTitle(R.string.app_name);
            toolbar.setSubtitle(allSeries.isEmpty() ? null : getString(R.string.series_count, allSeries.size()));
        } else {
            toolbar.setNavigationIcon(androidx.appcompat.R.drawable.abc_ic_ab_back_material);
            toolbar.setSubtitle(null);
            if (s == Screen.SERIES) {
                toolbar.setTitle(currentTitle != null ? currentTitle : currentSlug);
            } else {
                toolbar.setTitle(getString(R.string.season_n, currentSeason) + " · "
                        + getString(R.string.episode_short, currentEpisode.number));
            }
        }
    }

    private void updateFavIcon() {
        boolean fav = currentSlug != null && Prefs.isFavorite(this, currentSlug);
        favItem.setTitle(fav ? "★" : "☆");
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (seriesAdapter != null) applyFilterKeepScroll();
        if (episodesList != null && episodesList.getAdapter() != null)
            episodesList.getAdapter().notifyDataSetChanged();
    }

    private void applyFilterKeepScroll() {
        if (listMode == 0) return;
        applyFilter(lastQuery);
    }

    private void showLoading(boolean on) {
        progressBar.setVisibility(on ? View.VISIBLE : View.GONE);
    }

    private void toast(Exception e) {
        Toast.makeText(this, getString(R.string.error_fmt, String.valueOf(e.getMessage())), Toast.LENGTH_LONG).show();
    }

    // ==================== A-Z series list ====================

    private void loadSeries() {
        showLoading(true);
        File cache = new File(getCacheDir(), "series.tsv");
        executor.execute(() -> {
            try {
                List<SerienStreamApi.SeriesItem> list = api.getAllSeries(cache);
                mainHandler.post(() -> {
                    showLoading(false);
                    allSeries = list;
                    applyFilter("");
                    if (screen == Screen.LIST) {
                        toolbar.setSubtitle(getString(R.string.series_count, allSeries.size()));
                    }
                });
            } catch (Exception e) {
                mainHandler.post(() -> {
                    showLoading(false);
                    toast(e);
                });
            }
        });
    }

    private String lastQuery = "";

    private void applyFilter(String query) {
        String q = query == null ? "" : query.trim().toLowerCase(Locale.ROOT);
        boolean changed = !q.equals(lastQuery);
        lastQuery = q;
        List<Object> rows = new ArrayList<>();
        letterPositions.clear();

        if (q.isEmpty() && listMode != 0) {
            Map<String, SerienStreamApi.SeriesItem> bySlug = new HashMap<>();
            for (SerienStreamApi.SeriesItem s : allSeries) bySlug.put(s.slug, s);
            if (listMode == 1) {
                for (String[] r : Prefs.recent(this)) {
                    SerienStreamApi.SeriesItem s = bySlug.get(r[0]);
                    rows.add(s != null ? s : new SerienStreamApi.SeriesItem(r[1], r[0], ""));
                }
            } else {
                List<SerienStreamApi.SeriesItem> favs = new ArrayList<>();
                for (String slug : Prefs.favoriteSlugs(this)) {
                    SerienStreamApi.SeriesItem s = bySlug.get(slug);
                    if (s != null) favs.add(s);
                }
                Collections.sort(favs, (a, b) -> a.sortKey.compareTo(b.sortKey));
                rows.addAll(favs);
            }
        } else if (q.isEmpty()) {
            char last = 0;
            for (SerienStreamApi.SeriesItem s : allSeries) {
                if (s.group != last) {
                    last = s.group;
                    letterPositions.put(last, rows.size());
                    rows.add(String.valueOf(last));
                }
                rows.add(s);
            }
        } else {
            for (SerienStreamApi.SeriesItem s : allSeries) {
                if (s.search.contains(q) || s.sortKey.contains(q)) rows.add(s);
            }
        }

        seriesAdapter.setRows(rows);
        if (changed) seriesList.scrollToPosition(0);
        alphabetBar.setVisibility(q.isEmpty() && listMode == 0 ? View.VISIBLE : View.GONE);
        listTabs.setVisibility(q.isEmpty() ? View.VISIBLE : View.GONE);
        emptyText.setText(q.isEmpty() && listMode == 1 ? R.string.empty_recent
                : q.isEmpty() && listMode == 2 ? R.string.empty_favorites : R.string.no_results);
        emptyText.setVisibility(rows.isEmpty() && (!allSeries.isEmpty() || listMode != 0) ? View.VISIBLE : View.GONE);
    }

    private void jumpToLetter(char letter) {
        String order = "#ABCDEFGHIJKLMNOPQRSTUVWXYZ";
        for (int i = order.indexOf(letter); i < order.length(); i++) {
            Integer pos = letterPositions.get(order.charAt(i));
            if (pos != null) {
                seriesLayout.scrollToPositionWithOffset(pos, 0);
                return;
            }
        }
    }

    // ==================== series: seasons + episodes ====================

    private void openSeries(String slug, String title) {
        currentSlug = slug;
        currentTitle = title;
        currentSeason = 1;
        descriptionText.setVisibility(View.GONE);
        seasonChips.removeAllViews();
        episodesList.setAdapter(null);
        show(Screen.SERIES);

        showLoading(true);
        executor.execute(() -> {
            try {
                SerienStreamApi.SeasonInfo info = api.getSeriesInfo(slug);
                mainHandler.post(() -> {
                    showLoading(false);
                    if (!slug.equals(currentSlug)) return;
                    if (info.description != null && !info.description.isEmpty()) {
                        descriptionText.setText(info.description);
                        descriptionText.setVisibility(View.VISIBLE);
                    }
                    buildSeasonChips(slug, info.seasons);
                });
            } catch (Exception e) {
                mainHandler.post(() -> { showLoading(false); toast(e); });
            }
        });
    }

    private void buildSeasonChips(String slug, List<Integer> seasons) {
        currentSeasons = seasons;
        seasonChips.removeAllViews();
        ColorStateList bg = new ColorStateList(
                new int[][]{{android.R.attr.state_checked}, {}},
                new int[]{0xFFFF6B35, 0xFF2A2A2A});
        for (int s : seasons) {
            Chip chip = new Chip(this);
            chip.setId(View.generateViewId());
            chip.setText(s == 0 ? getString(R.string.season_specials) : getString(R.string.season_n, s));
            chip.setCheckable(true);
            chip.setCheckedIconVisible(false);
            chip.setChipBackgroundColor(bg);
            chip.setTextColor(0xFFFFFFFF);
            chip.setChipStrokeWidth(0f);
            chip.setTag(s);
            seasonChips.addView(chip);
        }
        seasonChips.setOnCheckedStateChangeListener((group, ids) -> {
            if (ignoreChipEvents || ids.isEmpty()) return;
            Chip c = group.findViewById(ids.get(0));
            if (c != null) loadEpisodes(slug, (Integer) c.getTag());
        });
        if (seasonChips.getChildCount() > 0) {
            ((Chip) seasonChips.getChildAt(0)).setChecked(true);
        }
    }

    private void loadEpisodes(String slug, int season) {
        currentSeason = season;
        showLoading(true);
        executor.execute(() -> {
            try {
                List<SerienStreamApi.EpisodeItem> episodes = api.getEpisodes(slug, season);
                mainHandler.post(() -> {
                    showLoading(false);
                    if (!slug.equals(currentSlug) || season != currentSeason) return;
                    currentEpisodes = episodes;
                    episodesList.setAdapter(new EpisodeAdapter(episodes, slug, season, german, ep -> openEpisode(slug, season, ep)));
                });
            } catch (Exception e) {
                mainHandler.post(() -> { showLoading(false); toast(e); });
            }
        });
    }

    // ==================== episode: hosters / playback ====================

    private int preferredLanguageId() { return german ? 1 : 2; }

    private String dubName() {
        return getString(german ? R.string.dub_german : R.string.dub_english);
    }

    private void openEpisode(String slug, int season, SerienStreamApi.EpisodeItem ep) {
        currentEpisode = ep;
        showLoading(true);
        executor.execute(() -> {
            try {
                List<SerienStreamApi.HosterLink> hosters = new ArrayList<>();
                for (SerienStreamApi.HosterLink h : api.getHosterLinks(slug, season, ep.number)) {
                    if (h.languageId == preferredLanguageId()) hosters.add(h);
                }
                if (binge && !hosters.isEmpty()) {
                    List<String> urls = resolveUrls(hosters, 3);
                    mainHandler.post(() -> {
                        showLoading(false);
                        if (urls.isEmpty()) {
                            toast(new IOException(getString(R.string.no_hosters_lang, dubName())));
                        } else {
                            launchPlayer(urls);
                        }
                    });
                } else {
                    mainHandler.post(() -> {
                        showLoading(false);
                        hosterTitle.setText(episodeTitle(ep, german));
                        hosterEmpty.setText(getString(R.string.no_hosters_lang, dubName()));
                        hosterEmpty.setVisibility(hosters.isEmpty() ? View.VISIBLE : View.GONE);
                        hosterList.setAdapter(new HosterAdapter(hosters, this::resolveAndPlay));
                        show(Screen.HOSTERS);
                    });
                }
            } catch (Exception e) {
                mainHandler.post(() -> { showLoading(false); toast(e); });
            }
        });
    }

    private List<String> resolveUrls(List<SerienStreamApi.HosterLink> hosters, int max) {
        List<String> urls = new ArrayList<>();
        for (SerienStreamApi.HosterLink h : hosters) {
            if (urls.size() >= max) break;
            try {
                urls.add(api.resolveStreamUrl(h.playUrl));
            } catch (IOException ignored) {}
        }
        return urls;
    }

    private void resolveAndPlay(SerienStreamApi.HosterLink hoster) {
        showLoading(true);
        executor.execute(() -> {
            try {
                String embedUrl = api.resolveStreamUrl(hoster.playUrl);
                mainHandler.post(() -> {
                    showLoading(false);
                    launchPlayer(Collections.singletonList(embedUrl));
                });
            } catch (Exception e) {
                mainHandler.post(() -> { showLoading(false); toast(e); });
            }
        });
    }

    private static String fmt(long ms) {
        long s = ms / 1000;
        return s >= 3600 ? String.format(Locale.ROOT, "%d:%02d:%02d", s / 3600, (s / 60) % 60, s % 60)
                : String.format(Locale.ROOT, "%d:%02d", s / 60, s % 60);
    }

    private void launchPlayer(List<String> embedUrls) {
        final long[] prog = Prefs.getProgress(this, currentSlug, currentSeason, currentEpisode.number);
        if (prog == null) { doLaunch(embedUrls, 0); return; }
        new androidx.appcompat.app.AlertDialog.Builder(this)
                .setTitle(R.string.resume_title)
                .setCancelable(true)
                .setPositiveButton(getString(R.string.resume_at, fmt(prog[0])), (d, w) -> doLaunch(embedUrls, prog[0]))
                .setNegativeButton(R.string.restart, (d, w) -> {
                    Prefs.clearProgress(this, currentSlug, currentSeason, currentEpisode.number);
                    doLaunch(embedUrls, 0);
                })
                .show();
    }

    private void doLaunch(List<String> embedUrls, long startMs) {
        String title = (currentTitle != null ? currentTitle + " — " : "")
                + "S" + currentSeason + " E" + currentEpisode.number;
        Prefs.addRecent(this, currentSlug, currentTitle != null ? currentTitle : currentSlug);
        playerLauncher.launch(PlayerActivity.newIntent(this, new ArrayList<>(embedUrls), title,
                currentSlug, currentSeason, currentEpisode.number, startMs));
    }

    private void playNext() {
        String slug = currentSlug;
        int idx = -1;
        for (int i = 0; i < currentEpisodes.size(); i++) {
            if (currentEpisodes.get(i).number == currentEpisode.number) idx = i;
        }
        if (idx >= 0 && idx + 1 < currentEpisodes.size()) {
            openEpisode(slug, currentSeason, currentEpisodes.get(idx + 1));
            return;
        }
        int si = currentSeasons.indexOf(currentSeason);
        if (si < 0 || si + 1 >= currentSeasons.size()) {
            Toast.makeText(this, R.string.binge_end, Toast.LENGTH_LONG).show();
            return;
        }
        int nextSeason = currentSeasons.get(si + 1);
        showLoading(true);
        executor.execute(() -> {
            try {
                List<SerienStreamApi.EpisodeItem> eps = api.getEpisodes(slug, nextSeason);
                mainHandler.post(() -> {
                    showLoading(false);
                    if (eps.isEmpty() || !slug.equals(currentSlug)) {
                        Toast.makeText(this, R.string.binge_end, Toast.LENGTH_LONG).show();
                        return;
                    }
                    currentSeason = nextSeason;
                    currentEpisodes = eps;
                    episodesList.setAdapter(new EpisodeAdapter(eps, slug, nextSeason, german, ep -> openEpisode(slug, nextSeason, ep)));
                    selectSeasonChip(nextSeason);
                    openEpisode(slug, nextSeason, eps.get(0));
                });
            } catch (Exception e) {
                mainHandler.post(() -> { showLoading(false); toast(e); });
            }
        });
    }

    private void selectSeasonChip(int season) {
        for (int i = 0; i < seasonChips.getChildCount(); i++) {
            Chip c = (Chip) seasonChips.getChildAt(i);
            if (c.getTag() instanceof Integer && (Integer) c.getTag() == season) {
                ignoreChipEvents = true;
                c.setChecked(true);
                ignoreChipEvents = false;
                return;
            }
        }
    }

    // ==================== helpers ====================

    private String episodeTitle(SerienStreamApi.EpisodeItem ep, boolean de) {
        String primary = de ? ep.titleDe : ep.titleEn;
        String other = de ? ep.titleEn : ep.titleDe;
        if (!primary.isEmpty()) return primary;
        if (!other.isEmpty()) return other;
        return getString(R.string.episode_fallback, ep.number);
    }

    // ==================== adapters ====================

    private static class SeriesAdapter extends RecyclerView.Adapter<RecyclerView.ViewHolder> {
        interface OnClick { void onClick(SerienStreamApi.SeriesItem item); }
        private List<Object> rows = new ArrayList<>();
        private final OnClick onClick;
        SeriesAdapter(OnClick onClick) { this.onClick = onClick; }

        void setRows(List<Object> r) { rows = r; notifyDataSetChanged(); }

        @Override public int getItemViewType(int pos) { return rows.get(pos) instanceof String ? 0 : 1; }
        @Override public int getItemCount() { return rows.size(); }

        @Override
        public RecyclerView.ViewHolder onCreateViewHolder(ViewGroup p, int type) {
            LayoutInflater inf = LayoutInflater.from(p.getContext());
            View v = inf.inflate(type == 0 ? R.layout.item_header : R.layout.item_series, p, false);
            return new RecyclerView.ViewHolder(v) {};
        }

        @Override
        public void onBindViewHolder(RecyclerView.ViewHolder h, int pos) {
            Object row = rows.get(pos);
            if (row instanceof String) {
                ((TextView) h.itemView).setText((String) row);
            } else {
                SerienStreamApi.SeriesItem item = (SerienStreamApi.SeriesItem) row;
                ((TextView) h.itemView).setText(item.title);
                h.itemView.setOnClickListener(v -> onClick.onClick(item));
            }
        }
    }

    private class EpisodeAdapter extends RecyclerView.Adapter<EpisodeAdapter.VH> {
        interface OnClick { void onClick(SerienStreamApi.EpisodeItem item); }
        private final List<SerienStreamApi.EpisodeItem> items;
        private final String slug;
        private final int season;
        private final boolean de;
        private final OnClick onClick;
        EpisodeAdapter(List<SerienStreamApi.EpisodeItem> items, String slug, int season, boolean de, OnClick onClick) {
            this.items = items; this.slug = slug; this.season = season; this.de = de; this.onClick = onClick;
        }

        @Override
        public VH onCreateViewHolder(ViewGroup p, int t) {
            return new VH(LayoutInflater.from(p.getContext()).inflate(R.layout.item_episode, p, false));
        }

        @Override
        public void onBindViewHolder(VH h, int pos) {
            SerienStreamApi.EpisodeItem ep = items.get(pos);
            h.number.setText(getString(R.string.episode_short, ep.number));
            String mainTitle = episodeTitle(ep, de);
            h.title.setText(mainTitle);
            boolean seen = Prefs.isSeen(MainActivity.this, slug, season, ep.number);
            h.title.setAlpha(seen ? 0.5f : 1f);
            String other = de ? ep.titleEn : ep.titleDe;
            if (!other.isEmpty() && !other.equals(mainTitle)) {
                h.subtitle.setText(other);
                h.subtitle.setVisibility(View.VISIBLE);
            } else {
                h.subtitle.setVisibility(View.GONE);
            }
            long[] prog = Prefs.getProgress(MainActivity.this, slug, season, ep.number);
            if (prog != null && !seen) {
                h.resume.setText(getString(R.string.resume_badge, fmt(prog[0]) + " / " + fmt(prog[1])));
                h.resume.setVisibility(View.VISIBLE);
            } else {
                h.resume.setVisibility(View.GONE);
            }
            h.seen.setOnCheckedChangeListener(null);
            h.seen.setChecked(seen);
            h.seen.setOnCheckedChangeListener((cb, on) -> {
                Prefs.setSeen(MainActivity.this, slug, season, ep.number, on);
                h.title.setAlpha(on ? 0.5f : 1f);
            });
            h.itemView.setOnClickListener(v -> onClick.onClick(ep));
        }

        @Override public int getItemCount() { return items.size(); }

        class VH extends RecyclerView.ViewHolder {
            final TextView number, title, subtitle, resume;
            final CheckBox seen;
            VH(View v) {
                super(v);
                number = v.findViewById(R.id.episodeNumber);
                title = v.findViewById(R.id.episodeTitle);
                subtitle = v.findViewById(R.id.episodeSubtitle);
                resume = v.findViewById(R.id.episodeResume);
                seen = v.findViewById(R.id.episodeSeen);
            }
        }
    }

    private class HosterAdapter extends RecyclerView.Adapter<HosterAdapter.VH> {
        interface OnClick { void onClick(SerienStreamApi.HosterLink item); }
        private final List<SerienStreamApi.HosterLink> items;
        private final OnClick onClick;
        HosterAdapter(List<SerienStreamApi.HosterLink> items, OnClick onClick) {
            this.items = items; this.onClick = onClick;
        }

        @Override
        public VH onCreateViewHolder(ViewGroup p, int t) {
            return new VH(LayoutInflater.from(p.getContext()).inflate(R.layout.item_hoster, p, false));
        }

        @Override
        public void onBindViewHolder(VH h, int pos) {
            SerienStreamApi.HosterLink item = items.get(pos);
            h.name.setText(item.provider);
            String lang;
            switch (item.languageId) {
                case 1: lang = getString(R.string.dub_german); break;
                case 2: lang = getString(R.string.dub_english); break;
                default: lang = item.language;
            }
            h.lang.setText(lang);
            h.itemView.setOnClickListener(v -> onClick.onClick(item));
        }

        @Override public int getItemCount() { return items.size(); }

        class VH extends RecyclerView.ViewHolder {
            final TextView name, lang;
            VH(View v) {
                super(v);
                name = v.findViewById(R.id.hosterName);
                lang = v.findViewById(R.id.hosterLang);
            }
        }
    }
}
