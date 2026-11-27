package com.hillmedia.tv;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.net.ConnectivityManager;
import android.net.NetworkInfo;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import android.content.Intent;
import android.webkit.JavascriptInterface;
import android.webkit.ServiceWorkerClient;
import android.webkit.ServiceWorkerController;
import android.webkit.WebResourceResponse;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.util.HashMap;
import java.util.Map;

/**
 * Hill Media for Fire TV and Android TV boxes.
 * Full-screen WebView around the app bundled inside the APK (served from a private
 * https address on the box), plus remote-control support and a native player.
 */
public class MainActivity extends Activity {

    /** The bundled app's address; its /api/proxy calls are answered on the box. */
    private static final String APP_HOST = android.net.Uri.parse(BuildConfig.START_URL).getHost();

    private FrameLayout root;
    private WebView web;
    private FrameLayout fullscreenHolder;
    private View customView;
    private WebChromeClient.CustomViewCallback customViewCallback;
    private LinearLayout offlineView;
    private ProgressBar spinner;
    private String navScript;
    private long lastBackPress = 0;
    private boolean mainFrameFailed = false;
    private KeyEvent okDown = null;
    private boolean okHeld = false;
    private androidx.webkit.WebViewAssetLoader assetLoader;

    @SuppressLint("SetJavaScriptEnabled")
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        hideSystemUi();

        navScript = loadAsset("tvnav.js");
        assetLoader = new androidx.webkit.WebViewAssetLoader.Builder()
                .addPathHandler("/", new androidx.webkit.WebViewAssetLoader.AssetsPathHandler(this))
                .build();

        root = new FrameLayout(this);
        root.setBackgroundColor(Color.parseColor("#0B0F17"));

        web = new WebView(this);
        web.setBackgroundColor(Color.parseColor("#0B0F17"));
        web.setFocusable(true);
        web.setFocusableInTouchMode(true);

        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);           // keeps login / favourites in localStorage
        s.setDatabaseEnabled(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setLoadWithOverviewMode(true);
        s.setUseWideViewPort(true);
        s.setBuiltInZoomControls(false);
        s.setCacheMode(WebSettings.LOAD_DEFAULT);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            // Many IPTV streams are plain http:// even when the app is https://
            s.setMixedContentMode(WebSettings.MIXED_CONTENT_ALWAYS_ALLOW);
        }
        s.setUserAgentString(s.getUserAgentString() + " HillMediaTV/1.0");

        web.setWebViewClient(new WebViewClient() {
            @Override
            public void onPageStarted(WebView view, String url, Bitmap favicon) {
                mainFrameFailed = false;
                spinner.setVisibility(View.VISIBLE);
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                spinner.setVisibility(View.GONE);
                if (!mainFrameFailed) {
                    offlineView.setVisibility(View.GONE);
                    injectNav();
                }
            }

            // Catch video streams the web player tries to load and play them natively instead.
            @Override
            public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest req) {
                WebResourceResponse direct = ProviderProxy.handle(req, APP_HOST);
                if (direct != null) return direct;
                if (APP_HOST.equalsIgnoreCase(req.getUrl().getHost())) {
                    WebResourceResponse local = assetLoader.shouldInterceptRequest(req.getUrl());
                    if (local != null) return local;
                }
                WebResourceResponse img = ImageProxy.handle(req, APP_HOST);
                if (img != null) return img;
                String stream = StreamDetector.find(req.getUrl().toString());
                if (stream != null) {
                    handleStream(stream);
                    // Give the web player an empty answer so it stops trying.
                    return new WebResourceResponse("text/plain", "utf-8", 204, "No Content",
                            corsHeaders(), new ByteArrayInputStream(new byte[0]));
                }
                return null;
            }

            @Override
            public void onReceivedError(WebView view, WebResourceRequest req, WebResourceError err) {
                if (req.isForMainFrame()) showOffline();
            }

            @SuppressWarnings("deprecation")
            @Override
            public void onReceivedError(WebView view, int code, String desc, String url) {
                if (url != null && url.equals(view.getUrl())) showOffline();
            }
        });

        // If a service worker ever registers, requests from a page it controls
        // skip the WebViewClient above and come through here instead.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            ServiceWorkerController.getInstance().setServiceWorkerClient(new ServiceWorkerClient() {
                @Override
                public WebResourceResponse shouldInterceptRequest(WebResourceRequest req) {
                    WebResourceResponse direct = ProviderProxy.handle(req, APP_HOST);
                    if (direct != null) return direct;
                    if (APP_HOST.equalsIgnoreCase(req.getUrl().getHost())) {
                        WebResourceResponse local = assetLoader.shouldInterceptRequest(req.getUrl());
                        if (local != null) return local;
                    }
                    WebResourceResponse img = ImageProxy.handle(req, APP_HOST);
                    if (img != null) return img;
                    String stream = StreamDetector.find(req.getUrl().toString());
                    if (stream != null) {
                        handleStream(stream);
                        return new WebResourceResponse("text/plain", "utf-8", 204, "No Content",
                                corsHeaders(), new ByteArrayInputStream(new byte[0]));
                    }
                    return null;
                }
            });
        }

        // Backup route: the injected script reports streams the web player starts.
        web.addJavascriptInterface(new NativeBridge(this), "HillNative");

        web.setWebChromeClient(new WebChromeClient() {
            // Lets the web player go properly full-screen.
            @Override
            public void onShowCustomView(View view, CustomViewCallback callback) {
                if (customView != null) { callback.onCustomViewHidden(); return; }
                customView = view;
                customViewCallback = callback;
                fullscreenHolder.addView(view, new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
                fullscreenHolder.setVisibility(View.VISIBLE);
                web.setVisibility(View.GONE);
                hideSystemUi();
            }

            @Override
            public void onHideCustomView() {
                exitFullscreen();
            }

            @Override
            public Bitmap getDefaultVideoPoster() {
                // Avoids the grey play-button placeholder before a stream starts.
                return Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888);
            }
        });

        root.addView(web, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        fullscreenHolder = new FrameLayout(this);
        fullscreenHolder.setBackgroundColor(Color.BLACK);
        fullscreenHolder.setVisibility(View.GONE);
        root.addView(fullscreenHolder, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        spinner = new ProgressBar(this);
        FrameLayout.LayoutParams sp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER);
        root.addView(spinner, sp);

        offlineView = buildOfflineView();
        root.addView(offlineView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        setContentView(root);

        if (savedInstanceState != null) {
            web.restoreState(savedInstanceState);
        } else {
            loadHome();
            // Look for a newer Hill Media once the app is up; only speaks if there is one.
            web.postDelayed(() -> Updater.check(this, false), 8000);
        }
        handleOrbitIntent(getIntent());
        handleOwnIntent(getIntent());
        Reminders.ensureChannel(this);
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleOrbitIntent(intent);
        handleOwnIntent(intent);
    }

    /** From a reminder notification (extra "play") or a Google TV home-row tile (hillmedia://play?id=...). */
    private void handleOwnIntent(Intent intent) {
        if (intent == null) return;
        String url = intent.getStringExtra("play");
        if (url != null && url.startsWith("http")) {
            intent.removeExtra("play");
            playerOpen = false;
            openPlayer(url);
            return;
        }
        android.net.Uri d = intent.getData();
        if (d != null && "hillmedia".equals(d.getScheme()) && "play".equals(d.getHost())) {
            String id = d.getQueryParameter("id");
            intent.setData(null);
            if (id != null && id.matches("[0-9A-Za-z_-]+")) {
                String js = "window.__hmOpenChannel ? window.__hmOpenChannel('" + id + "') : (window.__hmPendingOpen = '" + id + "')";
                web.postDelayed(() -> web.evaluateJavascript(js, null), 600);
            }
        }
    }

    // ---------- Voice search ----------
    private static final int VOICE = 77;

    boolean startVoice() {
        Intent i = new Intent(android.speech.RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
        i.putExtra(android.speech.RecognizerIntent.EXTRA_LANGUAGE_MODEL, android.speech.RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
        i.putExtra(android.speech.RecognizerIntent.EXTRA_PROMPT, "Say a film, series or channel");
        if (i.resolveActivity(getPackageManager()) == null) return false;
        try { startActivityForResult(i, VOICE); return true; } catch (Exception e) { return false; }
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req != VOICE) return;
        String text = "";
        if (res == RESULT_OK && data != null) {
            java.util.ArrayList<String> r = data.getStringArrayListExtra(android.speech.RecognizerIntent.EXTRA_RESULTS);
            if (r != null && !r.isEmpty()) text = r.get(0);
        }
        String q = org.json.JSONObject.quote(text);
        web.evaluateJavascript("window.__hmVoice && window.__hmVoice(" + q + ")", null);
    }

    /**
     * The Orbit launcher can open a live channel straight in the player:
     * extras "orbit.play_url", plus optional "orbit.channels" (JSON [{name,url,num}])
     * and "orbit.index" so channel up/down moves through the Orbit favourites.
     */
    private void handleOrbitIntent(Intent intent) {
        if (intent == null) return;
        String url = intent.getStringExtra("orbit.play_url");
        if (url == null || !(url.startsWith("http://") || url.startsWith("https://"))) return;
        String list = intent.getStringExtra("orbit.channels");
        int index = intent.getIntExtra("orbit.index", -1);
        intent.removeExtra("orbit.play_url"); // don't replay it on rotation / restore
        playerOpen = false;
        openPlayer(url, list, index);
    }

    private void loadHome() {
        if (!isOnline()) { showOffline(); return; }
        offlineView.setVisibility(View.GONE);
        web.setVisibility(View.VISIBLE);
        web.loadUrl(BuildConfig.START_URL);
        web.requestFocus();
    }

    private String lastStream = null;
    private long lastStreamAt = 0;
    private volatile boolean playerOpen = false;

    /**
     * Opens the native player. Ignores repeats while the player is open
     * (the web player retries and tries backup links when it gets no data).
     */
    void openPlayer(String stream) {
        openPlayer(stream, null, -1);
    }

    void openPlayer(String stream, String channelsJson, int index) {
        openPlayer(stream, channelsJson, index, null);
    }

    void openPlayer(String stream, String channelsJson, int index, String epgBase) {
        runOnUiThread(() -> {
            stopPreview();
            playerOpen = true;
            lastStream = stream;
            lastStreamAt = System.currentTimeMillis();
            try {
                Intent i = new Intent(this, PlayerActivity.class);
                i.putExtra(PlayerActivity.EXTRA_URL, stream);
                if (channelsJson != null) {
                    i.putExtra(PlayerActivity.EXTRA_LIST, channelsJson);
                    i.putExtra(PlayerActivity.EXTRA_INDEX, index);
                    if (epgBase != null) i.putExtra(PlayerActivity.EXTRA_EPG, epgBase);
                }
                startActivity(i);
            } catch (Exception e) {
                playerOpen = false;
                Toast.makeText(this, "Player failed to open: " + e.getMessage(), Toast.LENGTH_LONG).show();
            }
        });
    }

    private void handleStream(String stream) {
        runOnUiThread(() -> {
            stopPreview();
            long now = System.currentTimeMillis();
            if (playerOpen) return;
            if (stream.equals(lastStream) && now - lastStreamAt < 5000) return;
            playerOpen = true;
            lastStream = stream;
            lastStreamAt = now;
            // Stop the web player so audio doesn't double up.
            web.evaluateJavascript(
                    "document.querySelectorAll('video,audio').forEach(function(v){try{v.pause();v.removeAttribute('src');v.load();}catch(e){}})",
                    null);
            Intent i = new Intent(this, PlayerActivity.class);
            i.putExtra(PlayerActivity.EXTRA_URL, stream);
            Toast.makeText(this, "Opening player…", Toast.LENGTH_SHORT).show();
            try { startActivity(i); } catch (Exception e) {
                playerOpen = false;
                Toast.makeText(this, "Player failed to open: " + e.getMessage(), Toast.LENGTH_LONG).show();
            }
        });
    }

    private static Map<String, String> corsHeaders() {
        Map<String, String> h = new HashMap<>();
        h.put("Access-Control-Allow-Origin", "*");
        return h;
    }

    // ---------- Live preview window ----------

    private androidx.media3.exoplayer.ExoPlayer previewPlayer;
    private androidx.media3.ui.PlayerView previewView;
    private String previewUrl;
    private boolean previewTriedTs;

    void showPreview(String url, float x, float y, float w, float h) {
        if (url == null || url.isEmpty() || isFinishing() || playerOpen) return;
        float d = getResources().getDisplayMetrics().density;
        int[] loc = new int[2];
        web.getLocationInWindow(loc);
        int[] rootLoc = new int[2];
        root.getLocationInWindow(rootLoc);
        if (previewView == null) {
            previewView = new androidx.media3.ui.PlayerView(this);
            previewView.setUseController(false);
            previewView.setShutterBackgroundColor(Color.TRANSPARENT);
            previewView.setBackgroundColor(Color.TRANSPARENT);
            previewView.setFocusable(false);
            root.addView(previewView, new FrameLayout.LayoutParams(1, 1));
        }
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(Math.round(w * d), Math.round(h * d));
        lp.leftMargin = Math.round(x * d) + loc[0] - rootLoc[0];
        lp.topMargin = Math.round(y * d) + loc[1] - rootLoc[1];
        previewView.setLayoutParams(lp);
        previewView.setVisibility(View.VISIBLE);

        if (url.equals(previewUrl) && previewPlayer != null) return;
        releasePreviewPlayer();
        previewUrl = url;
        previewTriedTs = false;
        startPreview(url);
    }

    private void startPreview(String url) {
        previewPlayer = new androidx.media3.exoplayer.ExoPlayer.Builder(this)
                .setMediaSourceFactory(new androidx.media3.exoplayer.source.DefaultMediaSourceFactory(this)
                        .setDataSourceFactory(new androidx.media3.datasource.DefaultHttpDataSource.Factory()
                                .setUserAgent(ProviderProxy.UA)
                                .setAllowCrossProtocolRedirects(true)
                                .setConnectTimeoutMs(10000)
                                .setReadTimeoutMs(15000)))
                .build();
        previewView.setPlayer(previewPlayer);
        androidx.media3.common.MediaItem.Builder item =
                new androidx.media3.common.MediaItem.Builder().setUri(url);
        if (url.contains(".m3u8")) item.setMimeType(androidx.media3.common.MimeTypes.APPLICATION_M3U8);
        previewPlayer.setMediaItem(item.build());
        previewPlayer.addListener(new androidx.media3.common.Player.Listener() {
            @Override
            public void onPlayerError(androidx.media3.common.PlaybackException error) {
                // Try the .ts version once, otherwise just leave the logo showing
                if (!previewTriedTs && url.contains("/live/") && url.contains(".m3u8")) {
                    previewTriedTs = true;
                    String ts = url.replace(".m3u8", ".ts");
                    root.post(() -> {
                        releasePreviewPlayer();
                        if (previewView != null) startPreview(ts);
                    });
                } else {
                    root.post(() -> {
                        releasePreviewPlayer();
                        if (previewView != null) previewView.setVisibility(View.GONE);
                    });
                }
            }
        });
        previewPlayer.setPlayWhenReady(true);
        previewPlayer.prepare();
    }

    private void releasePreviewPlayer() {
        if (previewPlayer != null) {
            previewPlayer.release();
            previewPlayer = null;
        }
        if (previewView != null) previewView.setPlayer(null);
    }

    void stopPreview() {
        releasePreviewPlayer();
        previewUrl = null;
        if (previewView != null) previewView.setVisibility(View.GONE);
    }

    /** JavaScript can call HillNative.play(url) to open the native player. */
    public static class NativeBridge {
        private final MainActivity activity;
        NativeBridge(MainActivity a) { activity = a; }

        @JavascriptInterface
        public void play(String url) {
            String stream = StreamDetector.find(url);
            if (stream != null) activity.handleStream(stream);
        }

        /** Called by the app itself with the exact stream link: always open it. */
        @JavascriptInterface
        public void playDirect(String url) {
            if (url != null && !url.isEmpty()) activity.openPlayer(url);
        }

        /** Live TV: the stream plus the channel list it came from, for channel up/down. */
        @JavascriptInterface
        public void playChannels(String url, String channelsJson, int index) {
            if (url != null && !url.isEmpty()) activity.openPlayer(url, channelsJson, index);
        }

        /** Same, plus the guide address so the player banner can show now and next. */
        @JavascriptInterface
        public void playChannelsGuide(String url, String channelsJson, int index, String epgBase) {
            if (url != null && !url.isEmpty()) activity.openPlayer(url, channelsJson, index, epgBase);
        }

        /** Small live preview at a spot on the page (CSS pixels from the top-left of the page). */
        @JavascriptInterface
        public void preview(String url, float x, float y, float w, float h) {
            activity.runOnUiThread(() -> activity.showPreview(url, x, y, w, h));
        }

        @JavascriptInterface
        public void previewStop() {
            activity.runOnUiThread(activity::stopPreview);
        }

        @JavascriptInterface
        public String version() { return BuildConfig.VERSION_NAME; }

        /** Fire TV or another Android TV box? (help answers differ) */
        @JavascriptInterface
        public boolean isFireTV() { return "Amazon".equalsIgnoreCase(Build.MANUFACTURER); }

        /** Open a help video in the YouTube app at that video. */
        @JavascriptInterface
        public boolean openUrl(String url) { return activity.openVideo(url); }

        /** Programme reminders (a minute before start). */
        @JavascriptInterface
        public void remind(String id, String at, String title, String text, String url) {
            try { Reminders.set(activity, id, Long.parseLong(at), title, text, url); } catch (Exception ignored) { }
        }

        @JavascriptInterface
        public void cancelRemind(String id) { Reminders.cancel(activity, id); }

        @JavascriptInterface
        public String reminders() { return Reminders.all(activity).toString(); }

        /** Multiview: JSON [{name,url}] for 2 to 4 channels. */
        @JavascriptInterface
        public void multiview(String json) {
            activity.runOnUiThread(() -> {
                try {
                    activity.stopPreview();
                    Intent i = new Intent(activity, MultiActivity.class);
                    i.putExtra(MultiActivity.EXTRA_LIST, json);
                    activity.startActivity(i);
                } catch (Exception ignored) { }
            });
        }

        /** Google TV / Android TV home screen row of favourite channels. */
        @JavascriptInterface
        public boolean homeRowSupported() { return TvRow.supported(activity); }

        @JavascriptInterface
        public void setHomeRow(String json) { new Thread(() -> TvRow.update(activity, json)).start(); }

        /** Voice search: true if the box has speech recognition (the answer comes back in __hmVoice). */
        @JavascriptInterface
        public boolean voiceSearch() {
            final boolean[] ok = { false };
            java.util.concurrent.CountDownLatch l = new java.util.concurrent.CountDownLatch(1);
            activity.runOnUiThread(() -> { ok[0] = activity.startVoice(); l.countDown(); });
            try { l.await(2, java.util.concurrent.TimeUnit.SECONDS); } catch (InterruptedException ignored) { }
            return ok[0];
        }

        @JavascriptInterface
        public boolean hasVoice() {
            return new Intent(android.speech.RecognizerIntent.ACTION_RECOGNIZE_SPEECH).resolveActivity(activity.getPackageManager()) != null;
        }

        /** Help > Test my connection: downloads for up to 8 seconds and reports Mbps to __hmSpeed. */
        @JavascriptInterface
        public void speedTest() {
            new Thread(() -> {
                String js;
                try {
                    java.net.HttpURLConnection c = (java.net.HttpURLConnection) new java.net.URL("https://speed.cloudflare.com/__down?bytes=50000000").openConnection();
                    c.setConnectTimeout(10000); c.setReadTimeout(10000);
                    java.io.InputStream in = c.getInputStream();
                    byte[] b = new byte[65536];
                    long total = 0, t0 = System.nanoTime(), started = 0;
                    int k;
                    while ((k = in.read(b)) > 0) {
                        total += k;
                        if (started == 0 && total > 256 * 1024) { started = System.nanoTime(); total = 0; }
                        if (started > 0 && System.nanoTime() - started > 8_000_000_000L) break;
                        if (System.nanoTime() - t0 > 15_000_000_000L) break;
                    }
                    in.close(); c.disconnect();
                    double secs = started > 0 ? (System.nanoTime() - started) / 1e9 : 0;
                    double mbps = secs > 0.5 ? total * 8 / secs / 1e6 : 0;
                    js = "window.__hmSpeed && window.__hmSpeed(" + String.format(java.util.Locale.US, "%.2f", mbps) + ")";
                } catch (Exception e) {
                    js = "window.__hmSpeed && window.__hmSpeed(0, 'The test could not run. Check the box is online.')";
                }
                final String run = js;
                activity.runOnUiThread(() -> activity.runJs(run));
            }).start();
        }

        /** For "Send a problem report": the box and the last player error. */
        @JavascriptInterface
        public String deviceInfo() {
            try {
                org.json.JSONObject o = new org.json.JSONObject();
                o.put("maker", Build.MANUFACTURER);
                o.put("model", Build.MODEL);
                o.put("android", Build.VERSION.RELEASE + " (API " + Build.VERSION.SDK_INT + ")");
                o.put("app", BuildConfig.VERSION_NAME + " (build " + BuildConfig.VERSION_CODE + ")");
                android.content.SharedPreferences d = activity.getSharedPreferences("diag", MODE_PRIVATE);
                o.put("lastPlayerError", d.getString("lastError", ""));
                o.put("lastPlayerErrorAt", d.getLong("lastErrorAt", 0));
                android.app.ActivityManager.MemoryInfo mi = new android.app.ActivityManager.MemoryInfo();
                ((android.app.ActivityManager) activity.getSystemService(ACTIVITY_SERVICE)).getMemoryInfo(mi);
                o.put("memoryMB", mi.totalMem / 1048576);
                o.put("freeMemoryMB", mi.availMem / 1048576);
                return o.toString();
            } catch (Exception e) { return "{}"; }
        }

        /** Settings > Playback > Subtitles on by default (the player reads the same setting). */
        @JavascriptInterface
        public boolean subtitlesOn() { return activity.getSharedPreferences("player", MODE_PRIVATE).getBoolean("subs_on", false); }

        @JavascriptInterface
        public void setSubtitles(boolean on) { activity.getSharedPreferences("player", MODE_PRIVATE).edit().putBoolean("subs_on", on).apply(); }

        /** Settings > Check for updates. */
        @JavascriptInterface
        public void checkUpdate() { activity.runOnUiThread(() -> Updater.check(activity, true)); }
    }

    void runJs(String js) { if (web != null) web.evaluateJavascript(js, null); }

    /** Lights up the Update button in the app's top bar. */
    void notifyUpdate(String v) {
        if (web == null) return;
        String safe = v == null ? "" : v.replaceAll("[^0-9A-Za-z. ]", "");
        web.evaluateJavascript("window.__hmUpdate && window.__hmUpdate('" + safe + "')", null);
    }

    /** Fire TV YouTube only takes a video when sent straight to its main activity; Android TV differs. */
    boolean openVideo(String url) {
        if (url == null) return false;
        String id = null;
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("(?:v=|youtu\\.be/|/shorts/|/embed/)([A-Za-z0-9_-]{11})").matcher(url);
        if (m.find()) id = m.group(1);
        if (id != null) {
            String watch = "https://www.youtube.com/watch?v=" + id;
            int fresh = Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK;
            if (tryStart(new Intent(Intent.ACTION_VIEW, android.net.Uri.parse(watch)).setClassName("com.amazon.firetv.youtube", "dev.cobalt.app.MainActivity").addFlags(fresh))) return true;
            if (tryStart(new Intent(Intent.ACTION_VIEW, android.net.Uri.parse(watch)).setPackage("com.amazon.firetv.youtube").addFlags(fresh))) return true;
            if (tryStart(new Intent(Intent.ACTION_VIEW, android.net.Uri.parse(watch)).setPackage("com.amazon.firetv.youtube.tv").addFlags(fresh))) return true;
            if (tryStart(new Intent(Intent.ACTION_VIEW, android.net.Uri.parse(watch)).setPackage("com.google.android.youtube.tv").addFlags(fresh))) return true;
            if (tryStart(new Intent(Intent.ACTION_VIEW, android.net.Uri.parse("vnd.youtube:" + id)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))) return true;
            url = watch;
        }
        return tryStart(new Intent(Intent.ACTION_VIEW, android.net.Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
    }

    private boolean tryStart(Intent i) {
        try {
            if (i.getComponent() == null && i.getPackage() != null && i.resolveActivity(getPackageManager()) == null) return false;
            startActivity(i);
            return true;
        } catch (Exception e) { return false; }
    }

    private void injectNav() {
        if (navScript != null) web.evaluateJavascript(navScript, null);
    }

    private void showOffline() {
        mainFrameFailed = true;
        spinner.setVisibility(View.GONE);
        web.setVisibility(View.INVISIBLE);
        offlineView.setVisibility(View.VISIBLE);
        offlineView.findViewWithTag("retry").requestFocus();
    }

    private LinearLayout buildOfflineView() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER);
        box.setBackgroundColor(Color.parseColor("#0B0F17"));
        box.setVisibility(View.GONE);

        TextView title = new TextView(this);
        title.setText(R.string.offline_title);
        title.setTextColor(Color.WHITE);
        title.setTextSize(32);
        title.setGravity(Gravity.CENTER);
        box.addView(title);

        TextView body = new TextView(this);
        body.setText(R.string.offline_body);
        body.setTextColor(Color.parseColor("#9AA4B2"));
        body.setTextSize(20);
        body.setGravity(Gravity.CENTER);
        body.setPadding(0, 24, 0, 40);
        box.addView(body);

        Button retry = new Button(this);
        retry.setTag("retry");
        retry.setText(R.string.retry);
        retry.setTextSize(20);
        retry.setFocusable(true);
        retry.setOnClickListener(v -> loadHome());
        box.addView(retry);
        return box;
    }

    private void exitFullscreen() {
        if (customView == null) return;
        fullscreenHolder.removeView(customView);
        fullscreenHolder.setVisibility(View.GONE);
        customView = null;
        if (customViewCallback != null) customViewCallback.onCustomViewHidden();
        customViewCallback = null;
        web.setVisibility(View.VISIBLE);
        web.requestFocus();
        hideSystemUi();
    }

    // ---------- Remote control ----------

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        // Hold OK for about half a second = add / remove favourite (like TiviMate). A short press works as normal.
        int kc = event.getKeyCode();
        if ((kc == KeyEvent.KEYCODE_DPAD_CENTER || kc == KeyEvent.KEYCODE_ENTER) && web != null && web.getVisibility() == View.VISIBLE) {
            if (event.getAction() == KeyEvent.ACTION_DOWN) {
                if (event.getRepeatCount() == 0) { okDown = event; okHeld = false; return true; }
                if (!okHeld && event.getRepeatCount() >= 3) {
                    okHeld = true;
                    web.evaluateJavascript("window.__hmFav && window.__hmFav()", null);
                }
                return true;
            }
            if (event.getAction() == KeyEvent.ACTION_UP) {
                if (okHeld) { okHeld = false; okDown = null; return true; }
                if (okDown != null) {
                    KeyEvent down = okDown;
                    okDown = null;
                    super.dispatchKeyEvent(down);
                    return super.dispatchKeyEvent(event);
                }
            }
        }
        if (event.getAction() == KeyEvent.ACTION_DOWN) {
            String media = null;
            switch (event.getKeyCode()) {
                case KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE: media = "playpause"; break;
                case KeyEvent.KEYCODE_MEDIA_PLAY:       media = "play"; break;
                case KeyEvent.KEYCODE_MEDIA_PAUSE:      media = "pause"; break;
                case KeyEvent.KEYCODE_MEDIA_FAST_FORWARD: media = "ff"; break;
                case KeyEvent.KEYCODE_MEDIA_REWIND:     media = "rw"; break;
            }
            if (event.getKeyCode() == KeyEvent.KEYCODE_SEARCH) {
                web.evaluateJavascript("window.__hmVoiceKey && window.__hmVoiceKey()", null);
                return true;
            }
            if (event.getKeyCode() == KeyEvent.KEYCODE_MENU) {
                web.evaluateJavascript("window.__hmFav && window.__hmFav()", null);
                return true;
            }
            if (media != null) {
                web.evaluateJavascript("window.__hmMedia && window.__hmMedia('" + media + "')", null);
                return true;
            }
        }
        return super.dispatchKeyEvent(event);
    }

    @Override
    public void onBackPressed() {
        if (offlineView.getVisibility() == View.VISIBLE) { finish(); return; }
        if (customView != null) { exitFullscreen(); return; }

        // Give the web app first chance (close player / modal), then browser history, then exit.
        web.evaluateJavascript("window.__hmBack ? window.__hmBack() : false", value -> {
            if ("true".equals(value)) return;
            if (web.canGoBack()) { web.goBack(); return; }
            long now = System.currentTimeMillis();
            if (now - lastBackPress < 2000) {
                finish();
            } else {
                lastBackPress = now;
                Toast.makeText(this, R.string.exit_hint, Toast.LENGTH_SHORT).show();
            }
        });
    }

    // ---------- Lifecycle ----------

    @Override
    protected void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
        web.saveState(outState);
    }

    @Override
    protected void onPause() {
        super.onPause();
        stopPreview();
        web.onPause();   // stops audio when you press Home
    }

    @Override
    protected void onResume() {
        super.onResume();
        Reminders.top = new java.lang.ref.WeakReference<>(this);
        if (playerOpen) {
            // Back from the native player: close the app's own player screen too.
            playerOpen = false;
            lastStreamAt = System.currentTimeMillis();
            web.evaluateJavascript("window.__hmBack && window.__hmBack()", null);
        }
        web.onResume();
        web.evaluateJavascript("window.__hmPreviewRefresh && window.__hmPreviewRefresh()", null);
        hideSystemUi();
    }

    @Override
    protected void onDestroy() {
        stopPreview();
        if (web != null) {
            web.stopLoading();
            web.destroy();
        }
        super.onDestroy();
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) hideSystemUi();
    }

    // ---------- Helpers ----------

    private void hideSystemUi() {
        getWindow().getDecorView().setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                        | View.SYSTEM_UI_FLAG_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                        | View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                        | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                        | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN);
    }

    @SuppressWarnings("deprecation")
    private boolean isOnline() {
        ConnectivityManager cm = (ConnectivityManager) getSystemService(Context.CONNECTIVITY_SERVICE);
        if (cm == null) return true;
        NetworkInfo ni = cm.getActiveNetworkInfo();
        return ni != null && ni.isConnected();
    }

    private String loadAsset(String name) {
        try (InputStream in = getAssets().open(name)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            return out.toString("UTF-8");
        } catch (Exception e) {
            return null;
        }
    }
}
