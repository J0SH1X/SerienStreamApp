package com.serienstream.app;

import android.app.PictureInPictureParams;
import android.content.Context;
import android.content.res.Configuration;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.Rational;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.net.Uri;
import android.os.Bundle;
import android.view.KeyEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AppCompatActivity;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.core.view.WindowInsetsControllerCompat;
import androidx.media3.common.MediaItem;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.datasource.DefaultHttpDataSource;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.hls.HlsMediaSource;
import androidx.media3.exoplayer.source.MediaSource;
import androidx.media3.exoplayer.source.ProgressiveMediaSource;
import androidx.media3.ui.PlayerView;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;

@androidx.annotation.OptIn(markerClass = androidx.media3.common.util.UnstableApi.class)
public class PlayerActivity extends AppCompatActivity {

    public static final String EXTRA_ENDED = "ended";
    private static final String EXTRA_EMBED_URLS = "embed_urls";
    private static final String EXTRA_TITLE = "title";
    private static final String EXTRA_SLUG = "slug";
    private static final String EXTRA_SEASON = "season";
    private static final String EXTRA_EPISODE = "episode";
    private static final String EXTRA_START = "start_ms";
    static final String UA = "Mozilla/5.0 (Linux; Android 14; SM-S926B) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36";
    private static final String FALLBACK_REFERER = "https://arianathankspecial.com/";
    private String referer = FALLBACK_REFERER;

    private ExoPlayer player;
    private PlayerView playerView;
    private LinearLayout loadingOverlay;
    private TextView loadingText;
    private StreamExtractor extractor;
    private StreamExtractor nextExtractor; // binge: extracts the next episode's stream ahead of time
    private boolean preloadAsked;
    private boolean usedCachedStream;
    private boolean playingLocal;
    private ArrayList<String> nextUrls; // binge: the preloaded next episode
    private int nextSeason, nextEpisode;
    private String nextTitle;

    private ArrayList<String> embedUrls;
    private String title;
    private int attempt = 0;
    private boolean external;
    private String slug;
    private int season, episode;
    private long startMs;
    private boolean ended;
    private boolean wantPlay = true;
    private boolean seeking; // TV: keep left/right seeking while the controls it opened are visible
    private final Handler handler = new Handler(Looper.getMainLooper());
    private int saves;
    private final Runnable saver = new Runnable() {
        @Override public void run() {
            saveProgress();
            maybePreloadNext();
            if (++saves % 12 == 0) Sync.request(); // once a minute while playing
            handler.postDelayed(this, 5000);
        }
    };

    public static Intent newIntent(Context ctx, ArrayList<String> embedUrls, String title,
                                   String slug, int season, int episode, long startMs) {
        Intent i = new Intent(ctx, PlayerActivity.class);
        i.putExtra(EXTRA_SLUG, slug);
        i.putExtra(EXTRA_SEASON, season);
        i.putExtra(EXTRA_EPISODE, episode);
        i.putExtra(EXTRA_START, startMs);
        i.putStringArrayListExtra(EXTRA_EMBED_URLS, embedUrls);
        i.putExtra(EXTRA_TITLE, title);
        return i;
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        WindowCompat.setDecorFitsSystemWindows(getWindow(), false);
        WindowInsetsControllerCompat controller = WindowCompat.getInsetsController(getWindow(), getWindow().getDecorView());
        controller.hide(WindowInsetsCompat.Type.systemBars());
        controller.setSystemBarsBehavior(WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);

        setContentView(R.layout.activity_player);

        playerView = findViewById(R.id.playerView);
        loadingOverlay = findViewById(R.id.loadingOverlay);
        loadingText = findViewById(R.id.loadingText);

        embedUrls = getIntent().getStringArrayListExtra(EXTRA_EMBED_URLS);
        title = getIntent().getStringExtra(EXTRA_TITLE);
        external = Prefs.isExternalPlayer(this);
        slug = getIntent().getStringExtra(EXTRA_SLUG);
        season = getIntent().getIntExtra(EXTRA_SEASON, 0);
        episode = getIntent().getIntExtra(EXTRA_EPISODE, 0);
        startMs = getIntent().getLongExtra(EXTRA_START, 0);

        if (embedUrls == null || embedUrls.isEmpty()) {
            Toast.makeText(this, R.string.player_no_url, Toast.LENGTH_SHORT).show();
            finish();
            return;
        }

        gestureHint = findViewById(R.id.gestureHint);
        if (!Tv.is(this)) setupGestures();

        startAttempt();
    }

    // ==================== touch gestures (phone/tablet only) ====================

    private static final long DOUBLE_TAP_SEEK_MS = 10_000;
    private TextView gestureHint;
    private final Runnable hideHint = () -> gestureHint.setVisibility(View.GONE);
    private int swipeMode; // 0 none, 1 brightness (left half), 2 volume (right half), -1 ignored
    private float swipeLevel; // 0..1 while swiping
    private long tapSeekTotal; // accumulated by quick repeated double taps
    private int tapSeekDir;
    private long lastTapSeekAt;

    private void showHint(String text) {
        gestureHint.setText(text);
        gestureHint.setVisibility(View.VISIBLE);
        handler.removeCallbacks(hideHint);
        handler.postDelayed(hideHint, 800);
    }

    @android.annotation.SuppressLint("ClickableViewAccessibility")
    private void setupGestures() {
        android.media.AudioManager audio = (android.media.AudioManager) getSystemService(AUDIO_SERVICE);
        android.view.GestureDetector detector = new android.view.GestureDetector(this,
                new android.view.GestureDetector.SimpleOnGestureListener() {
            @Override public boolean onDown(android.view.MotionEvent e) {
                swipeMode = 0;
                return true;
            }

            @Override public boolean onSingleTapConfirmed(android.view.MotionEvent e) {
                if (playerView.isControllerFullyVisible()) playerView.hideController();
                else playerView.showController();
                return true;
            }

            @Override public boolean onDoubleTap(android.view.MotionEvent e) {
                if (player == null) return false;
                int dir = e.getX() < playerView.getWidth() / 2f ? -1 : 1;
                long now = android.os.SystemClock.uptimeMillis();
                if (dir != tapSeekDir || now - lastTapSeekAt > 1500) tapSeekTotal = 0;
                tapSeekDir = dir;
                lastTapSeekAt = now;
                tapSeekTotal += DOUBLE_TAP_SEEK_MS;
                long dur = player.getDuration();
                long target = Math.max(0, player.getCurrentPosition() + dir * DOUBLE_TAP_SEEK_MS);
                if (dur > 0) target = Math.min(target, dur - 1000);
                player.seekTo(target);
                showHint((dir < 0 ? "⏪ −" : "⏩ +") + tapSeekTotal / 1000 + " s");
                return true;
            }

            @Override public boolean onScroll(android.view.MotionEvent e1, android.view.MotionEvent e2, float dx, float dy) {
                if (e1 == null) return false;
                int w = playerView.getWidth(), h = playerView.getHeight();
                if (swipeMode == 0) {
                    boolean landscape = getResources().getConfiguration().orientation == Configuration.ORIENTATION_LANDSCAPE;
                    boolean vertical = Math.abs(e2.getY() - e1.getY()) > Math.abs(e2.getX() - e1.getX());
                    // keep clear of the system gesture edges
                    boolean edge = e1.getY() < h * 0.08f || e1.getY() > h * 0.92f;
                    if (!landscape || !vertical || edge || isInPip()) { swipeMode = -1; return false; }
                    swipeMode = e1.getX() < w / 2f ? 1 : 2;
                    if (swipeMode == 1) swipeLevel = currentBrightness();
                    else swipeLevel = audio.getStreamVolume(android.media.AudioManager.STREAM_MUSIC)
                            / (float) audio.getStreamMaxVolume(android.media.AudioManager.STREAM_MUSIC);
                    playerView.hideController();
                }
                if (swipeMode < 0) return false;
                swipeLevel = Math.max(0f, Math.min(1f, swipeLevel + dy / (h * 0.8f)));
                if (swipeMode == 1) {
                    WindowManager.LayoutParams lp = getWindow().getAttributes();
                    lp.screenBrightness = Math.max(0.01f, swipeLevel);
                    getWindow().setAttributes(lp);
                    showHint("☀ " + Math.round(swipeLevel * 100) + " %");
                } else {
                    int max = audio.getStreamMaxVolume(android.media.AudioManager.STREAM_MUSIC);
                    int vol = Math.round(swipeLevel * max);
                    if (vol != audio.getStreamVolume(android.media.AudioManager.STREAM_MUSIC))
                        audio.setStreamVolume(android.media.AudioManager.STREAM_MUSIC, vol, 0);
                    showHint("🔊 " + Math.round(vol * 100f / max) + " %");
                }
                return true;
            }
        });
        playerView.setOnTouchListener((v, e) -> detector.onTouchEvent(e));
    }

    private boolean isInPip() {
        return Build.VERSION.SDK_INT >= 26 && isInPictureInPictureMode();
    }

    private float currentBrightness() {
        float b = getWindow().getAttributes().screenBrightness;
        if (b >= 0) return b;
        try { // following the system setting: start from it
            return android.provider.Settings.System.getInt(getContentResolver(),
                    android.provider.Settings.System.SCREEN_BRIGHTNESS) / 255f;
        } catch (Exception e) {
            return 0.5f;
        }
    }

    private void startAttempt() {
        loadingOverlay.setVisibility(View.VISIBLE);
        loadingText.setText(R.string.player_extracting);
        if (extractor != null) extractor.destroy();
        // a downloaded episode is always played from its file, however we got here
        java.io.File local = Downloads.file(this, slug, season, episode);
        playingLocal = local != null;
        if (local != null) {
            loadingText.setText(R.string.player_starting);
            if (external) offerExternal(Downloads.shareUri(this, slug, season, episode), local);
            else initPlayer(Uri.fromFile(local).toString());
            return;
        }
        if (embedUrls.get(attempt).startsWith("file:")) { // deleted since this was queued
            failAttempt(getString(R.string.player_no_url));
            return;
        }
        String[] cached = external ? null : Binge.takeStream(embedUrls.get(attempt));
        if (cached != null) { // extracted while the previous episode was playing
            usedCachedStream = true;
            referer = cached[1];
            loadingText.setText(R.string.player_starting);
            initPlayer(cached[0]);
            return;
        }
        usedCachedStream = false;
        extractor = new StreamExtractor(this);
        extractor.extract(embedUrls.get(attempt), new StreamExtractor.Callback() {
            @Override
            public void onStreamFound(String url) {
                if (isFinishing() || isDestroyed()) return;
                referer = refererFor(extractor != null ? extractor.getPageUrl() : null, embedUrls.get(attempt));
                if (external) {
                    offerExternal(url);
                } else {
                    loadingText.setText(R.string.player_starting);
                    initPlayer(url);
                }
            }

            @Override
            public void onError(String message) {
                failAttempt(message);
            }
        });
    }

    static String refererFor(String pageUrl, String embedUrl) {
        for (String u : new String[]{pageUrl, embedUrl}) {
            try {
                Uri p = Uri.parse(u);
                if (p.getScheme() != null && p.getHost() != null) return p.getScheme() + "://" + p.getHost() + "/";
            } catch (Exception ignored) {}
        }
        return FALLBACK_REFERER;
    }

    private void failAttempt(String message) {
        if (playingLocal) { // no silent fallback to the network
            Toast.makeText(this, R.string.download_broken, Toast.LENGTH_LONG).show();
            finish();
            return;
        }
        if (usedCachedStream) { // the pre-extracted link may have expired: extract it fresh
            usedCachedStream = false;
            startAttempt();
            return;
        }
        attempt++;
        if (attempt < embedUrls.size()) {
            startAttempt();
        } else {
            Toast.makeText(this, message, Toast.LENGTH_LONG).show();
            finish();
        }
    }

    private void initPlayer(String streamUrl) {
        if (player != null) player.release();
        player = new ExoPlayer.Builder(this).build();
        playerView.setPlayer(player);

        Map<String, String> headers = new HashMap<>();
        headers.put("Referer", referer);
        headers.put("Origin", referer.replaceAll("/$", ""));

        DefaultHttpDataSource.Factory dataSourceFactory = new DefaultHttpDataSource.Factory()
                .setDefaultRequestProperties(headers)
                .setUserAgent(UA)
                .setConnectTimeoutMs(15000)
                .setReadTimeoutMs(15000);

        MediaSource mediaSource;
        if (playingLocal) {
            mediaSource = new ProgressiveMediaSource.Factory(new androidx.media3.datasource.DefaultDataSource.Factory(this))
                    .createMediaSource(MediaItem.fromUri(Uri.parse(streamUrl)));
        } else if (streamUrl.contains(".m3u8")) {
            mediaSource = new HlsMediaSource.Factory(dataSourceFactory)
                    .createMediaSource(MediaItem.fromUri(Uri.parse(streamUrl)));
        } else {
            mediaSource = new ProgressiveMediaSource.Factory(dataSourceFactory)
                    .createMediaSource(MediaItem.fromUri(Uri.parse(streamUrl)));
        }

        player.setMediaSource(mediaSource);
        if (startMs > 0) player.seekTo(startMs);
        player.prepare();
        player.setPlayWhenReady(wantPlay && getLifecycle().getCurrentState().isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED));
        handler.removeCallbacks(saver);
        handler.postDelayed(saver, 5000);

        player.addListener(new Player.Listener() {
            @Override
            public void onPlaybackStateChanged(int state) {
                if (state == Player.STATE_READY) {
                    loadingOverlay.setVisibility(View.GONE);
                    setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE);
                } else if (state == Player.STATE_ENDED) {
                    ended = true;
                    if (slug != null) Prefs.clearProgress(PlayerActivity.this, slug, season, episode);
                    if (nextUrls != null && Binge.preloader != null && Prefs.binge(PlayerActivity.this)) {
                        handler.post(PlayerActivity.this::continueWithNext);
                        return;
                    }
                    setResult(RESULT_OK, new Intent().putExtra(EXTRA_ENDED, true));
                    finish();
                }
            }

            @Override
            public void onPlayerError(PlaybackException error) {
                if (player != null) {
                    long pos = player.getCurrentPosition();
                    if (pos > 0) startMs = pos; // fail over without losing the resume point
                    player.release();
                    player = null;
                }
                failAttempt(getString(R.string.player_error_fmt, error.getMessage()));
            }
        });
    }

    /** Binge: stay in the player and go straight on to the preloaded episode. */
    private void continueWithNext() {
        if (isFinishing() || isDestroyed() || nextUrls == null) return;
        // checked again here: MainActivity may have gone away since the episode ended
        Binge.Preloader preloader = Binge.preloader;
        if (preloader == null) {
            setResult(RESULT_OK, new Intent().putExtra(EXTRA_ENDED, true));
            finish();
            return;
        }
        preloader.advance();
        embedUrls = nextUrls;
        season = nextSeason;
        episode = nextEpisode;
        title = nextTitle;
        nextUrls = null;
        long[] prog = Prefs.getProgress(this, slug, season, episode);
        startMs = prog == null ? 0 : prog[0];
        attempt = 0;
        ended = false;
        preloadAsked = false;
        if (player != null) {
            player.release();
            player = null;
        }
        startAttempt();
    }

    private void offerExternal(Uri shared, java.io.File local) {
        if (shared == null) { // nothing another app could open: play it ourselves
            external = false;
            initPlayer(Uri.fromFile(local).toString());
            return;
        }
        Intent intent = new Intent(Intent.ACTION_VIEW);
        intent.setDataAndType(shared, "video/*");
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        intent.putExtra("title", title);
        try {
            startActivity(Intent.createChooser(intent, getString(R.string.player_external)));
        } catch (Exception e) {
            Toast.makeText(this, getString(R.string.player_error_fmt, e.getMessage()), Toast.LENGTH_LONG).show();
        }
        finish();
    }

    private void offerExternal(String streamUrl) {
        Intent intent = new Intent(Intent.ACTION_VIEW);
        intent.setDataAndType(Uri.parse(streamUrl), "video/*");
        intent.putExtra("title", title);
        intent.putExtra("headers", new String[]{"Referer", referer, "User-Agent", UA});
        try {
            startActivity(Intent.createChooser(intent, getString(R.string.player_external)));
        } catch (Exception e) {
            Toast.makeText(this, getString(R.string.player_error_fmt, e.getMessage()), Toast.LENGTH_LONG).show();
        }
        finish();
    }

    /** Binge: at 80% resolve the next episode and extract its stream in the background. */
    private void maybePreloadNext() {
        if (preloadAsked || player == null || external || Binge.preloader == null) return;
        long pos = player.getCurrentPosition(), dur = player.getDuration();
        if (dur <= 0 || pos < dur * 0.8 || !Prefs.binge(this)) return;
        preloadAsked = true;
        Binge.preloader.preload((urls, s, ep, t) -> {
            if (isFinishing() || isDestroyed()) return;
            nextUrls = new ArrayList<>(urls);
            nextSeason = s;
            nextEpisode = ep;
            nextTitle = t;
            String embed = urls.get(0);
            if (embed.startsWith("file:")) return; // downloaded: nothing to extract
            if (nextExtractor != null) nextExtractor.destroy();
            StreamExtractor ex = new StreamExtractor(this);
            nextExtractor = ex;
            ex.extract(embed, new StreamExtractor.Callback() {
                @Override public void onStreamFound(String url) {
                    Binge.putStream(embed, url, refererFor(ex.getPageUrl(), embed));
                }
                @Override public void onError(String message) {}
            });
        });
    }

    private void saveProgress() {
        if (player == null || slug == null || ended) return;
        long pos = player.getCurrentPosition(), dur = player.getDuration();
        if (dur <= 0 || player.getPlaybackState() == Player.STATE_IDLE) return;
        if (pos < 15000 || pos > dur * 0.95) Prefs.clearProgress(this, slug, season, episode);
        else Prefs.setProgress(this, slug, season, episode, pos, dur);
    }

    /** TV remote: while the controls are hidden, left/right seek and OK pauses directly. */
    @Override
    public boolean dispatchKeyEvent(KeyEvent e) {
        if (!Tv.is(this) || player == null) return super.dispatchKeyEvent(e);
        int key = e.getKeyCode();
        boolean down = e.getAction() == KeyEvent.ACTION_DOWN;
        boolean visible = playerView.isControllerFullyVisible();
        boolean direct = !visible || seeking;
        if (key == KeyEvent.KEYCODE_DPAD_UP || key == KeyEvent.KEYCODE_DPAD_DOWN) seeking = false;
        if (key == KeyEvent.KEYCODE_BACK && visible) {
            if (!down) playerView.hideController();
            return true;
        }
        boolean rew = key == KeyEvent.KEYCODE_MEDIA_REWIND || (direct && key == KeyEvent.KEYCODE_DPAD_LEFT);
        boolean ffwd = key == KeyEvent.KEYCODE_MEDIA_FAST_FORWARD || (direct && key == KeyEvent.KEYCODE_DPAD_RIGHT);
        boolean toggle = key == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE || (direct
                && (key == KeyEvent.KEYCODE_DPAD_CENTER || key == KeyEvent.KEYCODE_ENTER));
        boolean play = key == KeyEvent.KEYCODE_MEDIA_PLAY, pause = key == KeyEvent.KEYCODE_MEDIA_PAUSE;
        if (!(rew || ffwd || toggle || play || pause)) return super.dispatchKeyEvent(e);
        if (down) {
            seeking = rew || ffwd;
            if (rew) player.seekBack();
            else if (ffwd) player.seekForward();
            else if (e.getRepeatCount() == 0) {
                if (play || (toggle && !player.getPlayWhenReady())) player.play();
                else player.pause();
            }
            playerView.showController();
            View playPause = playerView.findViewById(androidx.media3.ui.R.id.exo_play_pause);
            if (playPause != null) playPause.requestFocus();
        }
        return true;
    }

    private void enterPip() {
        if (player == null || Build.VERSION.SDK_INT < 26 || Tv.is(this)) return;
        try {
            enterPictureInPictureMode(new PictureInPictureParams.Builder()
                    .setAspectRatio(new Rational(16, 9)).build());
        } catch (Exception ignored) {}
    }

    @Override
    protected void onUserLeaveHint() {
        super.onUserLeaveHint();
        if (player != null && player.getPlayWhenReady() && !external) enterPip();
    }

    @Override
    public void onPictureInPictureModeChanged(boolean inPip, Configuration cfg) {
        super.onPictureInPictureModeChanged(inPip, cfg);
        playerView.setUseController(!inPip);
    }

    @Override
    protected void onPause() {
        super.onPause();
        saveProgress();
    }

    @Override
    protected void onStop() {
        super.onStop();
        saveProgress();
        Sync.request();
        HomeRow.update(this);
        // in PiP and stopped while the screen is on => user dismissed the PiP window
        // (a screen lock also stops the activity, but must not end playback)
        if (Build.VERSION.SDK_INT >= 26 && isInPictureInPictureMode()) {
            android.os.PowerManager pm = (android.os.PowerManager) getSystemService(Context.POWER_SERVICE);
            if (pm != null && pm.isInteractive()) {
                finish();
                return;
            }
        }
        if (player != null) {
            wantPlay = player.getPlayWhenReady();
            player.pause();
        }
    }

    @Override
    protected void onStart() {
        super.onStart();
        if (player != null && wantPlay) player.play();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        handler.removeCallbacks(saver);
        saveProgress();
        if (extractor != null) extractor.destroy();
        if (nextExtractor != null) nextExtractor.destroy();
        if (player != null) {
            player.release();
            player = null;
        }
    }
}
