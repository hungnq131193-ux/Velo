package com.velo.browser;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.PorterDuff;
import android.net.Uri;
import android.net.http.SslError;
import android.os.Build;
import android.os.Bundle;
import android.os.Message;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.view.inputmethod.InputMethodManager;
import android.webkit.CookieManager;
import android.webkit.DownloadListener;
import android.webkit.GeolocationPermissions;
import android.webkit.JavascriptInterface;
import android.webkit.PermissionRequest;
import android.webkit.SslErrorHandler;
import android.webkit.URLUtil;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;
import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Pure native Android browser shell (`com.velo.browser`).
 * Material 3 top toolbar & overflow menu, multi-tab with live thumbnails,
 * Velo Shields adblocker, Secure DNS DoH, and True Video-Only Picture-in-Picture.
 */
public class VeloBrowserActivity extends Activity implements VeloVideoBridge.VideoUiCallback, VeloSheets.BrowserActions,
        VeloMediaFx.Host, VeloOfflinePages.Opener, VeloClearData.Host {

    private static final String TAG = "VeloBrowser";
    public static final String EXTRA_INITIAL_URL = "velo_initial_url";
    public static final String ACTION_ENTER_PIP = "com.velo.browser.action.ENTER_PIP";

    private static final int REQ_VOICE_SEARCH = 4101;
    private static final int REQ_FILE_CHOOSER = 4102;
    private static final int MAX_LIVE_WEBVIEWS_DEFAULT = 4;
    /** Phones with a large app heap keep more background tabs alive (fewer reloads on tab switch). */
    private int normalMaxLiveWebViews() {
        try {
            android.app.ActivityManager am = (android.app.ActivityManager) getSystemService(ACTIVITY_SERVICE);
            if (am != null && !am.isLowRamDevice() && am.getMemoryClass() >= 256) {
                return 6;
            }
        } catch (RuntimeException e) {
            VeloLog.w(TAG, "memory class read skipped", e);
        }
        return MAX_LIVE_WEBVIEWS_DEFAULT;
    }

    private Boolean preRasterOk;

    /**
     * 1.3.0: the page on screen keeps tiles just outside the viewport drawn, so fast flings and tab swipes do
     * not show blank areas. Only on phones with a large app heap and not while Android is short of memory;
     * background tabs always drop it.
     */
    private void setPreRaster(WebView wv, boolean on) {
        if (wv == null || Build.VERSION.SDK_INT < 23) {
            return;
        }
        if (preRasterOk == null) {
            preRasterOk = normalMaxLiveWebViews() > MAX_LIVE_WEBVIEWS_DEFAULT;
        }
        boolean want = on && preRasterOk && maxLiveWebViews() >= normalMaxLiveWebViews();
        try {
            wv.getSettings().setOffscreenPreRaster(want);
        } catch (RuntimeException e) {
            VeloLog.w(TAG, "pre-raster skipped", e);
        }
    }

    /** Live-WebView limit now: lower for a while after Android reported memory pressure. */
    private int maxLiveWebViews() {
        return memoryGuard.effectiveBudget(normalMaxLiveWebViews(), android.os.SystemClock.uptimeMillis());
    }

    private final MemoryGuard memoryGuard = new MemoryGuard();

    @Override
    public void onTrimMemory(int level) {
        super.onTrimMemory(level);
        int budget = memoryGuard.onTrim(level, normalMaxLiveWebViews(), android.os.SystemClock.uptimeMillis());
        int released = hibernateTabsDownTo(budget);
        int thumbs = 0;
        if (MemoryGuard.shouldDropThumbnails(level)
                && (tabSwitcherOverlay == null || tabSwitcherOverlay.getVisibility() != View.VISIBLE)) {
            for (int i = 0; i < tabs.size(); i++) {
                BrowserTab t = tabs.get(i);
                if (i != activeTabIndex && t.thumbnail != null && !bitmapOnScreen(t.thumbnail)) {
                    t.thumbnail = null; // not recycled: a running transition may still draw it
                    t.thumbVersion++;
                    thumbs++;
                }
            }
        }
        if (MemoryGuard.shouldTrimCaches(level)) {
            ShieldsEngine.trimMemory();
            VeloExecutors.io(new Runnable() {
                @Override
                public void run() {
                    BrowserStorage.trimMemory();
                }
            });
        } else if (level >= TRIM_MEMORY_UI_HIDDEN) {
            BrowserStorage.flushPendingAsync();
        }
        VeloLog.i(TAG, "onTrimMemory " + level + ": budget " + budget + ", released " + released
                + " tabs, " + thumbs + " thumbnails");
    }

    private final java.util.Set<String> httpAllowedHosts =
            java.util.Collections.newSetFromMap(new ConcurrentHashMap<String, Boolean>());

    protected static final class BrowserTab {
        final String id;
        volatile String url;
        volatile String title;
        boolean desktopMode;
        boolean loading;
        volatile String pendingHttpUpgradeHost;
        /** 1.2.1: requests / popups / jumps blocked for the page now shown in this tab (reset on each load). */
        final java.util.concurrent.atomic.AtomicInteger blockedThisPage = new java.util.concurrent.atomic.AtomicInteger();
        /** 1.2.1 app links: time and page host of the last tapped main-frame link (redirect chain). */
        long appTapAt;
        String appTapHost;
        WebView webView;
        String defaultMobileUa;
        boolean xhrShimAtStart;
        Bitmap thumbnail;
        /** Incremented when the (reused) thumbnail bitmap gets new pixels. */
        long thumbVersion;
        long thumbTimeMs;
        /** Last time the preview was written to disk (TabThumbStore), at most every 4 s per tab. */
        long thumbSavedMs;
        boolean thumbScrollDirty;
        /** (1.1.6) Reading progress of the page in ‰ (-1 = unknown), shown on the reading island. */
        int readPermille = -1;
        /** (1.1.7) The page {@link #readPermille} belongs to (tab.url may already point at the next page). */
        String readUrl;
        /** Page already continued at its saved place in this load ("Đọc tiếp" runs once). */
        String readResumedUrl;
        long lastUsedSeq;
        /** (1.1.6) Wall time this tab was last in front (0 = not yet), for smart tab sleep. */
        long lastUsedMs;
        String earlyCosmeticUrl;
        /** Target language while the page is shown translated (null = original). */
        String translateTarget;
        String translateSource;
        String translateDocUrl;
        boolean translateAuto;
        long translateDocUptime;
        VeloTranslator.Bridge translator;
        /** YouTube page theme reported by the page (true = dark). */
        boolean ytDark;
        /** Colour the page asks for (theme-color / header), 0 = none yet. Used by the bar tint. */
        int pageTint;
        boolean loadWatchdogArmed;
        /** Scroll position to restore once the page has loaded (undo of a closed tab). */
        int pendingScrollY;
        /** Back/forward history saved when the tab's WebView was released (hibernate, process death). */
        Bundle webState;
        /** The next load may come from the HTTP cache without revalidation (restore, not a fresh visit). */
        boolean cacheFirst;
        /** Site (registrable domain) whose "Tự dịch" the user overrode with "Xem bản gốc" in this tab. */
        String autoTranslateSuppressed;
        /** Site icon from the page (small, at most 64 px) and the host it belongs to. */
        Bitmap favicon;
        String faviconHost;
        /**
         * 1.2.4: this tab's WebView was handed to a page as its window.open() window and has not shown a
         * real address yet. It joins the tab list once the first address passed the pop-up checks.
         */
        boolean popupPending;
        /** 1.2.4: skip the "empty WebView → load tab.url" step once (the pop-up is already navigating). */
        boolean popupFresh;
        /** 1.2.4: opened by a page script: {@code window.close()} may close it and return to its opener. */
        boolean openedByScript;
        String popupOpenerId;
        String popupOpenerUrl;
        boolean popupGesture;
        boolean popupTouch;
        boolean popupBlockOn;
        /** 1.2.7: the link under the tap that opened this window (null: the tap was not on a link). */
        String popupTappedLink;
        /** 1.2.7: WebView hit-test type of that tap (EDIT_TEXT_TYPE: typing in a field). */
        int popupHitType;
        /** 1.2.7: that tap was made on the opener's current document (see isTapHijack). */
        boolean popupTapOnPage;
        /** 1.2.9: the opener's video / play was tapped just before this window opened. */
        boolean popupVideoTap;
        /** 1.2.9: that tap was the latest one (a link under it is an ad lying over the player). */
        boolean popupOnPlayer;
        /** 1.2.7: uptime when the current document started loading (taps before it were on another page). */
        long docStartUptime;
        /** 1.3.1: target page before entering accounts.google.com, reopened if sign-in hands over. */
        String preSignInUrl;

        BrowserTab(String id, String url, String title, boolean desktopMode) {
            this.id = id != null && !id.isEmpty() ? id : UUID.randomUUID().toString();
            this.url = url != null && !url.isEmpty() ? url : UrlClassifier.NTP_URL;
            this.title = title != null ? title : "";
            this.desktopMode = desktopMode;
            this.lastUsedMs = System.currentTimeMillis();
        }

        boolean isNtp() {
            return url == null || url.isEmpty() || url.startsWith("velo://newtab");
        }
    }

    private final List<BrowserTab> tabs = new ArrayList<BrowserTab>();
    private int activeTabIndex = 0;
    private long tabAccessClock = 0L;
    private boolean webViewTimersFrozen = false;

    private BrowserStorage storage;
    private FrameLayout rootStack;
    /** 1.1.8 "Đọc to trang" floating player (created on first use). */
    private VeloPageReader pageReader;
    private LinearLayout mainBarsColumn;
    private LinearLayout topToolbar;
    private LinearLayout omniboxPill;
    private ImageView homeBtn;
    private ImageView siteInfoBtn;
    private TextView omniboxText;
    private ImageView dspBarBtn;
    private ImageView videoChipBtn;
    private FrameLayout tabCounterBtn;
    private TextView tabCounterBox;
    private ImageView menuBtn;
    private ImageView pillReloadBtn;
    private View toolbarBottomDivider;
    private ProgressBar loadProgressBar;
    private LinearLayout bottomNavToolbar;
    private View bottomToolbarTopDivider;
    private ImageView navBackBtn;
    private ImageView navForwardBtn;
    // 1.1.4 Capsule Bar
    /** The address capsule with the load-progress ring laid over its border. */
    private FrameLayout capsuleFrame;
    private FrameLayout omniboxTextHolder;
    /** The neighbour tab's host, sliding in during a tab swipe. */
    private TextView omniboxGhostText;
    private CapsuleBar.TabDots tabDots;
    private CapsuleBar.Ring pillRing;
    /** [count | +] split button. */
    private LinearLayout tabSplitBtn;
    private android.graphics.drawable.GradientDrawable tabSplitShape;
    private View tabSplitDivider;
    private ImageView newTabBtn;
    private String siteBadgeKey = "";
    private CapsuleBar.Island readingIsland;
    private CapsuleBar.MediaDeck mediaIslandDeck;
    private boolean barsAutoHiddenForIsland = false;
    private boolean imeKeyboardVisible = false;
    private TabCarousel tabCarousel;
    private TabStrip tabStrip;
    private PlusMenu plusMenu;
    /** The progress bar is the ring over the capsule (false: the 2 dp strip of YouTube app mode). */
    private boolean progressInCapsule = false;
    private boolean activityResumed = false;
    private boolean activityStopped = false;
    private boolean justLeftPip = false;
    private final List<Runnable> pipResumeTasks = new ArrayList<Runnable>();

    boolean isActivityResumed() {
        return activityResumed;
    }

    boolean isActivityStopped() {
        return activityStopped;
    }

    private LinearLayout findBar;
    private TranslateBar translateBar;
    private FrameLayout ytStatusSpacer;
    private ImageView ytSearchBtn;
    private ImageView ytDspBtn;
    private LinearLayout dspAutoPill;
    private ImageView dspAutoPillIcon;
    private TextView dspAutoPillLabel;
    private String dspPillDismissedHost = "";
    private boolean ytModeApplied = false;
    private EditText findInput;
    private TextView findCountTv;
    private ImageView findPrevBtn;
    private ImageView findNextBtn;
    private ImageView findCloseBtn;

    private FrameLayout viewportContainer;
    private PullToRefreshLayout swipeRefreshLayout;
    private NewTabPageView ntpView;
    private FullscreenVideoLayer fullscreenVideoContainer;
    private View activeCustomVideoView;
    private WebChromeClient.CustomViewCallback activeCustomVideoCallback;

    private TabSwitcherView tabSwitcherOverlay;
    private OmniboxOverlay omniboxOverlay;
    private ValueCallback<Uri[]> pendingFileCallback;
    private boolean pipReceiverRegistered = false;
    private volatile boolean pipSessionFromFullscreen = false;
    private int appliedToolbarBottomState = -1;
    private int lastUiNightMode = -1;
    /** WebView size (px) in the normal window; the page keeps exactly this layout inside PiP. */
    private int pipLayoutWidthPx = 0;
    private int pipLayoutHeightPx = 0;
    private boolean pipWebViewScaled = false;
    /**
     * Inline-video PiP shows the video by cropping + scaling the untouched WebView: the page never sees
     * a resize or a DOM change, so players keep running without re-layout/re-init hitches.
     */
    private boolean pipCropMode = false;
    /** Video area in WebView-local px shown in crop mode (null = not known yet). */
    private android.graphics.Rect pipCropRect = null;
    /** PiP that started from a fullscreen video falls back to the injected-CSS isolation. */
    private boolean pipIsolationMode = false;

    private final BroadcastReceiver pipControlReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (intent == null) {
                return;
            }
            BrowserTab cur = activeTab();
            // 1.2.0: from fullscreen the video often lives in a site's iframe the page script cannot
            // reach; Velo's player can, so the PiP buttons go to it.
            if (activeCustomVideoView != null && fullscreenVideoContainer != null
                    && fullscreenVideoContainer.pipAction(intent.getAction())) {
                if (cur != null && cur.webView != null) {
                    VeloVideoBridge.notePipPlaying(VeloBrowserActivity.this, cur.webView,
                            fullscreenVideoContainer.isPlayingNow());
                }
                return;
            }
            if (cur != null && cur.webView != null) {
                VeloVideoBridge.handlePipControlBroadcast(VeloBrowserActivity.this, cur.webView, intent.getAction());
            }
        }
    };

    protected boolean isIncognitoMode() {
        return false;
    }

    @Override
    public final boolean isIncognito() {
        return isIncognitoMode();
    }

    @Override
    public final boolean isVideoFullscreen() {
        return activeCustomVideoView != null;
    }

    private int createdThemeMode = 0;
    /** Whether the bars were built with action light on ("Hiệu ứng ánh sáng động" / motion level). */
    private boolean appliedPhoton = false;

    /**
     * The in-app theme choice (Sáng/Tối) also becomes the activity's night mode, so web pages see the
     * same prefers-color-scheme as the browser UI instead of the system setting.
     */
    @Override
    protected void attachBaseContext(Context base) {
        super.attachBaseContext(base);
        int mode = VeloConfig.getThemeMode(base);
        if (mode == 1 || mode == 2) {
            Configuration c = new Configuration();
            c.fontScale = 0f;
            int cur = base.getResources().getConfiguration().uiMode;
            c.uiMode = (cur & ~Configuration.UI_MODE_NIGHT_MASK)
                    | (mode == 2 ? Configuration.UI_MODE_NIGHT_YES : Configuration.UI_MODE_NIGHT_NO);
            try {
                applyOverrideConfiguration(c);
            } catch (IllegalStateException e) {
                VeloLog.w(TAG, "Theme override skipped", e);
            }
        }
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        createdThemeMode = VeloConfig.getThemeMode(this);
        lastUiNightMode = getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK;
        requestWindowFeature(Window.FEATURE_NO_TITLE);
        VeloTheme.setThemeMode(VeloConfig.getThemeMode(this));
        ShieldsEngine.init(this);
        installServiceWorkerAdBlocking();
        if (!isIncognitoMode()) {
            VeloDnsVpnService.ensureStartedOnLaunch(this);
        }
        VeloUnblock.init(this, isIncognitoMode()); // 1.2.8: sites the network blocks go through Velo's proxy
        storage = new BrowserStorage(getFilesDir());
        VeloMediaFx.attachHost(this, this);
        if (!isIncognitoMode()) {
            VeloClearData.onBrowserCreate(this, this); // 1.3.0: "Xoá khi thoát" Android did not let run
        }

        // Window background = Velo background, so a cold start or theme switch never flashes white.
        getWindow().setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(VeloTheme.bg(this, isIncognitoMode())));
        VeloConfig.initToolbarDefaults(this, isFreshInstall()); // 1.3.0: new installs start with the bar at the bottom
        buildBrowserBars();
        setContentView(rootStack);
        VeloMotion.consumeThemeFade(this);
        VeloPlayFx.consumeEclipse(this); // 1.1.7: incognito opens out of the night
        applyToolbarPlacement();
        // 1.3.0: the address editor is built once the first frame is up (it is only needed on a tap)
        android.os.Looper.myQueue().addIdleHandler(new android.os.MessageQueue.IdleHandler() {
            @Override
            public boolean queueIdle() {
                if (!isFinishing() && !isDestroyed()) {
                    omniboxOverlay.preload();
                }
                return false;
            }
        });
        rootStack.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (!isFinishing() && !isDestroyed()) {
                    maybeOfferBottomBar();
                }
            }
        }, 1500L);
        // 1.3.0: cold-start time to the first drawn frame (Cài đặt › Tốc độ mở ứng dụng)
        final android.view.ViewTreeObserver.OnDrawListener[] firstDraw = new android.view.ViewTreeObserver.OnDrawListener[1];
        firstDraw[0] = new android.view.ViewTreeObserver.OnDrawListener() {
            @Override
            public void onDraw() {
                rootStack.post(new Runnable() {
                    @Override
                    public void run() {
                        if (firstDraw[0] != null) {
                            rootStack.getViewTreeObserver().removeOnDrawListener(firstDraw[0]);
                            firstDraw[0] = null;
                            VeloStartupStats.onFirstFrame(VeloBrowserActivity.this);
                        }
                    }
                });
            }
        };
        rootStack.getViewTreeObserver().addOnDrawListener(firstDraw[0]);
        registerPipReceiver();
        VeloVideoBridge.syncBrowserPipState(this, null, null);

        pendingTabStates = savedInstanceState != null && !isIncognitoMode()
                ? savedInstanceState.getBundle(KEY_TAB_STATES) : null;
        pendingActiveTabId = savedInstanceState != null ? savedInstanceState.getString(KEY_ACTIVE_TAB_ID) : null;
        // A recreated activity gets its original launch intent again: that link was already opened.
        restoreOrInitTabs(savedInstanceState != null ? null : getIntent());
        pendingTabStates = null;
        if (savedInstanceState == null && !isIncognitoMode()) {
            VeloHomeShortcut.offerOnce(this);
            offerCrashReport();
        } else {
            VeloHomeShortcut.applyTaskIcon(this);
        }
    }

    /** After a crash, the next start offers to share the saved report (nothing is sent automatically). */
    private void offerCrashReport() {
        VeloExecutors.io(new Runnable() {
            @Override
            public void run() {
                final String report = VeloCrashLog.takePendingReport(VeloBrowserActivity.this);
                if (report == null || report.isEmpty()) {
                    return;
                }
                VeloExecutors.mainDelayed(new Runnable() {
                    @Override
                    public void run() {
                        if (isFinishing()) {
                            return;
                        }
                        new android.app.AlertDialog.Builder(VeloBrowserActivity.this)
                                .setTitle("Velo vừa gặp sự cố")
                                .setMessage("Lần dùng trước Velo bị dừng đột ngột. Gửi báo cáo lỗi (chỉ gồm thông tin "
                                        + "kỹ thuật, không có lịch sử duyệt web) để lỗi được sửa nhanh hơn?")
                                .setPositiveButton("Gửi báo cáo", new android.content.DialogInterface.OnClickListener() {
                                    @Override
                                    public void onClick(android.content.DialogInterface d, int w) {
                                        Intent send = new Intent(Intent.ACTION_SEND);
                                        send.setType("text/plain");
                                        send.putExtra(Intent.EXTRA_SUBJECT, "Velo - báo cáo lỗi");
                                        send.putExtra(Intent.EXTRA_TEXT, report);
                                        try {
                                            startActivity(Intent.createChooser(send, "Gửi báo cáo lỗi"));
                                        } catch (RuntimeException e) {
                                            VeloLog.w(TAG, "share crash report failed", e);
                                        }
                                    }
                                })
                                .setNegativeButton("Bỏ qua", null)
                                .show();
                    }
                }, 1200L);
            }
        });
    }

    private static boolean serviceWorkerClientInstalled = false;

    /**
     * Requests made by a site's Service Worker never reach {@code WebViewClient.shouldInterceptRequest},
     * so without this client ads/trackers fetched through a Service Worker were never blocked.
     */
    private static void installServiceWorkerAdBlocking() {
        if (serviceWorkerClientInstalled || Build.VERSION.SDK_INT < Build.VERSION_CODES.N) {
            return;
        }
        try {
            android.webkit.ServiceWorkerController.getInstance().setServiceWorkerClient(
                    new android.webkit.ServiceWorkerClient() {
                        @Override
                        public WebResourceResponse shouldInterceptRequest(WebResourceRequest request) {
                            if (request == null || request.getUrl() == null || request.isForMainFrame()) {
                                return null;
                            }
                            if (ShieldsEngine.shouldBlockRequest(request, null)) {
                                return ShieldsEngine.createBlockedResponse(request);
                            }
                            return null;
                        }
                    });
            serviceWorkerClientInstalled = true;
        } catch (RuntimeException e) {
            VeloLog.w(TAG, "Service Worker ad-block client unavailable", e);
        }
    }

    private void registerPipReceiver() {
        IntentFilter f = new IntentFilter();
        f.addAction(VeloVideoBridge.ACTION_PIP_PLAY_PAUSE);
        f.addAction(VeloVideoBridge.ACTION_PIP_REWIND);
        f.addAction(VeloVideoBridge.ACTION_PIP_FORWARD);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(pipControlReceiver, f, Context.RECEIVER_NOT_EXPORTED);
        } else {
            registerReceiver(pipControlReceiver, f);
        }
        pipReceiverRegistered = true;
    }

    private void buildBrowserBars() {
        final boolean inc = isIncognitoMode();
        updateSystemBars();

        rootStack = new FrameLayout(this);
        rootStack.setBackgroundColor(VeloTheme.bg(this, inc));
        rootStack.getViewTreeObserver().addOnGlobalLayoutListener(new android.view.ViewTreeObserver.OnGlobalLayoutListener() {
            private final android.graphics.Rect visRect = new android.graphics.Rect();

            @Override
            public void onGlobalLayout() {
                if (rootStack == null) {
                    return;
                }
                View rv = rootStack.getRootView();
                if (rv == null || rv.getHeight() <= 0) {
                    return;
                }
                rootStack.getWindowVisibleDisplayFrame(visRect);
                boolean ime = (rv.getHeight() - visRect.bottom) > rv.getHeight() * 0.15f;
                if (ime != imeKeyboardVisible) {
                    imeKeyboardVisible = ime;
                    refreshIslandVisibility();
                }
            }
        });

        mainBarsColumn = new LinearLayout(this);
        mainBarsColumn.setOrientation(LinearLayout.VERTICAL);

        // 1. 56dp Top Toolbar
        topToolbar = new LinearLayout(this);
        topToolbar.setTag("velo_top_toolbar");
        topToolbar.setOrientation(LinearLayout.HORIZONTAL);
        topToolbar.setGravity(Gravity.CENTER_VERTICAL);
        topToolbar.setMinimumHeight(dp(52));
        topToolbar.setPadding(dp(4), dp(6), dp(4), dp(6));

        homeBtn = new ImageView(this);
        int hp = dp(10);
        homeBtn.setPadding(hp, hp, hp, hp);
        homeBtn.setContentDescription("Trang chủ");
        homeBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openUrlInCurrentTab(UrlClassifier.NTP_URL);
            }
        });
        topToolbar.addView(homeBtn, new LinearLayout.LayoutParams(dp(44), dp(44)));

        // 40dp Omnibox Pill
        omniboxPill = new LinearLayout(this);
        omniboxPill.setTag("velo_omnibox_pill");
        omniboxPill.setOrientation(LinearLayout.HORIZONTAL);
        omniboxPill.setGravity(Gravity.CENTER_VERTICAL);
        omniboxPill.setMinimumHeight(dp(40));
        omniboxPill.setPadding(dp(5), 0, dp(3), 0);

        siteInfoBtn = new ImageView(this);
        int sip = dp(6);
        siteInfoBtn.setPadding(sip, sip, sip, sip);
        siteInfoBtn.setContentDescription("Thông tin trang");
        siteInfoBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                BrowserTab cur = activeTab();
                if (cur == null || cur.isNtp()) {
                    openOmniboxEditor();
                } else {
                    VeloSheets.showSiteInfoSheet(VeloBrowserActivity.this, cur.url, inc, VeloBrowserActivity.this);
                }
            }
        });
        omniboxPill.addView(siteInfoBtn, new LinearLayout.LayoutParams(dp(32), dp(32)));

        // host (bold, start-aligned) over the tab position dots; the neighbour's host slides in on a swipe
        omniboxText = VeloTheme.text(this, "Tìm kiếm hoặc nhập địa chỉ web", 14.5f,
                VeloTheme.textSecondary(this, inc), true);
        omniboxText.setTag("velo_omnibox_text");
        omniboxText.setSingleLine(true);
        omniboxText.setEllipsize(TextUtils.TruncateAt.END);
        omniboxText.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        omniboxText.setIncludeFontPadding(false);
        omniboxGhostText = VeloTheme.text(this, "", 14.5f, VeloTheme.textPrimary(this, inc), true);
        omniboxGhostText.setSingleLine(true);
        omniboxGhostText.setEllipsize(TextUtils.TruncateAt.END);
        omniboxGhostText.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        omniboxGhostText.setIncludeFontPadding(false);
        omniboxGhostText.setVisibility(View.INVISIBLE);
        omniboxGhostText.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        omniboxTextHolder = new FrameLayout(this);
        omniboxTextHolder.setClipChildren(true);
        omniboxTextHolder.addView(omniboxText, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER_VERTICAL));
        omniboxTextHolder.addView(omniboxGhostText, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER_VERTICAL));
        tabDots = new CapsuleBar.TabDots(this);
        LinearLayout addressColumn = new LinearLayout(this);
        addressColumn.setOrientation(LinearLayout.VERTICAL);
        addressColumn.setGravity(Gravity.CENTER_VERTICAL);
        addressColumn.setPadding(dp(6), 0, dp(4), 0);
        addressColumn.addView(omniboxTextHolder, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        LinearLayout.LayoutParams dotsLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        dotsLp.topMargin = dp(4);
        addressColumn.addView(tabDots, dotsLp);
        omniboxPill.addView(addressColumn, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        // 1.2.1: Auto-detected DSP Sound Tuning Chip inside Omnibox (surfaces on audio/video or when DSP is ON)
        dspBarBtn = new ImageView(this);
        dspBarBtn.setTag("velo_dsp_chip");
        dspBarBtn.setContentDescription("Chỉnh âm XDPER DSP");
        dspBarBtn.setVisibility(View.GONE);
        dspBarBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openAudioDspStudio();
            }
        });
        LinearLayout.LayoutParams dspLp = new LinearLayout.LayoutParams(dp(30), dp(30));
        dspLp.rightMargin = dp(3);
        omniboxPill.addView(dspBarBtn, dspLp);

        // Contextual Video Chip inside Omnibox (appears only when video detected on active tab)
        videoChipBtn = new ImageView(this);
        videoChipBtn.setTag("velo_video_chip");
        videoChipBtn.setContentDescription("Video trên trang");
        videoChipBtn.setVisibility(View.GONE);
        videoChipBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                BrowserTab cur = activeTab();
                VeloVideoBridge.showVideoActionSheet(
                        VeloBrowserActivity.this,
                        cur != null ? cur.webView : null,
                        activeCustomVideoView);
            }
        });
        omniboxPill.addView(videoChipBtn, new LinearLayout.LayoutParams(dp(30), dp(30)));

        // Reload / stop inside the address pill (one tap, no menu trip)
        pillReloadBtn = new ImageView(this);
        pillReloadBtn.setTag("velo_pill_reload");
        int prp = dp(8);
        pillReloadBtn.setPadding(prp, prp, prp, prp);
        pillReloadBtn.setContentDescription("Tải lại");
        pillReloadBtn.setVisibility(View.GONE);
        pillReloadBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                BrowserTab cur = activeTab();
                if (cur == null || cur.webView == null || cur.isNtp()) {
                    return;
                }
                if (cur.loading) {
                    cur.webView.stopLoading();
                    cur.loading = false;
                    loadProgressBar.setVisibility(View.GONE);
                    refreshToolbarForActiveTab();
                } else {
                    reloadCurrentTab();
                }
            }
        });
        omniboxPill.addView(pillReloadBtn, new LinearLayout.LayoutParams(dp(32), dp(32)));
        omniboxPill.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openOmniboxEditor();
            }
        });
        // hold the address: this tab's back / forward history
        omniboxPill.setOnLongClickListener(new View.OnLongClickListener() {
            @Override
            public boolean onLongClick(View v) {
                return showTabHistory();
            }
        });

        // capsule = address pill + the load-progress ring drawn over its border
        capsuleFrame = new FrameLayout(this);
        capsuleFrame.setTag("velo_capsule");
        capsuleFrame.addView(omniboxPill, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        LinearLayout.LayoutParams pillLp = new LinearLayout.LayoutParams(0, dp(44), 1f);
        pillLp.leftMargin = dp(2);
        pillLp.rightMargin = dp(4);
        topToolbar.addView(capsuleFrame, pillLp);

        // Rounded-Square Tab Counter `[1]`
        tabCounterBtn = new FrameLayout(this);
        tabCounterBtn.setTag("velo_tab_switcher_btn");
        tabCounterBtn.setContentDescription("Chuyển tab");
        tabCounterBox = VeloTheme.text(this, "1", 10.5f, VeloTheme.textPrimary(this, inc), true);
        tabCounterBox.setGravity(Gravity.CENTER);
        FrameLayout.LayoutParams boxLp = new FrameLayout.LayoutParams(dp(19), dp(19), Gravity.CENTER);
        tabCounterBtn.addView(tabCounterBox, boxLp);
        tabCounterBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showTabSwitcher();
            }
        });
        tabCounterBtn.setOnLongClickListener(new View.OnLongClickListener() {
            @Override
            public boolean onLongClick(View v) {
                showTabQuickMenu();
                return true;
            }
        });
        // [count | +]: the tab count opens the switcher, "+" opens a new tab (hold: more ways to open one)
        newTabBtn = new ImageView(this);
        newTabBtn.setTag("velo_new_tab_btn");
        int ntp = dp(10);
        newTabBtn.setPadding(ntp, ntp, ntp, ntp);
        newTabBtn.setContentDescription("Tab mới");
        newTabBtn.setImageDrawable(VeloIcons.stroke(this, VeloIcons.PLUS, 20, Color.WHITE));
        newTabBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openNewTab();
            }
        });
        newTabBtn.setOnLongClickListener(new View.OnLongClickListener() {
            @Override
            public boolean onLongClick(View v) {
                showPlusMenu(v);
                return true;
            }
        });
        newTabBtn.setOnTouchListener(new View.OnTouchListener() {
            @Override
            public boolean onTouch(View v, MotionEvent ev) {
                int a = ev.getActionMasked();
                if (VeloMotion.spatial(v.getContext())) {
                    if (a == MotionEvent.ACTION_DOWN) {
                        v.animate().withEndAction(null).scaleX(VeloMotion.PRESS_SCALE).scaleY(VeloMotion.PRESS_SCALE)
                                .setDuration(VeloMotion.PRESS_MS).setInterpolator(VeloMotion.DECELERATE)
                                .setStartDelay(0).start();
                    } else if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL) {
                        v.animate().withEndAction(null).scaleX(1f).scaleY(1f)
                                .setDuration(VeloMotion.PRESS_MS).setInterpolator(VeloMotion.DECELERATE)
                                .setStartDelay(0).start();
                    }
                }
                // after the long press the same finger slides onto an item and lifts to pick it
                PlusMenu m = plusMenu;
                if (m != null && m.isShowing()) {
                    if (a == MotionEvent.ACTION_MOVE) {
                        m.onDrag(ev);
                    } else if (a == MotionEvent.ACTION_UP) {
                        m.onRelease(ev);
                    }
                }
                return false;
            }
        });
        tabSplitBtn = new LinearLayout(this);
        tabSplitBtn.setTag("velo_tab_split");
        tabSplitBtn.setOrientation(LinearLayout.HORIZONTAL);
        tabSplitBtn.setGravity(Gravity.CENTER_VERTICAL);
        tabSplitShape = new android.graphics.drawable.GradientDrawable();
        tabSplitShape.setCornerRadius(dp(20));
        tabSplitBtn.setBackground(tabSplitShape);
        tabSplitBtn.addView(tabCounterBtn, new LinearLayout.LayoutParams(dp(40), dp(40)));
        tabSplitDivider = new View(this);
        LinearLayout.LayoutParams divLp = new LinearLayout.LayoutParams(Math.max(1, dp(1)), dp(20));
        tabSplitBtn.addView(tabSplitDivider, divLp);
        tabSplitBtn.addView(newTabBtn, new LinearLayout.LayoutParams(dp(42), dp(40)));
        topToolbar.addView(tabSplitBtn, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(40)));

        // 3-Dot Vertical Overflow Button `⋮`
        menuBtn = new ImageView(this);
        menuBtn.setTag("velo_menu_btn");
        int mp = dp(9);
        menuBtn.setPadding(mp, mp, mp, mp);
        menuBtn.setContentDescription("Tùy chọn khác");
        menuBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openOverflowMenu();
            }
        });
        topToolbar.addView(menuBtn, new LinearLayout.LayoutParams(dp(40), dp(44)));

        mainBarsColumn.addView(topToolbar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        toolbarBottomDivider = new View(this);
        mainBarsColumn.addView(toolbarBottomDivider, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 1));

        // 2dp Blue Horizontal Progress Bar
        loadProgressBar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        loadProgressBar.setMax(100);
        loadProgressBar.setVisibility(View.GONE);
        mainBarsColumn.addView(loadProgressBar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(2)));

        // Find-in-page bar (hidden until requested)
        buildFindInPageBar();
        mainBarsColumn.addView(findBar);
        buildTranslateBar();
        ytStatusSpacer = new FrameLayout(this);
        ytStatusSpacer.setTag("velo_yt_status_spacer");

        // Main Viewport with M3 Pull-to-Refresh (NTP or active tab's WebView)
        swipeRefreshLayout = new PullToRefreshLayout(this);
        swipeRefreshLayout.setCallback(new PullToRefreshLayout.Callback() {
            @Override
            public boolean canStartRefresh() {
                BrowserTab cur = activeTab();
                return cur != null && !cur.isNtp() && cur.webView != null
                        && cur.webView.getVisibility() == View.VISIBLE
                        && activeCustomVideoView == null
                        && !isInPipCompat() && !pipSessionFromFullscreen
                        && !ytModeApplied;
            }

            @Override
            public boolean canActiveContentScrollUp() {
                BrowserTab cur = activeTab();
                return cur == null || cur.webView == null
                        || cur.webView.getScrollY() > 0
                        || cur.webView.canScrollVertically(-1);
            }

            @Override
            public void onRefreshTriggered() {
                reloadCurrentTab();
            }
        });
        swipeRefreshLayout.setShieldCounter(new PullToRefreshLayout.ShieldCounter() {
            @Override
            public int blockedHere() {
                BrowserTab cur = activeTab();
                return cur == null || cur.isNtp() ? 0 : cur.blockedThisPage.get();
            }
        });
        viewportContainer = swipeRefreshLayout;
        ntpView = new NewTabPageView(this, inc, storage, new NewTabPageView.Listener() {
            @Override
            public void onOpenSearchOverlay() {
                openOmniboxEditor();
            }

            @Override
            public void onOpenVoiceSearch() {
                launchVoiceSearch();
            }

            @Override
            public void onOpenAssistant() {
                VeloAssistantActivity.launch(VeloBrowserActivity.this, true);
            }

            @Override
            public void onOpenUrl(String url) {
                openUrlInCurrentTab(url);
            }

            @Override
            public void onOpenShields() {
                VeloShieldsActivity.launch(VeloBrowserActivity.this, null);
            }

            @Override
            public void onOpenDns() {
                VeloSecureDnsActivity.launch(VeloBrowserActivity.this);
            }

            @Override
            public void onSwitchToNormal() {
                switchToNormalTabs();
            }

            @Override
            public boolean isSearchOverlayOpen() {
                return (omniboxOverlay != null && omniboxOverlay.getVisibility() == View.VISIBLE)
                        || (tabSwitcherOverlay != null && tabSwitcherOverlay.getVisibility() == View.VISIBLE);
            }
        });
        viewportContainer.addView(ntpView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        mainBarsColumn.addView(viewportContainer, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        viewportContainer.addOnLayoutChangeListener(new View.OnLayoutChangeListener() {
            @Override
            public void onLayoutChange(View v, int l, int t, int r, int b, int ol, int ot, int or, int ob) {
                if (activityResumed && !isInPipCompat() && !pipWebViewScaled && !pipCropMode) {
                    BrowserTab cur = activeTab();
                    if (cur != null && cur.webView != null && cur.webView.getWidth() > 0
                            && cur.webView.getHeight() > 0) {
                        pipLayoutWidthPx = cur.webView.getWidth();
                        pipLayoutHeightPx = cur.webView.getHeight();
                    }
                }
                if (pipCropMode && isInPipCompat()) {
                    applyPipWebViewScaling();
                } else if ((pipWebViewScaled || isInPipCompat()) && ((r - l) != (or - ol) || (b - t) != (ob - ot))) {
                    v.post(new Runnable() {
                        @Override
                        public void run() {
                            applyPipWebViewScaling();
                        }
                    });
                }
            }
        });

        bottomToolbarTopDivider = new View(this);
        bottomNavToolbar = new LinearLayout(this);
        bottomNavToolbar.setTag("velo_bottom_nav_toolbar");
        bottomNavToolbar.setOrientation(LinearLayout.HORIZONTAL);
        bottomNavToolbar.setGravity(Gravity.CENTER_VERTICAL);
        bottomNavToolbar.setMinimumHeight(dp(50));
        bottomNavToolbar.setPadding(dp(4), dp(2), dp(4), dp(2));

        navBackBtn = new ImageView(this);
        int nbp = dp(11);
        navBackBtn.setPadding(nbp, nbp, nbp, nbp);
        navBackBtn.setContentDescription("Quay lại trang trước");
        navBackBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                BrowserTab cur = activeTab();
                if (cur != null && !cur.isNtp()) {
                    if (cur.webView != null && cur.webView.canGoBack()) {
                        cur.webView.goBack();
                    } else {
                        openUrlInCurrentTab(UrlClassifier.NTP_URL);
                    }
                    refreshToolbarForActiveTab();
                }
            }
        });

        // 1.3.0: hold Back = this tab's history (same list as holding the address)
        navBackBtn.setOnLongClickListener(new View.OnLongClickListener() {
            @Override
            public boolean onLongClick(View v) {
                v.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS);
                return showTabHistory();
            }
        });

        navForwardBtn = new ImageView(this);
        navForwardBtn.setPadding(nbp, nbp, nbp, nbp);
        navForwardBtn.setContentDescription("Tiến tới trang sau");
        navForwardBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                BrowserTab cur = activeTab();
                if (cur != null && cur.webView != null && cur.webView.canGoForward()) {
                    cur.webView.goForward();
                    refreshToolbarForActiveTab();
                }
            }
        });

        rootStack.addView(mainBarsColumn, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // Dedicated Fullscreen Video Container (100% pure video for WebChromeClient.onShowCustomView, Swipe-Seek & PiP)
        // Fullscreen web video: brightness / volume / seek gestures, double-tap seek, lock, rotate, speed
        fullscreenVideoContainer = new FullscreenVideoLayer(this, new FullscreenVideoLayer.Host() {
            @Override
            public WebView activeWebView() {
                BrowserTab cur = activeTab();
                return cur != null ? cur.webView : null;
            }

            @Override
            public void exitFullscreen() {
                exitVideoFullscreen();
            }

            @Override
            public void enterPip() {
                BrowserTab cur = activeTab();
                VeloVideoBridge.enterVideoOnlyPip(VeloBrowserActivity.this, cur != null ? cur.webView : null,
                        activeCustomVideoView, false);
            }

            @Override
            public void downloadVideo() {
                BrowserTab cur = activeTab();
                VeloVideoBridge.downloadFromPlayer(cur != null ? cur.webView : null);
            }
        });
        fullscreenVideoContainer.setBackgroundColor(Color.BLACK);
        fullscreenVideoContainer.setVisibility(View.GONE);
        fullscreenVideoContainer.addOnLayoutChangeListener(new View.OnLayoutChangeListener() {
            @Override
            public void onLayoutChange(View v, int l, int t, int r, int b, int ol, int ot, int or, int ob) {
                if (activeCustomVideoView != null && (r - l) > 48 && (b - t) > 36
                        && ((r - l) != (or - ol) || (b - t) != (ob - ot))) {
                    BrowserTab cur = activeTab();
                    VeloVideoBridge.syncBrowserPipState(VeloBrowserActivity.this,
                            cur != null ? cur.webView : null, activeCustomVideoView);
                }
            }
        });
        rootStack.addView(fullscreenVideoContainer, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // YouTube app mode: the address bar is hidden, so the bottom bar also offers search / address entry
        ytSearchBtn = new ImageView(this);
        ytSearchBtn.setTag("velo_yt_search_btn");
        int ysp = dp(11);
        ytSearchBtn.setPadding(ysp, ysp, ysp, ysp);
        ytSearchBtn.setContentDescription("Tìm kiếm hoặc nhập địa chỉ");
        ytSearchBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openOmniboxEditor();
            }
        });
        ytDspBtn = new ImageView(this);
        ytDspBtn.setTag("velo_yt_dsp_btn");
        ytDspBtn.setPadding(ysp, ysp, ysp, ysp);
        ytDspBtn.setContentDescription("Chỉnh âm XDPER DSP");
        ytDspBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openAudioDspStudio();
            }
        });

        // Full-screen Tab Switcher Overlay
        tabSwitcherOverlay = new TabSwitcherView(this, inc, new TabSwitcherView.Listener() {
            @Override
            public void onSelectTab(int index) {
                selectTabFromSwitcher(index);
            }

            @Override
            public void onCloseTab(int index) {
                closeTabAt(index);
                if (tabs.isEmpty()) {
                    if (isIncognitoMode()) {
                        wipeIncognitoAndFinish();
                        return;
                    }
                    createNewTab(UrlClassifier.NTP_URL, true);
                    hideTabSwitcher();
                } else {
                    refreshTabSwitcherCards();
                }
            }

            @Override
            public void onNewTab() {
                hideTabSwitcher();
                createNewTab(UrlClassifier.NTP_URL, true);
            }

            @Override
            public void onSwitchBrowserMode(boolean targetIncognito) {
                tabSwitcherOverlay.setVisibility(View.GONE);
                if (targetIncognito && !isIncognitoMode()) {
                    openIncognitoWithEclipse();
                } else if (!targetIncognito && isIncognitoMode()) {
                    switchToNormalTabs();
                }
            }

            @Override
            public void onCloseAllTabs() {
                closeAllTabs();
                hideTabSwitcher();
            }

            @Override
            public void onDismissSwitcher() {
                hideTabSwitcher();
            }
        });
        tabSwitcherOverlay.setVisibility(View.GONE);
        rootStack.addView(tabSwitcherOverlay, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // Full-screen Omnibox Search Overlay
        omniboxOverlay = new OmniboxOverlay(this, inc, storage, new OmniboxOverlay.Listener() {
            @Override
            public void onSubmitInput(String rawInput) {
                openUserTypedInput(rawInput);
            }

            @Override
            public void onVoiceSearchRequested() {
                launchVoiceSearch();
            }

            @Override
            public void onDismissOverlay() {
                // Returned to active tab: the NTP light layers come back
                if (ntpView != null) {
                    ntpView.warpIn();
                }
                if (rootStack != null) {
                    rootStack.post(islandSyncRunnable);
                }
                barsHider().pageSettled(); // 1.3.0: page box sized while still, not at the next scroll
            }
        });
        omniboxOverlay.setVisibility(View.GONE);
        rootStack.addView(omniboxOverlay, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        applyThemeColorsToBars();
    }

    private void buildFindInPageBar() {
        boolean inc = isIncognitoMode();
        findBar = new LinearLayout(this);
        findBar.setOrientation(LinearLayout.HORIZONTAL);
        findBar.setGravity(Gravity.CENTER_VERTICAL);
        findBar.setMinimumHeight(dp(46));
        findBar.setPadding(dp(12), dp(4), dp(8), dp(4));
        findBar.setVisibility(View.GONE);

        findInput = new EditText(this);
        findInput.setHint("Tìm trong trang");
        findInput.setSingleLine(true);
        findInput.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f);
        findInput.setBackgroundColor(Color.TRANSPARENT);
        findInput.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
            }

            @Override
            public void afterTextChanged(Editable s) {
                BrowserTab cur = activeTab();
                if (cur != null && cur.webView != null) {
                    String q = s != null ? s.toString() : "";
                    if (q.isEmpty()) {
                        cur.webView.clearMatches();
                        findCountTv.setText("0/0");
                    } else {
                        cur.webView.findAllAsync(q);
                    }
                }
            }
        });
        findBar.addView(findInput, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        findCountTv = VeloTheme.text(this, "0/0", 12.5f, VeloTheme.textSecondary(this, inc), false);
        findCountTv.setPadding(dp(8), 0, dp(8), 0);
        findBar.addView(findCountTv);

        findPrevBtn = new ImageView(this);
        findPrevBtn.setImageDrawable(VeloIcons.stroke(this, VeloIcons.CHEVRON_UP, 18, VeloTheme.textPrimary(this, inc)));
        int p = dp(8);
        findPrevBtn.setPadding(p, p, p, p);
        findPrevBtn.setContentDescription("Kết quả trước");
        findPrevBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                BrowserTab cur = activeTab();
                if (cur != null && cur.webView != null) cur.webView.findNext(false);
            }
        });
        findBar.addView(findPrevBtn, new LinearLayout.LayoutParams(dp(36), dp(36)));

        findNextBtn = new ImageView(this);
        findNextBtn.setImageDrawable(VeloIcons.stroke(this, VeloIcons.CHEVRON_DOWN, 18, VeloTheme.textPrimary(this, inc)));
        findNextBtn.setPadding(p, p, p, p);
        findNextBtn.setContentDescription("Kết quả tiếp theo");
        findNextBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                BrowserTab cur = activeTab();
                if (cur != null && cur.webView != null) cur.webView.findNext(true);
            }
        });
        findBar.addView(findNextBtn, new LinearLayout.LayoutParams(dp(36), dp(36)));

        findCloseBtn = new ImageView(this);
        findCloseBtn.setImageDrawable(VeloIcons.stroke(this, VeloIcons.CLOSE, 18, VeloTheme.textPrimary(this, inc)));
        findCloseBtn.setPadding(p, p, p, p);
        findCloseBtn.setContentDescription("Đóng tìm trong trang");
        findCloseBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                closeFindInPage();
            }
        });
        findBar.addView(findCloseBtn, new LinearLayout.LayoutParams(dp(36), dp(36)));
    }

    /** What the bar colours depend on (1.3.0: the full restyle + New Tab page rebuild only when it changes). */
    private String barThemeKey() {
        boolean inc = isIncognitoMode();
        return inc + "|" + VeloTheme.isDark(this, inc) + "|" + VeloTheme.accent(this, inc) + "|"
                + VeloActionLight.enabled(this) + "|" + VeloConfig.getMotionMode(this);
    }

    private String appliedBarThemeKey;

    private void applyThemeColorsToBars() {
        appliedBarThemeKey = barThemeKey();
        boolean inc = isIncognitoMode();
        boolean dark = VeloTheme.isDark(this, inc);
        int acc = VeloTheme.accent(this, inc);
        int pri = VeloTheme.textPrimary(this, inc);
        int sec = VeloTheme.textSecondary(this, inc);

        rootStack.setBackgroundColor(VeloTheme.bg(this, inc));
        // compact capsule: soft fill + hairline edge, full radius
        omniboxPillShape = new android.graphics.drawable.GradientDrawable();
        omniboxPillShape.setCornerRadius(dp(20));
        omniboxPillShape.setColor(pageTint().pillColor());
        applyPillStroke();
        omniboxPill.setBackground(new android.graphics.drawable.RippleDrawable(
                android.content.res.ColorStateList.valueOf(dark ? 0x22FFFFFF : 0x14000000), omniboxPillShape, null));
        // bar / pill / divider backgrounds, status bar, then icons and text
        pageTint().reapply();
        applyBarForeground();
        updateSystemBars();

        videoChipBtn.setImageDrawable(VeloIcons.chipLayer(this, VeloIcons.VIDEO, 30, 6,
                acc, VeloTheme.accentSoft(this, inc)));
        styleDspToolbarIcons(pageTint().shownForeground());

        applyProgressDrawable();
        appliedPhoton = VeloActionLight.enabled(this);

        findBar.setBackgroundColor(VeloTheme.surface(this, inc));
        styleTranslateBar();
        findInput.setTextColor(pri);
        findInput.setHintTextColor(sec);
        if (findCountTv != null) {
            findCountTv.setTextColor(sec);
        }
        if (findPrevBtn != null) {
            findPrevBtn.setImageDrawable(VeloIcons.stroke(this, VeloIcons.CHEVRON_UP, 18, pri));
        }
        if (findNextBtn != null) {
            findNextBtn.setImageDrawable(VeloIcons.stroke(this, VeloIcons.CHEVRON_DOWN, 18, pri));
        }
        if (findCloseBtn != null) {
            findCloseBtn.setImageDrawable(VeloIcons.stroke(this, VeloIcons.CLOSE, 18, pri));
        }

        if (swipeRefreshLayout != null) {
            swipeRefreshLayout.applyTheme(inc);
        }
        if (ntpView != null) {
            ntpView.rebuild();
        }
        if (omniboxOverlay != null) {
            omniboxOverlay.applyTheme();
        }
        if (tabSwitcherOverlay != null) {
            tabSwitcherOverlay.applyTheme();
            if (tabSwitcherOverlay.getVisibility() == View.VISIBLE) {
                refreshTabSwitcherCards();
            }
        }
        refreshToolbarForActiveTab();
    }

    // ------------------------------------------------------------------ page colour on the bars (PageTintController)

    private PageTintController pageTint;
    /** Last colour handed to the tint controller (0 = theme). */
    private int pageTintRequested = 0;
    private android.graphics.drawable.GradientDrawable omniboxPillShape;

    private PageTintController pageTint() {
        if (pageTint == null) {
            pageTint = new PageTintController(this, new PageTintController.Host() {
                @Override
                public boolean tintAllowed() {
                    return !isIncognitoMode() && !ytModeApplied && VeloConfig.isPageTint(VeloBrowserActivity.this)
                            && !webDarkFor(activeTab() != null ? activeTab().url : null);
                }

                @Override
                public int themeBar() {
                    return VeloTheme.toolbarBg(VeloBrowserActivity.this, isIncognitoMode());
                }

                @Override
                public int themePill() {
                    return VeloTheme.omniboxBg(VeloBrowserActivity.this, isIncognitoMode());
                }

                @Override
                public int themeForeground() {
                    return VeloTheme.textPrimary(VeloBrowserActivity.this, isIncognitoMode());
                }

                @Override
                public int themeSecondary() {
                    return VeloTheme.textSecondary(VeloBrowserActivity.this, isIncognitoMode());
                }

                @Override
                public int themeDivider() {
                    return VeloTheme.divider(VeloBrowserActivity.this, isIncognitoMode());
                }

                @Override
                public boolean themeDark() {
                    return VeloTheme.isDark(VeloBrowserActivity.this, isIncognitoMode());
                }

                @Override
                public void paintBars(int bar, int pill, int divider, int fg, int sec) {
                    paintBarColors(bar, pill, divider, fg, sec);
                }

                @Override
                public void onSystemIconsChanged() {
                    updateSystemBars();
                }

                @Override
                public void onForegroundChanged() {
                    applyBarForeground();
                }
            });
        }
        return pageTint;
    }

    /** Every frame of a page-colour fade: bar backgrounds, pill fill, hairlines, system bars. */
    private void paintBarColors(int bar, int pill, int divider, int fg, int sec) {
        tintIcon(navBackBtn, fg);
        tintIcon(navForwardBtn, fg);
        tintIcon(homeBtn, fg);
        tintIcon(ytSearchBtn, fg);
        for (int i = 0; i < barChips.size(); i++) {
            barChips.get(i).setInk(fg);
        }
        if (ytDspBtn != null && !VeloAudioDsp.isEnabled(this)) {
            tintIcon(ytDspBtn, fg);
        }
        if (siteIconFollowsBar()) {
            tintIcon(siteInfoBtn, sec);
        }
        tintIcon(pillReloadBtn, sec);
        BrowserTab cur = activeTab();
        omniboxText.setTextColor(cur == null || cur.isNtp() ? sec : fg);
        boolean split = tabCounterBtn.getParent() == tabSplitBtn;
        if (split) {
            // the split button is the bar's ink colour with the bar colour cut out of it
            int solid = bar | 0xFF000000;
            tabSplitShape.setColor(fg);
            tabCounterBox.setTextColor(solid);
            tintIcon(newTabBtn, solid);
            tabSplitDivider.setBackgroundColor(CapsuleBar.alpha(solid, 0x40));
        } else {
            tabCounterBox.setTextColor(fg);
            tintIcon(newTabBtn, fg);
            if (tabCounterFrame != null) {
                tabCounterFrame.setStroke(Math.max(2, dp(1.7f)), fg);
            }
        }
        if (tabDots != null) {
            tabDots.setColors(fg, CapsuleBar.alpha(fg, 0x4D));
        }
        if (omniboxGhostText != null) {
            omniboxGhostText.setTextColor(fg);
        }
        topToolbar.setBackgroundColor(bar);
        if (bottomNavToolbar != null) {
            bottomNavToolbar.setBackgroundColor(bar);
        }
        if (!ytModeApplied && ytStatusSpacer != null) {
            ytStatusSpacer.setBackgroundColor(bar);
        }
        if (omniboxPillShape != null) {
            omniboxPillShape.setColor(pill);
        }
        int hairline = (divider & 0x00FFFFFF) | 0x99000000;
        toolbarBottomDivider.setBackgroundColor(hairline);
        if (bottomToolbarTopDivider != null) {
            bottomToolbarTopDivider.setBackgroundColor(hairline);
        }
        if (!ytModeApplied && activeCustomVideoView == null && !isInPipCompat()) {
            Window w = getWindow();
            if (w.getStatusBarColor() != bar) {
                w.setStatusBarColor(bar);
            }
            if (VeloConfig.isBottomToolbar(this) && w.getNavigationBarColor() != bar) {
                w.setNavigationBarColor(bar);
            }
        }
    }

    /** Recolours a single-colour stroke icon without building a new drawable (cheap, every frame). */
    private static void tintIcon(ImageView v, int color) {
        if (v != null) {
            v.setColorFilter(color, android.graphics.PorterDuff.Mode.SRC_IN);
        }
    }

    private android.graphics.drawable.GradientDrawable tabCounterFrame;

    /** Frosted discs behind the bar buttons; recoloured with the bar in {@link #paintBarColors}. */
    private final List<BarChip> barChips = new ArrayList<>();

    private android.graphics.drawable.Drawable chipFor(int fg, boolean dark) {
        BarChip c = BarChip.tone(this, fg);
        barChips.add(c);
        return BarChip.pressable(this, c, dark);
    }

    private void styleBarButton(ImageView b, String icon, int fg, boolean dark) {
        b.setImageDrawable(VeloIcons.stroke(this, icon, 20, fg, 2.1f));
        b.setBackground(chipFor(fg, dark));
        VeloMotion.pressFeedback(b); // same listener each time: a soft press-in
    }

    private void applyPillStroke() {
        if (omniboxPillShape != null) {
            omniboxPillShape.setStroke(Math.max(1, dp(0.8f)), pageTint().barDark() ? 0x1FFFFFFF : 0x14000000);
        }
    }

    /** Icons and text on the bars, in the colour that reads on the current bar colour. */
    private void applyBarForeground() {
        PageTintController t = pageTint();
        boolean dark = t.barDark();
        int pri = t.foreground();
        applyPillStroke();
        siteInfoBtn.setBackground(VeloTheme.ripple(this, Color.TRANSPARENT, 16f, dark));
        pillReloadBtn.setBackground(VeloTheme.ripple(this, Color.TRANSPARENT, 17f, dark));
        // 1.3.0 look: every bar button sits on a frosted disc in the bar's ink colour (it follows the page
        // colour), bolder icons; the menu is the main button on a blue-violet gradient disc
        barChips.clear();
        if (navBackBtn != null) {
            styleBarButton(navBackBtn, VeloIcons.BACK, pri, dark);
        }
        if (navForwardBtn != null) {
            styleBarButton(navForwardBtn, VeloIcons.FORWARD, pri, dark);
        }
        styleBarButton(homeBtn, VeloIcons.HOME, pri, dark);
        menuBtn.setScaleType(ImageView.ScaleType.CENTER);
        menuBtn.setImageDrawable(VeloIcons.stroke(this, VeloIcons.MORE_VERT, 21, Color.WHITE, 2.4f));
        menuBtn.setColorFilter(dark ? BarChip.HERO_ICON_DARK : BarChip.HERO_ICON_LIGHT,
                android.graphics.PorterDuff.Mode.SRC_IN);
        menuBtn.setBackground(BarChip.pressable(this, BarChip.hero(this, dark), dark));
        VeloMotion.pressFeedback(menuBtn);
        VeloMotion.pressFeedback(tabCounterBtn);
        if (ytDspBtn != null) {
            ytDspBtn.setBackground(chipFor(pri, dark));
            styleDspToolbarIcons(pri);
        }
        tabCounterBox.setTextColor(pri);
        if (tabCounterBtn.getParent() == tabSplitBtn) {
            // inside [count | +]: a plain bold number, the split button is the frame
            tabCounterFrame = null;
            tabCounterBox.setBackground(null);
            tabCounterBox.setLayoutParams(new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));
            tabCounterBox.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 13.5f);
            tabCounterBtn.setBackground(VeloTheme.ripple(this, Color.TRANSPARENT, 20f, !dark));
            newTabBtn.setScaleType(ImageView.ScaleType.FIT_CENTER);
            newTabBtn.setImageDrawable(VeloIcons.stroke(this, VeloIcons.PLUS, 20, Color.WHITE));
            newTabBtn.setBackground(VeloTheme.ripple(this, Color.TRANSPARENT, 20f, !dark));
        } else {
            tabCounterFrame = VeloTheme.rounded(this, Color.TRANSPARENT, 6.5f, Math.max(2, dp(1.9f)), pri);
            tabCounterBox.setBackground(tabCounterFrame);
            tabCounterBox.setLayoutParams(new FrameLayout.LayoutParams(dp(20), dp(20), Gravity.CENTER));
            tabCounterBox.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 10.5f);
            tabCounterBox.setTypeface(android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.BOLD));
            tabCounterBtn.setBackground(chipFor(pri, dark));
            newTabBtn.setScaleType(ImageView.ScaleType.CENTER);
            newTabBtn.setImageDrawable(VeloIcons.stroke(this, VeloIcons.PLUS, 20, pri, 2.1f));
            newTabBtn.setBackground(chipFor(pri, dark));
        }
        styleBarButton(ytSearchBtn, VeloIcons.SEARCH, pri, dark);
        // keep the on-screen (possibly mid-fade) colours
        PageTintController tc = pageTint();
        paintBarColors(tc.barColor(), tc.pillColor(), tc.dividerColor(), tc.shownForeground(), tc.shownSecondary());
    }

    /** Reads the page colour (theme-color meta, header, background) and fades the bars to it. */
    private void probePageTint(final BrowserTab tab, final WebView view, long delayMs) {
        probePageTint(tab, view, delayMs, false);
    }

    private static final int TAG_TINT_PROBE = 0x7f7e0b19;

    /** {@code acceptNone}: a page that names no colour at all returns the bars to the theme colour. */
    private void probePageTint(final BrowserTab tab, final WebView view, long delayMs, final boolean acceptNone) {
        if (isIncognitoMode() || view == null || !VeloConfig.isPageTint(this)) {
            return;
        }
        Object prev = view.getTag(TAG_TINT_PROBE);
        if (prev instanceof Runnable) {
            view.removeCallbacks((Runnable) prev);
        }
        final Runnable probe = new Runnable() {
            @Override
            public void run() {
                if (view.getTag(TAG_TINT_PROBE) == this) {
                    view.setTag(TAG_TINT_PROBE, null);
                }
                if (tab.webView != view || tab.isNtp() || isFinishing()) {
                    return;
                }
                view.evaluateJavascript(PageTint.PROBE_JS, new ValueCallback<String>() {
                    @Override
                    public void onReceiveValue(String value) {
                        if (tab.webView != view || tab.isNtp()) {
                            return;
                        }
                        int c = PageTint.pick(value);
                        if (c != 0 || acceptNone) {
                            PageTint.remember(UrlClassifier.extractHost(tab.url), c);
                        }
                        if ((c != 0 || acceptNone) && c != tab.pageTint) {
                            tab.pageTint = c;
                            if (tab == activeTab()) {
                                refreshToolbarForActiveTab();
                            }
                        }
                    }
                });
            }
        };
        if (delayMs <= 0) {
            probe.run();
        } else {
            view.setTag(TAG_TINT_PROBE, probe);
            view.postDelayed(probe, delayMs);
        }
    }

    /**
     * Some pages reach 100% but never send onPageFinished (aborted sub-loads, long-polling, SPA quirks):
     * the stop button and pull-to-refresh spinner then stay stuck. Settle the UI if the page stays at 100%.
     */
    private void armLoadWatchdog(final BrowserTab tab, final WebView view) {
        if (view == null || tab.loadWatchdogArmed) {
            return;
        }
        tab.loadWatchdogArmed = true;
        view.postDelayed(new Runnable() {
            @Override
            public void run() {
                tab.loadWatchdogArmed = false;
                if (tab.webView != view || !tab.loading || view.getProgress() < 100) {
                    return;
                }
                tab.loading = false;
                if (tab == activeTab()) {
                    if (swipeRefreshLayout != null) {
                        swipeRefreshLayout.setRefreshing(false);
                    }
                    VeloMotion.progressTo(loadProgressBar, 100);
                    refreshToolbarForActiveTab();
                }
            }
        }, PageInject.LOAD_SETTLE_MS);
    }

    /** Rounded accent gradient progress line on a transparent track. */
    private android.graphics.drawable.Drawable buildProgressDrawable(int accent, boolean dark) {
        if (VeloActionLight.enabled(this)) {
            // Laser beam: white-hot head leading the progress, short flash to both edges at 100 %.
            android.graphics.drawable.LayerDrawable laser = new android.graphics.drawable.LayerDrawable(
                    new android.graphics.drawable.Drawable[]{
                            new android.graphics.drawable.ColorDrawable(Color.TRANSPARENT),
                            new VeloActionLight.LaserProgress(this, accent, dark)});
            laser.setId(0, android.R.id.background);
            laser.setId(1, android.R.id.progress);
            return laser;
        }
        android.graphics.drawable.GradientDrawable fill = new android.graphics.drawable.GradientDrawable(
                android.graphics.drawable.GradientDrawable.Orientation.LEFT_RIGHT,
                new int[]{(accent & 0x00FFFFFF) | 0x66000000, accent, dark ? 0xFFB79CFF : 0xFF7B5CF0});
        fill.setCornerRadius(dp(2));
        android.graphics.drawable.ClipDrawable clip = new android.graphics.drawable.ClipDrawable(
                fill, Gravity.START, android.graphics.drawable.ClipDrawable.HORIZONTAL);
        android.graphics.drawable.ColorDrawable track = new android.graphics.drawable.ColorDrawable(Color.TRANSPARENT);
        android.graphics.drawable.LayerDrawable ld = new android.graphics.drawable.LayerDrawable(
                new android.graphics.drawable.Drawable[]{track, clip});
        ld.setId(0, android.R.id.background);
        ld.setId(1, android.R.id.progress);
        return ld;
    }

    /** Ring over the capsule border, or the strip (laser) when the capsule is not shown (YouTube app mode). */
    private void applyProgressDrawable() {
        boolean inc = isIncognitoMode();
        if (progressInCapsule) {
            if (pillRing == null) {
                pillRing = new CapsuleBar.Ring(this, ringColor());
            } else {
                pillRing.setColor(ringColor());
            }
            android.graphics.drawable.LayerDrawable ring = new android.graphics.drawable.LayerDrawable(
                    new android.graphics.drawable.Drawable[]{
                            new android.graphics.drawable.ColorDrawable(Color.TRANSPARENT), pillRing});
            ring.setId(0, android.R.id.background);
            ring.setId(1, android.R.id.progress);
            loadProgressBar.setProgressDrawable(ring);
        } else {
            loadProgressBar.setProgressDrawable(buildProgressDrawable(VeloTheme.accent(this, inc),
                    VeloTheme.isDark(this, inc)));
        }
    }

    private int appliedRingColor = 0;

    /** The ring takes the page's colour when it has one (kept vivid by photonTone), else the accent. */
    private int ringColor() {
        boolean inc = isIncognitoMode();
        int acc = VeloTheme.accent(this, inc);
        BrowserTab cur = activeTab();
        if (cur == null || cur.isNtp() || cur.pageTint == 0 || inc) {
            return acc;
        }
        return VeloMotionSpec.photonTone(cur.pageTint, acc, VeloTheme.isDark(this, inc));
    }

    /** Puts the progress bar over the capsule (or back into the bar column as a strip). */
    private void placeProgressBar(boolean inCapsule) {
        detachFromParent(loadProgressBar);
        progressInCapsule = inCapsule;
        if (inCapsule) {
            loadProgressBar.setClickable(false);
            loadProgressBar.setFocusable(false);
            loadProgressBar.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            capsuleFrame.addView(loadProgressBar, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        }
        applyProgressDrawable();
    }

    public static String[] computeBarsChildOrder(boolean bottomToolbar) {
        return computeBarsChildOrder(bottomToolbar, false);
    }

    /** Single bottom bar: status-bar spacer, page, then the combined bar (progress stays at the top). */
    public static String[] computeMergedBottomOrder() {
        return new String[]{"status_spacer", "progress", "find", "translate", "viewport",
                "bottom_divider", "bottom_toolbar"};
    }

    public static String[] computeBarsChildOrder(boolean bottomToolbar, boolean youtubeAppMode) {
        if (youtubeAppMode) {
            // YouTube looks like its own app: only a status-bar spacer above the page.
            return new String[]{"status_spacer", "progress", "find", "translate", "viewport",
                    "bottom_divider", "bottom_toolbar"};
        }
        if (bottomToolbar) {
            // Address bar ALWAYS stays at the top of the screen; ergonomic navigation bar sits at the bottom!
            return new String[]{
                    "address_bar", "divider", "progress", "find", "translate",
                    "viewport", "bottom_divider", "bottom_toolbar"
            };
        }
        return new String[]{"address_bar", "divider", "progress", "find", "translate", "viewport"};
    }

    /** YouTube "app mode" applies to the mobile YouTube site in the active, non-desktop tab. */
    public static boolean isYoutubeAppHost(String url) {
        String host = UrlClassifier.extractHost(url);
        return "m.youtube.com".equals(host) || "youtube.com".equals(host) || "www.youtube.com".equals(host)
                || "music.youtube.com".equals(host);
    }

    private boolean computeYoutubeMode() {
        BrowserTab cur = activeTab();
        return cur != null && !cur.isNtp() && !cur.desktopMode
                && VeloConfig.isYoutubeAppMode(this) && isYoutubeAppHost(cur.url);
    }

    private static void detachFromParent(View v) {
        if (v != null && v.getParent() instanceof ViewGroup) {
            ((ViewGroup) v.getParent()).removeView(v);
        }
    }

    /**
     * 1.3.1 single bar (top or bottom), ordered for the thumb: Back | capsule | tab box | + | ⋮ — every
     * button 48 dp tall on its frosted disc; "+" opens a new tab in one tap (hold-drag-release: PlusMenu),
     * the menu sits in the corner. Left-handed: the same row mirrored (menu in the bottom-left corner).
     */
    private void addMergedBarItems(LinearLayout bar) {
        boolean left = VeloConfig.isLeftHanded(this);
        List<View> items = new ArrayList<>();
        List<LinearLayout.LayoutParams> lps = new ArrayList<>();
        if (VeloConfig.isShowBackButton(this)) {
            items.add(navBackBtn);
            lps.add(new LinearLayout.LayoutParams(dp(44), dp(48)));
        }
        LinearLayout.LayoutParams pillLp = new LinearLayout.LayoutParams(0, dp(44), 1f);
        pillLp.leftMargin = dp(2);
        pillLp.rightMargin = dp(2);
        capsuleFrame.setMinimumWidth(dp(112));
        items.add(capsuleFrame);
        lps.add(pillLp);
        placeTabCounter(false);
        items.add(tabCounterBtn);
        lps.add(new LinearLayout.LayoutParams(dp(44), dp(48)));
        items.add(newTabBtn);
        lps.add(new LinearLayout.LayoutParams(dp(44), dp(48)));
        items.add(menuBtn);
        lps.add(new LinearLayout.LayoutParams(dp(48), dp(48)));
        if (left) {
            Collections.reverse(items);
            Collections.reverse(lps);
        }
        for (int i = 0; i < items.size(); i++) {
            bar.addView(items.get(i), lps.get(i));
        }
        mergedBarLayout = true;
    }

    /** First run after installing (not after an update): firstInstallTime == lastUpdateTime. */
    private boolean isFreshInstall() {
        try {
            android.content.pm.PackageInfo pi = getPackageManager().getPackageInfo(getPackageName(), 0);
            return pi.firstInstallTime == pi.lastUpdateTime;
        } catch (Exception e) {
            return false;
        }
    }

    /** 1.3.0: people who updated keep the top bar; once, a short offer to try the bar at the bottom. */
    private void maybeOfferBottomBar() {
        if (isIncognitoMode() || !VeloConfig.takeBottomBarOffer(this)) {
            return;
        }
        VeloSheet sheet = new VeloSheet(this, false);
        sheet.title("Đưa thanh công cụ xuống dưới?",
                "Nút Quay lại, ô tab và nút 3 chấm nằm ngay dưới ngón cái — dễ bấm bằng một tay. "
                        + "Đổi lại bất cứ lúc nào trong Cài đặt › Thanh địa chỉ & cử chỉ.");
        sheet.buttons(new String[]{"Dùng thanh dưới", "Giữ ở trên"}, new Runnable[]{new Runnable() {
            @Override
            public void run() {
                VeloConfig.setToolbarLayout(VeloBrowserActivity.this, VeloConfig.LAYOUT_BOTTOM_MERGED);
                applyToolbarPlacement();
            }
        }, null});
        sheet.show();
    }

    /** True while the single bar (1.3.0 layout) is on screen: the menu button gets its accent disc. */
    private boolean mergedBarLayout;

    /** The tab count and "+" sit in the split button in 2-bar mode, or as separate discs on the single bar. */
    private void placeTabCounter(boolean inSplit) {
        if (inSplit) {
            if (tabCounterBtn.getParent() != tabSplitBtn) {
                detachFromParent(tabCounterBtn);
                tabSplitBtn.addView(tabCounterBtn, 0, new LinearLayout.LayoutParams(dp(40), dp(40)));
            }
            if (newTabBtn.getParent() != tabSplitBtn) {
                detachFromParent(newTabBtn);
                int ntp = dp(10);
                newTabBtn.setPadding(ntp, ntp, ntp, ntp);
                tabSplitBtn.addView(newTabBtn, new LinearLayout.LayoutParams(dp(42), dp(40)));
            }
        } else {
            detachFromParent(tabCounterBtn);
            detachFromParent(newTabBtn);
            newTabBtn.setPadding(0, 0, 0, 0);
        }
    }

    private FrameLayout wrapBottomSlot(View actionBtn, int w, int h) {
        detachFromParent(actionBtn);
        FrameLayout slot = new FrameLayout(this);
        slot.addView(actionBtn, new FrameLayout.LayoutParams(w, h, Gravity.CENTER));
        return slot;
    }

    private void applyToolbarPlacement() {
        if (mainBarsColumn == null || topToolbar == null || viewportContainer == null) {
            return;
        }
        boolean bottom = VeloConfig.isBottomToolbar(this);
        boolean merged = VeloConfig.isMergedBottomToolbar(this);
        boolean yt = computeYoutubeMode();
        int target = (bottom ? 1 : 0) | (yt ? 2 : 0) | (merged ? 4 : 0)
                | (VeloConfig.isShowBackButton(this) ? 8 : 0) | (VeloConfig.isLeftHanded(this) ? 16 : 0);
        if (appliedToolbarBottomState == target) {
            return;
        }
        appliedToolbarBottomState = target;
        ytModeApplied = yt;
        resetBarsHidden();

        if (tabStrip != null) {
            tabStrip.dismissNow();
        }
        if (plusMenu != null) {
            plusMenu.dismiss();
        }
        mergedBarLayout = false;
        detachFromParent(homeBtn);
        detachFromParent(capsuleFrame);
        detachFromParent(tabSplitBtn);
        detachFromParent(newTabBtn);
        detachFromParent(menuBtn);
        detachFromParent(navBackBtn);
        detachFromParent(navForwardBtn);
        detachFromParent(ytSearchBtn);
        detachFromParent(ytDspBtn);
        topToolbar.removeAllViews();
        bottomNavToolbar.removeAllViews();
        placeTabCounter(!yt);
        placeProgressBar(!yt);

        if (yt) {
            // YouTube app mode: no address bar; every browser action + Chỉnh âm DSP stays one tap away at the bottom.
            LinearLayout.LayoutParams slotLp = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            View[] order = {navBackBtn, navForwardBtn, homeBtn, ytSearchBtn, ytDspBtn, tabCounterBtn, menuBtn};
            if (VeloConfig.isLeftHanded(this)) {
                Collections.reverse(Arrays.asList(order)); // 1.3.0: menu under the left thumb here too
            }
            for (View b : order) {
                bottomNavToolbar.addView(wrapBottomSlot(b, dp(42), dp(44)), new LinearLayout.LayoutParams(slotLp));
            }
        } else if (merged) {
            // One bar at the bottom: capsule | [count | +] | Menu (status bar gets a plain spacer)
            addMergedBarItems(bottomNavToolbar);
        } else if (bottom) {
            // Top bar: the full-width capsule only
            LinearLayout.LayoutParams pillLp = new LinearLayout.LayoutParams(0, dp(42), 1f);
            pillLp.leftMargin = dp(8);
            pillLp.rightMargin = dp(8);
            topToolbar.addView(capsuleFrame, pillLp);

            // Bottom navigation bar: Back | Forward | [count | +] | Menu (left-handed: mirrored)
            LinearLayout.LayoutParams slotLp = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            LinearLayout.LayoutParams splitSlotLp = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.6f);
            List<View> slots = new ArrayList<>();
            List<LinearLayout.LayoutParams> slotLps = new ArrayList<>();
            slots.add(wrapBottomSlot(navBackBtn, dp(42), dp(42)));
            slotLps.add(new LinearLayout.LayoutParams(slotLp));
            slots.add(wrapBottomSlot(navForwardBtn, dp(42), dp(42)));
            slotLps.add(new LinearLayout.LayoutParams(slotLp));
            slots.add(wrapBottomSlot(tabSplitBtn, ViewGroup.LayoutParams.WRAP_CONTENT, dp(40)));
            slotLps.add(splitSlotLp);
            slots.add(wrapBottomSlot(menuBtn, dp(42), dp(42)));
            slotLps.add(new LinearLayout.LayoutParams(slotLp));
            if (VeloConfig.isLeftHanded(this)) {
                Collections.reverse(slots);
                Collections.reverse(slotLps);
            }
            for (int i = 0; i < slots.size(); i++) {
                bottomNavToolbar.addView(slots.get(i), slotLps.get(i));
            }
        } else {
            // Single top bar: capsule | [count | +] | Menu
            addMergedBarItems(topToolbar);
        }

        mainBarsColumn.removeAllViews();
        detachFromParent(ytStatusSpacer);
        detachFromParent(translateBar);
        String[] order = merged && !yt ? computeMergedBottomOrder() : computeBarsChildOrder(bottom, yt);
        for (String slot : order) {
            if ("status_spacer".equals(slot)) {
                mainBarsColumn.addView(ytStatusSpacer, new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            } else if ("translate".equals(slot)) {
                mainBarsColumn.addView(translateBar, new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            } else if ("address_bar".equals(slot)) {
                mainBarsColumn.addView(topToolbar, new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            } else if ("divider".equals(slot)) {
                mainBarsColumn.addView(toolbarBottomDivider, new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, 1));
            } else if ("progress".equals(slot)) {
                if (!progressInCapsule) {
                    mainBarsColumn.addView(loadProgressBar, new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT, dp(2)));
                }
            } else if ("find".equals(slot)) {
                mainBarsColumn.addView(findBar, new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            } else if ("viewport".equals(slot)) {
                mainBarsColumn.addView(viewportContainer, new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
            } else if ("bottom_divider".equals(slot)) {
                mainBarsColumn.addView(bottomToolbarTopDivider, new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, 1));
            } else if ("bottom_toolbar".equals(slot)) {
                mainBarsColumn.addView(bottomNavToolbar, new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            }
        }
        topToolbar.setPadding(dp(6), dp(6), dp(6), dp(6));
        bottomNavToolbar.setPadding(merged && !yt ? dp(6) : dp(8), dp(merged && !yt ? 6 : 4),
                merged && !yt ? dp(6) : dp(8), dp(merged && !yt ? 6 : 4));
        viewportContainer.setPadding(0, 0, 0, 0);
        ytStatusSpacer.setPadding(0, 0, 0, 0);
        WindowInsetsApplier.applySplitBrowserBarsInsets(rootStack, (yt || merged) ? ytStatusSpacer : topToolbar,
                viewportContainer,
                (bottom || yt) ? bottomNavToolbar : null, tabSwitcherOverlay, omniboxOverlay);
        if (bottomNavToolbar != null) {
            bottomNavToolbar.setVisibility((bottom || yt) ? View.VISIBLE : View.GONE);
        }
        if (bottomToolbarTopDivider != null) {
            bottomToolbarTopDivider.setVisibility((bottom || yt) ? View.VISIBLE : View.GONE);
        }
        updateSystemBars();
        if (omniboxPillShape != null) {
            applyBarForeground(); // the tab count changes look between the split button and a plain button
        }
        refreshToolbarForActiveTab();
    }

    private void updateSystemBars() {
        boolean inc = isIncognitoMode();
        boolean dark = VeloTheme.isDark(this, inc);
        boolean bottomBar = VeloConfig.isBottomToolbar(this);
        Window w = getWindow();
        w.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS);
        android.view.WindowInsetsController sic = activeCustomVideoView == null ? insetsController(w) : null;
        if (sic != null) {
            // 1.2.0: undo the player's insets-controller hide (the legacy flags below do not)
            sic.show(android.view.WindowInsets.Type.systemBars());
        }
        int barColor = VeloTheme.toolbarBg(this, inc);
        int pageBg = VeloTheme.bg(this, inc);
        if (ytModeApplied) {
            BrowserTab yc = activeTab();
            boolean ytDark = yc != null && yc.ytDark;
            int ytColor = ytDark ? 0xFF0F0F0F : 0xFFFFFFFF;
            if (ytStatusSpacer != null) {
                ytStatusSpacer.setBackgroundColor(ytColor);
            }
            w.setStatusBarColor(ytColor);
            w.setNavigationBarColor(barColor);
            int flags = View.SYSTEM_UI_FLAG_VISIBLE;
            if (!ytDark && Build.VERSION.SDK_INT >= 23) {
                flags |= View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
            }
            if (!dark && Build.VERSION.SDK_INT >= 26) {
                flags |= View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
            }
            w.getDecorView().setSystemUiVisibility(flags);
            return;
        }
        // The status bar (and the navigation bar under a bottom toolbar) take the bar colour, which follows
        // the page colour when "Màu thanh theo trang" is on.
        barColor = pageTint().barColor();
        boolean barDark = pageTint().barDark();
        if (ytStatusSpacer != null) {
            ytStatusSpacer.setBackgroundColor(barColor); // single bottom bar: the spacer under the status bar
        }
        w.setStatusBarColor(barColor);
        w.setNavigationBarColor(bottomBar ? barColor : pageBg);
        // Rebuild the flags from scratch: leaving fullscreen video must also drop the
        // HIDE_NAVIGATION / FULLSCREEN / IMMERSIVE flags, not just toggle the light-bar bits.
        w.getDecorView().setSystemUiVisibility(computeBrowserSystemUiFlags(barDark, bottomBar ? barDark : dark,
                Build.VERSION.SDK_INT));
    }

    /** Status-bar and navigation-bar icon colours chosen separately (each follows the colour behind it). */
    public static int computeBrowserSystemUiFlags(boolean darkStatusBar, boolean darkNavBar, int sdkInt) {
        int flags = View.SYSTEM_UI_FLAG_VISIBLE;
        if (!darkStatusBar && sdkInt >= 23) {
            flags |= View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
        }
        if (!darkNavBar && sdkInt >= 26) {
            flags |= View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
        }
        return flags;
    }

    /** Light status/navigation-bar icons on light themes so system buttons stay visible. */
    public static int computeBrowserSystemUiFlags(boolean darkTheme, int sdkInt) {
        int flags = View.SYSTEM_UI_FLAG_VISIBLE;
        if (!darkTheme) {
            if (sdkInt >= 23) {
                flags |= View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
            }
            if (sdkInt >= 26) {
                flags |= View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
            }
        }
        return flags;
    }

    private static final String KEY_TAB_STATES = "velo_tab_states";
    private static final String KEY_ACTIVE_TAB_ID = "velo_active_tab";
    private String pendingActiveTabId;
    /** Saved WebView histories handed from onCreate's bundle to restoreOrInitTabs. */
    private Bundle pendingTabStates;
    /** Stay well under the ~1 MB binder limit for the whole saved instance state. */
    private static final int MAX_SAVED_TAB_STATE_BYTES = 400 * 1024;

    @Override
    protected void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
        if (isIncognitoMode()) {
            return;
        }
        Bundle all = new Bundle();
        int total = 0;
        // Active tab first: it is the one the user comes back to.
        List<BrowserTab> order = new ArrayList<BrowserTab>(tabs);
        BrowserTab act = activeTab();
        if (act != null) {
            order.remove(act);
            order.add(0, act);
        }
        for (BrowserTab t : order) {
            Bundle b = t.webState;
            if (t.webView != null) {
                try {
                    Bundle live = new Bundle();
                    if (t.webView.saveState(live) != null) {
                        b = live;
                    }
                } catch (RuntimeException e) {
                    VeloLog.w(TAG, "saveState for instance state skipped", e);
                }
            }
            if (b == null) {
                continue;
            }
            android.os.Parcel parcel = android.os.Parcel.obtain();
            int size;
            try {
                b.writeToParcel(parcel, 0);
                size = parcel.dataSize();
            } finally {
                parcel.recycle();
            }
            if (total + size > MAX_SAVED_TAB_STATE_BYTES) {
                continue;
            }
            total += size;
            all.putBundle(t.id, b);
        }
        outState.putBundle(KEY_TAB_STATES, all);
        if (act != null) {
            outState.putString(KEY_ACTIVE_TAB_ID, act.id);
        }
        VeloLog.i(TAG, "saved tab histories: " + all.size() + " (" + total + " bytes)");
    }

    private void restoreOrInitTabs(Intent launchIntent) {
        String incomingUrl = extractIntentUrl(launchIntent);
        if (isIncognitoMode()) {
            IncognitoSessionStore.Session kept = IncognitoSessionStore.load(this);
            if (kept != null) {
                for (BrowserStorage.TabState st : kept.tabs) {
                    tabs.add(new BrowserTab(st.id, st.url, st.title, VeloConfig.isDesktopDefault(this)));
                }
                if (pendingActiveTabId == null && !kept.activeId.isEmpty()) {
                    pendingActiveTabId = kept.activeId;
                }
            }
        } else {
            List<BrowserStorage.TabState> saved = storage.loadTabs();
            for (BrowserStorage.TabState st : saved) {
                BrowserTab bt = new BrowserTab(st.id, st.url, st.title, VeloConfig.isDesktopDefault(this));
                if (pendingTabStates != null) {
                    bt.webState = pendingTabStates.getBundle(bt.id);
                }
                tabs.add(bt);
            }
        }
        if (tabs.isEmpty()) {
            tabs.add(new BrowserTab(null,
                    !TextUtils.isEmpty(incomingUrl) ? incomingUrl : UrlClassifier.NTP_URL,
                    "", VeloConfig.isDesktopDefault(this)));
            activeTabIndex = 0;
        } else if (!TextUtils.isEmpty(incomingUrl)) {
            tabs.add(new BrowserTab(null, incomingUrl, "", VeloConfig.isDesktopDefault(this)));
            activeTabIndex = tabs.size() - 1;
        } else {
            activeTabIndex = tabs.size() - 1;
            // Recreated after the system killed the app: come back to the tab that was open.
            if (pendingActiveTabId != null) {
                for (int i = 0; i < tabs.size(); i++) {
                    if (pendingActiveTabId.equals(tabs.get(i).id)) {
                        activeTabIndex = i;
                        break;
                    }
                }
            }
        }
        pendingActiveTabId = null;
        switchToTab(activeTabIndex);
        if (!isIncognitoMode()) {
            List<String> ids = new ArrayList<String>(tabs.size());
            for (BrowserTab t : tabs) {
                ids.add(t.id);
            }
            TabThumbStore.prune(this, ids);
            reloadStoredThumbs(true);
        }
    }

    /** Deletes stored previews / icons of tabs no longer open (normal mode only). */
    private void forgetStoredThumbs() {
        if (isIncognitoMode()) {
            return;
        }
        List<String> ids = new ArrayList<String>(tabs.size());
        for (BrowserTab t : tabs) {
            ids.add(t.id);
        }
        TabThumbStore.forget(this, ids);
    }

    /**
     * (1.1.5) Fills tabs that have no preview / icon in memory from TabThumbStore (restored tabs,
     * previews dropped on low memory). {@code all}: every tab, else only those missing a preview.
     */
    private void reloadStoredThumbs(boolean all) {
        if (isIncognitoMode()) {
            return;
        }
        java.util.Map<String, String> ids = new java.util.LinkedHashMap<String, String>();
        for (BrowserTab t : tabs) {
            if (all || t.thumbnail == null || (t.favicon == null && !t.isNtp())) {
                ids.put(t.id, t.isNtp() ? "" : UrlClassifier.extractHost(t.url));
            }
        }
        if (ids.isEmpty()) {
            return;
        }
        TabThumbStore.load(this, ids, new TabThumbStore.Loaded() {
            @Override
            public void onLoaded(String tabId, Bitmap thumb, Bitmap fav) {
                if (isFinishing()) {
                    return;
                }
                for (BrowserTab t : tabs) {
                    if (!t.id.equals(tabId)) {
                        continue;
                    }
                    boolean changed = false;
                    if (thumb != null && t.thumbnail == null) {
                        t.thumbnail = thumb;
                        t.thumbVersion++;
                        changed = true;
                    }
                    String host = UrlClassifier.extractHost(t.url);
                    if (fav != null && t.favicon == null && !host.isEmpty()) {
                        t.favicon = fav;
                        t.faviconHost = host;
                        changed = true;
                        if (t == activeTab()) {
                            refreshToolbarForActiveTab();
                        }
                    }
                    if (changed && tabSwitcherOverlay != null && tabSwitcherOverlay.getVisibility() == View.VISIBLE) {
                        refreshTabSwitcherCards();
                    }
                    return;
                }
            }
        });
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        VeloPlayFx.consumeEclipse(this); // 1.1.7: incognito already open: it still opens out of the night
        if (intent != null && ACTION_ENTER_PIP.equals(intent.getAction())) {
            BrowserTab cur = activeTab();
            VeloVideoBridge.enterVideoOnlyPip(this, cur != null ? cur.webView : null, activeCustomVideoView, false);
            return;
        }
        String incoming = extractIntentUrl(intent);
        if (!TextUtils.isEmpty(incoming)) {
            BrowserTab cur = activeTab();
            if (incoming.startsWith("velo://shields") || incoming.startsWith("velo://dns")
                    || (cur != null && "accounts.google.com".equals(UrlClassifier.extractHost(cur.url)))) {
                openUrlInCurrentTab(incoming);
            } else {
                createNewTab(incoming, true);
            }
        }
    }

    private String extractIntentUrl(Intent intent) {
        if (intent == null) {
            return null;
        }
        String explicit = intent.getStringExtra(EXTRA_INITIAL_URL);
        if (!TextUtils.isEmpty(explicit)) {
            return UrlClassifier.resolveInput(explicit, VeloConfig.getSearchTemplate(this));
        }
        String action = intent.getAction();
        if (Intent.ACTION_VIEW.equals(action) && intent.getData() != null) {
            return UrlClassifier.resolveInput(intent.getDataString(), VeloConfig.getSearchTemplate(this));
        }
        if (Intent.ACTION_WEB_SEARCH.equals(action) || Intent.ACTION_SEARCH.equals(action)) {
            String q = intent.getStringExtra("query");
            if (!TextUtils.isEmpty(q)) {
                return UrlClassifier.resolveInput(q, VeloConfig.getSearchTemplate(this));
            }
        }
        if (Intent.ACTION_SEND.equals(action)) {
            String shared = intent.getStringExtra(Intent.EXTRA_TEXT);
            if (!TextUtils.isEmpty(shared)) {
                return UrlClassifier.resolveInput(shared, VeloConfig.getSearchTemplate(this));
            }
        }
        return null;
    }

    private BrowserTab activeTab() {
        if (tabs.isEmpty()) {
            return null;
        }
        if (activeTabIndex < 0 || activeTabIndex >= tabs.size()) {
            activeTabIndex = Math.max(0, tabs.size() - 1);
        }
        return tabs.get(activeTabIndex);
    }

    private void createNewTab(String initialUrl, boolean selectImmediately) {
        String target = TextUtils.isEmpty(initialUrl) ? UrlClassifier.NTP_URL : initialUrl;
        BrowserTab tab = new BrowserTab(null, target, "",
                VeloConfig.isDesktopDefault(this) || VeloSiteRules.isDesktopSite(this, target));
        tabs.add(tab);
        persistNormalTabs();
        if (selectImmediately) {
            switchToTab(tabs.size() - 1);
        } else {
            refreshToolbarForActiveTab();
        }
    }

    private void switchToTab(int index) {
        if (tabs.isEmpty()) {
            return;
        }
        checkPageReaderSoon();
        if (swipeRefreshLayout != null) {
            swipeRefreshLayout.setRefreshing(false);
        }
        if (!carouselCommitting && tabCarousel != null && tabCarousel.isBusy()) {
            if (toolbarSwipe != null) {
                toolbarSwipe.abort(); // a switch from elsewhere (closed tab, link...) ends a running swipe
            }
            tabCarousel.abort();
        }
        BrowserTab leaving = activeTab();
        int target = Math.max(0, Math.min(index, tabs.size() - 1));
        BrowserTab next = tabs.get(target);
        if (zapper != null && (next.webView == null || zapper.webView() != next.webView)) {
            zapper.stop();
        }
        boolean realSwitch = leaving != null && leaving != next;
        int slipDir = 0;
        // No capture here: previews are refreshed when a page finishes loading and when scrolling settles,
        // so switching never waits for (or races with) a screen copy.
        if (realSwitch && !isInPipCompat() && !pipWebViewScaled && !pipCropMode) {
            settlePageViews(); // an interrupted slipstream must not leave a page shifted or stretched
        }
        if (realSwitch && carouselCommitting) {
            // the carousel already carried the pages: only cover until the WebView draws (one motion)
            coverViewportWith(next);
        } else if (realSwitch && !suppressSwitchCrossfade) {
            coverViewportWith(next);
            int fromIdx = tabs.indexOf(leaving);
            slipDir = VeloMotionSpec.slipDirection(fromIdx < 0 ? target - 1 : fromIdx, target);
            slipOut(leaving, slipDir);
        }
        activeTabIndex = target;
        BrowserTab cur = tabs.get(activeTabIndex);
        cur.lastUsedSeq = ++tabAccessClock;
        if (leaving != null) {
            leaving.lastUsedMs = System.currentTimeMillis();
        }
        cur.lastUsedMs = System.currentTimeMillis();
        sleepIdleTabs();
        syncKeepScreenOn(); // a video playing in the tab left behind no longer holds the screen
        resumeWebViewTimersIfFrozen();

        for (int i = 0; i < viewportContainer.getChildCount(); i++) {
            View child = viewportContainer.getChildAt(i);
            if (child instanceof WebView) {
                WebView childWv = (WebView) child;
                childWv.setVisibility(View.GONE);
                if (childWv != cur.webView) {
                    setPreRaster(childWv, false);
                }
                if (childWv != cur.webView && !VeloVideoBridge.shouldKeepWebViewAwake(this, childWv)) {
                    childWv.onPause();
                }
            }
        }
        if (pageReader != null && pageReader.isActive()) {
            pageReader.syncTabVisibility();
        }
        rootStack.post(islandSyncRunnable);

        if (cur.isNtp()) {
            ntpView.refreshIfStale();
            showBars(false);
            ntpView.setVisibility(View.VISIBLE);
            uncoverViewportAfterFrame(null);
        } else {
            ntpView.setVisibility(View.GONE);
            WebView wv = ensureWebView(cur);
            if (wv.getParent() == null) {
                viewportContainer.addView(wv, new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            }
            wv.onResume();
            wv.setVisibility(View.VISIBLE);
            setPreRaster(wv, true);
            boolean freshPopup = cur.popupFresh;
            cur.popupFresh = false;
            if (!freshPopup && TextUtils.isEmpty(wv.getUrl())) {
                restoreTabContent(cur, wv);
            }
            uncoverViewportAfterFrame(wv);
        }
        showBars(realSwitch);
        if (!cur.isNtp()) {
            barsHider().pageSettled();
        }
        if (slipDir != 0) {
            slipIn(cur, slipDir);
        }
        if (realSwitch && !carouselCommitting) {
            playGleam();
        }
        hibernateExcessBackgroundTabs();
        refreshToolbarForActiveTab();
    }

    // ------------------------------------------------------------------ Velo Warp: slipstream + gleam

    private ImageView slipGhost;
    private Bitmap slipGhostBitmap;
    private long slipEndsAt = 0L;

    /** The old tab recedes: scale 1 → 0.94, alpha → 0.7, drifts 15 % away from the incoming side. */
    private void slipOut(BrowserTab leaving, int dir) {
        clearSlipGhost();
        long d = VeloMotion.duration(this, VeloMotion.SLIPSTREAM_MS, false);
        if (d <= 0 || !VeloMotion.spatial(this) || viewportContainer == null || viewportContainer.getWidth() == 0
                || leaving == null || leaving.thumbnail == null || leaving.thumbnail.isRecycled()) {
            return;
        }
        final ImageView g = new ImageView(this);
        g.setScaleType(ImageView.ScaleType.MATRIX);
        g.setClickable(false);
        float scale = (float) viewportContainer.getWidth() / (float) leaving.thumbnail.getWidth();
        android.graphics.Matrix m = new android.graphics.Matrix();
        m.setScale(scale, scale);
        g.setImageBitmap(leaving.thumbnail);
        g.setImageMatrix(m);
        g.setBackgroundColor(VeloTheme.bg(this, isIncognitoMode()));
        slipGhost = g;
        slipGhostBitmap = leaving.thumbnail;
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        boolean coverUp = switchCover != null && switchCover.getVisibility() == View.VISIBLE
                && switchCover.getParent() == viewportContainer;
        // under the incoming preview if there is one, otherwise under every page view
        viewportContainer.addView(g, coverUp ? viewportContainer.indexOfChild(switchCover) : 0, lp);
        slipEndsAt = android.os.SystemClock.uptimeMillis() + d;
        VeloMotion.animate(g, d, VeloMotion.EMPHASIZED, true)
                .scaleX(VeloMotionSpec.SLIP_OUT_SCALE).scaleY(VeloMotionSpec.SLIP_OUT_SCALE)
                .alpha(VeloMotionSpec.SLIP_OUT_ALPHA)
                .translationX(-dir * VeloMotionSpec.SLIP_OUT_SHIFT * viewportContainer.getWidth())
                .withEndAction(new Runnable() {
                    @Override
                    public void run() {
                        if (slipGhost == g) {
                            clearSlipGhost();
                        }
                    }
                }).start();
    }

    // ------------------------------------------------------------------ auto-hiding bars (BarsAutoHider)

    private BarsAutoHider barsHider;

    private BarsAutoHider barsHider() {
        if (barsHider == null) {
            barsHider = new BarsAutoHider(this, new BarsAutoHider.Host() {
                @Override
                public boolean autoHideAllowed() {
                    return VeloConfig.isAutoHideBars(VeloBrowserActivity.this) && !ytModeApplied
                            && activeCustomVideoView == null && !isInPipCompat();
                }

                @Override
                public boolean pageAllowsHiding() {
                    BrowserTab cur = activeTab();
                    return cur != null && !cur.isNtp() && cur.webView != null
                            && (findBar == null || findBar.getVisibility() != View.VISIBLE)
                            // 1.3.0: a translated page keeps its bars (the translate bar stays tied to them)
                            && (translateBar == null || translateBar.getVisibility() != View.VISIBLE)
                            && (omniboxOverlay == null || omniboxOverlay.getVisibility() != View.VISIBLE);
                }

                @Override
                public LinearLayout column() {
                    return mainBarsColumn;
                }

                @Override
                public boolean keepTopBar() {
                    return VeloConfig.getToolbarLayout(VeloBrowserActivity.this) == VeloConfig.LAYOUT_SPLIT
                            && bottomNavToolbar != null && bottomNavToolbar.getParent() == mainBarsColumn
                            && bottomNavToolbar.getVisibility() == View.VISIBLE;
                }

                @Override
                public LinearLayout topBar() {
                    return topToolbar;
                }

                @Override
                public LinearLayout bottomBar() {
                    return bottomNavToolbar;
                }

                @Override
                public View bottomBarDivider() {
                    return bottomToolbarTopDivider;
                }

                @Override
                public View backButton() {
                    return navBackBtn;
                }

                @Override
                public void onBarsHidden(boolean hidden) {
                    setReadingIslandShown(hidden);
                }
            });
        }
        return barsHider;
    }

    private void onPageScrolledForBars(int y, int oldY) {
        barsHider().onPageScrolled(y, oldY);
    }

    private void showBars(boolean animate) {
        barsHider().show(animate);
    }

    private void resetBarsHidden() {
        barsHider().reset();
    }

    private void settlePageViews() {
        for (int i = 0; i < viewportContainer.getChildCount(); i++) {
            View c = viewportContainer.getChildAt(i);
            if (c instanceof WebView || c == ntpView) {
                if (c.getTranslationX() != 0f || c.getScaleX() != 1f || c.getAlpha() != 1f) {
                    c.animate().cancel();
                    c.setTranslationX(0f);
                    c.setScaleX(1f);
                    c.setAlpha(1f);
                }
            }
        }
    }

    private void clearSlipGhost() {
        ImageView g = slipGhost;
        slipGhost = null;
        slipGhostBitmap = null;
        if (g != null) {
            g.animate().cancel();
            if (g.getParent() instanceof ViewGroup) {
                ((ViewGroup) g.getParent()).removeView(g);
            }
            g.setImageDrawable(null);
        }
    }

    /** The new tab glides in from the travel side, stretched 4 % horizontally, settling in ~200 ms. */
    private void slipIn(BrowserTab cur, int dir) {
        long d = VeloMotion.duration(this, VeloMotion.SLIPSTREAM_MS, false);
        if (d <= 0 || !VeloMotion.spatial(this) || viewportContainer == null || viewportContainer.getWidth() == 0) {
            return;
        }
        View target;
        boolean fade = true;
        if (switchCover != null && switchCover.getVisibility() == View.VISIBLE
                && switchCover.getParent() == viewportContainer) {
            target = switchCover;
        } else if (cur.isNtp()) {
            target = ntpView;
        } else {
            target = cur.webView;
            fade = false; // no per-frame offscreen pass for a live WebView: slide + stretch only
        }
        if (target == null) {
            return;
        }
        slipEndsAt = android.os.SystemClock.uptimeMillis() + d;
        target.animate().cancel();
        target.setTranslationX(dir * VeloMotionSpec.SLIP_IN_SHIFT * viewportContainer.getWidth());
        target.setScaleX(VeloMotionSpec.SLIP_IN_SCALE_X);
        if (fade) {
            target.setAlpha(0f);
        }
        final View t = target;
        VeloMotion.animate(t, d, VeloMotion.EMPHASIZED, t != cur.webView)
                .translationX(0f).scaleX(1f).alpha(1f)
                .withEndAction(new Runnable() {
                    @Override
                    public void run() {
                        t.setTranslationX(0f);
                        t.setScaleX(1f);
                        t.setAlpha(1f);
                    }
                }).start();
    }

    /** A bitmap still painted by a transition must not be recycled under it. */
    private boolean bitmapOnScreen(Bitmap b) {
        if (b == null) {
            return false;
        }
        if (b == slipGhostBitmap) {
            return true;
        }
        if (switchCover != null && switchCover.getVisibility() == View.VISIBLE
                && switchCover.getDrawable() instanceof android.graphics.drawable.BitmapDrawable) {
            return ((android.graphics.drawable.BitmapDrawable) switchCover.getDrawable()).getBitmap() == b;
        }
        return false;
    }

    private View gleamView;

    /** "Velo Gleam": a 2 dp light streak sweeps across the page edge in 280 ms (tab switch / new load). */
    private void playGleam() {
        if (!VeloMotion.spatial(this) || viewportContainer == null || viewportContainer.getWidth() == 0
                || isInPipCompat()) {
            return;
        }
        final int w = viewportContainer.getWidth();
        int gw = Math.max(dp(80), Math.round(w * 0.38f));
        boolean barsAbove = mainBarsColumn != null && topToolbar != null
                && topToolbar.getParent() == mainBarsColumn
                && mainBarsColumn.indexOfChild(topToolbar) < mainBarsColumn.indexOfChild(viewportContainer);
        if (gleamView == null) {
            gleamView = new View(this);
            gleamView.setClickable(false);
            gleamView.setFocusable(false);
            gleamView.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        }
        boolean gleamDark = VeloTheme.isDark(this, isIncognitoMode());
        int accent = VeloTheme.accent(this, isIncognitoMode());
        BrowserTab gleamTab = activeTab();
        if (VeloActionLight.enabled(this) && gleamTab != null && !gleamTab.isNtp() && gleamTab.pageTint != 0) {
            // the streak takes the page's own colour (red, green, orange brand pages...)
            accent = VeloMotionSpec.photonTone(gleamTab.pageTint, accent, gleamDark);
        }
        int glow = gleamDark ? 0xFFFFFFFF : accent;
        gleamView.setBackground(new android.graphics.drawable.GradientDrawable(
                android.graphics.drawable.GradientDrawable.Orientation.LEFT_RIGHT,
                new int[]{accent & 0x00FFFFFF, (accent & 0x00FFFFFF) | 0x99000000, glow,
                        (accent & 0x00FFFFFF) | 0x99000000, accent & 0x00FFFFFF}));
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(gw, dp(2),
                (barsAbove ? Gravity.TOP : Gravity.BOTTOM) | Gravity.START);
        if (gleamView.getParent() != viewportContainer) {
            if (gleamView.getParent() instanceof ViewGroup) {
                ((ViewGroup) gleamView.getParent()).removeView(gleamView);
            }
            viewportContainer.addView(gleamView, lp);
        } else {
            gleamView.setLayoutParams(lp);
            gleamView.bringToFront();
        }
        gleamView.setVisibility(View.VISIBLE);
        gleamView.setAlpha(1f);
        gleamView.setTranslationX(-gw);
        final View gv = gleamView;
        VeloMotion.animate(gv, VeloMotion.GLEAM_MS, new android.view.animation.AccelerateDecelerateInterpolator(), false)
                .translationX(w)
                .withEndAction(new Runnable() {
                    @Override
                    public void run() {
                        gv.setVisibility(View.GONE);
                        gv.setTranslationX(0f);
                    }
                }).start();
    }

    // ------------------------------------------------------------------ tab switch cover (no white flash)

    private ImageView switchCover;
    private boolean suppressSwitchCrossfade = false;
    private long switchCoverSeq = 0;

    /** Covers the viewport with the target tab's last preview until its WebView has drawn a frame. */
    private void coverViewportWith(BrowserTab next) {
        if (!VeloMotion.enabled(this) || next == null || next.thumbnail == null || next.thumbnail.isRecycled()
                || viewportContainer == null || viewportContainer.getWidth() == 0) {
            return;
        }
        if (switchCover == null) {
            switchCover = new ImageView(this);
            switchCover.setScaleType(ImageView.ScaleType.MATRIX);
            switchCover.setClickable(false);
        }
        switchCover.animate().cancel();
        switchCover.setImageBitmap(next.thumbnail);
        // the preview shows the top of the page at the viewport's width
        float scale = (float) viewportContainer.getWidth() / (float) next.thumbnail.getWidth();
        android.graphics.Matrix m = new android.graphics.Matrix();
        m.setScale(scale, scale);
        switchCover.setImageMatrix(m);
        switchCover.setBackgroundColor(VeloTheme.bg(this, isIncognitoMode()));
        switchCover.setAlpha(1f);
        if (switchCover.getParent() != viewportContainer) {
            if (switchCover.getParent() instanceof ViewGroup) {
                ((ViewGroup) switchCover.getParent()).removeView(switchCover);
            }
            viewportContainer.addView(switchCover, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        } else {
            switchCover.bringToFront();
        }
        switchCover.setVisibility(View.VISIBLE);
    }

    /** Fades the cover away (120 ms) once the WebView reports its first visual state (Android 6+). */
    private void uncoverViewportAfterFrame(WebView wv) {
        if (switchCover == null || switchCover.getVisibility() != View.VISIBLE) {
            return;
        }
        switchCover.bringToFront();
        final long seq = ++switchCoverSeq;
        final boolean[] started = {false};
        final Runnable fade = new Runnable() {
            @Override
            public void run() {
                if (seq != switchCoverSeq || switchCover == null || started[0]) {
                    return;
                }
                long wait = slipEndsAt - android.os.SystemClock.uptimeMillis();
                if (wait > 0) {
                    switchCover.removeCallbacks(this);
                    switchCover.postDelayed(this, wait + 16);
                    return;
                }
                // 1.3.0: the frame callback and the 600 ms fallback both land here; fade once
                started[0] = true;
                viewportContainer.removeCallbacks(this);
                switchCover.removeCallbacks(this);
                switchCover.animate().alpha(0f).setDuration(VeloMotion.TAB_CROSSFADE_MS)
                        .setInterpolator(VeloMotion.DECELERATE).withLayer()
                        .withEndAction(new Runnable() {
                            @Override
                            public void run() {
                                if (seq == switchCoverSeq && switchCover != null) {
                                    switchCover.setVisibility(View.GONE);
                                    switchCover.setImageDrawable(null);
                                }
                            }
                        }).start();
            }
        };
        if (wv != null && Build.VERSION.SDK_INT >= 23) {
            try {
                wv.postVisualStateCallback(seq, new WebView.VisualStateCallback() {
                    @Override
                    public void onComplete(long requestId) {
                        fade.run();
                    }
                });
            } catch (RuntimeException e) {
                viewportContainer.post(fade);
            }
            // never leave a stale cover if the renderer is slow or the page is blank
            viewportContainer.postDelayed(fade, 600);
        } else {
            viewportContainer.postOnAnimation(fade);
        }
    }

    private void closeTabAt(int index) {
        if (index < 0 || index >= tabs.size()) {
            return;
        }
        BrowserTab removed = tabs.remove(index);
        // 1.1.6: closing a tab on the left no longer moves you to another tab
        activeTabIndex = VeloMotionSpec.activeAfterClose(activeTabIndex, index, tabs.size());
        final ClosedTab closed = removed.isNtp() ? null : new ClosedTab(removed, index);
        rememberReadingPosition(removed); // 1.1.7: "Mở lại tab vừa đóng" continues where you were
        retireClosedWebView(removed);
        // 1.1.2: never recycle() a tab preview. Tab-switcher cards, the zoom ghost and transitions may
        // still hold it for a frame or two; drawing a recycled bitmap crashes the app. The GC frees it.
        removed.thumbnail = null;
        rememberClosedForHint(closed);
        forgetStoredThumbs(); // 1.1.6: a closed page's preview does not stay on the device
        if (activeTabIndex >= tabs.size()) {
            activeTabIndex = Math.max(0, tabs.size() - 1);
        }
        persistNormalTabs();
        if (!tabs.isEmpty()) {
            switchToTab(activeTabIndex);
        }
        if (closed != null && !(isIncognitoMode() && tabs.isEmpty())) {
            showUndoBar("Đã đóng tab", new Runnable() {
                @Override
                public void run() {
                    restoreClosedTab(closed);
                }
            });
        }
    }

    /** The last closed tab, offered as "Mở lại" in the menu for {@link #CLOSED_HINT_MS}. */
    private ClosedTab lastClosedTab;
    private long lastClosedAtMs;
    private static final long CLOSED_HINT_MS = 10L * 60L * 1000L;

    private void rememberClosedForHint(ClosedTab c) {
        if (c != null) {
            lastClosedTab = c;
            lastClosedAtMs = android.os.SystemClock.elapsedRealtime();
        }
    }

    private ClosedTab recentClosedTab() {
        if (lastClosedTab != null
                && android.os.SystemClock.elapsedRealtime() - lastClosedAtMs <= CLOSED_HINT_MS) {
            return lastClosedTab;
        }
        return null;
    }

    /** What "Hoàn tác" needs to bring a closed tab back (no WebView or page memory is kept). */
    private static final class ClosedTab {
        final String url;
        final String title;
        final boolean desktop;
        final int index;
        final int scrollY;

        ClosedTab(BrowserTab t, int index) {
            this.url = t.url;
            this.title = t.title;
            this.desktop = t.desktopMode;
            this.index = index;
            this.scrollY = t.webView != null ? t.webView.getScrollY() : 0;
        }
    }

    private void restoreClosedTab(ClosedTab c) {
        if (c == null || isFinishing()) {
            return;
        }
        if (c == lastClosedTab) {
            lastClosedTab = null;
        }
        // closing the last tab left a fresh New Tab page behind: the restored tab replaces it
        if (tabs.size() == 1 && tabs.get(0).isNtp() && tabs.get(0).webView == null) {
            tabs.clear();
            activeTabIndex = 0;
        }
        BrowserTab t = new BrowserTab(null, c.url, c.title, c.desktop);
        t.pendingScrollY = c.scrollY;
        int idx = Math.max(0, Math.min(c.index, tabs.size()));
        tabs.add(idx, t);
        if (tabSwitcherOverlay != null && tabSwitcherOverlay.getVisibility() == View.VISIBLE && tabs.size() > 1) {
            if (idx <= activeTabIndex) {
                activeTabIndex++;
            }
            persistNormalTabs();
            refreshToolbarForActiveTab();
            refreshTabSwitcherCards();
        } else {
            persistNormalTabs();
            switchToTab(idx);
        }
        if (tabStrip != null && tabStrip.isOpen()) {
            tabStrip.reload(); // "Hoàn tác" while the strip is still open
        }
    }

    // ------------------------------------------------------------------ snackbar ("Hoàn tác"): UndoBar

    private UndoBar undoBar;

    private UndoBar undoBar() {
        if (undoBar == null) {
            undoBar = new UndoBar(this, rootStack, new UndoBar.Host() {
                @Override
                public int bottomMargin() {
                    return undoBarBottomMargin();
                }
            });
        }
        return undoBar;
    }

    private void showUndoBar(String message, final Runnable undo) {
        showUndoBar(message, "Hoàn tác", undo);
    }

    private void showUndoBar(String message, String actionLabel, final Runnable undo) {
        showUndoBar(message, actionLabel, undo, UndoBar.DEFAULT_MS);
    }

    private void showUndoBar(String message, String actionLabel, final Runnable undo, long showMs) {
        undoBar().show(message, actionLabel, undo, showMs);
    }

    private void hideUndoBar(boolean animate) {
        if (undoBar != null) {
            undoBar.hide(animate);
        }
    }

    private int undoBarBottomMargin() {
        int m = dp(16);
        if (tabStrip != null && tabStrip.isOpen() && tabStrip.direction() < 0 && rootStack.getHeight() > 0) {
            // 1.2.8: a tab closed from the strip: the bar sits above the cards instead of over them
            return Math.max(m, Math.round(rootStack.getHeight() - tabStrip.farEdge()) + dp(8));
        }
        if (bottomNavToolbar != null && bottomNavToolbar.isShown() && bottomNavToolbar.getHeight() > 0
                && rootStack.getHeight() > 0) {
            int[] b = new int[2];
            int[] r = new int[2];
            bottomNavToolbar.getLocationInWindow(b);
            rootStack.getLocationInWindow(r);
            return Math.max(m, (r[1] + rootStack.getHeight()) - b[1] + dp(8));
        }
        if (Build.VERSION.SDK_INT >= 23 && rootStack.getRootWindowInsets() != null) {
            m += rootStack.getRootWindowInsets().getSystemWindowInsetBottom();
        }
        return m;
    }

    // ------------------------------------------------------------------ swipe the toolbar to change tab

    private ToolbarSwipeController toolbarSwipe;

    /** Something takes the screen (pause, PiP, fullscreen video): drop swipes, the strip and the + menu. */
    private void endBarGestures() {
        if (toolbarSwipe != null) {
            toolbarSwipe.abort();
        }
        if (tabCarousel != null) {
            tabCarousel.abort();
        }
        if (tabStrip != null) {
            tabStrip.dismissNow();
        }
        if (plusMenu != null) {
            plusMenu.dismiss();
        }
    }

    private ToolbarSwipeController toolbarSwipe() {
        if (toolbarSwipe == null) {
            toolbarSwipe = new ToolbarSwipeController(this, new ToolbarSwipeController.Host() {
                @Override
                public boolean swipeAllowed() {
                    return !tabs.isEmpty() && activeCustomVideoView == null && !isInPipCompat()
                            && viewportContainer != null
                            && (omniboxOverlay == null || omniboxOverlay.getVisibility() != View.VISIBLE)
                            && (tabSwitcherOverlay == null || tabSwitcherOverlay.getVisibility() != View.VISIBLE)
                            && (findBar == null || findBar.getVisibility() != View.VISIBLE)
                            && (zapper == null || !zapper.isActive())
                            && (tabStrip == null || !tabStrip.isOpen()) // 1.2.8: no wait while it fades out
                            && (plusMenu == null || !plusMenu.isShowing());
                }

                @Override
                public View topBar() {
                    return topToolbar;
                }

                @Override
                public View bottomBar() {
                    return bottomNavToolbar;
                }

                @Override
                public View viewport() {
                    return viewportContainer;
                }

                @Override
                public int activeIndex() {
                    return activeTabIndex;
                }

                @Override
                public int tabCount() {
                    return tabs.size();
                }

                @Override
                public TabCarousel carousel() {
                    return tabCarousel();
                }

                @Override
                public void openStrip(View bar, int direction, float x) {
                    openTabStrip(bar, direction, x);
                }

                @Override
                public void stripScrub(float x, float y) {
                    if (tabStrip != null) {
                        tabStrip.scrubTo(x, y);
                    }
                }

                @Override
                public void stripEnd(boolean cancelled) {
                    if (tabStrip != null) {
                        tabStrip.endScrub(cancelled);
                    }
                }

                @Override
                public int lightColor(int index) {
                    boolean d = VeloTheme.isDark(VeloBrowserActivity.this, isIncognitoMode());
                    int acc = VeloTheme.accent(VeloBrowserActivity.this, isIncognitoMode());
                    if (index < 0 || index >= tabs.size()) {
                        return acc;
                    }
                    BrowserTab t = tabs.get(index);
                    return VeloMotionSpec.photonTone(t.isNtp() ? 0 : t.pageTint, acc, d);
                }

                @Override
                public void cancelChildren(MotionEvent ev) {
                    MotionEvent cancel = MotionEvent.obtain(ev);
                    cancel.setAction(MotionEvent.ACTION_CANCEL);
                    VeloBrowserActivity.super.dispatchTouchEvent(cancel);
                    cancel.recycle();
                }
            });
        }
        return toolbarSwipe;
    }

    // ------------------------------------------------------------------ 1.1.4 tab carousel

    /** Set while the carousel lands a swipe: the switch is covered but plays no animation of its own. */
    private boolean carouselCommitting = false;

    private TabCarousel tabCarousel() {
        if (tabCarousel == null) {
            tabCarousel = new TabCarousel(this, new TabCarousel.Host() {
                @Override
                public View viewport() {
                    return viewportContainer;
                }

                @Override
                public int activeIndex() {
                    return activeTabIndex;
                }

                @Override
                public int tabCount() {
                    return tabs.size();
                }

                @Override
                public Bitmap thumbnail(int index) {
                    if (index < 0 || index >= tabs.size()) {
                        return null;
                    }
                    Bitmap b = tabs.get(index).thumbnail;
                    return b != null && !b.isRecycled() ? b : null;
                }

                @Override
                public int pageBackground() {
                    return VeloTheme.bg(VeloBrowserActivity.this, isIncognitoMode());
                }

                @Override
                public void onCarouselActive(boolean active) {
                    if (rootStack == null) {
                        return;
                    }
                    boolean inc = isIncognitoMode();
                    boolean dark = VeloTheme.isDark(VeloBrowserActivity.this, inc);
                    // a deeper stage behind the two pages gives them depth while they travel
                    rootStack.setBackgroundColor(active ? (dark ? 0xFF000000 : 0xFFD4D8E0) : VeloTheme.bg(VeloBrowserActivity.this, inc));
                }

                @Override
                public void prewarm(int index) {
                    if (index < 0 || index >= tabs.size()) {
                        return;
                    }
                    WebView wv = tabs.get(index).webView;
                    if (wv != null) {
                        wv.onResume(); // its renderer wakes while the finger is still moving
                    }
                }

                @Override
                public void unprewarm(int index) {
                    if (index < 0 || index >= tabs.size() || index == activeTabIndex) {
                        return;
                    }
                    WebView wv = tabs.get(index).webView;
                    if (wv != null && !VeloVideoBridge.shouldKeepWebViewAwake(VeloBrowserActivity.this, wv)) {
                        wv.onPause();
                    }
                }

                @Override
                public void commit(int index) {
                    if (index < 0 || index >= tabs.size()) {
                        return;
                    }
                    carouselCommitting = true;
                    try {
                        switchToTab(index);
                    } finally {
                        carouselCommitting = false;
                    }
                }

                @Override
                public void onProgress(int target, float fraction) {
                    onCarouselProgress(target, fraction);
                }
            });
        }
        return tabCarousel;
    }

    private int ghostTarget = -1;

    /** The capsule follows the carousel: the neighbour's host slides in, the long dot flows to it. */
    private void onCarouselProgress(int target, float fraction) {
        if (omniboxTextHolder == null) {
            return;
        }
        if (target < 0 || fraction <= 0f || target >= tabs.size()) {
            if (ghostTarget != -1 || omniboxText.getTranslationX() != 0f) {
                ghostTarget = -1;
                omniboxText.setTranslationX(0f);
                omniboxText.setAlpha(1f);
                omniboxGhostText.setVisibility(View.INVISIBLE);
                omniboxGhostText.setTranslationX(0f);
            }
            if (tabDots != null) {
                tabDots.setSwipe(-1, 0f);
            }
            return;
        }
        if (target != ghostTarget) {
            ghostTarget = target;
            BrowserTab t = tabs.get(target);
            String host = t.isNtp() ? "Tab mới" : UrlClassifier.formatDisplayHost(t.url);
            omniboxGhostText.setText(host.isEmpty() ? t.url : host);
            omniboxGhostText.setVisibility(View.VISIBLE);
        }
        int w = Math.max(1, omniboxTextHolder.getWidth());
        // next tab (to the right) comes in from the right, previous from the left
        float dir = target > activeTabIndex ? 1f : -1f;
        float f = Math.max(0f, Math.min(1f, fraction));
        omniboxText.setTranslationX(-dir * f * w * 0.6f);
        omniboxText.setAlpha(1f - f);
        omniboxGhostText.setTranslationX(dir * (1f - f) * w * 0.6f);
        omniboxGhostText.setAlpha(f);
        if (tabDots != null) {
            tabDots.setSwipe(target, f);
        }
    }

    // ------------------------------------------------------------------ 1.1.4 tab strip

    private void openTabStrip(View bar, int direction, float x) {
        if (tabs.isEmpty() || rootStack == null) { // 1.3.0: one tab opens it too (swipe the card away = fresh tab)
            return;
        }
        if (tabStrip == null) {
            tabStrip = new TabStrip(this, new TabStrip.Host() {
                @Override
                public int count() {
                    return tabs.size();
                }

                @Override
                public int active() {
                    return activeTabIndex;
                }

                @Override
                public Bitmap thumbnail(int index) {
                    if (index < 0 || index >= tabs.size()) {
                        return null;
                    }
                    Bitmap b = tabs.get(index).thumbnail;
                    return b != null && !b.isRecycled() ? b : null;
                }

                @Override
                public String label(int index) {
                    if (index < 0 || index >= tabs.size()) {
                        return "";
                    }
                    BrowserTab t = tabs.get(index);
                    if (t.isNtp()) {
                        return "Tab mới";
                    }
                    String h = UrlClassifier.formatDisplayHost(t.url);
                    return h.isEmpty() ? t.url : h;
                }

                @Override
                public int pageBackground() {
                    return VeloTheme.bg(VeloBrowserActivity.this, isIncognitoMode());
                }

                @Override
                public void select(int index) {
                    if (index >= 0 && index < tabs.size() && index != activeTabIndex) {
                        switchToTab(index);
                    }
                }

                @Override
                public void closeTab(int index) {
                    closeTabFromStrip(index);
                }

                @Override
                public void onStripClosed() {
                    // nothing to restore: the strip only ever drew over the page
                }
            });
        }
        // a fresh preview of the current tab (copied from the frame before the strip draws), so its card
        // shows what is on screen now; the card picks it up as soon as the copy lands
        BrowserTab cur = activeTab();
        if (cur != null) {
            captureThumbnailAsync(cur, false, new Runnable() {
                @Override
                public void run() {
                    if (tabStrip != null && tabStrip.isOpen()) {
                        tabStrip.refreshThumbs();
                    }
                }
            });
        }
        boolean inc = isIncognitoMode();
        tabStrip.setColors(VeloTheme.isDark(this, inc), VeloTheme.accent(this, inc));
        int[] loc = new int[2];
        bar.getLocationInWindow(loc);
        float anchor = direction < 0 ? loc[1] : loc[1] + bar.getHeight();
        tabStrip.open(rootStack, anchor, direction, x);
    }

    /** 1.2.8: a card thrown off the tab strip. The last tab leaves a fresh New Tab page (or ends incognito). */
    private void closeTabFromStrip(int index) {
        if (index < 0 || index >= tabs.size()) {
            return;
        }
        closeTabAt(index);
        if (tabs.isEmpty()) {
            if (tabStrip != null) {
                tabStrip.dismissNow();
            }
            if (isIncognitoMode()) {
                wipeIncognitoAndFinish();
                return;
            }
            createNewTab(UrlClassifier.NTP_URL, true);
        }
    }

    // ------------------------------------------------------------------ 1.1.4 "+" button

    /** "+": just a new tab (1.2.9: no longer opens the address editor and keyboard on top of it). */
    private void openNewTab() {
        createNewTab(UrlClassifier.NTP_URL, true);
    }

    /**
     * 1.2.9: from incognito back to the normal tabs. The incognito tabs stay (kept encrypted) until the user
     * closes them, so they come back the next time incognito opens.
     */
    protected void switchToNormalTabs() {
        if (!isIncognitoMode()) {
            return;
        }
        persistNormalTabs();
        Intent norm = new Intent(this, VeloBrowserActivity.class);
        norm.addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT);
        try {
            startActivity(norm, android.app.ActivityOptions.makeCustomAnimation(
                    this, android.R.anim.fade_in, android.R.anim.fade_out).toBundle());
        } catch (RuntimeException e) {
            startActivity(norm);
        }
    }

    /**
     * Whether the clipboard may hold a link, judged from its description only: reading the text itself
     * makes Android 12+ announce "pasted from clipboard", so that waits until the user picks the item.
     */
    private boolean clipboardMayHoldLink() {
        try {
            android.content.ClipboardManager cm =
                    (android.content.ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
            if (cm == null || !cm.hasPrimaryClip()) {
                return false;
            }
            android.content.ClipDescription d = cm.getPrimaryClipDescription();
            if (d == null || !(d.hasMimeType(android.content.ClipDescription.MIMETYPE_TEXT_PLAIN)
                    || d.hasMimeType(android.content.ClipDescription.MIMETYPE_TEXT_URILIST)
                    || d.hasMimeType(android.content.ClipDescription.MIMETYPE_TEXT_HTML))) {
                return false;
            }
            if (Build.VERSION.SDK_INT >= 31
                    && d.getClassificationStatus() == android.content.ClipDescription.CLASSIFICATION_COMPLETE) {
                // the system already classified the text: show the item only when it found a link
                return d.getConfidenceScore(android.view.textclassifier.TextClassifier.TYPE_URL) >= 0.5f;
            }
            return true;
        } catch (RuntimeException e) {
            return false;
        }
    }

    /** The link the user just copied (reads the clipboard: call only when the user asked for it). */
    private String copiedLink() {
        try {
            android.content.ClipboardManager cm =
                    (android.content.ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
            if (cm == null || !cm.hasPrimaryClip()) {
                return null;
            }
            android.content.ClipData clip = cm.getPrimaryClip();
            if (clip == null || clip.getItemCount() == 0) {
                return null;
            }
            CharSequence t = clip.getItemAt(0).getText();
            if (t == null && clip.getItemAt(0).getUri() != null) {
                t = clip.getItemAt(0).getUri().toString();
            }
            return copiedLinkFrom(t != null ? t.toString() : null);
        } catch (RuntimeException e) {
            return null; // clipboard access refused (background, work profile...)
        }
    }

    /** A single web address (http/https or a bare domain), trimmed; null for anything else. */
    static String copiedLinkFrom(String text) {
        if (text == null) {
            return null;
        }
        String t = text.trim();
        if (t.isEmpty() || t.length() > 2048 || t.indexOf(' ') >= 0 || t.indexOf('\n') >= 0) {
            return null;
        }
        String lower = t.toLowerCase(java.util.Locale.ROOT);
        if (lower.startsWith("http://") || lower.startsWith("https://")) {
            return UrlClassifier.extractHost(t).isEmpty() ? null : t;
        }
        if (lower.contains("://") || lower.startsWith("javascript:") || lower.startsWith("data:")
                || lower.startsWith("file:") || lower.startsWith("intent:")) {
            return null;
        }
        // bare "example.com/path": a dot in the host part and a plausible TLD
        int slash = t.indexOf('/');
        String host = slash >= 0 ? t.substring(0, slash) : t;
        int dot = host.lastIndexOf('.');
        if (dot <= 0 || dot >= host.length() - 2) {
            return null;
        }
        for (int i = 0; i < host.length(); i++) {
            char c = host.charAt(i);
            if (!(Character.isLetterOrDigit(c) || c == '.' || c == '-' || c == ':')) {
                return null;
            }
        }
        return "https://" + t;
    }

    private void showPlusMenu(View anchor) {
        if (plusMenu != null && plusMenu.isShowing()) {
            return;
        }
        if (toolbarSwipe != null) {
            toolbarSwipe.abort();
        }
        final boolean inc = isIncognitoMode();
        java.util.List<PlusMenu.Item> items = new java.util.ArrayList<PlusMenu.Item>();
        items.add(new PlusMenu.Item(VeloIcons.PLUS, inc ? "Tab ẩn danh mới" : "Tab mới", null, new Runnable() {
            @Override
            public void run() {
                openNewTab();
            }
        }));
        if (inc) {
            items.add(new PlusMenu.Item(VeloIcons.TABS, "Về tab thường", null, new Runnable() {
                @Override
                public void run() {
                    switchToNormalTabs();
                }
            }));
        }
        if (!inc) {
            items.add(new PlusMenu.Item(VeloIcons.INCOGNITO, "Tab ẩn danh", null, new Runnable() {
                @Override
                public void run() {
                    openIncognitoWithEclipse(null);
                }
            }));
        }
        if (clipboardMayHoldLink()) {
            items.add(new PlusMenu.Item(VeloIcons.COPY, "Mở link vừa sao chép", null, new Runnable() {
                @Override
                public void run() {
                    String link = copiedLink();
                    if (link != null) {
                        createNewTab(link, true);
                    } else {
                        Toast.makeText(VeloBrowserActivity.this, "Bộ nhớ tạm không có liên kết",
                                Toast.LENGTH_SHORT).show();
                    }
                }
            }));
        }
        final BrowserTab cur = activeTab();
        if (cur != null && !cur.isNtp()) {
            items.add(new PlusMenu.Item(VeloIcons.TABS, "Nhân bản tab này", null, new Runnable() {
                @Override
                public void run() {
                    if (tabs.contains(cur) && !cur.isNtp()) {
                        createNewTab(cur.url, true);
                    }
                }
            }));
        }
        boolean above = !barAbovePage(anchor);
        plusMenu = PlusMenu.show(this, rootStack, anchor, above, items, VeloTheme.isDark(this, inc),
                VeloTheme.surfaceElevated(this, inc), VeloTheme.textPrimary(this, inc),
                VeloTheme.textSecondary(this, inc));
    }

    /** The view sits above the page area (top bar) rather than below it. */
    private boolean barAbovePage(View v) {
        if (v == null || viewportContainer == null) {
            return true;
        }
        int[] a = new int[2];
        int[] p = new int[2];
        v.getLocationInWindow(a);
        viewportContainer.getLocationInWindow(p);
        return a[1] < p[1];
    }

    // ------------------------------------------------------------------ 1.1.4 history on a held address

    /** This tab's back / forward list; picking an entry jumps there. False when there is nothing to show. */
    private boolean showTabHistory() {
        final BrowserTab cur = activeTab();
        if (cur == null || cur.isNtp() || cur.webView == null) {
            return false;
        }
        android.webkit.WebBackForwardList list;
        try {
            list = cur.webView.copyBackForwardList();
        } catch (RuntimeException e) {
            return false;
        }
        int size = list != null ? list.getSize() : 0;
        if (size <= 1) {
            Toast.makeText(this, "Tab này chưa có trang trước", Toast.LENGTH_SHORT).show();
            return true;
        }
        if (toolbarSwipe != null) {
            toolbarSwipe.abort();
        }
        final int current = list.getCurrentIndex();
        VeloSheet sheet = new VeloSheet(this, isIncognitoMode());
        sheet.title("Lịch sử của tab", "Chạm để quay lại trang đó");
        // newest first, at most 15 entries around the current page
        int from = Math.min(size - 1, current + 7);
        int to = Math.max(0, from - 14);
        for (int i = from; i >= to; i--) {
            android.webkit.WebHistoryItem item = list.getItemAtIndex(i);
            if (item == null) {
                continue;
            }
            String title = item.getTitle();
            String host = UrlClassifier.formatDisplayHost(item.getUrl());
            String label = (TextUtils.isEmpty(title) ? host : title);
            if (label == null || label.isEmpty()) {
                label = item.getUrl();
            }
            if (label.length() > 60) {
                label = label.substring(0, 57) + "…";
            }
            final int steps = i - current;
            String icon = steps == 0 ? VeloIcons.CHECK : (steps < 0 ? VeloIcons.BACK : VeloIcons.FORWARD);
            String prefix = steps == 0 ? "Đang xem · " : "";
            sheet.row(icon, prefix + label, steps == 0 ? null : new Runnable() {
                @Override
                public void run() {
                    if (tabs.contains(cur) && cur.webView != null && cur.webView.canGoBackOrForward(steps)) {
                        cur.webView.goBackOrForward(steps);
                        refreshToolbarForActiveTab();
                    }
                }
            });
        }
        sheet.show();
        return true;
    }

    // ------------------------------------------------------------------ 1.1.4 reading & 1.2.1 dynamic media island

    private final Runnable islandSyncRunnable = new Runnable() {
        @Override
        public void run() {
            refreshIslandVisibility();
        }
    };

    private final Runnable mediaIslandTick = new Runnable() {
        @Override
        public void run() {
            if (!activityResumed || readingIsland == null || readingIsland.getParent() == null
                    || !readingIsland.isMediaMode()) {
                return;
            }
            updateReadingIsland();
            rootStack.postDelayed(this, 1000L);
        }
    };

    private void dropMediaIslandDeck() {
        if (mediaIslandDeck != null && mediaIslandDeck.getParent() instanceof ViewGroup) {
            mediaIslandDeck.animate().cancel();
            ((ViewGroup) mediaIslandDeck.getParent()).removeView(mediaIslandDeck);
        }
    }

    private void dropReadingIslandNow() {
        if (rootStack != null) {
            rootStack.removeCallbacks(mediaIslandTick);
        }
        dropMediaIslandDeck();
        if (readingIsland != null && readingIsland.getParent() instanceof ViewGroup) {
            readingIsland.animate().cancel();
            ((ViewGroup) readingIsland.getParent()).removeView(readingIsland);
        }
    }

    private BrowserTab backgroundMediaTab() {
        BrowserTab front = activeTab();
        WebView frontWv = front != null ? front.webView : null;
        WebView sess = VeloMediaService.sessionOwner();
        if (sess != null && sess != frontWv && VeloMediaService.isActiveIn(sess)) {
            for (int i = 0; i < tabs.size(); i++) {
                if (tabs.get(i).webView == sess) {
                    return tabs.get(i);
                }
            }
        }
        for (int i = 0; i < tabs.size(); i++) {
            BrowserTab t = tabs.get(i);
            if (t != front && t.webView != null && VeloVideoBridge.isAudibleMediaPlaying(t.webView)) {
                return t;
            }
        }
        return null;
    }

    private boolean isBackgroundReaderActive() {
        return pageReader != null && pageReader.isActive() && pageReader.tabKey() != activeTab();
    }

    private boolean hasBackgroundMedia() {
        return isBackgroundReaderActive() || backgroundMediaTab() != null;
    }

    private void refreshIslandVisibility() {
        setReadingIslandShown(barsAutoHiddenForIsland);
        refreshDspUiControls();
    }

    private final Runnable dimDspAutoPill = new Runnable() {
        @Override
        public void run() {
            if (dspAutoPill != null && dspAutoPill.getParent() == rootStack && dspAutoPill.getAlpha() > 0.85f) {
                dspAutoPill.animate().alpha(0.84f).setDuration(260L).start();
            }
        }
    };

    private void openAudioDspStudio() {
        VeloAudioDspSheet.show(this, isIncognitoMode(), new Runnable() {
            @Override
            public void run() {
                refreshDspUiControls();
                updateReadingIsland();
            }
        });
    }

    private String appliedDspIconKey;

    private void styleDspToolbarIcons(int barForeground) {
        boolean inc = isIncognitoMode();
        boolean dark = VeloTheme.isDark(this, inc);
        boolean dspOn = VeloAudioDsp.isEnabled(this);
        String key = dspOn + ":" + barForeground + ":" + dark + ":" + inc;
        if (key.equals(appliedDspIconKey)) {
            return;
        }
        appliedDspIconKey = key;
        if (dspBarBtn != null) {
            int ic = dspOn ? 0xFF00E0C8 : VeloTheme.accent(this, inc);
            int bg = dspOn ? (dark ? 0x387C5CFF : 0x247C5CFF) : VeloTheme.accentSoft(this, inc);
            dspBarBtn.setImageDrawable(VeloIcons.chipLayer(this, VeloIcons.EQ, 30, 6, ic, bg));
        }
        if (ytDspBtn != null) {
            ytDspBtn.setImageDrawable(VeloIcons.stroke(this, VeloIcons.EQ, 20,
                    dspOn ? 0xFF00E0C8 : barForeground));
        }
    }

    private void refreshDspUiControls() {
        if (rootStack == null) {
            return;
        }
        BrowserTab cur = activeTab();
        boolean isNtp = cur == null || cur.isNtp();
        boolean dspOn = VeloAudioDsp.isEnabled(this);
        // 1.2.1: "playing" means sound is going out now: a paused or merely present player does not count
        boolean tabAudible = !isNtp && cur.webView != null
                && (VeloVideoBridge.isAudibleMediaPlaying(cur.webView)
                || VeloMediaService.isPlayingIn(cur.webView));
        WebView frontWv = isNtp || cur == null ? null : cur.webView;
        boolean bgPlaying = false;
        if (VeloMediaService.isAnyPlaying() && VeloMediaService.sessionOwner() != frontWv) {
            bgPlaying = true;
        } else {
            for (int i = 0; i < tabs.size(); i++) {
                BrowserTab t = tabs.get(i);
                if (t != cur && t.webView != null && VeloVideoBridge.isAudibleMediaPlaying(t.webView)) {
                    bgPlaying = true;
                    break;
                }
            }
        }

        styleDspToolbarIcons(pageTint().shownForeground());
        if (dspBarBtn != null) {
            boolean showToolbar = VeloAudioDsp.shouldShowToolbarDsp(isNtp, tabAudible, bgPlaying)
                    // 1.3.0: one-row bar + video chip: the capsule is too narrow for both (the site name was
                    // squeezed to a few letters); sound stays one tap away (floating pill, menu › Âm thanh)
                    && !(mergedBarLayout && videoChipBtn.getVisibility() == View.VISIBLE);
            int want = showToolbar ? View.VISIBLE : View.GONE;
            if (dspBarBtn.getVisibility() != want) {
                dspBarBtn.setVisibility(want);
            }
        }

        // Auto-detected floating "Chỉnh âm" pill when audible sound plays on the active tab
        String curHost = isNtp ? "" : UrlClassifier.extractHost(cur.url);
        if (!curHost.isEmpty() && !dspPillDismissedHost.isEmpty() && !curHost.equals(dspPillDismissedHost)) {
            // Navigated to a new site: re-arm automatic audio pill discovery
            dspPillDismissedHost = "";
        }
        boolean dismissedHere = !curHost.isEmpty() && curHost.equals(dspPillDismissedHost);
        boolean showPill = VeloAudioDsp.shouldShowFloatingDspPill(
                tabAudible,
                dismissedHere,
                activeCustomVideoView != null,
                isInPipCompat() || pipSessionFromFullscreen,
                imeKeyboardVisible,
                overlayCoversPage());

        if (!showPill) {
            rootStack.removeCallbacks(dimDspAutoPill);
            if (dspAutoPill != null && dspAutoPill.getParent() == rootStack) {
                final View pill = dspAutoPill;
                pill.animate().cancel();
                long d = VeloMotion.duration(this, VeloMotion.PRESS_MS, true);
                if (d <= 0) {
                    rootStack.removeView(pill);
                } else {
                    pill.setClickable(false);
                    VeloMotion.animate(pill, d, VeloMotion.ACCELERATE, false).alpha(0f).scaleX(0.88f).scaleY(0.88f)
                            .withEndAction(new Runnable() {
                                @Override
                                public void run() {
                                    if (pill.getAlpha() == 0f && pill.getParent() == rootStack) {
                                        rootStack.removeView(pill);
                                    }
                                }
                            }).start();
                }
            }
            return;
        }

        if (dspAutoPill == null) {
            dspAutoPill = new LinearLayout(this);
            dspAutoPill.setTag("velo_dsp_auto_pill");
            dspAutoPill.setOrientation(LinearLayout.HORIZONTAL);
            dspAutoPill.setGravity(Gravity.CENTER_VERTICAL);
            dspAutoPill.setElevation(dp(7));

            LinearLayout tapMain = new LinearLayout(this);
            tapMain.setOrientation(LinearLayout.HORIZONTAL);
            tapMain.setGravity(Gravity.CENTER_VERTICAL);
            tapMain.setPadding(dp(11), dp(7), dp(8), dp(7));
            tapMain.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    openAudioDspStudio();
                }
            });

            dspAutoPillIcon = new ImageView(this);
            tapMain.addView(dspAutoPillIcon, new LinearLayout.LayoutParams(dp(16), dp(16)));

            dspAutoPillLabel = new TextView(this);
            dspAutoPillLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
            dspAutoPillLabel.setTypeface(VeloTheme.medium());
            dspAutoPillLabel.setSingleLine(true);
            dspAutoPillLabel.setPadding(dp(6), 0, 0, 0);
            tapMain.addView(dspAutoPillLabel);
            dspAutoPill.addView(tapMain);

            ImageView closePill = new ImageView(this);
            closePill.setScaleType(ImageView.ScaleType.CENTER);
            closePill.setContentDescription("Ẩn nút nổi Chỉnh âm");
            closePill.setPadding(dp(4), dp(6), dp(9), dp(6));
            closePill.setImageDrawable(VeloIcons.stroke(this, VeloIcons.CLOSE, 13, 0xB8FFFFFF));
            closePill.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    BrowserTab t = activeTab();
                    dspPillDismissedHost = t != null ? UrlClassifier.extractHost(t.url) : "";
                    refreshDspUiControls();
                }
            });
            dspAutoPill.addView(closePill, new LinearLayout.LayoutParams(dp(28), dp(32)));
        }

        int pillFg = dspOn ? 0xFF00E0C8 : 0xFFF2F4FA;
        dspAutoPillIcon.setImageDrawable(VeloIcons.stroke(this, VeloIcons.EQ, 16, pillFg));
        dspAutoPillLabel.setText(dspOn ? ("Chỉnh âm \u2022 " + VeloAudioDsp.shortBadgeLabel(this)) : "Chỉnh âm");
        dspAutoPillLabel.setTextColor(pillFg);
        dspAutoPill.setBackground(VeloTheme.rounded(this,
                dspOn ? 0xEB15182B : 0xE6181B24,
                20f, 1, dspOn ? 0x9900D4C8 : 0x427C5CFF));

        int clearBottom = activeBottomUiClearancePx();
        boolean islandAtBottom = readingIsland != null && readingIsland.getParent() == rootStack
                && readingIsland.getAlpha() > 0.2f
                && (barsAutoHiddenForIsland ? barsHider().bottomHidden() : VeloConfig.isBottomToolbar(this));
        FrameLayout.LayoutParams plp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM | Gravity.END);
        plp.rightMargin = dp(12);
        plp.bottomMargin = clearBottom + dp(islandAtBottom ? 50 : 12);

        boolean alreadyVisible = dspAutoPill.getParent() == rootStack && dspAutoPill.getAlpha() > 0.5f;
        dspAutoPill.setClickable(true);
        if (dspAutoPill.getParent() != rootStack) {
            detachFromParent(dspAutoPill);
            int idx = rootStack.indexOfChild(mainBarsColumn) + 1;
            rootStack.addView(dspAutoPill, Math.max(0, idx), plp);
        } else {
            dspAutoPill.setLayoutParams(plp);
        }
        if (!alreadyVisible) {
            dspAutoPill.animate().cancel();
            long d = VeloMotion.duration(this, VeloMotion.SMALL_MS, false);
            if (d <= 0) {
                dspAutoPill.setAlpha(1f);
                dspAutoPill.setScaleX(1f);
                dspAutoPill.setScaleY(1f);
            } else {
                dspAutoPill.setAlpha(0f);
                dspAutoPill.setScaleX(0.82f);
                dspAutoPill.setScaleY(0.82f);
                VeloMotion.animate(dspAutoPill, d, VeloMotion.EMPHASIZED, false)
                        .alpha(1f).scaleX(1f).scaleY(1f).start();
            }
            rootStack.removeCallbacks(dimDspAutoPill);
            rootStack.postDelayed(dimDspAutoPill, 5500L);
        }
    }

    private int activeBottomUiClearancePx() {
        int clearBottom = 0;
        if (!barsHider().bottomHidden() && bottomNavToolbar != null
                && bottomNavToolbar.getParent() != null && bottomNavToolbar.getVisibility() == View.VISIBLE) {
            clearBottom = bottomNavToolbar.getHeight() > 0 ? bottomNavToolbar.getHeight() : dp(54);
        } else if (bottomNavToolbar != null && bottomNavToolbar.getVisibility() == View.VISIBLE) {
            clearBottom = bottomNavToolbar.getPaddingBottom();
        }
        if (viewportContainer != null) {
            clearBottom = Math.max(clearBottom, viewportContainer.getPaddingBottom());
        }
        return clearBottom;
    }

    /** Shown while the bars are hidden ("● host · 2/3") or while another tab plays video/speech (1.2.1 F2). */
    private void setReadingIslandShown(boolean shown) {
        barsAutoHiddenForIsland = shown;
        if (rootStack == null) {
            return;
        }
        boolean bgMedia = CapsuleBar.shouldShowMediaIsland(hasBackgroundMedia(),
                activeCustomVideoView != null, isInPipCompat() || pipSessionFromFullscreen,
                imeKeyboardVisible, overlayCoversPage());
        if (bgMedia) {
            shown = true;
        }
        if (shown && (activeCustomVideoView != null || isInPipCompat()
                || imeKeyboardVisible || overlayCoversPage())) {
            shown = false; // 1.2.0: the "host · 2/3" pill floated over fullscreen video and the PiP window
        }
        if (!shown) {
            rootStack.removeCallbacks(mediaIslandTick);
            dropMediaIslandDeck();
            if (readingIsland != null && readingIsland.getParent() != null) {
                final CapsuleBar.Island isl = readingIsland;
                isl.animate().cancel();
                long d = VeloMotion.duration(this, VeloMotion.PRESS_MS, true);
                if (d <= 0) {
                    rootStack.removeView(isl);
                } else {
                    isl.setClickable(false);
                    VeloMotion.animate(isl, d, VeloMotion.ACCELERATE, false).alpha(0f).scaleX(0.85f).scaleY(0.85f)
                            .withEndAction(new Runnable() {
                                @Override
                                public void run() {
                                    if (isl.getAlpha() == 0f) {
                                        rootStack.removeView(isl);
                                    }
                                }
                            }).start();
                }
            }
            return;
        }
        if (readingIsland == null) {
            readingIsland = new CapsuleBar.Island(this);
            readingIsland.setTag("velo_reading_island");
            readingIsland.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    if (readingIsland != null && readingIsland.isMediaMode()) {
                        toggleMediaIslandDeck();
                    } else {
                        showBars(true);
                    }
                }
            });
            readingIsland.dismissListener = new CapsuleBar.Island.DismissListener() {
                @Override
                public void onSwipeDismiss() {
                    stopBackgroundIslandMedia();
                }
            };
        }
        boolean bottom = barsAutoHiddenForIsland ? barsHider().bottomHidden() : VeloConfig.isBottomToolbar(this);
        View edgeBar = bottom ? bottomNavToolbar : (ytStatusSpacer != null && ytStatusSpacer.getParent() == mainBarsColumn
                ? ytStatusSpacer : topToolbar);
        int clearBar = 0;
        if (!barsAutoHiddenForIsland && edgeBar != null && edgeBar.getVisibility() == View.VISIBLE) {
            clearBar = edgeBar.getHeight() > 0 ? edgeBar.getHeight() : dp(54);
        }
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER_HORIZONTAL | (bottom ? Gravity.BOTTOM : Gravity.TOP));
        if (bottom) {
            lp.bottomMargin = (barsAutoHiddenForIsland && edgeBar != null ? edgeBar.getPaddingBottom() : clearBar) + dp(6);
        } else {
            lp.topMargin = (barsAutoHiddenForIsland && edgeBar != null ? edgeBar.getPaddingTop() : clearBar) + dp(6);
        }
        boolean alreadyShown = readingIsland.getParent() == rootStack && readingIsland.getAlpha() > 0.9f;
        readingIsland.setClickable(true);
        if (readingIsland.getParent() != rootStack) {
            if (readingIsland.getParent() instanceof ViewGroup) {
                ((ViewGroup) readingIsland.getParent()).removeView(readingIsland);
            }
            // above the page, under the full-screen layers (video, switcher, address editor)
            int idx = rootStack.indexOfChild(mainBarsColumn) + 1;
            rootStack.addView(readingIsland, Math.max(0, idx), lp);
        } else {
            readingIsland.setLayoutParams(lp);
        }
        updateReadingIsland();
        if (!alreadyShown) {
            readingIsland.animate().cancel();
            long d = VeloMotion.duration(this, VeloMotion.SMALL_MS, false);
            if (d <= 0) {
                readingIsland.setAlpha(1f);
                readingIsland.setScaleX(1f);
                readingIsland.setScaleY(1f);
            } else {
                readingIsland.setAlpha(0f);
                readingIsland.setScaleX(0.7f);
                readingIsland.setScaleY(0.7f);
                // 1.2.5: comes up while the bars slide away; a short head start for the bars keeps the two apart
                VeloMotion.animate(readingIsland, d, VeloMotion.EMPHASIZED, false)
                        .setStartDelay(barsAutoHiddenForIsland ? d / 3 : 0L)
                        .alpha(1f).scaleX(1f).scaleY(1f).start();
            }
        }
    }

    private void updateReadingIsland() {
        if (readingIsland == null || readingIsland.getParent() == null) {
            return;
        }
        boolean inc = isIncognitoMode();
        boolean dark = VeloTheme.isDark(this, inc);
        readingIsland.setColors(dark ? 0xF0ECEEF3 : 0xF0171A22, dark ? 0xFF15171D : 0xFFF4F5F8);
        if (isBackgroundReaderActive()) {
            boolean playing = pageReader.isPlaying();
            int accent = VeloTheme.accent(this, inc);
            readingIsland.setMediaContent(playing, pageReader.elapsedSeconds(), accent, pageReader.progressFraction());
            bindMediaIslandDeckIfOpen("\u0110\u1ecdc to \u00b7 " + UrlClassifier.formatDisplayHost(pageReader.pageUrl()),
                    playing, pageReader.currentRateLabel());
            if (playing) {
                scheduleMediaIslandTick();
            } else {
                rootStack.removeCallbacks(mediaIslandTick);
            }
            return;
        }
        BrowserTab bgTab = backgroundMediaTab();
        if (bgTab != null) {
            VeloMediaService.Info info = VeloMediaService.currentInfo();
            boolean playing = info != null ? info.playing : VeloVideoBridge.isAudibleVideoPlaying(bgTab.webView);
            int sec = VeloMediaService.estimatedPositionSeconds();
            int accent = VeloTheme.accent(this, inc);
            readingIsland.setMediaContent(playing, sec, accent, VeloMediaService.estimatedProgress());
            String title = info != null && !TextUtils.isEmpty(info.title)
                    ? info.title : UrlClassifier.formatDisplayHost(bgTab.url);
            float rate = info != null && info.rate > 0f ? info.rate : 1f;
            bindMediaIslandDeckIfOpen(title, playing, VeloMediaFx.RATE_LABELS[VeloMediaFx.rateIndex(rate)]);
            if (playing) {
                scheduleMediaIslandTick();
            } else {
                rootStack.removeCallbacks(mediaIslandTick);
            }
            return;
        }
        rootStack.removeCallbacks(mediaIslandTick);
        dropMediaIslandDeck();
        BrowserTab cur = activeTab();
        String host = cur == null || cur.isNtp() ? "Tab m\u1edbi" : UrlClassifier.formatDisplayHost(cur.url);
        int dot = cur != null && cur.pageTint != 0 && !inc
                ? VeloMotionSpec.photonTone(cur.pageTint, VeloTheme.accent(this, inc), dark)
                : VeloMotionSpec.badgeColor(UrlClassifier.extractHost(cur != null ? cur.url : ""));
        readingIsland.setContent(host, activeTabIndex, tabs.size(), dot);
        readingIsland.setProgress(cur == null || cur.isNtp() ? -1f : VeloMotionSpec.readFraction(cur.readPermille));
    }

    private void scheduleMediaIslandTick() {
        if (rootStack != null && activityResumed) {
            rootStack.removeCallbacks(mediaIslandTick);
            rootStack.postDelayed(mediaIslandTick, 1000L);
        }
    }

    private void bindMediaIslandDeckIfOpen(String title, boolean playing, String speedLabel) {
        if (mediaIslandDeck != null && mediaIslandDeck.getParent() == rootStack) {
            mediaIslandDeck.bind(title, playing, speedLabel, isIncognitoMode());
        }
    }

    private void toggleMediaIslandDeck() {
        if (rootStack == null || readingIsland == null || !readingIsland.isMediaMode()) {
            return;
        }
        if (mediaIslandDeck != null && mediaIslandDeck.getParent() == rootStack && mediaIslandDeck.getVisibility() == View.VISIBLE) {
            final View deck = mediaIslandDeck;
            VeloMotion.hide(deck, VeloMotion.SMALL_MS, 0.92f, 0f, new Runnable() {
                @Override
                public void run() {
                    if (deck.getParent() == rootStack) {
                        rootStack.removeView(deck);
                    }
                }
            });
            return;
        }
        if (mediaIslandDeck == null) {
            mediaIslandDeck = new CapsuleBar.MediaDeck(this, isIncognitoMode(), new CapsuleBar.MediaDeck.Listener() {
                @Override
                public void onJumpToTab() {
                    dropMediaIslandDeck();
                    if (isBackgroundReaderActive()) {
                        int idx = tabs.indexOf(pageReader.tabKey());
                        if (idx >= 0) {
                            switchToTab(idx);
                        }
                        return;
                    }
                    BrowserTab bg = backgroundMediaTab();
                    if (bg != null) {
                        int idx = tabs.indexOf(bg);
                        if (idx >= 0) {
                            switchToTab(idx);
                        }
                    }
                }

                @Override
                public void onStep(int dir) {
                    if (isBackgroundReaderActive()) {
                        pageReader.stepParagraph(dir);
                    } else {
                        VeloMediaService.islandCommand(dir < 0 ? "rw" : "ff", 0f);
                    }
                    updateReadingIsland();
                }

                @Override
                public void onTogglePlay() {
                    if (isBackgroundReaderActive()) {
                        pageReader.togglePause();
                    } else {
                        VeloMediaService.Info info = VeloMediaService.currentInfo();
                        BrowserTab bg = backgroundMediaTab();
                        boolean playing = info != null ? info.playing
                                : (bg != null && VeloVideoBridge.isAudibleVideoPlaying(bg.webView));
                        VeloMediaService.islandCommand(playing ? "pause" : "play", 0f);
                    }
                    updateReadingIsland();
                }

                @Override
                public void onCycleSpeed() {
                    if (isBackgroundReaderActive()) {
                        pageReader.cycleRate();
                    } else {
                        VeloMediaService.Info info = VeloMediaService.currentInfo();
                        float curR = info != null && info.rate > 0f ? info.rate : 1f;
                        int next = (VeloMediaFx.rateIndex(curR) + 1) % VeloMediaFx.RATES.length;
                        VeloMediaService.islandCommand("rate", VeloMediaFx.RATES[next]);
                    }
                    updateReadingIsland();
                }

                @Override
                public void onOpenDsp() {
                    dropMediaIslandDeck();
                    openAudioDspStudio();
                }

                @Override
                public void onStopMedia() {
                    stopBackgroundIslandMedia();
                }
            });
        }
        boolean bottom = ((FrameLayout.LayoutParams) readingIsland.getLayoutParams()).gravity != (Gravity.CENTER_HORIZONTAL | Gravity.TOP);
        FrameLayout.LayoutParams dlp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER_HORIZONTAL | (bottom ? Gravity.BOTTOM : Gravity.TOP));
        FrameLayout.LayoutParams ilp = (FrameLayout.LayoutParams) readingIsland.getLayoutParams();
        if (bottom) {
            dlp.bottomMargin = ilp.bottomMargin + dp(38);
        } else {
            dlp.topMargin = ilp.topMargin + dp(38);
        }
        if (mediaIslandDeck.getParent() instanceof ViewGroup) {
            ((ViewGroup) mediaIslandDeck.getParent()).removeView(mediaIslandDeck);
        }
        int idx = rootStack.indexOfChild(readingIsland) + 1;
        rootStack.addView(mediaIslandDeck, Math.max(0, idx), dlp);
        updateReadingIsland();
        VeloMotion.show(mediaIslandDeck, VeloMotion.SMALL_MS, 0.92f, bottom ? 6f : -6f, null);
    }

    private void stopBackgroundIslandMedia() {
        dropMediaIslandDeck();
        if (isBackgroundReaderActive()) {
            pageReader.stop();
            refreshIslandVisibility();
            return;
        }
        BrowserTab bg = backgroundMediaTab();
        if (bg != null && bg.webView != null) {
            bg.webView.evaluateJavascript("if(window.__veloUserPaused)window.__veloUserPaused();"
                    + "if(window.__veloMediaCmd)window.__veloMediaCmd('pause',0);"
                    + FullscreenVideoLayer.commandJs("pause", 0), null);
            VeloMediaService.clearFor(bg.webView);
            VeloVideoBridge.TabMediaState st = VeloVideoBridge.stateFor(bg.webView);
            if (st != null) {
                VeloVideoBridge.setPlaying(bg.webView, st, false);
            }
        } else {
            VeloMediaService.islandCommand("dismiss", 0f);
        }
        refreshIslandVisibility();
    }

    @Override
    public boolean dispatchTouchEvent(MotionEvent ev) {
        if (ev != null && (ev.getActionMasked() == MotionEvent.ACTION_MOVE
                || ev.getActionMasked() == MotionEvent.ACTION_UP)) {
            lastPageTouchMs = android.os.SystemClock.uptimeMillis();
        }
        if (ev != null && ev.getActionMasked() == MotionEvent.ACTION_DOWN) {
            lastTouchDownMs = android.os.SystemClock.uptimeMillis();
            if (!pipResumeTasks.isEmpty()) {
                cancelKeepPlayingAfterPip();
            }
            if (!isInPipCompat()) {
                BrowserTab t0 = activeTab();
                if (t0 != null && t0.webView != null) {
                    FullscreenVideoLayer.cancelKeepPlayingAfterExit(t0.webView);
                }
            }
            if (mediaIslandDeck != null && mediaIslandDeck.getParent() == rootStack
                    && !isTouchOnView(mediaIslandDeck, ev) && !isTouchOnView(readingIsland, ev)) {
                dropMediaIslandDeck();
            }
        }
        if (ev != null) {
            barsHider().onTouch(ev.getActionMasked()); // 1.2.5: the page box never shrinks under a finger
        }
        if (ev != null && toolbarSwipe().onTouch(ev)) {
            return true;
        }
        return super.dispatchTouchEvent(ev);
    }

    private static boolean isTouchOnView(View v, MotionEvent ev) {
        if (v == null || v.getVisibility() != View.VISIBLE || v.getParent() == null) {
            return false;
        }
        int[] loc = new int[2];
        v.getLocationOnScreen(loc);
        float rx = ev.getRawX();
        float ry = ev.getRawY();
        return rx >= loc[0] && rx < loc[0] + v.getWidth() && ry >= loc[1] && ry < loc[1] + v.getHeight();
    }

    private void closeAllTabs() {
        for (BrowserTab t : tabs) {
            destroyTabWebView(t);
        }
        tabs.clear();
        persistNormalTabs();
        forgetStoredThumbs();
        if (isIncognitoMode()) {
            wipeIncognitoAndFinish();
        } else {
            createNewTab(UrlClassifier.NTP_URL, true);
        }
    }

    protected void wipeIncognitoAndFinish() {
        finish();
    }

    /**
     * First load of a tab whose WebView was (re)created: restore its history when saved and read the page
     * from the HTTP cache when it is there, instead of downloading everything again.
     */
    private void restoreTabContent(BrowserTab tab, WebView wv) {
        if (!isIncognitoMode()) {
            wv.getSettings().setCacheMode(WebSettings.LOAD_CACHE_ELSE_NETWORK);
            tab.cacheFirst = true;
        }
        Bundle state = tab.webState;
        tab.webState = null;
        if (state != null) {
            try {
                android.webkit.WebBackForwardList restored = wv.restoreState(state);
                VeloLog.i(TAG, "restore tab history: entries=" + (restored != null ? restored.getSize() : -1));
                if (restored != null && restored.getSize() > 0) {
                    return;
                }
            } catch (RuntimeException e) {
                VeloLog.w(TAG, "WebView restoreState failed", e);
            }
        }
        wv.loadUrl(tab.url);
    }

    /** Back to normal cache rules once the restored page is up, or before a fresh navigation/reload. */
    private void endCacheFirst(BrowserTab tab) {
        if (tab != null && tab.cacheFirst && tab.webView != null && !isIncognitoMode()) {
            tab.cacheFirst = false;
            tab.webView.getSettings().setCacheMode(WebSettings.LOAD_DEFAULT);
        }
    }

    /** The renderer was killed (memory) or crashed: rebuild this tab instead of letting the app die. */
    private void onTabRendererGone(BrowserTab tab, WebView dead) {
        if (tab == null || tab.webView != dead) {
            return;
        }
        tab.webView = null;
        VeloMediaService.clearFor(dead);
        if (dead.getParent() instanceof ViewGroup) {
            ((ViewGroup) dead.getParent()).removeView(dead);
        }
        try {
            dead.destroy();
        } catch (RuntimeException e) {
            VeloLog.w(TAG, "destroy after renderer gone", e);
        }
        if (tab == activeTab()) {
            switchToTab(activeTabIndex);
        }
    }

    private void destroyTabWebView(BrowserTab tab) {
        if (tab != null && tab.webView != null) {
            WebView wv = tab.webView;
            tab.webView = null;
            tab.readResumedUrl = null; // its page will load again: "Đọc tiếp" may run again
            VeloMediaService.clearFor(wv);
            if (!isIncognitoMode()) {
                try {
                    Bundle b = new Bundle();
                    if (wv.saveState(b) != null) {
                        tab.webState = b;
                    }
                } catch (RuntimeException e) {
                    VeloLog.w(TAG, "WebView saveState skipped", e);
                }
            }
            if (wv.getParent() instanceof ViewGroup) {
                ((ViewGroup) wv.getParent()).removeView(wv);
            }
            wv.stopLoading();
            wv.loadUrl("about:blank");
            wv.destroy();
        }
    }

    /**
     * 1.2.8: a closed tab's WebView goes quiet at once (no more callbacks, page and sound stopped) but is
     * taken down only after the close / switch motion: saving its state and {@code destroy()} cost tens of
     * milliseconds on the UI thread, which showed as a hitch right when the tab card flew away.
     */
    private void retireClosedWebView(BrowserTab tab) {
        if (tab == null || tab.webView == null) {
            return;
        }
        final WebView wv = tab.webView;
        tab.webView = null;
        tab.readResumedUrl = null;
        VeloMediaService.clearFor(wv);
        wv.setWebViewClient(new WebViewClient());
        wv.setWebChromeClient(null);
        wv.setVisibility(View.GONE);
        wv.stopLoading();
        wv.loadUrl("about:blank");
        Runnable finish = new Runnable() {
            @Override
            public void run() {
                if (wv.getParent() instanceof ViewGroup) {
                    ((ViewGroup) wv.getParent()).removeView(wv);
                }
                wv.destroy();
            }
        };
        if (rootStack != null && !isFinishing()) {
            rootStack.postDelayed(finish, 450L);
        } else {
            finish.run();
        }
    }

    private static final int THUMB_W = 270;
    private static final int THUMB_H = 338;
    /** Destination config for PixelCopy; falls back to ARGB_8888 if a device rejects RGB_565. */
    private static Bitmap.Config thumbConfig = Bitmap.Config.RGB_565;

    /**
     * Captures after the page finished loading, once the UI thread is idle (never inside a tap handler).
     */
    private void scheduleThumbnailCapture(final BrowserTab tab) {
        if (tab == null || tab != activeTab()) {
            return;
        }
        viewportContainer.postDelayed(new Runnable() {
            @Override
            public void run() {
                android.os.Looper.myQueue().addIdleHandler(new android.os.MessageQueue.IdleHandler() {
                    @Override
                    public boolean queueIdle() {
                        if (tab == activeTab() && !isFinishing()) {
                            captureThumbnailAsync(tab, true);
                        }
                        return false;
                    }
                });
            }
        }, 400);
    }

    /** Reuses one 270×338 bitmap per tab. */
    private Bitmap thumbTarget(BrowserTab tab) {
        Bitmap b = tab.thumbnail;
        // 1.1.6: previews read back from disk are immutable: PixelCopy / Canvas would reject them and
        // the tab's preview would never refresh again, so draw into a fresh bitmap instead.
        if (b == null || b.isRecycled() || !b.isMutable() || b.getConfig() != thumbConfig) {
            b = Bitmap.createBitmap(THUMB_W, THUMB_H, thumbConfig);
        }
        return b;
    }

    /**
     * Android 8+: PixelCopy copies the WebView's area from the window (no page redraw, result on a
     * callback). Android 7: the old software draw, only when {@code allowSoftware} (idle time).
     */
    private void captureThumbnailAsync(final BrowserTab tab, boolean allowSoftware) {
        captureThumbnailAsync(tab, allowSoftware, null);
    }

    /** {@code done} (may be null) runs on the main thread once the copy finished or was skipped. */
    private void captureThumbnailAsync(final BrowserTab tab, boolean allowSoftware, final Runnable done) {
        if (tab == null || isFinishing() || tab != activeTab() || isInPipCompat() || activeCustomVideoView != null
                || overlayCoversPage()) {
            if (done != null) done.run();
            return;
        }
        final View source = tab.isNtp() ? ntpView : tab.webView;
        if (source == null || !source.isShown() || source.getWidth() < 32 || source.getHeight() < 32) {
            if (done != null) done.run();
            return;
        }
        if (tab.isNtp() || Build.VERSION.SDK_INT < 26) {
            if (allowSoftware || tab.isNtp()) {
                captureThumbnailSoftware(tab, source);
            }
            if (done != null) done.run();
            return;
        }
        int[] loc = new int[2];
        source.getLocationInWindow(loc);
        int srcH = Math.min(source.getHeight(), Math.round(source.getWidth() * (float) THUMB_H / THUMB_W));
        android.graphics.Rect src = new android.graphics.Rect(loc[0], loc[1], loc[0] + source.getWidth(), loc[1] + srcH);
        final Bitmap dest = thumbTarget(tab);
        try {
            android.view.PixelCopy.request(getWindow(), src, dest, new android.view.PixelCopy.OnPixelCopyFinishedListener() {
                @Override
                public void onPixelCopyFinished(int result) {
                    if (result == android.view.PixelCopy.SUCCESS) {
                        storeThumbnail(tab, dest);
                    } else if (result == android.view.PixelCopy.ERROR_DESTINATION_INVALID
                            && thumbConfig == Bitmap.Config.RGB_565) {
                        thumbConfig = Bitmap.Config.ARGB_8888;
                    }
                    if (done != null) done.run();
                }
            }, new android.os.Handler(android.os.Looper.getMainLooper()));
        } catch (RuntimeException e) {
            VeloLog.w(TAG, "PixelCopy unavailable", e);
            if (done != null) done.run();
        }
    }

    /** A Velo layer is on top of the page: a window copy would show that layer, not the page. */
    private boolean overlayCoversPage() {
        return (tabSwitcherOverlay != null && tabSwitcherOverlay.getVisibility() == View.VISIBLE)
                || (omniboxOverlay != null && omniboxOverlay.getVisibility() == View.VISIBLE)
                || (switchCover != null && switchCover.getVisibility() == View.VISIBLE)
                || (tabStrip != null && tabStrip.isShowing());
    }

    private void captureThumbnailSoftware(BrowserTab tab, View source) {
        try {
            Bitmap bmp = thumbTarget(tab);
            Canvas canvas = new Canvas(bmp);
            canvas.drawColor(VeloTheme.bg(this, isIncognitoMode()));
            float scale = (float) THUMB_W / (float) source.getWidth();
            canvas.scale(scale, scale);
            canvas.translate(-source.getScrollX(), -source.getScrollY());
            source.draw(canvas);
            storeThumbnail(tab, bmp);
        } catch (RuntimeException e) {
            VeloLog.w(TAG, "Thumbnail capture skipped", e);
        }
    }

    private void storeThumbnail(BrowserTab tab, Bitmap bmp) {
        if (!tabs.contains(tab)) {
            return;
        }
        // the previous bitmap (if replaced) may still be bound to a card or a transition: no recycle()
        tab.thumbnail = bmp;
        tab.thumbVersion++;
        tab.thumbTimeMs = System.currentTimeMillis();
        if (!isIncognitoMode() && tab.thumbTimeMs - tab.thumbSavedMs > 4000L) {
            tab.thumbSavedMs = tab.thumbTimeMs;
            TabThumbStore.saveThumb(this, tab.id, bmp);
        }
        if (tabSwitcherOverlay != null && tabSwitcherOverlay.getVisibility() == View.VISIBLE) {
            tabSwitcherOverlay.updateThumbnail(tab.id, bmp, tab.thumbVersion);
        }
    }

    /** (1.1.7) "Midnight": the night closes in from the edges, then incognito opens out of it. */
    private void openIncognitoWithEclipse() {
        openIncognitoWithEclipse(null);
    }

    /**
     * 1.2.8: every way into incognito (tab switcher, + menu, tab-button sheet, ⋮ menu, links opened
     * in incognito) plays the night. {@code initialUrl}: page to open there, or null.
     */
    private void openIncognitoWithEclipse(String initialUrl) {
        final Intent i = new Intent(VeloBrowserActivity.this, VeloIncognitoActivity.class);
        if (initialUrl != null) {
            i.putExtra(EXTRA_INITIAL_URL, initialUrl);
        }
        boolean played = VeloPlayFx.eclipseThen(rootStack, new Runnable() {
            @Override
            public void run() {
                if (isFinishing() || isDestroyed()) {
                    return;
                }
                i.putExtra(VeloPlayFx.EXTRA_ECLIPSE, true);
                // no system slide on top of the night (Android 14+ ignores overridePendingTransition here)
                startActivity(i, android.app.ActivityOptions.makeCustomAnimation(
                        VeloBrowserActivity.this, 0, 0).toBundle());
                overridePendingTransition(0, 0);
                // the night stays until this screen is hidden (onStop), at most 4 s
                rootStack.postDelayed(clearEclipseRunnable, 4000);
            }
        });
        if (!played) {
            VeloMotion.startActivity(this, i);
        }
    }

    private final Runnable clearEclipseRunnable = new Runnable() {
        @Override
        public void run() {
            VeloPlayFx.clearEclipse(rootStack);
        }
    };

    /** (1.1.7) Effects gate, read once per resume (and when Settings returns). */
    private boolean playFxOn = false;

    private final VeloPlayFx.Celebrator downloadCelebrator = new VeloPlayFx.Celebrator() {
        @Override
        public void onDownloadFinished(String name) {
            if (activityResumed && !isFinishing()) {
                VeloPlayFx.celebrate(rootStack, menuBtn);
            }
        }
    };

    private long switcherOpenSeq = 0;

    private void showTabSwitcher() {
        if (tabSwitcherOverlay.getVisibility() == View.VISIBLE && tabSwitcherOverlay.getAlpha() == 1f) {
            return;
        }
        final BrowserTab cur = activeTab();
        final long seq = ++switcherOpenSeq;
        if (cur != null && !cur.isNtp() && Build.VERSION.SDK_INT >= 26 && !overlayCoversPage()
                && (System.currentTimeMillis() - cur.thumbTimeMs > 1500L || cur.thumbScrollDirty)) {
            // Copy the page that is on screen *before* the switcher draws over it; never wait > 60 ms.
            final boolean[] opened = {false};
            final Runnable open = new Runnable() {
                @Override
                public void run() {
                    if (!opened[0] && seq == switcherOpenSeq) {
                        opened[0] = true;
                        openTabSwitcherNow();
                    }
                }
            };
            captureThumbnailAsync(cur, false, open);
            rootStack.postDelayed(open, 60);
            return;
        }
        openTabSwitcherNow();
    }

    private void openTabSwitcherNow() {
        dropReadingIslandNow();
        refreshTabSwitcherCards();
        reloadStoredThumbs(false);
        tabSwitcherOverlay.revealSelected();
        tabSwitcherOverlay.dealIn(); // 1.1.7 "Bộ bài": cards dealt in one after another
        // grid fades in and grows from 0.96 (220 ms, GPU layer)
        tabSwitcherOverlay.setPivotX(rootStack.getWidth() / 2f);
        tabSwitcherOverlay.setPivotY(rootStack.getHeight() / 2f);
        VeloMotion.show(tabSwitcherOverlay, VeloMotion.LARGE_MS, 0.96f, 0f, null);
    }

    private void hideTabSwitcher() {
        tabSwitcherOverlay.resetSearch();
        VeloMotion.hide(tabSwitcherOverlay, VeloMotion.LARGE_MS, 0.96f, 0f, islandSyncRunnable);
    }

    /** The chosen card's preview zooms to fill the page area, then the real tab takes over. */
    private void selectTabFromSwitcher(final int index) {
        tabSwitcherOverlay.resetSearch(); // 1.1.6: keyboard down, every card back for next time
        if (index < 0 || index >= tabs.size()) {
            hideTabSwitcher();
            return;
        }
        BrowserTab t = tabs.get(index);
        View preview = tabSwitcherOverlay.findCardPreview(t.id);
        long d = VeloMotion.duration(this, VeloMotion.LARGE_MS, false);
        if (preview == null || d <= 0 || !VeloMotion.spatial(this) || viewportContainer.getWidth() == 0
                || preview.getWidth() == 0) {
            hideTabSwitcher();
            switchToTab(index);
            return;
        }
        final ImageView ghost = new ImageView(this);
        Bitmap bmp = t.thumbnail != null && !t.thumbnail.isRecycled() ? t.thumbnail : null;
        if (bmp != null) {
            ghost.setImageBitmap(bmp);
            ghost.setScaleType(ImageView.ScaleType.CENTER_CROP);
        }
        ghost.setBackgroundColor(VeloTheme.bg(this, isIncognitoMode()));
        int[] pv = new int[2];
        int[] root = new int[2];
        int[] vp = new int[2];
        preview.getLocationInWindow(pv);
        rootStack.getLocationInWindow(root);
        viewportContainer.getLocationInWindow(vp);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(viewportContainer.getWidth(), viewportContainer.getHeight());
        lp.leftMargin = vp[0] - root[0];
        lp.topMargin = vp[1] - root[1];
        rootStack.addView(ghost, lp);
        float sx = (float) preview.getWidth() / viewportContainer.getWidth();
        float sy = (float) preview.getHeight() / viewportContainer.getHeight();
        ghost.setPivotX(0f);
        ghost.setPivotY(0f);
        ghost.setScaleX(sx);
        ghost.setScaleY(sy);
        ghost.setTranslationX(pv[0] - vp[0]);
        ghost.setTranslationY(pv[1] - vp[1]);
        suppressSwitchCrossfade = true;
        switchToTab(index);
        suppressSwitchCrossfade = false;
        tabSwitcherOverlay.animate().cancel();
        tabSwitcherOverlay.animate().alpha(0f).setDuration(d).setInterpolator(VeloMotion.DECELERATE).withLayer()
                .withEndAction(new Runnable() {
                    @Override
                    public void run() {
                        tabSwitcherOverlay.setVisibility(View.GONE);
                        VeloMotion.resetTransforms(tabSwitcherOverlay);
                    }
                }).start();
        ghost.bringToFront();
        ghost.animate().scaleX(1f).scaleY(1f).translationX(0f).translationY(0f).setDuration(d)
                .setInterpolator(VeloMotion.EMPHASIZED).withLayer()
                .withEndAction(new Runnable() {
                    @Override
                    public void run() {
                        ghost.animate().alpha(0f).setDuration(VeloMotion.TAB_CROSSFADE_MS)
                                .setInterpolator(VeloMotion.DECELERATE).withEndAction(new Runnable() {
                                    @Override
                                    public void run() {
                                        rootStack.removeView(ghost);
                                    }
                                }).start();
                    }
                }).start();
    }

    private void refreshTabSwitcherCards() {
        List<TabSwitcherView.TabCardModel> cards = new ArrayList<TabSwitcherView.TabCardModel>(tabs.size());
        for (int i = 0; i < tabs.size(); i++) {
            BrowserTab t = tabs.get(i);
            String host = UrlClassifier.extractHost(t.url);
            Bitmap fav = t.favicon != null && !t.favicon.isRecycled() && host.equals(t.faviconHost) ? t.favicon : null;
            TabSwitcherView.TabCardModel card = new TabSwitcherView.TabCardModel(t.id, i, t.title, t.url,
                    t.thumbnail, t.thumbVersion, i == activeTabIndex, t.isNtp() ? 0 : t.pageTint, fav);
            card.sleeping = !t.isNtp() && t.webView == null; // released to save memory (hibernated / restored)
            cards.add(card);
        }
        tabSwitcherOverlay.renderTabs(cards);
    }

    private void showTabQuickMenu() {
        VeloSheet sheet = new VeloSheet(this, isIncognitoMode());
        if (isIncognitoMode()) {
            sheet.row(VeloIcons.INCOGNITO, "Tab ẩn danh mới", new Runnable() {
                @Override
                public void run() {
                    createNewTab(UrlClassifier.NTP_URL, true);
                }
            });
            sheet.row(VeloIcons.TABS, "Về tab thường", new Runnable() {
                @Override
                public void run() {
                    switchToNormalTabs();
                }
            });
            sheet.row(VeloIcons.CLOSE, "Đóng tab hiện tại", new Runnable() {
                @Override
                public void run() {
                    closeCurrentOrReset();
                }
            });
            sheet.row(VeloIcons.DELETE, "Đóng tất cả tab ẩn danh", new Runnable() {
                @Override
                public void run() {
                    closeAllTabs();
                }
            });
        } else {
            sheet.row(VeloIcons.PLUS, "Tab mới", new Runnable() {
                @Override
                public void run() {
                    createNewTab(UrlClassifier.NTP_URL, true);
                }
            });
            sheet.row(VeloIcons.INCOGNITO, "Tab ẩn danh mới", new Runnable() {
                @Override
                public void run() {
                    openIncognitoWithEclipse(null);
                }
            });
            sheet.row(VeloIcons.CLOSE, "Đóng tab hiện tại", new Runnable() {
                @Override
                public void run() {
                    closeCurrentOrReset();
                }
            });
        }
        if (tabs.size() >= 2) {
            sheet.row(VeloIcons.SEARCH, "Tìm tab", new Runnable() {
                @Override
                public void run() {
                    showTabSwitcher();
                    tabSwitcherOverlay.postDelayed(new Runnable() {
                        @Override
                        public void run() {
                            tabSwitcherOverlay.openSearch();
                        }
                    }, 260);
                }
            });
        }
        sheet.show();
    }

    private void closeCurrentOrReset() {
        closeTabAt(activeTabIndex);
        if (tabs.isEmpty()) {
            if (isIncognitoMode()) wipeIncognitoAndFinish();
            else createNewTab(UrlClassifier.NTP_URL, true);
        }
    }

    private void openOmniboxEditor() {
        dropReadingIslandNow();
        showBars(false);
        BrowserTab cur = activeTab();
        omniboxOverlay.setLightTint(cur != null && !cur.isNtp() ? cur.pageTint : 0);
        omniboxOverlay.setMorphSource(capsuleFrame != null && capsuleFrame.isShown() ? capsuleFrame : null);
        omniboxOverlay.show(cur != null ? cur.url : "", cur != null ? cur.title : "");
    }

    private VeloSheet siteCardSheet;

    /** 1.1.2: the ⋮ menu is the "Thẻ trang web" sheet ({@link SiteCardMenu}). */
    private void openOverflowMenu() {
        if (siteCardSheet != null && siteCardSheet.getDialog().isShowing()) {
            return;
        }
        final BrowserTab cur = activeTab();
        final boolean incognito = isIncognitoMode();
        SiteCardMenu.State st = new SiteCardMenu.State();
        st.incognito = incognito;
        st.onWebPage = cur != null && !cur.isNtp() && cur.webView != null
                && cur.url != null && (cur.url.startsWith("http://") || cur.url.startsWith("https://"));
        st.url = cur != null && cur.url != null ? cur.url : "";
        st.title = cur != null && cur.title != null ? cur.title : "";
        if (st.title.equals(st.url)) {
            st.title = "";
        }
        st.canGoForward = cur != null && !cur.isNtp() && cur.webView != null && cur.webView.canGoForward();
        st.loading = cur != null && cur.loading;
        st.bookmarked = cur != null && !cur.isNtp() && storage.isBookmarked(cur.url);
        st.desktop = cur != null && cur.desktopMode;
        st.translated = cur != null && cur.translateTarget != null;
        st.webDark = cur != null ? webDarkFor(cur.url) : VeloConfig.isWebDarkForced(this);
        st.webDarkSite = cur != null && VeloSiteRules.darkOverride(this, cur.url) != null;
        st.textZoom = cur != null ? VeloSiteRules.textZoom(this, cur.url) : 100;
        st.blockedTotal = ShieldsEngine.getTotalBlockedCount();
        st.translateTarget = VeloConfig.getTranslateTarget(this);
        ClosedTab closed = recentClosedTab();
        st.closedTitle = closed == null ? null
                : (!TextUtils.isEmpty(closed.title) ? closed.title : UrlClassifier.formatDisplayHost(closed.url));
        st.geminiReady = !st.incognito && VeloGemini.isConnected(this);
        st.videoAvailable = cur != null && cur.webView != null && VeloVideoBridge.isVideoAvailable(cur.webView);
        st.appName = st.onWebPage && cur != null ? VeloAppLinks.appLabelFor(this, cur.url) : null;
        if (st.onWebPage) {
            st.shieldsOn = ShieldsEngine.isSiteShieldsEnabled(st.url);
            st.blockedHere = ShieldsEngine.getSiteBlockedCount(st.url);
            st.desktopRemembered = VeloSiteRules.isDesktopSite(this, st.url);
            st.autoTranslate = VeloSiteRules.isAutoTranslateSite(this, st.url);
            st.certAccepted = VeloXhrRelay.hasAcceptedCertificate(st.url);
            int tint = cur.pageTint;
            if (tint == 0) {
                Integer remembered = PageTint.recall(UrlClassifier.extractHost(st.url));
                tint = remembered != null ? remembered.intValue() : 0;
            }
            st.tint = tint;
        }
        try {
            siteCardSheet = SiteCardMenu.show(this, st, new SiteCardMenu.Host() {
                @Override
                public void onMenuAction(int actionId) {
                    if (!isFinishing() && !isDestroyed()) {
                        handleOverflowAction(actionId);
                    }
                }

                @Override
                public boolean toggleBookmark() {
                    BrowserTab t = sheetTab(cur);
                    if (t == null) {
                        return false;
                    }
                    boolean added = storage.toggleBookmark(t.title, t.url);
                    if (!incognito) {
                        VeloGoogleSyncManager.syncCloudDriveAsync(VeloBrowserActivity.this, storage);
                    }
                    return added;
                }

                @Override
                public boolean toggleSiteShields() {
                    BrowserTab t = sheetTab(cur);
                    if (t == null) {
                        return true;
                    }
                    boolean on = !ShieldsEngine.isSiteShieldsEnabled(t.url);
                    ShieldsEngine.setSiteShieldsEnabled(VeloBrowserActivity.this, t.url, on, incognito);
                    reloadCurrentTab();
                    return on;
                }

                @Override
                public boolean toggleSiteDesktop() {
                    BrowserTab t = sheetTab(cur);
                    if (t == null) {
                        return cur != null && cur.desktopMode;
                    }
                    boolean on = !t.desktopMode;
                    VeloSiteRules.setDesktopSite(VeloBrowserActivity.this, t.url, on, incognito);
                    t.desktopMode = on;
                    if (t.webView != null) {
                        applyDesktopUserAgent(t);
                        t.webView.loadUrl(t.url); // fresh navigation so the new initial zoom applies
                    }
                    return on;
                }

                @Override
                public boolean toggleSiteTranslate() {
                    BrowserTab t = sheetTab(cur);
                    if (t == null) {
                        return false;
                    }
                    boolean wasOn = t.translateTarget != null
                            || (VeloSiteRules.isAutoTranslateSite(VeloBrowserActivity.this, t.url)
                            && !VeloSiteRules.siteKey(t.url).equals(t.autoTranslateSuppressed));
                    boolean on = !wasOn;
                    VeloSiteRules.setAutoTranslateSite(VeloBrowserActivity.this, t.url, on, incognito);
                    if (on) {
                        t.autoTranslateSuppressed = null;
                        if (t.translateTarget == null) {
                            startTranslation(t, VeloConfig.getTranslateTarget(VeloBrowserActivity.this), true);
                        } else {
                            t.translateAuto = true;
                        }
                        return t.translateTarget != null;
                    }
                    if (t.translateTarget != null) {
                        stopTranslation(t);
                    }
                    t.autoTranslateSuppressed = null;
                    return false;
                }

                @Override
                public boolean toggleWebDark() {
                    BrowserTab t = sheetTab(cur);
                    if (t == null) {
                        return cur != null && webDarkFor(cur.url);
                    }
                    // 1.1.6: the site card's "Tối trang" is this site's own choice
                    boolean on = !webDarkFor(t.url);
                    VeloSiteRules.setDark(VeloBrowserActivity.this, t.url, on,
                            VeloConfig.isWebDarkForced(VeloBrowserActivity.this), incognito);
                    String site = VeloSiteRules.siteKey(t.url);
                    for (BrowserTab o : tabs) {
                        if (o.webView != null && !o.isNtp() && site.equals(VeloSiteRules.siteKey(o.url))) {
                            applyWebDarkSettings(o.webView, o.url);
                            applyWebDarkCss(o.webView, o.url);
                        }
                    }
                    return on;
                }

                @Override
                public int changeTextZoom(int dir) {
                    BrowserTab t = sheetTab(cur);
                    if (t == null) {
                        return 100;
                    }
                    int now = VeloSiteRules.textZoom(VeloBrowserActivity.this, t.url);
                    int next = dir == 0 ? 100 : VeloSiteRules.stepZoom(now, dir);
                    VeloSiteRules.setTextZoom(VeloBrowserActivity.this, t.url, next, incognito);
                    String site = VeloSiteRules.siteKey(t.url);
                    for (BrowserTab o : tabs) {
                        if (o.webView != null && !o.isNtp() && site.equals(VeloSiteRules.siteKey(o.url))) {
                            o.webView.getSettings().setTextZoom(next);
                        }
                    }
                    return next;
                }

                @Override
                public void probePage(final ValueCallback<String> cb) {
                    BrowserTab t = sheetTab(cur);
                    if (t == null || t.webView == null) {
                        cb.onReceiveValue(null);
                        return;
                    }
                    try {
                        t.webView.evaluateJavascript(SiteCardMenu.PROBE_JS, cb);
                    } catch (RuntimeException e) {
                        VeloLog.w(TAG, "menu probe failed", e);
                        cb.onReceiveValue(null);
                    }
                }

                @Override
                public void reopenClosedTab() {
                    ClosedTab c = recentClosedTab();
                    if (c != null) {
                        hideUndoBar(false);
                        restoreClosedTab(c);
                    }
                }
            });
        } catch (RuntimeException e) {
            VeloLog.w(TAG, "site card menu failed", e);
        }
    }

    /** The tab the open menu was built for, only while it is still the active web page. */
    private BrowserTab sheetTab(BrowserTab built) {
        BrowserTab cur = activeTab();
        if (built == null || cur != built || cur.isNtp() || isFinishing()) {
            return null;
        }
        return cur;
    }

    /** Flips "Làm tối trang web" (all pages) and re-applies it to every open tab; returns the new state. */
    private boolean toggleWebDarkAll() {
        boolean on = !VeloConfig.isWebDarkForced(this);
        VeloConfig.setWebDarkForced(this, on);
        for (BrowserTab t : tabs) {
            if (t.webView != null) {
                applyWebDarkSettings(t.webView, t.url);
                if (!t.isNtp()) {
                    applyWebDarkCss(t.webView, t.url);
                }
            }
        }
        return on;
    }

    private void handleOverflowAction(int actionId) {
        final BrowserTab cur = activeTab();
        switch (actionId) {
            case OverflowMenu.ACTION_FORWARD:
                if (cur != null && cur.webView != null && cur.webView.canGoForward()) {
                    cur.webView.goForward();
                }
                break;
            case OverflowMenu.ACTION_TOGGLE_BOOKMARK:
                if (cur != null && !cur.isNtp()) {
                    boolean added = storage.toggleBookmark(cur.title, cur.url);
                    if (!isIncognitoMode()) {
                        VeloGoogleSyncManager.syncCloudDriveAsync(this, storage);
                    }
                    Toast.makeText(this, added ? "Đã lưu vào dấu trang" : "Đã xóa khỏi dấu trang", Toast.LENGTH_SHORT).show();
                }
                break;
            case OverflowMenu.ACTION_DOWNLOADS:
                VeloSheets.showDownloadsSheet(this, isIncognitoMode(), storage);
                break;
            case OverflowMenu.ACTION_SHARE:
                if (cur != null && !cur.isNtp() && cur.url != null) {
                    Intent send = new Intent(Intent.ACTION_SEND);
                    send.setType("text/plain");
                    send.putExtra(Intent.EXTRA_TEXT, cur.url);
                    if (!TextUtils.isEmpty(cur.title) && !cur.title.equals(cur.url)) {
                        send.putExtra(Intent.EXTRA_SUBJECT, cur.title);
                    }
                    try {
                        startActivity(Intent.createChooser(send, "Chia sẻ trang"));
                    } catch (RuntimeException e) {
                        Toast.makeText(this, "Không mở được bảng chia sẻ", Toast.LENGTH_SHORT).show();
                    }
                }
                break;
            case OverflowMenu.ACTION_SITE_INFO:
                VeloSheets.showSiteInfoSheet(this, cur != null ? cur.url : "", isIncognitoMode(), this);
                break;
            case OverflowMenu.ACTION_RELOAD_OR_STOP:
                if (cur != null && cur.webView != null && !cur.isNtp()) {
                    if (cur.loading) cur.webView.stopLoading();
                    else {
                        endCacheFirst(cur);
                        cur.webView.reload();
                    }
                } else if (cur != null && cur.isNtp()) {
                    ntpView.rebuild();
                }
                break;
            case OverflowMenu.ACTION_NEW_TAB:
                if (isIncognitoMode()) {
                    switchToNormalTabs(); // 1.2.9: "Tab thường" goes back to the normal tabs as they were
                } else {
                    createNewTab(UrlClassifier.NTP_URL, true);
                }
                break;
            case OverflowMenu.ACTION_NEW_INCOGNITO_TAB:
                if (isIncognitoMode()) {
                    createNewTab(UrlClassifier.NTP_URL, true);
                } else {
                    openIncognitoWithEclipse(null);
                }
                break;
            case OverflowMenu.ACTION_HISTORY:
                VeloSheets.showHistorySheet(this, isIncognitoMode(), storage, this);
                break;
            case OverflowMenu.ACTION_CLEAR_DATA:
                VeloClearData.show(this, isIncognitoMode(), this);
                break;
            case OverflowMenu.ACTION_BOOKMARKS:
                VeloSheets.showBookmarksSheet(this, isIncognitoMode(), storage, this);
                break;
            case OverflowMenu.ACTION_FIND_IN_PAGE:
                openFindInPage();
                break;
            case OverflowMenu.ACTION_TOGGLE_DESKTOP:
                if (cur != null) {
                    cur.desktopMode = !cur.desktopMode;
                    if (cur.webView != null) {
                        applyDesktopUserAgent(cur);
                        // A fresh navigation (not reload) so the new initial zoom applies instead of
                        // the previous page scale being restored.
                        if (!cur.isNtp()) cur.webView.loadUrl(cur.url);
                    }
                }
                break;
            case OverflowMenu.ACTION_SHIELDS:
                VeloShieldsActivity.launch(this, !isIncognitoMode() && cur != null && !cur.isNtp() ? cur.url : null);
                break;
            case OverflowMenu.ACTION_SECURE_DNS:
                VeloSecureDnsActivity.launch(this);
                break;
            case OverflowMenu.ACTION_TRANSLATE:
                if (cur != null && cur.translateTarget != null) {
                    stopTranslation(cur);
                } else if (cur != null && !cur.isNtp()
                        && VeloSiteRules.isAutoTranslateSite(this, cur.url)
                        && VeloSiteRules.siteKey(cur.url).equals(cur.autoTranslateSuppressed)) {
                    VeloSiteRules.setAutoTranslateSite(this, cur.url, false, isIncognitoMode());
                    cur.autoTranslateSuppressed = null;
                    Toast.makeText(this, "Đã tắt dịch tự động", Toast.LENGTH_SHORT).show();
                } else if (cur != null) {
                    startTranslation(cur, VeloConfig.getTranslateTarget(this), false);
                }
                break;
            case OverflowMenu.ACTION_TOGGLE_WEB_DARK: {
                boolean on = toggleWebDarkAll();
                Toast.makeText(this, on ? "Đã bật làm tối trang web" : "Trang web hiển thị màu gốc",
                        Toast.LENGTH_SHORT).show();
                break;
            }
            case OverflowMenu.ACTION_SETTINGS:
                VeloSettingsActivity.launch(this, isIncognitoMode(),
                        cur != null && !cur.isNtp() ? cur.url : null);
                break;
            case OverflowMenu.ACTION_READER:
                openReaderMode();
                break;
            case OverflowMenu.ACTION_GEMINI:
                openGemini();
                break;
            case OverflowMenu.ACTION_ASSISTANT:
                if (isIncognitoMode()) {
                    Toast.makeText(this, "Trợ lý Velo không dùng trong tab ẩn danh", Toast.LENGTH_SHORT).show();
                } else {
                    VeloAssistantActivity.launch(this, false);
                }
                break;
            case OverflowMenu.ACTION_READ_ALOUD:
                readPageAloud();
                break;
            case OverflowMenu.ACTION_OPEN_IN_APP:
                if (cur == null || cur.isNtp() || !VeloAppLinks.openInApp(this, cur.url)) {
                    Toast.makeText(this, "Không có ứng dụng mở được trang này", Toast.LENGTH_SHORT).show();
                }
                break;
            case OverflowMenu.ACTION_VIDEO_TOOLS:
                VeloVideoBridge.showVideoActionSheet(this, cur != null ? cur.webView : null, activeCustomVideoView);
                break;
            case OverflowMenu.ACTION_MEDIA:
                VeloMediaFx.showSheet(this, isIncognitoMode(), this);
                break;
            case OverflowMenu.ACTION_ZAPPER:
                startZapper();
                break;
            case OverflowMenu.ACTION_SAVE_PAGE:
                VeloOfflinePages.showSaveSheet(this, isIncognitoMode(),
                        cur != null && !cur.isNtp() ? cur.webView : null,
                        cur != null ? cur.title : "", cur != null ? cur.url : "", this);
                break;
            default:
                break;
        }
    }

    // ------------------------------------------------------------------ 1.0.4 page tools

    private VeloZapper zapper;

    // ------------------------------------------------------------------ 1.1.8 Gemini

    /** Reads the page (article text, or the visible text when there is no article) and opens Gemini. */
    private void openGemini() {
        final BrowserTab cur = activeTab();
        if (cur == null || cur.isNtp() || cur.webView == null) {
            Toast.makeText(this, "Mở một trang web trước", Toast.LENGTH_SHORT).show();
            return;
        }
        if (isIncognitoMode()) {
            Toast.makeText(this, "Gemini không dùng trong tab ẩn danh", Toast.LENGTH_SHORT).show();
            return;
        }
        final String url = cur.url;
        if (VeloGemini.isSensitive(url)) {
            Toast.makeText(this, "Velo không gửi trang ngân hàng, thanh toán hay đăng nhập tới Gemini",
                    Toast.LENGTH_LONG).show();
            return;
        }
        final String vid = VeloYoutubeExtractor.extractVideoId(url);
        final String ytUrl = vid != null ? "https://www.youtube.com/watch?v=" + vid : null;
        final WebView wv = cur.webView;
        wv.evaluateJavascript(VeloReader.EXTRACT_JS, new ValueCallback<String>() {
            @Override
            public void onReceiveValue(String value) {
                if (isFinishing()) {
                    return;
                }
                VeloReader.Article a = VeloReader.parse(value);
                if (a != null && a.textChars() >= VeloReader.MIN_CHARS) {
                    showGeminiSheet(cur, ytUrl, articleText(a));
                    return;
                }
                wv.evaluateJavascript(GEMINI_TEXT_JS, new ValueCallback<String>() {
                    @Override
                    public void onReceiveValue(String raw) {
                        if (!isFinishing()) {
                            Object o = MiniJson.parse(raw);
                            showGeminiSheet(cur, ytUrl, o instanceof String ? (String) o : "");
                        }
                    }
                });
            }
        });
    }

    /** 1.2.3: what the Velo assistant may do with this window (never in incognito). */
    private final VeloAssistantActivity.Browser assistantBridge = new VeloAssistantActivity.Browser() {
        @Override
        public void currentPage(final VeloAssistantActivity.PageCallback cb) {
            final BrowserTab cur = activeTab();
            if (isFinishing() || isIncognitoMode() || cur == null || cur.isNtp() || cur.webView == null
                    || TextUtils.isEmpty(cur.url) || VeloGemini.isSensitive(cur.url)) {
                cb.onPage(null);
                return;
            }
            final String url = cur.url;
            final String vid = VeloYoutubeExtractor.extractVideoId(url);
            final String ytUrl = vid != null ? "https://www.youtube.com/watch?v=" + vid : null;
            final WebView wv = cur.webView;
            wv.evaluateJavascript(VeloReader.EXTRACT_JS, new ValueCallback<String>() {
                @Override
                public void onReceiveValue(String value) {
                    VeloReader.Article a = VeloReader.parse(value);
                    if (a != null && a.textChars() >= VeloReader.MIN_CHARS) {
                        cb.onPage(new VeloGeminiSheet.Page(cur.title, url, articleText(a), ytUrl));
                        return;
                    }
                    wv.evaluateJavascript(GEMINI_TEXT_JS, new ValueCallback<String>() {
                        @Override
                        public void onReceiveValue(String raw) {
                            Object o = MiniJson.parse(raw);
                            cb.onPage(new VeloGeminiSheet.Page(cur.title, url, o instanceof String ? (String) o : "", ytUrl));
                        }
                    });
                }
            });
        }

        @Override
        public void newTab() {
            if (!isFinishing()) {
                createNewTab(UrlClassifier.NTP_URL, true);
            }
        }

        @Override
        public void readPageAloud() {
            if (!isFinishing()) {
                VeloBrowserActivity.this.readPageAloud();
            }
        }

        @Override
        public void seekVideoTo(int seconds) {
            BrowserTab tab = activeTab();
            if (tab != null && tab.webView != null) {
                tab.webView.evaluateJavascript("(function(){var v=document.querySelector('video');"
                        + "if(v){v.currentTime=" + Math.max(0, seconds) + ";v.play&&v.play();}})()", null);
            }
        }
    };

    /** 1.1.8: reads the page in the tab aloud with a small floating player (no reader screen). */
    private void readPageAloud() {
        final BrowserTab cur = activeTab();
        if (cur == null || cur.isNtp() || cur.webView == null || rootStack == null) {
            Toast.makeText(this, "Mở một trang web trước", Toast.LENGTH_SHORT).show();
            return;
        }
        if (pageReader == null) {
            pageReader = new VeloPageReader(this, rootStack, new VeloPageReader.Host() {
                @Override
                public String currentUrlOf(Object tabKey) {
                    if (!(tabKey instanceof BrowserTab) || !tabs.contains(tabKey)) {
                        return null;
                    }
                    BrowserTab t = (BrowserTab) tabKey;
                    String u = t.webView != null ? t.webView.getUrl() : null;
                    return u != null ? u : t.url;
                }

                @Override
                public boolean isFrontTab(Object tabKey) {
                    return activeTab() == tabKey;
                }

                @Override
                public WebView webViewOf(Object tabKey) {
                    return tabKey instanceof BrowserTab ? ((BrowserTab) tabKey).webView : null;
                }

                @Override
                public void onReaderStateChanged() {
                    if (rootStack != null) {
                        rootStack.post(islandSyncRunnable);
                    }
                }

                @Override
                public int bottomClearancePx() {
                    return activeBottomUiClearancePx();
                }
            });
        }
        final String url = cur.webView.getUrl() != null ? cur.webView.getUrl() : cur.url;
        final boolean inc = isIncognitoMode();
        final boolean sensitive = VeloGemini.isSensitive(url);
        final WebView wv = cur.webView;
        wv.evaluateJavascript(VeloPageReader.EXTRACT_PAGE_JS, new ValueCallback<String>() {
            @Override
            public void onReceiveValue(String value) {
                if (isFinishing() || activeTab() != cur) {
                    return;
                }
                VeloPageReader.ExtractedPage ep = VeloPageReader.parseExtractedPage(value);
                if (ep != null && !ep.items.isEmpty()) {
                    pageReader.start(cur, url, ep.items, ep.lang, inc, sensitive);
                    return;
                }
                wv.evaluateJavascript(GEMINI_TEXT_JS, new ValueCallback<String>() {
                    @Override
                    public void onReceiveValue(String raw) {
                        if (isFinishing() || activeTab() != cur) {
                            return;
                        }
                        Object o = MiniJson.parse(raw);
                        String text = o instanceof String ? (String) o : "";
                        pageReader.start(cur, url, VeloPageReader.paragraphs(text, 60000),
                                "", inc, sensitive);
                    }
                });
            }
        });
    }

    private void checkPageReaderSoon() {
        if (pageReader != null && pageReader.isActive() && rootStack != null) {
            rootStack.postDelayed(new Runnable() {
                @Override
                public void run() {
                    if (pageReader != null) {
                        pageReader.checkStillOnPage();
                    }
                }
            }, 350L);
        }
    }

    /** Visible text of any page (no article found): capped, password fields never included. */
    static final String GEMINI_TEXT_JS = "(function(){try{var b=document.body;if(!b)return '';"
            + "var t=(b.innerText||'').replace(/[ \\t]+/g,' ').replace(/\\n{3,}/g,'\\n\\n');"
            + "return t.slice(0,60000);}catch(e){return '';}})()";

    static String articleText(VeloReader.Article a) {
        StringBuilder b = new StringBuilder(a.textChars() + 64);
        if (!TextUtils.isEmpty(a.lead)) {
            b.append(a.lead).append("\n\n");
        }
        for (VeloReader.Block bl : a.blocks) {
            if (!bl.isText()) {
                continue;
            }
            if (bl.type == 'h') {
                b.append("\n## ");
            } else if (bl.type == 'l') {
                b.append("- ");
            }
            b.append(bl.text).append('\n');
        }
        return b.toString();
    }

    private void showGeminiSheet(final BrowserTab tab, String ytUrl, String text) {
        VeloGeminiSheet.show(this, new VeloGeminiSheet.Page(tab.title, tab.url, text, ytUrl),
                new VeloGeminiSheet.Host() {
                    @Override
                    public void seekVideoTo(int seconds) {
                        if (tab.webView != null) {
                            tab.webView.evaluateJavascript("(function(){var v=document.querySelector('video');"
                                    + "if(v){v.currentTime=" + Math.max(0, seconds) + ";v.play&&v.play();}})()", null);
                        }
                    }

                    @Override
                    public void openInNewTab(String u) {
                        createNewTab(u, true);
                    }
                });
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus && activeCustomVideoView != null && !isInPipCompat()) {
            applyFullscreenVideoSystemBars(); // a dialog / the shade / PiP may have brought the bars back
        }
        if (hasFocus && !isIncognitoMode()) {
            // Back from Google AI Studio with a freshly copied key: offer it (clipboard needs window focus).
            VeloGeminiSheet.maybeOfferClipboardKey(this);
        }
    }

    /** Tells the system assistant (Gemini overlay, Circle to Search) which page is open; never in incognito. */
    @Override
    public void onProvideAssistContent(android.app.assist.AssistContent outContent) {
        super.onProvideAssistContent(outContent);
        BrowserTab cur = activeTab();
        if (cur == null || isIncognitoMode() || cur.isNtp() || TextUtils.isEmpty(cur.url)
                || !(cur.url.startsWith("https://") || cur.url.startsWith("http://"))) {
            return;
        }
        try {
            outContent.setWebUri(Uri.parse(cur.url));
        } catch (RuntimeException e) {
            VeloLog.w(TAG, "assist content", e);
        }
    }

    private void openReaderMode() {
        final BrowserTab cur = activeTab();
        if (cur == null || cur.isNtp() || cur.webView == null) {
            Toast.makeText(this, "Mở một bài viết trước", Toast.LENGTH_SHORT).show();
            return;
        }
        final WebView wv = cur.webView;
        wv.evaluateJavascript(VeloReader.EXTRACT_JS, new ValueCallback<String>() {
            @Override
            public void onReceiveValue(String value) {
                if (isFinishing()) {
                    return;
                }
                VeloReader.Article a = VeloReader.parse(value);
                if (a == null || a.textChars() < VeloReader.MIN_CHARS) {
                    Toast.makeText(VeloBrowserActivity.this, "Không tìm thấy nội dung bài viết trên trang này",
                            Toast.LENGTH_SHORT).show();
                    return;
                }
                if (TextUtils.isEmpty(a.url)) {
                    a.url = cur.url;
                }
                if (TextUtils.isEmpty(a.title)) {
                    a.title = cur.title;
                }
                a.userAgent = wv.getSettings().getUserAgentString();
                VeloReader.open(VeloBrowserActivity.this, a, isIncognitoMode());
            }
        });
    }

    private void startZapper() {
        BrowserTab cur = activeTab();
        if (cur == null || cur.isNtp() || cur.webView == null) {
            return;
        }
        if (zapper != null) {
            zapper.stop();
        }
        zapper = VeloZapper.start(this, rootStack, cur.webView, cur.url, isIncognitoMode(), new VeloZapper.Listener() {
            @Override
            public void onRuleSaved(String rule, final Runnable undo) {
                showUndoBar("Đã ẩn, lần sau cũng tự ẩn", new Runnable() {
                    @Override
                    public void run() {
                        undo.run();
                        BrowserTab t = activeTab();
                        if (t != null && t.webView != null && !t.isNtp()) {
                            t.webView.reload();
                        }
                    }
                });
            }

            @Override
            public void onZapperClosed() {
                zapper = null;
            }
        });
    }

    @Override
    public void openUrlInBackgroundTab(String url) {
        if (TextUtils.isEmpty(url)) {
            return;
        }
        createNewTab(url, false);
        Toast.makeText(this, "Đã mở trong tab nền", Toast.LENGTH_SHORT).show();
    }

    @Override
    public void openOfflineFile(File file) {
        if (file == null || !file.isFile()) {
            Toast.makeText(this, "Không tìm thấy trang đã lưu", Toast.LENGTH_SHORT).show();
            return;
        }
        createNewTab(Uri.fromFile(file).toString(), true);
    }

    @Override
    public void evalInActiveTab(String js, ValueCallback<String> cb) {
        BrowserTab cur = activeTab();
        if (cur == null || cur.webView == null || cur.isNtp()) {
            if (cb != null) {
                cb.onReceiveValue(null);
            }
            return;
        }
        cur.webView.evaluateJavascript(js, cb);
    }

    @Override
    public void evalInAllTabs(String js) {
        for (BrowserTab t : tabs) {
            if (t.webView != null && !t.isNtp()) {
                try {
                    t.webView.evaluateJavascript(js, null);
                } catch (RuntimeException e) {
                    VeloLog.w(TAG, "tab script failed", e);
                }
            }
        }
    }

    private void openFindInPage() {
        BrowserTab cur = activeTab();
        if (cur == null || cur.isNtp() || cur.webView == null) {
            Toast.makeText(this, "Mở một trang web trước khi tìm kiếm", Toast.LENGTH_SHORT).show();
            return;
        }
        showBars(false);
        findBar.setVisibility(View.VISIBLE);
        findInput.setText("");
        findInput.requestFocus();
        InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
        if (imm != null) {
            imm.showSoftInput(findInput, InputMethodManager.SHOW_IMPLICIT);
        }
    }

    private void closeFindInPage() {
        findBar.setVisibility(View.GONE);
        BrowserTab cur = activeTab();
        if (cur != null && cur.webView != null) {
            cur.webView.clearMatches();
        }
        InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
        if (imm != null) {
            imm.hideSoftInputFromWindow(findInput.getWindowToken(), 0);
        }
        barsHider().pageSettled(); // 1.3.0: page box sized while still, not at the next scroll
    }

    private boolean isHostAllowedCleartext(String urlOrHost) {
        if (UrlClassifier.isLoopbackUrl(urlOrHost)) {
            return true;
        }
        String host = UrlClassifier.extractHost(urlOrHost);
        if (host.isEmpty()) {
            return false;
        }
        String clean = host.startsWith("www.") && host.length() > 4 ? host.substring(4) : host;
        return httpAllowedHosts.contains(host) || httpAllowedHosts.contains(clean);
    }

    private void allowCleartextForHost(String urlOrHost) {
        String host = UrlClassifier.extractHost(urlOrHost);
        if (!host.isEmpty()) {
            httpAllowedHosts.add(host);
            if (host.startsWith("www.") && host.length() > 4) {
                httpAllowedHosts.add(host.substring(4));
            }
        }
    }

    private long lastSignInRefusalMs = 0L;

    static String resolveGoogleSignInReturnUrl(String currentUrl, String tabUrl, String savedPreSignInUrl) {
        String cont = VeloGoogleSyncManager.extractContinueUrl(currentUrl);
        if (!cont.isEmpty()) {
            return cont;
        }
        cont = VeloGoogleSyncManager.extractContinueUrl(tabUrl);
        if (!cont.isEmpty()) {
            return cont;
        }
        if (tabUrl != null && tabUrl.startsWith("https://")
                && !"accounts.google.com".equals(UrlClassifier.extractHost(tabUrl))) {
            return tabUrl;
        }
        if (savedPreSignInUrl != null && savedPreSignInUrl.startsWith("https://")
                && !"accounts.google.com".equals(UrlClassifier.extractHost(savedPreSignInUrl))) {
            return savedPreSignInUrl;
        }
        return null;
    }

    private static void notePreSignInUrl(BrowserTab tab, String nextUrl) {
        if (tab == null || nextUrl == null) {
            return;
        }
        String host = UrlClassifier.extractHost(nextUrl);
        if ("accounts.google.com".equals(host)) {
            String cont = VeloGoogleSyncManager.extractContinueUrl(nextUrl);
            if (!cont.isEmpty()) {
                tab.preSignInUrl = cont;
            } else if (tab.url != null && tab.url.startsWith("https://")
                    && !"accounts.google.com".equals(UrlClassifier.extractHost(tab.url))) {
                tab.preSignInUrl = tab.url;
            }
        } else if (nextUrl.startsWith("https://")) {
            tab.preSignInUrl = nextUrl;
        }
    }

    private void handOverRefusedGoogleSignIn(WebView view, BrowserTab tab, String url) {
        long now = System.currentTimeMillis();
        if (now - lastSignInRefusalMs < 5000L) {
            return;
        }
        lastSignInRefusalMs = now;
        String back = resolveGoogleSignInReturnUrl(url, tab != null ? tab.url : null,
                tab != null ? tab.preSignInUrl : null);
        Toast.makeText(this, "Mở màn hình đăng nhập Google của Velo...", Toast.LENGTH_SHORT).show();
        VeloGoogleSyncActivity.launchSignIn(this, back);
        if (view != null && view.canGoBack()) {
            view.goBack();
        }
    }

    /**
     * Google refused to sign in inside a normal tab ("This browser or app may not be secure"): hand over to
     * Velo's sign-in screen, which retries with a compatible identity and then reopens the page.
     */
    private boolean maybeHandleGoogleSignInRefusal(WebView view, BrowserTab tab, String url) {
        if (isIncognitoMode() || !VeloGoogleSyncManager.isSignInRejectedUrl(url)) {
            return false;
        }
        view.stopLoading();
        handOverRefusedGoogleSignIn(view, tab, url);
        return true;
    }

    private void openUserTypedInput(String rawInput) {
        String trimmed = rawInput != null ? rawInput.trim() : "";
        boolean explicitHttps = trimmed.regionMatches(true, 0, "https://", 0, 8);
        String resolved = UrlClassifier.resolveInput(trimmed, VeloConfig.getSearchTemplate(this));
        openUrlInternal(resolved, !explicitHttps);
    }

    @Override
    public void openUrlInCurrentTab(String rawUrl) {
        boolean explicitHttps = rawUrl != null && rawUrl.trim().regionMatches(true, 0, "https://", 0, 8);
        openUrlInternal(rawUrl, !explicitHttps);
    }

    private void openUrlInternal(String rawUrl, boolean allowHttpFallbackOnTlsFailure) {
        BrowserTab cur = activeTab();
        if (cur == null) {
            createNewTab(rawUrl, true);
            return;
        }
        cur.appTapAt = 0L; // typed / programmatic loads are not part of a tapped-link chain
        VeloVideoBridge.clearVideoTap(cur.webView); // 1.2.9: nor guarded as a jump after pressing play
        String url = TextUtils.isEmpty(rawUrl) ? UrlClassifier.NTP_URL : rawUrl;
        if (url.startsWith("velo://shields")) {
            VeloShieldsActivity.launch(this, !isIncognitoMode() && !cur.isNtp() ? cur.url : null);
            return;
        }
        if (url.startsWith("velo://dns")) {
            VeloSecureDnsActivity.launch(this);
            return;
        }
        if (url.startsWith("velo://newtab")) {
            if (swipeRefreshLayout != null) {
                swipeRefreshLayout.setRefreshing(false);
            }
            cur.url = UrlClassifier.NTP_URL;
            cur.title = "";
            cur.loading = false;
            cur.pendingHttpUpgradeHost = null;
            resetTabTranslation(cur, false);
            if (cur.webView != null) {
                cur.webView.stopLoading();
                VeloVideoBridge.onMainFrameNavigation(cur.webView, "about:blank");
                cur.webView.loadUrl("about:blank");
                cur.webView.onPause();
                cur.webView.setVisibility(View.GONE);
            }
            ntpView.rebuild();
            showBars(false);
            ntpView.setVisibility(View.VISIBLE);
            persistNormalTabs();
            refreshToolbarForActiveTab();
            return;
        }

        if (url.regionMatches(true, 0, "http://", 0, 7)) {
            if (isHostAllowedCleartext(url)) {
                cur.pendingHttpUpgradeHost = null;
                cur.url = url;
            } else {
                cur.pendingHttpUpgradeHost = UrlClassifier.extractHost(url);
                cur.url = UrlClassifier.upgradeExternalHttpToHttps(url);
            }
        } else if (allowHttpFallbackOnTlsFailure && url.regionMatches(true, 0, "https://", 0, 8)
                && !isHostAllowedCleartext(url)) {
            cur.pendingHttpUpgradeHost = UrlClassifier.extractHost(url);
            cur.url = url;
        } else if (url.regionMatches(true, 0, "https://", 0, 8) && isHostAllowedCleartext(url) && allowHttpFallbackOnTlsFailure) {
            cur.pendingHttpUpgradeHost = null;
            cur.url = UrlClassifier.toHttpFallbackUrl(url);
        } else {
            cur.pendingHttpUpgradeHost = null;
            cur.url = url;
        }
        ntpView.setVisibility(View.GONE);
        WebView wv = ensureWebView(cur);
        if (wv.getParent() == null) {
            viewportContainer.addView(wv, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        }
        wv.onResume();
        wv.setVisibility(View.VISIBLE);
        if (!cur.desktopMode && VeloSiteRules.isDesktopSite(this, cur.url)) {
            cur.desktopMode = true; // "Bản máy tính" remembered for this site (menu site card)
            applyDesktopUserAgent(cur);
        }
        if (shouldResetTranslationOnNavigation(cur.translateTarget, cur.translateAuto, cur.translateDocUrl, cur.url)) {
            resetTabTranslation(cur, false);
        }
        endCacheFirst(cur);
        VeloVideoBridge.onMainFrameNavigation(wv, cur.url);
        wv.loadUrl(cur.url);
        persistNormalTabs();
        refreshToolbarForActiveTab();
    }

    @Override
    public void openUrlInNewTab(String url, boolean incognitoTarget) {
        if (incognitoTarget && !isIncognitoMode()) {
            openIncognitoWithEclipse(url);
            return;
        }
        createNewTab(url, true);
    }

    @Override
    public void reloadCurrentTab() {
        BrowserTab cur = activeTab();
        endCacheFirst(cur);
        if (cur != null && cur.webView != null && !cur.isNtp()) {
            cur.webView.reload();
        }
    }

    // ---- 1.3.0 VeloClearData.Host

    @Override
    public WebView anyWebView() {
        BrowserTab cur = activeTab();
        if (cur != null && cur.webView != null) {
            return cur.webView;
        }
        for (BrowserTab t : tabs) {
            if (t.webView != null) {
                return t.webView;
            }
        }
        return null;
    }

    @Override
    public int openTabCount() {
        return tabs.size();
    }

    @Override
    public void closeAllTabsForClear() {
        if (!isIncognitoMode()) {
            closeAllTabs();
        }
    }

    @Override
    public void onBrowsingDataCleared(int mask) {
        if (isFinishing() || isDestroyed()) {
            return;
        }
        if ((mask & VeloClearData.HISTORY) != 0) {
            lastClosedTab = null; // "Mở lại tab vừa đóng"
            if (omniboxOverlay != null) {
                omniboxOverlay.preload(); // suggestions reload now, not on the next open
            }
        }
        if (ntpView != null) {
            ntpView.rebuild();
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private WebView ensureWebView(final BrowserTab tab) {
        if (tab.webView != null) {
            return tab.webView;
        }
        final boolean inc = isIncognitoMode();
        final WebView wv = new WebView(this) {
            @Override
            protected void onWindowVisibilityChanged(int visibility) {
                if (visibility != View.VISIBLE && VeloVideoBridge.shouldKeepWebViewAwake(getContext(), this)) {
                    super.onWindowVisibilityChanged(View.VISIBLE);
                    return;
                }
                super.onWindowVisibilityChanged(visibility);
            }

            @Override
            protected void onOverScrolled(int scrollX, int scrollY, boolean clampedX, boolean clampedY) {
                super.onOverScrolled(scrollX, scrollY, clampedX, clampedY);
                // Chromium reports here only scroll the page left unused (pull-to-refresh source).
                if (clampedY && scrollY <= 0 && swipeRefreshLayout != null && tab == activeTab()) {
                    swipeRefreshLayout.onContentOverscrolledTop();
                }
            }
        };
        tab.webView = wv;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            wv.setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT, false);
        }

        WebSettings s = wv.getSettings();
        tab.defaultMobileUa = UrlClassifier.buildCleanMobileUserAgent(s.getUserAgentString());
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(!inc || Build.VERSION.SDK_INT >= Build.VERSION_CODES.P);
        s.setDatabaseEnabled(!inc);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setBuiltInZoomControls(true);
        s.setDisplayZoomControls(false);
        s.setSupportZoom(true);
        s.setUseWideViewPort(true);
        s.setLoadWithOverviewMode(true);
        s.setSupportMultipleWindows(true);
        s.setJavaScriptCanOpenWindowsAutomatically(true);
        // Only a tab opened on a saved offline page (inside the app's offline folder) may read file:// URLs.
        s.setAllowFileAccess(VeloOfflinePages.isOfflineUrl(this, tab.url));
        s.setAllowContentAccess(true);
        s.setMixedContentMode(WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE);
        if (inc) {
            s.setCacheMode(WebSettings.LOAD_NO_CACHE);
            s.setSaveFormData(false);
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) {
                CookieManager.getInstance().setAcceptCookie(false);
            }
            CookieManager.getInstance().setAcceptThirdPartyCookies(wv, false);
        } else {
            s.setCacheMode(WebSettings.LOAD_DEFAULT);
            CookieManager.getInstance().setAcceptCookie(true);
            CookieManager.getInstance().setAcceptThirdPartyCookies(wv, true);
        }
        applyWebDarkSettings(wv, tab.url);
        wv.getSettings().setTextZoom(VeloSiteRules.textZoom(this, tab.url));
        applyDesktopUserAgent(tab);
        // 1.2.8: first of all, so every later Velo script can stay out of bot-check pages (see VeloPageGuard)
        VeloWebViewCompat.addDocumentStartScript(wv, VeloPageGuard.PRELUDE_JS, new String[]{"*"});
        VeloWebViewCompat.addDocumentStartScript(wv, VeloGoogleSyncManager.buildUaDataShim(tab.defaultMobileUa),
                new String[]{"https://accounts.google.com"});

        VeloVideoBridge.attachToWebView(wv, this);
        // 1.2.9: before any page script: ad catchers over the player, window.open / form / link traps after
        // a touch on the player (ad code copies window.open on load, so a later script is too late)
        wv.addJavascriptInterface(new VeloPlayerGuard.JumpBridge(wv), VeloPlayerGuard.JS_NAME);
        VeloWebViewCompat.addDocumentStartScript(wv, VeloPageGuard.guard(VeloPlayerGuard.DOC_START_JS), new String[]{"*"});
        // Embedded players live in (often cross-origin) iframes that evaluateJavascript never reaches.
        VeloWebViewCompat.addDocumentStartScript(wv, VeloPageGuard.guard(VeloVideoBridge.buildFrameScript(this)),
                new String[]{"*"});
        // Pages often revoke a blob: URL right after clicking its download link, before Velo reads it.
        VeloWebViewCompat.addDocumentStartScript(wv, VeloPageGuard.guard(BLOB_KEEP_JS), new String[]{"*"});
        // WebView replaces the page's X-Requested-With on XHRs with the package name; relay those requests.
        wv.addJavascriptInterface(VeloXhrRelay.bridge(), VeloXhrRelay.JS_NAME);
        tab.xhrShimAtStart = VeloWebViewCompat.addDocumentStartScript(wv, VeloPageGuard.guard(VeloXhrRelay.SHIM_JS),
                new String[]{"*"});
        tab.translator = VeloTranslator.attach(wv, new VeloTranslator.Listener() {
            @Override
            public void onSourceLanguage(WebView view, String lang) {
                tab.translateSource = lang;
                if (tab.translateTarget != null && VeloTranslator.sameLanguage(lang, tab.translateTarget)) {
                    if (tab.translateAuto) {
                        resetTabTranslation(tab, true);
                        return;
                    }
                    if (tab == activeTab()) {
                        Toast.makeText(VeloBrowserActivity.this, "Trang này đã ở "
                                + VeloTranslator.labelFor(tab.translateTarget), Toast.LENGTH_SHORT).show();
                    }
                }
                if (tab == activeTab()) {
                    updateTranslateBar();
                }
            }

            @Override
            public void onTranslateFailed(WebView view) {
                if (tab == activeTab()) {
                    Toast.makeText(VeloBrowserActivity.this,
                            "Không dịch được trang. Kiểm tra kết nối mạng rồi thử lại.", Toast.LENGTH_SHORT).show();
                }
            }
        });
        wv.addJavascriptInterface(pageDownloads().bridge(), PageDownloads.BRIDGE_NAME);
        wv.addJavascriptInterface(new BarsScrollBridge(tab), "__veloBars");
        if (Build.VERSION.SDK_INT >= 23) {
            final boolean[] settleArmed = {false};
            final long[] lastScrollUptime = {0L};
            final Runnable settled = new Runnable() {
                @Override
                public void run() {
                    settleArmed[0] = false;
                    long rem = lastScrollUptime[0] + 1500L - android.os.SystemClock.uptimeMillis();
                    if (rem > 0) {
                        settleArmed[0] = true;
                        wv.postDelayed(this, Math.max(200L, rem));
                        return;
                    }
                    // 1.1.2 / 1.3.2: no screen copy while a video plays or loading, and throttled to 20 s
                    // (tab switcher, tab strip, tab switch and onPause capture fresh previews on demand).
                    if (tab.loading || VeloVideoBridge.isVideoPlaying(tab.webView)) {
                        return;
                    }
                    if (tab.thumbnail == null || System.currentTimeMillis() - tab.thumbTimeMs > 20_000L) {
                        tab.thumbScrollDirty = false;
                        scheduleThumbnailCapture(tab);
                    }
                }
            };
            wv.setOnScrollChangeListener(new View.OnScrollChangeListener() {
                @Override
                public void onScrollChange(View v, int x, int y, int ox, int oy) {
                    VeloVideoBridge.onWebViewScrolled(wv, x - ox, y - oy);
                    if (tab == activeTab() && scrollIsFromUser()) {
                        onPageScrolledForBars(y, oy);
                    }
                    tab.thumbScrollDirty = true;
                    lastScrollUptime[0] = android.os.SystemClock.uptimeMillis();
                    if (!settleArmed[0] && (tab.thumbnail == null
                            || System.currentTimeMillis() - tab.thumbTimeMs > 20_000L)) {
                        settleArmed[0] = true;
                        v.postDelayed(settled, 1500L);
                    }
                }
            });
        }
        VeloPasswordBridge.attach(this, wv, inc);

        wv.setFindListener(new WebView.FindListener() {
            @Override
            public void onFindResultReceived(int activeMatchOrdinal, int numberOfMatches, boolean isDoneCounting) {
                if (numberOfMatches == 0) {
                    findCountTv.setText("0/0");
                } else {
                    findCountTv.setText((activeMatchOrdinal + 1) + "/" + numberOfMatches);
                }
            }
        });

        wv.setOnLongClickListener(new View.OnLongClickListener() {
            @Override
            public boolean onLongClick(View v) {
                WebView.HitTestResult hit = wv.getHitTestResult();
                if (hit != null && hit.getType() != WebView.HitTestResult.UNKNOWN_TYPE
                        && hit.getType() != WebView.HitTestResult.EDIT_TEXT_TYPE) {
                    VeloSheets.resolveLinkHrefThenShowMenu(
                            VeloBrowserActivity.this, wv, hit, inc, VeloBrowserActivity.this);
                    return true;
                }
                return false;
            }
        });

        wv.setDownloadListener(new DownloadListener() {
            @Override
            public void onDownloadStart(String url, String userAgent, String contentDisposition,
                                        String mimeType, long contentLength) {
                confirmDownload(wv, url, userAgent, contentDisposition, mimeType, contentLength, tab.url);
            }
        });

        wv.setWebViewClient(new WebViewClient() {
            @Override
            public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
                if (request == null || request.getUrl() == null) {
                    return null;
                }
                String pageUrl = tab.url;
                if (request.isForMainFrame() && isPostJumpAfterPlay(view, pageUrl, request)) {
                    // 1.2.9: a form posted into this tab right after a touch on the player (WebView never asks
                    // shouldOverrideUrlLoading about POST): 204 keeps the page where it is
                    VeloJumpLog.add("post", "chặn", request.getUrl().toString());
                    tab.blockedThisPage.incrementAndGet();
                    return new WebResourceResponse("text/plain", "UTF-8", 204, "No Content", null,
                            new java.io.ByteArrayInputStream(new byte[0]));
                }
                if (request.isForMainFrame()) {
                    // a new document (link, reload, back/forward): its ad count starts from zero
                    tab.blockedThisPage.set(0);
                }
                if (ShieldsEngine.shouldBlockRequest(request, pageUrl)) {
                    tab.blockedThisPage.incrementAndGet();
                    return ShieldsEngine.createBlockedResponse(request);
                }
                if (request.isForMainFrame() || isFrameRequest(request)) {
                    final String docUrl = request.getUrl().toString();
                    if (VeloUnblock.precheck(docUrl) && request.isForMainFrame()) {
                        // 1.2.8: just found blocked by the network's DNS. This request was set up before the
                        // proxy existed, so drop it and load again at once (through the proxy).
                        view.post(new Runnable() {
                            @Override
                            public void run() {
                                if (!isFinishing() && tabs.contains(tab) && tab.webView == view) {
                                    view.loadUrl(docUrl);
                                }
                            }
                        });
                        return new WebResourceResponse("text/html", "UTF-8",
                                new java.io.ByteArrayInputStream(new byte[0]));
                    }
                } else {
                    VeloUnblock.precheckAsync(request.getUrl().toString()); // the site's CDN may be blocked too
                }
                VeloVideoBridge.onResourceRequest(view, request, pageUrl);
                return VeloXhrRelay.maybeRelay(request, pageUrl,
                        tab.desktopMode ? VeloDesktopMode.desktopUaFor(tab.defaultMobileUa) : tab.defaultMobileUa);
            }

            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                if (request == null || request.getUrl() == null) {
                    return false;
                }
                String target = request.getUrl().toString();
                if (tab.popupPending && request.isForMainFrame() && resolvePendingPopup(tab, target)) {
                    return true;
                }
                if (target.startsWith("velo://")) {
                    openUrlInCurrentTab(target);
                    return true;
                }
                if (request.isForMainFrame()) {
                    notePreSignInUrl(tab, target);
                }
                if (request.isForMainFrame() && maybeHandleGoogleSignInRefusal(view, tab, target)) {
                    return true;
                }
                if (target.startsWith("http://") && !isHostAllowedCleartext(target)) {
                    if (UrlClassifier.shouldFallbackToHttpsNotice(tab.pendingHttpUpgradeHost, target)) {
                        tab.pendingHttpUpgradeHost = null;
                        allowCleartextForHost(target);
                        return false;
                    }
                    tab.pendingHttpUpgradeHost = UrlClassifier.extractHost(target);
                    String upgraded = UrlClassifier.upgradeExternalHttpToHttps(target);
                    view.loadUrl(upgraded);
                    return true;
                }
                if (!target.startsWith("https://") && !target.startsWith("http://")
                        && !target.startsWith("about:") && !target.startsWith("blob:")
                        && !target.startsWith("data:")) {
                    boolean hasTouch = VeloVideoBridge.hasRecentRealTouch(view, 2200L);
                    boolean blockJumpOn = VeloConfig.isBlockAutoRedirectsEnabled(VeloBrowserActivity.this);
                    if (shouldBlockAutoRedirectOrJump(blockJumpOn, true, request.hasGesture(),
                            request.isRedirect(), tab.loading, hasTouch, false, false)) {
                        ShieldsEngine.recordExternalBlock(tab.url);
                        tab.blockedThisPage.incrementAndGet();
                        return true;
                    }
                    if (blockJumpOn && !request.isRedirect()
                            && isTapHijack(tapOnCurrentPage(tab, view), hitType(view), tappedLinkUrl(view),
                            tab.url, target)) {
                        // 1.2.7: a tap on the page was caught by a script that opens an app (shopee://...)
                        ShieldsEngine.recordExternalBlock(tab.url);
                        tab.blockedThisPage.incrementAndGet();
                        offerBlockedJump(tab, "Đã chặn trang tự mở ứng dụng", "Vẫn mở", new Runnable() {
                            @Override
                            public void run() {
                                confirmExternalSchemeJump(view, target);
                            }
                        });
                        return true;
                    }
                    if (blockJumpOn) {
                        confirmExternalSchemeJump(view, target);
                    } else {
                        handleExternalScheme(view, target);
                    }
                    return true;
                }
                if (request.isForMainFrame() && VeloVideoBridge.recentVideoTap(view, VIDEO_TAP_GUARD_MS + 5000L)) {
                    VeloJumpLog.add("nav", "g=" + request.hasGesture() + " r=" + request.isRedirect() + " player="
                            + VeloVideoBridge.lastTapWasOnPlayer(view), target);
                }
                if (request.isForMainFrame()) {
                    String pageHost = UrlClassifier.extractHost(tab.url);
                    String destHost = UrlClassifier.extractHost(target);
                    boolean sameSite = pageHost.isEmpty() || destHost.isEmpty()
                            || ShieldsMatcher.isSameSite(pageHost, destHost);
                    boolean blockOn = VeloConfig.isBlockAutoRedirectsEnabled(VeloBrowserActivity.this);
                    if (!sameSite && !isTrustedOAuthPopupUrl(target) && !isTrustedOAuthOriginUrl(tab.url)) {
                        boolean hasTouch = VeloVideoBridge.hasRecentRealTouch(view, 2200L);
                        boolean adPopup = ShieldsEngine.shouldBlockPopup(target, tab.url);
                        if (shouldBlockAutoRedirectOrJump(blockOn,
                                false, request.hasGesture(), request.isRedirect(),
                                tab.loading, hasTouch, false, adPopup)) {
                            ShieldsEngine.recordExternalBlock(tab.url);
                            tab.blockedThisPage.incrementAndGet();
                            return true;
                        }
                        if (blockOn && VeloVideoBridge.recentVideoTap(view, VIDEO_TAP_GUARD_MS)
                                && isVideoTapJump(request.isRedirect(), VeloVideoBridge.lastTapWasOnPlayer(view),
                                tappedLinkLeadsTo(tab, view, target))) {
                            // 1.2.9: after a tap on the video / play, the page does not move to another site:
                            // ad scripts fire seconds later, ad links lie over the player, "/go/" pages redirect
                            VeloJumpLog.add("nav", "chặn", target);
                            ShieldsEngine.recordExternalBlock(tab.url);
                            tab.blockedThisPage.incrementAndGet();
                            final String jumpTo = target;
                            offerBlockedJump(tab, "Đã chặn chuyển sang " + UrlClassifier.formatDisplayHost(target),
                                    "Vẫn mở", new Runnable() {
                                        @Override
                                        public void run() {
                                            if (tab.webView == view && tabs.contains(tab)) {
                                                tab.appTapAt = 0L;
                                                VeloVideoBridge.clearVideoTap(view);
                                                view.loadUrl(jumpTo);
                                            }
                                        }
                                    });
                            return true;
                        }
                        if (!request.isRedirect()
                                && VeloConfig.isBlockAutoRedirectsEnabled(VeloBrowserActivity.this)
                                && isTapHijack(tapOnCurrentPage(tab, view), hitType(view), tappedLinkUrl(view),
                                tab.url, target)) {
                            // 1.2.7: the tap was not on a link to that site: an ad script turned it into a jump
                            ShieldsEngine.recordExternalBlock(tab.url);
                            tab.blockedThisPage.incrementAndGet();
                            final String jumpTo = target;
                            offerBlockedJump(tab, "Đã chặn chuyển sang " + UrlClassifier.formatDisplayHost(target),
                                    "Vẫn mở", new Runnable() {
                                        @Override
                                        public void run() {
                                            if (tab.webView == view && tabs.contains(tab)) {
                                                tab.appTapAt = 0L;
                                                view.loadUrl(jumpTo);
                                            }
                                        }
                                    });
                            return true;
                        }
                    }
                }
                if (request.isForMainFrame() && maybeOpenInApp(tab, target, request.hasGesture(),
                        request.isRedirect())) {
                    return true;
                }
                if (request.isForMainFrame() && !request.isRedirect() && !tab.desktopMode
                        && VeloSiteRules.isDesktopSite(VeloBrowserActivity.this, target)) {
                    // entering a site remembered as "Bản máy tính": switch the UA before the request
                    tab.desktopMode = true;
                    applyDesktopUserAgent(tab);
                    String next = VeloConfig.isCleanUrlsEnabled(VeloBrowserActivity.this)
                            ? ShieldsMatcher.cleanTrackingUrl(target) : target;
                    view.loadUrl(next);
                    return true;
                }
                if (VeloConfig.isCleanUrlsEnabled(VeloBrowserActivity.this) && request.isForMainFrame()) {
                    String cleaned = ShieldsMatcher.cleanTrackingUrl(target);
                    if (!cleaned.equals(target)) {
                        view.loadUrl(cleaned);
                        return true;
                    }
                }
                return false;
            }

            @Override
            public void onPageStarted(WebView view, String url, Bitmap favicon) {
                if (VeloVideoBridge.recentVideoTap(view, VIDEO_TAP_GUARD_MS + 5000L)) {
                    VeloJumpLog.add("page", "bắt đầu tải", url); // 1.2.9: also moves that never asked us
                }
                if (tab.popupPending) {
                    if (TextUtils.isEmpty(url) || url.startsWith("about:")) {
                        return; // the empty document every new window starts with
                    }
                    if (resolvePendingPopup(tab, url)) {
                        return;
                    }
                }
                if (tab.isNtp() && (TextUtils.isEmpty(url) || url.startsWith("about:"))) {
                    // The NTP parks its WebView on about:blank; that must not turn the tab into "about:blank".
                    return;
                }
                tab.loading = true;
                tab.docStartUptime = android.os.SystemClock.uptimeMillis();

                checkPageReaderSoon();
                if (tab.readPermille >= 0 && url != null && !url.equals(tab.readUrl)) {
                    rememberReadingPosition(tab); // leaving that page: keep how far it was read
                }
                tab.readPermille = -1; // a new page starts unread
                tab.readUrl = url;
                if (zapper != null && zapper.webView() == view) {
                    zapper.stop();
                }
                if (!TextUtils.isEmpty(url) && !url.startsWith("data:") && !url.startsWith("about:")) {
                    notePreSignInUrl(tab, url);
                    tab.url = url;
                    ShieldsEngine.setLastActivePageUrl(url);
                    VeloVideoBridge.onMainFrameNavigation(view, url);
                }
                applyDesktopViewport(view, tab);
                if (url != null && (url.startsWith("http://") || url.startsWith("https://"))) {
                    // 1.1.6: each site keeps its own text size and dark choice
                    int z = VeloSiteRules.textZoom(VeloBrowserActivity.this, url);
                    if (view.getSettings().getTextZoom() != z) {
                        view.getSettings().setTextZoom(z);
                    }
                    applyWebDarkSettings(view, url);
                }
                if (maybeHandleGoogleSignInRefusal(view, tab, url)) {
                    return;
                }
                if (url != null && "accounts.google.com".equals(UrlClassifier.extractHost(url))) {
                    view.evaluateJavascript(VeloGoogleSyncManager.buildUaDataShim(
                            view.getSettings().getUserAgentString()), null);
                }
                if (tab.translateTarget != null) {
                    resetTabTranslation(tab, false);
                } else {
                    tab.translateSource = null;
                }
                if (tab.faviconHost != null && url != null && !tab.faviconHost.equals(UrlClassifier.extractHost(url))) {
                    tab.favicon = null; // another site: its letter until its own icon arrives
                    tab.faviconHost = null;
                }
                // Known site: paint its colour right away instead of waiting for the page to draw.
                if (!isIncognitoMode() && url != null) {
                    String newHost = UrlClassifier.extractHost(url);
                    Integer known = PageTint.recall(newHost);
                    if (known != null) {
                        tab.pageTint = known;
                    }
                }
                if (tab == activeTab()) {
                    showBars(true);
                    VeloMotion.progressTo(loadProgressBar, 12);
                    playGleam();
                    refreshToolbarForActiveTab();
                }
            }

            @Override
            public void onPageCommitVisible(WebView view, String url) {
                super.onPageCommitVisible(view, url);
                if (!TextUtils.isEmpty(url) && !url.startsWith("about:") && !url.startsWith("data:")) {
                    applyDesktopViewport(view, tab);
                    if ("accounts.google.com".equals(UrlClassifier.extractHost(url))) {
                        view.evaluateJavascript(VeloGoogleSyncManager.buildUaDataShim(
                                view.getSettings().getUserAgentString()), null);
                    }
                    injectShieldsAndMediaScripts(view, url);
                    if (tab == activeTab()) {
                        barsHider().pageSettled();
                    }
                    probePageTint(tab, view, 0L);
                    probePageTint(tab, view, 350L);
                }
            }

            @Override
            public void doUpdateVisitedHistory(WebView view, String url, boolean isReload) {
                super.doUpdateVisitedHistory(view, url, isReload);
                if (tab.isNtp()) {
                    // Late callback from the page that was stopped when the user went Home.
                    return;
                }
                if (!TextUtils.isEmpty(url) && !url.startsWith("about:") && !url.startsWith("data:")) {
                    if (!isReload && tab.readUrl != null && !url.equals(tab.readUrl) && !tab.loading) {
                        // 1.1.7: in-page navigation (single-page sites): the article read so far keeps its place
                        rememberReadingPosition(tab);
                        tab.readPermille = -1;
                        tab.readUrl = url;
                    }
                    if (!isReload && shouldResetTranslationOnNavigation(
                            tab.translateTarget, tab.translateAuto, tab.translateDocUrl, url)) {
                        resetTabTranslation(tab, true);
                    }
                    tab.url = url;
                    VeloVideoBridge.onMainFrameNavigation(view, url);
                    injectShieldsAndMediaScripts(view, url);
                    if (!isReload) {
                        maybeAutoTranslate(tab, view, url);
                    }
                    probePageTint(tab, view, 150L);
                    probePageTint(tab, view, 600L);
                    if (tab == activeTab()) {
                        refreshToolbarForActiveTab();
                    }
                }
            }

            @Override
            public boolean onRenderProcessGone(WebView view, android.webkit.RenderProcessGoneDetail detail) {
                VeloLog.w(TAG, "Renderer gone (crash=" + (detail != null && detail.didCrash()) + "), rebuilding tab", null);
                onTabRendererGone(tab, view);
                return true;
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                tab.loading = false;
                endCacheFirst(tab);
                if (tab == activeTab()) {
                    barsHider().pageSettled(); // 1.2.5: page box sized while the page is still
                }
                if (tab.isNtp()) {
                    if (tab == activeTab()) {
                        VeloMotion.progressHideNow(loadProgressBar);
                        refreshToolbarForActiveTab();
                    }
                    return;
                }
                if (!TextUtils.isEmpty(url) && !url.startsWith("about:") && !url.startsWith("data:")) {
                    if (url.startsWith("https://")) {
                        tab.pendingHttpUpgradeHost = null;
                    }
                    tab.url = url;
                    if (!TextUtils.isEmpty(view.getTitle())) {
                        tab.title = view.getTitle();
                    }
                    if (!url.startsWith("file:")) {
                        storage.recordHistoryAsync(tab.title, url, System.currentTimeMillis(), inc);
                    }
                    maybeResumeReading(tab, view, url);
                    if (tab.pendingScrollY > 0) {
                        final int y = tab.pendingScrollY;
                        final WebView restoreWv = view;
                        tab.pendingScrollY = 0;
                        view.postDelayed(new Runnable() {
                            @Override
                            public void run() {
                                if (restoreWv.getScrollY() < y / 4) {
                                    restoreWv.scrollTo(0, y);
                                }
                            }
                        }, 350);
                    }
                    String searched = UrlClassifier.extractSearchQuery(url);
                    if (!searched.isEmpty()) {
                        storage.recordSearchAsync(searched, System.currentTimeMillis(), inc);
                    }
                    if ("accounts.google.com".equals(UrlClassifier.extractHost(url))) {
                        CookieManager.getInstance().flush();
                        if (!inc) {
                            final String finishedUrl = url;
                            view.evaluateJavascript(VeloGoogleSyncManager.REJECTED_PAGE_PROBE_JS,
                                    new ValueCallback<String>() {
                                        @Override
                                        public void onReceiveValue(String v) {
                                            if (v != null && v.contains("1") && tab.webView == view) {
                                                handOverRefusedGoogleSignIn(view, tab, finishedUrl);
                                            }
                                        }
                                    });
                        }
                    }
                    VeloGoogleSyncManager.onPageLoadedCheckSync(VeloBrowserActivity.this, storage, url, inc);
                    persistNormalTabs();
                    applyDesktopViewport(view, tab);
                    fitDesktopPageToWidth(view, tab);
                    injectShieldsAndMediaScripts(view, url);
                    maybeAutoTranslate(tab, view, url);
                    VeloPasswordBridge.onPageFinished(view, url);
                    probePageTint(tab, view, 0L);
                    probePageTint(tab, view, 1200L, true);
                }
                scheduleThumbnailCapture(tab);
                if (tab == activeTab()) {
                    VeloMotion.progressTo(loadProgressBar, 100);
                    if (swipeRefreshLayout != null) {
                        swipeRefreshLayout.setRefreshing(false);
                    }
                    refreshToolbarForActiveTab();
                }
            }

            @Override
            public void onReceivedError(WebView view, WebResourceRequest request, WebResourceError error) {
                if (request != null && request.isForMainFrame()) {
                    if (tab == activeTab() && swipeRefreshLayout != null) {
                        swipeRefreshLayout.setRefreshing(false);
                    }
                    String failing = request.getUrl() != null ? request.getUrl().toString() : "";
                    int errCode = error != null ? error.getErrorCode() : 0;
                    boolean dnsOrOffline = errCode == WebViewClient.ERROR_HOST_LOOKUP;
                    if (VeloBlockCheck.worthChecking(errCode)) {
                        maybeOfferSecureDnsFor(tab, failing); // 1.2.8: the network may be blocking the site
                    }
                    if (!dnsOrOffline && failing.startsWith("https://")
                            && UrlClassifier.shouldFallbackToHttpsNotice(tab.pendingHttpUpgradeHost, failing)) {
                        tab.pendingHttpUpgradeHost = null;
                        allowCleartextForHost(failing);
                        String httpUrl = UrlClassifier.toHttpFallbackUrl(failing);
                        tab.url = httpUrl;
                        view.loadUrl(httpUrl);
                    }
                }
            }

            /** 1.2.4: sites behind HTTP Basic / Digest sign-in (routers, intranet pages) ask for the account. */
            @Override
            public void onReceivedHttpAuthRequest(WebView view, final android.webkit.HttpAuthHandler handler,
                                                  String host, String realm) {
                if (handler == null) {
                    return;
                }
                if (isFinishing() || tab != activeTab()) {
                    handler.cancel();
                    return;
                }
                showHttpAuthDialog(handler, host, realm, tab.url != null && tab.url.startsWith("http://"));
            }

            @Override
            public void onReceivedSslError(final WebView view, final SslErrorHandler handler, final SslError error) {
                String failing = (error != null && !TextUtils.isEmpty(error.getUrl())) ? error.getUrl() : tab.url;
                if (UrlClassifier.shouldFallbackToHttpsNotice(tab.pendingHttpUpgradeHost, failing)) {
                    if (handler != null) {
                        handler.cancel();
                    }
                    tab.pendingHttpUpgradeHost = null;
                    allowCleartextForHost(failing);
                    String httpUrl = UrlClassifier.toHttpFallbackUrl(failing);
                    tab.url = httpUrl;
                    view.loadUrl(httpUrl);
                    return;
                }
                if (handler == null) {
                    return;
                }
                String sslHost = UrlClassifier.extractHost(failing);
                String pageHost = UrlClassifier.extractHost(tab.url);
                if (!sslHost.isEmpty() && sslHost.equals(pageHost)) {
                    // a blocked site answered by the operator's warning server has the wrong certificate
                    if (VeloUnblock.canRoute(sslHost)) {
                        handler.cancel(); // no certificate question: try the real site through the proxy first
                        maybeOfferSecureDnsFor(tab, failing);
                        return;
                    }
                    maybeOfferSecureDnsFor(tab, failing);
                }
                if (isFinishing() || (!sslHost.isEmpty() && !pageHost.isEmpty() && !ShieldsMatcher.isSameSite(sslHost, pageHost))) {
                    handler.cancel();
                    return;
                }
                new AlertDialog.Builder(VeloBrowserActivity.this)
                        .setTitle("Chứng chỉ bảo mật chưa xác thực")
                        .setMessage("Chứng chỉ HTTPS của " + UrlClassifier.formatDisplayHost(failing)
                                + " không hợp lệ hoặc tự ký. Bạn có muốn quay lại an toàn?")
                        .setPositiveButton("Quay lại an toàn", new DialogInterface.OnClickListener() {
                            @Override
                            public void onClick(DialogInterface d, int w) {
                                handler.cancel();
                            }
                        })
                        .setNegativeButton("Vẫn tiếp tục", new DialogInterface.OnClickListener() {
                            @Override
                            public void onClick(DialogInterface d, int w) {
                                VeloXhrRelay.rememberAcceptedCertificate(failing,
                                        error != null ? error.getCertificate() : null);
                                handler.proceed();
                            }
                        })
                        .setOnCancelListener(new DialogInterface.OnCancelListener() {
                            @Override
                            public void onCancel(DialogInterface d) {
                                handler.cancel();
                            }
                        })
                        .show();
            }
        });

        wv.setWebChromeClient(new WebChromeClient() {
            /** 1.1.4: the page's icon becomes the capsule's site badge (kept small: at most 64 px). */
            @Override
            public void onReceivedIcon(WebView view, Bitmap icon) {
                if (icon == null || icon.isRecycled() || icon.getWidth() < 8 || icon.getHeight() < 8) {
                    return;
                }
                String host = UrlClassifier.extractHost(view.getUrl() != null ? view.getUrl() : tab.url);
                if (host.isEmpty()) {
                    return;
                }
                Bitmap small = icon;
                try {
                    int side = Math.max(icon.getWidth(), icon.getHeight());
                    if (side > 64) {
                        float k = 64f / side;
                        small = Bitmap.createScaledBitmap(icon, Math.max(1, Math.round(icon.getWidth() * k)),
                                Math.max(1, Math.round(icon.getHeight() * k)), true);
                    } else {
                        small = icon.copy(icon.getConfig() != null ? icon.getConfig() : Bitmap.Config.ARGB_8888, false);
                    }
                } catch (RuntimeException | OutOfMemoryError e) {
                    return;
                }
                if (small == null) {
                    return;
                }
                tab.favicon = small;
                tab.faviconHost = host;
                if (!isIncognitoMode()) {
                    TabThumbStore.saveFavicon(VeloBrowserActivity.this, tab.id, host, small);
                }
                if (tab == activeTab()) {
                    refreshToolbarForActiveTab();
                }
            }

            /**
             * 1.1.2: Android WebView paints its own grey "play" poster (a large, blurry triangle) on every
             * video that has no poster / first frame yet; desktop and mobile browsers paint nothing. A
             * transparent poster lets the page's own player background show instead.
             */
            @Override
            public Bitmap getDefaultVideoPoster() {
                return VeloVideoBridge.transparentVideoPoster();
            }

            @Override
            public void onProgressChanged(WebView view, int newProgress) {
                // Hide ads as soon as the document exists instead of after the first paint.
                String pu = view.getUrl();
                if (newProgress >= 20 && pu != null && (pu.startsWith("http://") || pu.startsWith("https://"))
                        && !pu.equals(tab.earlyCosmeticUrl) && !VeloPageGuard.isCheckUrl(pu)
                        && ShieldsEngine.areRulesLoaded()) {
                    tab.earlyCosmeticUrl = pu;
                    injectCosmeticCss(view, pu);
                }
                if (tab == activeTab() && !tab.isNtp()) {
                    if (pillRing != null) {
                        // 1.1.7 ink progress: the more ads blocked on this site, the more violet the ink
                        pillRing.setHeat(playFxOn ? PlayFxSpec.shieldHeat(ShieldsEngine.getSiteBlockedCount(tab.url)) : 0f);
                    }
                    if (newProgress >= 100) {
                        armLoadWatchdog(tab, view);
                        VeloMotion.progressTo(loadProgressBar, 100);
                        if (swipeRefreshLayout != null && swipeRefreshLayout.isRefreshing()) {
                            swipeRefreshLayout.setRefreshing(false);
                        }
                    } else {
                        int clamped = Math.max(10, newProgress);
                        int curShown = loadProgressBar.getProgress() / 100;
                        if (loadProgressBar.getVisibility() != View.VISIBLE || Math.abs(clamped - curShown) >= 3) {
                            VeloMotion.progressTo(loadProgressBar, clamped);
                        }
                    }
                }
            }

            @Override
            public void onReceivedTitle(WebView view, String title) {
                if (!TextUtils.isEmpty(title) && !"about:blank".equals(title) && !title.equals(tab.title)) {
                    tab.title = title;
                    persistNormalTabs();
                }
            }

            @Override
            public boolean onCreateWindow(WebView view, boolean isDialog, final boolean isUserGesture, Message resultMsg) {
                if (resultMsg == null || !(resultMsg.obj instanceof WebView.WebViewTransport)) {
                    return false;
                }
                final boolean hasRecentTouch = VeloVideoBridge.hasRecentRealTouch(view, 2200L);
                final boolean blockPopupsOn = VeloConfig.isBlockPopupsEnabled(VeloBrowserActivity.this);
                if (VeloVideoBridge.recentVideoTap(view, VIDEO_TAP_GUARD_MS)) {
                    VeloJumpLog.add("popup", "mở cửa sổ g=" + isUserGesture + " player="
                            + VeloVideoBridge.lastTapWasOnPlayer(view), tappedLinkUrl(view));
                }
                if (blockPopupsOn && VeloVideoBridge.recentVideoTap(view, VIDEO_TAP_GUARD_MS)
                        && VeloVideoBridge.lastTapWasOnPlayer(view)) {
                    // 1.2.9: the tap was on the video: no window of any site (same-site "tab-under" copies too)
                    VeloJumpLog.add("popup", "chặn", "");
                    ShieldsEngine.recordExternalBlock(tab.url);
                    tab.blockedThisPage.incrementAndGet();
                    return false;
                }
                WebView.HitTestResult hit = view.getHitTestResult();
                int hitType = hit != null ? hit.getType() : WebView.HitTestResult.UNKNOWN_TYPE;
                String extra = (hitType == WebView.HitTestResult.SRC_ANCHOR_TYPE
                        || hitType == WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE) ? hit.getExtra() : null;
                // 1.2.7: with "Chặn cửa sổ bật lên" on, a tap on a link no longer opens that link here: an ad
                // script may have caught the tap and opened its own window. The window below shows its real
                // address first, and resolvePendingPopup checks it against the tapped link.
                if (!TextUtils.isEmpty(extra) && !blockPopupsOn) {
                    String pageHost = UrlClassifier.extractHost(tab.url);
                    String destHost = UrlClassifier.extractHost(extra);
                    boolean sameSite = !pageHost.isEmpty() && !destHost.isEmpty()
                            && ShieldsMatcher.isSameSite(pageHost, destHost);
                    boolean adPopup = !sameSite && ShieldsEngine.shouldBlockPopup(extra, tab.url);
                    if (!shouldAllowPopupWindow(blockPopupsOn, isUserGesture, hasRecentTouch, sameSite, adPopup, extra)) {
                        ShieldsEngine.recordExternalBlock(tab.url);
                        tab.blockedThisPage.incrementAndGet();
                        return false;
                    }
                    if (!((isUserGesture || hasRecentTouch) && maybeOpenInApp(tab, extra, true, false))) {
                        createNewTab(extra, true);
                    }
                    return false;
                }
                if (blockPopupsOn && !isUserGesture && !hasRecentTouch) {
                    ShieldsEngine.recordExternalBlock(tab.url);
                    tab.blockedThisPage.incrementAndGet();
                    return false;
                }
                // 1.2.4: the new window is a real tab WebView, so the page keeps window.opener / postMessage
                // ("Đăng nhập bằng Google / Facebook", payment pop-ups). It joins the tab list only when
                // its first address passed the pop-up checks (see resolvePendingPopup).
                final BrowserTab pop = new BrowserTab(null, "about:blank", "", tab.desktopMode);
                pop.popupPending = true;
                pop.openedByScript = true;
                pop.popupOpenerId = tab.id;
                pop.popupOpenerUrl = tab.url;
                pop.preSignInUrl = tab.url;
                pop.popupGesture = isUserGesture;
                pop.popupTouch = hasRecentTouch;
                pop.popupBlockOn = blockPopupsOn;
                pop.popupTappedLink = tappedLinkUrl(view);
                pop.popupVideoTap = VeloVideoBridge.recentVideoTap(view, VIDEO_TAP_GUARD_MS);
                pop.popupOnPlayer = VeloVideoBridge.lastTapWasOnPlayer(view);
                pop.popupHitType = hitType;
                pop.popupTapOnPage = tapOnCurrentPage(tab, view);
                final WebView popWv;
                try {
                    popWv = ensureWebView(pop);
                } catch (RuntimeException e) {
                    VeloLog.w(TAG, "popup window unavailable", e);
                    return false;
                }
                popWv.postDelayed(new Runnable() {
                    @Override
                    public void run() {
                        if (pop.popupPending) {
                            dropPendingPopup(pop); // never navigated: do not keep a hidden page alive
                        }
                    }
                }, POPUP_PENDING_TIMEOUT_MS);
                WebView.WebViewTransport transport = (WebView.WebViewTransport) resultMsg.obj;
                transport.setWebView(popWv);
                resultMsg.sendToTarget();
                VeloWebViewCompat.addDocumentStartScript(popWv,
                        VeloGoogleSyncManager.buildUaDataShim(pop.defaultMobileUa),
                        new String[]{"https://accounts.google.com"});
                return true;
            }

            /** 1.2.4: window.close() of a window the page opened itself (sign-in / payment pop-up). */
            @Override
            public void onCloseWindow(WebView window) {
                if (tab.popupPending) {
                    dropPendingPopup(tab);
                    return;
                }
                if (!tab.openedByScript || tab.webView != window) {
                    return;
                }
                int idx = tabs.indexOf(tab);
                if (idx < 0 || tabs.size() <= 1) {
                    return;
                }
                boolean wasActive = tab == activeTab();
                String openerId = tab.popupOpenerId;
                closeTabAt(idx);
                if (wasActive && openerId != null) {
                    for (int i = 0; i < tabs.size(); i++) {
                        if (openerId.equals(tabs.get(i).id)) {
                            if (i != activeTabIndex) {
                                switchToTab(i);
                            }
                            break;
                        }
                    }
                }
            }

            @Override
            public void onShowCustomView(View view, CustomViewCallback callback) {
                if (activeCustomVideoView != null) {
                    if (callback != null) callback.onCustomViewHidden();
                    return;
                }
                endBarGestures();
                dropReadingIslandNow();
                activeCustomVideoView = view;
                activeCustomVideoCallback = callback;
                // also picks portrait / landscape from the video's shape
                fullscreenVideoContainer.showVideo(view);
                mainBarsColumn.setVisibility(View.GONE);
                applyFullscreenVideoSystemBars();
                VeloVideoBridge.syncBrowserPipState(VeloBrowserActivity.this, tab.webView, activeCustomVideoView);
                syncKeepScreenOn();
            }

            @Override
            public void onHideCustomView() {
                if (activeCustomVideoView == null) {
                    return;
                }
                boolean fsWasPlaying = fullscreenVideoContainer.wasPlayingForPip();
                fullscreenVideoContainer.clearVideo();
                fullscreenVideoContainer.setVisibility(View.GONE);
                activeCustomVideoView = null;
                syncKeepScreenOn();
                if (activeCustomVideoCallback != null) {
                    activeCustomVideoCallback.onCustomViewHidden();
                    activeCustomVideoCallback = null;
                }
                if (pipSessionFromFullscreen || isInPipCompat() || !activityResumed) {
                    // Android 12-16 Gesture-Swipe-Home exits CustomView while entering PiP (often before onPictureInPictureModeChanged)
                    pipSessionFromFullscreen = true;
                    pipIsolationMode = true;
                    pipCropMode = false;
                    // Keep the orientation lock while PiP is still opening: releasing it here rotated the
                    // activity to portrait mid-transition (PiP showed the whole page, the page lost its
                    // scroll). Once the window is in PiP it is released (see onPictureInPictureModeChanged).
                    if (isInPipCompat()) {
                        setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED);
                    } else {
                        releaseOrientationInPip = true;
                    }
                    mainBarsColumn.setVisibility(View.VISIBLE);
                    topToolbar.setVisibility(View.GONE);
                    toolbarBottomDivider.setVisibility(View.GONE);
                    if (bottomNavToolbar != null) bottomNavToolbar.setVisibility(View.GONE);
                    if (bottomToolbarTopDivider != null) bottomToolbarTopDivider.setVisibility(View.GONE);
                    loadProgressBar.setVisibility(View.GONE);
                    findBar.setVisibility(View.GONE);
                    rootStack.setBackgroundColor(Color.BLACK);
                    viewportContainer.setBackgroundColor(Color.BLACK);
                    viewportContainer.setPadding(0, 0, 0, 0);
                    if (tab.webView != null) {
                        pipGuardsMayBeArmed = true;
                        tab.webView.onResume();
                        tab.webView.evaluateJavascript(
                                "if(window.__veloSetFsPipClean)window.__veloSetFsPipClean(true,true);", null);
                        if (fsWasPlaying) {
                            VeloVideoBridge.armPipTransition(tab.webView, true);
                            VeloVideoBridge.ensurePipPlaybackResumed(tab.webView);
                            // 1.2.0: the site left fullscreen (and often paused) while PiP opened; the
                            // page script cannot reach a video in a site's iframe, Velo's frame relay can.
                            FullscreenVideoLayer.keepPlayingAfterExit(tab.webView);
                        }
                    }
                } else {
                    VeloVideoBridge.syncBrowserPipState(VeloBrowserActivity.this, tab.webView, null);
                    setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED);
                    pipSessionFromFullscreen = false;
                    restoreBrowserBars();
                }
            }

            @Override
            public boolean onShowFileChooser(WebView webView, ValueCallback<Uri[]> filePathCallback,
                                             FileChooserParams fileChooserParams) {
                if (pendingFileCallback != null) {
                    pendingFileCallback.onReceiveValue(null);
                }
                pendingFileCallback = filePathCallback;
                try {
                    Intent chooser = fileChooserParams != null
                            ? fileChooserParams.createIntent()
                            : new Intent(Intent.ACTION_GET_CONTENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*");
                    // 1.1.6: createIntent() drops <input multiple>; ask the picker for several files.
                    if (fileChooserParams != null
                            && fileChooserParams.getMode() == FileChooserParams.MODE_OPEN_MULTIPLE) {
                        chooser.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
                    }
                    startActivityForResult(chooser, REQ_FILE_CHOOSER);
                    return true;
                } catch (ActivityNotFoundException e) {
                    VeloLog.w(TAG, "File chooser unavailable", e);
                    pendingFileCallback = null;
                    return false;
                }
            }

            /** 1.2.4: asks the user for this site, then Android for the location permission when missing. */
            @Override
            public void onGeolocationPermissionsShowPrompt(final String origin,
                                                           final GeolocationPermissions.Callback callback) {
                if (callback == null) {
                    return;
                }
                if (isFinishing() || tab != activeTab()) {
                    callback.invoke(origin, false, false);
                    return;
                }
                new AlertDialog.Builder(VeloBrowserActivity.this)
                        .setTitle("Quyền truy cập vị trí")
                        .setMessage("Cho phép " + UrlClassifier.formatDisplayHost(origin) + " truy cập vị trí của bạn?")
                        .setPositiveButton("Cho phép", new DialogInterface.OnClickListener() {
                            @Override
                            public void onClick(DialogInterface d, int w) {
                                withAndroidPermissions(new String[]{"android.permission.ACCESS_FINE_LOCATION",
                                        "android.permission.ACCESS_COARSE_LOCATION"}, true, new Runnable() {
                                    @Override
                                    public void run() {
                                        callback.invoke(origin, true, false);
                                    }
                                }, new Runnable() {
                                    @Override
                                    public void run() {
                                        callback.invoke(origin, false, false);
                                        Toast.makeText(VeloBrowserActivity.this,
                                                "Velo chưa được cấp quyền Vị trí", Toast.LENGTH_SHORT).show();
                                    }
                                });
                            }
                        })
                        .setNegativeButton("Từ chối", new DialogInterface.OnClickListener() {
                            @Override
                            public void onClick(DialogInterface d, int w) {
                                callback.invoke(origin, false, false);
                            }
                        })
                        .setOnCancelListener(new DialogInterface.OnCancelListener() {
                            @Override
                            public void onCancel(DialogInterface d) {
                                callback.invoke(origin, false, false);
                            }
                        })
                        .show();
            }

            /**
             * 1.2.4: camera and microphone for a site (video calls, QR / eKYC pages). The user is asked per
             * site (remembered until Velo is closed), then Android is asked for the permission when
             * missing. Protected-media ids (DRM) are granted as before; anything else is refused.
             */
            @Override
            public void onPermissionRequest(final PermissionRequest request) {
                if (request == null) {
                    return;
                }
                String[] res = request.getResources();
                if (res == null || res.length == 0) {
                    request.deny();
                    return;
                }
                final List<String> drmOnly = new ArrayList<String>(1);
                final List<String> media = new ArrayList<String>(2);
                final List<String> androidPerms = new ArrayList<String>(2);
                boolean mic = false;
                boolean cam = false;
                for (String r : res) {
                    if (PermissionRequest.RESOURCE_PROTECTED_MEDIA_ID.equals(r)) {
                        drmOnly.add(r);
                    } else if (PermissionRequest.RESOURCE_AUDIO_CAPTURE.equals(r) && !mic) {
                        mic = true;
                        media.add(r);
                        androidPerms.add("android.permission.RECORD_AUDIO");
                    } else if (PermissionRequest.RESOURCE_VIDEO_CAPTURE.equals(r) && !cam) {
                        cam = true;
                        media.add(r);
                        androidPerms.add("android.permission.CAMERA");
                    }
                }
                final Runnable refuse = new Runnable() {
                    @Override
                    public void run() {
                        try {
                            if (!drmOnly.isEmpty()) {
                                request.grant(drmOnly.toArray(new String[0]));
                            } else {
                                request.deny();
                            }
                        } catch (RuntimeException e) {
                            VeloLog.w(TAG, "permission answer", e); // the page withdrew the request
                        }
                    }
                };
                if (media.isEmpty() || isFinishing() || tab != activeTab()) {
                    refuse.run();
                    return;
                }
                final String originKey = sitePermissionKey(request.getOrigin() != null
                        ? request.getOrigin().toString() : "", mic, cam);
                final Runnable allow = new Runnable() {
                    @Override
                    public void run() {
                        withAndroidPermissions(androidPerms.toArray(new String[0]), false, new Runnable() {
                            @Override
                            public void run() {
                                grantedMediaSites.add(originKey);
                                List<String> granted = new ArrayList<String>(drmOnly);
                                granted.addAll(media);
                                try {
                                    request.grant(granted.toArray(new String[0]));
                                } catch (RuntimeException e) {
                                    VeloLog.w(TAG, "permission grant", e);
                                }
                            }
                        }, new Runnable() {
                            @Override
                            public void run() {
                                refuse.run();
                                Toast.makeText(VeloBrowserActivity.this,
                                        "Velo chưa được cấp quyền Camera / Micro", Toast.LENGTH_SHORT).show();
                            }
                        });
                    }
                };
                if (grantedMediaSites.contains(originKey)) {
                    allow.run();
                    return;
                }
                String host = request.getOrigin() != null ? UrlClassifier.formatDisplayHost(request.getOrigin().toString()) : "";
                String what = sitePermissionLabel(mic, cam);
                new AlertDialog.Builder(VeloBrowserActivity.this)
                        .setTitle("Quyền sử dụng " + what)
                        .setMessage("Cho phép " + host + " sử dụng " + what + "?")
                        .setPositiveButton("Cho phép", new DialogInterface.OnClickListener() {
                            @Override
                            public void onClick(DialogInterface d, int w) {
                                allow.run();
                            }
                        })
                        .setNegativeButton("Từ chối", new DialogInterface.OnClickListener() {
                            @Override
                            public void onClick(DialogInterface d, int w) {
                                refuse.run();
                            }
                        })
                        .setOnCancelListener(new DialogInterface.OnCancelListener() {
                            @Override
                            public void onCancel(DialogInterface d) {
                                refuse.run();
                            }
                        })
                        .show();
            }
        });

        return wv;
    }

    // ------------------------------------------------------------------ HTTP sign-in (1.2.4)

    /** Message of the HTTP sign-in dialog; warns when the password would travel unencrypted. */
    static String httpAuthMessage(String host, String realm, boolean cleartext) {
        StringBuilder b = new StringBuilder();
        b.append(host == null || host.isEmpty() ? "Trang này" : host).append(" yêu cầu tên đăng nhập và mật khẩu.");
        if (realm != null && !realm.trim().isEmpty()) {
            String r = realm.trim();
            b.append("\nTrang cho biết: ").append(r.length() > 80 ? r.substring(0, 80) + "…" : r);
        }
        if (cleartext) {
            b.append("\n\nKết nối không mã hóa (HTTP): mật khẩu có thể bị xem trộm trên đường truyền.");
        }
        return b.toString();
    }

    /** The account is handed to the WebView only; Velo does not store it. */
    private void showHttpAuthDialog(final android.webkit.HttpAuthHandler handler, String host, String realm,
                                    boolean cleartext) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(20);
        box.setPadding(pad, dp(8), pad, 0);
        final EditText user = new EditText(this);
        user.setHint("Tên đăng nhập");
        user.setSingleLine(true);
        user.setInputType(android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        final EditText pass = new EditText(this);
        pass.setHint("Mật khẩu");
        pass.setSingleLine(true);
        pass.setInputType(android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD);
        box.addView(user, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        box.addView(pass, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        final boolean[] answered = {false};
        AlertDialog dlg = new AlertDialog.Builder(this)
                .setTitle("Đăng nhập")
                .setMessage(httpAuthMessage(host, realm, cleartext))
                .setView(box)
                .setPositiveButton("Đăng nhập", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int w) {
                        answered[0] = true;
                        handler.proceed(user.getText().toString(), pass.getText().toString());
                    }
                })
                .setNegativeButton("Hủy", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int w) {
                        answered[0] = true;
                        handler.cancel();
                    }
                })
                .create();
        dlg.setOnDismissListener(new DialogInterface.OnDismissListener() {
            @Override
            public void onDismiss(DialogInterface d) {
                if (!answered[0]) {
                    answered[0] = true;
                    handler.cancel();
                }
            }
        });
        dlg.show();
    }

    // ------------------------------------------------------------------ site permissions (1.2.4)

    private static final int REQ_SITE_PERMISSION = 4103;
    /** origin|kinds the user allowed camera / microphone for; kept only while this screen lives. */
    private final java.util.Set<String> grantedMediaSites = new java.util.HashSet<String>();
    private String[] sitePermNeeded;
    private boolean sitePermAnyOf;
    private Runnable sitePermGranted;
    private Runnable sitePermDenied;

    static String sitePermissionKey(String origin, boolean mic, boolean cam) {
        String o = origin == null ? "" : origin.trim().toLowerCase(java.util.Locale.ROOT);
        while (o.endsWith("/")) {
            o = o.substring(0, o.length() - 1);
        }
        return o + "|" + (mic ? "m" : "") + (cam ? "c" : "");
    }

    static String sitePermissionLabel(boolean mic, boolean cam) {
        return mic && cam ? "camera và micro" : cam ? "camera" : "micro";
    }

    /** True when the Android permissions suffice: all of them, or any one of them with {@code anyOf}. */
    static boolean permissionsSatisfied(boolean[] granted, boolean anyOf) {
        if (granted == null || granted.length == 0) {
            return true;
        }
        boolean any = false;
        boolean all = true;
        for (boolean g : granted) {
            any |= g;
            all &= g;
        }
        return anyOf ? any : all;
    }

    private boolean androidPermissionsHeld(String[] perms, boolean anyOf) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) {
            return true;
        }
        boolean[] g = new boolean[perms.length];
        for (int i = 0; i < perms.length; i++) {
            g[i] = checkSelfPermission(perms[i]) == PackageManager.PERMISSION_GRANTED;
        }
        return permissionsSatisfied(g, anyOf);
    }

    /** Runs {@code granted} once Android granted {@code perms} (asking the user when needed), else {@code denied}. */
    private void withAndroidPermissions(String[] perms, boolean anyOf, Runnable granted, Runnable denied) {
        if (androidPermissionsHeld(perms, anyOf)) {
            granted.run();
            return;
        }
        if (sitePermNeeded != null || isFinishing()) {
            denied.run(); // one system question at a time
            return;
        }
        sitePermNeeded = perms;
        sitePermAnyOf = anyOf;
        sitePermGranted = granted;
        sitePermDenied = denied;
        try {
            requestPermissions(perms, REQ_SITE_PERMISSION);
        } catch (RuntimeException e) {
            VeloLog.w(TAG, "permission request", e);
            finishSitePermission(false);
        }
    }

    private void finishSitePermission(boolean ok) {
        Runnable g = sitePermGranted;
        Runnable d = sitePermDenied;
        sitePermNeeded = null;
        sitePermGranted = null;
        sitePermDenied = null;
        Runnable r = ok ? g : d;
        if (r != null) {
            r.run();
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_SITE_PERMISSION && sitePermNeeded != null) {
            finishSitePermission(androidPermissionsHeld(sitePermNeeded, sitePermAnyOf));
        }
    }

    // ------------------------------------------------------------------ desktop site (VeloDesktopMode)

    private void applyDesktopUserAgent(BrowserTab tab) {
        if (tab.webView != null) {
            VeloDesktopMode.applyUserAgent(tab.webView, tab.defaultMobileUa, tab.desktopMode,
                    getResources().getDisplayMetrics().widthPixels);
        }
    }

    private void fitDesktopPageToWidth(final WebView view, final BrowserTab tab) {
        if (view == null || tab == null || !tab.desktopMode) {
            return;
        }
        VeloDesktopMode.fitPageToWidth(view, new VeloDesktopMode.Still() {
            @Override
            public boolean valid() {
                return tab.webView == view && tab.desktopMode;
            }
        });
    }

    private void applyDesktopViewport(WebView view, BrowserTab tab) {
        if (view != null && tab != null && tab.desktopMode) {
            VeloDesktopMode.applyViewport(view);
        }
    }

    private void injectShieldsAndMediaScripts(final WebView view, final String url) {
        if (VeloPageGuard.isCheckUrl(url)) {
            return;
        }
        // 1.2.8: a bot-check page (Cloudflare "Just a moment…") fails when built-ins are patched: ask first
        view.evaluateJavascript(VeloPageGuard.OFF_EXPR, new ValueCallback<String>() {
            @Override
            public void onReceiveValue(String off) {
                if (!"true".equals(off) && tabForWebView(view) != null && !isFinishing()) {
                    injectPageScriptsNow(view, url);
                }
            }
        });
    }

    private void injectPageScriptsNow(WebView view, String url) {
        BrowserTab owner = tabForWebView(view);
        if (owner == null || !owner.xhrShimAtStart) {
            view.evaluateJavascript(VeloXhrRelay.SHIM_JS, null);
        }
        injectPageExtras(view, url);
        injectHeavyScriptsOnce(view, url);
        String fxJs = VeloMediaFx.pageScript(this);
        if (!fxJs.isEmpty()) {
            view.evaluateJavascript(fxJs, null);
        }
        if (VeloYoutubeHd.isYoutubePage(url)) {
            String hdJs = VeloYoutubeHd.pageScript(this);
            if (!hdJs.isEmpty()) {
                view.evaluateJavascript(hdJs, null);
            }
        }
        // 1.1.6: always on: it also measures reading progress ("Đọc tiếp", island rim); the bars only
        // react to it when "Tự ẩn thanh" is on (see BarsScrollBridge.s)
        view.evaluateJavascript(BARS_SCROLL_JS, null);
    }

    /**
     * Pages that scroll an inner box (app-like sites, many news / forum / social pages) never move the
     * WebView itself, so its scroll callback stays silent. One passive capture listener sees every
     * element's vertical scroll and reports only after 24 CSS px in one direction (rAF-throttled).
     */
    static final String BARS_SCROLL_JS = "(function(){if(window.__veloBarsHook)return;window.__veloBarsHook=1;"
            + "var last=new WeakMap(),acc=0,pend=false,top=0,lf=-1,pp=false,pq=false,pt=null,pk=null,py=0,shNode=null,shVal=0,shAt=0;"
            // 1.1.6 / 1.3.2 reading progress (‰) of the main scroller, caching scrollHeight for 250ms to avoid rAF layout thrash
            + "function spanOf(k,de,ih){var now=Date.now();if(k===shNode&&now-shAt<250)return shVal;shNode=k;shAt=now;"
            + "shVal=(k===de)?(Math.max(de.scrollHeight,document.body?document.body.scrollHeight:0)-ih):(k.scrollHeight-k.clientHeight);return shVal;}"
            + "function prog(t,k,y){try{var de=document.documentElement,ih=window.innerHeight||0;"
            + "if(k!==de&&k.clientHeight<ih*0.5)return;var sh=spanOf(k,de,ih);"
            + "if(sh<ih*0.5)return;var f=Math.max(0,Math.min(1000,Math.round(y*1000/sh)));"
            + "if(Math.abs(f-lf)>=8||(f>=995&&lf<995)||(f<=5&&lf>5)){lf=f;if(!pp){pp=true;"
            + "requestAnimationFrame(function(){pp=false;try{window.__veloBars.p(lf|0);}catch(_){}});}}}catch(_){}}"
            + "function pos(t){if(t===document||t===document.documentElement||t===document.body)"
            + "return window.scrollY||document.documentElement.scrollTop||document.body.scrollTop||0;"
            + "return t.scrollTop||0;}"
            + "document.addEventListener('scroll',function(e){var t=e.target||document;"
            + "var de=document.documentElement,k=(t===document||t===document.body)?de:t;"
            + "if(!k||typeof k!=='object')return;var y=pos(t),p=last.get(k);last.set(k,y);"
            + "if(p===undefined)return;var d=y-p;if(!d)return;pt=t;pk=k;py=y;if(!pq){pq=true;"
            + "requestAnimationFrame(function(){pq=false;prog(pt,pk,py);});}"
            // 1.3.2: main document scroll is already driven natively by WebView.OnScrollChangeListener; only large inner scrollers report __veloBars.s
            + "if(k!==document.documentElement&&k.clientHeight>=(window.innerHeight||0)*0.5&&k.clientWidth>=(window.innerWidth||0)*0.5){"
            + "if((d>0)!==(acc>0))acc=0;acc+=d;top=y;"
            + "if(Math.abs(acc)>=24&&!pend){pend=true;var a=acc;acc=0;requestAnimationFrame(function(){"
            + "pend=false;try{window.__veloBars.s(a|0,top|0);}catch(_){}});}}},{capture:true,passive:true});})();";

    /** Scroll reports from {@link #BARS_SCROLL_JS}; acted on only shortly after the user touched the page. */
    private final class BarsScrollBridge {
        private final BrowserTab tab;

        BarsScrollBridge(BrowserTab tab) {
            this.tab = tab;
        }

        /** (1.1.6) Reading progress in ‰ of the page's main scroller. */
        @JavascriptInterface
        public void p(final int permille) {
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    tab.readPermille = permille;
                    if (tab == activeTab() && readingIsland != null && readingIsland.getParent() != null
                            && !readingIsland.isMediaMode()) {
                        readingIsland.setProgress(VeloMotionSpec.readFraction(permille));
                    }
                }
            });
        }

        @JavascriptInterface
        public void s(final int dy, final int top) {
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    if (tab != activeTab() || !VeloConfig.isAutoHideBars(VeloBrowserActivity.this)
                            || android.os.SystemClock.uptimeMillis() - lastPageTouchMs > 2500L) {
                        return; // page scrolled by itself (auto-scrolling feed, chat): leave the bars alone
                    }
                    onInnerScrollForBars(dy, top);
                }
            });
        }
    }

    private long lastPageTouchMs = 0L;

    /**
     * 1.3.0: only the user's own scrolling (finger on the page, or its fling right after) moves the bars.
     * A page that moves by itself — translation swapping the text, images loading, scroll anchoring after a
     * resize — used to hide and show the bars in a loop (each change resized the page, which moved it again).
     */
    private boolean scrollIsFromUser() {
        return barsHider().isFingerDown()
                || android.os.SystemClock.uptimeMillis() - lastPageTouchMs < USER_SCROLL_WINDOW_MS;
    }

    static final long USER_SCROLL_WINDOW_MS = 1500L;

    private void onInnerScrollForBars(int dy, int top) {
        barsHider().onInnerScroll(dy, top);
    }

    private BrowserTab tabForWebView(WebView view) {
        for (BrowserTab t : tabs) {
            if (t.webView == view) {
                return t;
            }
        }
        return null;
    }

    /** Web dark mode, YouTube app-mode polish and translation continuation for a (new) document. */
    private void injectPageExtras(final WebView view, String url) {
        if (view == null || url == null) {
            return;
        }
        if ("accounts.google.com".equals(UrlClassifier.extractHost(url))) {
            view.evaluateJavascript(VeloGoogleSyncManager.buildUaDataShim(
                    view.getSettings().getUserAgentString()), null);
        }
        applyWebDarkCss(view, url);
        final BrowserTab tab = tabForWebView(view);
        if (tab == null) {
            return;
        }
        if (isYoutubeAppHost(url)) {
            view.evaluateJavascript(YOUTUBE_APP_JS, new ValueCallback<String>() {
                @Override
                public void onReceiveValue(String value) {
                    boolean dark = value != null && value.contains("d");
                    if (dark != tab.ytDark) {
                        tab.ytDark = dark;
                        if (tab == activeTab() && ytModeApplied) {
                            updateSystemBars();
                        }
                    }
                }
            });
        }
        if (tab.translateTarget != null && tab.translator != null
                && !shouldResetTranslationOnNavigation(tab.translateTarget, tab.translateAuto, tab.translateDocUrl, url)) {
            view.evaluateJavascript("!!window.__veloTr", new ValueCallback<String>() {
                @Override
                public void onReceiveValue(String has) {
                    if (!"true".equals(has) && tab.translateTarget != null && tab.translator != null) {
                        tab.translator.start(tab.translateTarget);
                    }
                }
            });
        }
    }

    /**
     * YouTube app mode: hide "open app" promos, kill the blue tap flash and report the page theme
     * (YouTube marks dark theme with an html[dark] attribute) so the system bars can match it.
     */
    static final String YOUTUBE_APP_JS = "(function(){try{if(!document.getElementById('__velo_yt')){"
            + "var s=document.createElement('style');s.id='__velo_yt';"
            + "s.textContent='ytm-mealbar-promo-renderer,ytm-statement-banner-renderer,ytm-promoted-sparkles-web-renderer,"
            + "ytm-companion-slot,ytm-promoted-video-renderer,ad-slot-renderer,ytm-paid-content-overlay-renderer,"
            + ".mealbar-promo-renderer,ytm-upsell-dialog-renderer{display:none!important}"
            + "html,body{-webkit-tap-highlight-color:transparent!important;overscroll-behavior-y:none}';"
            + "(document.head||document.documentElement).appendChild(s);}"
            + "function lum(c){var m=c&&c.match(/rgba?\\((\\d+),\\s*(\\d+),\\s*(\\d+)(?:,\\s*([\\d.]+))?/);"
            + "if(!m||(m[4]!==undefined&&parseFloat(m[4])<0.5))return -1;return (0.2126*m[1]+0.7152*m[2]+0.0722*m[3])/255;}"
            + "var els=[document.querySelector('ytm-app'),document.body,document.documentElement],l=-1;"
            + "for(var i=0;i<els.length&&l<0;i++){if(els[i])l=lum(getComputedStyle(els[i]).backgroundColor);}"
            + "if(l<0)l=document.documentElement.hasAttribute('dark')?0:1;"
            + "return l<0.4?'d':'l';}catch(e){return 'l';}})()";

    /**
     * Page colours: by default pages keep their own design and only follow the light/dark preference
     * through prefers-color-scheme (exactly like a normal mobile browser). Auto-darkening is an opt-in
     * ("Làm tối trang web") because it made text unreadable on some sites.
     */
    /** (1.1.6) "Tối trang" for this page: the site's own choice, else "Làm tối trang web". */
    private boolean webDarkFor(String url) {
        return VeloSiteRules.effectiveDark(VeloSiteRules.darkOverride(this, url), VeloConfig.isWebDarkForced(this));
    }

    private void applyWebDarkSettings(WebView wv, String url) {
        if (wv == null) {
            return;
        }
        boolean appDark = VeloTheme.isDark(this, isIncognitoMode());
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            try {
                boolean allowDark = appDark && webDarkFor(url)
                        && !"accounts.google.com".equals(UrlClassifier.extractHost(url));
                wv.getSettings().setAlgorithmicDarkeningAllowed(allowDark);
            } catch (RuntimeException e) {
                VeloLog.w(TAG, "Algorithmic darkening unavailable", e);
            }
        }
    }

    /** Native darkening only works on Android 13+ while the app is dark; otherwise use a CSS filter. */
    private boolean needsCssDarkFallback(String url) {
        if (!webDarkFor(url)) {
            return false;
        }
        boolean appDark = VeloTheme.isDark(this, isIncognitoMode());
        return Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU || !appDark;
    }

    static String buildWebDarkCssJs(boolean on) {
        if (!on) {
            return "(function(){var e=document.getElementById('__velo_dark');if(e)e.remove();})()";
        }
        return "(function(){try{if(document.getElementById('__velo_dark'))return;"
                + "function lum(c){var m=c&&c.match(/rgba?\\((\\d+),\\s*(\\d+),\\s*(\\d+)(?:,\\s*([\\d.]+))?/);"
                + "if(!m||(m[4]!==undefined&&parseFloat(m[4])<0.1))return -1;return (0.2126*m[1]+0.7152*m[2]+0.0722*m[3])/255;}"
                + "var b=document.body,l=lum(getComputedStyle(document.documentElement).backgroundColor);"
                + "if(l<0&&b)l=lum(getComputedStyle(b).backgroundColor);if(l>=0&&l<0.4)return;"
                + "var s=document.createElement('style');s.id='__velo_dark';"
                + "s.textContent='html{filter:invert(0.92) hue-rotate(180deg)!important;background:#fff!important}"
                + "img,video,picture,canvas,iframe,embed,object,[style*=\"background-image\"]"
                + "{filter:invert(1) hue-rotate(180deg)!important}';"
                + "(document.head||document.documentElement).appendChild(s);}catch(e){}})()";
    }

    private void applyWebDarkCss(WebView view, String url) {
        if (view == null || url == null || !(url.startsWith("http://") || url.startsWith("https://"))) {
            return;
        }
        if (isYoutubeAppHost(url)) {
            // YouTube has its own dark theme; inverting it would break the player.
            view.evaluateJavascript(buildWebDarkCssJs(false), null);
            return;
        }
        view.evaluateJavascript(buildWebDarkCssJs(needsCssDarkFallback(url)), null);
    }

    // ---- Translation -------------------------------------------------------------------------

    private void buildTranslateBar() {
        translateBar = new TranslateBar(this, new TranslateBar.Listener() {
            @Override
            public void onPickLanguage() {
                pickTranslateLanguage();
            }

            @Override
            public void onShowOriginal() {
                BrowserTab cur = activeTab();
                if (cur != null) {
                    stopTranslation(cur);
                }
            }
        });
    }

    private void styleTranslateBar() {
        if (translateBar != null) {
            translateBar.applyTheme(isIncognitoMode());
        }
    }

    private void updateTranslateBar() {
        if (translateBar == null) {
            return;
        }
        BrowserTab cur = activeTab();
        boolean show = cur != null && !cur.isNtp() && cur.translateTarget != null && activeCustomVideoView == null;
        boolean wasShown = translateBar.getVisibility() == View.VISIBLE;
        translateBar.update(show ? cur.translateTarget : null, show ? cur.translateSource : null);
        if (show != wasShown) {
            // 1.3.0: the bar joins / leaves the column: the page box goes back to its normal size at once
            // (a stretched box keeps the old height and the page jumped under the bars)
            showBars(false);
        }
    }

    private static final String AUTO_TRANSLATE_PROBE_JS = "(function(){try{"
            + "var lang=((document.documentElement&&document.documentElement.getAttribute('lang'))||'').trim().toLowerCase();"
            + "var root=document.querySelector('article')||document.querySelector('main')||document.body;"
            + "var txt=root?(root.innerText||root.textContent||''):'';"
            + "txt=txt.replace(/\\s+/g,' ').trim().substring(0,600);"
            + "return lang.replace(/[|]/g,'')+'|'+txt;}catch(e){return '';}})()";

    /**
     * True when active translation on {@code translatedDocUrl} should clear upon navigating to {@code nextUrl}.
     * Manual one-time translation applies only to the current document (same-document #hash jumps stay);
     * navigating to another page/site or Home resets it so translate mode never turns on unexpectedly.
     */
    static boolean shouldResetTranslationOnNavigation(String currentTarget, boolean autoMode,
                                                      String translatedDocUrl, String nextUrl) {
        if (currentTarget == null || currentTarget.isEmpty()) {
            return false;
        }
        if (nextUrl == null || nextUrl.isEmpty() || nextUrl.startsWith("velo://") || nextUrl.startsWith("about:")
                || nextUrl.startsWith("data:")) {
            return true;
        }
        String prevDoc = VeloXhrRelay.stripFragment(translatedDocUrl == null ? "" : translatedDocUrl);
        String nextDoc = VeloXhrRelay.stripFragment(nextUrl);
        return prevDoc.isEmpty() || !prevDoc.equals(nextDoc) || autoMode;
    }

    /**
     * Pure gate for explicit per-site "Luôn dịch": returns true only when the loaded document has enough real
     * readable text and its detected language genuinely differs from {@code targetLang}.
     */
    static boolean shouldAutoTranslateProbe(String probeRaw, String targetLang) {
        if (probeRaw == null || targetLang == null || targetLang.isEmpty()) {
            return false;
        }
        String unq = SiteCardMenu.unquote(probeRaw);
        int bar = unq.indexOf('|');
        if (bar < 0) {
            return false;
        }
        String htmlLang = unq.substring(0, bar).trim();
        String sample = unq.substring(bar + 1).trim();
        int letters = 0;
        for (int i = 0; i < sample.length(); i++) {
            if (Character.isLetter(sample.charAt(i))) {
                letters++;
            }
        }
        if (letters < 24) {
            return false;
        }
        String textDetected = VeloLang.detectLang(sample, "");
        if (VeloTranslator.sameLanguage(textDetected, targetLang)) {
            return false;
        }
        String detected = VeloLang.detectLang(sample, htmlLang);
        if (VeloTranslator.sameLanguage(detected, targetLang)) {
            return false;
        }
        if (!htmlLang.isEmpty() && VeloTranslator.sameLanguage(htmlLang, targetLang)) {
            return false;
        }
        if (htmlLang.isEmpty() && "en".equals(detected) && !VeloLang.hasConfidentEnglishWords(sample)) {
            return false;
        }
        return true;
    }

    private void maybeAutoTranslate(final BrowserTab tab, final WebView view, final String url) {
        if (tab == null || view == null || url == null || tab.webView != view || tab.isNtp()
                || tab.translateTarget != null || tab.translator == null
                || VeloPageGuard.isCheckUrl(url)
                || !VeloSiteRules.isAutoTranslateSite(this, url)
                || VeloSiteRules.siteKey(url).equals(tab.autoTranslateSuppressed)) {
            return;
        }
        final String expectedDoc = VeloXhrRelay.stripFragment(url);
        final String targetLang = VeloConfig.getTranslateTarget(this);
        view.evaluateJavascript(AUTO_TRANSLATE_PROBE_JS, new ValueCallback<String>() {
            @Override
            public void onReceiveValue(String probeRaw) {
                if (isFinishing() || tab.webView != view || tab.isNtp() || tab.translateTarget != null) {
                    return;
                }
                if (!expectedDoc.equals(VeloXhrRelay.stripFragment(tab.url == null ? "" : tab.url))) {
                    return;
                }
                if (shouldAutoTranslateProbe(probeRaw, targetLang)) {
                    startTranslation(tab, targetLang, true);
                }
            }
        });
    }

    private void resetTabTranslation(BrowserTab tab, boolean restoreDom) {
        if (tab == null) {
            return;
        }
        boolean hadTarget = tab.translateTarget != null;
        tab.translateTarget = null;
        tab.translateSource = null;
        tab.translateDocUrl = null;
        tab.translateAuto = false;
        tab.translateDocUptime = 0L;
        if (tab.translator != null) {
            if (restoreDom && hadTarget) {
                tab.translator.restore();
            } else {
                tab.translator.cancel();
            }
        }
        if (hadTarget && tab == activeTab()) {
            updateTranslateBar();
        }
    }

    private void startTranslation(BrowserTab tab, String lang) {
        startTranslation(tab, lang, tab != null && tab.translateAuto);
    }

    private void startTranslation(BrowserTab tab, String lang, boolean auto) {
        if (tab == null || tab.isNtp() || tab.webView == null || tab.translator == null) {
            return;
        }
        tab.translateTarget = lang;
        tab.translateSource = null;
        tab.translateDocUrl = tab.url;
        tab.translateAuto = auto;
        tab.translateDocUptime = tab.docStartUptime;
        tab.translator.start(lang);
        updateTranslateBar();
    }

    private void stopTranslation(BrowserTab tab) {
        if (tab == null) {
            return;
        }
        if (tab.translateTarget != null && VeloSiteRules.isAutoTranslateSite(this, tab.url)) {
            tab.autoTranslateSuppressed = VeloSiteRules.siteKey(tab.url);
        }
        tab.translateTarget = null;
        tab.translateSource = null;
        tab.translateDocUrl = null;
        tab.translateAuto = false;
        tab.translateDocUptime = 0L;
        if (tab.translator != null) {
            tab.translator.restore();
        }
        updateTranslateBar();
    }

    private void pickTranslateLanguage() {
        final BrowserTab cur = activeTab();
        String current = cur != null && cur.translateTarget != null ? cur.translateTarget : VeloConfig.getTranslateTarget(this);
        int checked = 0;
        for (int i = 0; i < VeloTranslator.TARGET_CODES.length; i++) {
            if (VeloTranslator.TARGET_CODES[i].equals(current)) {
                checked = i;
            }
        }
        new AlertDialog.Builder(this)
                .setTitle("Dịch trang sang")
                .setSingleChoiceItems(VeloTranslator.TARGET_LABELS, checked, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int which) {
                        d.dismiss();
                        String code = VeloTranslator.TARGET_CODES[which];
                        VeloConfig.setTranslateTarget(VeloBrowserActivity.this, code);
                        if (cur != null) {
                            startTranslation(cur, code);
                        }
                    }
                })
                .setNegativeButton("Hủy", null)
                .show();
    }

    /**
     * The ad-hiding CSS (~300 KB) and the media script (~40 KB) are needed once per document, but this runs
     * 3-4 times per page load (and on every in-page navigation). A tiny probe asks the page what it already
     * has, so the big payloads cross the bridge only when missing.
     */
    private void injectHeavyScriptsOnce(final WebView view, final String url) {
        view.evaluateJavascript(PageInject.PROBE_JS, new ValueCallback<String>() {
            @Override
            public void onReceiveValue(String has) {
                if (tabForWebView(view) == null || isFinishing()) {
                    return;
                }
                if (!PageInject.has(has, PageInject.COSMETIC)) {
                    injectCosmeticCss(view, url);
                }
                if (!PageInject.has(has, PageInject.MEDIA)) {
                    String mediaJs = VeloVideoBridge.buildInjectedScriptForWebView(VeloBrowserActivity.this, view);
                    if (!TextUtils.isEmpty(mediaJs)) {
                        view.evaluateJavascript(mediaJs, null);
                    }
                }
            }
        });
    }

    private void injectCosmeticCss(WebView view, String url) {
        String b64 = ShieldsEngine.getCosmeticCssBase64(url);
        if (!TextUtils.isEmpty(b64)) {
            String cssInjector = "(function(){"
                    + "var h=(location.hostname||'');"
                    + "if(window.__veloCosmHost===h&&(window.__veloCosmSheetOk||document.getElementById('__velo_cosmetic')))return;"
                    + "var css=atob('" + b64 + "');var ok=false;"
                    + "try{if(window.CSSStyleSheet&&document.adoptedStyleSheets!==undefined){"
                    + "var sh=new CSSStyleSheet();sh.replaceSync(css);"
                    + "document.adoptedStyleSheets=document.adoptedStyleSheets.concat([sh]);ok=true;window.__veloCosmSheetOk=true;window.__veloCosmHost=h;}}catch(e){}"
                    + "if(!ok){var root=document.head||document.documentElement;if(!root)return;"
                    + "var ex=document.getElementById('__velo_cosmetic');if(!ex){ex=document.createElement('style');ex.id='__velo_cosmetic';root.appendChild(ex);}"
                    + "ex.textContent=css;window.__veloCosmHost=h;}})();";
            view.evaluateJavascript(cssInjector, null);
        }
    }

    static final String BLOB_KEEP_JS = "(function(){try{if(window.__veloBlobKeep)return;window.__veloBlobKeep=1;"
            + "var R=URL.revokeObjectURL;URL.revokeObjectURL=function(u){var a=this;"
            + "setTimeout(function(){try{R.call(a,u);}catch(e){}},120000);};"
            // Remember <a download="name"> for blob:/data: links (WebView passes no file name for them).
            + "var N=window.__veloDlNames={};function rec(a){try{if(a&&a.href&&a.hasAttribute&&a.hasAttribute('download')"
            + "&&/^(blob|data):/i.test(a.href)){var n=a.getAttribute('download');if(n)N[a.href]=n;}}catch(e){}}"
            + "var C=HTMLAnchorElement.prototype.click;HTMLAnchorElement.prototype.click=function(){rec(this);return C.apply(this,arguments);};"
            + VeloPageGuard.onCheckPage("function(){URL.revokeObjectURL=R;HTMLAnchorElement.prototype.click=C;}")
            + "document.addEventListener('click',function(e){var t=e.target;while(t&&t.tagName!=='A')t=t.parentElement;rec(t);},true);"
            + "}catch(e){}})();";

    private PageDownloads pageDownloads;

    private PageDownloads pageDownloads() {
        if (pageDownloads == null) {
            pageDownloads = new PageDownloads(this, isIncognitoMode());
        }
        return pageDownloads;
    }

    /**
     * 1.2.6: "Tải hình ảnh xuống" from the long-press menu. Images go through the regular file downloader
     * (http/https), the data: saver or the blob: page reader, never through the video downloader, so the
     * file keeps its real format (.jpg/.png/.webp/.gif/.avif…), checked again from the response.
     */
    void downloadImageFromPage(String imageUrl) {
        if (TextUtils.isEmpty(imageUrl)) {
            return;
        }
        BrowserTab tab = activeTab();
        WebView wv = tab != null ? tab.webView : null;
        String ua = null;
        if (wv != null) {
            try {
                ua = wv.getSettings().getUserAgentString();
            } catch (RuntimeException e) {
                VeloLog.w(TAG, "image ua", e);
            }
        }
        String referer = tab != null ? tab.url : null;
        pageDownloads().start(wv, imageUrl, ua, null, null, -1L, referer);
    }

    /** Saves a data: URL download (kept for callers outside the browser screen). */
    public static void saveDataUriDownload(Context ctx, String dataUri, String suggestedName, boolean incognito) {
        PageDownloads.saveDataUri(ctx, dataUri, suggestedName, incognito);
    }

    /** Bottom sheet before a regular file download (data:/blob: saves from page scripts skip it). */
    private void confirmDownload(final WebView wv, final String url, final String ua, final String contentDisposition,
                                 final String mimeType, final long contentLength, final String referer) {
        if (TextUtils.isEmpty(url) || url.regionMatches(true, 0, "data:", 0, 5)
                || url.regionMatches(true, 0, "blob:", 0, 5) || isFinishing()) {
            enqueueStandardDownload(wv, url, ua, contentDisposition, mimeType, contentLength, referer);
            return;
        }
        String fileName = URLUtil.guessFileName(url, contentDisposition, mimeType);
        String size = contentLength > 0 ? android.text.format.Formatter.formatShortFileSize(this, contentLength) : "";
        String host = UrlClassifier.formatDisplayHost(url);
        VeloSheet sheet = new VeloSheet(this, isIncognitoMode());
        sheet.title("Tải xuống tệp?", fileName + (size.isEmpty() ? "" : " • " + size) + "\nTừ " + host);
        sheet.buttons(new String[]{"Tải xuống", "Hủy"}, new Runnable[]{new Runnable() {
            @Override
            public void run() {
                enqueueStandardDownload(wv, url, ua, contentDisposition, mimeType, contentLength, referer);
            }
        }, null});
        sheet.show();
    }

    private void enqueueStandardDownload(WebView wv, String url, String ua, String contentDisposition,
                                         String mimeType, long contentLength, String referer) {
        pageDownloads().start(wv, url, ua, contentDisposition, mimeType, contentLength, referer);
    }

    static final long POPUP_PENDING_TIMEOUT_MS = 20_000L;

    /** 1.2.4: a script-opened window that was refused or never navigated: free its WebView. */
    private void dropPendingPopup(BrowserTab pop) {
        if (pop == null || !pop.popupPending) {
            return;
        }
        pop.popupPending = false;
        WebView wv = pop.webView;
        pop.webView = null;
        if (wv != null) {
            VeloMediaService.clearFor(wv);
            try {
                wv.stopLoading();
                wv.destroy();
            } catch (RuntimeException e) {
                VeloLog.w(TAG, "drop popup", e);
            }
        }
    }

    /**
     * 1.2.4: first real address of a script-opened window. Runs the same pop-up checks as before (ad
     * pop-ups, "Chặn cửa sổ bật lên", open-in-app); when allowed the window becomes a normal tab in front.
     * Returns true when the window was refused and destroyed (the navigation must be cancelled).
     */
    private boolean resolvePendingPopup(BrowserTab pop, String u) {
        if (pop == null || !pop.popupPending || TextUtils.isEmpty(u) || u.startsWith("about:")) {
            return false;
        }
        if (isFinishing()) {
            dropPendingPopup(pop);
            return true;
        }
        String pageHost = UrlClassifier.extractHost(pop.popupOpenerUrl);
        String destHost = UrlClassifier.extractHost(u);
        boolean sameSite = !pageHost.isEmpty() && !destHost.isEmpty() && ShieldsMatcher.isSameSite(pageHost, destHost);
        // 1.2.9: filter rules may name a site's own pop-up path ("/pop?url="), so same-site windows are asked too
        boolean adPopup = ShieldsEngine.shouldBlockPopup(u, pop.popupOpenerUrl);
        BrowserTab opener = null;
        for (BrowserTab t : tabs) {
            if (t.id.equals(pop.popupOpenerId)) {
                opener = t;
                break;
            }
        }
        if (!shouldAllowPopupWindow(pop.popupBlockOn, pop.popupGesture, pop.popupTouch, sameSite, adPopup, u)) {
            ShieldsEngine.recordExternalBlock(pop.popupOpenerUrl);
            if (opener != null) {
                opener.blockedThisPage.incrementAndGet();
            }
            dropPendingPopup(pop);
            return true;
        }
        if (pop.popupVideoTap) {
            VeloJumpLog.add("popup", "địa chỉ cửa sổ", u);
        }
        if (pop.popupBlockOn && (isTapHijack(pop.popupTapOnPage, pop.popupHitType, pop.popupTappedLink,
                pop.popupOpenerUrl, u) || isVideoTapPopup(pop.popupVideoTap,
                pop.popupOnPlayer ? null : pop.popupTappedLink, pop.popupOpenerUrl, u))) {
            // 1.2.7: the tap was not on a link to this site: an ad script opened its own window (and no app)
            ShieldsEngine.recordExternalBlock(pop.popupOpenerUrl);
            dropPendingPopup(pop);
            if (opener != null) {
                opener.blockedThisPage.incrementAndGet();
                final String blockedUrl = u;
                offerBlockedJump(opener, "Đã chặn cửa sổ tới " + UrlClassifier.formatDisplayHost(u), "Mở",
                        new Runnable() {
                            @Override
                            public void run() {
                                createNewTab(blockedUrl, true);
                            }
                        });
            }
            return true;
        }
        if (opener != null && (pop.popupGesture || pop.popupTouch) && maybeOpenInApp(opener, u, true, false)) {
            dropPendingPopup(pop);
            return true;
        }
        pop.popupPending = false;
        pop.popupFresh = true;
        pop.url = u;
        tabs.add(pop);
        persistNormalTabs();
        switchToTab(tabs.size() - 1);
        return false;
    }

    /**
     * 1.2.7: click-hijacking ads catch any tap on the page and use it to open a window or jump to an ad /
     * shopping page (or its app). Such a move started by a tap on this page is refused when it leaves the site
     * and the tap was not on a link to the destination's site. Never refused: same-site moves, Google / Apple /
     * Microsoft / Facebook / GitHub sign-in, typing in a field, a tap on a link to that site, and anything not
     * started by a tap on the current page (redirect chains are judged by shouldBlockAutoRedirectOrJump).
     * For app links (intent:, shopeevn:...) the tapped link must be an app link of the same kind.
     */
    public static boolean isTapHijack(boolean tapOnThisPage, int hitType, String tappedLinkUrl,
                                      String pageUrl, String targetUrl) {
        if (!tapOnThisPage || targetUrl == null || hitType == WebView.HitTestResult.EDIT_TEXT_TYPE) {
            return false;
        }
        String target = targetUrl.trim();
        String link = tappedLinkUrl != null ? tappedLinkUrl.trim() : "";
        String pageHost = UrlClassifier.extractHost(pageUrl);
        if (target.isEmpty() || pageHost.isEmpty()) {
            return false;
        }
        boolean web = target.regionMatches(true, 0, "https://", 0, 8) || target.regionMatches(true, 0, "http://", 0, 7);
        if (!web) {
            int colon = target.indexOf(':');
            return colon <= 0 || !link.regionMatches(true, 0, target, 0, colon + 1);
        }
        if (isTrustedOAuthPopupUrl(target) || isTrustedOAuthOriginUrl(pageUrl)) {
            return false;
        }
        String destHost = UrlClassifier.extractHost(target);
        if (destHost.isEmpty() || ShieldsMatcher.isSameSite(pageHost, destHost)) {
            return false;
        }
        boolean webLink = link.regionMatches(true, 0, "https://", 0, 8) || link.regionMatches(true, 0, "http://", 0, 7);
        String linkHost = webLink ? UrlClassifier.extractHost(link) : "";
        return linkHost.isEmpty() || !ShieldsMatcher.isSameSite(linkHost, destHost);
    }

    /** 1.2.7: the last tap on {@code view} was made on the tab's current document, a moment ago. */
    private static boolean tapOnCurrentPage(BrowserTab tab, WebView view) {
        return VeloVideoBridge.hasRecentRealTouch(view, 2200L)
                && VeloVideoBridge.lastTouchUptime(view) >= tab.docStartUptime;
    }

    private static int hitType(WebView view) {
        WebView.HitTestResult hit = view != null ? view.getHitTestResult() : null;
        return hit != null ? hit.getType() : WebView.HitTestResult.UNKNOWN_TYPE;
    }

    /**
     * 1.2.7: address of the link under the last tap, or null when the tap was not on a link. For an image
     * link WebView's hit test gives the image, so the link itself is read with requestFocusNodeHref (it fills
     * the message right away from the same hit test).
     */
    private static String tappedLinkUrl(WebView view) {
        WebView.HitTestResult hit = view != null ? view.getHitTestResult() : null;
        int type = hit != null ? hit.getType() : WebView.HitTestResult.UNKNOWN_TYPE;
        if (type != WebView.HitTestResult.SRC_ANCHOR_TYPE && type != WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE) {
            return null;
        }
        String href = null;
        try {
            Message msg = Message.obtain(new android.os.Handler(android.os.Looper.getMainLooper()));
            view.requestFocusNodeHref(msg);
            href = msg.getData().getString("url");
        } catch (RuntimeException e) {
            VeloLog.w(TAG, "tapped link", e);
        }
        if (TextUtils.isEmpty(href) && type == WebView.HitTestResult.SRC_ANCHOR_TYPE) {
            href = hit.getExtra();
        }
        return TextUtils.isEmpty(href) ? null : href;
    }

    /** 1.2.7: tells about a refused jump / window in the front tab, with a button to go there anyway. */
    // ------------------------------------------------------------------ 1.2.8 sites blocked by the network

    /** Host last checked for a DNS block, so one failing page is looked up once, not on every retry. */
    private String blockCheckedHost;

    /** An iframe document (Sec-Fetch-Dest: iframe/frame). */
    static boolean isFrameRequest(WebResourceRequest request) {
        java.util.Map<String, String> h = request.getRequestHeaders();
        if (h == null) {
            return false;
        }
        for (java.util.Map.Entry<String, String> e : h.entrySet()) {
            if ("Sec-Fetch-Dest".equalsIgnoreCase(e.getKey())) {
                String v = e.getValue();
                return "iframe".equalsIgnoreCase(v) || "frame".equalsIgnoreCase(v);
            }
        }
        return false;
    }

    private void maybeOfferSecureDnsFor(final BrowserTab tab, final String failingUrl) {
        final String host = UrlClassifier.extractHost(failingUrl).toLowerCase(java.util.Locale.ROOT);
        if (host.isEmpty() || host.equals(blockCheckedHost)) {
            return;
        }
        blockCheckedHost = host;
        // 1.2.8: the page's own connection failed: route it through Velo's proxy (no VPN, no question)
        VeloUnblock.routeAfterFailure(host, new Runnable() {
            @Override
            public void run() {
                blockCheckedHost = null;
                if (!isFinishing() && tabs.contains(tab) && tab.webView != null) {
                    tab.webView.loadUrl(failingUrl);
                }
            }
        }, new Runnable() {
            @Override
            public void run() {
                offerSecureDnsIfBlocked(tab, host, failingUrl);
            }
        });
    }

    /** The proxy could not take the site (off, or WebView too old): offer Secure DNS when it is a DNS block. */
    private void offerSecureDnsIfBlocked(final BrowserTab tab, String host, final String failingUrl) {
        if (VeloDnsVpnService.isRunning() || isFinishing()) {
            return;
        }
        VeloBlockCheck.check(host, new VeloBlockCheck.Callback() {
            @Override
            public void onVerdict(String h, int verdict) {
                if (verdict == VeloBlockCheck.UNKNOWN && h.equals(blockCheckedHost)) {
                    blockCheckedHost = null; // DNS-over-HTTPS did not answer: try again on the next failure
                }
                if (verdict != VeloBlockCheck.DNS_BLOCKED || isFinishing() || !tabs.contains(tab)) {
                    return;
                }
                if (isIncognitoMode() || tab != activeTab() || !h.equals(UrlClassifier.extractHost(tab.url))) {
                    return;
                }
                showUndoBar("Nhà mạng đang chặn " + UrlClassifier.formatDisplayHost(failingUrl),
                        "Mở bằng DNS bảo mật", new Runnable() {
                            @Override
                            public void run() {
                                openThroughSecureDns(tab, failingUrl);
                            }
                        }, 12000L);
            }
        });
    }

    /** Turns Velo's Secure DNS on (asks for the VPN permission once) and reloads the page when it runs. */
    private void openThroughSecureDns(final BrowserTab tab, final String url) {
        VeloConfig.setDnsEnabled(this, true);
        VeloDnsVpnService.syncFromSettings(this, true);
        final long until = android.os.SystemClock.uptimeMillis() + 15000L;
        rootStack.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (isFinishing() || !tabs.contains(tab) || tab.webView == null) {
                    return;
                }
                if (VeloDnsVpnService.isRunning()) {
                    blockCheckedHost = null;
                    tab.webView.loadUrl(url);
                } else if (android.os.SystemClock.uptimeMillis() < until && VeloConfig.isDnsEnabled(VeloBrowserActivity.this)) {
                    rootStack.postDelayed(this, 400L);
                }
            }
        }, 400L);
    }

    private void offerBlockedJump(BrowserTab tab, String message, String actionLabel, Runnable action) {
        if (isFinishing() || tab != activeTab() || rootStack == null) {
            return;
        }
        showUndoBar(message, actionLabel, action);
    }

    public static boolean isTrustedOAuthPopupUrl(String url) {
        if (url == null || url.isEmpty()) {
            return false;
        }
        String host = UrlClassifier.extractHost(url);
        if ("accounts.google.com".equals(host) || "accounts.youtube.com".equals(host)
                || "appleid.apple.com".equals(host) || "login.microsoftonline.com".equals(host)
                || "login.live.com".equals(host) || "id.zalo.me".equals(host)) {
            return true;
        }
        String lower = url.toLowerCase(java.util.Locale.ROOT);
        return ("github.com".equals(host) && lower.contains("/login"))
                || ((host.equals("facebook.com") || host.endsWith(".facebook.com"))
                && (lower.contains("/dialog/oauth") || lower.contains("/login.php")));
    }

    public static boolean isTrustedOAuthOriginUrl(String url) {
        if (isTrustedOAuthPopupUrl(url)) {
            return true;
        }
        String host = UrlClassifier.extractHost(url);
        return "auth0.com".equals(host) || host.endsWith(".auth0.com");
    }

    public static boolean shouldAllowPopupWindow(boolean blockPopupsSetting, boolean isUserGesture,
                                                 boolean hasRecentTouch, boolean sameSite,
                                                 boolean adblockFlaggedPopup, String targetUrl) {
        if (targetUrl == null) {
            return false;
        }
        String u = targetUrl.trim();
        if (u.isEmpty() || "about:blank".equalsIgnoreCase(u) || u.regionMatches(true, 0, "javascript:", 0, 11)) {
            return false;
        }
        if (isTrustedOAuthPopupUrl(u) && (isUserGesture || hasRecentTouch)) {
            return true;
        }
        if (adblockFlaggedPopup) {
            return false;
        }
        if (!blockPopupsSetting) {
            return true;
        }
        return isUserGesture && hasRecentTouch;
    }

    /** 1.2.9: how long after a tap on the video / play the page may not move to another site or open one. */
    static final long VIDEO_TAP_GUARD_MS = 10000L;

    /** 1.2.9: the user just tapped (on this document) a link whose site is the target's site. */
    private static boolean tappedLinkLeadsTo(BrowserTab tab, WebView view, String target) {
        if (!tapOnCurrentPage(tab, view)) {
            return false;
        }
        String link = tappedLinkUrl(view);
        if (link == null || !(link.regionMatches(true, 0, "https://", 0, 8)
                || link.regionMatches(true, 0, "http://", 0, 7))) {
            return false;
        }
        String a = UrlClassifier.extractHost(link);
        String b = UrlClassifier.extractHost(target);
        return !a.isEmpty() && !b.isEmpty() && ShieldsMatcher.isSameSite(a, b);
    }

    /**
     * 1.2.9: within the guard after a tap on the video / play, a main-frame move to another site is a jump
     * unless the user tapped a real link to that site afterwards. When the latest tap was the one on the player,
     * a "link" under it is an ad lying over the video, and server redirects belong to the ad too.
     */
    public static boolean isVideoTapJump(boolean isRedirect, boolean lastTapOnPlayer, boolean tappedLinkToDest) {
        if (lastTapOnPlayer) {
            return true;
        }
        return !isRedirect && !tappedLinkToDest;
    }

    /** 1.2.9: a POST into this tab to another site right after a touch on the player. */
    private boolean isPostJumpAfterPlay(WebView view, String pageUrl, WebResourceRequest request) {
        if (!"POST".equalsIgnoreCase(request.getMethod())
                || !VeloConfig.isBlockAutoRedirectsEnabled(this)
                || !VeloVideoBridge.recentVideoTap(view, VIDEO_TAP_GUARD_MS)
                || !VeloVideoBridge.lastTapWasOnPlayer(view)) {
            return false;
        }
        String target = request.getUrl().toString();
        String a = UrlClassifier.extractHost(pageUrl);
        String b = UrlClassifier.extractHost(target);
        return !a.isEmpty() && !b.isEmpty() && !ShieldsMatcher.isSameSite(a, b) && !isTrustedOAuthPopupUrl(target);
    }

    /** 1.2.9: a window to another site opened after a tap on the video / play, not by a link to that site. */
    public static boolean isVideoTapPopup(boolean videoTap, String tappedLink, String openerUrl, String targetUrl) {
        if (!videoTap || targetUrl == null || isTrustedOAuthPopupUrl(targetUrl)) {
            return false;
        }
        String pageHost = UrlClassifier.extractHost(openerUrl);
        String destHost = UrlClassifier.extractHost(targetUrl);
        if (pageHost.isEmpty() || destHost.isEmpty() || ShieldsMatcher.isSameSite(pageHost, destHost)) {
            return false;
        }
        String link = tappedLink != null ? tappedLink.trim() : "";
        boolean webLink = link.regionMatches(true, 0, "https://", 0, 8) || link.regionMatches(true, 0, "http://", 0, 7);
        String linkHost = webLink ? UrlClassifier.extractHost(link) : "";
        return linkHost.isEmpty() || !ShieldsMatcher.isSameSite(linkHost, destHost);
    }

    public static boolean shouldBlockAutoRedirectOrJump(boolean blockAutoRedirectsSetting,
                                                        boolean isExternalScheme,
                                                        boolean hasGesture,
                                                        boolean isServerRedirect,
                                                        boolean tabCurrentlyLoading,
                                                        boolean hasRecentTouch,
                                                        boolean sameSite,
                                                        boolean adblockFlaggedPopup) {
        if (!blockAutoRedirectsSetting) {
            return false;
        }
        if (isExternalScheme) {
            return !hasGesture || !hasRecentTouch;
        }
        if (sameSite) {
            return false;
        }
        if (adblockFlaggedPopup && (!hasGesture || !hasRecentTouch)) {
            return true;
        }
        return !tabCurrentlyLoading && !isServerRedirect && !hasGesture && !hasRecentTouch;
    }

    /**
     * 1.2.1: a tapped link (or the redirects right after the tap) that leaves the site and that an installed app
     * owns opens in that app; returns true when the app was started and the navigation must be cancelled.
     */
    private boolean maybeOpenInApp(BrowserTab tab, String target, boolean hasGesture, boolean isRedirect) {
        long now = android.os.SystemClock.uptimeMillis();
        String pageHost = tab.isNtp() ? "" : UrlClassifier.extractHost(tab.url);
        if (hasGesture && !isRedirect) {
            tab.appTapAt = now;
            tab.appTapHost = pageHost;
        }
        boolean inChain = !hasGesture && tab.appTapAt != 0L
                && now - tab.appTapAt <= VeloAppLinks.GESTURE_CHAIN_MS && (isRedirect || tab.loading);
        String origin = inChain && tab.appTapHost != null ? tab.appTapHost : pageHost;
        if (!VeloAppLinks.shouldTryApp(VeloConfig.isOpenAppLinksEnabled(this), isIncognitoMode(), true,
                target, origin, hasGesture && !isRedirect, inChain)) {
            return false;
        }
        if (!VeloAppLinks.launchIfAppHandles(this, target)) {
            return false;
        }
        tab.appTapAt = 0L;
        return true;
    }

    private void confirmExternalSchemeJump(final WebView view, final String uriStr) {
        if (isFinishing()) {
            return;
        }
        new AlertDialog.Builder(this)
                .setTitle("Mở ứng dụng bên ngoài?")
                .setMessage("Trang web muốn chuyển sang một ứng dụng khác ngoài trình duyệt. Bạn có cho phép mở không?")
                .setPositiveButton("Mở ứng dụng", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int w) {
                        handleExternalScheme(view, uriStr);
                    }
                })
                .setNegativeButton("Ở lại trang", null)
                .show();
    }

    private void handleExternalScheme(WebView view, String uriStr) {
        String fallbackUrl = UrlClassifier.extractIntentFallbackUrl(uriStr);
        try {
            Intent ext;
            if (uriStr.regionMatches(true, 0, "intent:", 0, 7)) {
                ext = Intent.parseUri(uriStr, Intent.URI_INTENT_SCHEME);
                ext.addCategory(Intent.CATEGORY_BROWSABLE);
                ext.setComponent(null);
                ext.setSelector(null);
                if (fallbackUrl == null) {
                    String extraFb = ext.getStringExtra("browser_fallback_url");
                    if (extraFb != null && (extraFb.startsWith("https://") || extraFb.startsWith("http://"))) {
                        fallbackUrl = extraFb;
                    }
                }
            } else {
                ext = new Intent(Intent.ACTION_VIEW, Uri.parse(uriStr));
            }
            startActivity(ext);
        } catch (Exception e) {
            VeloLog.w(TAG, "External scheme unhandled, checking fallback: " + uriStr, e);
            if (!TextUtils.isEmpty(fallbackUrl) && view != null) {
                openUrlInCurrentTab(fallbackUrl);
            }
        }
    }

    private void refreshToolbarForActiveTab() {
        boolean inc = isIncognitoMode();
        BrowserTab cur = activeTab();
        if (appliedToolbarBottomState != -1 && activeCustomVideoView == null && !isInPipCompat()
                && computeYoutubeMode() != ytModeApplied) {
            applyToolbarPlacement();
            pageTint().reapply(); // YouTube app mode has its own bar colours
            updateSystemBars();
        }
        updateTranslateBar();
        VeloVideoBridge.syncBrowserPipState(this, cur != null ? cur.webView : null, activeCustomVideoView);
        String count = tabs.size() > 99 ? "99+" : String.valueOf(Math.max(1, tabs.size()));
        if (!TextUtils.equals(tabCounterBox.getText(), count)) {
            tabCounterBox.setText(count); // 1.3.0: same text again still relaid out the bar on every page event
            tabCounterBtn.setContentDescription("Chuyển tab, đang mở " + tabs.size() + " tab");
        }
        if (tabDots != null && (tabCarousel == null || !tabCarousel.isBusy())) {
            tabDots.set(tabs.size(), activeTabIndex);
            tabDots.setVisibility(tabs.size() > 1 ? View.VISIBLE : View.GONE);
        }
        int ring = ringColor();
        if (pillRing != null && ring != appliedRingColor) {
            appliedRingColor = ring;
            pillRing.setColor(ring);
        }
        updateReadingIsland();

        boolean canBack = cur != null && !cur.isNtp();
        boolean canFwd = cur != null && !cur.isNtp() && cur.webView != null && cur.webView.canGoForward();
        if (navBackBtn != null) {
            navBackBtn.setEnabled(canBack);
            navBackBtn.setAlpha(canBack ? 1.0f : 0.36f);
        }
        if (navForwardBtn != null) {
            navForwardBtn.setEnabled(canFwd);
            navForwardBtn.setAlpha(canFwd ? 1.0f : 0.36f);
        }

        int wantTint = cur == null || cur.isNtp() ? 0 : cur.pageTint;
        if (wantTint != pageTintRequested) {
            pageTintRequested = wantTint;
            pageTint().set(wantTint, true);
        }
        int barPri = pageTint().shownForeground();
        int barSec = pageTint().shownSecondary();
        if (cur == null || cur.isNtp()) {
            omniboxText.setText("Tìm kiếm hoặc nhập địa chỉ web");
            omniboxText.setTextColor(barSec);
            setSiteIcon("ntp:" + inc, VeloIcons.stroke(this,
                    inc ? VeloIcons.INCOGNITO : VeloIcons.SEARCH, 17, barSec), true);
            videoChipBtn.setVisibility(View.GONE);
            refreshDspUiControls();
            pillReloadBtn.setVisibility(View.GONE);
            pillReloadKey = null;
            loadProgressBar.setVisibility(View.GONE);
            return;
        }
        pillReloadBtn.setVisibility(View.VISIBLE);
        // 1.3.0: this runs on every progress/title/URL event; rebuild the icon only when it changes
        String reloadKey = (cur.loading ? "x" : "r") + barSec;
        if (!reloadKey.equals(pillReloadKey)) {
            pillReloadKey = reloadKey;
            pillReloadBtn.setImageDrawable(VeloIcons.stroke(this, cur.loading ? VeloIcons.CLOSE : VeloIcons.REFRESH,
                    18, barSec));
            pillReloadBtn.setContentDescription(cur.loading ? "Dừng tải" : "Tải lại");
        }

        String host = UrlClassifier.formatDisplayHost(cur.url);
        String shown = host.isEmpty() ? cur.url : host;
        if (!TextUtils.equals(omniboxText.getText(), shown)) {
            omniboxText.setText(shown); // same text again would still relayout the whole bar
        }
        omniboxText.setTextColor(barPri);
        updateSiteBadge(cur, barSec);

        boolean hasVid = cur.webView != null && VeloVideoBridge.isVideoAvailable(cur.webView);
        videoChipBtn.setVisibility(hasVid ? View.VISIBLE : View.GONE);
        refreshDspUiControls();
    }

    /** Site icon in the capsule: favicon / letter badge on secure pages, a red warning on plain http. */
    /** Reload/stop icon currently set in the capsule ("x"/"r" + colour). */
    private String pillReloadKey;

    private void updateSiteBadge(BrowserTab cur, int barSec) {
        boolean inc = isIncognitoMode();
        String url = cur.url != null ? cur.url : "";
        String host = UrlClassifier.extractHost(url);
        if (url.startsWith("http://")) {
            setSiteIcon("http:" + host, VeloIcons.stroke(this, VeloIcons.WARNING, 17, 0xFFE5484D), true);
            siteInfoBtn.setContentDescription("Kết nối không an toàn. Thông tin trang");
            return;
        }
        if (!url.startsWith("https://") || host.isEmpty()) {
            setSiteIcon("info:", VeloIcons.stroke(this, VeloIcons.INFO, 17, barSec), true);
            siteInfoBtn.setContentDescription("Thông tin trang");
            return;
        }
        Bitmap icon = cur.favicon != null && host.equals(cur.faviconHost) && !cur.favicon.isRecycled()
                ? cur.favicon : null;
        boolean dark = pageTint().barDark();
        int color = cur.pageTint != 0 && !inc
                ? VeloMotionSpec.photonTone(cur.pageTint, VeloTheme.accent(this, inc), false)
                : VeloMotionSpec.badgeColor(host);
        String key = "site:" + host + ":" + (icon != null ? System.identityHashCode(icon) : 0) + ":" + color + ":" + dark;
        siteInfoBtn.setContentDescription("Thông tin trang " + host);
        if (key.equals(siteBadgeKey)) {
            return;
        }
        setSiteIcon(key, new CapsuleBar.Badge(this, icon, VeloMotionSpec.badgeLetter(host), color, dark), false);
    }

    /** {@code tinted}: a one-colour stroke icon (recoloured with the bar); badges keep their own colours. */
    private void setSiteIcon(String key, android.graphics.drawable.Drawable d, boolean tinted) {
        if (key.equals(siteBadgeKey)) {
            return;
        }
        siteBadgeKey = key;
        int pad = tinted ? dp(7) : dp(4);
        siteInfoBtn.setPadding(pad, pad, pad, pad);
        siteInfoBtn.setImageDrawable(d);
        siteInfoBtn.clearColorFilter();
        if (siteIconFollowsBar()) {
            tintIcon(siteInfoBtn, pageTint().shownSecondary());
        }
    }

    /** Search / info icons follow the bar's ink colour; the red warning and site badges keep theirs. */
    private boolean siteIconFollowsBar() {
        return siteBadgeKey.startsWith("ntp:") || siteBadgeKey.startsWith("info:");
    }

    private void persistNormalTabs() {
        if (storage == null && !isIncognitoMode()) {
            return;
        }
        List<BrowserStorage.TabState> list = new ArrayList<BrowserStorage.TabState>(tabs.size());
        for (BrowserTab t : tabs) {
            list.add(new BrowserStorage.TabState(t.id, t.title, t.url));
        }
        if (isIncognitoMode()) {
            // 1.2.8: kept (encrypted) until the user closes them, so leaving the app does not lose them
            BrowserTab act = activeTab();
            IncognitoSessionStore.saveAsync(this, list, act != null ? act.id : null);
            return;
        }
        storage.saveTabsAsync(list, false);
    }

    /** Picked files: every item of a multi-select (ClipData), else the single result. */
    private static Uri[] chosenFiles(int resultCode, Intent data) {
        if (resultCode == RESULT_OK && data != null && data.getClipData() != null
                && data.getClipData().getItemCount() > 0) {
            android.content.ClipData clip = data.getClipData();
            List<Uri> out = new ArrayList<Uri>(clip.getItemCount());
            for (int i = 0; i < clip.getItemCount(); i++) {
                Uri u = clip.getItemAt(i).getUri();
                if (u != null) {
                    out.add(u);
                }
            }
            if (!out.isEmpty()) {
                return out.toArray(new Uri[0]);
            }
        }
        return WebChromeClient.FileChooserParams.parseResult(resultCode, data);
    }

    /** (1.1.6) Smart cache cleaning on the way to the background (at most every 12 h, see VeloCacheJanitor). */
    private void runCacheJanitor(boolean mediaBusy) {
        java.util.Set<String> open = new java.util.HashSet<String>();
        WebView any = null;
        for (BrowserTab t : tabs) {
            VeloCacheJanitor.addHost(open, t.url);
            if (any == null && t.webView != null) {
                any = t.webView;
            }
        }
        VeloCacheJanitor.runIfDue(this, VeloCacheJanitor.standardHost(storage, open, any, mediaBusy), false, null);
    }

    private void launchVoiceSearch() {
        try {
            startActivityForResult(new Intent(this, VeloVoiceSearchActivity.class), REQ_VOICE_SEARCH);
        } catch (RuntimeException e) {
            VeloLog.w(TAG, "Voice search launch failed", e);
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        if (VeloVaultKeystore.onActivityResult(requestCode, resultCode)) {
            return;
        }
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_VOICE_SEARCH && resultCode == RESULT_OK && data != null) {
            String q = data.getStringExtra(VeloVoiceSearchActivity.EXTRA_QUERY_RESULT);
            if (!TextUtils.isEmpty(q)) {
                omniboxOverlay.setVisibility(View.GONE);
                openUrlInCurrentTab(UrlClassifier.resolveInput(q, VeloConfig.getSearchTemplate(this)));
            }
        } else if (requestCode == REQ_FILE_CHOOSER) {
            if (pendingFileCallback != null) {
                pendingFileCallback.onReceiveValue(chosenFiles(resultCode, data));
                pendingFileCallback = null;
            }
        }
    }

    @Override
    public void onVideoAvailableChanged(WebView webView, boolean available) {
        BrowserTab cur = activeTab();
        if (cur != null && cur.webView == webView) {
            videoChipBtn.setVisibility(available ? View.VISIBLE : View.GONE);
            refreshDspUiControls();
        }
    }

    @Override
    public void onAudioActiveChanged(WebView webView, boolean audiblePlaying) {
        if (rootStack != null) {
            rootStack.post(islandSyncRunnable);
        }
    }

    /**
     * Android 11+ insets controller, or null. Window.getInsetsController() throws before the window has
     * its decor view (onCreate builds the bars before setContentView).
     */
    private static android.view.WindowInsetsController insetsController(Window w) {
        if (Build.VERSION.SDK_INT < 30 || w == null || w.peekDecorView() == null) {
            return null;
        }
        try {
            return w.getInsetsController();
        } catch (RuntimeException e) {
            return null;
        }
    }

    private void applyFullscreenVideoSystemBars() {
        Window w = getWindow();
        w.setStatusBarColor(Color.BLACK);
        w.setNavigationBarColor(Color.BLACK);
        w.getDecorView().setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                        | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                        | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                        | View.SYSTEM_UI_FLAG_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);
        android.view.WindowInsetsController ic = insetsController(w);
        if (ic != null) {
            // 1.2.0: the legacy call above is skipped when the flags look unchanged, yet PiP / the
            // shade / a rotation may have brought the bars back: hide them through the controller too.
            ic.setSystemBarsBehavior(android.view.WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
            ic.hide(android.view.WindowInsets.Type.systemBars());
        }
    }

    @Override
    public void onVideoPlayingChanged(WebView webView, boolean playing) {
        syncKeepScreenOn();
        if (rootStack != null) {
            rootStack.post(islandSyncRunnable);
        }
    }

    /**
     * The screen never dims while a video plays: fullscreen video, or a video playing in the
     * active tab. Paused, ended or another tab in front: the normal screen timeout is back.
     */
    private boolean keepScreenOnApplied = false;

    void syncKeepScreenOn() {
        BrowserTab t = tabs.isEmpty() ? null : activeTab();
        boolean fsHold = activeCustomVideoView != null
                && (fullscreenVideoContainer == null || fullscreenVideoContainer.shouldHoldScreenOn());
        boolean keep = VeloVideoBridge.shouldKeepScreenOn(fsHold,
                t != null && VeloVideoBridge.isAudibleVideoPlaying(t.webView), false);
        if (keep == keepScreenOnApplied) {
            return; // most reports change nothing: skip the window attribute round-trip
        }
        keepScreenOnApplied = keep;
        if (keep) {
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        } else {
            getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        }
    }

    @Override
    public void onPipBarsHiddenChanged(boolean hiddenForPip) {
        if (hiddenForPip) {
            pipSessionFromFullscreen = true;
            if (activeCustomVideoView != null) {
                mainBarsColumn.setVisibility(View.GONE);
                fullscreenVideoContainer.setVisibility(View.VISIBLE);
            } else {
                mainBarsColumn.setVisibility(View.VISIBLE);
            }
            topToolbar.setVisibility(View.GONE);
            toolbarBottomDivider.setVisibility(View.GONE);
            if (bottomNavToolbar != null) bottomNavToolbar.setVisibility(View.GONE);
            if (bottomToolbarTopDivider != null) bottomToolbarTopDivider.setVisibility(View.GONE);
            loadProgressBar.setVisibility(View.GONE);
            findBar.setVisibility(View.GONE);
            tabSwitcherOverlay.setVisibility(View.GONE);
            omniboxOverlay.setVisibility(View.GONE);
            rootStack.setBackgroundColor(Color.BLACK);
            viewportContainer.setBackgroundColor(Color.BLACK);
            viewportContainer.setPadding(0, 0, 0, 0);
        } else {
            pipSessionFromFullscreen = false;
            if (activeCustomVideoView != null) {
                mainBarsColumn.setVisibility(View.GONE);
                fullscreenVideoContainer.setVisibility(View.VISIBLE);
                applyFullscreenVideoSystemBars();
            } else {
                setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED);
                // 1.2.0: same path as every other way back (YouTube mode, bar layouts, system-bar flags)
                restoreBrowserBars();
            }
        }
    }

    @Override
    public void onConfigurationChanged(Configuration newConfig) {
        int oldNight = lastUiNightMode;
        super.onConfigurationChanged(newConfig);
        if (activeCustomVideoView != null) {
            // 1.2.0: rotating / leaving PiP can drop the immersive flags; the cutout side changes too
            if (!isInPipCompat()) {
                reapplyFullscreenVideoChrome();
            }
        } else if (!isInPipCompat()) {
            showBars(false);
            if (pageReader != null && pageReader.isActive()) {
                pageReader.syncBottomClearance();
            }
        }
        lastUiNightMode = newConfig.uiMode & Configuration.UI_MODE_NIGHT_MASK;
        // "Theo hệ thống" theme: follow the system dark-mode switch without restarting the activity.
        if (oldNight != lastUiNightMode && activeCustomVideoView == null && !isInPipCompat()) {
            applyThemeColorsToBars();
            for (BrowserTab t : tabs) {
                if (t.webView != null) {
                    applyWebDarkSettings(t.webView, t.url);
                    if (!t.isNtp()) {
                        applyWebDarkCss(t.webView, t.url);
                    }
                }
            }
        }
    }

    private boolean isInPipCompat() {
        return Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && isInPictureInPictureMode();
    }

    @Override
    public boolean isPipCropMode() {
        return pipCropMode;
    }

    @Override
    protected void onUserLeaveHint() {
        capturePipLayoutWidth();
        super.onUserLeaveHint();
        BrowserTab cur = activeTab();
        if (activeCustomVideoView != null) {
            if (fullscreenVideoContainer != null) {
                fullscreenVideoContainer.noteLeaving();
            }
            pipSessionFromFullscreen = true;
            pipIsolationMode = true;
        } else if (!isInPipCompat() && cur != null && cur.webView != null
                && VeloVideoBridge.isVideoAvailable(cur.webView) && VeloVideoBridge.isVideoPlaying(cur.webView)) {
            beginPipCrop(cur.webView);
        }
        if (!VeloVideoBridge.onUserLeaveHint(this, cur != null ? cur.webView : null, activeCustomVideoView)) {
            if (!isInPipCompat()) {
                pipSessionFromFullscreen = false;
                if (pipCropMode) {
                    endPipPresentation();
                }
            }
        } else {
            pipGuardsMayBeArmed = true;
            if (pipCropMode) {
                pipSessionFromFullscreen = true;
            }
        }
    }

    /** Pins the WebView at its current size and starts crop-mode PiP for the active inline video. */
    private void beginPipCrop(final WebView wv) {
        if (wv == null || activeCustomVideoView != null || pipIsolationMode) {
            return;
        }
        if (!pipCropMode) {
            int w = pipLayoutWidthPx > 0 ? pipLayoutWidthPx : wv.getWidth();
            int h = pipLayoutHeightPx > 0 ? pipLayoutHeightPx : wv.getHeight();
            if (!isInPipCompat() && wv.getWidth() > 0 && wv.getHeight() > 0) {
                w = wv.getWidth();
                h = wv.getHeight();
            }
            if (w <= 0 || h <= 0) {
                return;
            }
            pipLayoutWidthPx = w;
            pipLayoutHeightPx = h;
            pipCropMode = true;
            pipCropRect = null;
            ViewGroup.LayoutParams lp = wv.getLayoutParams();
            if (lp == null || lp.width != w || lp.height != h) {
                wv.setLayoutParams(new FrameLayout.LayoutParams(w, h, Gravity.TOP | Gravity.START));
            }
        }
        wv.evaluateJavascript("window.__veloPipRect?window.__veloPipRect():''", new ValueCallback<String>() {
            @Override
            public void onReceiveValue(String value) {
                if (!pipCropMode) {
                    return;
                }
                BrowserTab cur = activeTab();
                if (cur == null || cur.webView != wv) {
                    return;
                }
                android.graphics.Rect r = VeloVideoBridge.parsePipRect(value);
                if (r != null) {
                    pipCropRect = r;
                    VeloVideoBridge.setPipCrop(VeloBrowserActivity.this, wv, r);
                    applyPipWebViewScaling();
                }
            }
        });
    }

    /** Leaves any PiP presentation (crop or isolation) and gives the WebView its normal layout back. */
    private void endPipPresentation() {
        boolean had = pipCropMode || pipWebViewScaled;
        pipCropMode = false;
        pipIsolationMode = false;
        pipCropRect = null;
        pipWebViewScaled = false;
        if (had) {
            for (BrowserTab t : tabs) {
                if (t.webView != null) {
                    resetPipScaling(t.webView);
                    VeloVideoBridge.clearPipCrop(t.webView);
                }
            }
        }
    }

    @Override
    public void onPictureInPictureModeChanged(boolean isInPictureInPictureMode, Configuration newConfig) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig);
        pipGuardsMayBeArmed = true;
        pipSessionFromFullscreen = isInPictureInPictureMode;
        justLeftPip = !isInPictureInPictureMode && !activityResumed;
        if (isInPictureInPictureMode) {
            cancelKeepPlayingAfterPip();
        }
        BrowserTab cur = activeTab();
        boolean resumeAfterPip = false;
        if (!isInPictureInPictureMode && cur != null && cur.webView != null) {
            resumeAfterPip = VeloVideoBridge.wasPlayingAtPipExit(cur.webView)
                    || (activeCustomVideoView != null && fullscreenVideoContainer.wasPlayingForPip());
            if (activeCustomVideoView == null) {
                // the page left fullscreen during PiP: come back upright, never through landscape
                // (YouTube re-enters fullscreen when it finds itself in landscape)
                setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED);
            }
        }
        releaseOrientationInPip = releaseOrientationInPip && isInPictureInPictureMode;
        if (isInPictureInPictureMode) {
            dropReadingIslandNow();
            if (cur != null && cur.webView != null) {
                VeloVideoBridge.notePipStarted(cur.webView);
            }
            if (releaseOrientationInPip) {
                releaseOrientationInPip = false;
                rootStack.postDelayed(new Runnable() {
                    @Override
                    public void run() {
                        // the page left fullscreen while PiP was opening: drop the landscape lock now
                        // that the window is small, so opening it again does not come back landscape
                        if (activeCustomVideoView == null && isInPipCompat()) {
                            setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED);
                        }
                    }
                }, 350L);
            }
            // The activity is stopped while in PiP: make sure no earlier onPause/onStop path left
            // the WebView paused or its timers frozen, or the video stutters on the home screen.
            resumeWebViewTimersIfFrozen();
            if (cur != null && cur.webView != null) {
                cur.webView.onResume();
                // Android 12+ auto-enter can reach PiP without our onUserLeaveHint path.
                if (activeCustomVideoView == null && !pipIsolationMode) {
                    beginPipCrop(cur.webView);
                }
            }
        }
        if (!isInPictureInPictureMode) {
            // 1.2.0: give the WebView its normal layout back before the bars, insets and page scroll
            // are restored (it was still pinned to the PiP size / scale while they were computed).
            endPipPresentation();
        }
        fullscreenVideoContainer.setPipMode(isInPictureInPictureMode);
        VeloDnsVpnService.notifyPipModeChanged(this, isInPictureInPictureMode);
        VeloVideoBridge.onPipModeChanged(this, cur != null ? cur.webView : null,
                activeCustomVideoView, isInPictureInPictureMode);
        if (isInPictureInPictureMode) {
            applyPipWebViewScaling();
        } else if (activeCustomVideoView != null) {
            reapplyFullscreenVideoChrome();
        }
        if (resumeAfterPip) {
            keepPlayingAfterPip(cur.webView);
        }
    }

    private boolean releaseOrientationInPip;

    /**
     * 1.2.0: the video was playing in the PiP window; the page often pauses it while the window opens
     * back up. Play it again a few times over the first seconds (top page, site iframes and the
     * fullscreen player alike), unless the user pauses it in the meantime.
     */
    private long lastTouchDownMs;

    /** 1.2.1 Bug 1: post-PiP auto-resume may fire ONLY while the browser screen is actively resumed. */
    static boolean shouldRunAfterPipResume(boolean activityResumed, boolean activityStopped,
                                           boolean inPip, boolean isActiveWebView,
                                           long lastTouchDownMs, long startedAtMs) {
        return activityResumed && !activityStopped && !inPip && isActiveWebView
                && lastTouchDownMs < startedAtMs;
    }

    private void cancelKeepPlayingAfterPip() {
        if (pipResumeTasks.isEmpty()) {
            return;
        }
        for (int i = 0; i < tabs.size(); i++) {
            WebView wv = tabs.get(i).webView;
            if (wv != null) {
                for (int j = 0; j < pipResumeTasks.size(); j++) {
                    wv.removeCallbacks(pipResumeTasks.get(j));
                }
            }
        }
        pipResumeTasks.clear();
    }

    private void keepPlayingAfterPip(final WebView wv) {
        if (wv == null) {
            return;
        }
        cancelKeepPlayingAfterPip();
        final long startedAt = android.os.SystemClock.uptimeMillis();
        // 1.2.1 Bug 2: only issue the play command here (never re-arm pipGuardUntil for another 4.5 s)
        final String js = FullscreenVideoLayer.commandJs("play", 0);
        final long[] at = {120L, 450L, 900L, 1600L, 2600L};
        for (long d : at) {
            Runnable r = new Runnable() {
                @Override
                public void run() {
                    boolean sameTab = activeTab() != null && activeTab().webView == wv;
                    if (shouldRunAfterPipResume(activityResumed, activityStopped, isInPipCompat(),
                            sameTab, lastTouchDownMs, startedAt) && lastTouchDownMs < startedAt) {
                        wv.evaluateJavascript(js, null);
                    }
                }
            };
            pipResumeTasks.add(r);
            wv.postDelayed(r, d);
        }
    }

    /**
     * 1.2.0: back in the fullscreen player after PiP, a rotation or a trip to the background. The
     * system clears the immersive flags on those transitions (the navigation / status bar then sat on
     * top of the player); they were only set when fullscreen started.
     */
    private void reapplyFullscreenVideoChrome() {
        if (activeCustomVideoView == null || isInPipCompat()) {
            return;
        }
        mainBarsColumn.setVisibility(View.GONE);
        fullscreenVideoContainer.setVisibility(View.VISIBLE);
        applyFullscreenVideoSystemBars();
        fullscreenVideoContainer.requestApplyInsets();
        rootStack.post(new Runnable() {
            @Override
            public void run() {
                if (activeCustomVideoView != null && !isInPipCompat()) {
                    applyFullscreenVideoSystemBars();
                    fullscreenVideoContainer.requestApplyInsets();
                }
            }
        });
    }

    private void capturePipLayoutWidth() {
        if (isInPipCompat()) {
            return;
        }
        BrowserTab cur = activeTab();
        if (cur != null && cur.webView != null && cur.webView.getWidth() > 0 && !pipWebViewScaled && !pipCropMode) {
            pipLayoutWidthPx = cur.webView.getWidth();
            pipLayoutHeightPx = cur.webView.getHeight();
        }
    }

    /**
     * Inline-video PiP: instead of letting the page re-layout to the tiny PiP window (sites re-render
     * and many players re-initialise on such a resize, which caused stutter and player errors), keep
     * the WebView at its normal width with a height matching the video's aspect ratio and simply scale
     * it down to the PiP window. Resizing the PiP window then only changes the scale, never the page.
     */
    private void applyPipWebViewScaling() {
        BrowserTab cur = activeTab();
        WebView wv = cur != null ? cur.webView : null;
        boolean want = wv != null && isInPipCompat() && activeCustomVideoView == null;
        if (!want) {
            if (pipWebViewScaled && !pipCropMode) {
                pipWebViewScaled = false;
                for (BrowserTab t : tabs) {
                    if (t.webView != null) {
                        resetPipScaling(t.webView);
                    }
                }
            }
            return;
        }
        int cw = viewportContainer.getWidth() - viewportContainer.getPaddingLeft() - viewportContainer.getPaddingRight();
        int ch = viewportContainer.getHeight() - viewportContainer.getPaddingTop() - viewportContainer.getPaddingBottom();
        if (cw <= 0 || ch <= 0) {
            return;
        }
        if (pipCropMode) {
            int pw = pipLayoutWidthPx > 0 ? pipLayoutWidthPx : wv.getWidth();
            int ph = pipLayoutHeightPx > 0 ? pipLayoutHeightPx : wv.getHeight();
            android.graphics.Rect c = pipCropRect != null ? new android.graphics.Rect(pipCropRect)
                    : new android.graphics.Rect(0, 0, pw, ph);
            if (!c.intersect(0, 0, Math.max(1, pw), Math.max(1, ph))) {
                c.set(0, 0, Math.max(1, pw), Math.max(1, ph));
            }
            float[] t = computePipCrop(c.left, c.top, c.width(), c.height(), cw, ch);
            wv.setPivotX(0f);
            wv.setPivotY(0f);
            wv.setScaleX(t[0]);
            wv.setScaleY(t[0]);
            wv.setTranslationX(t[1]);
            wv.setTranslationY(t[2]);
            if (!c.equals(wv.getClipBounds())) {
                wv.setClipBounds(c);
            }
            pipWebViewScaled = true;
            return;
        }
        int w = pipLayoutWidthPx > 0 ? pipLayoutWidthPx : getResources().getDisplayMetrics().widthPixels;
        int[] ar = VeloVideoBridge.getPipAspect(wv);
        float[] t = computePipScaling(w, ar[0], ar[1], cw, ch);
        int h = Math.round(t[3]);
        ViewGroup.LayoutParams cur0 = wv.getLayoutParams();
        if (cur0 == null || cur0.width != w || cur0.height != h) {
            wv.setLayoutParams(new FrameLayout.LayoutParams(w, h, Gravity.TOP | Gravity.START));
        }
        wv.setPivotX(0f);
        wv.setPivotY(0f);
        wv.setScaleX(t[0]);
        wv.setScaleY(t[0]);
        wv.setTranslationX(t[1]);
        wv.setTranslationY(t[2]);
        pipWebViewScaled = true;
    }

    private static void resetPipScaling(WebView wv) {
        ViewGroup.LayoutParams lp = wv.getLayoutParams();
        if (lp == null || lp.width != ViewGroup.LayoutParams.MATCH_PARENT
                || lp.height != ViewGroup.LayoutParams.MATCH_PARENT) {
            wv.setLayoutParams(new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        }
        wv.setScaleX(1f);
        wv.setScaleY(1f);
        wv.setTranslationX(0f);
        wv.setTranslationY(0f);
        if (wv.getClipBounds() != null) {
            wv.setClipBounds(null);
        }
    }

    /**
     * @return {scale, translateX, translateY} that fits the WebView-local area (cropL, cropT, cropW, cropH)
     *         centred into a {@code containerW x containerH} window (pivot at the WebView's top-left).
     */
    public static float[] computePipCrop(int cropL, int cropT, int cropW, int cropH, int containerW, int containerH) {
        float w = Math.max(1, cropW);
        float h = Math.max(1, cropH);
        float scale = Math.min(containerW / w, containerH / h);
        float tx = (containerW - w * scale) / 2f - cropL * scale;
        float ty = (containerH - h * scale) / 2f - cropT * scale;
        return new float[]{scale, tx, ty};
    }

    /**
     * @return {scale, translateX, translateY, layoutHeight} for a page laid out at {@code layoutW} px wide
     *         with the video's aspect ratio, fitted and centred in a {@code containerW x containerH} window.
     */
    public static float[] computePipScaling(int layoutW, int aspectW, int aspectH, int containerW, int containerH) {
        float lw = Math.max(1, layoutW);
        float lh = Math.max(1f, Math.round(lw * Math.max(1, aspectH) / (float) Math.max(1, aspectW)));
        float scale = Math.min(containerW / lw, containerH / lh);
        float tx = (containerW - lw * scale) / 2f;
        float ty = (containerH - lh * scale) / 2f;
        return new float[]{scale, tx, ty, lh};
    }

    /** Leaves fullscreen web video (system back, or the player's back button). */
    void exitVideoFullscreen() {
        if (activeCustomVideoView == null) {
            return;
        }
        BrowserTab cur = activeTab();
        fullscreenVideoContainer.clearVideo();
        fullscreenVideoContainer.setVisibility(View.GONE);
        activeCustomVideoView = null;
        if (activeCustomVideoCallback != null) {
            activeCustomVideoCallback.onCustomViewHidden();
            activeCustomVideoCallback = null;
        }
        VeloVideoBridge.syncBrowserPipState(this, cur != null ? cur.webView : null, null);
        pipSessionFromFullscreen = false;
        setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED);
        restoreBrowserBars();
        syncKeepScreenOn();
    }

    @Override
    @SuppressWarnings("deprecation")
    public void onBackPressed() {
        if (activeCustomVideoView != null) {
            if (fullscreenVideoContainer != null && fullscreenVideoContainer.closeGesturePanel()) {
                return;
            }
            exitVideoFullscreen();
            return;
        }
        if (omniboxOverlay.getVisibility() == View.VISIBLE) {
            omniboxOverlay.hide();
            return;
        }
        if (plusMenu != null && plusMenu.isShowing()) {
            plusMenu.dismiss();
            return;
        }
        if (tabStrip != null && tabStrip.isOpen()) {
            tabStrip.close(-1);
            return;
        }
        if (zapper != null && zapper.isActive()) {
            zapper.stop();
            return;
        }
        if (tabSwitcherOverlay.getVisibility() == View.VISIBLE) {
            tabSwitcherOverlay.setVisibility(View.GONE);
            return;
        }
        if (findBar.getVisibility() == View.VISIBLE) {
            closeFindInPage();
            return;
        }
        BrowserTab cur = activeTab();
        if (cur != null && !cur.isNtp() && cur.webView != null) {
            if (cur.webView.canGoBack()) {
                cur.webView.goBack();
                return;
            }
            openUrlInCurrentTab(UrlClassifier.NTP_URL);
            return;
        }
        if (isIncognitoMode()) {
            // 1.2.9: Back goes to the normal tabs; the incognito tabs are kept until the user closes them
            switchToNormalTabs();
            return;
        }
        super.onBackPressed();
    }

    public static boolean shouldFreezeWebViewTimersOnBackground(boolean inPip,
                                                                boolean hasFullscreenVideo,
                                                                boolean anyBgAudioPlaying) {
        return !inPip && !hasFullscreenVideo && !anyBgAudioPlaying;
    }

    public static int selectTabIndexToHibernate(int tabCount, int activeIndex,
                                                boolean[] hasLiveWebView, boolean[] keepAwake,
                                                long[] lastUsedSeq, int maxLiveWebViews) {
        if (tabCount <= 0 || hasLiveWebView == null || keepAwake == null || lastUsedSeq == null) {
            return -1;
        }
        int liveCount = 0;
        for (int i = 0; i < tabCount; i++) {
            if (hasLiveWebView[i]) {
                liveCount++;
            }
        }
        if (liveCount <= maxLiveWebViews) {
            return -1;
        }
        int victim = -1;
        long oldestSeq = Long.MAX_VALUE;
        for (int i = 0; i < tabCount; i++) {
            if (i == activeIndex || !hasLiveWebView[i] || keepAwake[i]) {
                continue;
            }
            if (lastUsedSeq[i] < oldestSeq) {
                oldestSeq = lastUsedSeq[i];
                victim = i;
            }
        }
        return victim;
    }

    private void hibernateExcessBackgroundTabs() {
        hibernateTabsDownTo(maxLiveWebViews());
    }

    /** Releases the least recently used background WebViews until at most {@code maxLive} are alive. */
    private int hibernateTabsDownTo(int maxLive) {
        int released = 0;
        while (released < tabs.size() && hibernateOneTab(maxLive)) {
            released++;
        }
        return released;
    }

    private boolean hibernateOneTab(int maxLive) {
        int n = tabs.size();
        if (n <= maxLive) {
            return false;
        }
        boolean[] live = new boolean[n];
        boolean[] awake = new boolean[n];
        long[] seq = new long[n];
        for (int i = 0; i < n; i++) {
            BrowserTab t = tabs.get(i);
            live[i] = t.webView != null;
            awake[i] = t.loading || (t.webView != null && VeloVideoBridge.shouldKeepWebViewAwake(this, t.webView));
            seq[i] = t.lastUsedSeq;
        }
        int victimIdx = selectTabIndexToHibernate(n, activeTabIndex, live, awake, seq, maxLive);
        if (victimIdx >= 0 && victimIdx < n) {
            destroyTabWebView(tabs.get(victimIdx));
            return true;
        }
        return false;
    }

    /** (1.1.6) Keeps how far the tab's page was read ("Đọc tiếp"); normal tabs only. */
    private void rememberReadingPosition(BrowserTab t) {
        if (t == null || isIncognitoMode() || t.isNtp() || t.readPermille < 0) {
            return;
        }
        // 1.1.7: saved under the page that was read. A typed address sets tab.url before the old page is
        // left, so tab.url could name the next page (its position was lost, or the wrong page resumed).
        ReadingPositions.save(this, t.readUrl != null ? t.readUrl : t.url, t.readPermille);
    }

    /**
     * (1.1.6) A page read before opens again at its top: continue at the saved place (once per load) and
     * offer "Về đầu trang" for a few seconds.
     */
    private void maybeResumeReading(final BrowserTab tab, final WebView view, String url) {
        if (isIncognitoMode() || tab.readPermille >= 0 || url.equals(tab.readResumedUrl)
                || VeloYoutubeExtractor.isYoutubeUrl(url)) {
            return;
        }
        final int permille = ReadingPositions.lookup(this, url);
        if (permille < 0) {
            return;
        }
        tab.readResumedUrl = url;
        view.evaluateJavascript(ReadingPositions.resumeScript(permille), null);
        if (tab == activeTab()) {
            showUndoBar("Đọc tiếp ở " + Math.round(permille / 10f) + "%", "Về đầu trang", new Runnable() {
                @Override
                public void run() {
                    if (tab.webView == view) {
                        view.evaluateJavascript("window.scrollTo(0,0);", null);
                        ReadingPositions.forget(VeloBrowserActivity.this, tab.url);
                    }
                }
            });
        }
    }

    /** (1.1.6) Smart tab sleep: background tabs unused for 30 minutes release their page. */
    private int sleepIdleTabs() {
        if (!VeloConfig.isTabSleep(this)) {
            return 0;
        }
        long now = System.currentTimeMillis();
        int slept = 0;
        for (int i = 0; i < tabs.size(); i++) {
            BrowserTab t = tabs.get(i);
            boolean live = t.webView != null;
            boolean awake = t.loading || (live && VeloVideoBridge.shouldKeepWebViewAwake(this, t.webView));
            if (MemoryGuard.shouldSleepIdleTab(i == activeTabIndex, live, awake, t.lastUsedMs, now)) {
                rememberReadingPosition(t);
                destroyTabWebView(t);
                slept++;
            }
        }
        return slept;
    }

    private boolean anyTabKeepingMediaAwake() {
        for (int i = 0; i < tabs.size(); i++) {
            WebView wv = tabs.get(i).webView;
            if (wv != null && VeloVideoBridge.shouldKeepWebViewAwake(this, wv)) {
                return true;
            }
        }
        return false;
    }

    private void resumeWebViewTimersIfFrozen() {
        if (!webViewTimersFrozen) {
            return;
        }
        for (int i = 0; i < tabs.size(); i++) {
            WebView wv = tabs.get(i).webView;
            if (wv != null) {
                wv.resumeTimers();
                webViewTimersFrozen = false;
                return;
            }
        }
        webViewTimersFrozen = false;
    }

    @Override
    protected void onStart() {
        activityStopped = false;
        super.onStart();
        resumeWebViewTimersIfFrozen();
    }

    @Override
    protected void onPause() {
        activityResumed = false;
        VeloPlayFx.clearCelebrator(downloadCelebrator);
        capturePipLayoutWidth();
        endBarGestures();
        // 1.1.5: keep the tab grid fresh after a trip to the background (the copy is also saved to disk).
        captureThumbnailAsync(activeTab(), false);
        if (isIncognitoMode()) {
            persistNormalTabs(); // 1.2.8: the latest incognito tabs, in case the system ends the process
        }
        super.onPause();
        if (swipeRefreshLayout != null && swipeRefreshLayout.isRefreshing()) {
            swipeRefreshLayout.setRefreshing(false);
        }
        BrowserTab cur = activeTab();
        if (activeCustomVideoView != null) {
            if (fullscreenVideoContainer != null) {
                fullscreenVideoContainer.noteLeaving();
            }
            boolean fsPlaying = fullscreenVideoContainer != null && fullscreenVideoContainer.wasPlayingForPip();
            // Android 12-16 Gesture-Swipe-Home starts onPause BEFORE onUserLeaveHint/onPictureInPictureModeChanged!
            // Arm PiP session & JS playback guard only when the video was actually playing.
            pipSessionFromFullscreen = fsPlaying;
            if (fsPlaying && cur != null && cur.webView != null) {
                pipGuardsMayBeArmed = true;
                VeloVideoBridge.armPipTransition(cur.webView, true);
            } else if (!isInPipCompat() && cur != null && cur.webView != null
                    && !VeloVideoBridge.shouldKeepWebViewAwake(this, cur.webView)) {
                cur.webView.onPause();
            }
            return;
        }
        if (!pipSessionFromFullscreen && !isInPipCompat()) {
            if (cur != null && cur.webView != null && !VeloVideoBridge.shouldKeepWebViewAwake(this, cur.webView)) {
                cur.webView.onPause();
            }
        }
    }

    @Override
    protected void onStop() {
        activityStopped = true;
        cancelKeepPlayingAfterPip();
        if (rootStack != null) {
            rootStack.removeCallbacks(mediaIslandTick);
        }
        super.onStop();
        // 1.2.1 Bug 1 & Bug 3: PiP closed with X transitions straight from mode-change(false) to onStop;
        // disarm the JS guard and stop playback cleanly so no phantom sound keeps playing in the background.
        if (!isChangingConfigurations() && !isInPipCompat()) {
            for (int i = 0; i < tabs.size(); i++) {
                WebView wv = tabs.get(i).webView;
                if (wv != null) {
                    FullscreenVideoLayer.cancelKeepPlayingAfterExit(wv);
                    if (justLeftPip) {
                        wv.evaluateJavascript("if(window.__veloUserPaused)window.__veloUserPaused();"
                                + FullscreenVideoLayer.commandJs("pause", 0), null);
                        VeloMediaService.clearFor(wv);
                    }
                }
            }
            justLeftPip = false;
        }
        rootStack.removeCallbacks(clearEclipseRunnable);
        VeloPlayFx.clearEclipse(rootStack); // the closed night must not greet you when you come back
        if (!isChangingConfigurations()) {
            persistNormalTabs();
            VeloGoogleSyncManager.syncOnAppBackground(this, storage, isIncognitoMode());
            // write history / tabs / bookmarks now: the process may be killed while in the background
            BrowserStorage.flushPendingAsync();
        }
        boolean inPip = pipSessionFromFullscreen || isInPipCompat();
        boolean hasFs = activeCustomVideoView != null
                && (fullscreenVideoContainer == null || fullscreenVideoContainer.wasPlayingForPip());
        boolean bgAudio = anyTabKeepingMediaAwake();
        if (!isChangingConfigurations()) {
            if (shouldFreezeWebViewTimersOnBackground(inPip, hasFs, bgAudio)) {
                WebView anyLive = null;
                for (int i = 0; i < tabs.size(); i++) {
                    WebView wv = tabs.get(i).webView;
                    if (wv != null) {
                        wv.onPause();
                        VeloMediaService.clearFor(wv);
                        anyLive = wv;
                    }
                }
                if (anyLive != null && !webViewTimersFrozen) {
                    anyLive.pauseTimers();
                    webViewTimersFrozen = true;
                }
            } else {
                for (int i = 0; i < tabs.size(); i++) {
                    WebView wv = tabs.get(i).webView;
                    if (wv != null && !VeloVideoBridge.shouldKeepWebViewAwake(this, wv)
                            && !(inPip && tabs.get(i) == activeTab())) {
                        wv.onPause();
                    }
                }
            }
        }
        if (!isChangingConfigurations() && !isIncognitoMode()) {
            runCacheJanitor(inPip || hasFs || bgAudio);
        }
        if (!isChangingConfigurations()) {
            BrowserTab front = activeTab();
            if (front != null) {
                front.lastUsedMs = System.currentTimeMillis();
                rememberReadingPosition(front);
            }
            sleepIdleTabs();
        }
    }

    @Override
    protected void onResume() {
        if (!isIncognitoMode()) {
            VeloAssistantActivity.attachBrowser(assistantBridge);
        }
        activityResumed = true;
        activityStopped = false;
        justLeftPip = false;
        VeloMediaService.setUiObserver(islandSyncRunnable);
        super.onResume();
        if (!isIncognitoMode() && VeloClearData.consumePendingCloseTabs(this)) {
            closeAllTabs(); // 1.3.0: "Tab đang mở" was cleared from Settings
        }
        playFxOn = VeloPlayFx.on(this);
        VeloPlayFx.setCelebrator(downloadCelebrator);
        rootStack.removeCallbacks(clearEclipseRunnable);
        VeloPlayFx.clearEclipse(rootStack);
        if (pageTint != null && activeCustomVideoView == null && !isInPipCompat()) {
            pageTint.reapply(); // "Màu thanh theo trang" / page darkening may have changed in Settings
        }
        if (!VeloConfig.isAutoHideBars(this) && activeCustomVideoView == null && !isInPipCompat()) {
            showBars(false);
        }
        if (VeloActionLight.enabled(this) != appliedPhoton && loadProgressBar != null) {
            applyThemeColorsToBars(); // action light switched in Settings: progress bar, NTP, switcher follow
        }
        if (!isIncognitoMode() && VeloConfig.getThemeMode(this) != createdThemeMode
                && activeCustomVideoView == null && !isInPipCompat()) {
            // Theme changed in Settings: rebuild so pages get the new light/dark preference too.
            persistNormalTabs();
            createdThemeMode = VeloConfig.getThemeMode(this);
            setIntent(new Intent(this, VeloBrowserActivity.class)); // don't reopen the launch URL as a new tab
            VeloMotion.recreateWithFade(this);
            return;
        }
        int resumeMs = VeloCinemaPlayerActivity.pendingPageResumeMs;
        if (resumeMs >= 0) {
            VeloCinemaPlayerActivity.pendingPageResumeMs = -1;
            BrowserTab rt = activeTab();
            if (rt != null && rt.webView != null) {
                rt.webView.evaluateJavascript("(window.__veloResumeFromCinema&&window.__veloResumeFromCinema("
                        + resumeMs + "))", null);
            }
        }
        if (!isInPipCompat()) {
            endPipPresentation();
            if (!isIncognitoMode() && activeCustomVideoView == null) {
                VeloUpdateManager.autoCheckForUpdates(this);
            }
        } else {
            pipGuardsMayBeArmed = true;
            applyPipWebViewScaling();
        }
        resumeWebViewTimersIfFrozen();
        BrowserTab cur = activeTab();
        if (cur != null && cur.webView != null && !cur.isNtp()) {
            cur.webView.onResume();
        }
        if (!isInPipCompat()) {
            disarmPipGuardsInWebViews();
        }
        if (!isInPipCompat() && activeCustomVideoView == null) {
            if (releaseOrientationInPip) {
                releaseOrientationInPip = false;
                setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED);
            }
            restoreBrowserBars();
            if (barsHider().isHidden()) {
                showBars(false); // 1.3.0: back from another app with the bars auto-hidden: show them, no empty strip
            }
            refreshIslandVisibility();
        } else if (activeCustomVideoView != null && !isInPipCompat()) {
            // 1.2.0: PiP closed with X (or Home) and the app opened again: still in the player
            fullscreenVideoContainer.setPipMode(false);
            reapplyFullscreenVideoChrome();
        }
    }

    private boolean pipGuardsMayBeArmed = false;

    /** Clears any stuck JS PiP hold/guard or post-exit auto-play timer when back in foreground browser mode. */
    private void disarmPipGuardsInWebViews() {
        boolean needed = pipGuardsMayBeArmed || pipSessionFromFullscreen || justLeftPip || activeCustomVideoView != null;
        pipSessionFromFullscreen = false;
        pipGuardsMayBeArmed = false;
        if (!needed) {
            return;
        }
        for (int i = 0; i < tabs.size(); i++) {
            WebView wv = tabs.get(i).webView;
            if (wv != null) {
                FullscreenVideoLayer.cancelKeepPlayingAfterExit(wv);
                VeloVideoBridge.armPipTransition(wv, false);
                wv.evaluateJavascript(
                        "if(window.__veloPipHold)window.__veloPipHold(false);"
                                + "if(window.__veloClearPipGuard)window.__veloClearPipGuard();"
                                + "if(window.__veloSetFsPipClean)window.__veloSetFsPipClean(false,false);",
                        null);
            }
        }
    }

    /** Shows the normal browser toolbars again after fullscreen video / PiP hid it. */
    private void restoreBrowserBars() {
        // Drop the fullscreen-video system-UI flags first: insets computed while they are still set
        // would pad the toolbars for system bars the window no longer draws under.
        updateSystemBars();
        // 1.2.0: PiP painted the page area black; without this it stayed black behind short / loading pages
        viewportContainer.setBackground(null);
        mainBarsColumn.setVisibility(View.VISIBLE);
        topToolbar.setVisibility(View.VISIBLE);
        toolbarBottomDivider.setVisibility(View.VISIBLE);
        applyToolbarPlacement();
        boolean bottom = VeloConfig.isBottomToolbar(this);
        boolean showBottom = bottom || ytModeApplied;
        if (bottomNavToolbar != null) bottomNavToolbar.setVisibility(showBottom ? View.VISIBLE : View.GONE);
        if (bottomToolbarTopDivider != null) bottomToolbarTopDivider.setVisibility(showBottom ? View.VISIBLE : View.GONE);
        if (!barThemeKey().equals(appliedBarThemeKey)) {
            applyThemeColorsToBars();
        } else {
            // 1.3.0: every return to the app used to restyle all bars and rebuild the whole New Tab page
            // (a visible hitch when coming back from another app / the notification shade)
            pageTint().reapply();
            if (ntpView != null) {
                ntpView.refreshIfStale();
            }
            refreshToolbarForActiveTab();
        }
        rootStack.requestApplyInsets();
        rootStack.post(new Runnable() {
            @Override
            public void run() {
                rootStack.requestApplyInsets();
            }
        });
    }

    @Override
    protected void onDestroy() {
        VeloAssistantActivity.detachBrowser(assistantBridge);
        VeloMediaService.setUiObserver(null);
        if (pageReader != null) {
            pageReader.release();
            pageReader = null;
        }
        if (pipReceiverRegistered) {
            try {
                unregisterReceiver(pipControlReceiver);
            } catch (IllegalArgumentException e) {
                VeloLog.w(TAG, "PiP receiver already unregistered", e);
            }
            pipReceiverRegistered = false;
        }
        if (zapper != null) {
            zapper.stop();
        }
        hideUndoBar(false);
        if (!isIncognitoMode() && isFinishing() && !isChangingConfigurations()) {
            VeloClearData.onBrowserExit(this, this); // 1.3.0: "Xoá khi thoát", while a tab still has its WebView
        }
        for (BrowserTab t : tabs) {
            destroyTabWebView(t);
        }
        if (!isIncognitoMode()) {
            VeloDnsVpnService.onBrowserDestroy(this);
        }
        super.onDestroy();
    }

    private int dp(float v) {
        return VeloTheme.dp(this, v);
    }
}
