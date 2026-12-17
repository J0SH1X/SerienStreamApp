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
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;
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

@androidx.annotation.RequiresApi(21)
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
    private boolean tv;
    private boolean focusEpisodes;
    // started from a home screen card: open this episode of the current series and play it right away.
    // Only ever set by openSeries for the intent's series, and dropped as soon as it is used or fails.
    private int pendingSeason = -1, pendingEpisode;
    private boolean autoPlay;

    /** What a "Continue watching" card on the home screen launches. */
    static Intent playIntent(android.content.Context c, String slug, String title, int season, int episode) {
        return new Intent(c, MainActivity.class)
                .setAction("com.serienstream.app.PLAY")
                .setData(android.net.Uri.parse("serienstream://play/" + slug + "/" + season + "/" + episode))
                .putExtra("slug", slug).putExtra("title", title)
                .putExtra("season", season).putExtra("episode", episode)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
    }

    private final ActivityResultLauncher<Intent> playerLauncher = registerForActivityResult(
            new ActivityResultContracts.StartActivityForResult(), r -> {
                boolean ended = r.getResultCode() == RESULT_OK && r.getData() != null
                        && r.getData().getBooleanExtra(PlayerActivity.EXTRA_ENDED, false);
                if (ended && currentSlug != null && currentEpisode != null) {
                    Prefs.setSeen(this, currentSlug, currentSeason, currentEpisode.number, true);
                    if (episodesList.getAdapter() != null)
                        episodesList.getAdapter().notifyDataSetChanged();
                    Sync.request();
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
        tv = Tv.is(this);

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
        seriesAdapter = new SeriesAdapter(item -> openSeries(item.slug, item.title), alphabetBar::setCurrent);
        seriesList.setAdapter(seriesAdapter);
        episodesList.setLayoutManager(new LinearLayoutManager(this));
        hosterList.setLayoutManager(new LinearLayoutManager(this));

        alphabetBar.setListener(this::jumpToLetter);
        if (tv) {
            alphabetBar.setFocusable(true);
            alphabetBar.setOnDone(() -> Tv.focusRow(seriesList, seriesLayout.findFirstVisibleItemPosition() + 1));
        }

        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override
            public void handleOnBackPressed() {
                if (screen == Screen.HOSTERS) {
                    show(Screen.SERIES);
                    Tv.focusRow(episodesList, currentEpisodes.indexOf(currentEpisode));
                } else if (screen == Screen.SERIES) {
                    show(Screen.LIST);
                    // by slug: leaving a search result also resets the filter, so positions shift
                    Tv.focusRow(seriesList, seriesAdapter.positionOf(currentSlug));
                } else if (searchView != null && !searchView.isIconified()) {
                    toolbar.getMenu().findItem(R.id.action_search).collapseActionView();
                } else if (tv && (seriesList.hasFocus() || alphabetBar.hasFocus())) {
                    // long lists: Back jumps up to the tabs / search instead of scrolling all the way
                    findViewById(listTabs.getCheckedChipId()).requestFocus();
                } else {
                    setEnabled(false);
                    getOnBackPressedDispatcher().onBackPressed();
                }
            }
        });

        show(Screen.LIST);
        loadSeries();
        UpdateUi.offerIfAvailable(this);

        String slug = getIntent().getStringExtra("slug");
        if (savedInstanceState == null && SerienStreamApi.isValidSlug(slug)) {
            openSeries(slug, getIntent().getStringExtra("title"),
                    getIntent().getIntExtra("season", -1), getIntent().getIntExtra("episode", 0));
        }
    }

    // ==================== toolbar / navigation ====================

    private void setupToolbar() {
        toolbar.inflateMenu(R.menu.main);
        MenuItem searchItem = toolbar.getMenu().findItem(R.id.action_search);
        searchView = (SearchView) searchItem.getActionView();
        searchView.setQueryHint(getString(R.string.search_hint));
        searchView.setMaxWidth(Integer.MAX_VALUE);
        searchView.setOnQueryTextListener(new SearchView.OnQueryTextListener() {
            @Override public boolean onQueryTextSubmit(String q) {
                mainHandler.removeCallbacks(pendingSearch);
                searchGeneration++;
                applyFilter(q);
                if (tv) {
                    searchView.clearFocus();
                    Tv.focusRow(seriesList, 0);
                }
                return true;
            }
            @Override public boolean onQueryTextChange(String q) { searchSoon(q); return true; }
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
                searchSoon(""); // also drops a search still running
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
                Sync.request();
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
            toolbar.setSubtitle(tv && s == Screen.SERIES ? getString(R.string.tv_seen_hint) : null);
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
        Sync.setOnChanged(this::onSynced);
        Sync.request();
        UpdateUi.resume(this); // back from allowing "install unknown apps"
        mainHandler.removeCallbacks(downloadTicker);
        mainHandler.post(downloadTicker);
    }

    /** Keeps the progress on the episodes' download buttons current. */
    private final Runnable downloadTicker = new Runnable() {
        @Override public void run() {
            RecyclerView.Adapter<?> a = episodesList.getAdapter();
            if (a != null && !tv && screen == Screen.SERIES) a.notifyItemRangeChanged(0, a.getItemCount(), "download");
            mainHandler.postDelayed(this, 1500);
        }
    };

    @Override
    protected void onDestroy() {
        super.onDestroy();
        if (Binge.preloader != null && preloaderRef == Binge.preloader) Binge.preloader = null;
    }

    @Override
    protected void onPause() {
        super.onPause();
        Sync.setOnChanged(null);
        mainHandler.removeCallbacks(downloadTicker);
        App.get().platform().updateHomeRow(this); // leaving for the player or the home screen
    }

    /** Another device changed something: redraw without losing the scroll position or focus. */
    private void onSynced() {
        if (listMode != 0) keepPlace(() -> applyFilter(lastQuery));
        RecyclerView.Adapter<?> episodes = episodesList.getAdapter();
        if (episodes != null) episodes.notifyItemRangeChanged(0, episodes.getItemCount(), "sync");
        if (screen == Screen.SERIES) updateFavIcon();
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

    /**
     * Shows the list saved last time at once, then fetches the current one in the background and
     * swaps it in only if it changed, keeping the scroll position and focus. The spinner and
     * error toast only appear on the very first start, when there is nothing saved yet.
     */
    private void loadSeries() {
        File cache = new File(getCacheDir(), "series.tsv");
        executor.execute(() -> {
            List<SerienStreamApi.SeriesItem> cached = api.getCachedSeries(cache);
            boolean haveCache = !cached.isEmpty();
            if (haveCache) mainHandler.post(() -> setSeries(cached, true));
            else mainHandler.post(() -> showLoading(true));
            try {
                List<SerienStreamApi.SeriesItem> fresh = api.fetchAllSeries(cache);
                if (haveCache && SerienStreamApi.sameSeries(cached, fresh)) return;
                mainHandler.post(() -> {
                    showLoading(false);
                    if (haveCache) keepPlace(() -> setSeries(fresh, false));
                    else setSeries(fresh, true);
                });
            } catch (Exception e) {
                android.util.Log.w("SerienStream", "series list refresh failed", e);
                if (!haveCache) mainHandler.post(() -> { showLoading(false); toast(e); });
            }
        });
    }

    private void setSeries(List<SerienStreamApi.SeriesItem> list, boolean focusFirst) {
        allSeries = list;
        applyFilter(lastQuery);
        if (screen == Screen.LIST) {
            if (focusFirst) Tv.focusRow(seriesList, 1);
            if (searchView == null || searchView.isIconified())
                toolbar.setSubtitle(getString(R.string.series_count, allSeries.size()));
        }
    }

    /**
     * Rebuilds the list without moving the user: the same series stays at the top of the screen
     * and keeps focus, even if rows were added or removed above it.
     */
    private void keepPlace(Runnable rebuild) {
        int first = seriesLayout.findFirstVisibleItemPosition();
        View top = first >= 0 ? seriesLayout.findViewByPosition(first) : null;
        int offset = top == null ? 0 : top.getTop();
        String topSlug = slugNear(first);
        View focusedView = seriesList.getFocusedChild();
        int focusedPos = focusedView == null ? -1 : seriesList.getChildAdapterPosition(focusedView);
        String focusedSlug = slugAt(focusedPos);

        rebuild.run();

        int newTop = topSlug == null ? -1 : seriesAdapter.indexOf(topSlug);
        if (newTop >= 0) {
            // slugNear may have looked one row past a letter header
            seriesLayout.scrollToPositionWithOffset(slugAt(first) == null && newTop > 0 ? newTop - 1 : newTop, offset);
        } else if (first >= 0) {
            seriesLayout.scrollToPositionWithOffset(Math.min(first, Math.max(0, seriesAdapter.getItemCount() - 1)), offset);
        }
        if (focusedView != null) {
            int target = focusedSlug == null ? -1 : seriesAdapter.indexOf(focusedSlug);
            if (target < 0) target = Math.max(0, Math.min(focusedPos, seriesAdapter.getItemCount() - 1));
            Tv.focusRow(seriesList, target);
        }
    }

    private String slugAt(int pos) {
        Object row = pos >= 0 ? seriesAdapter.rowAt(pos) : null;
        return row instanceof SerienStreamApi.SeriesItem ? ((SerienStreamApi.SeriesItem) row).slug : null;
    }

    /** The series at pos, or right below it when pos is a letter header. */
    private String slugNear(int pos) {
        String s = slugAt(pos);
        return s != null ? s : slugAt(pos + 1);
    }

    private String lastQuery = "";

    // Typo-tolerant search over 11k series takes a moment on older devices: it runs in the
    // background, shortly after the last keystroke, and only the newest query's result is shown.
    private static final long SEARCH_DELAY_MS = 150;
    private int searchGeneration;
    private String hitsQuery;
    private List<SerienStreamApi.SeriesItem> hitsOf, hits;
    private String lastTyped = "";
    private final Runnable pendingSearch = () -> runSearch(lastTyped);

    private void searchSoon(String query) {
        lastTyped = query == null ? "" : query;
        mainHandler.removeCallbacks(pendingSearch);
        if (lastTyped.trim().isEmpty()) {
            searchGeneration++;
            applyFilter("");
        } else {
            mainHandler.postDelayed(pendingSearch, SEARCH_DELAY_MS);
        }
    }

    private void runSearch(String query) {
        int generation = ++searchGeneration;
        String q = query.trim().toLowerCase(Locale.ROOT);
        List<SerienStreamApi.SeriesItem> all = allSeries;
        executor.execute(() -> {
            List<SerienStreamApi.SeriesItem> found = Search.filter(all, q);
            mainHandler.post(() -> {
                if (generation != searchGeneration) return; // the user typed on
                hitsQuery = q;
                hitsOf = all;
                hits = found;
                applyFilter(q);
            });
        });
    }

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
            // normally ready from runSearch; computed here only if the list or query changed since
            rows.addAll(q.equals(hitsQuery) && hitsOf == allSeries ? hits : Search.filter(allSeries, q));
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

    private void openSeries(String slug, String title) { openSeries(slug, title, -1, 0); }

    /** playSeason/playEpisode: open that episode and play it (a home screen card), -1 for none. */
    private void openSeries(String slug, String title, int playSeason, int playEpisode) {
        pendingSeason = playSeason;
        pendingEpisode = playEpisode;
        autoPlay = false;
        currentSlug = slug;
        currentTitle = title;
        currentSeason = 1;
        descriptionText.setVisibility(View.GONE);
        seasonChips.removeAllViews();
        episodesList.setAdapter(null);
        show(Screen.SERIES);
        focusEpisodes = true;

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
                mainHandler.post(() -> {
                    showLoading(false);
                    if (slug.equals(currentSlug)) pendingSeason = -1;
                    toast(e);
                });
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
            if (android.os.Build.VERSION.SDK_INT >= 23) chip.setForeground(androidx.core.content.ContextCompat.getDrawable(this, R.drawable.focus_ring));
            seasonChips.addView(chip);
        }
        seasonChips.setOnCheckedStateChangeListener((group, ids) -> {
            if (ignoreChipEvents || ids.isEmpty()) return;
            Chip c = group.findViewById(ids.get(0));
            if (c != null) loadEpisodes(slug, (Integer) c.getTag());
        });
        if (seasonChips.getChildCount() > 0) {
            int index = Math.max(0, seasons.indexOf(pendingSeason));
            ((Chip) seasonChips.getChildAt(index)).setChecked(true);
        }
    }

    private void loadEpisodes(String slug, int season) {
        currentSeason = season;
        if (season != pendingSeason) pendingSeason = -1; // the user picked another season: forget the card
        showLoading(true);
        executor.execute(() -> {
            try {
                List<SerienStreamApi.EpisodeItem> episodes = api.getEpisodes(slug, season);
                mainHandler.post(() -> {
                    showLoading(false);
                    if (!slug.equals(currentSlug) || season != currentSeason) return;
                    currentEpisodes = episodes;
                    episodesList.setAdapter(new EpisodeAdapter(episodes, slug, season, german, ep -> openEpisode(slug, season, ep)));
                    if (focusEpisodes && screen == Screen.SERIES) {
                        focusEpisodes = false;
                        int first = 0;
                        while (first < episodes.size() - 1
                                && Prefs.isSeen(this, slug, season, episodes.get(first).number)) first++;
                        Tv.focusRow(episodesList, first);
                    }
                    if (pendingSeason >= 0 && season == pendingSeason) {
                        pendingSeason = -1;
                        for (SerienStreamApi.EpisodeItem ep : episodes) {
                            if (ep.number == pendingEpisode) {
                                autoPlay = true;
                                openEpisode(slug, season, ep);
                                break;
                            }
                        }
                    }
                });
            } catch (Exception e) {
                mainHandler.post(() -> {
                    showLoading(false);
                    if (slug.equals(currentSlug) && season == pendingSeason) pendingSeason = -1;
                    toast(e);
                });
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
        // consumed here, whatever happens next: it must never carry over to a later, manual pick
        boolean auto = autoPlay;
        autoPlay = false;
        File local = Downloads.file(this, slug, season, ep.number);
        if (local != null) { // downloaded: no hoster lookup, no network
            launchPlayer(Collections.singletonList(localUrl(local)), auto);
            return;
        }
        showLoading(true);
        executor.execute(() -> {
            try {
                List<SerienStreamApi.HosterLink> hosters = new ArrayList<>();
                for (SerienStreamApi.HosterLink h : api.getHosterLinks(slug, season, ep.number)) {
                    if (h.languageId == preferredLanguageId()) hosters.add(h);
                }
                if ((binge || auto) && !hosters.isEmpty()) {
                    List<String> urls = resolveUrls(hosters, 3);
                    mainHandler.post(() -> {
                        showLoading(false);
                        if (urls.isEmpty()) {
                            toast(new IOException(getString(R.string.no_hosters_lang, dubName())));
                        } else {
                            launchPlayer(urls, auto);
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
                        Tv.focusRow(hosterList, 0);
                    });
                }
            } catch (Exception e) {
                mainHandler.post(() -> { showLoading(false); toast(e); });
            }
        });
    }

    private static String localUrl(File f) {
        return android.net.Uri.fromFile(f).toString();
    }

    // ==================== downloads (phone/tablet) ====================

    private void onDownloadClicked(String slug, int season, SerienStreamApi.EpisodeItem ep) {
        int state = Downloads.state(this, slug, season, ep.number);
        if (state == Downloads.NONE) {
            startDownload(slug, season, ep);
            return;
        }
        boolean done = state == Downloads.DONE;
        new androidx.appcompat.app.AlertDialog.Builder(this)
                .setTitle(done ? R.string.download_delete : R.string.download_cancel)
                .setPositiveButton(done ? R.string.download_delete_yes : R.string.download_cancel_yes, (d, w) -> {
                    DownloadService.cancel(this, Prefs.seenKey(slug, season, ep.number));
                    Downloads.remove(this, slug, season, ep.number);
                    if (episodesList.getAdapter() != null) episodesList.getAdapter().notifyDataSetChanged();
                })
                .setNegativeButton(R.string.download_keep, null)
                .show();
    }

    private void startDownload(String slug, int season, SerienStreamApi.EpisodeItem ep) {
        String write = android.Manifest.permission.WRITE_EXTERNAL_STORAGE;
        if (android.os.Build.VERSION.SDK_INT < 29
                && ContextCompat.checkSelfPermission(this, write) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            ActivityCompat.requestPermissions(this, new String[]{write}, 1); // the user taps download again after allowing it
            return;
        }
        String notify = android.Manifest.permission.POST_NOTIFICATIONS;
        if (android.os.Build.VERSION.SDK_INT >= 33
                && ContextCompat.checkSelfPermission(this, notify) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            ActivityCompat.requestPermissions(this, new String[]{notify}, 2); // the download runs either way
        }
        DownloadService.enqueue(this, slug, currentTitle != null ? currentTitle : slug,
                season, ep.number, episodeTitle(ep, german), preferredLanguageId());
        mainHandler.postDelayed(() -> {
            if (episodesList.getAdapter() != null) episodesList.getAdapter().notifyDataSetChanged();
        }, 300);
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
                    launchPlayer(Collections.singletonList(embedUrl), false);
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

    /** resume: chosen as "continue watching", start at the resume point without asking. */
    private void launchPlayer(List<String> embedUrls, boolean resume) {
        final long[] prog = Prefs.getProgress(this, currentSlug, currentSeason, currentEpisode.number);
        if (resume) {
            doLaunch(embedUrls, prog == null ? 0 : prog[0]);
            return;
        }
        if (prog == null) { doLaunch(embedUrls, 0); return; }
        androidx.appcompat.app.AlertDialog dialog = new androidx.appcompat.app.AlertDialog.Builder(this)
                .setTitle(R.string.resume_title)
                .setCancelable(true)
                .setPositiveButton(getString(R.string.resume_at, fmt(prog[0])), (d, w) -> doLaunch(embedUrls, prog[0]))
                .setNegativeButton(R.string.restart, (d, w) -> {
                    Prefs.clearProgress(this, currentSlug, currentSeason, currentEpisode.number);
                    doLaunch(embedUrls, 0);
                })
                .show();
        if (tv) {
            // the stock focus tint is barely visible from the couch
            int[][] states = {{android.R.attr.state_focused}, {}};
            for (int which : new int[]{android.content.DialogInterface.BUTTON_NEGATIVE,
                    android.content.DialogInterface.BUTTON_POSITIVE}) {
                android.widget.Button b = dialog.getButton(which);
                b.setBackgroundTintList(new ColorStateList(states, new int[]{0xFFFF6B35, 0}));
                b.setTextColor(new ColorStateList(states, new int[]{0xFFFFFFFF, 0xFFFF6B35}));
            }
            dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE).requestFocus();
        }
    }

    private String playerTitle(int season, int episode) {
        return (currentTitle != null ? currentTitle + " — " : "") + "S" + season + " E" + episode;
    }

    private void doLaunch(List<String> embedUrls, long startMs) {
        String title = playerTitle(currentSeason, currentEpisode.number);
        Prefs.addRecent(this, currentSlug, currentTitle != null ? currentTitle : currentSlug);
        if (binge) {
            preloaded = null;
            Binge.preloader = preloaderRef;
        }
        playerLauncher.launch(PlayerActivity.newIntent(this, new ArrayList<>(embedUrls), title,
                currentSlug, currentSeason, currentEpisode.number, startMs));
    }

    /** The episode after (slug, season, episode), with that season's list; resolved embed URLs once preloaded. */
    private static final class Next {
        String slug;
        int fromSeason, fromEpisode, season;
        SerienStreamApi.EpisodeItem ep;
        List<SerienStreamApi.EpisodeItem> episodes;
        List<String> urls;
    }

    private Next preloaded;
    private final Binge.Preloader preloaderRef = new Binge.Preloader() {
        @Override public void preload(Binge.Done done) { preloadNext(done); }
        @Override public void advance() { advanceToPreloaded(); }
    };

    /** Background thread. Null when the series has no further episode. */
    private Next findNext(String slug, int season, int episode,
                          List<SerienStreamApi.EpisodeItem> eps, List<Integer> seasons) throws IOException {
        Next n = new Next();
        n.slug = slug;
        n.fromSeason = season;
        n.fromEpisode = episode;
        for (int i = 0; i + 1 < eps.size(); i++) {
            if (eps.get(i).number == episode) {
                n.season = season;
                n.ep = eps.get(i + 1);
                n.episodes = eps;
                return n;
            }
        }
        int si = seasons.indexOf(season);
        if (si < 0 || si + 1 >= seasons.size()) return null;
        n.season = seasons.get(si + 1);
        n.episodes = api.getEpisodes(slug, n.season);
        if (n.episodes.isEmpty()) return null;
        n.ep = n.episodes.get(0);
        return n;
    }

    /** Binge: called by the player at ~80%; resolves the next episode's hosters ahead of time. */
    private void preloadNext(Binge.Done done) {
        if (currentSlug == null || currentEpisode == null) return;
        String slug = currentSlug;
        int season = currentSeason, episode = currentEpisode.number;
        List<SerienStreamApi.EpisodeItem> eps = new ArrayList<>(currentEpisodes);
        List<Integer> seasons = new ArrayList<>(currentSeasons);
        int lang = preferredLanguageId();
        executor.execute(() -> {
            try {
                Next n = findNext(slug, season, episode, eps, seasons);
                if (n == null) return;
                File local = Downloads.file(this, slug, n.season, n.ep.number);
                if (local != null) {
                    n.urls = Collections.singletonList(localUrl(local));
                } else {
                    List<SerienStreamApi.HosterLink> hosters = new ArrayList<>();
                    for (SerienStreamApi.HosterLink h : api.getHosterLinks(slug, n.season, n.ep.number)) {
                        if (h.languageId == lang) hosters.add(h);
                    }
                    n.urls = resolveUrls(hosters, 3);
                }
                mainHandler.post(() -> {
                    preloaded = n;
                    if (!n.urls.isEmpty()) done.onNext(n.urls, n.season, n.ep.number, playerTitle(n.season, n.ep.number));
                });
            } catch (Exception ignored) {} // playNext falls back to the normal path
        });
    }

    private void playNext() {
        Next p = preloaded;
        preloaded = null;
        if (p != null && p.slug.equals(currentSlug) && p.fromSeason == currentSeason
                && p.fromEpisode == currentEpisode.number) {
            startNext(p);
            return;
        }
        String slug = currentSlug;
        int season = currentSeason, episode = currentEpisode.number;
        List<SerienStreamApi.EpisodeItem> eps = new ArrayList<>(currentEpisodes);
        List<Integer> seasons = new ArrayList<>(currentSeasons);
        showLoading(true);
        executor.execute(() -> {
            try {
                Next n = findNext(slug, season, episode, eps, seasons);
                mainHandler.post(() -> {
                    showLoading(false);
                    if (n == null) Toast.makeText(this, R.string.binge_end, Toast.LENGTH_LONG).show();
                    else if (slug.equals(currentSlug)) startNext(n);
                });
            } catch (Exception e) {
                mainHandler.post(() -> { showLoading(false); toast(e); });
            }
        });
    }

    private void showSeasonOf(Next n) {
        if (n.season == currentSeason) return;
        currentSeason = n.season;
        currentEpisodes = n.episodes;
        int s = n.season;
        episodesList.setAdapter(new EpisodeAdapter(n.episodes, n.slug, s, german, ep -> openEpisode(n.slug, s, ep)));
        selectSeasonChip(s);
    }

    /** Binge, seamless: the player finished the episode and is already playing the preloaded one. */
    private void advanceToPreloaded() {
        Next p = preloaded;
        preloaded = null;
        if (p == null || !p.slug.equals(currentSlug)) return;
        Prefs.setSeen(this, p.slug, p.fromSeason, p.fromEpisode, true);
        Prefs.addRecent(this, p.slug, currentTitle != null ? currentTitle : p.slug); // as doLaunch does
        showSeasonOf(p);
        currentEpisode = p.ep;
        if (episodesList.getAdapter() != null) episodesList.getAdapter().notifyDataSetChanged();
        Sync.request();
    }

    private void startNext(Next n) {
        showSeasonOf(n);
        if (n.urls != null && !n.urls.isEmpty()) {
            currentEpisode = n.ep;
            launchPlayer(n.urls, false);
        } else {
            openEpisode(n.slug, n.season, n.ep);
        }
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
        interface OnLetter { void onLetter(char letter); }
        private final OnLetter onFocus;
        private List<Object> rows = new ArrayList<>();
        private final OnClick onClick;
        SeriesAdapter(OnClick onClick, OnLetter onFocus) { this.onClick = onClick; this.onFocus = onFocus; }

        void setRows(List<Object> r) { rows = r; notifyDataSetChanged(); }

        Object rowAt(int pos) { return pos < rows.size() ? rows.get(pos) : null; }

        /** -1 when the slug is not in the list. */
        int indexOf(String slug) {
            int i = positionOf(slug);
            Object r = rowAt(i);
            return r instanceof SerienStreamApi.SeriesItem && ((SerienStreamApi.SeriesItem) r).slug.equals(slug) ? i : -1;
        }

        int positionOf(String slug) {
            for (int i = 0; i < rows.size(); i++) {
                Object r = rows.get(i);
                if (r instanceof SerienStreamApi.SeriesItem && ((SerienStreamApi.SeriesItem) r).slug.equals(slug)) return i;
            }
            return 0;
        }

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
                h.itemView.setOnFocusChangeListener((v, focused) -> { if (focused) onFocus.onLetter(item.group); });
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
            View v = LayoutInflater.from(p.getContext()).inflate(R.layout.item_episode, p, false);
            Tv.highlight(v);
            return new VH(v);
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
                Sync.request();
                h.title.setAlpha(on ? 0.5f : 1f);
            });
            h.itemView.setOnClickListener(v -> onClick.onClick(ep));
            if (tv) {
                h.download.setVisibility(View.GONE);
            } else {
                int state = Downloads.state(MainActivity.this, slug, season, ep.number);
                boolean running = state != Downloads.NONE && state != Downloads.DONE;
                h.download.setText(state == Downloads.NONE ? "⬇" : running ? state + "%" : "✓");
                h.download.setTextSize(running ? 12 : 20);
                h.download.setContentDescription(getString(R.string.download));
                h.download.setOnClickListener(v -> onDownloadClicked(slug, season, ep));
            }
            if (tv) {
                // the remote can't reach the tiny checkbox comfortably: hold OK toggles "seen"
                h.seen.setFocusable(false);
                h.itemView.setOnLongClickListener(v -> { h.seen.toggle(); return true; });
            }
        }

        @Override public int getItemCount() { return items.size(); }

        class VH extends RecyclerView.ViewHolder {
            final TextView number, title, subtitle, resume, download;
            final CheckBox seen;
            VH(View v) {
                super(v);
                number = v.findViewById(R.id.episodeNumber);
                title = v.findViewById(R.id.episodeTitle);
                subtitle = v.findViewById(R.id.episodeSubtitle);
                resume = v.findViewById(R.id.episodeResume);
                download = v.findViewById(R.id.episodeDownload);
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
            View v = LayoutInflater.from(p.getContext()).inflate(R.layout.item_hoster, p, false);
            Tv.highlight(v);
            return new VH(v);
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
