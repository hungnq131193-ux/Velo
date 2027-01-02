package com.velo.browser;

import android.app.Activity;
import android.app.Dialog;
import android.app.PendingIntent;
import android.app.PictureInPictureParams;
import android.app.RemoteAction;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Rect;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Icon;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.TextUtils;
import android.util.Rational;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.webkit.JavascriptInterface;
import android.webkit.ValueCallback;
import android.webkit.WebResourceRequest;
import android.webkit.WebView;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;

/**
 * Capability-token guarded {@code __veloBridge} controller + True Video-Only Picture-in-Picture
 * manager with live {@code sourceRectHint}, ancestor-chain DOM isolation, and OS PiP media controls.
 */
public final class VeloVideoBridge {

    private static final String TAG = "VeloVideoBridge";
    public static final String BRIDGE_NAME = "__veloBridge";

    public static final String ACTION_PIP_PLAY_PAUSE = "ACTION_VELO_PIP_PLAY_PAUSE";
    public static final String ACTION_PIP_REWIND = "ACTION_VELO_PIP_REWIND";
    public static final String ACTION_PIP_FORWARD = "ACTION_VELO_PIP_FORWARD";

    public interface VideoUiCallback {
        void onVideoAvailableChanged(WebView webView, boolean available);
        void onPipBarsHiddenChanged(boolean hiddenForPip);
        /** A video in this tab started or stopped playing (the screen stays on while one plays). */
        void onVideoPlayingChanged(WebView webView, boolean playing);
        /** 1.2.1: Audible sound (<audio>, <video>, iframe, or WebAudio) started or stopped on this tab. */
        void onAudioActiveChanged(WebView webView, boolean audiblePlaying);
        boolean isIncognito();
        boolean isVideoFullscreen();

        /**
         * True while an inline video is shown in PiP by cropping/scaling the untouched WebView
         * (no page resize, no DOM change) instead of isolating the video with injected CSS.
         */
        boolean isPipCropMode();
    }

    static final class TabMediaState {
        volatile String bridgeToken = JsBridgeGuard.newSessionToken();
        volatile String originKey = "";
        volatile String normPageKey = "";
        volatile long lastTouchUptimeMs = 0L;
        /** 1.2.9: last tap on the video / player (or the tap that started playback). */
        volatile long lastVideoTapUptimeMs = 0L;
        volatile boolean playing = false;
        /** 1.2.0: last time the video was seen playing, and whether the user paused it from PiP. */
        volatile long lastPlayingAt = 0L;
        volatile boolean userPausedInPip = false;
        /** (1.1.6) Last media-session report said the playing element is muted (autoplay preview). */
        volatile boolean mediaMuted = false;
        /** (1.4.1) A video the user is watching plays in the page (see VeloVideoScriptBuilder.PIP_READY_JS). */
        volatile boolean pipReady = false;
        volatile boolean hasVideo = false;
        /** (1.4.1) While set, gets every touch of the page first (the element picker). */
        volatile View.OnTouchListener touchGate = null;
        volatile boolean hasAudio = false;
        volatile boolean audibleAudioPlaying = false;
        volatile boolean pipTransitionActive = false;
        volatile boolean jsSeekClaimed = false;
        volatile String domSrc = "";
        volatile String tabSniffedUrl = "";
        volatile int tabSniffedPrio = 0;
        volatile String pageUrl = "";
        volatile String title = "";
        volatile int videoW = 16;
        volatile int videoH = 9;
        volatile Rect lastScreenRect = null;
        volatile Rect lastIframeScreenRect = null;
        /** Screen rect of the cropped video area handed to the system as the PiP source-rect hint. */
        volatile Rect pipCropScreenRect = null;
        /** Media URL -> the Referer it was requested with (embedded players often need their own frame URL). */
        final Map<String, String> mediaReferers = Collections.synchronizedMap(
                new java.util.LinkedHashMap<String, String>(16, 0.75f, true) {
                    @Override
                    protected boolean removeEldestEntry(Map.Entry<String, String> e) {
                        return size() > 48;
                    }
                });
        /** (1.1.8) Every media stream seen on this page (newest last), offered as a choice when downloading. */
        final Map<String, Integer> candidates = Collections.synchronizedMap(
                new java.util.LinkedHashMap<String, Integer>(16, 0.75f, false) {
                    @Override
                    protected boolean removeEldestEntry(Map.Entry<String, Integer> e) {
                        return size() > 12;
                    }
                });
        /** (1.3.9) Files of Facebook/Instagram videos by path, newest last: picture and sound often come apart. */
        final Map<String, String> metaSeen = Collections.synchronizedMap(
                new java.util.LinkedHashMap<String, String>(32, 0.75f, true) {
                    @Override
                    protected boolean removeEldestEntry(Map.Entry<String, String> e) {
                        return size() > 80;
                    }
                });
        final VideoUiCallback callback;

        TabMediaState(VideoUiCallback callback) {
            this.callback = callback;
        }
    }

    private static final VeloVideoSniffer SNIFFER = new VeloVideoSniffer();
    private static final Map<WebView, TabMediaState> STATES =
            Collections.synchronizedMap(new WeakHashMap<WebView, TabMediaState>());
    private static volatile Handler mainHandler;

    private static Handler mainHandler() {
        Handler h = mainHandler;
        if (h == null) {
            h = new Handler(Looper.getMainLooper());
            mainHandler = h;
        }
        return h;
    }

    private VeloVideoBridge() {
    }

    /** Uptime of the last finger down/up on this WebView (0 = never); used to require a real gesture. */
    public static long lastTouchUptime(WebView webView) {
        TabMediaState st = webView != null ? STATES.get(webView) : null;
        return st != null ? st.lastTouchUptimeMs : 0L;
    }

    /** Shifts cached iframe screen bounds immediately on scroll so stale pre-scroll rects never steal horizontal swipes. */
    public static void onWebViewScrolled(WebView webView, int dx, int dy) {
        if (webView == null || (dx == 0 && dy == 0)) {
            return;
        }
        TabMediaState st = STATES.get(webView);
        if (st != null && st.lastIframeScreenRect != null) {
            st.lastIframeScreenRect.offset(-dx, -dy);
        }
    }

    public static void attachToWebView(final WebView webView, VideoUiCallback callback) {
        if (webView == null) {
            return;
        }
        TabMediaState existing = STATES.get(webView);
        if (existing != null) {
            return;
        }
        final TabMediaState state = new TabMediaState(callback);
        STATES.put(webView, state);

        webView.setOnTouchListener(new View.OnTouchListener() {
            private boolean iframeCand = false;
            private boolean iframeSeekActive = false;
            private float downRawX = 0f;
            private float downRawY = 0f;
            private float iframeWidthPx = 360f;
            private int pendingSteps = 0;

            @Override
            public boolean onTouch(View v, MotionEvent event) {
                if (event == null) {
                    return false;
                }
                View.OnTouchListener gate = state.touchGate;
                if (gate != null) {
                    return gate.onTouch(v, event);
                }
                int a = event.getActionMasked();
                if (a == MotionEvent.ACTION_DOWN || a == MotionEvent.ACTION_UP) {
                    state.lastTouchUptimeMs = SystemClock.uptimeMillis();
                    // 1.2.9: also on DOWN: pop-under scripts open their window at touchstart, before the finger lifts
                    if (isOnPlayer(state, event.getRawX(), event.getRawY(),
                            VeloTheme.dp(v.getContext(), 24))) {
                        state.lastVideoTapUptimeMs = state.lastTouchUptimeMs;
                    }
                }
                Context ctx = v.getContext();
                int slopX = VeloTheme.dp(ctx, 22);
                int slopY = VeloTheme.dp(ctx, 14);

                if (a == MotionEvent.ACTION_DOWN) {
                    iframeSeekActive = false;
                    pendingSteps = 0;
                    downRawX = event.getRawX();
                    downRawY = event.getRawY();
                    Rect ifr = state.lastIframeScreenRect;
                    if (ifr != null && ifr.width() >= VeloTheme.dp(ctx, 160)
                            && ifr.height() >= VeloTheme.dp(ctx, 90)) {
                        int padSide = VeloTheme.dp(ctx, 12);
                        int padTop = VeloTheme.dp(ctx, 8);
                        int padBot = VeloTheme.dp(ctx, 38);
                        int rx = Math.round(downRawX);
                        int ry = Math.round(downRawY);
                        iframeCand = rx >= ifr.left + padSide && rx <= ifr.right - padSide
                                && ry >= ifr.top + padTop && ry <= ifr.bottom - padBot;
                        iframeWidthPx = Math.max((float) VeloTheme.dp(ctx, 180), (float) ifr.width());
                    } else {
                        iframeCand = false;
                    }
                    return false;
                }
                if (a == MotionEvent.ACTION_POINTER_DOWN) {
                    iframeCand = false;
                    if (iframeSeekActive) {
                        iframeSeekActive = false;
                        hideNativeSeekHud(ctx, 100L);
                    }
                    return false;
                }
                if (a == MotionEvent.ACTION_MOVE) {
                    if (!iframeCand || state.jsSeekClaimed) {
                        iframeCand = false;
                        return false;
                    }
                    float dx = event.getRawX() - downRawX;
                    float dy = event.getRawY() - downRawY;
                    if (!iframeSeekActive) {
                        if (Math.abs(dy) > slopY && Math.abs(dy) > Math.abs(dx)) {
                            iframeCand = false;
                            return false;
                        }
                        if (Math.abs(dx) > slopX && Math.abs(dx) > Math.abs(dy) * 1.35f) {
                            iframeSeekActive = true;
                            if (v.getParent() != null) {
                                v.getParent().requestDisallowInterceptTouchEvent(true);
                            }
                            MotionEvent cancelEv = MotionEvent.obtain(event);
                            cancelEv.setAction(MotionEvent.ACTION_CANCEL);
                            webView.onTouchEvent(cancelEv);
                            cancelEv.recycle();
                        } else {
                            return false;
                        }
                    }
                    int steps = Math.max(-24, Math.min(24, Math.round((dx / iframeWidthPx) * 12f)));
                    pendingSteps = steps;
                    int sec = steps * 5;
                    showNativeSeekHud(ctx, (sec >= 0 ? "Tua +" : "Tua ") + sec + "s");
                    return true;
                }
                if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL) {
                    if (iframeSeekActive) {
                        int commitSteps = (a == MotionEvent.ACTION_UP) ? pendingSteps : 0;
                        iframeSeekActive = false;
                        iframeCand = false;
                        pendingSteps = 0;
                        hideNativeSeekHud(ctx, 500L);
                        if (commitSteps != 0) {
                            dispatchIframeSeekKeys(webView, commitSteps);
                        }
                        return true;
                    }
                    iframeCand = false;
                }
                return false;
            }
        });
        webView.addJavascriptInterface(new JsApi(webView, state), BRIDGE_NAME);
    }

    /** (1.4.1) Touches of this page go to {@code gate} instead of the page; null = back to normal. */
    static void setTouchGate(WebView webView, View.OnTouchListener gate) {
        TabMediaState st = webView != null ? STATES.get(webView) : null;
        if (st != null) {
            st.touchGate = gate;
        }
    }

    public static void onMainFrameNavigation(WebView webView, String newUrl) {
        if (newUrl == null || newUrl.startsWith("about:")) {
            VeloMediaService.clearFor(webView); // going Home / blank: controls go away now
        } else {
            VeloMediaService.onSessionNavigated(webView);
        }
        if (webView == null) {
            return;
        }
        TabMediaState st = STATES.get(webView);
        if (st == null) {
            return;
        }
        if (newUrl != null && !newUrl.startsWith("javascript:")) {
            st.pipReady = false; // a page that only changed its address says so again within a second
            String nextOrigin = UrlClassifier.extractNormalizedOrigin(newUrl);
            String nextNormPage = VeloVideoSniffer.normalizePageKey(newUrl);
            boolean sameCleanedPage = !st.normPageKey.isEmpty() && st.normPageKey.equals(nextNormPage);
            if (st.originKey.isEmpty() || !st.originKey.equals(nextOrigin)) {
                st.bridgeToken = JsBridgeGuard.newSessionToken();
                st.originKey = nextOrigin;
            }
            st.pageUrl = newUrl;
            st.normPageKey = nextNormPage;
            if (!sameCleanedPage) {
                FullscreenVideoLayer.cancelKeepPlayingAfterExit(webView);
                boolean ytVideo = VeloYoutubeExtractor.isYoutubeUrl(newUrl);
                setPlaying(webView, st, false);
                st.mediaMuted = false;
                st.hasVideo = ytVideo;
                st.hasAudio = false;
                st.audibleAudioPlaying = false;
                st.pipTransitionActive = false;
                st.jsSeekClaimed = false;
                st.domSrc = "";
                st.tabSniffedUrl = "";
                st.tabSniffedPrio = 0;
                st.lastScreenRect = null;
                st.lastIframeScreenRect = null;
                st.mediaReferers.clear();
                st.candidates.clear();
                if (!VeloMetaMedia.isPage(newUrl)) {
                    st.metaSeen.clear(); // a feed changes its address while the next videos are already loaded
                }
                if (st.callback != null) {
                    st.callback.onVideoAvailableChanged(webView, ytVideo);
                    st.callback.onAudioActiveChanged(webView, false);
                }
            }
        }
    }

    public static String buildInjectedScriptForWebView(Context ctx, WebView webView) {
        if (ctx == null || webView == null) {
            return "";
        }
        TabMediaState st = STATES.get(webView);
        String token = st != null ? st.bridgeToken : JsBridgeGuard.newSessionToken();
        boolean barOn = VeloConfig.isVideoBarEnabled(ctx);
        boolean bgOn = VeloConfig.isBgPlayEnabled(ctx);
        String shieldJs = ShieldsScriptlets.getPageScriptlet(ctx);
        String key = token + '|' + barOn + '|' + bgOn + '|' + shieldJs.hashCode() + '|' + shieldJs.length();
        synchronized (CONTENT_SCRIPT_LOCK) {
            if (!key.equals(contentScriptKey)) {
                contentScript = VeloVideoScriptBuilder.buildContentScript(token, barOn, bgOn, shieldJs);
                contentScriptKey = key;
            }
            return contentScript;
        }
    }

    /** The ~40 KB content script only changes with the tab token / settings: build it once per change. */
    private static final Object CONTENT_SCRIPT_LOCK = new Object();
    private static String contentScriptKey;
    private static String contentScript;

    /** Sub-frame script (embedded players), registered once per WebView as a document-start script. */
    public static String buildFrameScript(Context ctx) {
        if (ctx == null) {
            return "";
        }
        return VeloVideoScriptBuilder.buildFrameScript(VeloConfig.isVideoBarEnabled(ctx), VeloConfig.isBgPlayEnabled(ctx));
    }

    private static String refererFor(TabMediaState st, String mediaUrl, String pageUrl) {
        if (st != null && !TextUtils.isEmpty(mediaUrl)) {
            String r = st.mediaReferers.get(mediaUrl);
            if (!TextUtils.isEmpty(r)) {
                return r;
            }
        }
        return pageUrl;
    }

    static void noteCandidate(TabMediaState st, String url, int prio) {
        if (st == null || TextUtils.isEmpty(url) || !(url.startsWith("http://") || url.startsWith("https://"))) {
            return;
        }
        synchronized (st.candidates) {
            Integer old = st.candidates.remove(url);
            st.candidates.put(url, Math.max(prio, old != null ? old : 0));
        }
    }

    /**
     * (1.1.8) Downloads the page's video: with several streams seen (an advert clip and the film, two
     * qualities…) the user picks one instead of Velo guessing; DASH manifests are explained, not saved.
     */
    static void downloadChoosing(final Context ctx, final TabMediaState st, final String preferred,
                                 final String pageUrl, final String ua, final String title, final boolean inc,
                                 final double playingSeconds) {
        List<String> urls = new ArrayList<String>();
        List<Integer> prios = new ArrayList<Integer>();
        if (st != null) {
            synchronized (st.candidates) {
                for (Map.Entry<String, Integer> e : st.candidates.entrySet()) {
                    urls.add(e.getKey());
                    prios.add(e.getValue());
                }
            }
        }
        final List<String> ordered = VeloVideoSniffer.orderCandidates(urls, prios, preferred);
        if (ordered.isEmpty()) {
            Toast.makeText(ctx, "Chưa thấy luồng video để tải: bấm phát video vài giây rồi thử lại "
                    + "(video có DRM như Netflix thì không tải được)", Toast.LENGTH_LONG).show();
            return;
        }
        if (ordered.size() == 1 || !(ctx instanceof Activity)) {
            String u = ordered.get(0);
            VeloCinemaPlayerActivity.triggerDownload(ctx, u, refererFor(st, u, pageUrl), ua, title, inc);
            return;
        }
        Toast.makeText(ctx, "Đang xem kích thước các video trên trang…", Toast.LENGTH_SHORT).show();
        VeloExecutors.startLong("VeloProbeAll", new Runnable() {
            @Override
            public void run() {
                final List<VeloMediaProbe.Info> found = VeloMediaProbe.sort(VeloMediaProbe.look(ordered,
                        new VeloMediaProbe.Referer() {
                            @Override
                            public String of(String url) {
                                return refererFor(st, url, pageUrl);
                            }
                        }, ua, inc), preferred, playingSeconds);
                mainHandler().post(new Runnable() {
                    @Override
                    public void run() {
                        offerChoices((Activity) ctx, st, found, pageUrl, ua, title, inc);
                    }
                });
            }
        });
    }

    private static void offerChoices(final Activity act, final TabMediaState st, final List<VeloMediaProbe.Info> found,
                                     final String pageUrl, final String ua, final String title, final boolean inc) {
        if (act.isFinishing() || act.isDestroyed()) {
            return;
        }
        if (found.size() == 1) {
            String u = found.get(0).url;
            VeloCinemaPlayerActivity.triggerDownload(act, u, refererFor(st, u, pageUrl), ua, title, inc);
            return;
        }
        String[] labels = new String[found.size()];
        for (int i = 0; i < labels.length; i++) {
            labels[i] = VeloMediaProbe.label(found.get(i));
        }
        new android.app.AlertDialog.Builder(act, VeloTheme.dialogTheme(act))
                .setTitle("Chọn video để tải")
                .setItems(labels, new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface d, int which) {
                        String u = found.get(which).url;
                        VeloCinemaPlayerActivity.triggerDownload(act, u, refererFor(st, u, pageUrl), ua, title, inc);
                    }
                })
                .setNegativeButton("Hủy", null)
                .show();
    }

    public static boolean isKnownHlsStream(String url) {
        return SNIFFER.isKnownHlsUrl(url);
    }

    public static void onResourceRequest(final WebView webView, WebResourceRequest req, String pageUrl) {
        if (req == null || req.getUrl() == null) {
            return;
        }
        String resourceUrl = req.getUrl().toString();
        if (VeloMetaMedia.isMediaUrl(resourceUrl) && noteMeta(webView, resourceUrl)) {
            return;
        }
        if (VeloVideoSniffer.canSkipHeaderRead(resourceUrl)) {
            return;
        }
        String secFetchDest = null;
        String accept = null;
        String referer = null;
        Map<String, String> hdrs = req.getRequestHeaders();
        if (hdrs != null && !hdrs.isEmpty()) {
            for (Map.Entry<String, String> e : hdrs.entrySet()) {
                String k = e.getKey();
                if ("Sec-Fetch-Dest".equalsIgnoreCase(k)) {
                    secFetchDest = e.getValue();
                } else if ("Accept".equalsIgnoreCase(k)) {
                    accept = e.getValue();
                } else if ("Referer".equalsIgnoreCase(k)) {
                    referer = e.getValue();
                }
            }
        }
        recordSniffedResource(webView, resourceUrl, pageUrl, secFetchDest, accept, referer);
    }

    public static void onResourceRequest(final WebView webView, String resourceUrl, String pageUrl) {
        recordSniffedResource(webView, resourceUrl, pageUrl, null, null, null);
    }

    /** True when the file is only picture or only sound: no download choice of its own. */
    private static boolean noteMeta(final WebView webView, String url) {
        VeloMetaMedia.Item it = VeloMetaMedia.read(url);
        final TabMediaState st = it != null && webView != null ? STATES.get(webView) : null;
        if (st == null) {
            return false;
        }
        int q = it.url.indexOf('?');
        st.metaSeen.put(q > 0 ? it.url.substring(0, q) : it.url, it.url);
        if (!it.isWhole()) {
            announceVideo(webView, st);
        }
        return !it.isWhole();
    }

    private static void announceVideo(final WebView webView, final TabMediaState st) {
        if (st.hasVideo) {
            return;
        }
        st.hasVideo = true;
        mainHandler().post(new Runnable() {
            @Override
            public void run() {
                if (st.callback != null) {
                    st.callback.onVideoAvailableChanged(webView, true);
                }
            }
        });
    }

    private static void recordSniffedResource(final WebView webView, String resourceUrl, String pageUrl,
                                              String secFetchDest, String accept, String referer) {
        if (resourceUrl == null) {
            return;
        }
        int prio = SNIFFER.onResourceRequest(resourceUrl, pageUrl, secFetchDest, accept);
        if (prio <= 0) {
            return;
        }
        if (webView != null) {
            final TabMediaState st = STATES.get(webView);
            if (st != null) {
                if (!TextUtils.isEmpty(referer)) {
                    st.mediaReferers.put(resourceUrl, referer);
                }
                noteCandidate(st, resourceUrl, prio);
                if (TextUtils.isEmpty(st.tabSniffedUrl) || prio >= st.tabSniffedPrio) {
                    st.tabSniffedUrl = resourceUrl;
                    st.tabSniffedPrio = prio;
                }
                announceVideo(webView, st);
            }
        }
    }

    /** (1.1.9) Download button of the fullscreen player: a direct user action, same flow as the video bar. */
    static void downloadFromPlayer(WebView wv) {
        if (wv == null) {
            return;
        }
        Context ctx = wv.getContext();
        if (ctx == null) {
            return;
        }
        TabMediaState st = STATES.get(wv);
        String pageUrl = wv.getUrl();
        String title = wv.getTitle();
        boolean inc = st != null && st.callback != null && st.callback.isIncognito();
        String ua = wv.getSettings().getUserAgentString();
        downloadLive(ctx, wv, st, pageUrl, ua, title, inc, "");
    }

    private static String resolveTabVideoStream(TabMediaState st, String pageUrl, String domSrc) {
        String resolved = SNIFFER.resolveBestUrl(pageUrl, domSrc);
        if (TextUtils.isEmpty(resolved) && st != null) {
            resolved = SNIFFER.resolveBestUrl(st.pageUrl, !TextUtils.isEmpty(domSrc) ? domSrc : st.domSrc);
        }
        if (TextUtils.isEmpty(resolved) && st != null && !TextUtils.isEmpty(st.tabSniffedUrl)) {
            resolved = st.tabSniffedUrl;
        }
        return resolved;
    }

    /**
     * (1.3.9) Every download button ends here. The page is asked at this moment which video is on screen: the last
     * address noted while loading is often the next reel or an advert. {@code asked}: the address an embedded
     * player sent along with the press, "" from a button of the app or of the page itself.
     */
    private static void downloadLive(final Context ctx, final WebView wv, final TabMediaState st,
                                     final String pageUrl, final String ua, final String title,
                                     final boolean incognito, final String asked) {
        if (ctx == null || wv == null) {
            return;
        }
        if (VeloYoutubeExtractor.isYoutubeUrl(pageUrl)) {
            VeloYoutubeExtractor.promptAndDownload(ctx, pageUrl, title, incognito, wv);
            return;
        }
        wv.evaluateJavascript("(window.__veloNowPlaying?window.__veloNowPlaying():'')", new ValueCallback<String>() {
            @Override
            public void onReceiveValue(String raw) {
                Object o = null;
                try {
                    o = MiniJson.parse(MiniJson.str(MiniJson.parse(raw)));
                } catch (RuntimeException e) {
                    VeloLog.w(TAG, "page did not answer", e);
                }
                String src = text(MiniJson.get(o, "s"));
                double seconds = decimal(MiniJson.get(o, "d"));
                if (VeloMetaMedia.isPage(pageUrl) && st != null
                        && downloadMeta(ctx, st, o, src, seconds, pageUrl, ua, title, incognito)) {
                    return;
                }
                for (String size : texts(MiniJson.get(o, "q"))) {
                    noteCandidate(st, size, 2);
                }
                boolean blob = decimal(MiniJson.get(o, "b")) > 0;
                String preferred = VeloVideoSniffer.isDirectHttpMediaUrl(asked) ? asked
                        : !src.isEmpty() ? src : blob ? null : resolveTabVideoStream(st, pageUrl, "");
                downloadChoosing(ctx, st, preferred, pageUrl, ua, title, incognito, seconds);
            }
        });
    }

    private static String text(Object o) {
        return o instanceof String ? (String) o : "";
    }

    private static double decimal(Object o) {
        return o instanceof Number ? ((Number) o).doubleValue() : 0;
    }

    private static List<String> texts(Object o) {
        List<String> out = new ArrayList<String>();
        List<Object> l = MiniJson.arr(o);
        for (int i = 0; l != null && i < l.size(); i++) {
            if (l.get(i) instanceof String) {
                out.add((String) l.get(i));
            }
        }
        return out;
    }

    /** False: nothing certain, go on with the streams seen on the page. */
    private static boolean downloadMeta(final Context ctx, TabMediaState st, Object now, String src, double seconds,
                                        final String pageUrl, final String ua, final String title,
                                        final boolean incognito) {
        List<String> seen;
        synchronized (st.metaSeen) {
            seen = new ArrayList<String>(st.metaSeen.values());
        }
        List<String> ids = texts(MiniJson.get(now, "i"));
        List<String> pageUrls = texts(MiniJson.get(now, "m"));
        VeloMetaMedia.Pick p = VeloMetaMedia.pick(src, seconds, ids, pageUrls, seen);
        if (p == null) {
            if (!src.isEmpty()) { // an address without a label is still the playing video
                VeloCinemaPlayerActivity.triggerDownload(ctx, src, pageUrl, ua, title, incognito);
                return true;
            }
            if (st.metaSeen.isEmpty()) {
                return false;
            }
            Toast.makeText(ctx, "Chưa xác định được video đang xem. Mở riêng video đó, phát vài giây rồi bấm tải lại.",
                    Toast.LENGTH_LONG).show();
            return true;
        }
        Toast.makeText(ctx, "Đang xem các độ phân giải của video…", Toast.LENGTH_SHORT).show();
        final VeloMetaMedia.Pick playing = p;
        final String id = VeloMetaMedia.idOf(p, pageUrls, texts(MiniJson.get(now, "n")), ids);
        VeloExecutors.startLong("VeloMetaChoices", new Runnable() {
            @Override
            public void run() {
                final List<VeloMetaMedia.Choice> found = VeloMetaMedia.choices(playing, id, pageUrl, ua, incognito);
                mainHandler().post(new Runnable() {
                    @Override
                    public void run() {
                        Activity act = ctx instanceof Activity ? (Activity) ctx : null;
                        if (found.size() == 1 || act == null || act.isFinishing() || act.isDestroyed()) {
                            startMeta(ctx, found.get(0), pageUrl, ua, title, incognito);
                            return;
                        }
                        String[] labels = new String[found.size()];
                        for (int i = 0; i < labels.length; i++) {
                            labels[i] = found.get(i).label();
                        }
                        VeloQuality.ask(act, labels, new android.content.DialogInterface.OnClickListener() {
                            @Override
                            public void onClick(android.content.DialogInterface d, int which) {
                                startMeta(ctx, found.get(which), pageUrl, ua, title, incognito);
                            }
                        });
                    }
                });
            }
        });
        return true;
    }

    private static void startMeta(Context ctx, VeloMetaMedia.Choice c, String pageUrl, String ua, String title,
                                  boolean incognito) {
        if (c.audio == null) {
            VeloCinemaPlayerActivity.triggerDownload(ctx, c.video.url, pageUrl, ua, title, incognito);
            return;
        }
        VeloDownloadNotifier.ensureNotificationPermissionIfNeeded(ctx);
        long total = c.bytes > 0L ? c.bytes : c.video.seconds > 0
                ? (c.video.bitrate + c.audio.bitrate) / 8L * c.video.seconds : -1L;
        VeloYoutubeExtractor.DownloadOption opt = new VeloYoutubeExtractor.DownloadOption("", c.video.url,
                c.audio.url, ua, c.height, total, false);
        opt.site = UrlClassifier.extractHost(pageUrl).contains("instagram") ? "Instagram" : "Facebook";
        VeloYoutubeExtractor.startYoutubeDownloadTask(ctx.getApplicationContext(), pageUrl,
                TextUtils.isEmpty(title) ? opt.site : title, opt, incognito);
    }

    public static boolean isVideoAvailable(WebView webView) {
        TabMediaState st = webView != null ? STATES.get(webView) : null;
        if (st != null && st.hasVideo) {
            return true;
        }
        String u = st != null ? st.pageUrl : "";
        return VeloYoutubeExtractor.isYoutubeUrl(u);
    }

    /** 1.2.9: playback starting this soon after a tap means the tap pressed play. */
    static final long PLAY_AFTER_TAP_MS = 1500L;

    /** 1.2.9: the point (screen px) is on the last reported video or player frame, with {@code slop} around. */
    static boolean isOnPlayer(TabMediaState st, float x, float y, int slop) {
        return inRect(st.lastScreenRect, x, y, slop) || inRect(st.lastIframeScreenRect, x, y, slop);
    }

    static boolean inRect(Rect r, float x, float y, int slop) {
        return r != null && r.width() > 0 && r.height() > 0
                && x >= r.left - slop && x <= r.right + slop && y >= r.top - slop && y <= r.bottom + slop;
    }

    /** 1.2.9: the page's document-start guard saw a touch on the player. */
    static void notePlayerTap(WebView webView) {
        TabMediaState st = webView != null ? STATES.get(webView) : null;
        if (st != null) {
            st.lastVideoTapUptimeMs = SystemClock.uptimeMillis();
        }
    }

    /** 1.2.9: the latest touch on this page was the one on the player (not a later tap somewhere else). */
    public static boolean lastTapWasOnPlayer(WebView webView) {
        TabMediaState st = webView != null ? STATES.get(webView) : null;
        return st != null && st.lastVideoTapUptimeMs > 0L
                && st.lastTouchUptimeMs - st.lastVideoTapUptimeMs <= LAST_TAP_SLACK_MS;
    }

    /** 1.2.9: touch down / up and the page's report of the same tap arrive within this. */
    static final long LAST_TAP_SLACK_MS = 800L;

    /** 1.2.9: the user chose to go on ("Vẫn mở") or typed an address: the jump guard ends. */
    public static void clearVideoTap(WebView webView) {
        TabMediaState st = webView != null ? STATES.get(webView) : null;
        if (st != null) {
            st.lastVideoTapUptimeMs = 0L;
        }
    }

    /** 1.2.9: the user tapped the video / pressed play on this page within {@code maxAgeMs}. */
    public static boolean recentVideoTap(WebView webView, long maxAgeMs) {
        TabMediaState st = webView != null ? STATES.get(webView) : null;
        if (st == null || st.lastVideoTapUptimeMs <= 0L) {
            return false;
        }
        long elapsed = SystemClock.uptimeMillis() - st.lastVideoTapUptimeMs;
        return elapsed >= 0L && elapsed <= maxAgeMs;
    }

    public static boolean hasRecentRealTouch(WebView webView, long maxAgeMs) {
        TabMediaState st = webView != null ? STATES.get(webView) : null;
        if (st == null || st.lastTouchUptimeMs <= 0L) {
            return false;
        }
        long elapsed = SystemClock.uptimeMillis() - st.lastTouchUptimeMs;
        return elapsed >= 0L && elapsed <= maxAgeMs;
    }

    /** Screen stays on for fullscreen video or a video playing in the front tab, never otherwise. */
    public static boolean shouldKeepScreenOn(boolean fullscreenVideo, boolean frontTabVideoPlaying) {
        return fullscreenVideo || frontTabVideoPlaying;
    }

    /**
     * (1.1.6) Muted inline videos (autoplay previews, looping backgrounds, feed clips) never hold the
     * screen on: only fullscreen video or a playing video with sound does.
     */
    public static boolean shouldKeepScreenOn(boolean fullscreenVideo, boolean frontTabVideoPlaying,
                                             boolean frontTabMuted) {
        return fullscreenVideo || (frontTabVideoPlaying && !frontTabMuted);
    }

    /** A video plays in this tab and the last media report did not say it is muted. */
    public static boolean isAudibleVideoPlaying(WebView webView) {
        TabMediaState st = webView != null ? STATES.get(webView) : null;
        return st != null && st.playing && !st.mediaMuted;
    }

    /** 1.2.1: True when audible sound (<audio>, <video>, iframe, or WebAudio) is actively playing on this tab. */
    public static boolean isAudibleMediaPlaying(WebView webView) {
        TabMediaState st = webView != null ? STATES.get(webView) : null;
        return st != null && (st.audibleAudioPlaying || (st.playing && !st.mediaMuted));
    }

    static void setAudibleAudio(WebView webView, TabMediaState st, boolean active) {
        if (st == null) {
            return;
        }
        boolean prevAudible = st.audibleAudioPlaying || (st.playing && !st.mediaMuted);
        boolean prevAny = st.hasVideo || st.hasAudio;
        st.audibleAudioPlaying = active;
        if (active) {
            st.hasAudio = true;
        }
        boolean nowAudible = st.audibleAudioPlaying || (st.playing && !st.mediaMuted);
        boolean nowAny = st.hasVideo || st.hasAudio;
        if ((prevAudible != nowAudible || prevAny != nowAny) && st.callback != null) {
            st.callback.onAudioActiveChanged(webView, nowAudible);
        }
    }

    /** Sets the tab's playing flag and tells the browser when it really changed. */
    static void setPlaying(WebView webView, TabMediaState st, boolean playing) {
        boolean was = st.playing;
        st.playing = playing;
        long now = android.os.SystemClock.uptimeMillis();
        if (playing || was) {
            st.lastPlayingAt = now;
        }
        if (playing && !was && st.lastTouchUptimeMs > 0L && now - st.lastTouchUptimeMs <= PLAY_AFTER_TAP_MS) {
            st.lastVideoTapUptimeMs = st.lastTouchUptimeMs; // 1.2.9: this tap pressed play
        }
        if (was != playing && st.callback != null) {
            st.callback.onVideoPlayingChanged(webView, playing);
            st.callback.onAudioActiveChanged(webView, isAudibleMediaPlaying(webView));
        }
    }

    /** PiP is starting: forget an earlier PiP's pause. */
    public static void notePipStarted(WebView webView) {
        TabMediaState st = webView != null ? STATES.get(webView) : null;
        if (st != null) {
            st.userPausedInPip = false;
        }
    }

    /**
     * 1.2.0: was the video playing as the PiP window was opened back up? Sites (YouTube among them)
     * pause it during the expand animation, often before the activity hears about it, so "playing
     * within the last 2.5 s" counts too, unless the user paused it with the PiP button.
     */
    public static boolean wasPlayingAtPipExit(WebView webView) {
        TabMediaState st = webView != null ? STATES.get(webView) : null;
        if (st == null || st.userPausedInPip) {
            return false;
        }
        return st.playing || android.os.SystemClock.uptimeMillis() - st.lastPlayingAt < 2500L;
    }

    public static boolean isVideoPlaying(WebView webView) {
        TabMediaState st = webView != null ? STATES.get(webView) : null;
        return st != null && st.playing;
    }

    public static boolean shouldKeepTabMediaAwakeOnBackground(boolean bgPlaySetting,
                                                              boolean jsPlaying,
                                                              boolean hasSniffedOrDomVideo,
                                                              boolean inPipTransition) {
        return inPipTransition || (bgPlaySetting && (jsPlaying || hasSniffedOrDomVideo));
    }

    public static void armPipTransition(WebView webView, boolean active) {
        TabMediaState st = webView != null ? STATES.get(webView) : null;
        if (st != null) {
            st.pipTransitionActive = active;
        }
        if (active && webView != null) {
            webView.evaluateJavascript("if(window.__veloPreparePipTransition)window.__veloPreparePipTransition();", null);
        }
    }

    public static void ensurePipPlaybackResumed(final WebView webView) {
        if (webView == null) {
            return;
        }
        final Runnable ping = new Runnable() {
            @Override
            public void run() {
                webView.evaluateJavascript("if(window.__veloEnsurePipPlaying)window.__veloEnsurePipPlaying();", null);
            }
        };
        ping.run();
        mainHandler().postDelayed(ping, 140L);
        mainHandler().postDelayed(ping, 420L);
    }

    private static Bitmap transparentPoster;

    /**
     * 1x1 fully transparent bitmap returned from {@code WebChromeClient.getDefaultVideoPoster()}: replaces
     * WebView's built-in grey play-button poster. Shared and never recycled (WebView keeps drawing it).
     */
    public static synchronized Bitmap transparentVideoPoster() {
        Bitmap b = transparentPoster;
        if (b == null || b.isRecycled()) {
            b = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888);
            b.eraseColor(Color.TRANSPARENT);
            transparentPoster = b;
        }
        return b;
    }

    public static boolean shouldKeepWebViewAwake(Context ctx, WebView webView) {
        if (ctx == null || webView == null) {
            return false;
        }
        TabMediaState st = STATES.get(webView);
        if (st == null) {
            return false;
        }
        return shouldKeepTabMediaAwakeOnBackground(
                VeloConfig.isBgPlayEnabled(ctx),
                st.playing || VeloMediaService.isActiveIn(webView),
                st.hasVideo,
                st.pipTransitionActive);
    }

    /** Media state of a tab's WebView (null when the page has no video script yet). */
    static TabMediaState stateFor(WebView webView) {
        return webView != null ? STATES.get(webView) : null;
    }

    static void dispatchIframeSeekKeys(WebView webView, int steps) {
        if (webView == null || steps == 0) {
            return;
        }
        int keyCode = steps > 0 ? KeyEvent.KEYCODE_DPAD_RIGHT : KeyEvent.KEYCODE_DPAD_LEFT;
        int count = Math.min(14, Math.abs(steps));
        webView.requestFocus();
        long now = SystemClock.uptimeMillis();
        for (int i = 0; i < count; i++) {
            webView.dispatchKeyEvent(new KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0));
            webView.dispatchKeyEvent(new KeyEvent(now, now, KeyEvent.ACTION_UP, keyCode, 0));
        }
    }

    private static TextView activeNativeHud;
    private static Runnable hideNativeHudRunnable;

    private static void showNativeSeekHud(Context ctx, String label) {
        if (!(ctx instanceof Activity)) {
            return;
        }
        Activity act = (Activity) ctx;
        if (act.isFinishing()) {
            return;
        }
        View decor = act.getWindow() != null ? act.getWindow().getDecorView() : null;
        if (!(decor instanceof ViewGroup)) {
            return;
        }
        ViewGroup root = (ViewGroup) decor;
        if (activeNativeHud == null || activeNativeHud.getContext() != act) {
            TextView tv = new TextView(act);
            tv.setTextColor(Color.WHITE);
            tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f);
            tv.setTypeface(VeloTheme.medium());
            int ph = VeloTheme.dp(act, 18);
            int pv = VeloTheme.dp(act, 10);
            tv.setPadding(ph, pv, ph, pv);
            tv.setBackground(VeloTheme.panel(act, 0xE3141517, 16f, 1, 0x38FFFFFF));
            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    Gravity.CENTER);
            root.addView(tv, lp);
            activeNativeHud = tv;
        } else if (activeNativeHud.getParent() != root) {
            if (activeNativeHud.getParent() instanceof ViewGroup) {
                ((ViewGroup) activeNativeHud.getParent()).removeView(activeNativeHud);
            }
            root.addView(activeNativeHud, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    Gravity.CENTER));
        }
        if (hideNativeHudRunnable != null) {
            mainHandler().removeCallbacks(hideNativeHudRunnable);
        }
        activeNativeHud.setText(label);
        activeNativeHud.setVisibility(View.VISIBLE);
        activeNativeHud.bringToFront();
    }

    private static void hideNativeSeekHud(Context ctx, long delayMs) {
        if (activeNativeHud == null) {
            return;
        }
        if (hideNativeHudRunnable != null) {
            mainHandler().removeCallbacks(hideNativeHudRunnable);
        }
        final TextView target = activeNativeHud;
        hideNativeHudRunnable = new Runnable() {
            @Override
            public void run() {
                target.setVisibility(View.GONE);
            }
        };
        mainHandler().postDelayed(hideNativeHudRunnable, Math.max(50L, delayMs));
    }

    /**
     * Strict policy: OS Picture-in-Picture to the Home screen is allowed ONLY when the video
     * is currently in fullscreen mode ({@code hasFullscreenCustomView == true}), never on an inline webpage.
     */
    public static boolean shouldAllowOsPip(boolean hasFullscreenCustomView) {
        return shouldAllowOsPip(hasFullscreenCustomView, false);
    }

    /**
     * OS PiP is allowed for fullscreen video, and for an inline video the user is watching (the page is then
     * isolated to the video only). Silent decoration and adverts never shrink the page into PiP.
     */
    public static boolean shouldAllowOsPip(boolean hasFullscreenCustomView, boolean inlineVideoWatched) {
        return hasFullscreenCustomView || inlineVideoWatched;
    }

    private static boolean isInlineVideoWatched(TabMediaState st) {
        return st != null && st.pipReady;
    }

    private static boolean isInlineVideoPlaying(TabMediaState st) {
        return st != null && st.playing && st.hasVideo;
    }

    private static boolean isInlineVideoPlaying(WebView webView) {
        return webView != null && isInlineVideoPlaying(STATES.get(webView));
    }

    /**
     * Enters OS Picture-in-Picture when user leaves to Home screen ONLY while video is in fullscreen mode.
     */
    public static boolean onUserLeaveHint(Activity act, WebView activeWebView, View fullscreenCustomView) {
        if (act == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.O || act.isInPictureInPictureMode()) {
            return false;
        }
        if (!shouldAllowOsPip(fullscreenCustomView != null, isInlineVideoWatched(STATES.get(activeWebView)))) {
            return false;
        }
        enterVideoOnlyPip(act, activeWebView, fullscreenCustomView, true);
        return true;
    }

    public static boolean isDomPipIsolatedResult(String jsEvalResult) {
        return "true".equals(jsEvalResult);
    }

    public static void enterVideoOnlyPip(final Activity act, final WebView webView,
                                         final View fullscreenCustomView, boolean immediateForHomeLeave) {
        if (act == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
            if (act != null && !immediateForHomeLeave) {
                Toast.makeText(act, "Thiết bị không hỗ trợ PiP", Toast.LENGTH_SHORT).show();
            }
            return;
        }
        if (!shouldAllowOsPip(fullscreenCustomView != null, isInlineVideoPlaying(webView))) {
            if (!immediateForHomeLeave) {
                if (webView != null) {
                    webView.evaluateJavascript("if(window.__veloOpenCinema)window.__veloOpenCinema();", null);
                }
                Toast.makeText(act, "Mở video toàn màn hình rồi ra màn hình chính để bật PiP", Toast.LENGTH_SHORT).show();
            }
            return;
        }
        final TabMediaState st = webView != null ? STATES.get(webView) : null;
        final boolean crop = fullscreenCustomView == null && st != null && st.callback != null
                && st.callback.isPipCropMode();
        if (st != null) {
            st.pipTransitionActive = true;
            if (st.callback != null && !crop) {
                st.callback.onPipBarsHiddenChanged(true);
            }
        }
        if (webView != null) {
            webView.evaluateJavascript("if(window.__veloPreparePipTransition)window.__veloPreparePipTransition();"
                    + (crop ? "if(window.__veloPipHold)window.__veloPipHold(true);"
                    : "if(window.__veloSetFsPipClean)window.__veloSetFsPipClean(true,true);"), null);
        }
        if (!(immediateForHomeLeave && shouldLetSystemAutoEnter(Build.VERSION.SDK_INT, autoEnterArmed))) {
            doEnterOsPip(act, st, fullscreenCustomView);
        }
        if (webView != null) {
            ensurePipPlaybackResumed(webView);
        }
    }

    /**
     * On Android 12+ with auto-enter armed the system is already animating into PiP when the user goes
     * Home; calling enterPictureInPictureMode() again restarts the transition (visible stutter).
     */
    public static boolean shouldLetSystemAutoEnter(int sdkInt, boolean armed) {
        return sdkInt >= 31 && armed;
    }

    /** Video aspect ratio (clamped to what PiP accepts) for the given tab. */
    public static int[] getPipAspect(WebView webView) {
        TabMediaState st = webView != null ? STATES.get(webView) : null;
        return PipIsolationController.clampAspectRatio(st != null ? st.videoW : 16, st != null ? st.videoH : 9);
    }

    private static void doEnterOsPip(Activity act, TabMediaState st, View fullscreenCustomView) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
            return;
        }
        try {
            Rect fsRect = fullscreenCustomView == null && st != null && st.pipCropScreenRect != null
                    ? st.pipCropScreenRect : resolveFullscreenPipRect(act, fullscreenCustomView);
            PictureInPictureParams params = buildPipParams(act, st, true, fsRect);
            boolean entered = act.enterPictureInPictureMode(params);
            if (!entered && st != null) {
                st.pipTransitionActive = false;
                if (st.callback != null) {
                    st.callback.onPipBarsHiddenChanged(false);
                }
            }
        } catch (IllegalStateException | IllegalArgumentException e) {
            VeloLog.w(TAG, "Failed entering OS PiP", e);
            if (st != null) {
                st.pipTransitionActive = false;
                if (st.callback != null) {
                    st.callback.onPipBarsHiddenChanged(false);
                }
            }
        }
    }

    /** Parses the page's media-session report ({@code msInfo()} in the content script). */
    static VeloMediaService.Info parseMediaSessionJson(String json, String pageUrl) {
        if (TextUtils.isEmpty(json)) {
            return null;
        }
        try {
            org.json.JSONObject o = new org.json.JSONObject(json);
            VeloMediaService.Info i = new VeloMediaService.Info();
            i.playing = o.optBoolean("p");
            i.title = o.optString("ti", "");
            i.artist = o.optString("ar", "");
            i.album = o.optString("al", "");
            i.artworkUrl = o.optString("art", "");
            i.durationSec = o.optDouble("d", 0);
            i.positionSec = o.optDouble("c", 0);
            i.rate = (float) o.optDouble("r", 1);
            i.hasNext = o.optBoolean("n");
            i.hasPrev = o.optBoolean("pv");
            i.muted = o.optBoolean("m");
            i.pageUrl = pageUrl != null ? pageUrl : "";
            return i;
        } catch (org.json.JSONException e) {
            VeloLog.w(TAG, "Bad media session report", e);
            return null;
        }
    }

    private static Rect resolvePipHintRect(Activity act, View fullscreenView, TabMediaState st) {
        if (fullscreenView == null && st != null) {
            Rect r = st.pipCropScreenRect != null ? st.pipCropScreenRect : st.lastScreenRect;
            if (r != null && r.width() >= 48 && r.height() >= 36) {
                return r;
            }
        }
        return resolveFullscreenPipRect(act, fullscreenView);
    }

    /**
     * Records the video area (WebView-local px) that crop-mode PiP shows: it becomes the PiP aspect
     * ratio and, in screen coordinates, the source-rect hint for the enter animation.
     */
    public static void setPipCrop(Activity act, WebView webView, Rect localPx) {
        TabMediaState st = webView != null ? STATES.get(webView) : null;
        if (st == null) {
            return;
        }
        if (localPx == null || localPx.width() < 48 || localPx.height() < 36) {
            st.pipCropScreenRect = null;
            return;
        }
        st.videoW = localPx.width();
        st.videoH = localPx.height();
        if (act != null && !act.isInPictureInPictureMode()) {
            int[] loc = new int[2];
            webView.getLocationOnScreen(loc);
            Rect scr = new Rect(localPx);
            scr.offset(loc[0], loc[1]);
            Rect vis = new Rect(loc[0], loc[1], loc[0] + webView.getWidth(), loc[1] + webView.getHeight());
            st.pipCropScreenRect = scr.intersect(vis) && scr.width() >= 48 && scr.height() >= 36 ? scr : null;
        }
        if (act != null) {
            syncLivePipParams(act, st);
        }
    }

    public static void clearPipCrop(WebView webView) {
        TabMediaState st = webView != null ? STATES.get(webView) : null;
        if (st != null) {
            st.pipCropScreenRect = null;
        }
    }

    /** Parses {@code "l,t,w,h"} from {@code __veloPipRect()} into a WebView-local rect, or null. */
    public static Rect parsePipRect(String jsResult) {
        if (jsResult == null) {
            return null;
        }
        String v = jsResult.trim();
        if (v.length() >= 2 && v.charAt(0) == '"' && v.charAt(v.length() - 1) == '"') {
            v = v.substring(1, v.length() - 1);
        }
        String[] p = v.split(",");
        if (p.length != 4) {
            return null;
        }
        try {
            int l = Integer.parseInt(p[0].trim());
            int t = Integer.parseInt(p[1].trim());
            int w = Integer.parseInt(p[2].trim());
            int h = Integer.parseInt(p[3].trim());
            if (w < 48 || h < 36) {
                return null;
            }
            return new Rect(l, t, l + w, t + h);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static Rect resolveFullscreenPipRect(Activity act, View v) {
        if (v != null && v.getWidth() >= 48 && v.getHeight() >= 36) {
            int[] loc = new int[2];
            v.getLocationOnScreen(loc);
            return new Rect(loc[0], loc[1], loc[0] + v.getWidth(), loc[1] + v.getHeight());
        }
        if (act != null && act.getWindow() != null && act.getWindow().getDecorView() != null) {
            View dv = act.getWindow().getDecorView();
            if (dv.getWidth() >= 48 && dv.getHeight() >= 36) {
                return new Rect(0, 0, dv.getWidth(), dv.getHeight());
            }
        }
        return null;
    }

    private static PictureInPictureParams buildPipParams(Activity act, TabMediaState st,
                                                         boolean autoEnter, Rect sourceRect) {
        int vw = st != null ? st.videoW : 16;
        int vh = st != null ? st.videoH : 9;
        int[] clamped = PipIsolationController.clampAspectRatio(vw, vh);
        PictureInPictureParams.Builder b = new PictureInPictureParams.Builder()
                .setAspectRatio(new Rational(clamped[0], clamped[1]))
                .setActions(buildPipRemoteActions(act, st == null || st.playing));
        if (sourceRect != null) {
            b.setSourceRectHint(sourceRect);
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            b.setAutoEnterEnabled(autoEnter);
            b.setSeamlessResizeEnabled(true);
        }
        return b.build();
    }

    private static final Map<String, Icon> PIP_ICON_CACHE = new java.util.concurrent.ConcurrentHashMap<String, Icon>();

    private static Icon cachedPipIcon(Context ctx, String path) {
        Icon ic = PIP_ICON_CACHE.get(path);
        if (ic == null) {
            ic = Icon.createWithBitmap(VeloIcons.renderBitmap(ctx, path, 24, Color.WHITE));
            PIP_ICON_CACHE.put(path, ic);
        }
        return ic;
    }

    public static List<RemoteAction> buildPipRemoteActions(Context ctx, boolean isPlaying) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O || ctx == null) {
            return Collections.emptyList();
        }
        int flags = PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE;
        List<RemoteAction> actions = new ArrayList<RemoteAction>(3);

        PendingIntent rwPi = PendingIntent.getBroadcast(
                ctx, 9101, new Intent(ACTION_PIP_REWIND).setPackage(ctx.getPackageName()), flags);
        Icon rwIcon = cachedPipIcon(ctx, VeloIcons.REWIND);
        actions.add(new RemoteAction(rwIcon, "Lùi 10s", "Lùi 10 giây", rwPi));

        PendingIntent ppPi = PendingIntent.getBroadcast(
                ctx, 9102, new Intent(ACTION_PIP_PLAY_PAUSE).setPackage(ctx.getPackageName()), flags);
        Icon ppIcon = cachedPipIcon(ctx, isPlaying ? VeloIcons.PAUSE : VeloIcons.PLAY);
        actions.add(new RemoteAction(ppIcon, isPlaying ? "Tạm dừng" : "Phát", "Phát hoặc tạm dừng", ppPi));

        PendingIntent ffPi = PendingIntent.getBroadcast(
                ctx, 9103, new Intent(ACTION_PIP_FORWARD).setPackage(ctx.getPackageName()), flags);
        Icon ffIcon = cachedPipIcon(ctx, VeloIcons.FORWARD_10);
        actions.add(new RemoteAction(ffIcon, "Tới 10s", "Tới 10 giây", ffPi));
        return actions;
    }

    public static void syncBrowserPipState(Activity act, WebView webView, View fullscreenCustomView) {
        if (act == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
            return;
        }
        TabMediaState st = webView != null ? STATES.get(webView) : null;
        boolean allowAuto = shouldAllowOsPip(fullscreenCustomView != null, isInlineVideoWatched(st));
        Rect rect = (!act.isInPictureInPictureMode() && allowAuto)
                ? resolvePipHintRect(act, fullscreenCustomView, st) : null;
        applyPipParamsIfChanged(act, st, allowAuto, rect);
    }

    /** Last PiP params pushed to the system, so identical updates are skipped. */
    private static volatile String lastPipParamsKey = "";
    /** Whether the system will enter PiP by itself on Home (Android 12+ auto-enter). */
    private static volatile boolean autoEnterArmed = false;

    /**
     * Pushing PiP params is a binder call that rebuilds the action icons and, while in PiP, can make
     * the system re-layout the PiP window. The page reports play/pause/size changes very often, so
     * only send params when something the system shows actually changed.
     */
    static final long PIP_RECT_MIN_INTERVAL_MS = 450L;
    private static long lastPipParamsAtMs;
    private static Runnable pendingPipRect = new Runnable() {
        @Override
        public void run() {
        }
    };

    private static void applyPipParamsIfChanged(Activity act, TabMediaState st, boolean autoEnter, Rect rect) {
        int vw = st != null ? st.videoW : 16;
        int vh = st != null ? st.videoH : 9;
        int[] ar = PipIsolationController.clampAspectRatio(vw, vh);
        boolean playing = st == null || st.playing;
        boolean inPip = act.isInPictureInPictureMode();
        // While in PiP the source-rect hint is irrelevant; ignore it so resizes don't count as changes.
        String base = System.identityHashCode(act) + "|" + ar[0] + ":" + ar[1] + "|" + playing + "|" + autoEnter;
        String key = base + "|" + (inPip || rect == null ? "-" : rect.flattenToString());
        if (key.equals(lastPipParamsKey)) {
            return;
        }
        // 1.1.2: while a page scrolls only the source-rect hint moves; that is a system call per report.
        // Send at most ~2 per second and always the final position (trailing update).
        long nowMs = android.os.SystemClock.uptimeMillis();
        if (lastPipParamsKey != null && lastPipParamsKey.startsWith(base + "|")
                && nowMs - lastPipParamsAtMs < PIP_RECT_MIN_INTERVAL_MS) {
            final java.lang.ref.WeakReference<Activity> actRef = new java.lang.ref.WeakReference<Activity>(act);
            final TabMediaState stRef = st;
            final Rect rectRef = rect == null ? null : new Rect(rect);
            final boolean autoRef = autoEnter;
            mainHandler().removeCallbacks(pendingPipRect);
            pendingPipRect = new Runnable() {
                @Override
                public void run() {
                    Activity a = actRef.get();
                    if (a != null && !a.isFinishing() && !a.isDestroyed()) {
                        applyPipParamsIfChanged(a, stRef, autoRef, rectRef);
                    }
                }
            };
            mainHandler().postDelayed(pendingPipRect, PIP_RECT_MIN_INTERVAL_MS - (nowMs - lastPipParamsAtMs) + 10);
            return;
        }
        mainHandler().removeCallbacks(pendingPipRect);
        try {
            act.setPictureInPictureParams(buildPipParams(act, st, autoEnter, inPip ? null : rect));
            lastPipParamsKey = key;
            lastPipParamsAtMs = android.os.SystemClock.uptimeMillis();
            autoEnterArmed = autoEnter && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S;
        } catch (IllegalStateException | IllegalArgumentException e) {
            VeloLog.w(TAG, "Failed syncing PiP params", e);
        }
    }

    /**
     * 1.2.0: the fullscreen player knows the video's real size; the page may have reported only its
     * 16:9 player box before the video loaded, so a portrait video got a landscape PiP window.
     */
    public static void noteFullscreenVideoSize(Activity act, WebView webView, int w, int h) {
        TabMediaState st = webView != null ? STATES.get(webView) : null;
        if (st == null || w <= 0 || h <= 0 || (st.videoW == w && st.videoH == h)) {
            return;
        }
        st.videoW = w;
        st.videoH = h;
        syncLivePipParams(act, st);
    }

    private static void syncLivePipParams(Activity act, TabMediaState st) {
        if (act == null || st == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
            return;
        }
        boolean fs = st.callback != null && st.callback.isVideoFullscreen();
        boolean allowAuto = shouldAllowOsPip(fs, isInlineVideoWatched(st));
        Rect rect = (!act.isInPictureInPictureMode() && allowAuto)
                ? resolvePipHintRect(act, null, fs ? null : st) : null;
        applyPipParamsIfChanged(act, st, allowAuto, rect);
    }

    /** The tab shown in the PiP window. */
    private static java.lang.ref.WeakReference<WebView> pipTab = new java.lang.ref.WeakReference<WebView>(null);

    private static void releasePipPage(WebView webView) {
        TabMediaState st = STATES.get(webView);
        if (st != null) {
            st.pipTransitionActive = false;
        }
        webView.evaluateJavascript("if(window.__veloPipHold)window.__veloPipHold(false);"
                + "if(window.__veloSetFsPipClean)window.__veloSetFsPipClean(false,false);", null);
    }

    public static void onPipModeChanged(Activity act, WebView webView, View fullscreenCustomView, boolean inPip) {
        TabMediaState st = webView != null ? STATES.get(webView) : null;
        if (st != null) {
            st.pipTransitionActive = inPip;
            if (st.callback != null) {
                st.callback.onPipBarsHiddenChanged(inPip);
            }
        }
        if (webView != null) {
            boolean crop = fullscreenCustomView == null && st != null && st.callback != null
                    && st.callback.isPipCropMode();
            if (inPip) {
                // Activity onPause can race ahead of the PiP transition flags; force-resume so the
                // renderer keeps producing video frames while the window floats on the home screen.
                webView.onResume();
                webView.evaluateJavascript(crop
                        ? "if(window.__veloPipHold)window.__veloPipHold(true);if(window.__veloEnsurePipPlaying)window.__veloEnsurePipPlaying();"
                        : "if(window.__veloSetFsPipClean)window.__veloSetFsPipClean(true,true);", null);
                if (!crop) {
                    ensurePipPlaybackResumed(webView);
                }
            } else {
                if (st != null) {
                    st.pipCropScreenRect = null;
                }
                releasePipPage(webView);
            }
        }
        if (inPip) {
            pipTab = new java.lang.ref.WeakReference<WebView>(webView);
        } else {
            WebView before = pipTab.get();
            if (before != null && before != webView) {
                releasePipPage(before); // PiP ended by opening another tab: the old page still held its video playing
            }
            pipTab.clear();
        }
        syncBrowserPipState(act, webView, fullscreenCustomView);
    }

    /** The fullscreen player played / paused from a PiP button: keep the PiP play icon in step. */
    public static void notePipPlaying(Activity act, WebView webView, boolean playing) {
        TabMediaState st = webView != null ? STATES.get(webView) : null;
        if (st != null) {
            st.userPausedInPip = !playing;
        }
        if (st != null && st.playing != playing) {
            setPlaying(webView, st, playing);
            syncLivePipParams(act, st);
        }
    }

    public static void handlePipControlBroadcast(Activity act, WebView webView, String action) {
        if (webView == null || action == null) {
            return;
        }
        String cmd = null;
        if (ACTION_PIP_PLAY_PAUSE.equals(action)) {
            cmd = "toggle";
        } else if (ACTION_PIP_REWIND.equals(action)) {
            cmd = "rw";
        } else if (ACTION_PIP_FORWARD.equals(action)) {
            cmd = "ff";
        }
        if (cmd != null) {
            if (ACTION_PIP_PLAY_PAUSE.equals(action)) {
                FullscreenVideoLayer.cancelKeepPlayingAfterExit(webView);
            }
            String fallbackJs = ACTION_PIP_PLAY_PAUSE.equals(action)
                    ? FullscreenVideoLayer.commandJs("toggle", 0)
                    : FullscreenVideoLayer.commandJs("by", ACTION_PIP_REWIND.equals(action) ? -10 : 10);
            webView.evaluateJavascript("if(!(window.__veloPipControl&&window.__veloPipControl('" + cmd + "'))){"
                    + fallbackJs + ";}", null);
            TabMediaState st = STATES.get(webView);
            if (st != null && ACTION_PIP_PLAY_PAUSE.equals(action)) {
                st.userPausedInPip = st.playing;
                setPlaying(webView, st, !st.playing);
                syncLivePipParams(act, st);
            }
        }
    }

    public static void showVideoActionSheet(final Activity act, final WebView wv, final View fullscreenCustomView) {
        if (act == null) {
            return;
        }
        final TabMediaState st = wv != null ? STATES.get(wv) : null;
        final boolean incognito = st != null && st.callback != null && st.callback.isIncognito();
        final boolean dark = VeloTheme.isDark(act, incognito);

        String curUrl = st != null ? st.pageUrl : "";
        String curTitle = st != null ? st.title : "";
        String ua = null;
        if (wv != null) {
            if (!TextUtils.isEmpty(wv.getUrl())) {
                curUrl = wv.getUrl();
            }
            if (!TextUtils.isEmpty(wv.getTitle())) {
                curTitle = wv.getTitle();
            }
            ua = wv.getSettings().getUserAgentString();
        }
        final String pageUrl = curUrl;
        final String title = curTitle;
        final String userAgent = ua;
        final String sniffedUrl = resolveTabVideoStream(st, pageUrl, st != null ? st.domSrc : "");
        final boolean bgOn = VeloConfig.isBgPlayEnabled(act);

        final Dialog dialog = new Dialog(act);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);

        LinearLayout sheet = new LinearLayout(act);
        sheet.setOrientation(LinearLayout.VERTICAL);
        VeloGlass.sheet(sheet, incognito);
        int pad = VeloTheme.dp(act, 18);
        sheet.setPadding(pad, VeloTheme.dp(act, 12), pad, VeloTheme.dp(act, 20));

        View handle = new View(act);
        handle.setBackground(VeloTheme.panel(act, VeloTheme.divider(act, incognito), 99f, 0, 0));
        LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(VeloTheme.dp(act, 36), VeloTheme.dp(act, 4));
        hlp.gravity = Gravity.CENTER_HORIZONTAL;
        hlp.bottomMargin = VeloTheme.dp(act, 14);
        sheet.addView(handle, hlp);

        TextView heading = VeloTheme.text(act, "Trình phát & tải video", 17f,
                VeloTheme.textPrimary(act, incognito), true);
        sheet.addView(heading);

        final boolean isYoutubePage = VeloYoutubeExtractor.isYoutubeUrl(pageUrl);
        TextView sub = VeloTheme.text(act,
                isYoutubePage ? "Sẵn sàng tải video YouTube (1080p/720p/360p & Âm thanh M4A)"
                        : (TextUtils.isEmpty(sniffedUrl)
                        ? "Đã phát hiện video HTML5 trên trang"
                        : "Đã bắt được luồng tải video trực tiếp"),
                12.5f, VeloTheme.textSecondary(act, incognito), false);
        sub.setPadding(0, VeloTheme.dp(act, 4), 0, VeloTheme.dp(act, 12));
        sheet.addView(sub);

        sheet.addView(actionRow(act, incognito, dark, VeloIcons.EQ, "Âm thanh Velo (XEQ)",
                VeloAudioDsp.summaryLine(act),
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        dialog.dismiss();
                        VeloAudioDspSheet.show(act, incognito, null);
                    }
                }));

        if (fullscreenCustomView != null) {
            sheet.addView(actionRow(act, incognito, dark, VeloIcons.PIP, "Ghim hình trong hình (PiP)",
                    "Đang ở chế độ toàn màn hình • Ghim video ra màn hình chính",
                    new View.OnClickListener() {
                        @Override
                        public void onClick(View v) {
                            dialog.dismiss();
                            enterVideoOnlyPip(act, wv, fullscreenCustomView, false);
                        }
                    }));
        }

        sheet.addView(actionRow(act, incognito, dark, VeloIcons.PLAY, "Mở trình phát Cinema toàn màn hình",
                "Xoay ngang, cử chỉ vuốt độ sáng, âm lượng và tua nhanh",
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        dialog.dismiss();
                        if (!TextUtils.isEmpty(sniffedUrl)) {
                            if (wv != null) {
                                wv.evaluateJavascript("(function(){var v=document.querySelector('video');if(v)v.pause();})();", null);
                            }
                            VeloCinemaPlayerActivity.launch(act, sniffedUrl, refererFor(st, sniffedUrl, pageUrl), userAgent, title, 0, incognito);
                        } else if (wv != null) {
                            wv.evaluateJavascript("if(window.__veloOpenCinema)window.__veloOpenCinema();", null);
                        }
                    }
                }));

        sheet.addView(actionRow(act, incognito, dark, VeloIcons.MONITOR, "Thu nhỏ thành Mini Player",
                "Kéo thả video góc màn hình ngay trong trình duyệt",
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        dialog.dismiss();
                        if (wv != null) {
                            wv.evaluateJavascript("if(window.__veloEnterMini)window.__veloEnterMini();", null);
                        }
                    }
                }));

        sheet.addView(actionRow(act, incognito, dark, VeloIcons.MOON, "Nghe tiếp khi tắt màn hình",
                bgOn ? "Đang bật" : "Đang tắt",
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        dialog.dismiss();
                        boolean next = !VeloConfig.isBgPlayEnabled(act);
                        VeloConfig.setBgPlayEnabled(act, next);
                        Toast.makeText(act, next ? "Đã bật nghe nền khi tắt màn hình"
                                : "Đã tắt nghe nền khi tắt màn hình", Toast.LENGTH_SHORT).show();
                    }
                }));

        sheet.addView(actionRow(act, incognito, dark, VeloIcons.DOWNLOAD,
                "Tải video về máy",
                isYoutubePage ? "Chọn chất lượng HD 1080p / 720p / 360p hoặc M4A"
                        : (TextUtils.isEmpty(sniffedUrl) ? "Chạm để dò và tải luồng video hiện tại"
                        : VeloVideoSniffer.suggestFileName(sniffedUrl, title, isKnownHlsStream(sniffedUrl))),
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        dialog.dismiss();
                        downloadLive(act, wv, st, pageUrl, userAgent, title, incognito, "");
                    }
                }));

        dialog.setContentView(sheet);
        Window w = dialog.getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            w.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            WindowManager.LayoutParams lp = new WindowManager.LayoutParams();
            lp.copyFrom(w.getAttributes());
            lp.width = WindowManager.LayoutParams.MATCH_PARENT;
            lp.height = WindowManager.LayoutParams.WRAP_CONTENT;
            lp.gravity = Gravity.BOTTOM;
            lp.dimAmount = 0.45f;
            w.setAttributes(lp);
        }
        dialog.setCanceledOnTouchOutside(true);
        dialog.show();
    }

    private static View actionRow(Context ctx, boolean incognito, boolean dark, String iconPath,
                                  String title, String sub, View.OnClickListener listener) {
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        int p = VeloTheme.dp(ctx, 12);
        row.setPadding(p, VeloTheme.dp(ctx, 11), p, VeloTheme.dp(ctx, 11));
        row.setBackground(VeloTheme.ripple(ctx, VeloTheme.surface(ctx, incognito), 14f, dark));

        ImageView ic = new ImageView(ctx);
        ic.setImageDrawable(VeloIcons.chipLayer(ctx, iconPath, 36, 8,
                VeloTheme.accent(ctx, incognito), VeloTheme.accentSoft(ctx, incognito)));
        row.addView(ic, new LinearLayout.LayoutParams(VeloTheme.dp(ctx, 36), VeloTheme.dp(ctx, 36)));

        LinearLayout col = new LinearLayout(ctx);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(VeloTheme.dp(ctx, 12), 0, VeloTheme.dp(ctx, 8), 0);
        col.addView(VeloTheme.text(ctx, title, 14.5f, VeloTheme.textPrimary(ctx, incognito), true));
        TextView s = VeloTheme.text(ctx, sub, 12f, VeloTheme.textSecondary(ctx, incognito), false);
        s.setPadding(0, VeloTheme.dp(ctx, 2), 0, 0);
        col.addView(s);
        row.addView(col, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        row.setOnClickListener(listener);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = VeloTheme.dp(ctx, 8);
        row.setLayoutParams(lp);
        return row;
    }

    public static final class JsApi {
        private final WebView webView;
        private final TabMediaState state;

        JsApi(WebView webView, TabMediaState state) {
            this.webView = webView;
            this.state = state;
        }

        @JavascriptInterface
        public void onVideoDetected(final String token, final String domSrc,
                                    final String pageUrl, final String title) {
            mainHandler().post(new Runnable() {
                @Override
                public void run() {
                    if (!JsBridgeGuard.canNotify(state.bridgeToken, token, webView.getUrl(), pageUrl)) {
                        return;
                    }
                    state.hasVideo = true;
                    if (!TextUtils.isEmpty(domSrc)) {
                        state.domSrc = domSrc;
                        if (VeloVideoSniffer.isDirectHttpMediaUrl(domSrc)) {
                            state.tabSniffedUrl = domSrc;
                            noteCandidate(state, domSrc, 3);
                            state.tabSniffedPrio = Math.max(state.tabSniffedPrio, 3);
                        }
                    }
                    if (!TextUtils.isEmpty(pageUrl)) state.pageUrl = pageUrl;
                    if (!TextUtils.isEmpty(title)) state.title = title;
                    if (state.callback != null) {
                        state.callback.onVideoAvailableChanged(webView, true);
                    }
                }
            });
        }

        @JavascriptInterface
        public void onHlsPlaylist(final String token, final String rawPlaylistUrl, final String pageUrl) {
            mainHandler().post(new Runnable() {
                @Override
                public void run() {
                    if (!JsBridgeGuard.canNotify(state.bridgeToken, token, webView.getUrl(), pageUrl)) {
                        return;
                    }
                    String resolvedUrl = resolveAgainstPage(pageUrl, rawPlaylistUrl);
                    if (TextUtils.isEmpty(resolvedUrl)) {
                        return;
                    }
                    SNIFFER.recordConfirmedHlsPlaylist(resolvedUrl, pageUrl);
                    state.hasVideo = true;
                    noteCandidate(state, resolvedUrl, 4);
                    state.tabSniffedUrl = resolvedUrl;
                    state.tabSniffedPrio = Math.max(state.tabSniffedPrio, 4);
                    if (state.callback != null) {
                        state.callback.onVideoAvailableChanged(webView, true);
                    }
                }
            });
        }

        /** (1.3.9) Text of a playlist the page made itself (blob: address). */
        @JavascriptInterface
        public void onHlsText(String token, String text, String pageUrl) {
            keepPlaylist(token, text, pageUrl);
        }

        private String keepPlaylist(final String token, String text, final String pageUrl) {
            if (!state.bridgeToken.equals(token)) {
                return null;
            }
            final String url = VeloHlsDownloader.keepInline(text);
            if (url != null) {
                mainHandler().post(new Runnable() {
                    @Override
                    public void run() {
                        if (JsBridgeGuard.canNotify(state.bridgeToken, token, webView.getUrl(), pageUrl)) {
                            noteCandidate(state, url, 4);
                            announceVideo(webView, state);
                        }
                    }
                });
            }
            return url;
        }

        @JavascriptInterface
        public void onMediaState(final String token, final boolean playing,
                                 final String domSrc, final String pageUrl, final String title) {
            mainHandler().post(new Runnable() {
                @Override
                public void run() {
                    if (!JsBridgeGuard.canNotify(state.bridgeToken, token, webView.getUrl(), pageUrl)) {
                        return;
                    }
                    setPlaying(webView, state, playing);
                    if (playing) {
                        state.hasVideo = true;
                        if (state.callback != null) {
                            state.callback.onVideoAvailableChanged(webView, true);
                        }
                    }
                    if (!TextUtils.isEmpty(domSrc)) {
                        state.domSrc = domSrc;
                        if (VeloVideoSniffer.isDirectHttpMediaUrl(domSrc)) {
                            state.tabSniffedUrl = domSrc;
                            noteCandidate(state, domSrc, 3);
                            state.tabSniffedPrio = Math.max(state.tabSniffedPrio, 3);
                        }
                    }
                    if (!TextUtils.isEmpty(pageUrl)) state.pageUrl = pageUrl;
                    if (!TextUtils.isEmpty(title)) state.title = title;
                    syncShownTab();
                }
            });
        }

        /** (1.4.1) A tab behind the one on screen has no say in PiP: its pause used to switch PiP off for both. */
        private void syncShownTab() {
            if (webView.getVisibility() == View.VISIBLE && webView.getContext() instanceof Activity) {
                syncLivePipParams((Activity) webView.getContext(), state);
            }
        }

        /** (1.4.1) Whether the page has a video worth keeping on the Home screen; repeated while it plays. */
        @JavascriptInterface
        public void onPipReady(final String token, final String pageUrl, final boolean ready) {
            mainHandler().post(new Runnable() {
                @Override
                public void run() {
                    if (!JsBridgeGuard.canNotify(state.bridgeToken, token, webView.getUrl(), pageUrl)) {
                        return;
                    }
                    boolean change = state.pipReady != ready;
                    state.pipReady = ready;
                    if (ready && !state.playing) {
                        setPlaying(webView, state, true);
                        change = true;
                    }
                    if (change) {
                        syncShownTab();
                    }
                }
            });
        }

        /**
         * Relay from a sub-frame (embedded player) through the top-frame script. {@code kind}: det, state,
         * hls, act (download) or orient. {@code frameUrl} becomes the Referer for that frame's media.
         */
        @JavascriptInterface
        public void onFrameMedia(final String token, final String kind, final String src, final String arg,
                                 final String pageUrl, final String frameUrl, final String title) {
            if ("ptap".equals(kind)) {
                if (state.bridgeToken.equals(token)) {
                    state.lastVideoTapUptimeMs = SystemClock.uptimeMillis(); // 1.2.9: touch on an embedded player
                }
                return;
            }
            if ("claim".equals(kind)) {
                if (state.bridgeToken.equals(token)) {
                    state.jsSeekClaimed = "1".equals(arg);
                }
                return;
            }
            if ("act".equals(kind)) {
                rememberFrameMedia(src, frameUrl);
                if ("download".equals(arg) || "dsp".equals(arg)) {
                    act(token, arg, src, pageUrl, title, true);
                }
                return;
            }
            if ("hlst".equals(kind)) {
                String kept = keepPlaylist(token, src, pageUrl);
                if (kept != null) {
                    rememberFrameMedia(kept, frameUrl);
                }
                return;
            }
            if ("audio".equals(kind)) {
                onAudioState(token, pageUrl, "1".equals(arg));
                return;
            }
            if ("orient".equals(kind)) {
                int mode = 0;
                try {
                    mode = Integer.parseInt(arg);
                } catch (NumberFormatException e) {
                    return;
                }
                setOrientation(token, pageUrl, mode);
                return;
            }
            mainHandler().post(new Runnable() {
                @Override
                public void run() {
                    if (!JsBridgeGuard.canNotify(state.bridgeToken, token, webView.getUrl(), pageUrl)) {
                        return;
                    }
                    String media = "";
                    if ("hls".equals(kind)) {
                        media = resolveAgainstPage(frameUrl, src);
                        if (TextUtils.isEmpty(media)) {
                            return;
                        }
                        SNIFFER.recordConfirmedHlsPlaylist(media, pageUrl);
                        noteCandidate(state, media, 4);
                        state.tabSniffedUrl = media;
                        state.tabSniffedPrio = Math.max(state.tabSniffedPrio, 4);
                    } else if ("det".equals(kind) || "state".equals(kind)) {
                        media = src;
                        if ("state".equals(kind)) {
                            setPlaying(webView, state, "1".equals(arg));
                        }
                        if (VeloVideoSniffer.isDirectHttpMediaUrl(media)) {
                            state.domSrc = media;
                            state.tabSniffedUrl = media;
                            noteCandidate(state, media, 3);
                            state.tabSniffedPrio = Math.max(state.tabSniffedPrio, 3);
                        }
                    } else {
                        return;
                    }
                    rememberFrameMedia(media, frameUrl);
                    if (!TextUtils.isEmpty(title)) state.title = title;
                    state.hasVideo = true;
                    if (state.callback != null) {
                        state.callback.onVideoAvailableChanged(webView, true);
                    }
                }
            });
        }

        private void rememberFrameMedia(String media, String frameUrl) {
            if (!TextUtils.isEmpty(media) && !TextUtils.isEmpty(frameUrl)
                    && (frameUrl.startsWith("http://") || frameUrl.startsWith("https://"))
                    && !state.mediaReferers.containsKey(media)) {
                state.mediaReferers.put(media, frameUrl);
            }
        }

        @JavascriptInterface
        public void onMediaSession(final String token, final String pageUrl, final String json) {
            mainHandler().post(new Runnable() {
                @Override
                public void run() {
                    if (!JsBridgeGuard.canNotify(state.bridgeToken, token, webView.getUrl(), pageUrl)) {
                        return;
                    }
                    VeloMediaService.Info info = parseMediaSessionJson(json, pageUrl);
                    if (info == null) {
                        return;
                    }
                    if (state.mediaMuted != info.muted) {
                        state.mediaMuted = info.muted;
                        if (state.callback != null) {
                            state.callback.onVideoPlayingChanged(webView, state.playing);
                        }
                    }
                    setAudibleAudio(webView, state, info.playing && !info.muted);
                    if (state.callback != null && state.callback.isIncognito()) {
                        return; // the media service lives in the main process only
                    }
                    if (info.muted) {
                        // Muted autoplay previews never get system media controls.
                        if (VeloMediaService.isSessionWebView(webView)) {
                            info.playing = false;
                        } else {
                            return;
                        }
                    }
                    VeloMediaService.update(webView.getContext(), webView, info);
                    // 1.1.6 "Xem tiếp": remember half-watched videos of the top page (never incognito: returned above)
                    String top = info.muted ? null : webView.getUrl();
                    ContinueWatching.record(webView.getContext(), top,
                            !TextUtils.isEmpty(info.title) ? info.title : webView.getTitle(),
                            info.positionSec, info.durationSec);
                }
            });
        }

        @JavascriptInterface
        public void onVideoRect(final String token, final String pageUrl,
                                final float left, final float top, final float width, final float height,
                                final int intrinsicW, final int intrinsicH) {
            mainHandler().post(new Runnable() {
                @Override
                public void run() {
                    if (!JsBridgeGuard.canNotify(state.bridgeToken, token, webView.getUrl(), pageUrl)) {
                        return;
                    }
                    if (intrinsicW > 0 && intrinsicH > 0) {
                        state.videoW = intrinsicW;
                        state.videoH = intrinsicH;
                    } else if (width > 0 && height > 0) {
                        state.videoW = Math.round(width);
                        state.videoH = Math.round(height);
                    }
                    int[] loc = new int[2];
                    webView.getLocationOnScreen(loc);
                    @SuppressWarnings("deprecation")
                    float scale = webView.getScale();
                    if (scale <= 0f) {
                        scale = webView.getResources().getDisplayMetrics().density;
                    }
                    int[] r = PipIsolationController.computeSourceRectOnScreen(
                            loc[0], loc[1], webView.getWidth(), webView.getHeight(),
                            left, top, width, height, scale);
                    if (r != null) {
                        state.lastScreenRect = new Rect(r[0], r[1], r[2], r[3]);
                    }
                    syncShownTab();
                }
            });
        }

        @JavascriptInterface
        public void onIframeRect(final String token, final String pageUrl,
                                 final float left, final float top, final float width, final float height) {
            mainHandler().post(new Runnable() {
                @Override
                public void run() {
                    if (!JsBridgeGuard.canNotify(state.bridgeToken, token, webView.getUrl(), pageUrl)) {
                        return;
                    }
                    int[] loc = new int[2];
                    webView.getLocationOnScreen(loc);
                    @SuppressWarnings("deprecation")
                    float scale = webView.getScale();
                    if (scale <= 0f) {
                        scale = webView.getResources().getDisplayMetrics().density;
                    }
                    int[] r = PipIsolationController.computeSourceRectOnScreen(
                            loc[0], loc[1], webView.getWidth(), webView.getHeight(),
                            left, top, width, height, scale);
                    state.lastIframeScreenRect = r != null ? new Rect(r[0], r[1], r[2], r[3]) : null;
                }
            });
        }

        /** 1.2.9: the user touched the player (top document): pressing play arms the jump guard. */
        @JavascriptInterface
        public void onPlayerTap(final String token, final String pageUrl) {
            if (state.bridgeToken.equals(token)) {
                state.lastVideoTapUptimeMs = SystemClock.uptimeMillis();
            }
        }

        /** 1.2.9: an ad catcher lying over the player was switched off under the user's finger. */
        @JavascriptInterface
        public void onAdLayer(final String token, final String pageUrl, final String href) {
            if (state.bridgeToken.equals(token)) {
                state.lastVideoTapUptimeMs = SystemClock.uptimeMillis();
                ShieldsEngine.recordExternalBlock(pageUrl);
            }
        }

        @JavascriptInterface
        public void onJsSeekClaimed(final String token, final boolean claimed) {
            if (state.bridgeToken.equals(token)) {
                state.jsSeekClaimed = claimed;
            }
        }

        @JavascriptInterface
        public void onIframeSwipeSeek(final String token, final String pageUrl, final int steps) {
            final long callTime = SystemClock.uptimeMillis();
            mainHandler().post(new Runnable() {
                @Override
                public void run() {
                    if (!JsBridgeGuard.canRunPrivilegedAction(state.bridgeToken, token,
                            webView.getUrl(), pageUrl, state.lastTouchUptimeMs, callTime)) {
                        return;
                    }
                    dispatchIframeSeekKeys(webView, steps);
                }
            });
        }

        @JavascriptInterface
        public void setOrientation(final String token, final String pageUrl, final int mode) {
            final long callTime = SystemClock.uptimeMillis();
            mainHandler().post(new Runnable() {
                @Override
                public void run() {
                    if (!JsBridgeGuard.canRunPrivilegedAction(state.bridgeToken, token,
                            webView.getUrl(), pageUrl, state.lastTouchUptimeMs, callTime)) {
                        return;
                    }
                    if (!(webView.getContext() instanceof Activity)) {
                        return;
                    }
                    Activity act = (Activity) webView.getContext();
                    if (mode != 2 && state.callback != null && state.callback.isVideoFullscreen()) {
                        // 1.2.0: Velo's fullscreen player picks portrait / landscape from the real video
                        // shape; the page's fullscreenchange guess (made before the size is known) used
                        // to flip a portrait video to landscape and back.
                        return;
                    }
                    if (mode == 0) {
                        act.setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED);
                    } else if (mode == 1) {
                        act.setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE);
                    } else if (mode == 2) {
                        int cur = act.getResources().getConfiguration().orientation;
                        act.setRequestedOrientation(cur == Configuration.ORIENTATION_LANDSCAPE
                                ? ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
                                : ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE);
                    }
                }
            });
        }

        @JavascriptInterface
        public boolean openCinema(final String token, final String domSrc,
                                  final String pageUrl, final String title, final int posMs) {
            final long callTime = SystemClock.uptimeMillis();
            if (!JsBridgeGuard.canRunPrivilegedAction(state.bridgeToken, token,
                    state.pageUrl, pageUrl, state.lastTouchUptimeMs, callTime)) {
                return false;
            }
            final String resolved = resolveTabVideoStream(state, pageUrl, domSrc);
            if (TextUtils.isEmpty(resolved)) {
                return false;
            }
            mainHandler().post(new Runnable() {
                @Override
                public void run() {
                    if (!JsBridgeGuard.canRunPrivilegedAction(state.bridgeToken, token,
                            webView.getUrl(), pageUrl, state.lastTouchUptimeMs, callTime)) {
                        return;
                    }
                    boolean inc = state.callback != null && state.callback.isIncognito();
                    String ua = webView.getSettings().getUserAgentString();
                    VeloCinemaPlayerActivity.launch(webView.getContext(), resolved, refererFor(state, resolved, pageUrl), ua, title, posMs, inc);
                }
            });
            return true;
        }

        @JavascriptInterface
        public void onAudioState(final String token, final String pageUrl, final boolean active) {
            mainHandler().post(new Runnable() {
                @Override
                public void run() {
                    if (!JsBridgeGuard.canNotify(state.bridgeToken, token, webView.getUrl(), pageUrl)) {
                        return;
                    }
                    setAudibleAudio(webView, state, active);
                }
            });
        }

        @JavascriptInterface
        public void onAction(final String token, final String action, final String domSrc,
                             final String pageUrl, final String title, final int posMs) {
            act(token, action, domSrc, pageUrl, title, false);
        }

        private void act(final String token, final String action, final String domSrc,
                         final String pageUrl, final String title, final boolean fromFrame) {
            final long callTime = SystemClock.uptimeMillis();
            mainHandler().post(new Runnable() {
                @Override
                public void run() {
                    if (!JsBridgeGuard.canRunPrivilegedAction(state.bridgeToken, token,
                            webView.getUrl(), pageUrl, state.lastTouchUptimeMs, callTime)) {
                        return;
                    }
                    Context ctx = webView.getContext();
                    if (ctx == null) {
                        return;
                    }
                    boolean inc = state.callback != null && state.callback.isIncognito();
                    String ua = webView.getSettings().getUserAgentString();
                    if ("dsp".equals(action)) {
                        if (ctx instanceof Activity) {
                            VeloAudioDspSheet.show((Activity) ctx, inc, null);
                        }
                        return;
                    }
                    if ("download".equals(action)) {
                        downloadLive(ctx, webView, state, pageUrl, ua, title, inc, fromFrame ? domSrc : "");
                    }
                }
            });
        }

        private static String resolveAgainstPage(String pageUrl, String candidate) {
            if (TextUtils.isEmpty(candidate)) {
                return "";
            }
            String c = candidate.trim();
            if (c.startsWith("http://") || c.startsWith("https://")) {
                return c;
            }
            if (!TextUtils.isEmpty(pageUrl)) {
                try {
                    return new java.net.URI(pageUrl).resolve(c).toString();
                } catch (Exception e) {
                    VeloLog.w(TAG, "Relative playlist URL resolve skipped", e);
                }
            }
            return "";
        }
    }
}
