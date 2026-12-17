package com.serienstream.app;

import android.annotation.SuppressLint;
import android.content.Context;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.webkit.ConsoleMessage;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import java.util.concurrent.atomic.AtomicBoolean;

/** Android 5+: lets the hoster's page run in a WebView and watches for the stream it requests. */
@androidx.annotation.RequiresApi(21)
public class StreamExtractor implements Extractor {

    private final Context context;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private WebView webView;
    private final AtomicBoolean found = new AtomicBoolean(false);

    private volatile String pageUrl;

    /** URL of the page that was loaded when the stream was found (used for Referer/Origin). */
    @Override public String getPageUrl() { return pageUrl; }

    private void foundStream(Callback callback, String url) {
        try { if (webView != null) pageUrl = webView.getUrl(); } catch (Exception ignored) {}
        callback.onStreamFound(url);
    }

    public StreamExtractor(Context context) {
        this.context = context;
    }

    @Override
    @SuppressLint("SetJavaScriptEnabled")
    public void extract(String embedUrl, Callback callback) {
        found.set(false);

        mainHandler.post(() -> {
            if (webView != null) {
                webView.destroy();
            }
            webView = new WebView(context);

            WebSettings settings = webView.getSettings();
            settings.setJavaScriptEnabled(true);
            settings.setDomStorageEnabled(true);
            settings.setMediaPlaybackRequiresUserGesture(false);
            settings.setUserAgentString("Mozilla/5.0 (Linux; Android 14; SM-S926B) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36");

            webView.setWebViewClient(new WebViewClient() {
                @Override
                public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
                    String url = request.getUrl().toString().toLowerCase();
                    if (isStreamUrl(url) && found.compareAndSet(false, true)) {
                        String streamUrl = request.getUrl().toString();
                        mainHandler.post(() -> {
                            foundStream(callback, streamUrl);
                            cleanup();
                        });
                        return new WebResourceResponse("text/plain", "utf-8", null);
                    }

                    // Block ads and tracking
                    if (isAdUrl(url)) {
                        return new WebResourceResponse("text/plain", "utf-8", null);
                    }

                    return super.shouldInterceptRequest(view, request);
                }

                @Override
                public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                    String url = request.getUrl().toString();
                    // Stay on the same page, don't follow ad redirects
                    if (isAdUrl(url.toLowerCase())) {
                        return true;
                    }
                    return false;
                }

                @Override
                public void onPageFinished(WebView view, String url) {
                    // Inject JS to auto-click play if needed and to extract source
                    view.evaluateJavascript(
                        "(function() {" +
                        "  var v = document.querySelector('video');" +
                        "  if (v && v.src) return v.src;" +
                        "  if (v) { try { v.play(); } catch(e){} }" +
                        "  if (typeof jwplayer !== 'undefined') {" +
                        "    var p = jwplayer();" +
                        "    if (p && p.getPlaylistItem) {" +
                        "      var item = p.getPlaylistItem();" +
                        "      if (item && item.file) return item.file;" +
                        "    }" +
                        "  }" +
                        "  return '';" +
                        "})()",
                        value -> {
                            if (value != null) {
                                String cleaned = value.replace("\"", "").trim();
                                if (!cleaned.isEmpty() && cleaned.startsWith("http") && found.compareAndSet(false, true)) {
                                    foundStream(callback, cleaned);
                                    cleanup();
                                }
                            }
                        }
                    );

                    // Retry after a delay (obfuscation takes time to execute)
                    mainHandler.postDelayed(() -> {
                        if (!found.get() && webView != null) {
                            view.evaluateJavascript(
                                "(function() {" +
                                "  var v = document.querySelector('video');" +
                                "  if (v && v.src) return v.src;" +
                                "  var sources = document.querySelectorAll('source');" +
                                "  for (var i = 0; i < sources.length; i++) {" +
                                "    if (sources[i].src) return sources[i].src;" +
                                "  }" +
                                "  if (typeof jwplayer !== 'undefined') {" +
                                "    var p = jwplayer();" +
                                "    if (p && p.getPlaylistItem) {" +
                                "      var item = p.getPlaylistItem();" +
                                "      if (item && item.file) return item.file;" +
                                "    }" +
                                "  }" +
                                "  return '';" +
                                "})()",
                                value -> {
                                    if (value != null) {
                                        String cleaned = value.replace("\"", "").trim();
                                        if (!cleaned.isEmpty() && cleaned.startsWith("http") && found.compareAndSet(false, true)) {
                                            foundStream(callback, cleaned);
                                            cleanup();
                                        }
                                    }
                                }
                            );
                        }
                    }, 3000);
                }
            });

            webView.setWebChromeClient(new WebChromeClient() {
                @Override
                public boolean onConsoleMessage(ConsoleMessage consoleMessage) {
                    return true; // suppress console spam
                }
            });

            // Timeout - give up after 15 seconds
            mainHandler.postDelayed(() -> {
                if (!found.get()) {
                    found.set(true);
                    callback.onError(context.getString(R.string.player_timeout));
                    cleanup();
                }
            }, 15000);

            webView.loadUrl(embedUrl);
        });
    }

    private boolean isStreamUrl(String url) {
        return (url.contains(".m3u8") || url.contains(".mp4") || url.contains("/hls/") || url.contains("/master.m3u8"))
                && !url.contains("test-videos")
                && !url.contains("bigbuckbunny");
    }

    private boolean isAdUrl(String url) {
        return url.contains("flawlessimmunize") ||
               url.contains("ads-twitter") ||
               url.contains("imasdk.googleapis") ||
               url.contains("phruk.org") ||
               url.contains("googlesyndication") ||
               url.contains("doubleclick") ||
               url.contains("popads") ||
               url.contains("popunder");
    }

    private void cleanup() {
        mainHandler.post(() -> {
            if (webView != null) {
                webView.stopLoading();
                webView.loadUrl("about:blank");
                webView.destroy();
                webView = null;
            }
        });
    }

    @Override
    public void destroy() {
        found.set(true);
        cleanup();
    }
}
