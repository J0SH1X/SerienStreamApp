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
    private static final String UA = "Mozilla/5.0 (Linux; Android 14; SM-S926B) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36";
    private static final String FALLBACK_REFERER = "https://arianathankspecial.com/";
    private String referer = FALLBACK_REFERER;

    private ExoPlayer player;
    private PlayerView playerView;
    private LinearLayout loadingOverlay;
    private TextView loadingText;
    private StreamExtractor extractor;

    private ArrayList<String> embedUrls;
    private String title;
    private int attempt = 0;
    private boolean external;
    private String slug;
    private int season, episode;
    private long startMs;
    private boolean ended;
    private boolean wantPlay = true;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable saver = new Runnable() {
        @Override public void run() { saveProgress(); handler.postDelayed(this, 5000); }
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

        startAttempt();
    }

    private void startAttempt() {
        loadingOverlay.setVisibility(View.VISIBLE);
        loadingText.setText(R.string.player_extracting);
        if (extractor != null) extractor.destroy();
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

    private static String refererFor(String pageUrl, String embedUrl) {
        for (String u : new String[]{pageUrl, embedUrl}) {
            try {
                Uri p = Uri.parse(u);
                if (p.getScheme() != null && p.getHost() != null) return p.getScheme() + "://" + p.getHost() + "/";
            } catch (Exception ignored) {}
        }
        return FALLBACK_REFERER;
    }

    private void failAttempt(String message) {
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
        if (streamUrl.contains(".m3u8")) {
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

    private void saveProgress() {
        if (player == null || slug == null || ended) return;
        long pos = player.getCurrentPosition(), dur = player.getDuration();
        if (dur <= 0 || player.getPlaybackState() == Player.STATE_IDLE) return;
        if (pos < 15000 || pos > dur * 0.95) Prefs.clearProgress(this, slug, season, episode);
        else Prefs.setProgress(this, slug, season, episode, pos, dur);
    }

    private void enterPip() {
        if (player == null || Build.VERSION.SDK_INT < 26) return;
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
        if (player != null) {
            player.release();
            player = null;
        }
    }
}
