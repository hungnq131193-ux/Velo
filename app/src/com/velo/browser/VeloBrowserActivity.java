package com.velo.browser;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ActivityInfo;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.text.TextUtils;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.webkit.JavascriptInterface;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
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
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Pure native Android browser shell (`com.velo.browser`).
 * Material 3 top toolbar & overflow menu, multi-tab with live thumbnails,
 * Velo Shields adblocker, Secure DNS DoH, and True Video-Only Picture-in-Picture.
 */
public class VeloBrowserActivity extends Activity implements VeloVideoBridge.VideoUiCallback, VeloSheets.BrowserActions,
        VeloMediaFx.Host, VeloOfflinePages.Opener, VeloClearData.Host {

    static final String TAG = "VeloBrowser";
    public static final String EXTRA_INITIAL_URL = "velo_initial_url";
    public static final String ACTION_ENTER_PIP = "com.velo.browser.action.ENTER_PIP";

    private static final int REQ_VOICE_SEARCH = 4101;
    static final int REQ_FILE_CHOOSER = 4102;

    // Parts of the browser screen, one class per topic (see docs/ARCHITECTURE.md)
    final BrowserTabSleep tabSleep = new BrowserTabSleep(this);
    final BrowserBars bars = new BrowserBars(this);
    final BrowserFindBar findUi = new BrowserFindBar(this);
    final BrowserBarColors barColors = new BrowserBarColors(this);
    final BrowserTabMotion tabMotion = new BrowserTabMotion(this);
    final BrowserTabGestures tabGestures = new BrowserTabGestures(this);
    final BrowserMediaIsland island = new BrowserMediaIsland(this);
    final BrowserThumbs thumbs = new BrowserThumbs(this);
    final BrowserMenus menus = new BrowserMenus(this);
    final BrowserPageTools pageTools = new BrowserPageTools(this);
    final BrowserWebViews webViews = new BrowserWebViews(this);
    final BrowserSitePermissions sitePerms = new BrowserSitePermissions(this);
    final BrowserPageScripts pageScripts = new BrowserPageScripts(this);
    final BrowserTranslate translate = new BrowserTranslate(this);
    final BrowserJumpGuard jumps = new BrowserJumpGuard(this);
    final BrowserPip pip = new BrowserPip(this);

    final MemoryGuard memoryGuard = new MemoryGuard();

    @Override
    public void onTrimMemory(int level) {
        super.onTrimMemory(level);
        relieveMemory(level);
    }

    /** Gives memory back for a trim level: from Android, or from Velo's own check (BrowserTabSleep). */
    void relieveMemory(int level) {
        int budget = memoryGuard.onTrim(level, tabSleep.normalMaxLiveWebViews(), android.os.SystemClock.uptimeMillis());
        int released = tabSleep.hibernateTabsDownTo(budget);
        int dropped = 0;
        if (MemoryGuard.shouldDropThumbnails(level)
                && (tabSwitcherOverlay == null || tabSwitcherOverlay.getVisibility() != View.VISIBLE)) {
            for (int i = 0; i < tabs.size(); i++) {
                BrowserTab t = tabs.get(i);
                if (i != activeTabIndex && t.thumbnail != null && !thumbs.bitmapOnScreen(t.thumbnail)) {
                    t.thumbnail = null; // not recycled: a running transition may still draw it
                    t.thumbVersion++;
                    dropped++;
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
        VeloLog.i(TAG, "relieveMemory " + level + ": budget " + budget + ", released " + released
                + " tabs, " + dropped + " thumbnails");
    }

    private final java.util.Set<String> httpAllowedHosts =
            java.util.Collections.newSetFromMap(new ConcurrentHashMap<String, Boolean>());

    final List<BrowserTab> tabs = new ArrayList<BrowserTab>();
    int activeTabIndex = 0;
    private long tabAccessClock = 0L;
    boolean webViewTimersFrozen = false;

    BrowserStorage storage;
    FrameLayout rootStack;
    /** 1.1.8 "Đọc to trang" floating player (created on first use). */
    VeloPageReader pageReader;
    LinearLayout mainBarsColumn;
    LinearLayout topToolbar;
    LinearLayout omniboxPill;
    ImageView homeBtn;
    ImageView siteInfoBtn;
    TextView omniboxText;
    ImageView dspBarBtn;
    ImageView videoChipBtn;
    FrameLayout tabCounterBtn;
    TextView tabCounterBox;
    ImageView menuBtn;
    ImageView pillReloadBtn;
    View toolbarBottomDivider;
    ProgressBar loadProgressBar;
    LinearLayout bottomNavToolbar;
    View bottomToolbarTopDivider;
    ImageView navBackBtn;
    ImageView navForwardBtn;
    // 1.1.4 Capsule Bar
    /** The address capsule with the load-progress ring laid over its border. */
    FrameLayout capsuleFrame;
    FrameLayout omniboxTextHolder;
    /** The neighbour tab's host, sliding in during a tab swipe. */
    TextView omniboxGhostText;
    CapsuleBar.TabDots tabDots;
    CapsuleBar.Ring pillRing;
    /** [count | +] split button. */
    LinearLayout tabSplitBtn;
    VeloGlass.Pane tabSplitShape;
    View tabSplitDivider;
    ImageView newTabBtn;
    CapsuleBar.Island readingIsland;
    CapsuleBar.MediaDeck mediaIslandDeck;
    boolean imeKeyboardVisible = false;
    TabCarousel tabCarousel;
    TabStrip tabStrip;
    PlusMenu plusMenu;
    /** The progress bar is the ring over the capsule (false: the 2 dp strip of YouTube app mode). */
    boolean progressInCapsule = false;
    boolean activityResumed = false;
    boolean activityStopped = false;
    private boolean justLeftPip = false;
    final List<Runnable> pipResumeTasks = new ArrayList<Runnable>();

    boolean isActivityResumed() {
        return activityResumed;
    }

    boolean isActivityStopped() {
        return activityStopped;
    }

    LinearLayout findBar;
    TranslateBar translateBar;
    FrameLayout ytStatusSpacer;
    ImageView ytSearchBtn;
    ImageView ytDspBtn;
    boolean ytModeApplied = false;
    EditText findInput;
    TextView findCountTv;
    ImageView findPrevBtn;
    ImageView findNextBtn;
    ImageView findCloseBtn;

    FrameLayout viewportContainer;
    PullToRefreshLayout swipeRefreshLayout;
    NewTabPageView ntpView;
    FullscreenVideoLayer fullscreenVideoContainer;
    View activeCustomVideoView;
    WebChromeClient.CustomViewCallback activeCustomVideoCallback;

    TabSwitcherView tabSwitcherOverlay;
    OmniboxOverlay omniboxOverlay;
    ValueCallback<Uri[]> pendingFileCallback;
    private boolean pipReceiverRegistered = false;
    volatile boolean pipSessionFromFullscreen = false;
    private int lastUiNightMode = -1;
    /** WebView size (px) in the normal window; the page keeps exactly this layout inside PiP. */
    int pipLayoutWidthPx = 0;
    int pipLayoutHeightPx = 0;
    boolean pipWebViewScaled = false;
    /**
     * Inline-video PiP shows the video by cropping + scaling the untouched WebView: the page never sees
     * a resize or a DOM change, so players keep running without re-layout/re-init hitches.
     */
    boolean pipCropMode = false;
    /** PiP that started from a fullscreen video falls back to the injected-CSS isolation. */
    boolean pipIsolationMode = false;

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
    private boolean createdLiquid = false;
    /** Whether the bars were built with action light on ("Hiệu ứng ánh sáng động" / motion level). */
    boolean appliedPhoton = false;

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
        createdLiquid = VeloConfig.isLiquidLook(this);
        VeloGlass.setOn(createdLiquid);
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
        VeloConfig.initToolbarDefaults(this, bars.isFreshInstall()); // 1.3.0: new installs start with the bar at the bottom
        bars.buildBrowserBars();
        setContentView(rootStack);
        VeloMotion.consumeThemeFade(this);
        VeloPlayFx.consumeEclipse(this); // 1.1.7: incognito opens out of the night
        bars.applyToolbarPlacement();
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
                    bars.maybeOfferBottomBar();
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
            offerCrashReport();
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
                        new android.app.AlertDialog.Builder(VeloBrowserActivity.this, VeloTheme.dialogTheme(VeloBrowserActivity.this))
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

    String appliedBarThemeKey;

    // ------------------------------------------------------------------ page colour on the bars (PageTintController)

    PageTintController pageTint;
    VeloGlass.Pane omniboxPillShape;

    /** True while the single bar (1.3.0 layout) is on screen: the menu button gets its accent disc. */
    boolean mergedBarLayout;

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
                        t.webState = live; // also used when the page's process is taken back while hidden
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
            thumbs.reloadStoredThumbs(true);
        }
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

    BrowserTab activeTab() {
        if (tabs.isEmpty()) {
            return null;
        }
        if (activeTabIndex < 0 || activeTabIndex >= tabs.size()) {
            activeTabIndex = Math.max(0, tabs.size() - 1);
        }
        return tabs.get(activeTabIndex);
    }

    void createNewTab(String initialUrl, boolean selectImmediately) {
        String target = TextUtils.isEmpty(initialUrl) ? UrlClassifier.NTP_URL : initialUrl;
        BrowserTab tab = new BrowserTab(null, target, "",
                VeloConfig.isDesktopDefault(this) || VeloSiteRules.isDesktopSite(this, target));
        tabs.add(tab);
        persistNormalTabs();
        if (selectImmediately) {
            switchToTab(tabs.size() - 1);
        } else {
            bars.refreshToolbarForActiveTab();
        }
    }

    void switchToTab(int index) {
        if (tabs.isEmpty()) {
            return;
        }
        pageTools.checkPageReaderSoon();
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
        if (realSwitch && !pip.isInPipCompat() && !pipWebViewScaled && !pipCropMode) {
            tabMotion.settlePageViews(); // an interrupted slipstream must not leave a page shifted or stretched
        }
        if (realSwitch && carouselCommitting) {
            // the carousel already carried the pages: only cover until the WebView draws (one motion)
            tabMotion.coverViewportWith(next);
        } else if (realSwitch && !suppressSwitchCrossfade) {
            tabMotion.coverViewportWith(next);
            int fromIdx = tabs.indexOf(leaving);
            slipDir = VeloMotionSpec.slipDirection(fromIdx < 0 ? target - 1 : fromIdx, target);
            tabMotion.slipOut(leaving, slipDir);
        } else if (next.webView == null && !next.isNtp()) {
            tabMotion.coverViewportWith(next); // its page was released, it has to load again
        } else {
            tabMotion.dropCover();
        }
        activeTabIndex = target;
        BrowserTab cur = tabs.get(activeTabIndex);
        cur.lastUsedSeq = ++tabAccessClock;
        if (leaving != null) {
            leaving.lastUsedMs = System.currentTimeMillis();
        }
        cur.lastUsedMs = System.currentTimeMillis();
        tabSleep.sleepIdleTabs();
        syncKeepScreenOn(); // a video playing in the tab left behind no longer holds the screen
        tabSleep.resumeWebViewTimersIfFrozen();

        for (int i = 0; i < viewportContainer.getChildCount(); i++) {
            View child = viewportContainer.getChildAt(i);
            if (child instanceof WebView) {
                WebView childWv = (WebView) child;
                childWv.setVisibility(View.GONE);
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
            tabMotion.uncoverViewportAfterFrame(null);
        } else {
            ntpView.setVisibility(View.GONE);
            WebView wv = webViews.ensureWebView(cur);
            if (wv.getParent() == null) {
                viewportContainer.addView(wv, new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            }
            wv.onResume();
            wv.setVisibility(View.VISIBLE);
            boolean freshPopup = cur.popupFresh;
            cur.popupFresh = false;
            if (!freshPopup && TextUtils.isEmpty(wv.getUrl())) {
                restoreTabContent(cur, wv);
            }
            tabMotion.uncoverViewportAfterFrame(wv);
        }
        showBars(realSwitch);
        if (!cur.isNtp()) {
            barsHider().pageSettled();
        }
        if (slipDir != 0) {
            tabMotion.slipIn(cur, slipDir);
        }
        if (realSwitch && !carouselCommitting) {
            tabMotion.playGleam();
        }
        tabSleep.hibernateExcessBackgroundTabs();
        tabSleep.checkMemorySoon();
        bars.refreshToolbarForActiveTab();
    }

    Bitmap slipGhostBitmap;

    // ------------------------------------------------------------------ auto-hiding bars (BarsAutoHider)

    private BarsAutoHider barsHider;

    BarsAutoHider barsHider() {
        if (barsHider == null) {
            barsHider = new BarsAutoHider(this, new BarsAutoHider.Host() {
                @Override
                public boolean autoHideAllowed() {
                    return VeloConfig.isAutoHideBars(VeloBrowserActivity.this) && !ytModeApplied
                            && activeCustomVideoView == null && !pip.isInPipCompat();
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
                public boolean hideFully() {
                    return VeloConfig.isHideBarsFully(VeloBrowserActivity.this);
                }

                @Override
                public boolean keepTopBar() {
                    return !hideFully() && VeloConfig.getToolbarLayout(VeloBrowserActivity.this) == VeloConfig.LAYOUT_SPLIT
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
                public View homeButton() {
                    return homeBtn;
                }

                @Override
                public void onBarsHidden(boolean hidden) {
                    island.setReadingIslandShown(hidden);
                }

                @Override
                public void liftPageBottom(boolean lift, long ms) {
                    BrowserTab cur = activeTab();
                    if (cur != null && cur.webView != null) {
                        cur.webView.evaluateJavascript(PageBottomFit.liftJs(lift, ms), null);
                    }
                }

                @Override
                public void fitPageBottom(int stripPx, int fullPx, int widePx, final Runnable done) {
                    BrowserTab cur = activeTab();
                    if (cur == null || cur.webView == null) {
                        return;
                    }
                    cur.webView.evaluateJavascript(PageBottomFit.js(stripPx, fullPx, widePx), done == null ? null
                            : new ValueCallback<String>() {
                                @Override
                                public void onReceiveValue(String result) {
                                    done.run();
                                }
                            });
                }
            });
        }
        return barsHider;
    }

    void onPageScrolledForBars(int y, int oldY) {
        barsHider().onPageScrolled(y, oldY);
    }

    void showBars(boolean animate) {
        barsHider().show(animate);
    }

    void resetBarsHidden() {
        barsHider().reset();
    }

    // ------------------------------------------------------------------ tab switch cover (no white flash)

    ImageView switchCover;
    private boolean suppressSwitchCrossfade = false;

    void closeTabAt(int index) {
        if (index < 0 || index >= tabs.size()) {
            return;
        }
        BrowserTab removed = tabs.remove(index);
        // 1.1.6: closing a tab on the left no longer moves you to another tab
        activeTabIndex = VeloMotionSpec.activeAfterClose(activeTabIndex, index, tabs.size());
        final ClosedTab closed = removed.isNtp() ? null : new ClosedTab(removed, index);
        tabSleep.rememberReadingPosition(removed); // 1.1.7: "Mở lại tab vừa đóng" continues where you were
        retireClosedWebView(removed);
        // 1.1.2: never recycle() a tab preview. Tab-switcher cards, the zoom ghost and transitions may
        // still hold it for a frame or two; drawing a recycled bitmap crashes the app. The GC frees it.
        removed.thumbnail = null;
        rememberClosedForHint(closed);
        thumbs.forgetStoredThumbs(); // 1.1.6: a closed page's preview does not stay on the device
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

    ClosedTab recentClosedTab() {
        if (lastClosedTab != null
                && android.os.SystemClock.elapsedRealtime() - lastClosedAtMs <= CLOSED_HINT_MS) {
            return lastClosedTab;
        }
        return null;
    }

    /** What "Hoàn tác" needs to bring a closed tab back (no WebView or page memory is kept). */
    static final class ClosedTab {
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

    void restoreClosedTab(ClosedTab c) {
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
            bars.refreshToolbarForActiveTab();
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

    void showUndoBar(String message, final Runnable undo) {
        showUndoBar(message, "Hoàn tác", undo);
    }

    void showUndoBar(String message, String actionLabel, final Runnable undo) {
        showUndoBar(message, actionLabel, undo, UndoBar.DEFAULT_MS);
    }

    void showUndoBar(String message, String actionLabel, final Runnable undo, long showMs) {
        undoBar().show(message, actionLabel, undo, showMs);
    }

    void hideUndoBar(boolean animate) {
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

    ToolbarSwipeController toolbarSwipe;

    // ------------------------------------------------------------------ 1.1.4 tab carousel

    /** Set while the carousel lands a swipe: the switch is covered but plays no animation of its own. */
    boolean carouselCommitting = false;

    // ------------------------------------------------------------------ 1.1.4 "+" button

    /** "+": just a new tab (1.2.9: no longer opens the address editor and keyboard on top of it). */
    void openNewTab() {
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
    boolean clipboardMayHoldLink() {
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
    String copiedLink() {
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

    // ------------------------------------------------------------------ 1.1.4 reading & 1.2.1 dynamic media island

    final Runnable islandSyncRunnable = new Runnable() {
        @Override
        public void run() {
            island.refreshIslandVisibility();
        }
    };

    final Runnable mediaIslandTick = new Runnable() {
        @Override
        public void run() {
            if (!activityResumed || readingIsland == null || readingIsland.getParent() == null
                    || !readingIsland.isMediaMode()) {
                return;
            }
            island.updateReadingIsland();
            rootStack.postDelayed(this, 1000L);
        }
    };

    /** Touch straight to the views, past the gesture handling in {@link #dispatchTouchEvent}. */
    boolean dispatchToViews(MotionEvent ev) {
        return super.dispatchTouchEvent(ev);
    }

    @Override
    public boolean dispatchTouchEvent(MotionEvent ev) {
        if (ev != null && (ev.getActionMasked() == MotionEvent.ACTION_MOVE
                || ev.getActionMasked() == MotionEvent.ACTION_UP)) {
            lastPageTouchMs = android.os.SystemClock.uptimeMillis();
        }
        if (ev != null && ev.getActionMasked() == MotionEvent.ACTION_DOWN) {
            lastTouchDownMs = android.os.SystemClock.uptimeMillis();
            wakeWaves();
            if (!pipResumeTasks.isEmpty()) {
                pip.cancelKeepPlayingAfterPip();
            }
            if (!pip.isInPipCompat()) {
                BrowserTab t0 = activeTab();
                if (t0 != null && t0.webView != null) {
                    FullscreenVideoLayer.cancelKeepPlayingAfterExit(t0.webView);
                }
            }
            if (mediaIslandDeck != null && mediaIslandDeck.getParent() == rootStack
                    && !isTouchOnView(mediaIslandDeck, ev) && !isTouchOnView(readingIsland, ev)) {
                island.dropMediaIslandDeck();
            }
        }
        if (ev != null) {
            barsHider().onTouch(ev.getActionMasked(), isTouchOnView(viewportContainer, ev)
                    && !isTouchOnView(topToolbar, ev) && !isTouchOnView(bottomNavToolbar, ev)); // 1.2.5: the page box never shrinks under a finger
        }
        if (ev != null && tabGestures.toolbarSwipe().onTouch(ev)) {
            return true;
        }
        return super.dispatchTouchEvent(ev);
    }

    private void wakeWaves() {
        if (barColors != null && barColors.waves != null) {
            barColors.waves.wake();
        }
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

    void closeAllTabs() {
        for (BrowserTab t : tabs) {
            destroyTabWebView(t);
        }
        tabs.clear();
        persistNormalTabs();
        thumbs.forgetStoredThumbs();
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
    void endCacheFirst(BrowserTab tab) {
        if (tab != null && tab.cacheFirst && tab.webView != null && !isIncognitoMode()) {
            tab.cacheFirst = false;
            tab.webView.getSettings().setCacheMode(WebSettings.LOAD_DEFAULT);
        }
    }

    /** The renderer was killed (memory) or crashed: rebuild this tab instead of letting the app die. */
    void onTabRendererGone(BrowserTab tab, WebView dead) {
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
        if (tab == activeTab() && !activityStopped) {
            switchToTab(activeTabIndex); // hidden: onStart() rebuilds it, loading now would only cost battery
        }
    }

    void destroyTabWebView(BrowserTab tab) {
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

    /** (1.1.7) "Midnight": the night closes in from the edges, then incognito opens out of it. */
    void openIncognitoWithEclipse() {
        openIncognitoWithEclipse(null);
    }

    /**
     * 1.2.8: every way into incognito (tab switcher, + menu, tab-button sheet, ⋮ menu, links opened
     * in incognito) plays the night. {@code initialUrl}: page to open there, or null.
     */
    void openIncognitoWithEclipse(String initialUrl) {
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
    boolean playFxOn = false;

    private final VeloPlayFx.Celebrator downloadCelebrator = new VeloPlayFx.Celebrator() {
        @Override
        public void onDownloadFinished(String name) {
            if (activityResumed && !isFinishing()) {
                VeloPlayFx.celebrate(rootStack, menuBtn);
            }
        }
    };

    private long switcherOpenSeq = 0;

    void showTabSwitcher() {
        if (tabSwitcherOverlay.getVisibility() == View.VISIBLE && tabSwitcherOverlay.getAlpha() == 1f) {
            return;
        }
        final BrowserTab cur = activeTab();
        final long seq = ++switcherOpenSeq;
        if (cur != null && !cur.isNtp() && Build.VERSION.SDK_INT >= 26 && !thumbs.overlayCoversPage()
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
            thumbs.captureThumbnailAsync(cur, false, open);
            rootStack.postDelayed(open, 60);
            return;
        }
        openTabSwitcherNow();
    }

    private void openTabSwitcherNow() {
        island.dropReadingIslandNow();
        refreshTabSwitcherCards();
        thumbs.reloadStoredThumbs(false);
        tabSwitcherOverlay.revealSelected();
        tabSwitcherOverlay.dealIn(); // 1.1.7 "Bộ bài": cards dealt in one after another
        // grid fades in and grows from 0.96 (220 ms, GPU layer)
        tabSwitcherOverlay.setPivotX(rootStack.getWidth() / 2f);
        tabSwitcherOverlay.setPivotY(rootStack.getHeight() / 2f);
        VeloMotion.show(tabSwitcherOverlay, VeloMotion.LARGE_MS, 0.96f, 0f, null);
    }

    void hideTabSwitcher() {
        tabSwitcherOverlay.resetSearch();
        VeloMotion.hide(tabSwitcherOverlay, VeloMotion.LARGE_MS, 0.96f, 0f, islandSyncRunnable);
    }

    /** The chosen card's preview zooms to fill the page area, then the real tab takes over. */
    void selectTabFromSwitcher(final int index) {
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

    void refreshTabSwitcherCards() {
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

    void closeCurrentOrReset() {
        closeTabAt(activeTabIndex);
        if (tabs.isEmpty()) {
            if (isIncognitoMode()) wipeIncognitoAndFinish();
            else createNewTab(UrlClassifier.NTP_URL, true);
        }
    }

    void openOmniboxEditor() {
        island.dropReadingIslandNow();
        showBars(false);
        BrowserTab cur = activeTab();
        omniboxOverlay.setLightTint(cur != null && !cur.isNtp() ? cur.pageTint : 0);
        omniboxOverlay.setMorphSource(capsuleFrame != null && capsuleFrame.isShown() ? capsuleFrame : null);
        omniboxOverlay.show(cur != null ? cur.url : "", cur != null ? cur.title : "");
    }

    // ------------------------------------------------------------------ 1.0.4 page tools

    VeloZapper zapper;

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
                        cb.onPage(new VeloGeminiSheet.Page(cur.title, url, BrowserPageTools.articleText(a), ytUrl));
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
                VeloBrowserActivity.this.pageTools.readPageAloud();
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

    /** Visible text of any page (no article found): capped, password fields never included. */
    static final String GEMINI_TEXT_JS = "(function(){try{var b=document.body;if(!b)return '';"
            + "var t=(b.innerText||'').replace(/[ \\t]+/g,' ').replace(/\\n{3,}/g,'\\n\\n');"
            + "return t.slice(0,60000);}catch(e){return '';}})()";

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) {
            wakeWaves();
        }
        if (hasFocus && activeCustomVideoView != null && !pip.isInPipCompat()) {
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

    boolean isHostAllowedCleartext(String urlOrHost) {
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

    void allowCleartextForHost(String urlOrHost) {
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

    static void notePreSignInUrl(BrowserTab tab, String nextUrl) {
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

    void handOverRefusedGoogleSignIn(WebView view, BrowserTab tab, String url) {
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
    boolean maybeHandleGoogleSignInRefusal(WebView view, BrowserTab tab, String url) {
        if (isIncognitoMode() || !VeloGoogleSyncManager.isSignInRejectedUrl(url)) {
            return false;
        }
        view.stopLoading();
        handOverRefusedGoogleSignIn(view, tab, url);
        return true;
    }

    void openUserTypedInput(String rawInput) {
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
            translate.resetTabTranslation(cur, false);
            if (cur.webView != null) {
                cur.webView.stopLoading();
                VeloVideoBridge.onMainFrameNavigation(cur.webView, "about:blank");
                cur.webView.loadUrl("about:blank");
                cur.webView.onPause();
                cur.webView.setVisibility(View.GONE);
                cur.bare = true; // the empty page behind the home page: not white when the next one opens
                cur.webView.setBackgroundColor(VeloTheme.bg(this, isIncognitoMode()));
            }
            tabMotion.dropCover();
            ntpView.refreshIfStale();
            ntpView.scrollTo(0, 0);
            showBars(false);
            ntpView.setVisibility(View.VISIBLE);
            persistNormalTabs();
            bars.refreshToolbarForActiveTab();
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
        tabMotion.dropCover();
        WebView wv = webViews.ensureWebView(cur);
        if (wv.getParent() == null) {
            viewportContainer.addView(wv, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        }
        wv.onResume();
        wv.setVisibility(View.VISIBLE);
        if (!cur.desktopMode && VeloSiteRules.isDesktopSite(this, cur.url)) {
            cur.desktopMode = true; // "Bản máy tính" remembered for this site (menu site card)
            pageScripts.applyDesktopUserAgent(cur);
        }
        if (BrowserTranslate.shouldResetTranslationOnNavigation(cur.translateTarget, cur.translateAuto, cur.translateDocUrl, cur.url)) {
            translate.resetTabTranslation(cur, false);
        }
        endCacheFirst(cur);
        VeloVideoBridge.onMainFrameNavigation(wv, cur.url);
        wv.loadUrl(cur.url);
        persistNormalTabs();
        bars.refreshToolbarForActiveTab();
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

    // ------------------------------------------------------------------ site permissions (1.2.4)

    static final int REQ_SITE_PERMISSION = 4103;
    String[] sitePermNeeded;
    boolean sitePermAnyOf;

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_SITE_PERMISSION && sitePermNeeded != null) {
            sitePerms.finishSitePermission(sitePerms.androidPermissionsHeld(sitePermNeeded, sitePermAnyOf));
        }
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
    final class BarsScrollBridge {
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

    long lastPageTouchMs = 0L;

    /**
     * 1.3.0: only the user's own scrolling (finger on the page, or its fling right after) moves the bars.
     * A page that moves by itself — translation swapping the text, images loading, scroll anchoring after a
     * resize — used to hide and show the bars in a loop (each change resized the page, which moved it again).
     */
    boolean scrollIsFromUser() {
        return barsHider().isFingerDown()
                || android.os.SystemClock.uptimeMillis() - lastPageTouchMs < USER_SCROLL_WINDOW_MS;
    }

    static final long USER_SCROLL_WINDOW_MS = 1500L;

    private void onInnerScrollForBars(int dy, int top) {
        barsHider().onInnerScroll(dy, top);
    }

    BrowserTab tabForWebView(WebView view) {
        for (BrowserTab t : tabs) {
            if (t.webView == view) {
                return t;
            }
        }
        return null;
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

    private PageDownloads pageDownloads;

    PageDownloads pageDownloads() {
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
    void confirmDownload(final WebView wv, final String url, final String ua, final String contentDisposition,
                                 final String mimeType, final long contentLength, final String referer) {
        if (TextUtils.isEmpty(url) || url.regionMatches(true, 0, "data:", 0, 5)
                || url.regionMatches(true, 0, "blob:", 0, 5) || isFinishing()) {
            enqueueStandardDownload(wv, url, ua, contentDisposition, mimeType, contentLength, referer);
            return;
        }
        String fileName = VeloFileDownloader.guessName(url, contentDisposition, mimeType);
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

    /** 1.2.9: how long after a tap on the video / play the page may not move to another site or open one. */
    static final long VIDEO_TAP_GUARD_MS = 10000L;

    void persistNormalTabs() {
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

    void launchVoiceSearch() {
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
            island.refreshDspUiControls();
        }
    }

    /** Playing counts as using the tab (its 30 idle minutes start at the pause) and keeps its renderer. */
    private void noteMediaChange(WebView webView) {
        BrowserTab t = tabForWebView(webView);
        if (t != null) {
            t.lastUsedMs = System.currentTimeMillis();
        }
        if (rootStack != null) {
            rootStack.removeCallbacks(rendererSync);
            rootStack.post(rendererSync); // after the media service got the same report
        }
    }

    private final Runnable rendererSync = new Runnable() {
        @Override
        public void run() {
            tabSleep.syncRendererPriority();
        }
    };

    @Override
    public void onAudioActiveChanged(WebView webView, boolean audiblePlaying) {
        noteMediaChange(webView);
        if (rootStack != null) {
            rootStack.post(islandSyncRunnable);
        }
    }

    /**
     * Android 11+ insets controller, or null. Window.getInsetsController() throws before the window has
     * its decor view (onCreate builds the bars before setContentView).
     */
    static android.view.WindowInsetsController insetsController(Window w) {
        if (Build.VERSION.SDK_INT < 30 || w == null || w.peekDecorView() == null) {
            return null;
        }
        try {
            return w.getInsetsController();
        } catch (RuntimeException e) {
            return null;
        }
    }

    void applyFullscreenVideoSystemBars() {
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
        noteMediaChange(webView);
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
                if (pipCropMode) {
                    // 1.4.1: the page box had a fixed height (auto-hiding bars) and filled half of the PiP window
                    barsHider().reset();
                }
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
            if (!pip.isInPipCompat()) {
                pip.reapplyFullscreenVideoChrome();
            }
        } else if (!pip.isInPipCompat()) {
            showBars(false);
            if (pageReader != null && pageReader.isActive()) {
                pageReader.syncBottomClearance();
            }
        }
        lastUiNightMode = newConfig.uiMode & Configuration.UI_MODE_NIGHT_MASK;
        // "Theo hệ thống" theme: follow the system dark-mode switch without restarting the activity.
        if (oldNight != lastUiNightMode && activeCustomVideoView == null && !pip.isInPipCompat()) {
            getWindow().setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(VeloTheme.bg(this, isIncognitoMode())));
            barColors.applyThemeColorsToBars();
            for (BrowserTab t : tabs) {
                if (t.webView != null) {
                    if (t.bare) {
                        t.webView.setBackgroundColor(VeloTheme.bg(this, isIncognitoMode()));
                    }
                    pageScripts.applyWebDarkSettings(t.webView, t.url);
                    if (!t.isNtp()) {
                        pageScripts.applyWebDarkCss(t.webView, t.url);
                    }
                }
            }
        }
    }

    @Override
    public boolean isPipCropMode() {
        return pipCropMode;
    }

    @Override
    protected void onUserLeaveHint() {
        pip.capturePipLayoutWidth();
        super.onUserLeaveHint();
        BrowserTab cur = activeTab();
        if (activeCustomVideoView != null) {
            if (fullscreenVideoContainer != null) {
                fullscreenVideoContainer.noteLeaving();
            }
            pipSessionFromFullscreen = true;
            pipIsolationMode = true;
        } else if (!pip.isInPipCompat() && cur != null && cur.webView != null
                && VeloVideoBridge.isVideoAvailable(cur.webView) && VeloVideoBridge.isVideoPlaying(cur.webView)) {
            pip.beginPipCrop(cur.webView);
        }
        if (!VeloVideoBridge.onUserLeaveHint(this, cur != null ? cur.webView : null, activeCustomVideoView)) {
            if (!pip.isInPipCompat()) {
                pipSessionFromFullscreen = false;
                if (pipCropMode) {
                    pip.endPipPresentation();
                }
            }
        } else {
            pipGuardsMayBeArmed = true;
            if (pipCropMode) {
                pipSessionFromFullscreen = true;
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
            pip.cancelKeepPlayingAfterPip();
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
            island.dropReadingIslandNow();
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
                        if (activeCustomVideoView == null && pip.isInPipCompat()) {
                            setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED);
                        }
                    }
                }, 350L);
            }
            // The activity is stopped while in PiP: make sure no earlier onPause/onStop path left
            // the WebView paused or its timers frozen, or the video stutters on the home screen.
            tabSleep.resumeWebViewTimersIfFrozen();
            if (cur != null && cur.webView != null) {
                cur.webView.onResume();
                // Android 12+ auto-enter can reach PiP without our onUserLeaveHint path.
                if (activeCustomVideoView == null && !pipIsolationMode) {
                    pip.beginPipCrop(cur.webView);
                }
            }
        }
        if (!isInPictureInPictureMode) {
            // 1.2.0: give the WebView its normal layout back before the bars, insets and page scroll
            // are restored (it was still pinned to the PiP size / scale while they were computed).
            pip.endPipPresentation();
        }
        fullscreenVideoContainer.setPipMode(isInPictureInPictureMode);
        VeloDnsVpnService.notifyPipModeChanged(this, isInPictureInPictureMode);
        VeloVideoBridge.onPipModeChanged(this, cur != null ? cur.webView : null,
                activeCustomVideoView, isInPictureInPictureMode);
        if (isInPictureInPictureMode) {
            pip.applyPipWebViewScaling();
        } else if (activeCustomVideoView != null) {
            pip.reapplyFullscreenVideoChrome();
        }
        if (resumeAfterPip) {
            pip.keepPlayingAfterPip(cur.webView);
        }
    }

    boolean releaseOrientationInPip;

    /**
     * 1.2.0: the video was playing in the PiP window; the page often pauses it while the window opens
     * back up. Play it again a few times over the first seconds (top page, site iframes and the
     * fullscreen player alike), unless the user pauses it in the meantime.
     */
    long lastTouchDownMs;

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
            findUi.closeFindInPage();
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

    @Override
    protected void onStart() {
        activityStopped = false;
        super.onStart();
        for (BrowserTab t : tabs) {
            if (t.webView != null) {
                t.webState = null; // the page is alive: the copy saved when Velo was hidden is out of date
            }
        }
        BrowserTab cur = tabs.isEmpty() ? null : activeTab();
        if (cur != null && cur.webView == null && !cur.isNtp()) {
            switchToTab(activeTabIndex); // Android took this page's memory back while Velo was hidden
        }
        tabSleep.resumeWebViewTimersIfFrozen();
    }

    @Override
    protected void onPause() {
        activityResumed = false;
        VeloPlayFx.clearCelebrator(downloadCelebrator);
        pip.capturePipLayoutWidth();
        tabGestures.endBarGestures();
        // 1.1.5: keep the tab grid fresh after a trip to the background (the copy is also saved to disk).
        thumbs.captureThumbnailAsync(activeTab(), false);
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
            } else if (!pip.isInPipCompat() && cur != null && cur.webView != null
                    && !VeloVideoBridge.shouldKeepWebViewAwake(this, cur.webView)) {
                cur.webView.onPause();
            }
            return;
        }
        if (!pipSessionFromFullscreen && !pip.isInPipCompat()) {
            if (cur != null && cur.webView != null && !VeloVideoBridge.shouldKeepWebViewAwake(this, cur.webView)) {
                cur.webView.onPause();
            }
        }
    }

    @Override
    protected void onStop() {
        activityStopped = true;
        pip.cancelKeepPlayingAfterPip();
        if (rootStack != null) {
            rootStack.removeCallbacks(mediaIslandTick);
        }
        super.onStop();
        // 1.2.1 Bug 1 & Bug 3: PiP closed with X transitions straight from mode-change(false) to onStop;
        // disarm the JS guard and stop playback cleanly so no phantom sound keeps playing in the background.
        if (!isChangingConfigurations() && !pip.isInPipCompat()) {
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
        boolean inPip = pipSessionFromFullscreen || pip.isInPipCompat();
        boolean hasFs = activeCustomVideoView != null
                && (fullscreenVideoContainer == null || fullscreenVideoContainer.wasPlayingForPip());
        boolean bgAudio = tabSleep.anyTabKeepingMediaAwake();
        if (!isChangingConfigurations()) {
            if (BrowserTabSleep.shouldFreezeWebViewTimersOnBackground(inPip, hasFs, bgAudio)) {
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
                tabSleep.rememberReadingPosition(front);
            }
            tabSleep.sleepIdleTabs();
            tabSleep.syncRendererPriority();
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
        if (pageTint != null && activeCustomVideoView == null && !pip.isInPipCompat()) {
            pageTint.reapply(); // "Màu thanh theo trang" / page darkening may have changed in Settings
        }
        if (!VeloConfig.isAutoHideBars(this) && activeCustomVideoView == null && !pip.isInPipCompat()) {
            showBars(false);
        }
        if (VeloActionLight.enabled(this) != appliedPhoton && loadProgressBar != null) {
            barColors.applyThemeColorsToBars(); // action light switched in Settings: progress bar, NTP, switcher follow
        }
        if (!isIncognitoMode()
                && (VeloConfig.getThemeMode(this) != createdThemeMode || VeloConfig.isLiquidLook(this) != createdLiquid)
                && activeCustomVideoView == null && !pip.isInPipCompat()) {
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
        if (!pip.isInPipCompat()) {
            pip.endPipPresentation();
            if (!isIncognitoMode() && activeCustomVideoView == null) {
                VeloUpdateManager.autoCheckForUpdates(this);
            }
        } else {
            pipGuardsMayBeArmed = true;
            pip.applyPipWebViewScaling();
        }
        tabSleep.resumeWebViewTimersIfFrozen();
        BrowserTab cur = activeTab();
        if (cur != null && cur.webView != null && !cur.isNtp()) {
            cur.webView.onResume();
        }
        if (!pip.isInPipCompat()) {
            disarmPipGuardsInWebViews();
        }
        if (!pip.isInPipCompat() && activeCustomVideoView == null) {
            if (releaseOrientationInPip) {
                releaseOrientationInPip = false;
                setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED);
            }
            restoreBrowserBars();
            if (barsHider().isHidden()) {
                showBars(false); // 1.3.0: back from another app with the bars auto-hidden: show them, no empty strip
            }
            island.refreshIslandVisibility();
        } else if (activeCustomVideoView != null && !pip.isInPipCompat()) {
            // 1.2.0: PiP closed with X (or Home) and the app opened again: still in the player
            fullscreenVideoContainer.setPipMode(false);
            pip.reapplyFullscreenVideoChrome();
        }
    }

    boolean pipGuardsMayBeArmed = false;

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
    void restoreBrowserBars() {
        // Drop the fullscreen-video system-UI flags first: insets computed while they are still set
        // would pad the toolbars for system bars the window no longer draws under.
        barColors.updateSystemBars();
        // 1.2.0: PiP painted the page area black; without this it stayed black behind short / loading pages
        viewportContainer.setBackground(null);
        mainBarsColumn.setVisibility(View.VISIBLE);
        topToolbar.setVisibility(View.VISIBLE);
        toolbarBottomDivider.setVisibility(View.VISIBLE);
        bars.applyToolbarPlacement();
        boolean bottom = VeloConfig.isBottomToolbar(this);
        boolean showBottom = bottom || ytModeApplied;
        if (bottomNavToolbar != null) bottomNavToolbar.setVisibility(showBottom ? View.VISIBLE : View.GONE);
        if (bottomToolbarTopDivider != null) bottomToolbarTopDivider.setVisibility(showBottom ? View.VISIBLE : View.GONE);
        if (!barColors.barThemeKey().equals(appliedBarThemeKey)) {
            barColors.applyThemeColorsToBars();
        } else {
            // 1.3.0: every return to the app used to restyle all bars and rebuild the whole New Tab page
            // (a visible hitch when coming back from another app / the notification shade)
            barColors.pageTint().reapply();
            if (ntpView != null) {
                ntpView.refreshIfStale();
            }
            bars.refreshToolbarForActiveTab();
        }
        rootStack.requestApplyInsets();
        rootStack.post(new Runnable() {
            @Override
            public void run() {
                rootStack.requestApplyInsets();
            }
        });
        island.refreshIslandVisibility(); // 1.3.8: back from video: the handle (or the island) of hidden bars returns
    }

    @Override
    protected void onDestroy() {
        VeloAssistantActivity.detachBrowser(assistantBridge);
        tabSleep.stopIdleChecks();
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

    int dp(float v) {
        return VeloTheme.dp(this, v);
    }
}
