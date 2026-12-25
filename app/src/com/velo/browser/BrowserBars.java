package com.velo.browser;

import android.graphics.Bitmap;
import android.graphics.Color;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.WebChromeClient;
import android.webkit.WebView;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/** Builds the top / bottom bars, places them for each layout and keeps them in step with the active tab. */
final class BrowserBars {

    private final VeloBrowserActivity ui;

    BrowserBars(VeloBrowserActivity ui) {
        this.ui = ui;
    }

    private String siteBadgeKey = "";
    private int appliedToolbarBottomState = -1;

    void buildBrowserBars() {
        final boolean inc = ui.isIncognitoMode();
        ui.barColors.updateSystemBars();

        ui.rootStack = new FrameLayout(ui);
        ui.rootStack.setBackgroundColor(VeloTheme.bg(ui, inc));
        ui.rootStack.getViewTreeObserver().addOnGlobalLayoutListener(new android.view.ViewTreeObserver.OnGlobalLayoutListener() {
            private final android.graphics.Rect visRect = new android.graphics.Rect();

            @Override
            public void onGlobalLayout() {
                if (ui.rootStack == null) {
                    return;
                }
                View rv = ui.rootStack.getRootView();
                if (rv == null || rv.getHeight() <= 0) {
                    return;
                }
                ui.rootStack.getWindowVisibleDisplayFrame(visRect);
                boolean ime = (rv.getHeight() - visRect.bottom) > rv.getHeight() * 0.15f;
                if (ime != ui.imeKeyboardVisible) {
                    ui.imeKeyboardVisible = ime;
                    ui.island.refreshIslandVisibility();
                }
            }
        });

        ui.mainBarsColumn = new LinearLayout(ui);
        ui.mainBarsColumn.setOrientation(LinearLayout.VERTICAL);

        // 1. 56dp Top Toolbar
        ui.topToolbar = new LinearLayout(ui);
        ui.topToolbar.setTag("velo_top_toolbar");
        ui.topToolbar.setOrientation(LinearLayout.HORIZONTAL);
        ui.topToolbar.setGravity(Gravity.CENTER_VERTICAL);
        ui.topToolbar.setMinimumHeight(ui.dp(52));
        ui.topToolbar.setPadding(ui.dp(4), ui.dp(6), ui.dp(4), ui.dp(6));

        ui.homeBtn = new ImageView(ui);
        int hp = ui.dp(10);
        ui.homeBtn.setPadding(hp, hp, hp, hp);
        ui.homeBtn.setContentDescription("Trang chủ");
        ui.homeBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                ui.openUrlInCurrentTab(UrlClassifier.NTP_URL);
            }
        });
        ui.topToolbar.addView(ui.homeBtn, new LinearLayout.LayoutParams(ui.dp(44), ui.dp(44)));

        // 40dp Omnibox Pill
        ui.omniboxPill = new LinearLayout(ui);
        ui.omniboxPill.setTag("velo_omnibox_pill");
        ui.omniboxPill.setOrientation(LinearLayout.HORIZONTAL);
        ui.omniboxPill.setGravity(Gravity.CENTER_VERTICAL);
        ui.omniboxPill.setMinimumHeight(ui.dp(40));
        ui.omniboxPill.setPadding(ui.dp(5), 0, ui.dp(3), 0);

        ui.siteInfoBtn = new ImageView(ui);
        int sip = ui.dp(6);
        ui.siteInfoBtn.setPadding(sip, sip, sip, sip);
        ui.siteInfoBtn.setContentDescription("Thông tin trang");
        ui.siteInfoBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                BrowserTab cur = ui.activeTab();
                if (cur == null || cur.isNtp()) {
                    ui.openOmniboxEditor();
                } else {
                    VeloSheets.showSiteInfoSheet(ui, cur.url, inc, ui);
                }
            }
        });
        ui.omniboxPill.addView(ui.siteInfoBtn, new LinearLayout.LayoutParams(ui.dp(32), ui.dp(32)));

        // host (bold, start-aligned) over the tab position dots; the neighbour's host slides in on a swipe
        ui.omniboxText = VeloTheme.text(ui, "Tìm kiếm hoặc nhập địa chỉ web", 14.5f,
                VeloTheme.textSecondary(ui, inc), true);
        ui.omniboxText.setTag("velo_omnibox_text");
        ui.omniboxText.setSingleLine(true);
        ui.omniboxText.setEllipsize(TextUtils.TruncateAt.END);
        ui.omniboxText.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        ui.omniboxText.setIncludeFontPadding(false);
        ui.omniboxGhostText = VeloTheme.text(ui, "", 14.5f, VeloTheme.textPrimary(ui, inc), true);
        ui.omniboxGhostText.setSingleLine(true);
        ui.omniboxGhostText.setEllipsize(TextUtils.TruncateAt.END);
        ui.omniboxGhostText.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        ui.omniboxGhostText.setIncludeFontPadding(false);
        ui.omniboxGhostText.setVisibility(View.INVISIBLE);
        ui.omniboxGhostText.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        ui.omniboxTextHolder = new FrameLayout(ui);
        ui.omniboxTextHolder.setClipChildren(true);
        ui.omniboxTextHolder.addView(ui.omniboxText, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER_VERTICAL));
        ui.omniboxTextHolder.addView(ui.omniboxGhostText, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER_VERTICAL));
        ui.tabDots = new CapsuleBar.TabDots(ui);
        LinearLayout addressColumn = new LinearLayout(ui);
        addressColumn.setOrientation(LinearLayout.VERTICAL);
        addressColumn.setGravity(Gravity.CENTER_VERTICAL);
        addressColumn.setPadding(ui.dp(6), 0, ui.dp(4), 0);
        addressColumn.addView(ui.omniboxTextHolder, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        LinearLayout.LayoutParams dotsLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        dotsLp.topMargin = ui.dp(4);
        addressColumn.addView(ui.tabDots, dotsLp);
        ui.omniboxPill.addView(addressColumn, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        // 1.2.1: Auto-detected DSP Sound Tuning Chip inside Omnibox (surfaces on audio/video or when DSP is ON)
        ui.dspBarBtn = new ImageView(ui);
        ui.dspBarBtn.setTag("velo_dsp_chip");
        ui.dspBarBtn.setContentDescription("Âm thanh Velo");
        ui.dspBarBtn.setVisibility(View.GONE);
        ui.dspBarBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                ui.island.openAudioDspStudio();
            }
        });
        LinearLayout.LayoutParams dspLp = new LinearLayout.LayoutParams(ui.dp(30), ui.dp(30));
        dspLp.rightMargin = ui.dp(3);
        ui.omniboxPill.addView(ui.dspBarBtn, dspLp);

        // Contextual Video Chip inside Omnibox (appears only when video detected on active tab)
        ui.videoChipBtn = new ImageView(ui);
        ui.videoChipBtn.setTag("velo_video_chip");
        ui.videoChipBtn.setContentDescription("Video trên trang");
        ui.videoChipBtn.setVisibility(View.GONE);
        ui.videoChipBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                BrowserTab cur = ui.activeTab();
                VeloVideoBridge.showVideoActionSheet(
                        ui,
                        cur != null ? cur.webView : null,
                        ui.activeCustomVideoView);
            }
        });
        ui.omniboxPill.addView(ui.videoChipBtn, new LinearLayout.LayoutParams(ui.dp(30), ui.dp(30)));

        // Reload / stop inside the address pill (one tap, no menu trip)
        ui.pillReloadBtn = new ImageView(ui);
        ui.pillReloadBtn.setTag("velo_pill_reload");
        int prp = ui.dp(8);
        ui.pillReloadBtn.setPadding(prp, prp, prp, prp);
        ui.pillReloadBtn.setContentDescription("Tải lại");
        ui.pillReloadBtn.setVisibility(View.GONE);
        ui.pillReloadBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                BrowserTab cur = ui.activeTab();
                if (cur == null || cur.webView == null || cur.isNtp()) {
                    return;
                }
                if (cur.loading) {
                    cur.webView.stopLoading();
                    cur.loading = false;
                    ui.loadProgressBar.setVisibility(View.GONE);
                    refreshToolbarForActiveTab();
                } else {
                    ui.reloadCurrentTab();
                }
            }
        });
        ui.omniboxPill.addView(ui.pillReloadBtn, new LinearLayout.LayoutParams(ui.dp(32), ui.dp(32)));
        ui.omniboxPill.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                ui.openOmniboxEditor();
            }
        });
        // hold the address: this tab's back / forward history
        ui.omniboxPill.setOnLongClickListener(new View.OnLongClickListener() {
            @Override
            public boolean onLongClick(View v) {
                return ui.tabGestures.showTabHistory();
            }
        });

        // capsule = address pill + the load-progress ring drawn over its border
        ui.capsuleFrame = new FrameLayout(ui);
        ui.capsuleFrame.setTag("velo_capsule");
        ui.capsuleFrame.addView(ui.omniboxPill, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        LinearLayout.LayoutParams pillLp = new LinearLayout.LayoutParams(0, ui.dp(44), 1f);
        pillLp.leftMargin = ui.dp(2);
        pillLp.rightMargin = ui.dp(4);
        ui.topToolbar.addView(ui.capsuleFrame, pillLp);

        // Rounded-Square Tab Counter `[1]`
        ui.tabCounterBtn = new FrameLayout(ui);
        ui.tabCounterBtn.setTag("velo_tab_switcher_btn");
        ui.tabCounterBtn.setContentDescription("Chuyển tab");
        ui.tabCounterBox = VeloTheme.text(ui, "1", 10.5f, VeloTheme.textPrimary(ui, inc), true);
        ui.tabCounterBox.setGravity(Gravity.CENTER);
        FrameLayout.LayoutParams boxLp = new FrameLayout.LayoutParams(ui.dp(19), ui.dp(19), Gravity.CENTER);
        ui.tabCounterBtn.addView(ui.tabCounterBox, boxLp);
        ui.tabCounterBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                ui.showTabSwitcher();
            }
        });
        ui.tabCounterBtn.setOnLongClickListener(new View.OnLongClickListener() {
            @Override
            public boolean onLongClick(View v) {
                ui.menus.showTabQuickMenu();
                return true;
            }
        });
        // [count | +]: the tab count opens the switcher, "+" opens a new tab (hold: more ways to open one)
        ui.newTabBtn = new ImageView(ui);
        ui.newTabBtn.setTag("velo_new_tab_btn");
        int ntp = ui.dp(10);
        ui.newTabBtn.setPadding(ntp, ntp, ntp, ntp);
        ui.newTabBtn.setContentDescription("Tab mới");
        ui.newTabBtn.setImageDrawable(VeloIcons.stroke(ui, VeloIcons.PLUS, 20, Color.WHITE));
        ui.newTabBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                ui.openNewTab();
            }
        });
        ui.newTabBtn.setOnLongClickListener(new View.OnLongClickListener() {
            @Override
            public boolean onLongClick(View v) {
                ui.tabGestures.showPlusMenu(v);
                return true;
            }
        });
        ui.newTabBtn.setOnTouchListener(new View.OnTouchListener() {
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
                PlusMenu m = ui.plusMenu;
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
        ui.tabSplitBtn = new LinearLayout(ui);
        ui.tabSplitBtn.setTag("velo_tab_split");
        ui.tabSplitBtn.setOrientation(LinearLayout.HORIZONTAL);
        ui.tabSplitBtn.setGravity(Gravity.CENTER_VERTICAL);
        ui.tabSplitShape = VeloGlass.pane(ui, VeloGlass.pick(ui, 99f, 20f), 0).clear();
        ui.tabSplitBtn.setBackground(ui.tabSplitShape);
        ui.tabSplitBtn.addView(ui.tabCounterBtn, new LinearLayout.LayoutParams(ui.dp(40), ui.dp(40)));
        ui.tabSplitDivider = new View(ui);
        LinearLayout.LayoutParams divLp = new LinearLayout.LayoutParams(Math.max(1, ui.dp(1)), ui.dp(20));
        ui.tabSplitBtn.addView(ui.tabSplitDivider, divLp);
        ui.tabSplitBtn.addView(ui.newTabBtn, new LinearLayout.LayoutParams(ui.dp(42), ui.dp(40)));
        ui.topToolbar.addView(ui.tabSplitBtn, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ui.dp(40)));

        // 3-Dot Vertical Overflow Button `⋮`
        ui.menuBtn = new ImageView(ui);
        ui.menuBtn.setTag("velo_menu_btn");
        int mp = ui.dp(9);
        ui.menuBtn.setPadding(mp, mp, mp, mp);
        ui.menuBtn.setContentDescription("Tùy chọn khác");
        ui.menuBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                ui.menus.openOverflowMenu();
            }
        });
        ui.topToolbar.addView(ui.menuBtn, new LinearLayout.LayoutParams(ui.dp(40), ui.dp(44)));

        ui.mainBarsColumn.addView(ui.topToolbar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        ui.toolbarBottomDivider = new View(ui);
        ui.mainBarsColumn.addView(ui.toolbarBottomDivider, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 1));

        // 2dp Blue Horizontal Progress Bar
        ui.loadProgressBar = new ProgressBar(ui, null, android.R.attr.progressBarStyleHorizontal);
        ui.loadProgressBar.setMax(100);
        ui.loadProgressBar.setVisibility(View.GONE);
        ui.mainBarsColumn.addView(ui.loadProgressBar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ui.dp(2)));

        // Find-in-page bar (hidden until requested)
        ui.findUi.buildFindInPageBar();
        ui.mainBarsColumn.addView(ui.findBar);
        ui.translate.buildTranslateBar();
        ui.ytStatusSpacer = new FrameLayout(ui);
        ui.ytStatusSpacer.setTag("velo_yt_status_spacer");

        // Main Viewport with M3 Pull-to-Refresh (NTP or active tab's WebView)
        ui.swipeRefreshLayout = new PullToRefreshLayout(ui);
        ui.swipeRefreshLayout.setCallback(new PullToRefreshLayout.Callback() {
            @Override
            public boolean canStartRefresh() {
                BrowserTab cur = ui.activeTab();
                return cur != null && !cur.isNtp() && cur.webView != null
                        && cur.webView.getVisibility() == View.VISIBLE
                        && ui.activeCustomVideoView == null
                        && !ui.pip.isInPipCompat() && !ui.pipSessionFromFullscreen
                        && !ui.ytModeApplied;
            }

            @Override
            public boolean canActiveContentScrollUp() {
                BrowserTab cur = ui.activeTab();
                return cur == null || cur.webView == null
                        || cur.webView.getScrollY() > 0
                        || cur.webView.canScrollVertically(-1);
            }

            @Override
            public void onRefreshTriggered() {
                ui.reloadCurrentTab();
            }
        });
        ui.swipeRefreshLayout.setShieldCounter(new PullToRefreshLayout.ShieldCounter() {
            @Override
            public int blockedHere() {
                BrowserTab cur = ui.activeTab();
                return cur == null || cur.isNtp() ? 0 : cur.blockedThisPage.get();
            }
        });
        ui.viewportContainer = ui.swipeRefreshLayout;
        ui.ntpView = new NewTabPageView(ui, inc, ui.storage, new NewTabPageView.Listener() {
            @Override
            public void onOpenSearchOverlay() {
                ui.openOmniboxEditor();
            }

            @Override
            public void onOpenVoiceSearch() {
                ui.launchVoiceSearch();
            }

            @Override
            public void onOpenAssistant() {
                VeloAssistantActivity.launch(ui, true);
            }

            @Override
            public void onOpenUrl(String url) {
                ui.openUrlInCurrentTab(url);
            }

            @Override
            public void onOpenShields() {
                VeloShieldsActivity.launch(ui, null);
            }

            @Override
            public void onOpenDns() {
                VeloSecureDnsActivity.launch(ui);
            }

            @Override
            public void onSwitchToNormal() {
                ui.switchToNormalTabs();
            }

            @Override
            public boolean isSearchOverlayOpen() {
                return (ui.omniboxOverlay != null && ui.omniboxOverlay.getVisibility() == View.VISIBLE)
                        || (ui.tabSwitcherOverlay != null && ui.tabSwitcherOverlay.getVisibility() == View.VISIBLE);
            }
        });
        ui.viewportContainer.addView(ui.ntpView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        ui.mainBarsColumn.addView(ui.viewportContainer, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        ui.viewportContainer.addOnLayoutChangeListener(new View.OnLayoutChangeListener() {
            @Override
            public void onLayoutChange(View v, int l, int t, int r, int b, int ol, int ot, int or, int ob) {
                if (ui.activityResumed && !ui.pip.isInPipCompat() && !ui.pipWebViewScaled && !ui.pipCropMode) {
                    BrowserTab cur = ui.activeTab();
                    if (cur != null && cur.webView != null && cur.webView.getWidth() > 0
                            && cur.webView.getHeight() > 0) {
                        ui.pipLayoutWidthPx = cur.webView.getWidth();
                        ui.pipLayoutHeightPx = cur.webView.getHeight();
                    }
                }
                if (ui.pipCropMode && ui.pip.isInPipCompat()) {
                    ui.pip.applyPipWebViewScaling();
                } else if ((ui.pipWebViewScaled || ui.pip.isInPipCompat()) && ((r - l) != (or - ol) || (b - t) != (ob - ot))) {
                    v.post(new Runnable() {
                        @Override
                        public void run() {
                            ui.pip.applyPipWebViewScaling();
                        }
                    });
                }
            }
        });

        ui.bottomToolbarTopDivider = new View(ui);
        ui.bottomNavToolbar = new LinearLayout(ui);
        ui.bottomNavToolbar.setTag("velo_bottom_nav_toolbar");
        ui.bottomNavToolbar.setOrientation(LinearLayout.HORIZONTAL);
        ui.bottomNavToolbar.setGravity(Gravity.CENTER_VERTICAL);
        ui.bottomNavToolbar.setMinimumHeight(ui.dp(50));
        ui.bottomNavToolbar.setPadding(ui.dp(4), ui.dp(2), ui.dp(4), ui.dp(2));

        ui.navBackBtn = new ImageView(ui);
        int nbp = ui.dp(11);
        ui.navBackBtn.setPadding(nbp, nbp, nbp, nbp);
        ui.navBackBtn.setContentDescription("Quay lại trang trước");
        ui.navBackBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                BrowserTab cur = ui.activeTab();
                if (cur != null && !cur.isNtp()) {
                    if (cur.webView != null && cur.webView.canGoBack()) {
                        cur.webView.goBack();
                    } else {
                        ui.openUrlInCurrentTab(UrlClassifier.NTP_URL);
                    }
                    refreshToolbarForActiveTab();
                }
            }
        });

        // 1.3.0: hold Back = this tab's history (same list as holding the address)
        ui.navBackBtn.setOnLongClickListener(new View.OnLongClickListener() {
            @Override
            public boolean onLongClick(View v) {
                v.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS);
                return ui.tabGestures.showTabHistory();
            }
        });

        ui.navForwardBtn = new ImageView(ui);
        ui.navForwardBtn.setPadding(nbp, nbp, nbp, nbp);
        ui.navForwardBtn.setContentDescription("Tiến tới trang sau");
        ui.navForwardBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                BrowserTab cur = ui.activeTab();
                if (cur != null && cur.webView != null && cur.webView.canGoForward()) {
                    cur.webView.goForward();
                    refreshToolbarForActiveTab();
                }
            }
        });

        ui.rootStack.addView(ui.mainBarsColumn, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // Dedicated Fullscreen Video Container (100% pure video for WebChromeClient.onShowCustomView, Swipe-Seek & PiP)
        // Fullscreen web video: brightness / volume / seek gestures, double-tap seek, lock, rotate, speed
        ui.fullscreenVideoContainer = new FullscreenVideoLayer(ui, new FullscreenVideoLayer.Host() {
            @Override
            public WebView activeWebView() {
                BrowserTab cur = ui.activeTab();
                return cur != null ? cur.webView : null;
            }

            @Override
            public void exitFullscreen() {
                ui.exitVideoFullscreen();
            }

            @Override
            public void enterPip() {
                BrowserTab cur = ui.activeTab();
                VeloVideoBridge.enterVideoOnlyPip(ui, cur != null ? cur.webView : null,
                        ui.activeCustomVideoView, false);
            }

            @Override
            public void downloadVideo() {
                BrowserTab cur = ui.activeTab();
                VeloVideoBridge.downloadFromPlayer(cur != null ? cur.webView : null);
            }
        });
        ui.fullscreenVideoContainer.setBackgroundColor(Color.BLACK);
        ui.fullscreenVideoContainer.setVisibility(View.GONE);
        ui.fullscreenVideoContainer.addOnLayoutChangeListener(new View.OnLayoutChangeListener() {
            @Override
            public void onLayoutChange(View v, int l, int t, int r, int b, int ol, int ot, int or, int ob) {
                if (ui.activeCustomVideoView != null && (r - l) > 48 && (b - t) > 36
                        && ((r - l) != (or - ol) || (b - t) != (ob - ot))) {
                    BrowserTab cur = ui.activeTab();
                    VeloVideoBridge.syncBrowserPipState(ui,
                            cur != null ? cur.webView : null, ui.activeCustomVideoView);
                }
            }
        });
        ui.rootStack.addView(ui.fullscreenVideoContainer, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // YouTube app mode: the address bar is hidden, so the bottom bar also offers search / address entry
        ui.ytSearchBtn = new ImageView(ui);
        ui.ytSearchBtn.setTag("velo_yt_search_btn");
        int ysp = ui.dp(11);
        ui.ytSearchBtn.setPadding(ysp, ysp, ysp, ysp);
        ui.ytSearchBtn.setContentDescription("Tìm kiếm hoặc nhập địa chỉ");
        ui.ytSearchBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                ui.openOmniboxEditor();
            }
        });
        ui.ytDspBtn = new ImageView(ui);
        ui.ytDspBtn.setTag("velo_yt_dsp_btn");
        ui.ytDspBtn.setPadding(ysp, ysp, ysp, ysp);
        ui.ytDspBtn.setContentDescription("Âm thanh Velo");
        ui.ytDspBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                ui.island.openAudioDspStudio();
            }
        });

        // Full-screen Tab Switcher Overlay
        ui.tabSwitcherOverlay = new TabSwitcherView(ui, inc, new TabSwitcherView.Listener() {
            @Override
            public void onSelectTab(int index) {
                ui.selectTabFromSwitcher(index);
            }

            @Override
            public void onCloseTab(int index) {
                ui.closeTabAt(index);
                if (ui.tabs.isEmpty()) {
                    if (ui.isIncognitoMode()) {
                        ui.wipeIncognitoAndFinish();
                        return;
                    }
                    ui.createNewTab(UrlClassifier.NTP_URL, true);
                    ui.hideTabSwitcher();
                } else {
                    ui.refreshTabSwitcherCards();
                }
            }

            @Override
            public void onNewTab() {
                ui.hideTabSwitcher();
                ui.createNewTab(UrlClassifier.NTP_URL, true);
            }

            @Override
            public void onSwitchBrowserMode(boolean targetIncognito) {
                ui.tabSwitcherOverlay.setVisibility(View.GONE);
                if (targetIncognito && !ui.isIncognitoMode()) {
                    ui.openIncognitoWithEclipse();
                } else if (!targetIncognito && ui.isIncognitoMode()) {
                    ui.switchToNormalTabs();
                }
            }

            @Override
            public void onCloseAllTabs() {
                ui.closeAllTabs();
                ui.hideTabSwitcher();
            }

            @Override
            public void onDismissSwitcher() {
                ui.hideTabSwitcher();
            }
        });
        ui.tabSwitcherOverlay.setVisibility(View.GONE);
        ui.rootStack.addView(ui.tabSwitcherOverlay, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // Full-screen Omnibox Search Overlay
        ui.omniboxOverlay = new OmniboxOverlay(ui, inc, ui.storage, new OmniboxOverlay.Listener() {
            @Override
            public void onSubmitInput(String rawInput) {
                ui.openUserTypedInput(rawInput);
            }

            @Override
            public void onVoiceSearchRequested() {
                ui.launchVoiceSearch();
            }

            @Override
            public void onDismissOverlay() {
                // Returned to active tab: the NTP light layers come back
                if (ui.ntpView != null) {
                    ui.ntpView.warpIn();
                }
                if (ui.rootStack != null) {
                    ui.rootStack.post(ui.islandSyncRunnable);
                }
                ui.barsHider().pageSettled(); // 1.3.0: page box sized while still, not at the next scroll
            }
        });
        ui.omniboxOverlay.setVisibility(View.GONE);
        ui.rootStack.addView(ui.omniboxOverlay, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        ui.barColors.applyThemeColorsToBars();
    }

    /** Last colour handed to the tint controller (0 = theme). */
    private int pageTintRequested = 0;

    private int appliedRingColor = 0;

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
        BrowserTab cur = ui.activeTab();
        return cur != null && !cur.isNtp() && !cur.desktopMode
                && VeloConfig.isYoutubeAppMode(ui) && isYoutubeAppHost(cur.url);
    }

    static void detachFromParent(View v) {
        if (v != null && v.getParent() instanceof ViewGroup) {
            ((ViewGroup) v.getParent()).removeView(v);
        }
    }

    /**
     * 1.3.1 single bar (top or bottom), ordered for the thumb: Home | capsule | tab box | + | ⋮ — every
     * button 48 dp tall on its frosted disc; "+" opens a new tab in one tap (hold-drag-release: PlusMenu),
     * the menu sits in the corner. Left-handed: the same row mirrored (menu in the bottom-left corner).
     */
    private void addMergedBarItems(LinearLayout bar) {
        boolean left = VeloConfig.isLeftHanded(ui);
        List<View> items = new ArrayList<>();
        List<LinearLayout.LayoutParams> lps = new ArrayList<>();
        if (VeloConfig.isShowBackButton(ui)) {
            items.add(ui.homeBtn);
            lps.add(new LinearLayout.LayoutParams(ui.dp(44), ui.dp(48)));
        }
        LinearLayout.LayoutParams pillLp = new LinearLayout.LayoutParams(0, ui.dp(44), 1f);
        pillLp.leftMargin = ui.dp(2);
        pillLp.rightMargin = ui.dp(2);
        ui.capsuleFrame.setMinimumWidth(ui.dp(112));
        items.add(ui.capsuleFrame);
        lps.add(pillLp);
        placeTabCounter(false);
        items.add(ui.tabCounterBtn);
        lps.add(new LinearLayout.LayoutParams(ui.dp(44), ui.dp(48)));
        items.add(ui.newTabBtn);
        lps.add(new LinearLayout.LayoutParams(ui.dp(44), ui.dp(48)));
        items.add(ui.menuBtn);
        lps.add(new LinearLayout.LayoutParams(ui.dp(48), ui.dp(48)));
        if (left) {
            Collections.reverse(items);
            Collections.reverse(lps);
        }
        for (int i = 0; i < items.size(); i++) {
            bar.addView(items.get(i), lps.get(i));
        }
        ui.mergedBarLayout = true;
    }

    /** First run after installing (not after an update): firstInstallTime == lastUpdateTime. */
    boolean isFreshInstall() {
        try {
            android.content.pm.PackageInfo pi = ui.getPackageManager().getPackageInfo(ui.getPackageName(), 0);
            return pi.firstInstallTime == pi.lastUpdateTime;
        } catch (Exception e) {
            return false;
        }
    }

    /** 1.3.0: people who updated keep the top bar; once, a short offer to try the bar at the bottom. */
    void maybeOfferBottomBar() {
        if (ui.isIncognitoMode() || !VeloConfig.takeBottomBarOffer(ui)) {
            return;
        }
        VeloSheet sheet = new VeloSheet(ui, false);
        sheet.title("Đưa thanh công cụ xuống dưới?",
                "Nút Trang chủ, ô tab và nút 3 chấm nằm ngay dưới ngón cái — dễ bấm bằng một tay. "
                        + "Đổi lại bất cứ lúc nào trong Cài đặt › Thanh địa chỉ & cử chỉ.");
        sheet.buttons(new String[]{"Dùng thanh dưới", "Giữ ở trên"}, new Runnable[]{new Runnable() {
            @Override
            public void run() {
                VeloConfig.setToolbarLayout(ui, VeloConfig.LAYOUT_BOTTOM_MERGED);
                applyToolbarPlacement();
            }
        }, null});
        sheet.show();
    }

    /** The tab count and "+" sit in the split button in 2-bar mode, or as separate discs on the single bar. */
    private void placeTabCounter(boolean inSplit) {
        if (inSplit) {
            if (ui.tabCounterBtn.getParent() != ui.tabSplitBtn) {
                detachFromParent(ui.tabCounterBtn);
                ui.tabSplitBtn.addView(ui.tabCounterBtn, 0, new LinearLayout.LayoutParams(ui.dp(40), ui.dp(40)));
            }
            if (ui.newTabBtn.getParent() != ui.tabSplitBtn) {
                detachFromParent(ui.newTabBtn);
                int ntp = ui.dp(10);
                ui.newTabBtn.setPadding(ntp, ntp, ntp, ntp);
                ui.tabSplitBtn.addView(ui.newTabBtn, new LinearLayout.LayoutParams(ui.dp(42), ui.dp(40)));
            }
        } else {
            detachFromParent(ui.tabCounterBtn);
            detachFromParent(ui.newTabBtn);
            ui.newTabBtn.setPadding(0, 0, 0, 0);
        }
    }

    private FrameLayout wrapBottomSlot(View actionBtn, int w, int h) {
        detachFromParent(actionBtn);
        FrameLayout slot = new FrameLayout(ui);
        slot.addView(actionBtn, new FrameLayout.LayoutParams(w, h, Gravity.CENTER));
        return slot;
    }

    void applyToolbarPlacement() {
        if (ui.mainBarsColumn == null || ui.topToolbar == null || ui.viewportContainer == null) {
            return;
        }
        boolean bottom = VeloConfig.isBottomToolbar(ui);
        boolean merged = VeloConfig.isMergedBottomToolbar(ui);
        boolean yt = computeYoutubeMode();
        int target = (bottom ? 1 : 0) | (yt ? 2 : 0) | (merged ? 4 : 0)
                | (VeloConfig.isShowBackButton(ui) ? 8 : 0) | (VeloConfig.isLeftHanded(ui) ? 16 : 0)
                | (VeloConfig.isHideBarsFully(ui) ? 32 : 0); // other bars leave the page: sized anew
        if (appliedToolbarBottomState == target) {
            return;
        }
        appliedToolbarBottomState = target;
        ui.ytModeApplied = yt;
        ui.resetBarsHidden();

        if (ui.tabStrip != null) {
            ui.tabStrip.dismissNow();
        }
        if (ui.plusMenu != null) {
            ui.plusMenu.dismiss();
        }
        ui.mergedBarLayout = false;
        detachFromParent(ui.homeBtn);
        detachFromParent(ui.capsuleFrame);
        detachFromParent(ui.tabSplitBtn);
        detachFromParent(ui.newTabBtn);
        detachFromParent(ui.menuBtn);
        detachFromParent(ui.navBackBtn);
        detachFromParent(ui.navForwardBtn);
        detachFromParent(ui.ytSearchBtn);
        detachFromParent(ui.ytDspBtn);
        ui.topToolbar.removeAllViews();
        ui.bottomNavToolbar.removeAllViews();
        placeTabCounter(!yt);
        ui.barColors.placeProgressBar(!yt);

        if (yt) {
            // YouTube app mode: no address bar; every browser action + Chỉnh âm DSP stays one tap away at the bottom.
            LinearLayout.LayoutParams slotLp = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            View[] order = {ui.navBackBtn, ui.navForwardBtn, ui.homeBtn, ui.ytSearchBtn, ui.ytDspBtn, ui.tabCounterBtn, ui.menuBtn};
            if (VeloConfig.isLeftHanded(ui)) {
                Collections.reverse(Arrays.asList(order)); // 1.3.0: menu under the left thumb here too
            }
            for (View b : order) {
                ui.bottomNavToolbar.addView(wrapBottomSlot(b, ui.dp(42), ui.dp(44)), new LinearLayout.LayoutParams(slotLp));
            }
        } else if (merged) {
            // One bar at the bottom: capsule | [count | +] | Menu (status bar gets a plain spacer)
            addMergedBarItems(ui.bottomNavToolbar);
        } else if (bottom) {
            // Top bar: the full-width capsule only
            LinearLayout.LayoutParams pillLp = new LinearLayout.LayoutParams(0, ui.dp(42), 1f);
            pillLp.leftMargin = ui.dp(8);
            pillLp.rightMargin = ui.dp(8);
            ui.topToolbar.addView(ui.capsuleFrame, pillLp);

            // Bottom navigation bar: Home | Forward | [count | +] | Menu (left-handed: mirrored)
            LinearLayout.LayoutParams slotLp = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            LinearLayout.LayoutParams splitSlotLp = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.6f);
            List<View> slots = new ArrayList<>();
            List<LinearLayout.LayoutParams> slotLps = new ArrayList<>();
            slots.add(wrapBottomSlot(ui.homeBtn, ui.dp(42), ui.dp(42)));
            slotLps.add(new LinearLayout.LayoutParams(slotLp));
            slots.add(wrapBottomSlot(ui.navForwardBtn, ui.dp(42), ui.dp(42)));
            slotLps.add(new LinearLayout.LayoutParams(slotLp));
            slots.add(wrapBottomSlot(ui.tabSplitBtn, ViewGroup.LayoutParams.WRAP_CONTENT, ui.dp(40)));
            slotLps.add(splitSlotLp);
            slots.add(wrapBottomSlot(ui.menuBtn, ui.dp(42), ui.dp(42)));
            slotLps.add(new LinearLayout.LayoutParams(slotLp));
            if (VeloConfig.isLeftHanded(ui)) {
                Collections.reverse(slots);
                Collections.reverse(slotLps);
            }
            for (int i = 0; i < slots.size(); i++) {
                ui.bottomNavToolbar.addView(slots.get(i), slotLps.get(i));
            }
        } else {
            // Single top bar: capsule | [count | +] | Menu
            addMergedBarItems(ui.topToolbar);
        }

        ui.mainBarsColumn.removeAllViews();
        detachFromParent(ui.ytStatusSpacer);
        detachFromParent(ui.translateBar);
        String[] order = merged && !yt ? computeMergedBottomOrder() : computeBarsChildOrder(bottom, yt);
        for (String slot : order) {
            if ("status_spacer".equals(slot)) {
                ui.mainBarsColumn.addView(ui.ytStatusSpacer, new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            } else if ("translate".equals(slot)) {
                ui.mainBarsColumn.addView(ui.translateBar, new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            } else if ("address_bar".equals(slot)) {
                ui.mainBarsColumn.addView(ui.topToolbar, new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            } else if ("divider".equals(slot)) {
                ui.mainBarsColumn.addView(ui.toolbarBottomDivider, new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, 1));
            } else if ("progress".equals(slot)) {
                if (!ui.progressInCapsule) {
                    ui.mainBarsColumn.addView(ui.loadProgressBar, new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT, ui.dp(2)));
                }
            } else if ("find".equals(slot)) {
                ui.mainBarsColumn.addView(ui.findBar, new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            } else if ("viewport".equals(slot)) {
                ui.mainBarsColumn.addView(ui.viewportContainer, new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
            } else if ("bottom_divider".equals(slot)) {
                ui.mainBarsColumn.addView(ui.bottomToolbarTopDivider, new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, 1));
            } else if ("bottom_toolbar".equals(slot)) {
                ui.mainBarsColumn.addView(ui.bottomNavToolbar, new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            }
        }
        ui.topToolbar.setPadding(ui.dp(6), ui.dp(6), ui.dp(6), ui.dp(6));
        ui.bottomNavToolbar.setPadding(merged && !yt ? ui.dp(6) : ui.dp(8), ui.dp(merged && !yt ? 6 : 4),
                merged && !yt ? ui.dp(6) : ui.dp(8), ui.dp(merged && !yt ? 6 : 4));
        ui.viewportContainer.setPadding(0, 0, 0, 0);
        ui.ytStatusSpacer.setPadding(0, 0, 0, 0);
        WindowInsetsApplier.applySplitBrowserBarsInsets(ui.rootStack, (yt || merged) ? ui.ytStatusSpacer : ui.topToolbar,
                ui.viewportContainer,
                (bottom || yt) ? ui.bottomNavToolbar : null, ui.tabSwitcherOverlay, ui.omniboxOverlay);
        if (ui.bottomNavToolbar != null) {
            ui.bottomNavToolbar.setVisibility((bottom || yt) ? View.VISIBLE : View.GONE);
        }
        if (ui.bottomToolbarTopDivider != null) {
            ui.bottomToolbarTopDivider.setVisibility((bottom || yt) ? View.VISIBLE : View.GONE);
        }
        ui.barColors.updateSystemBars();
        if (ui.omniboxPillShape != null) {
            ui.barColors.applyBarForeground(); // the tab count changes look between the split button and a plain button
        }
        refreshToolbarForActiveTab();
    }

    void refreshToolbarForActiveTab() {
        boolean inc = ui.isIncognitoMode();
        BrowserTab cur = ui.activeTab();
        if (appliedToolbarBottomState != -1 && ui.activeCustomVideoView == null && !ui.pip.isInPipCompat()
                && computeYoutubeMode() != ui.ytModeApplied) {
            applyToolbarPlacement();
            ui.barColors.pageTint().reapply(); // YouTube app mode has its own bar colours
            ui.barColors.updateSystemBars();
        }
        ui.translate.updateTranslateBar();
        VeloVideoBridge.syncBrowserPipState(ui, cur != null ? cur.webView : null, ui.activeCustomVideoView);
        String count = ui.tabs.size() > 99 ? "99+" : String.valueOf(Math.max(1, ui.tabs.size()));
        if (!TextUtils.equals(ui.tabCounterBox.getText(), count)) {
            ui.tabCounterBox.setText(count); // 1.3.0: same text again still relaid out the bar on every page event
            ui.tabCounterBtn.setContentDescription("Chuyển tab, đang mở " + ui.tabs.size() + " tab");
        }
        if (ui.tabDots != null && (ui.tabCarousel == null || !ui.tabCarousel.isBusy())) {
            ui.tabDots.set(ui.tabs.size(), ui.activeTabIndex);
            ui.tabDots.setVisibility(ui.tabs.size() > 1 ? View.VISIBLE : View.GONE);
        }
        int ring = ui.barColors.ringColor();
        if (ui.pillRing != null && ring != appliedRingColor) {
            appliedRingColor = ring;
            ui.pillRing.setColor(ring);
        }
        ui.island.updateReadingIsland();

        boolean canBack = cur != null && !cur.isNtp();
        boolean canFwd = cur != null && !cur.isNtp() && cur.webView != null && cur.webView.canGoForward();
        if (ui.navBackBtn != null) {
            ui.navBackBtn.setEnabled(canBack);
            ui.navBackBtn.setAlpha(canBack ? 1.0f : 0.36f);
        }
        ui.homeBtn.setEnabled(canBack); // rests dimmed on the home page itself
        ui.homeBtn.setAlpha(canBack ? 1.0f : 0.36f);
        if (ui.navForwardBtn != null) {
            ui.navForwardBtn.setEnabled(canFwd);
            ui.navForwardBtn.setAlpha(canFwd ? 1.0f : 0.36f);
        }

        int wantTint = cur == null || cur.isNtp() ? 0 : cur.pageTint;
        if (wantTint != pageTintRequested) {
            pageTintRequested = wantTint;
            ui.barColors.pageTint().set(wantTint, true);
        }
        int barPri = ui.barColors.pageTint().shownForeground();
        int barSec = ui.barColors.pageTint().shownSecondary();
        if (cur == null || cur.isNtp()) {
            ui.omniboxText.setText("Tìm kiếm hoặc nhập địa chỉ web");
            ui.omniboxText.setTextColor(barSec);
            setSiteIcon("ntp:" + inc, VeloIcons.stroke(ui,
                    inc ? VeloIcons.INCOGNITO : VeloIcons.SEARCH, 17, barSec), true);
            ui.videoChipBtn.setVisibility(View.GONE);
            ui.island.refreshDspUiControls();
            ui.pillReloadBtn.setVisibility(View.GONE);
            pillReloadKey = null;
            ui.loadProgressBar.setVisibility(View.GONE);
            return;
        }
        ui.pillReloadBtn.setVisibility(View.VISIBLE);
        // 1.3.0: this runs on every progress/title/URL event; rebuild the icon only when it changes
        String reloadKey = (cur.loading ? "x" : "r") + barSec;
        if (!reloadKey.equals(pillReloadKey)) {
            pillReloadKey = reloadKey;
            ui.pillReloadBtn.setImageDrawable(VeloIcons.stroke(ui, cur.loading ? VeloIcons.CLOSE : VeloIcons.REFRESH,
                    18, barSec));
            ui.pillReloadBtn.setContentDescription(cur.loading ? "Dừng tải" : "Tải lại");
        }

        String host = UrlClassifier.formatDisplayHost(cur.url);
        String shown = host.isEmpty() ? cur.url : host;
        if (!TextUtils.equals(ui.omniboxText.getText(), shown)) {
            ui.omniboxText.setText(shown); // same text again would still relayout the whole bar
        }
        ui.omniboxText.setTextColor(barPri);
        updateSiteBadge(cur, barSec);

        boolean hasVid = cur.webView != null && VeloVideoBridge.isVideoAvailable(cur.webView);
        ui.videoChipBtn.setVisibility(hasVid ? View.VISIBLE : View.GONE);
        ui.island.refreshDspUiControls();
    }

    /** Site icon in the capsule: favicon / letter badge on secure pages, a red warning on plain http. */
    /** Reload/stop icon currently set in the capsule ("x"/"r" + colour). */
    private String pillReloadKey;

    private void updateSiteBadge(BrowserTab cur, int barSec) {
        boolean inc = ui.isIncognitoMode();
        String url = cur.url != null ? cur.url : "";
        String host = UrlClassifier.extractHost(url);
        if (url.startsWith("http://")) {
            setSiteIcon("http:" + host, VeloIcons.stroke(ui, VeloIcons.WARNING, 17, 0xFFE5484D), true);
            ui.siteInfoBtn.setContentDescription("Kết nối không an toàn. Thông tin trang");
            return;
        }
        if (!url.startsWith("https://") || host.isEmpty()) {
            setSiteIcon("info:", VeloIcons.stroke(ui, VeloIcons.INFO, 17, barSec), true);
            ui.siteInfoBtn.setContentDescription("Thông tin trang");
            return;
        }
        Bitmap icon = cur.favicon != null && host.equals(cur.faviconHost) && !cur.favicon.isRecycled()
                ? cur.favicon : null;
        boolean dark = ui.barColors.pageTint().barDark();
        int color = cur.pageTint != 0 && !inc
                ? VeloMotionSpec.photonTone(cur.pageTint, VeloTheme.accent(ui, inc), false)
                : VeloMotionSpec.badgeColor(host);
        String key = "site:" + host + ":" + (icon != null ? System.identityHashCode(icon) : 0) + ":" + color + ":" + dark;
        ui.siteInfoBtn.setContentDescription("Thông tin trang " + host);
        if (key.equals(siteBadgeKey)) {
            return;
        }
        setSiteIcon(key, new CapsuleBar.Badge(ui, icon, VeloMotionSpec.badgeLetter(host), color, dark), false);
    }

    /** {@code tinted}: a one-colour stroke icon (recoloured with the bar); badges keep their own colours. */
    private void setSiteIcon(String key, android.graphics.drawable.Drawable d, boolean tinted) {
        if (key.equals(siteBadgeKey)) {
            return;
        }
        siteBadgeKey = key;
        int pad = tinted ? ui.dp(7) : ui.dp(4);
        ui.siteInfoBtn.setPadding(pad, pad, pad, pad);
        ui.siteInfoBtn.setImageDrawable(d);
        ui.siteInfoBtn.clearColorFilter();
        if (siteIconFollowsBar()) {
            BrowserBarColors.tintIcon(ui.siteInfoBtn, ui.barColors.pageTint().shownSecondary());
        }
    }

    /** Search / info icons follow the bar's ink colour; the red warning and site badges keep theirs. */
    boolean siteIconFollowsBar() {
        return siteBadgeKey.startsWith("ntp:") || siteBadgeKey.startsWith("info:");
    }
}
