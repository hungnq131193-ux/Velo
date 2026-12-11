package com.netease.cloudmusic;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.DownloadManager;
import android.content.ActivityNotFoundException;
import android.content.BroadcastReceiver;
import android.content.ContentValues;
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
import android.os.Environment;
import android.os.Message;
import android.provider.MediaStore;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.util.Base64;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.VelocityTracker;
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
import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Pure native Android browser shell (`com.netease.cloudmusic`).
 * Material 3 top toolbar & overflow menu, multi-tab with live thumbnails,
 * Velo Shields adblocker, Secure DNS DoH, and True Video-Only Picture-in-Picture.
 */
public class VeloBrowserActivity extends Activity implements VeloVideoBridge.VideoUiCallback, VeloSheets.BrowserActions,
        VeloMediaFx.Host, VeloOfflinePages.Opener {

    private static final String TAG = "VeloBrowser";
    public static final String EXTRA_INITIAL_URL = "velo_initial_url";
    public static final String ACTION_ENTER_PIP = "com.netease.cloudmusic.action.ENTER_PIP";

    private static final int REQ_VOICE_SEARCH = 4101;
    private static final int REQ_FILE_CHOOSER = 4102;
    private static final int MAX_LIVE_WEBVIEWS_DEFAULT = 4;
    /** Phones with a large app heap keep more background tabs alive (fewer reloads on tab switch). */
    private int maxLiveWebViews() {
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

    private static final String DESKTOP_UA =
            "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/134.0.0.0 Safari/537.36";

    private final java.util.Set<String> httpAllowedHosts =
            java.util.Collections.newSetFromMap(new ConcurrentHashMap<String, Boolean>());

    protected static final class BrowserTab {
        final String id;
        volatile String url;
        volatile String title;
        boolean desktopMode;
        boolean loading;
        volatile String pendingHttpUpgradeHost;
        WebView webView;
        String defaultMobileUa;
        boolean xhrShimAtStart;
        Bitmap thumbnail;
        /** Incremented when the (reused) thumbnail bitmap gets new pixels. */
        long thumbVersion;
        long thumbTimeMs;
        boolean thumbScrollDirty;
        long lastUsedSeq;
        String earlyCosmeticUrl;
        /** Target language while the page is shown translated (null = original). */
        String translateTarget;
        String translateSource;
        VeloTranslator.Bridge translator;
        /** YouTube page theme reported by the page (true = dark). */
        boolean ytDark;
        /** Scroll position to restore once the page has loaded (undo of a closed tab). */
        int pendingScrollY;
        /** Back/forward history saved when the tab's WebView was released (hibernate, process death). */
        Bundle webState;
        /** The next load may come from the HTTP cache without revalidation (restore, not a fresh visit). */
        boolean cacheFirst;

        BrowserTab(String id, String url, String title, boolean desktopMode) {
            this.id = id != null && !id.isEmpty() ? id : UUID.randomUUID().toString();
            this.url = url != null && !url.isEmpty() ? url : UrlClassifier.NTP_URL;
            this.title = title != null ? title : "";
            this.desktopMode = desktopMode;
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
    private LinearLayout mainBarsColumn;
    private LinearLayout topToolbar;
    private LinearLayout omniboxPill;
    private ImageView homeBtn;
    private ImageView siteInfoBtn;
    private TextView omniboxText;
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
    private boolean activityResumed = false;

    private LinearLayout findBar;
    private LinearLayout translateBar;
    private TextView translateBarText;
    private FrameLayout ytStatusSpacer;
    private ImageView ytSearchBtn;
    private boolean ytModeApplied = false;
    private EditText findInput;
    private TextView findCountTv;

    private FrameLayout viewportContainer;
    private PullToRefreshLayout swipeRefreshLayout;
    private NewTabPageView ntpView;
    private FrameLayout fullscreenVideoContainer;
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
        storage = new BrowserStorage(getFilesDir());
        VeloMediaFx.attachHost(this, this);

        // Window background = Velo background, so a cold start or theme switch never flashes white.
        getWindow().setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(VeloTheme.bg(this, isIncognitoMode())));
        buildBrowserBars();
        setContentView(rootStack);
        VeloMotion.consumeThemeFade(this);
        omniboxOverlay.preload();
        applyToolbarPlacement();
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
        } else {
            VeloHomeShortcut.applyTaskIcon(this);
        }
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
        omniboxPill.setPadding(dp(4), 0, dp(2), 0);

        siteInfoBtn = new ImageView(this);
        int sip = dp(7);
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
        omniboxPill.addView(siteInfoBtn, new LinearLayout.LayoutParams(dp(30), dp(30)));

        omniboxText = VeloTheme.text(this, "Tìm kiếm hoặc nhập địa chỉ web", 14.5f,
                VeloTheme.textSecondary(this, inc), false);
        omniboxText.setTag("velo_omnibox_text");
        omniboxText.setSingleLine(true);
        omniboxText.setEllipsize(TextUtils.TruncateAt.END);
        omniboxText.setPadding(dp(2), 0, dp(4), 0);
        omniboxText.setGravity(Gravity.CENTER);
        omniboxText.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openOmniboxEditor();
            }
        });
        omniboxPill.addView(omniboxText, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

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

        LinearLayout.LayoutParams pillLp = new LinearLayout.LayoutParams(0, dp(44), 1f);
        pillLp.leftMargin = dp(2);
        pillLp.rightMargin = dp(4);
        topToolbar.addView(omniboxPill, pillLp);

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
        topToolbar.addView(tabCounterBtn, new LinearLayout.LayoutParams(dp(44), dp(44)));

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
        fullscreenVideoContainer = VeloVideoBridge.createFullscreenVideoContainer(
                this, new VeloVideoBridge.FullscreenWebViewProvider() {
                    @Override
                    public WebView getActiveWebView() {
                        BrowserTab cur = activeTab();
                        return cur != null ? cur.webView : null;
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
                    Intent i = new Intent(VeloBrowserActivity.this, VeloIncognitoActivity.class);
                    startActivity(i);
                } else if (!targetIncognito && isIncognitoMode()) {
                    Intent i = new Intent(VeloBrowserActivity.this, VeloBrowserActivity.class);
                    i.addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT);
                    startActivity(i);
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

        ImageView prevBtn = new ImageView(this);
        prevBtn.setImageDrawable(VeloIcons.stroke(this, VeloIcons.CHEVRON_UP, 18, VeloTheme.textPrimary(this, inc)));
        int p = dp(8);
        prevBtn.setPadding(p, p, p, p);
        prevBtn.setContentDescription("Kết quả trước");
        prevBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                BrowserTab cur = activeTab();
                if (cur != null && cur.webView != null) cur.webView.findNext(false);
            }
        });
        findBar.addView(prevBtn, new LinearLayout.LayoutParams(dp(36), dp(36)));

        ImageView nextBtn = new ImageView(this);
        nextBtn.setImageDrawable(VeloIcons.stroke(this, VeloIcons.CHEVRON_DOWN, 18, VeloTheme.textPrimary(this, inc)));
        nextBtn.setPadding(p, p, p, p);
        nextBtn.setContentDescription("Kết quả tiếp theo");
        nextBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                BrowserTab cur = activeTab();
                if (cur != null && cur.webView != null) cur.webView.findNext(true);
            }
        });
        findBar.addView(nextBtn, new LinearLayout.LayoutParams(dp(36), dp(36)));

        ImageView closeFind = new ImageView(this);
        closeFind.setImageDrawable(VeloIcons.stroke(this, VeloIcons.CLOSE, 18, VeloTheme.textPrimary(this, inc)));
        closeFind.setPadding(p, p, p, p);
        closeFind.setContentDescription("Đóng tìm trong trang");
        closeFind.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                closeFindInPage();
            }
        });
        findBar.addView(closeFind, new LinearLayout.LayoutParams(dp(36), dp(36)));
    }

    private void applyThemeColorsToBars() {
        boolean inc = isIncognitoMode();
        boolean dark = VeloTheme.isDark(this, inc);
        updateSystemBars();

        int pri = VeloTheme.textPrimary(this, inc);
        int sec = VeloTheme.textSecondary(this, inc);
        int acc = VeloTheme.accent(this, inc);

        rootStack.setBackgroundColor(VeloTheme.bg(this, inc));
        topToolbar.setBackgroundColor(VeloTheme.toolbarBg(this, inc));
        toolbarBottomDivider.setBackgroundColor(VeloTheme.divider(this, inc));
        if (bottomNavToolbar != null) {
            bottomNavToolbar.setBackgroundColor(VeloTheme.toolbarBg(this, inc));
        }
        if (bottomToolbarTopDivider != null) {
            bottomToolbarTopDivider.setBackgroundColor(VeloTheme.divider(this, inc));
        }
        // compact capsule: soft fill + hairline edge, full radius
        android.graphics.drawable.GradientDrawable pillShape = new android.graphics.drawable.GradientDrawable();
        pillShape.setColor(VeloTheme.omniboxBg(this, inc));
        pillShape.setCornerRadius(dp(20));
        pillShape.setStroke(Math.max(1, dp(0.8f)), dark ? 0x1FFFFFFF : 0x14000000);
        omniboxPill.setBackground(new android.graphics.drawable.RippleDrawable(
                android.content.res.ColorStateList.valueOf(dark ? 0x22FFFFFF : 0x14000000), pillShape, null));
        int hairline = (VeloTheme.divider(this, inc) & 0x00FFFFFF) | 0x99000000;
        toolbarBottomDivider.setBackgroundColor(hairline);
        if (bottomToolbarTopDivider != null) {
            bottomToolbarTopDivider.setBackgroundColor(hairline);
        }
        siteInfoBtn.setBackground(VeloTheme.ripple(this, Color.TRANSPARENT, 16f, dark));
        pillReloadBtn.setBackground(VeloTheme.ripple(this, Color.TRANSPARENT, 17f, dark));

        if (navBackBtn != null) {
            navBackBtn.setImageDrawable(VeloIcons.stroke(this, VeloIcons.BACK, 20, pri));
            navBackBtn.setBackground(VeloTheme.ripple(this, Color.TRANSPARENT, 20f, dark));
        }
        if (navForwardBtn != null) {
            navForwardBtn.setImageDrawable(VeloIcons.stroke(this, VeloIcons.FORWARD, 20, pri));
            navForwardBtn.setBackground(VeloTheme.ripple(this, Color.TRANSPARENT, 20f, dark));
        }
        homeBtn.setImageDrawable(VeloIcons.stroke(this, VeloIcons.HOME, 20, pri));
        homeBtn.setBackground(VeloTheme.ripple(this, Color.TRANSPARENT, 20f, dark));

        menuBtn.setImageDrawable(VeloIcons.stroke(this, VeloIcons.MORE_VERT, 20, pri));
        menuBtn.setBackground(VeloTheme.ripple(this, Color.TRANSPARENT, 20f, dark));

        tabCounterBox.setTextColor(pri);
        tabCounterBox.setBackground(VeloTheme.rounded(this, Color.TRANSPARENT, 6f,
                Math.max(2, dp(1.7f)), pri));
        tabCounterBtn.setBackground(VeloTheme.ripple(this, Color.TRANSPARENT, 20f, dark));

        videoChipBtn.setImageDrawable(VeloIcons.chipLayer(this, VeloIcons.VIDEO, 30, 6,
                acc, VeloTheme.accentSoft(this, inc)));

        loadProgressBar.setProgressDrawable(buildProgressDrawable(acc, dark));

        findBar.setBackgroundColor(VeloTheme.surface(this, inc));
        styleTranslateBar();
        ytSearchBtn.setImageDrawable(VeloIcons.stroke(this, VeloIcons.SEARCH, 20, pri));
        ytSearchBtn.setBackground(VeloTheme.ripple(this, Color.TRANSPARENT, 20f, dark));
        findInput.setTextColor(pri);
        findInput.setHintTextColor(sec);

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
        }
        refreshToolbarForActiveTab();
    }

    /** Rounded accent gradient progress line on a transparent track. */
    private android.graphics.drawable.Drawable buildProgressDrawable(int accent, boolean dark) {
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
     * One combined bar: Back | address pill | Home | Tabs | Menu. The pill is shorter (it shares the row
     * with four buttons) and never narrower than 120 dp; Forward stays in the menu.
     */
    private void addMergedBarItems(LinearLayout bar) {
        bar.addView(navBackBtn, new LinearLayout.LayoutParams(dp(40), dp(40)));
        LinearLayout.LayoutParams pillLp = new LinearLayout.LayoutParams(0, dp(38), 1f);
        pillLp.leftMargin = dp(2);
        pillLp.rightMargin = dp(2);
        omniboxPill.setMinimumWidth(dp(120));
        bar.addView(omniboxPill, pillLp);
        bar.addView(homeBtn, new LinearLayout.LayoutParams(dp(40), dp(40)));
        bar.addView(tabCounterBtn, new LinearLayout.LayoutParams(dp(40), dp(40)));
        bar.addView(menuBtn, new LinearLayout.LayoutParams(dp(34), dp(40)));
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
        int target = (bottom ? 1 : 0) | (yt ? 2 : 0) | (merged ? 4 : 0);
        if (appliedToolbarBottomState == target) {
            return;
        }
        appliedToolbarBottomState = target;
        ytModeApplied = yt;
        resetBarsHidden();

        detachFromParent(homeBtn);
        detachFromParent(omniboxPill);
        detachFromParent(tabCounterBtn);
        detachFromParent(menuBtn);
        detachFromParent(navBackBtn);
        detachFromParent(navForwardBtn);
        detachFromParent(ytSearchBtn);
        topToolbar.removeAllViews();
        bottomNavToolbar.removeAllViews();

        if (yt) {
            // YouTube app mode: no address bar; every browser action stays one tap away at the bottom.
            LinearLayout.LayoutParams slotLp = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            View[] order = {navBackBtn, navForwardBtn, homeBtn, ytSearchBtn, tabCounterBtn, menuBtn};
            for (View b : order) {
                bottomNavToolbar.addView(wrapBottomSlot(b, dp(44), dp(44)), new LinearLayout.LayoutParams(slotLp));
            }
        } else if (merged) {
            // One bar at the bottom: Home | address pill | Tabs | Menu (status bar gets a plain spacer)
            addMergedBarItems(bottomNavToolbar);
        } else if (bottom) {
            // Top bar: clean full-width URL / search address pill ONLY
            LinearLayout.LayoutParams pillLp = new LinearLayout.LayoutParams(0, dp(40), 1f);
            pillLp.leftMargin = dp(10);
            pillLp.rightMargin = dp(10);
            topToolbar.addView(omniboxPill, pillLp);

            // Bottom navigation bar: Back | Forward | Home | Tabs | Menu
            LinearLayout.LayoutParams slotLp = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            bottomNavToolbar.addView(wrapBottomSlot(navBackBtn, dp(42), dp(42)),
                    new LinearLayout.LayoutParams(slotLp));
            bottomNavToolbar.addView(wrapBottomSlot(navForwardBtn, dp(42), dp(42)),
                    new LinearLayout.LayoutParams(slotLp));
            bottomNavToolbar.addView(wrapBottomSlot(homeBtn, dp(42), dp(42)),
                    new LinearLayout.LayoutParams(slotLp));
            bottomNavToolbar.addView(wrapBottomSlot(tabCounterBtn, dp(42), dp(42)),
                    new LinearLayout.LayoutParams(slotLp));
            bottomNavToolbar.addView(wrapBottomSlot(menuBtn, dp(42), dp(42)),
                    new LinearLayout.LayoutParams(slotLp));
        } else {
            // Classic unified top toolbar: Home | Address Pill | Tabs | Menu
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
                mainBarsColumn.addView(loadProgressBar, new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, dp(2)));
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
        refreshToolbarForActiveTab();
    }

    private void updateSystemBars() {
        boolean inc = isIncognitoMode();
        boolean dark = VeloTheme.isDark(this, inc);
        boolean bottomBar = VeloConfig.isBottomToolbar(this);
        Window w = getWindow();
        w.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS);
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
        // Top address bar is always at the top, so status bar always matches barColor!
        if (ytStatusSpacer != null) {
            ytStatusSpacer.setBackgroundColor(barColor); // single bottom bar: the spacer under the status bar
        }
        w.setStatusBarColor(barColor);
        w.setNavigationBarColor(bottomBar ? barColor : pageBg);
        // Rebuild the flags from scratch: leaving fullscreen video must also drop the
        // HIDE_NAVIGATION / FULLSCREEN / IMMERSIVE flags, not just toggle the light-bar bits.
        w.getDecorView().setSystemUiVisibility(computeBrowserSystemUiFlags(dark, Build.VERSION.SDK_INT));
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
        if (!isIncognitoMode()) {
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
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        if (intent != null && ACTION_ENTER_PIP.equals(intent.getAction())) {
            BrowserTab cur = activeTab();
            VeloVideoBridge.enterVideoOnlyPip(this, cur != null ? cur.webView : null, activeCustomVideoView, false);
            return;
        }
        String incoming = extractIntentUrl(intent);
        if (!TextUtils.isEmpty(incoming)) {
            if (incoming.startsWith("velo://shields") || incoming.startsWith("velo://dns")) {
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
        BrowserTab tab = new BrowserTab(null, target, "", VeloConfig.isDesktopDefault(this));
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
        if (swipeRefreshLayout != null) {
            swipeRefreshLayout.setRefreshing(false);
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
        if (realSwitch && !suppressSwitchCrossfade) {
            coverViewportWith(next);
            int fromIdx = tabs.indexOf(leaving);
            slipDir = VeloMotionSpec.slipDirection(fromIdx < 0 ? target - 1 : fromIdx, target);
            slipOut(leaving, slipDir);
        }
        activeTabIndex = target;
        BrowserTab cur = tabs.get(activeTabIndex);
        cur.lastUsedSeq = ++tabAccessClock;
        resumeWebViewTimersIfFrozen();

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
            if (TextUtils.isEmpty(wv.getUrl())) {
                restoreTabContent(cur, wv);
            }
            uncoverViewportAfterFrame(wv);
        }
        showBars(realSwitch);
        if (slipDir != 0) {
            slipIn(cur, slipDir);
        }
        if (realSwitch) {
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

    // ------------------------------------------------------------------ auto-hiding bars

    private boolean barsHidden = false;
    private boolean barsAnimating = false;
    private int barsScrollAccum = 0;
    private long barsIgnoreScrollUntil = 0L;
    private int barsTopH = 0;
    private int barsBotH = 0;
    private boolean barsBottomHidden = false;

    /**
     * Reading down hides the address bar (and the bottom bar); a swipe back up shows them. The page and
     * the bars move together by translation; the layout changes once, at the end of a hide or the start
     * of a show, so the WebView is resized once per toggle and its content never jumps.
     */
    private void onPageScrolledForBars(int y, int oldY) {
        if (!VeloConfig.isAutoHideBars(this) || ytModeApplied || activeCustomVideoView != null
                || isInPipCompat() || barsAnimating) {
            return;
        }
        long now = android.os.SystemClock.uptimeMillis();
        if (now < barsIgnoreScrollUntil) {
            barsScrollAccum = 0;
            return;
        }
        int dy = y - oldY;
        if (dy == 0) {
            return;
        }
        if ((dy > 0) != (barsScrollAccum > 0)) {
            barsScrollAccum = 0;
        }
        barsScrollAccum += dy;
        int threshold = dp(28);
        if (y <= dp(8)) {
            showBars(true); // back at the top of the page
        } else if (!barsHidden && barsScrollAccum > threshold && y > dp(64)) {
            hideBars();
        } else if (barsHidden && barsScrollAccum < -threshold) {
            showBars(true);
        }
    }

    /** Views below the address bar in the column (divider, progress, find bar, page…) move with it. */
    private List<View> viewsBelowTopBar() {
        List<View> out = new ArrayList<View>();
        int idx = mainBarsColumn.indexOfChild(topToolbar);
        if (idx < 0) {
            return out;
        }
        for (int i = idx + 1; i < mainBarsColumn.getChildCount(); i++) {
            View c = mainBarsColumn.getChildAt(i);
            if (c != bottomNavToolbar && c != bottomToolbarTopDivider) {
                out.add(c);
            }
        }
        return out;
    }

    private boolean bottomBarInUse() {
        return bottomNavToolbar != null && bottomNavToolbar.getVisibility() == View.VISIBLE
                && bottomNavToolbar.getParent() == mainBarsColumn;
    }

    /** The address bar is the top bar only when it really sits in the column with content in it. */
    private boolean topBarInUse() {
        return topToolbar.getParent() == mainBarsColumn && topToolbar.getChildCount() > 0
                && topToolbar.getVisibility() == View.VISIBLE;
    }

    private boolean barsTopHidden = false;

    private void hideBars() {
        if (barsHidden || mainBarsColumn == null) {
            return;
        }
        final boolean top = topBarInUse() && topToolbar.getHeight() > 0;
        final boolean bottom = bottomBarInUse() && bottomNavToolbar.getHeight() > 0;
        if (!top && !bottom) {
            return;
        }
        BrowserTab cur = activeTab();
        if (cur == null || cur.isNtp() || cur.webView == null
                || (findBar != null && findBar.getVisibility() == View.VISIBLE)
                || (omniboxOverlay != null && omniboxOverlay.getVisibility() == View.VISIBLE)) {
            return;
        }
        barsHidden = true;
        barsScrollAccum = 0;
        final int topH = top ? topToolbar.getHeight() - topToolbar.getPaddingTop() : 0;
        final int botH = bottom ? bottomNavToolbar.getHeight() - bottomNavToolbar.getPaddingBottom() : 0;
        final List<View> below = top ? viewsBelowTopBar() : new ArrayList<View>();
        barsTopH = topH;
        barsBotH = botH;
        barsTopHidden = top;
        barsBottomHidden = bottom;
        final long d = VeloMotion.duration(this, VeloMotion.SMALL_MS, true);
        final Runnable collapse = new Runnable() {
            @Override
            public void run() {
                barsAnimating = false;
                if (!barsHidden) {
                    return;
                }
                barsIgnoreScrollUntil = android.os.SystemClock.uptimeMillis() + 250;
                if (top) {
                    setBarContentVisible(topToolbar, false);
                    setFixedHeight(topToolbar, topToolbar.getPaddingTop());
                }
                if (bottom) {
                    setBarContentVisible(bottomNavToolbar, false);
                    setFixedHeight(bottomNavToolbar, bottomNavToolbar.getPaddingBottom());
                    bottomToolbarTopDivider.setVisibility(View.GONE);
                    bottomNavToolbar.setTranslationY(0f);
                }
                for (View v : below) {
                    v.setTranslationY(0f);
                }
            }
        };
        if (d <= 0) {
            collapse.run();
            return;
        }
        barsAnimating = true;
        android.view.animation.Interpolator curve = VeloMotion.EMPHASIZED;
        if (top) {
            for (int i = 0; i < topToolbar.getChildCount(); i++) {
                VeloMotion.animate(topToolbar.getChildAt(i), d, curve, false).alpha(0f).start();
            }
        }
        for (View v : below) {
            VeloMotion.animate(v, d, curve, false).translationY(-topH).start();
        }
        if (bottom) {
            VeloMotion.animate(bottomNavToolbar, d, curve, false).translationY(botH).start();
        }
        mainBarsColumn.postDelayed(collapse, d + 16);
    }

    /** Shows the bars again (animated when {@code animate} and motion is on). */
    private void showBars(boolean animate) {
        if (!barsHidden || mainBarsColumn == null) {
            return;
        }
        barsHidden = false;
        barsAnimating = false;
        barsScrollAccum = 0;
        barsIgnoreScrollUntil = android.os.SystemClock.uptimeMillis() + 250;
        final boolean top = barsTopHidden;
        final boolean bottom = barsBottomHidden && bottomNavToolbar != null;
        barsTopHidden = false;
        barsBottomHidden = false;
        final List<View> below = top ? viewsBelowTopBar() : new ArrayList<View>();
        long d = animate ? VeloMotion.duration(this, VeloMotion.SMALL_MS, false) : 0L;
        if (top) {
            setFixedHeight(topToolbar, ViewGroup.LayoutParams.WRAP_CONTENT);
            setBarContentVisible(topToolbar, true);
        }
        if (bottom) {
            setFixedHeight(bottomNavToolbar, ViewGroup.LayoutParams.WRAP_CONTENT);
            setBarContentVisible(bottomNavToolbar, true);
            bottomToolbarTopDivider.setVisibility(View.VISIBLE);
        }
        if (d <= 0) {
            for (int i = 0; i < topToolbar.getChildCount(); i++) {
                View c = topToolbar.getChildAt(i);
                c.animate().cancel();
                c.setAlpha(restAlpha(c));
            }
            for (View v : below) {
                v.animate().cancel();
                v.setTranslationY(0f);
            }
            if (bottomNavToolbar != null) {
                bottomNavToolbar.animate().cancel();
                bottomNavToolbar.setTranslationY(0f);
            }
            return;
        }
        android.view.animation.Interpolator curve = VeloMotion.EMPHASIZED;
        if (top && barsTopH > 0) {
            for (View v : below) {
                v.animate().cancel();
                v.setTranslationY(-barsTopH);
                VeloMotion.animate(v, d, curve, false).translationY(0f).start();
            }
            for (int i = 0; i < topToolbar.getChildCount(); i++) {
                View c = topToolbar.getChildAt(i);
                c.setAlpha(0f);
                VeloMotion.animate(c, d, curve, false).alpha(restAlpha(c)).start();
            }
        }
        if (bottom) {
            bottomNavToolbar.setTranslationY(Math.max(barsBotH, dp(40)));
            VeloMotion.animate(bottomNavToolbar, d, curve, false).translationY(0f).start();
        }
    }

    /** Layout changes (placement switch, YouTube mode): drop any hidden state without animation. */
    private void resetBarsHidden() {
        if (barsHidden) {
            showBars(false);
        }
        barsAnimating = false;
    }

    /** A disabled Back button rests dimmed (as refreshToolbarForActiveTab sets it), everything else opaque. */
    private float restAlpha(View c) {
        return c == navBackBtn && !navBackBtn.isEnabled() ? 0.36f : 1f;
    }

    private static void setFixedHeight(View v, int h) {
        ViewGroup.LayoutParams lp = v.getLayoutParams();
        if (lp != null && lp.height != h) {
            lp.height = h;
            v.setLayoutParams(lp);
        }
    }

    private void setBarContentVisible(ViewGroup bar, boolean visible) {
        for (int i = 0; i < bar.getChildCount(); i++) {
            View c = bar.getChildAt(i);
            if (visible && c.getVisibility() == View.INVISIBLE) {
                c.setVisibility(View.VISIBLE);
            } else if (!visible && c.getVisibility() == View.VISIBLE) {
                c.setVisibility(View.INVISIBLE);
            }
            if (visible) {
                c.setAlpha(restAlpha(c));
            }
        }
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
        int accent = VeloTheme.accent(this, isIncognitoMode());
        int glow = VeloTheme.isDark(this, isIncognitoMode()) ? 0xFFFFFFFF : accent;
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
        final Runnable fade = new Runnable() {
            @Override
            public void run() {
                if (seq != switchCoverSeq || switchCover == null) {
                    return;
                }
                long wait = slipEndsAt - android.os.SystemClock.uptimeMillis();
                if (wait > 0) {
                    switchCover.postDelayed(this, wait + 16);
                    return;
                }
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
        final ClosedTab closed = removed.isNtp() ? null : new ClosedTab(removed, index);
        destroyTabWebView(removed);
        if (removed.thumbnail != null && !removed.thumbnail.isRecycled() && !bitmapOnScreen(removed.thumbnail)) {
            removed.thumbnail.recycle();
        }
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
    }

    // ------------------------------------------------------------------ snackbar ("Hoàn tác")

    private View undoBar;
    private Runnable undoBarTimeout;

    private void showUndoBar(String message, final Runnable undo) {
        hideUndoBar(false);
        final LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setClickable(true);
        bar.setPadding(dp(16), dp(4), dp(6), dp(4));
        bar.setMinimumHeight(dp(48));
        bar.setElevation(dp(8));
        bar.setBackground(VeloTheme.rounded(this, 0xF0303134, 14f, 0, 0));
        TextView msg = VeloTheme.text(this, message, 14f, 0xFFF1F3F4, false);
        bar.addView(msg, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView action = VeloTheme.text(this, "Hoàn tác", 14f, 0xFF8AB4F8, true);
        action.setGravity(Gravity.CENTER);
        action.setPadding(dp(14), 0, dp(14), 0);
        action.setBackground(VeloTheme.ripple(this, Color.TRANSPARENT, 12f, true));
        action.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                hideUndoBar(false);
                undo.run();
            }
        });
        bar.addView(action, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(40)));
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM);
        lp.leftMargin = dp(12);
        lp.rightMargin = dp(12);
        lp.bottomMargin = undoBarBottomMargin();
        rootStack.addView(bar, lp);
        undoBar = bar;
        VeloMotion.show(bar, VeloMotion.SMALL_MS, 0.96f, 12f, null);
        undoBarTimeout = new Runnable() {
            @Override
            public void run() {
                hideUndoBar(true);
            }
        };
        rootStack.postDelayed(undoBarTimeout, 5000L);
    }

    private void hideUndoBar(boolean animate) {
        if (undoBarTimeout != null) {
            rootStack.removeCallbacks(undoBarTimeout);
            undoBarTimeout = null;
        }
        final View bar = undoBar;
        undoBar = null;
        if (bar == null) {
            return;
        }
        if (animate && VeloMotion.enabled(this)) {
            VeloMotion.hide(bar, VeloMotion.SMALL_MS, 0.96f, 12f, new Runnable() {
                @Override
                public void run() {
                    rootStack.removeView(bar);
                }
            });
        } else {
            rootStack.removeView(bar);
        }
    }

    private int undoBarBottomMargin() {
        int m = dp(16);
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

    private boolean barSwipeCandidate = false;
    private boolean barSwipeActive = false;
    private float barSwipeDownX;
    private float barSwipeDownY;
    private VelocityTracker barSwipeVelocity;

    @Override
    public boolean dispatchTouchEvent(MotionEvent ev) {
        if (ev != null && (ev.getActionMasked() == MotionEvent.ACTION_MOVE
                || ev.getActionMasked() == MotionEvent.ACTION_UP)) {
            lastPageTouchMs = android.os.SystemClock.uptimeMillis();
        }
        if (ev != null && handleToolbarSwipe(ev)) {
            return true;
        }
        return super.dispatchTouchEvent(ev);
    }

    private static boolean isInsideShown(View v, float x, float y) {
        if (v == null || !v.isShown() || v.getWidth() == 0) {
            return false;
        }
        int[] loc = new int[2];
        v.getLocationInWindow(loc);
        return x >= loc[0] && x < loc[0] + v.getWidth() && y >= loc[1] && y < loc[1] + v.getHeight();
    }

    private boolean toolbarSwipeAllowed() {
        return tabs.size() > 1 && activeCustomVideoView == null && !isInPipCompat()
                && viewportContainer != null
                && (omniboxOverlay == null || omniboxOverlay.getVisibility() != View.VISIBLE)
                && (tabSwitcherOverlay == null || tabSwitcherOverlay.getVisibility() != View.VISIBLE)
                && (findBar == null || findBar.getVisibility() != View.VISIBLE)
                && (zapper == null || !zapper.isActive());
    }

    /** Neighbour tab for a horizontal swipe: left = next tab, right = previous one (-1 at the ends). */
    public static int swipeTargetIndex(int active, int count, float dx) {
        int t = dx < 0 ? active + 1 : active - 1;
        return t >= 0 && t < count ? t : -1;
    }

    private void releaseBarSwipeVelocity() {
        if (barSwipeVelocity != null) {
            barSwipeVelocity.recycle();
            barSwipeVelocity = null;
        }
    }

    private boolean handleToolbarSwipe(MotionEvent ev) {
        int a = ev.getActionMasked();
        if (a == MotionEvent.ACTION_DOWN) {
            barSwipeActive = false;
            releaseBarSwipeVelocity();
            barSwipeCandidate = toolbarSwipeAllowed()
                    && (isInsideShown(topToolbar, ev.getX(), ev.getY())
                    || isInsideShown(bottomNavToolbar, ev.getX(), ev.getY()));
            if (barSwipeCandidate) {
                barSwipeDownX = ev.getX();
                barSwipeDownY = ev.getY();
                barSwipeVelocity = VelocityTracker.obtain();
                barSwipeVelocity.addMovement(ev);
            }
            return false;
        }
        if (!barSwipeCandidate) {
            return false;
        }
        if (barSwipeVelocity != null) {
            barSwipeVelocity.addMovement(ev);
        }
        float dx = ev.getX() - barSwipeDownX;
        float dy = ev.getY() - barSwipeDownY;
        if (a == MotionEvent.ACTION_POINTER_DOWN) {
            boolean was = barSwipeActive;
            barSwipeCandidate = false;
            barSwipeActive = false;
            releaseBarSwipeVelocity();
            if (was) {
                settleViewport();
            }
            return was;
        }
        if (a == MotionEvent.ACTION_MOVE) {
            if (!barSwipeActive) {
                if (Math.abs(dy) > dp(20) && Math.abs(dy) > Math.abs(dx)) {
                    barSwipeCandidate = false;
                    releaseBarSwipeVelocity();
                    return false;
                }
                if (Math.abs(dx) > dp(24) && Math.abs(dx) > Math.abs(dy) * 1.6f) {
                    barSwipeActive = true;
                    // the buttons under the finger must not fire a click after the swipe
                    MotionEvent cancel = MotionEvent.obtain(ev);
                    cancel.setAction(MotionEvent.ACTION_CANCEL);
                    super.dispatchTouchEvent(cancel);
                    cancel.recycle();
                    viewportContainer.animate().cancel();
                } else {
                    return false;
                }
            }
            boolean hasTarget = swipeTargetIndex(activeTabIndex, tabs.size(), dx) >= 0;
            if (VeloMotion.enabled(this)) {
                viewportContainer.setTranslationX(dx * (hasTarget ? 0.3f : 0.08f));
            }
            return true;
        }
        if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL) {
            boolean was = barSwipeActive;
            barSwipeCandidate = false;
            barSwipeActive = false;
            float vx = 0f;
            if (barSwipeVelocity != null) {
                barSwipeVelocity.computeCurrentVelocity(1000);
                vx = barSwipeVelocity.getXVelocity();
            }
            releaseBarSwipeVelocity();
            if (!was) {
                return false;
            }
            boolean fling = Math.abs(dx) > dp(32) && Math.abs(vx) > dp(500) && Math.signum(vx) == Math.signum(dx);
            int target = swipeTargetIndex(activeTabIndex, tabs.size(), dx);
            if (a == MotionEvent.ACTION_UP && target >= 0 && (Math.abs(dx) > dp(84) || fling)) {
                swipeToTab(target, dx < 0);
            } else {
                settleViewport();
            }
            return true;
        }
        return barSwipeActive;
    }

    private void settleViewport() {
        if (viewportContainer == null) {
            return;
        }
        viewportContainer.animate().cancel();
        if (viewportContainer.getTranslationX() == 0f) {
            return;
        }
        viewportContainer.animate().translationX(0f)
                .setDuration(VeloMotion.duration(this, VeloMotion.SMALL_MS, true))
                .setInterpolator(VeloMotion.DECELERATE).start();
    }

    private void swipeToTab(int target, boolean fromRight) {
        viewportContainer.animate().cancel();
        viewportContainer.setTranslationX(0f);
        switchToTab(target);
        viewportContainer.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
        if (VeloMotion.enabled(this)) {
            viewportContainer.setTranslationX((fromRight ? 1 : -1) * dp(56));
            viewportContainer.setAlpha(0.55f);
            viewportContainer.animate().translationX(0f).alpha(1f)
                    .setDuration(VeloMotion.duration(this, VeloMotion.LARGE_MS, false))
                    .setInterpolator(VeloMotion.EMPHASIZED)
                    .withEndAction(new Runnable() {
                        @Override
                        public void run() {
                            viewportContainer.setTranslationX(0f);
                            viewportContainer.setAlpha(1f);
                        }
                    }).start();
        }
    }

    private void closeAllTabs() {
        for (BrowserTab t : tabs) {
            destroyTabWebView(t);
        }
        tabs.clear();
        persistNormalTabs();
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
        if (b == null || b.isRecycled() || b.getConfig() != thumbConfig) {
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
                || (switchCover != null && switchCover.getVisibility() == View.VISIBLE);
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
        if (tab.thumbnail != null && tab.thumbnail != bmp && !tab.thumbnail.isRecycled()
                && !bitmapOnScreen(tab.thumbnail)) {
            tab.thumbnail.recycle();
        }
        tab.thumbnail = bmp;
        tab.thumbVersion++;
        tab.thumbTimeMs = System.currentTimeMillis();
        if (tabSwitcherOverlay != null && tabSwitcherOverlay.getVisibility() == View.VISIBLE) {
            tabSwitcherOverlay.updateThumbnail(tab.id, bmp, tab.thumbVersion);
        }
    }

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
        refreshTabSwitcherCards();
        tabSwitcherOverlay.revealSelected();
        // grid fades in and grows from 0.96 (220 ms, GPU layer)
        tabSwitcherOverlay.setPivotX(rootStack.getWidth() / 2f);
        tabSwitcherOverlay.setPivotY(rootStack.getHeight() / 2f);
        VeloMotion.show(tabSwitcherOverlay, VeloMotion.LARGE_MS, 0.96f, 0f, null);
    }

    private void hideTabSwitcher() {
        VeloMotion.hide(tabSwitcherOverlay, VeloMotion.LARGE_MS, 0.96f, 0f, null);
    }

    /** The chosen card's preview zooms to fill the page area, then the real tab takes over. */
    private void selectTabFromSwitcher(final int index) {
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
            cards.add(new TabSwitcherView.TabCardModel(t.id, i, t.title, t.url, t.thumbnail, t.thumbVersion,
                    i == activeTabIndex));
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
                    VeloMotion.startActivity(VeloBrowserActivity.this,
                            new Intent(VeloBrowserActivity.this, VeloIncognitoActivity.class));
                }
            });
            sheet.row(VeloIcons.CLOSE, "Đóng tab hiện tại", new Runnable() {
                @Override
                public void run() {
                    closeCurrentOrReset();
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
        showBars(false);
        BrowserTab cur = activeTab();
        omniboxOverlay.show(cur != null ? cur.url : "", cur != null ? cur.title : "");
    }

    private void openOverflowMenu() {
        final BrowserTab cur = activeTab();
        boolean canFwd = cur != null && !cur.isNtp() && cur.webView != null && cur.webView.canGoForward();
        boolean bookmarked = cur != null && !cur.isNtp() && storage.isBookmarked(cur.url);
        boolean loading = cur != null && cur.loading;
        boolean desktop = cur != null && cur.desktopMode;
        boolean translated = cur != null && cur.translateTarget != null;
        boolean onPage = cur != null && !cur.isNtp() && cur.webView != null;

        OverflowMenu.show(this, menuBtn, isIncognitoMode(),
                canFwd, bookmarked, loading, desktop, ShieldsEngine.getTotalBlockedCount(),
                translated, VeloConfig.isWebDarkForced(this), onPage,
                new OverflowMenu.Callback() {
                    @Override
                    public void onMenuAction(int actionId) {
                        handleOverflowAction(actionId);
                    }
                });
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
                    Intent norm = new Intent(this, VeloBrowserActivity.class);
                    norm.putExtra(EXTRA_INITIAL_URL, UrlClassifier.NTP_URL);
                    startActivity(norm);
                } else {
                    createNewTab(UrlClassifier.NTP_URL, true);
                }
                break;
            case OverflowMenu.ACTION_NEW_INCOGNITO_TAB:
                if (isIncognitoMode()) {
                    createNewTab(UrlClassifier.NTP_URL, true);
                } else {
                    startActivity(new Intent(this, VeloIncognitoActivity.class));
                }
                break;
            case OverflowMenu.ACTION_HISTORY:
                VeloSheets.showHistorySheet(this, isIncognitoMode(), storage, this);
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
                } else if (cur != null) {
                    startTranslation(cur, VeloConfig.getTranslateTarget(this));
                }
                break;
            case OverflowMenu.ACTION_TOGGLE_WEB_DARK: {
                boolean on = !VeloConfig.isWebDarkForced(this);
                VeloConfig.setWebDarkForced(this, on);
                for (BrowserTab t : tabs) {
                    if (t.webView != null) {
                        applyWebDarkSettings(t.webView);
                        if (!t.isNtp()) {
                            applyWebDarkCss(t.webView, t.url);
                        }
                    }
                }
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

    /**
     * Google refused to sign in inside a normal tab ("This browser or app may not be secure"): hand over to
     * Velo's sign-in screen, which retries with a compatible identity and then reopens the page.
     */
    private boolean maybeHandleGoogleSignInRefusal(WebView view, BrowserTab tab, String url) {
        if (isIncognitoMode() || !VeloGoogleSyncManager.isSignInRejectedUrl(url)) {
            return false;
        }
        view.stopLoading();
        long now = System.currentTimeMillis();
        if (now - lastSignInRefusalMs < 5000L) {
            return true;
        }
        lastSignInRefusalMs = now;
        String back = tab != null && tab.url != null && tab.url.startsWith("https://")
                && !"accounts.google.com".equals(UrlClassifier.extractHost(tab.url)) ? tab.url : null;
        Toast.makeText(this, "Mở màn hình đăng nhập Google của Velo...", Toast.LENGTH_SHORT).show();
        VeloGoogleSyncActivity.launchSignIn(this, back);
        if (view.canGoBack()) {
            view.goBack();
        }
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
        endCacheFirst(cur);
        VeloVideoBridge.onMainFrameNavigation(wv, cur.url);
        wv.loadUrl(cur.url);
        persistNormalTabs();
        refreshToolbarForActiveTab();
    }

    @Override
    public void openUrlInNewTab(String url, boolean incognitoTarget) {
        if (incognitoTarget && !isIncognitoMode()) {
            Intent i = new Intent(this, VeloIncognitoActivity.class);
            i.putExtra(EXTRA_INITIAL_URL, url);
            startActivity(i);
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

    @Override
    public void clearAllWebViewCaches() {
        for (BrowserTab t : tabs) {
            if (t.webView != null) {
                t.webView.clearCache(true);
                t.webView.clearHistory();
                t.webView.clearFormData();
            }
        }
        ntpView.rebuild();
    }

    @Override
    public void onThemeChanged() {
        applyThemeColorsToBars();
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
        applyWebDarkSettings(wv);
        applyDesktopUserAgent(tab);
        VeloWebViewCompat.addDocumentStartScript(wv, VeloGoogleSyncManager.buildUaDataShim(tab.defaultMobileUa),
                new String[]{"https://accounts.google.com"});

        VeloVideoBridge.attachToWebView(wv, this);
        // Embedded players live in (often cross-origin) iframes that evaluateJavascript never reaches.
        VeloWebViewCompat.addDocumentStartScript(wv, VeloVideoBridge.buildFrameScript(this), new String[]{"*"});
        // Pages often revoke a blob: URL right after clicking its download link, before Velo reads it.
        VeloWebViewCompat.addDocumentStartScript(wv, BLOB_KEEP_JS, new String[]{"*"});
        // WebView replaces the page's X-Requested-With on XHRs with the package name; relay those requests.
        wv.addJavascriptInterface(VeloXhrRelay.bridge(), VeloXhrRelay.JS_NAME);
        tab.xhrShimAtStart = VeloWebViewCompat.addDocumentStartScript(wv, VeloXhrRelay.SHIM_JS, new String[]{"*"});
        tab.translator = VeloTranslator.attach(wv, new VeloTranslator.Listener() {
            @Override
            public void onSourceLanguage(WebView view, String lang) {
                tab.translateSource = lang;
                if (tab.translateTarget != null && VeloTranslator.sameLanguage(lang, tab.translateTarget)
                        && tab == activeTab()) {
                    Toast.makeText(VeloBrowserActivity.this, "Trang này đã ở "
                            + VeloTranslator.labelFor(tab.translateTarget), Toast.LENGTH_SHORT).show();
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
        wv.addJavascriptInterface(new BlobDownloadBridge(), "__veloBlobDl");
        wv.addJavascriptInterface(new BarsScrollBridge(tab), "__veloBars");
        if (Build.VERSION.SDK_INT >= 23) {
            final Runnable settled = new Runnable() {
                @Override
                public void run() {
                    if (System.currentTimeMillis() - tab.thumbTimeMs > 10_000L || tab.thumbScrollDirty) {
                        tab.thumbScrollDirty = false;
                        scheduleThumbnailCapture(tab);
                    }
                }
            };
            wv.setOnScrollChangeListener(new View.OnScrollChangeListener() {
                @Override
                public void onScrollChange(View v, int x, int y, int ox, int oy) {
                    if (tab == activeTab()) {
                        onPageScrolledForBars(y, oy);
                    }
                    tab.thumbScrollDirty = true;
                    v.removeCallbacks(settled);
                    v.postDelayed(settled, 700);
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
                if (ShieldsEngine.shouldBlockRequest(request, pageUrl)) {
                    return ShieldsEngine.createBlockedResponse(request);
                }
                VeloVideoBridge.onResourceRequest(view, request, pageUrl);
                return VeloXhrRelay.maybeRelay(request, pageUrl,
                        tab.desktopMode ? DESKTOP_UA : tab.defaultMobileUa);
            }

            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                if (request == null || request.getUrl() == null) {
                    return false;
                }
                String target = request.getUrl().toString();
                if (target.startsWith("velo://")) {
                    openUrlInCurrentTab(target);
                    return true;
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
                        return true;
                    }
                    if (blockJumpOn) {
                        confirmExternalSchemeJump(view, target);
                    } else {
                        handleExternalScheme(view, target);
                    }
                    return true;
                }
                if (request.isForMainFrame()) {
                    String pageHost = UrlClassifier.extractHost(tab.url);
                    String destHost = UrlClassifier.extractHost(target);
                    boolean sameSite = pageHost.isEmpty() || destHost.isEmpty()
                            || ShieldsMatcher.isSameSite(pageHost, destHost);
                    if (!sameSite && !isTrustedOAuthPopupUrl(target)) {
                        boolean hasTouch = VeloVideoBridge.hasRecentRealTouch(view, 2200L);
                        boolean adPopup = ShieldsEngine.shouldBlockPopup(target, tab.url);
                        if (shouldBlockAutoRedirectOrJump(
                                VeloConfig.isBlockAutoRedirectsEnabled(VeloBrowserActivity.this),
                                false, request.hasGesture(), request.isRedirect(),
                                tab.loading, hasTouch, false, adPopup)) {
                            ShieldsEngine.recordExternalBlock(tab.url);
                            return true;
                        }
                    }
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
                if (tab.isNtp() && (TextUtils.isEmpty(url) || url.startsWith("about:"))) {
                    // The NTP parks its WebView on about:blank; that must not turn the tab into "about:blank".
                    return;
                }
                tab.loading = true;
                if (zapper != null && zapper.webView() == view) {
                    zapper.stop();
                }
                if (!TextUtils.isEmpty(url) && !url.startsWith("data:") && !url.startsWith("about:")) {
                    tab.url = url;
                    ShieldsEngine.setLastActivePageUrl(url);
                    VeloVideoBridge.onMainFrameNavigation(view, url);
                }
                applyDesktopViewport(view, tab);
                if (maybeHandleGoogleSignInRefusal(view, tab, url)) {
                    return;
                }
                if (url != null && "accounts.google.com".equals(UrlClassifier.extractHost(url))) {
                    view.evaluateJavascript(VeloGoogleSyncManager.buildUaDataShim(
                            view.getSettings().getUserAgentString()), null);
                }
                tab.translateSource = null;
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
                    injectShieldsAndMediaScripts(view, url);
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
                    tab.url = url;
                    injectShieldsAndMediaScripts(view, url);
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
                    VeloGoogleSyncManager.onPageLoadedCheckSync(VeloBrowserActivity.this, storage, url, inc);
                    persistNormalTabs();
                    applyDesktopViewport(view, tab);
                    fitDesktopPageToWidth(view, tab);
                    injectShieldsAndMediaScripts(view, url);
                    VeloPasswordBridge.onPageFinished(view, url);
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
            @Override
            public void onProgressChanged(WebView view, int newProgress) {
                // Hide ads as soon as the document exists instead of after the first paint.
                String pu = view.getUrl();
                if (newProgress >= 20 && pu != null && (pu.startsWith("http://") || pu.startsWith("https://"))
                        && !pu.equals(tab.earlyCosmeticUrl) && ShieldsEngine.areRulesLoaded()) {
                    tab.earlyCosmeticUrl = pu;
                    injectCosmeticCss(view, pu);
                }
                if (tab == activeTab() && !tab.isNtp()) {
                    if (newProgress >= 100) {
                        VeloMotion.progressTo(loadProgressBar, 100);
                        if (swipeRefreshLayout != null && swipeRefreshLayout.isRefreshing()) {
                            swipeRefreshLayout.setRefreshing(false);
                        }
                    } else {
                        VeloMotion.progressTo(loadProgressBar, Math.max(10, newProgress));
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
                WebView.HitTestResult hit = view.getHitTestResult();
                int hitType = hit != null ? hit.getType() : WebView.HitTestResult.UNKNOWN_TYPE;
                String extra = (hitType == WebView.HitTestResult.SRC_ANCHOR_TYPE
                        || hitType == WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE) ? hit.getExtra() : null;
                if (!TextUtils.isEmpty(extra)) {
                    String pageHost = UrlClassifier.extractHost(tab.url);
                    String destHost = UrlClassifier.extractHost(extra);
                    boolean sameSite = !pageHost.isEmpty() && !destHost.isEmpty()
                            && ShieldsMatcher.isSameSite(pageHost, destHost);
                    boolean adPopup = !sameSite && ShieldsEngine.shouldBlockPopup(extra, tab.url);
                    if (!shouldAllowPopupWindow(blockPopupsOn, isUserGesture, hasRecentTouch, sameSite, adPopup, extra)) {
                        ShieldsEngine.recordExternalBlock(tab.url);
                        return false;
                    }
                    createNewTab(extra, true);
                    return false;
                }
                if (blockPopupsOn && !isUserGesture && !hasRecentTouch) {
                    ShieldsEngine.recordExternalBlock(tab.url);
                    return false;
                }
                final WebView transportWv = new WebView(VeloBrowserActivity.this);
                final java.util.concurrent.atomic.AtomicBoolean handled = new java.util.concurrent.atomic.AtomicBoolean(false);
                transportWv.setWebViewClient(new WebViewClient() {
                    private void routePopupUrl(String u) {
                        if (!handled.compareAndSet(false, true)) {
                            return;
                        }
                        transportWv.stopLoading();
                        transportWv.destroy();
                        if (TextUtils.isEmpty(u) || "about:blank".equals(u)) {
                            return;
                        }
                        String pageHost = UrlClassifier.extractHost(tab.url);
                        String destHost = UrlClassifier.extractHost(u);
                        boolean sameSite = !pageHost.isEmpty() && !destHost.isEmpty()
                                && ShieldsMatcher.isSameSite(pageHost, destHost);
                        boolean adPopup = !sameSite && ShieldsEngine.shouldBlockPopup(u, tab.url);
                        if (!shouldAllowPopupWindow(blockPopupsOn, isUserGesture, hasRecentTouch, sameSite, adPopup, u)) {
                            ShieldsEngine.recordExternalBlock(tab.url);
                            return;
                        }
                        createNewTab(u, true);
                    }

                    @Override
                    public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest req) {
                        String u = (req != null && req.getUrl() != null) ? req.getUrl().toString() : null;
                        if (!TextUtils.isEmpty(u) && !"about:blank".equals(u)) {
                            routePopupUrl(u);
                        }
                        return true;
                    }

                    @Override
                    public void onPageStarted(WebView v, String url, Bitmap favicon) {
                        if (!TextUtils.isEmpty(url) && !"about:blank".equals(url)) {
                            routePopupUrl(url);
                        }
                    }
                });
                WebView.WebViewTransport transport = (WebView.WebViewTransport) resultMsg.obj;
                transport.setWebView(transportWv);
                resultMsg.sendToTarget();
                return true;
            }

            @Override
            public void onShowCustomView(View view, CustomViewCallback callback) {
                if (activeCustomVideoView != null) {
                    if (callback != null) callback.onCustomViewHidden();
                    return;
                }
                activeCustomVideoView = view;
                activeCustomVideoCallback = callback;
                fullscreenVideoContainer.removeAllViews();
                fullscreenVideoContainer.addView(view, new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
                fullscreenVideoContainer.setVisibility(View.VISIBLE);
                mainBarsColumn.setVisibility(View.GONE);
                applyFullscreenVideoSystemBars();
                setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE);
                VeloVideoBridge.syncBrowserPipState(VeloBrowserActivity.this, tab.webView, activeCustomVideoView);
            }

            @Override
            public void onHideCustomView() {
                if (activeCustomVideoView == null) {
                    return;
                }
                fullscreenVideoContainer.removeAllViews();
                fullscreenVideoContainer.setVisibility(View.GONE);
                activeCustomVideoView = null;
                if (activeCustomVideoCallback != null) {
                    activeCustomVideoCallback.onCustomViewHidden();
                    activeCustomVideoCallback = null;
                }
                if (pipSessionFromFullscreen || isInPipCompat() || !activityResumed) {
                    // Android 12-16 Gesture-Swipe-Home exits CustomView while entering PiP (often before onPictureInPictureModeChanged)
                    pipSessionFromFullscreen = true;
                    pipIsolationMode = true;
                    pipCropMode = false;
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
                        tab.webView.onResume();
                        VeloVideoBridge.armPipTransition(tab.webView, true);
                        tab.webView.evaluateJavascript(
                                "if(window.__veloSetFsPipClean)window.__veloSetFsPipClean(true,true);", null);
                        VeloVideoBridge.ensurePipPlaybackResumed(tab.webView);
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
                    startActivityForResult(chooser, REQ_FILE_CHOOSER);
                    return true;
                } catch (ActivityNotFoundException e) {
                    VeloLog.w(TAG, "File chooser unavailable", e);
                    pendingFileCallback = null;
                    return false;
                }
            }

            @Override
            public void onGeolocationPermissionsShowPrompt(final String origin,
                                                           final GeolocationPermissions.Callback callback) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M
                        && checkSelfPermission("android.permission.ACCESS_FINE_LOCATION") != PackageManager.PERMISSION_GRANTED
                        && checkSelfPermission("android.permission.ACCESS_COARSE_LOCATION") != PackageManager.PERMISSION_GRANTED) {
                    if (callback != null) {
                        callback.invoke(origin, false, false);
                    }
                    return;
                }
                new AlertDialog.Builder(VeloBrowserActivity.this)
                        .setTitle("Quyền truy cập vị trí")
                        .setMessage("Cho phép " + UrlClassifier.formatDisplayHost(origin) + " truy cập vị trí của bạn?")
                        .setPositiveButton("Cho phép", new DialogInterface.OnClickListener() {
                            @Override
                            public void onClick(DialogInterface d, int w) {
                                callback.invoke(origin, true, false);
                            }
                        })
                        .setNegativeButton("Từ chối", new DialogInterface.OnClickListener() {
                            @Override
                            public void onClick(DialogInterface d, int w) {
                                callback.invoke(origin, false, false);
                            }
                        })
                        .show();
            }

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
                boolean needsMic = false;
                for (String r : res) {
                    if (PermissionRequest.RESOURCE_PROTECTED_MEDIA_ID.equals(r)) {
                        drmOnly.add(r);
                    } else if (PermissionRequest.RESOURCE_AUDIO_CAPTURE.equals(r)) {
                        needsMic = true;
                    }
                }
                if (!needsMic && !drmOnly.isEmpty() && drmOnly.size() == res.length) {
                    request.grant(drmOnly.toArray(new String[0]));
                    return;
                }
                if (needsMic && (Build.VERSION.SDK_INT < Build.VERSION_CODES.M
                        || checkSelfPermission("android.permission.RECORD_AUDIO") == PackageManager.PERMISSION_GRANTED)) {
                    String host = request.getOrigin() != null ? UrlClassifier.formatDisplayHost(request.getOrigin().toString()) : "";
                    new AlertDialog.Builder(VeloBrowserActivity.this)
                            .setTitle("Quyền sử dụng micro")
                            .setMessage("Cho phép " + host + " sử dụng micro?")
                            .setPositiveButton("Cho phép", new DialogInterface.OnClickListener() {
                                @Override
                                public void onClick(DialogInterface d, int w) {
                                    List<String> granted = new ArrayList<String>(drmOnly);
                                    granted.add(PermissionRequest.RESOURCE_AUDIO_CAPTURE);
                                    request.grant(granted.toArray(new String[0]));
                                }
                            })
                            .setNegativeButton("Từ chối", new DialogInterface.OnClickListener() {
                                @Override
                                public void onClick(DialogInterface d, int w) {
                                    if (!drmOnly.isEmpty()) {
                                        request.grant(drmOnly.toArray(new String[0]));
                                    } else {
                                        request.deny();
                                    }
                                }
                            })
                            .show();
                    return;
                }
                if (!drmOnly.isEmpty()) {
                    request.grant(drmOnly.toArray(new String[0]));
                } else {
                    request.deny();
                }
            }
        });

        return wv;
    }

    private void applyDesktopUserAgent(BrowserTab tab) {
        if (tab.webView == null) {
            return;
        }
        WebSettings s = tab.webView.getSettings();
        s.setUserAgentString(tab.desktopMode ? DESKTOP_UA : tab.defaultMobileUa);
        VeloWebViewCompat.applyBrowserIdentity(tab.webView, tab.defaultMobileUa, tab.desktopMode);
        s.setUseWideViewPort(true);
        s.setLoadWithOverviewMode(true);
        // Let the user zoom out to see the whole desktop page.
        s.setSupportZoom(true);
        s.setBuiltInZoomControls(true);
        // Open desktop pages zoomed out so the whole 1024px layout fits the screen width.
        tab.webView.setInitialScale(tab.desktopMode
                ? computeDesktopInitialScalePercent(getResources().getDisplayMetrics().widthPixels,
                        DESKTOP_VIEWPORT_WIDTH)
                : 0);
    }

    /** Desktop layout width used by "Trang web cho máy tính" (the "desktop site" switch). */
    public static final int DESKTOP_VIEWPORT_WIDTH = 1024;

    /**
     * Desktop mode must also replace the page's {@code width=device-width} viewport, otherwise the site
     * gets a desktop User-Agent but still lays out at phone width and overflows sideways. The observer
     * keeps the override in place while the page builds its head, then disconnects.
     */
    public static String buildDesktopViewportJs(int width) {
        String content = "width=" + width;
        return "(function(){if(window.__veloDeskVp)return;window.__veloDeskVp=1;"
                + "function fix(){var ms=document.querySelectorAll('meta[name=\"viewport\" i]');"
                + "if(!ms.length){var h=document.head||document.documentElement;if(!h)return;"
                + "var m=document.createElement('meta');m.setAttribute('name','viewport');h.appendChild(m);ms=[m];}"
                + "for(var i=0;i<ms.length;i++){if(ms[i].getAttribute('content')!=='" + content + "')"
                + "ms[i].setAttribute('content','" + content + "');}}"
                + "fix();try{var mo=new MutationObserver(fix);"
                + "mo.observe(document.documentElement,{childList:true,subtree:true,attributes:true,attributeFilter:['content']});"
                + "setTimeout(function(){mo.disconnect();},8000);}catch(e){}})();";
    }

    /** WebView initial scale (percent of physical pixels per CSS pixel) that fits {@code cssWidth} on screen. */
    public static int computeDesktopInitialScalePercent(int screenWidthPx, int cssWidth) {
        if (screenWidthPx <= 0 || cssWidth <= 0) {
            return 0;
        }
        return Math.max(1, (int) Math.floor(100.0 * screenWidthPx / cssWidth));
    }

    /** Zooms a desktop-mode page out so its full layout width is visible (once the layout is known). */
    @SuppressWarnings("deprecation")
    private void fitDesktopPageToWidth(final WebView view, final BrowserTab tab) {
        if (view == null || tab == null || !tab.desktopMode) {
            return;
        }
        // Most desktop sites are 1200-1400px wide: fit the page's real width, not just the 1024px
        // viewport, or the right side stays cut off. Measured twice because layouts keep growing.
        final Runnable fit = new Runnable() {
            @Override
            public void run() {
                if (tab.webView != view || !tab.desktopMode || view.getWidth() <= 0) {
                    return;
                }
                view.evaluateJavascript("(function(){var d=document.documentElement,b=document.body;"
                        + "return Math.max(d?d.scrollWidth:0,b?b.scrollWidth:0);})()", new ValueCallback<String>() {
                    @Override
                    public void onReceiveValue(String value) {
                        if (tab.webView != view || !tab.desktopMode || view.getWidth() <= 0) {
                            return;
                        }
                        int cssW = DESKTOP_VIEWPORT_WIDTH;
                        try {
                            cssW = (int) Math.round(Double.parseDouble(value));
                        } catch (NumberFormatException | NullPointerException e) {
                            VeloLog.w(TAG, "Desktop width probe returned " + value, e);
                        }
                        float target = computeDesktopFitScale(view.getWidth(), cssW);
                        float cur = view.getScale();
                        if (cur > target * 1.03f) {
                            view.zoomBy(Math.max(0.02f, target / cur));
                        }
                    }
                });
            }
        };
        view.postDelayed(fit, 350L);
        view.postDelayed(fit, 1500L);
    }

    /** Physical px per CSS px that shows a page {@code contentCssWidth} wide (>= the desktop viewport) in full. */
    public static float computeDesktopFitScale(int viewWidthPx, int contentCssWidth) {
        int w = Math.max(DESKTOP_VIEWPORT_WIDTH, Math.min(3000, contentCssWidth));
        return viewWidthPx / (float) w;
    }

    private void applyDesktopViewport(WebView view, BrowserTab tab) {
        if (view != null && tab != null && tab.desktopMode) {
            view.evaluateJavascript(buildDesktopViewportJs(DESKTOP_VIEWPORT_WIDTH), null);
        }
    }

    private void injectShieldsAndMediaScripts(WebView view, String url) {
        BrowserTab owner = tabForWebView(view);
        if (owner == null || !owner.xhrShimAtStart) {
            view.evaluateJavascript(VeloXhrRelay.SHIM_JS, null);
        }
        injectPageExtras(view, url);
        injectCosmeticCss(view, url);
        String mediaJs = VeloVideoBridge.buildInjectedScriptForWebView(this, view);
        if (!TextUtils.isEmpty(mediaJs)) {
            view.evaluateJavascript(mediaJs, null);
        }
        String fxJs = VeloMediaFx.pageScript(this);
        if (!fxJs.isEmpty()) {
            view.evaluateJavascript(fxJs, null);
        }
        if (VeloConfig.isAutoHideBars(this)) {
            view.evaluateJavascript(BARS_SCROLL_JS, null);
        }
    }

    /**
     * Pages that scroll an inner box (app-like sites, many news / forum / social pages) never move the
     * WebView itself, so its scroll callback stays silent. One passive capture listener sees every
     * element's vertical scroll and reports only after 24 CSS px in one direction (rAF-throttled).
     */
    static final String BARS_SCROLL_JS = "(function(){if(window.__veloBarsHook)return;window.__veloBarsHook=1;"
            + "var last=new WeakMap(),acc=0,pend=false,top=0;"
            + "function pos(t){if(t===document||t===document.documentElement||t===document.body)"
            + "return window.scrollY||document.documentElement.scrollTop||document.body.scrollTop||0;"
            + "return t.scrollTop||0;}"
            + "document.addEventListener('scroll',function(e){var t=e.target||document;"
            + "var k=(t===document||t===document.body)?document.documentElement:t;"
            + "if(!k||typeof k!=='object')return;var y=pos(t),p=last.get(k);last.set(k,y);"
            + "if(p===undefined)return;var d=y-p;if(!d)return;if((d>0)!==(acc>0))acc=0;acc+=d;top=y;"
            + "if(Math.abs(acc)>=24&&!pend){pend=true;var a=acc;acc=0;requestAnimationFrame(function(){"
            + "pend=false;try{window.__veloBars.s(a|0,top|0);}catch(_){}});}},{capture:true,passive:true});})();";

    /** Scroll reports from {@link #BARS_SCROLL_JS}; acted on only shortly after the user touched the page. */
    private final class BarsScrollBridge {
        private final BrowserTab tab;

        BarsScrollBridge(BrowserTab tab) {
            this.tab = tab;
        }

        @JavascriptInterface
        public void s(final int dy, final int top) {
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    if (tab != activeTab()
                            || android.os.SystemClock.uptimeMillis() - lastPageTouchMs > 2500L) {
                        return; // page scrolled by itself (auto-scrolling feed, chat): leave the bars alone
                    }
                    onInnerScrollForBars(dy, top);
                }
            });
        }
    }

    private long lastPageTouchMs = 0L;

    private void onInnerScrollForBars(int dy, int top) {
        if (!VeloConfig.isAutoHideBars(this) || ytModeApplied || activeCustomVideoView != null
                || isInPipCompat() || barsAnimating
                || android.os.SystemClock.uptimeMillis() < barsIgnoreScrollUntil) {
            return;
        }
        if (dy < 0) {
            showBars(true);
        } else if (dy > 0 && top > 48 && !barsHidden) {
            hideBars();
        }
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
        if (tab.translateTarget != null && tab.translator != null) {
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
    private void applyWebDarkSettings(WebView wv) {
        if (wv == null) {
            return;
        }
        boolean appDark = VeloTheme.isDark(this, isIncognitoMode());
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            try {
                wv.getSettings().setAlgorithmicDarkeningAllowed(appDark && VeloConfig.isWebDarkForced(this));
            } catch (RuntimeException e) {
                VeloLog.w(TAG, "Algorithmic darkening unavailable", e);
            }
        }
    }

    /** Native darkening only works on Android 13+ while the app is dark; otherwise use a CSS filter. */
    private boolean needsCssDarkFallback() {
        if (!VeloConfig.isWebDarkForced(this)) {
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
        view.evaluateJavascript(buildWebDarkCssJs(needsCssDarkFallback()), null);
    }

    // ---- Translation -------------------------------------------------------------------------

    private void buildTranslateBar() {
        translateBar = new LinearLayout(this);
        translateBar.setTag("velo_translate_bar");
        translateBar.setOrientation(LinearLayout.HORIZONTAL);
        translateBar.setGravity(Gravity.CENTER_VERTICAL);
        translateBar.setMinimumHeight(dp(44));
        translateBar.setPadding(dp(14), dp(4), dp(6), dp(4));
        translateBar.setVisibility(View.GONE);

        ImageView ic = new ImageView(this);
        ic.setTag("tr_icon");
        translateBar.addView(ic, new LinearLayout.LayoutParams(dp(20), dp(20)));

        translateBarText = VeloTheme.text(this, "", 13.5f, VeloTheme.textPrimary(this, false), true);
        translateBarText.setSingleLine(true);
        translateBarText.setEllipsize(TextUtils.TruncateAt.END);
        translateBarText.setPadding(dp(10), 0, dp(6), 0);
        translateBar.addView(translateBarText, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView langBtn = VeloTheme.text(this, "Ngôn ngữ", 13f, VeloTheme.accent(this, false), true);
        langBtn.setTag("tr_lang");
        langBtn.setPadding(dp(10), dp(7), dp(10), dp(7));
        langBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                pickTranslateLanguage();
            }
        });
        translateBar.addView(langBtn);

        TextView origBtn = VeloTheme.text(this, "Bản gốc", 13f, VeloTheme.accent(this, false), true);
        origBtn.setTag("tr_orig");
        origBtn.setPadding(dp(10), dp(7), dp(10), dp(7));
        origBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                BrowserTab cur = activeTab();
                if (cur != null) {
                    stopTranslation(cur);
                }
            }
        });
        translateBar.addView(origBtn);
    }

    private void styleTranslateBar() {
        if (translateBar == null) {
            return;
        }
        boolean inc = isIncognitoMode();
        boolean dark = VeloTheme.isDark(this, inc);
        translateBar.setBackgroundColor(VeloTheme.accentSoft(this, inc));
        translateBarText.setTextColor(VeloTheme.textPrimary(this, inc));
        ImageView ic = (ImageView) translateBar.findViewWithTag("tr_icon");
        ic.setImageDrawable(VeloIcons.stroke(this, VeloIcons.TRANSLATE, 20, VeloTheme.accent(this, inc)));
        TextView lang = (TextView) translateBar.findViewWithTag("tr_lang");
        TextView orig = (TextView) translateBar.findViewWithTag("tr_orig");
        lang.setTextColor(VeloTheme.accent(this, inc));
        orig.setTextColor(VeloTheme.accent(this, inc));
        lang.setBackground(VeloTheme.ripple(this, Color.TRANSPARENT, 14f, dark));
        orig.setBackground(VeloTheme.ripple(this, Color.TRANSPARENT, 14f, dark));
    }

    private void updateTranslateBar() {
        if (translateBar == null) {
            return;
        }
        BrowserTab cur = activeTab();
        boolean show = cur != null && !cur.isNtp() && cur.translateTarget != null && activeCustomVideoView == null;
        translateBar.setVisibility(show ? View.VISIBLE : View.GONE);
        if (show) {
            String to = VeloTranslator.labelFor(cur.translateTarget);
            String from = cur.translateSource != null ? VeloTranslator.labelFor(cur.translateSource) : null;
            translateBarText.setText(from != null ? ("Đã dịch sang " + to) : ("Đang dịch sang " + to));
        }
    }

    private void startTranslation(BrowserTab tab, String lang) {
        if (tab == null || tab.isNtp() || tab.webView == null || tab.translator == null) {
            return;
        }
        tab.translateTarget = lang;
        tab.translateSource = null;
        tab.translator.start(lang);
        updateTranslateBar();
    }

    private void stopTranslation(BrowserTab tab) {
        if (tab == null) {
            return;
        }
        tab.translateTarget = null;
        tab.translateSource = null;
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
            + "document.addEventListener('click',function(e){var t=e.target;while(t&&t.tagName!=='A')t=t.parentElement;rec(t);},true);"
            + "}catch(e){}})();";

    private final Map<String, String> pendingBlobTokens = new ConcurrentHashMap<String, String>();

    private final class BlobDownloadBridge {
        @JavascriptInterface
        public void onBlobData(final String oneShotToken, final String dataUri) {
            final String fileName = oneShotToken != null ? pendingBlobTokens.remove(oneShotToken) : null;
            if (fileName == null) {
                return;
            }
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    saveDataUriDownload(VeloBrowserActivity.this, dataUri, fileName, isIncognitoMode());
                }
            });
        }

        @JavascriptInterface
        public void onBlobName(String oneShotToken, String name) {
            if (oneShotToken == null || name == null || name.trim().isEmpty()) {
                return;
            }
            String clean = VeloFileDownloader.sanitizeName(name);
            if (pendingBlobTokens.containsKey(oneShotToken)) {
                pendingBlobTokens.put(oneShotToken, clean);
            }
        }

        @JavascriptInterface
        public void onBlobError(final String oneShotToken, final String message) {
            final String fileName = oneShotToken != null ? pendingBlobTokens.remove(oneShotToken) : null;
            if (fileName == null) {
                return;
            }
            VeloLog.w(TAG, "blob download failed: " + message, null);
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    Toast.makeText(VeloBrowserActivity.this, "Không thể tải " + fileName
                            + " (trang đã hủy dữ liệu tệp). Hãy bấm tải lại.", Toast.LENGTH_LONG).show();
                }
            });
        }
    }

    public static void saveDataUriDownload(Context ctx, String dataUri, String suggestedName, boolean incognito) {
        BrowserStorage.DecodedDataUri decoded = BrowserStorage.decodeDataUri(dataUri);
        if (ctx == null || decoded == null) {
            if (ctx != null) {
                Toast.makeText(ctx, "Không thể giải mã tệp tải xuống", Toast.LENGTH_SHORT).show();
            }
            return;
        }
        String base = (suggestedName != null && !suggestedName.trim().isEmpty())
                ? suggestedName.trim().replaceAll("[\\\\/:*?\"<>|\\s]+", "_")
                : ("velo_download_" + (System.currentTimeMillis() % 100000));
        if (!base.toLowerCase(java.util.Locale.ROOT).endsWith(decoded.extension)) {
            base = base + decoded.extension;
        }
        try {
            String savedUriStr = "";
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ContentValues cv = new ContentValues();
                cv.put(MediaStore.Downloads.DISPLAY_NAME, base);
                cv.put(MediaStore.Downloads.MIME_TYPE, decoded.mimeType);
                cv.put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS);
                Uri outUri = ctx.getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv);
                if (outUri != null) {
                    try (OutputStream os = ctx.getContentResolver().openOutputStream(outUri)) {
                        if (os != null) {
                            os.write(decoded.bytes);
                        }
                    }
                    savedUriStr = outUri.toString();
                } else {
                    savedUriStr = writeAppDownloadFile(ctx, base, decoded.bytes).getAbsolutePath();
                }
            } else {
                savedUriStr = writeAppDownloadFile(ctx, base, decoded.bytes).getAbsolutePath();
            }
            long ts = System.currentTimeMillis();
            new BrowserStorage(ctx.getFilesDir()).recordDownload(
                    new BrowserStorage.DownloadItem(base, "data:" + decoded.mimeType,
                            ts, -1L, decoded.bytes.length, savedUriStr),
                    incognito);
            VeloDownloadNotifier.notifyCompleted(ctx, VeloDownloadNotifier.notifIdForTask(ts),
                    base, decoded.bytes.length, incognito);
            Toast.makeText(ctx, "Đã tải xuống: " + base, Toast.LENGTH_SHORT).show();
        } catch (IOException | RuntimeException e) {
            VeloLog.e(TAG, "Failed saving data/blob download", e);
            Toast.makeText(ctx, "Không thể lưu tệp xuống", Toast.LENGTH_SHORT).show();
        }
    }

    private static File writeAppDownloadFile(Context ctx, String fileName, byte[] bytes) throws IOException {
        File dir = ctx.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS);
        if (dir == null) {
            dir = ctx.getFilesDir();
        }
        if (!dir.exists() && !dir.mkdirs()) {
            VeloLog.i(TAG, "Download dir check: " + dir);
        }
        File out = new File(dir, fileName);
        try (FileOutputStream fos = new FileOutputStream(out)) {
            fos.write(bytes);
        }
        return out;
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
        if (TextUtils.isEmpty(url)) {
            return;
        }
        String fileName = URLUtil.guessFileName(url, contentDisposition, mimeType);
        if (url.regionMatches(true, 0, "data:", 0, 5)) {
            saveDataUriDownload(this, url, fileName, isIncognitoMode());
            return;
        }
        if (url.regionMatches(true, 0, "blob:", 0, 5)) {
            if (wv == null) {
                return;
            }
            String oneShot = JsBridgeGuard.newSessionToken();
            pendingBlobTokens.put(oneShot, fileName);
            String safeBlob = url.replace("\\", "\\\\").replace("'", "\\'");
            String js = "(function(){var tok='" + oneShot + "';"
                    + "try{var n=window.__veloDlNames&&window.__veloDlNames['" + safeBlob + "'];"
                    + "if(n&&window.__veloBlobDl)window.__veloBlobDl.onBlobName(tok,String(n));}catch(e){}"
                    + "fetch('" + safeBlob + "').then(function(r){return r.blob();}).then(function(b){"
                    + "var fr=new FileReader();fr.onloadend=function(){"
                    + "if(window.__veloBlobDl&&typeof fr.result==='string')window.__veloBlobDl.onBlobData(tok,fr.result);};"
                    + "fr.readAsDataURL(b);}).catch(function(e){"
                    + "if(window.__veloBlobDl)window.__veloBlobDl.onBlobError(tok,String(e&&e.message||e));});})();";
            wv.evaluateJavascript(js, null);
            return;
        }
        // Velo downloads with its own sockets: the system DownloadManager cannot use the Secure DNS
        // VPN (EPERM) and is restricted on some OEM builds.
        String cookie = null;
        if (!isIncognitoMode() || Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            try {
                cookie = CookieManager.getInstance().getCookie(url);
            } catch (RuntimeException e) {
                VeloLog.w(TAG, "cookie lookup", e);
            }
        }
        VeloFileDownloader.start(this, url, ua, referer, cookie, contentDisposition, mimeType,
                contentLength, isIncognitoMode());
    }

    public static boolean isTrustedOAuthPopupUrl(String url) {
        if (url == null || url.isEmpty()) {
            return false;
        }
        String host = UrlClassifier.extractHost(url);
        if ("accounts.google.com".equals(host) || "appleid.apple.com".equals(host)
                || "login.microsoftonline.com".equals(host) || "login.live.com".equals(host)) {
            return true;
        }
        String lower = url.toLowerCase(java.util.Locale.ROOT);
        return ("github.com".equals(host) && lower.contains("/login"))
                || ((host.equals("facebook.com") || host.endsWith(".facebook.com"))
                && (lower.contains("/dialog/oauth") || lower.contains("/login.php")));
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
            updateSystemBars();
        }
        updateTranslateBar();
        VeloVideoBridge.syncBrowserPipState(this, cur != null ? cur.webView : null, activeCustomVideoView);
        tabCounterBox.setText(tabs.size() > 99 ? "99+" : String.valueOf(Math.max(1, tabs.size())));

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

        if (cur == null || cur.isNtp()) {
            omniboxText.setText("Tìm kiếm hoặc nhập địa chỉ web");
            omniboxText.setTextColor(VeloTheme.textSecondary(this, inc));
            siteInfoBtn.setImageDrawable(VeloIcons.stroke(this,
                    inc ? VeloIcons.INCOGNITO : VeloIcons.SEARCH, 17, VeloTheme.textSecondary(this, inc)));
            videoChipBtn.setVisibility(View.GONE);
            pillReloadBtn.setVisibility(View.GONE);
            loadProgressBar.setVisibility(View.GONE);
            return;
        }
        pillReloadBtn.setVisibility(View.VISIBLE);
        pillReloadBtn.setImageDrawable(VeloIcons.stroke(this, cur.loading ? VeloIcons.CLOSE : VeloIcons.REFRESH,
                18, VeloTheme.textSecondary(this, inc)));
        pillReloadBtn.setContentDescription(cur.loading ? "Dừng tải" : "Tải lại");

        String host = UrlClassifier.formatDisplayHost(cur.url);
        omniboxText.setText(host.isEmpty() ? cur.url : host);
        omniboxText.setTextColor(VeloTheme.textPrimary(this, inc));
        boolean https = cur.url.startsWith("https://");
        siteInfoBtn.setImageDrawable(VeloIcons.stroke(this,
                https ? VeloIcons.LOCK : VeloIcons.INFO, 17, VeloTheme.textSecondary(this, inc)));

        boolean hasVid = cur.webView != null && VeloVideoBridge.isVideoAvailable(cur.webView);
        videoChipBtn.setVisibility(hasVid ? View.VISIBLE : View.GONE);
    }

    private void persistNormalTabs() {
        if (isIncognitoMode() || storage == null) {
            return;
        }
        List<BrowserStorage.TabState> list = new ArrayList<BrowserStorage.TabState>(tabs.size());
        for (BrowserTab t : tabs) {
            list.add(new BrowserStorage.TabState(t.id, t.title, t.url));
        }
        storage.saveTabsAsync(list, false);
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
                Uri[] uris = WebChromeClient.FileChooserParams.parseResult(resultCode, data);
                pendingFileCallback.onReceiveValue(uris);
                pendingFileCallback = null;
            }
        }
    }

    @Override
    public void onVideoAvailableChanged(WebView webView, boolean available) {
        BrowserTab cur = activeTab();
        if (cur != null && cur.webView == webView) {
            videoChipBtn.setVisibility(available ? View.VISIBLE : View.GONE);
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
                mainBarsColumn.setVisibility(View.VISIBLE);
                topToolbar.setVisibility(View.VISIBLE);
                toolbarBottomDivider.setVisibility(View.VISIBLE);
                boolean bottom = VeloConfig.isBottomToolbar(this);
                if (bottomNavToolbar != null) bottomNavToolbar.setVisibility(bottom ? View.VISIBLE : View.GONE);
                if (bottomToolbarTopDivider != null) bottomToolbarTopDivider.setVisibility(bottom ? View.VISIBLE : View.GONE);
                applyThemeColorsToBars();
                rootStack.requestApplyInsets();
            }
        }
    }

    @Override
    public void onConfigurationChanged(Configuration newConfig) {
        int oldNight = lastUiNightMode;
        super.onConfigurationChanged(newConfig);
        showBars(false);
        lastUiNightMode = newConfig.uiMode & Configuration.UI_MODE_NIGHT_MASK;
        // "Theo hệ thống" theme: follow the system dark-mode switch without restarting the activity.
        if (oldNight != lastUiNightMode && activeCustomVideoView == null && !isInPipCompat()) {
            applyThemeColorsToBars();
            for (BrowserTab t : tabs) {
                if (t.webView != null) {
                    applyWebDarkSettings(t.webView);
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
        } else if (pipCropMode) {
            pipSessionFromFullscreen = true;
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
        pipSessionFromFullscreen = isInPictureInPictureMode;
        BrowserTab cur = activeTab();
        if (isInPictureInPictureMode) {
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
        VeloDnsVpnService.notifyPipModeChanged(this, isInPictureInPictureMode);
        VeloVideoBridge.onPipModeChanged(this, cur != null ? cur.webView : null,
                activeCustomVideoView, isInPictureInPictureMode);
        if (isInPictureInPictureMode) {
            applyPipWebViewScaling();
        } else {
            endPipPresentation();
        }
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

    @Override
    @SuppressWarnings("deprecation")
    public void onBackPressed() {
        if (activeCustomVideoView != null) {
            BrowserTab cur = activeTab();
            fullscreenVideoContainer.removeAllViews();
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
            return;
        }
        if (omniboxOverlay.getVisibility() == View.VISIBLE) {
            omniboxOverlay.hide();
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
        int n = tabs.size();
        int maxLive = maxLiveWebViews();
        if (n <= maxLive) {
            return;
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
        }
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
        super.onStart();
        resumeWebViewTimersIfFrozen();
    }

    @Override
    protected void onPause() {
        activityResumed = false;
        capturePipLayoutWidth();
        super.onPause();
        if (swipeRefreshLayout != null && swipeRefreshLayout.isRefreshing()) {
            swipeRefreshLayout.setRefreshing(false);
        }
        BrowserTab cur = activeTab();
        if (activeCustomVideoView != null) {
            // Android 12-16 Gesture-Swipe-Home starts onPause BEFORE onUserLeaveHint/onPictureInPictureModeChanged!
            // Arm PiP session & JS playback guard immediately so WebView/video stays alive across the gesture.
            pipSessionFromFullscreen = true;
            if (cur != null && cur.webView != null) {
                VeloVideoBridge.armPipTransition(cur.webView, true);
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
        super.onStop();
        if (!isChangingConfigurations()) {
            persistNormalTabs();
            VeloGoogleSyncManager.syncOnAppBackground(this, storage, isIncognitoMode());
        }
        boolean inPip = pipSessionFromFullscreen || isInPipCompat();
        boolean hasFs = activeCustomVideoView != null;
        boolean bgAudio = anyTabKeepingMediaAwake();
        if (!isChangingConfigurations() && shouldFreezeWebViewTimersOnBackground(inPip, hasFs, bgAudio)) {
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
        }
    }

    @Override
    protected void onResume() {
        activityResumed = true;
        super.onResume();
        if (!VeloConfig.isAutoHideBars(this)) {
            showBars(false);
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
            applyPipWebViewScaling();
        }
        resumeWebViewTimersIfFrozen();
        BrowserTab cur = activeTab();
        if (cur != null && cur.webView != null && !cur.isNtp()) {
            cur.webView.onResume();
        }
        if (!isInPipCompat() && activeCustomVideoView == null) {
            if (pipSessionFromFullscreen) {
                pipSessionFromFullscreen = false;
                if (cur != null && cur.webView != null) {
                    VeloVideoBridge.armPipTransition(cur.webView, false);
                    cur.webView.evaluateJavascript(
                            "if(window.__veloSetFsPipClean)window.__veloSetFsPipClean(false,false);", null);
                }
            }
            restoreBrowserBars();
        }
    }

    /** Shows the normal browser toolbars again after fullscreen video / PiP hid it. */
    private void restoreBrowserBars() {
        // Drop the fullscreen-video system-UI flags first: insets computed while they are still set
        // would pad the toolbars for system bars the window no longer draws under.
        updateSystemBars();
        mainBarsColumn.setVisibility(View.VISIBLE);
        topToolbar.setVisibility(View.VISIBLE);
        toolbarBottomDivider.setVisibility(View.VISIBLE);
        applyToolbarPlacement();
        boolean bottom = VeloConfig.isBottomToolbar(this);
        boolean showBottom = bottom || ytModeApplied;
        if (bottomNavToolbar != null) bottomNavToolbar.setVisibility(showBottom ? View.VISIBLE : View.GONE);
        if (bottomToolbarTopDivider != null) bottomToolbarTopDivider.setVisibility(showBottom ? View.VISIBLE : View.GONE);
        applyThemeColorsToBars();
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
