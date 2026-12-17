package com.serienstream.app;

import android.annotation.SuppressLint;
import android.annotation.TargetApi;
import android.content.Context;
import android.content.Intent;
import android.media.AudioManager;
import android.media.MediaPlayer;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.SystemClock;
import android.provider.Settings;
import android.util.Log;
import android.view.GestureDetector;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.ImageView;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.util.ArrayList;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** The player of Android 2.3 - 4.4: the system's MediaPlayer, fed through LocalProxy. */
public class LegacyPlayerActivity extends LegacyActivity implements SurfaceHolder.Callback {
    static final String EXTRA_ENDED = "ended";
    private static final String TAG = "LegacyPlayer";
    private static final int SEEK_MS = 10_000;

    private final Handler handler = new Handler();
    private final ExecutorService io = Executors.newSingleThreadExecutor();

    private ArrayList<String> embedUrls, nextUrls;
    private String title, slug, nextTitle;
    private int season, episode, nextSeason, nextEpisode;
    private int attempt;
    private boolean external, playingLocal, usedCachedStream, preloadAsked, ended, wantPlay = true;
    private Extractor extractor, nextExtractor;

    private MediaPlayer player;
    private boolean prepared, surfaceReady;
    private String source;     // what the MediaPlayer plays: a file path or a LocalProxy address
    private long resumeAt;     // where to start, or to go on after the surface was lost
    private int generation;    // so that a late result of an earlier attempt is ignored
    private int videoWidth, videoHeight;

    private SurfaceView surface;
    private View loading, controls;
    private TextView loadingText, hint, position, duration;
    private SeekBar seek;
    private ImageView playPause;
    private boolean dragging;

    static Intent newIntent(Context c, ArrayList<String> embedUrls, String title, String slug, int season, int episode, long startMs) {
        return new Intent(c, LegacyPlayerActivity.class).putStringArrayListExtra("urls", embedUrls).putExtra("title", title)
                .putExtra("slug", slug).putExtra("season", season).putExtra("episode", episode).putExtra("start", startMs);
    }

    @SuppressWarnings("deprecation")
    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        setVolumeControlStream(AudioManager.STREAM_MUSIC);
        setContentView(R.layout.legacy_player);
        surface = (SurfaceView) findViewById(R.id.surface);
        loading = findViewById(R.id.loading);
        loadingText = (TextView) findViewById(R.id.loadingText);
        controls = findViewById(R.id.controls);
        hint = (TextView) findViewById(R.id.hint);
        position = (TextView) findViewById(R.id.position);
        duration = (TextView) findViewById(R.id.duration);
        seek = (SeekBar) findViewById(R.id.seek);
        surface.getHolder().addCallback(this);
        if (Build.VERSION.SDK_INT < 11) surface.getHolder().setType(SurfaceHolder.SURFACE_TYPE_PUSH_BUFFERS);

        Intent i = getIntent();
        embedUrls = i.getStringArrayListExtra("urls");
        title = i.getStringExtra("title");
        slug = i.getStringExtra("slug");
        season = i.getIntExtra("season", 0);
        episode = i.getIntExtra("episode", 0);
        resumeAt = i.getLongExtra("start", 0);
        external = Prefs.isExternalPlayer(this);
        if (embedUrls == null || embedUrls.isEmpty()) {
            fail(getString(R.string.player_no_url));
            return;
        }

        playPause = icon(R.id.playPause, LegacyIcon.Shape.PAUSE, 36, () -> { togglePlay(); showControls(); });
        icon(R.id.rewind, LegacyIcon.Shape.REWIND, 28, () -> { seekBy(-SEEK_MS); showControls(); });
        icon(R.id.forward, LegacyIcon.Shape.FORWARD, 28, () -> { seekBy(SEEK_MS); showControls(); });
        seek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar s, int value, boolean user) {
                if (!user) return;
                position.setText(LegacyMainActivity.time(value));
                if (!dragging) { seekTo(value); showControls(); } // keys
            }
            @Override public void onStartTrackingTouch(SeekBar s) {
                dragging = true;
                handler.removeCallbacks(hideControls);
            }
            @Override public void onStopTrackingTouch(SeekBar s) {
                dragging = false;
                seekTo(s.getProgress());
                showControls();
            }
        });
        setupGestures();
        if (Build.VERSION.SDK_INT >= 14) SystemBars.listen(surface, this::showControls);
        hideBars();
        ((TextView) findViewById(R.id.playerTitle)).setText(title);
        startAttempt();
    }

    // ==================== finding something to play ====================

    private void startAttempt() {
        int g = ++generation;
        releasePlayer();
        source = null;
        loading.setVisibility(View.VISIBLE);
        loadingText.setText(R.string.player_extracting);
        if (extractor != null) extractor.destroy();
        extractor = null;

        File local = Downloads.file(this, slug, season, episode);
        playingLocal = local != null;
        if (local != null) {
            if (external) playExternally(localUri(local), null);
            else start(local.getPath());
            return;
        }
        String embed = embedUrls.get(attempt);
        if (embed.startsWith("file:")) { // deleted since this was queued
            failAttempt(getString(R.string.player_no_url));
            return;
        }
        String[] cached = external ? null : Binge.takeStream(embed);
        usedCachedStream = cached != null;
        if (cached != null) {
            open(cached[0], cached[1]);
            return;
        }
        Extractor ex = extractor = App.get().platform().extractor(this);
        ex.extract(embed, new Extractor.Callback() {
            @Override public void onStreamFound(String url) {
                if (gone() || g != generation) return;
                String referer = Web.refererFor(ex.getPageUrl(), embed);
                if (external) playExternally(Uri.parse(url), referer);
                else open(url, referer);
            }
            @Override public void onError(String message) {
                if (!gone() && g == generation) failAttempt(message);
            }
        });
    }

    private Uri localUri(File f) {
        Uri shared = Downloads.shareUri(this, slug, season, episode);
        return shared != null ? shared : Uri.fromFile(f);
    }

    private void open(String url, String referer) {
        int g = generation, height = App.get().platform().maxVideoHeight(this);
        loadingText.setText(R.string.player_starting);
        io.execute(() -> {
            String local = null, error = null;
            try {
                local = LocalProxy.get().open(url, referer, height);
            } catch (Exception e) {
                Log.w(TAG, "cannot play " + url, e);
                error = String.valueOf(e.getMessage());
            }
            String ready = local, failed = error;
            handler.post(() -> {
                if (gone() || g != generation) closeProxy(ready);
                else if (ready != null) start(ready);
                else failAttempt(getString(R.string.player_error_fmt, failed));
            });
        });
    }

    private void failAttempt(String message) {
        if (playingLocal) { // no silent fallback to the network
            fail(getString(R.string.download_broken));
        } else if (usedCachedStream) { // the pre-extracted link may have expired: extract it fresh
            startAttempt();
        } else if (++attempt < embedUrls.size()) {
            startAttempt();
        } else {
            fail(message);
        }
    }

    private void fail(String message) {
        Toast.makeText(this, message, Toast.LENGTH_LONG).show();
        finish();
    }

    private void playExternally(Uri uri, String referer) {
        Intent i = new Intent(Intent.ACTION_VIEW).setDataAndType(uri, "video/*").putExtra("title", title);
        if (referer != null) i.putExtra("headers", new String[]{"Referer", referer, "User-Agent", Web.UA});
        try {
            startActivity(Intent.createChooser(i, getString(R.string.player_external)));
        } catch (Exception e) {
            Toast.makeText(this, getString(R.string.player_error_fmt, e.getMessage()), Toast.LENGTH_LONG).show();
        }
        finish();
    }

    // ==================== MediaPlayer ====================

    private void start(String what) {
        source = what;
        starts = null;
        base = 0;
        if (what.startsWith("http://127.0.0.1")) {
            try { starts = LocalProxy.get().starts(what); } catch (Exception ignored) {} // open() worked, so this does
        }
        if (starts != null) beginAt(segmentAt((int) resumeAt));
        loadingText.setText(R.string.player_starting);
        if (surfaceReady) createPlayer();
    }

    private void createPlayer() {
        MediaPlayer p = player = new MediaPlayer();
        prepared = false;
        p.setAudioStreamType(AudioManager.STREAM_MUSIC);
        p.setScreenOnWhilePlaying(true);
        p.setOnPreparedListener(x -> {
            if (player != p) return;
            prepared = true;
            int d = length();
            seek.setMax(Math.max(0, d));
            duration.setText(LegacyMainActivity.time(d));
            if (starts == null && resumeAt > 0) p.seekTo((int) resumeAt);
            if (wantPlay) p.start();
            loading.setVisibility(View.GONE);
            handler.removeCallbacks(ticker);
            handler.post(ticker);
            showControls();
        });
        p.setOnVideoSizeChangedListener((x, w, h) -> {
            if (player != p || w == 0 || h == 0) return;
            videoWidth = w;
            videoHeight = h;
            fitVideo();
        });
        p.setOnInfoListener((x, what, extra) -> {
            if (player != p) return false;
            if (what == MediaPlayer.MEDIA_INFO_BUFFERING_START) {
                loadingText.setText("");
                loading.setVisibility(View.VISIBLE);
            } else if (what == MediaPlayer.MEDIA_INFO_BUFFERING_END) loading.setVisibility(View.GONE);
            return false;
        });
        p.setOnErrorListener((x, what, extra) -> {
            if (player != p) return true;
            Log.w(TAG, "MediaPlayer error " + what + "/" + extra + " at " + resumeAt);
            rememberPosition(); // fail over without losing the resume point
            prepared = false;
            failAttempt(getString(R.string.player_error_fmt, what + "/" + extra));
            return true;
        });
        p.setOnCompletionListener(x -> { if (player == p && prepared) onCompleted(); });
        try {
            p.setDataSource(source);
            p.setDisplay(surface.getHolder());
            p.prepareAsync();
        } catch (Exception e) {
            Log.w(TAG, "cannot open " + source, e);
            handler.post(() -> { if (player == p) failAttempt(getString(R.string.player_error_fmt, e.getMessage())); });
        }
    }

    private void rememberPosition() {
        if (player == null || !prepared) return;
        int at = at();
        if (at > 0) resumeAt = at;
    }

    // An HLS stream comes as one endless file in which the player can neither seek nor tell the length.
    // Going elsewhere means to open it again from another segment.
    private int[] starts; // of the segments and the end, in ms; null if the player seeks itself
    private int base;     // where in the episode the player's 0 is

    private int at() { return base + player.getCurrentPosition(); }
    private int length() { return starts != null ? starts[starts.length - 1] : player.getDuration(); }

    private int segmentAt(int ms) {
        int n = 0;
        while (n + 2 < starts.length && starts[n + 1] <= ms) n++;
        return n;
    }

    private void beginAt(int n) {
        source = LocalProxy.from(source, n);
        base = starts[n];
        resumeAt = base;
    }

    private final Runnable reopen = () -> {
        MediaPlayer p = player;
        player = null;
        if (p != null) p.release();
        if (surfaceReady) createPlayer();
    };

    private void releasePlayer() {
        handler.removeCallbacks(ticker);
        handler.removeCallbacks(reopen);
        MediaPlayer p = player;
        player = null;
        prepared = false;
        if (p == null) return;
        // first the proxy: release() waits for the player's network thread, which may be waiting for data
        closeProxy(source);
        p.release();
    }

    private static void closeProxy(String address) {
        if (address == null || !address.startsWith("http://127.0.0.1")) return;
        try { LocalProxy.get().close(address); } catch (Exception ignored) {}
    }

    private void onCompleted() {
        int at = at(), dur = length();
        if (dur > 0 && resumeAt > 0 && Math.max(at, resumeAt) < dur * 0.9) {
            // these players also report the end when the stream breaks off
            Log.w(TAG, "ended early at " + at + " of " + dur);
            prepared = false;
            failAttempt(getString(R.string.download_err_transfer));
            return;
        }
        ended = true;
        if (slug != null) Prefs.clearProgress(this, slug, season, episode);
        if (nextUrls != null && Binge.preloader != null && Prefs.binge(this)) continueWithNext();
        else finishEnded();
    }

    private void finishEnded() {
        setResult(RESULT_OK, new Intent().putExtra(EXTRA_ENDED, true));
        finish();
    }

    /** Binge: stay in the player and go straight on to the preloaded episode. */
    private void continueWithNext() {
        Binge.preloader.advance();
        embedUrls = nextUrls;
        season = nextSeason;
        episode = nextEpisode;
        title = nextTitle;
        nextUrls = null;
        ((TextView) findViewById(R.id.playerTitle)).setText(title);
        long[] prog = Prefs.getProgress(this, slug, season, episode);
        resumeAt = prog == null ? 0 : prog[0];
        attempt = 0;
        ended = preloadAsked = false;
        startAttempt();
    }

    @Override public void surfaceCreated(SurfaceHolder h) {
        surfaceReady = true;
        if (source == null || player != null) return;
        if (playingLocal) createPlayer();
        else startAttempt(); // back from the home screen: the proxy address is closed, get a fresh link
    }

    @Override public void surfaceChanged(SurfaceHolder h, int format, int w, int hh) {}

    @Override public void surfaceDestroyed(SurfaceHolder h) {
        surfaceReady = false;
        rememberPosition();
        releasePlayer();
        loading.setVisibility(View.VISIBLE);
    }

    private void fitVideo() {
        View root = findViewById(R.id.root);
        int w = root.getWidth(), h = root.getHeight();
        if (w == 0 || h == 0 || videoWidth == 0) return;
        ViewGroup.LayoutParams lp = surface.getLayoutParams();
        int width = Math.min(w, Math.round(h * videoWidth / (float) videoHeight));
        int height = Math.min(h, Math.round(w * videoHeight / (float) videoWidth));
        if (lp.width == width && lp.height == height) return;
        lp.width = width;
        lp.height = height;
        surface.setLayoutParams(lp);
    }

    // ==================== progress ====================

    private int ticks;
    private final Runnable ticker = new Runnable() {
        @Override public void run() {
            if (player == null || !prepared) return;
            fitVideo(); // the size of the window changes as the system bars come and go
            int at = at();
            if (player.isPlaying() && at > 0) resumeAt = at;
            if (!dragging) {
                seek.setProgress(at);
                position.setText(LegacyMainActivity.time(at));
            }
            playPause.setImageDrawable(new LegacyIcon(LegacyPlayerActivity.this,
                    player.isPlaying() ? LegacyIcon.Shape.PAUSE : LegacyIcon.Shape.PLAY, 36, WHITE));
            if (++ticks % 10 == 0) {
                saveProgress();
                maybePreloadNext();
            }
            if (ticks % 120 == 0) Sync.request(); // once a minute while playing
            handler.postDelayed(this, 500);
        }
    };

    private void saveProgress() {
        if (player == null || !prepared || slug == null || ended) return;
        long at = resumeAt, dur = length();
        if (dur <= 0) return;
        if (at < 15000 || at > dur * 0.95) Prefs.clearProgress(this, slug, season, episode);
        else Prefs.setProgress(this, slug, season, episode, at, dur);
    }

    /** Binge: at 80% resolve the next episode and extract its stream in the background. */
    private void maybePreloadNext() {
        if (preloadAsked || Binge.preloader == null || !Prefs.binge(this)) return;
        if (resumeAt < length() * 0.8) return;
        preloadAsked = true;
        Binge.preloader.preload((urls, s, ep, t) -> {
            if (gone()) return;
            nextUrls = new ArrayList<>(urls);
            nextSeason = s;
            nextEpisode = ep;
            nextTitle = t;
            String embed = urls.get(0);
            if (embed.startsWith("file:")) return; // downloaded: nothing to extract
            if (nextExtractor != null) nextExtractor.destroy();
            Extractor ex = nextExtractor = App.get().platform().extractor(this);
            ex.extract(embed, new Extractor.Callback() {
                @Override public void onStreamFound(String url) { Binge.putStream(embed, url, Web.refererFor(ex.getPageUrl(), embed)); }
                @Override public void onError(String message) {}
            });
        });
    }

    // ==================== controls ====================

    private void togglePlay() {
        if (player == null || !prepared) return;
        wantPlay = !player.isPlaying();
        if (wantPlay) player.start(); else player.pause();
        handler.removeCallbacks(ticker);
        handler.post(ticker);
    }

    private boolean canSeek() { return player != null && (prepared || starts != null); }

    private void seekBy(int ms) {
        if (canSeek()) seekTo((prepared ? at() : (int) resumeAt) + ms);
    }

    private void seekTo(int ms) {
        if (!canSeek()) return;
        int to = Math.max(0, Math.min(ms, length() - 1000));
        if (starts == null) {
            resumeAt = to;
            player.seekTo(to);
            return;
        }
        int now = prepared ? at() : (int) resumeAt, n = segmentAt(to);
        if (to > now && starts[n] <= now && n + 2 < starts.length) n++; // forward has to get ahead
        if (prepared) player.pause();
        prepared = false; // this player is done for
        player.setOnPreparedListener(null);
        player.setOnErrorListener(null);
        player.setOnCompletionListener(null);
        handler.removeCallbacks(ticker);
        try { LocalProxy.get().hangUp(source); } catch (Exception ignored) {}
        beginAt(n);
        seek.setProgress(base);
        position.setText(LegacyMainActivity.time(base));
        loadingText.setText("");
        loading.setVisibility(View.VISIBLE);
        handler.removeCallbacks(reopen);
        handler.postDelayed(reopen, 400); // there may be more taps to come
    }

    private final Runnable hideControls = () -> {
        controls.setVisibility(View.GONE);
        hideBars();
    };

    private void showControls() {
        controls.setVisibility(View.VISIBLE);
        handler.removeCallbacks(hideControls);
        handler.postDelayed(hideControls, 4000);
    }

    private void hideBars() { if (Build.VERSION.SDK_INT >= 14) SystemBars.hide(surface); }

    @TargetApi(14)
    private static final class SystemBars {
        static void hide(View v) {
            int flags = View.SYSTEM_UI_FLAG_LOW_PROFILE | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION;
            if (Build.VERSION.SDK_INT >= 16) flags |= View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                    | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN;
            v.setSystemUiVisibility(flags);
        }

        /** The first touch while the navigation bar is hidden only brings that back: show our controls along with it. */
        static void listen(View v, Runnable shown) {
            v.setOnSystemUiVisibilityChangeListener(f -> { if ((f & View.SYSTEM_UI_FLAG_HIDE_NAVIGATION) == 0) shown.run(); });
        }
    }

    private final Runnable hideHint = () -> hint.setVisibility(View.GONE);

    private void showHint(String text) {
        hint.setText(text);
        hint.setVisibility(View.VISIBLE);
        handler.removeCallbacks(hideHint);
        handler.postDelayed(hideHint, 800);
    }

    /** As in PlayerActivity: tap for the controls, double tap to seek, swipe for brightness (left) and volume (right). */
    @SuppressLint("ClickableViewAccessibility")
    private void setupGestures() {
        AudioManager audio = (AudioManager) getSystemService(AUDIO_SERVICE);
        View root = findViewById(R.id.root);
        GestureDetector detector = new GestureDetector(this, new GestureDetector.SimpleOnGestureListener() {
            private int mode; // 0 undecided, 1 brightness, 2 volume, -1 ignored
            private float level;
            private long tapTotal, lastTap;
            private int tapDir;

            @Override public boolean onDown(MotionEvent e) {
                mode = 0;
                return true;
            }

            @Override public boolean onSingleTapConfirmed(MotionEvent e) {
                if (controls.getVisibility() == View.VISIBLE) {
                    handler.removeCallbacks(hideControls);
                    hideControls.run();
                } else showControls();
                return true;
            }

            @Override public boolean onDoubleTap(MotionEvent e) {
                int dir = e.getX() < root.getWidth() / 2f ? -1 : 1;
                long now = SystemClock.uptimeMillis();
                if (dir != tapDir || now - lastTap > 1500) tapTotal = 0;
                tapDir = dir;
                lastTap = now;
                tapTotal += SEEK_MS;
                seekBy(dir * SEEK_MS);
                showHint((dir < 0 ? "− " : "+ ") + tapTotal / 1000 + " s");
                return true;
            }

            @Override public boolean onScroll(MotionEvent a, MotionEvent b, float dx, float dy) {
                if (a == null) return false;
                int w = root.getWidth(), h = root.getHeight();
                if (mode == 0) {
                    boolean vertical = Math.abs(b.getY() - a.getY()) > Math.abs(b.getX() - a.getX());
                    if (!vertical || a.getY() < h * 0.08f || a.getY() > h * 0.92f) { mode = -1; return false; }
                    mode = a.getX() < w / 2f ? 1 : 2;
                    level = mode == 1 ? brightness() : audio.getStreamVolume(AudioManager.STREAM_MUSIC)
                            / (float) audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
                }
                if (mode < 0) return false;
                level = Math.max(0f, Math.min(1f, level + dy / (h * 0.8f)));
                int percent = Math.round(level * 100);
                if (mode == 1) {
                    WindowManager.LayoutParams lp = getWindow().getAttributes();
                    lp.screenBrightness = Math.max(0.02f, level);
                    getWindow().setAttributes(lp);
                    showHint(getString(R.string.legacy_brightness, percent));
                } else {
                    audio.setStreamVolume(AudioManager.STREAM_MUSIC,
                            Math.round(level * audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)), 0);
                    showHint(getString(R.string.legacy_volume, percent));
                }
                return true;
            }
        });
        root.setOnTouchListener((v, e) -> detector.onTouchEvent(e));
    }

    private float brightness() {
        float b = getWindow().getAttributes().screenBrightness;
        if (b >= 0) return b;
        return Settings.System.getInt(getContentResolver(), Settings.System.SCREEN_BRIGHTNESS, 128) / 255f;
    }

    /** Hardware keyboards, headset buttons and D-pads. */
    @Override
    public boolean onKeyDown(int key, KeyEvent e) {
        boolean hidden = controls.getVisibility() != View.VISIBLE;
        switch (key) {
            case KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE: case KeyEvent.KEYCODE_HEADSETHOOK: case KeyEvent.KEYCODE_SPACE: togglePlay(); break;
            case KeyEvent.KEYCODE_MEDIA_REWIND: seekBy(-SEEK_MS); break;
            case KeyEvent.KEYCODE_MEDIA_FAST_FORWARD: seekBy(SEEK_MS); break;
            case KeyEvent.KEYCODE_DPAD_LEFT: if (!hidden) return super.onKeyDown(key, e); seekBy(-SEEK_MS); break;
            case KeyEvent.KEYCODE_DPAD_RIGHT: if (!hidden) return super.onKeyDown(key, e); seekBy(SEEK_MS); break;
            case KeyEvent.KEYCODE_DPAD_CENTER: case KeyEvent.KEYCODE_ENTER: if (!hidden) return super.onKeyDown(key, e); togglePlay(); break;
            default: return super.onKeyDown(key, e);
        }
        showControls();
        return true;
    }

    // ==================== lifecycle ====================

    @Override
    protected void onPause() {
        super.onPause();
        if (player != null && prepared) {
            rememberPosition();
            saveProgress();
            if (player.isPlaying()) player.pause(); // wantPlay stays, so coming back goes on
        }
        Sync.request();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (player != null && prepared && wantPlay) player.start(); // only covered by a dialog or the lock screen
        hideBars();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        generation++;
        releasePlayer();
        handler.removeCallbacksAndMessages(null);
        if (extractor != null) extractor.destroy();
        if (nextExtractor != null) nextExtractor.destroy();
        io.shutdown();
    }
}
