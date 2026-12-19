package com.velo.browser;

import android.content.Context;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.webkit.WebView;

/** How many tabs keep a live page: the limit, idle sleep and what is released on memory pressure. */
final class BrowserTabSleep {

    private static final String TAG = "VeloBrowser";

    private final VeloBrowserActivity ui;

    BrowserTabSleep(VeloBrowserActivity ui) {
        this.ui = ui;
    }

    private static final int MAX_LIVE_WEBVIEWS_DEFAULT = 4;
    /** Phones with a large app heap keep more background tabs alive (fewer reloads on tab switch). */
    int normalMaxLiveWebViews() {
        try {
            android.app.ActivityManager am = (android.app.ActivityManager) ui.getSystemService(Context.ACTIVITY_SERVICE);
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
    void setPreRaster(WebView wv, boolean on) {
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
        return ui.memoryGuard.effectiveBudget(normalMaxLiveWebViews(), android.os.SystemClock.uptimeMillis());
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

    void hibernateExcessBackgroundTabs() {
        hibernateTabsDownTo(maxLiveWebViews());
    }

    /** Releases the least recently used background WebViews until at most {@code maxLive} are alive. */
    int hibernateTabsDownTo(int maxLive) {
        int released = 0;
        while (released < ui.tabs.size() && hibernateOneTab(maxLive)) {
            released++;
        }
        return released;
    }

    private boolean hibernateOneTab(int maxLive) {
        int n = ui.tabs.size();
        if (n <= maxLive) {
            return false;
        }
        boolean[] live = new boolean[n];
        boolean[] awake = new boolean[n];
        long[] seq = new long[n];
        for (int i = 0; i < n; i++) {
            BrowserTab t = ui.tabs.get(i);
            live[i] = t.webView != null;
            awake[i] = isBusy(t);
            seq[i] = t.lastUsedSeq;
        }
        int victimIdx = selectTabIndexToHibernate(n, ui.activeTabIndex, live, awake, seq, maxLive);
        if (victimIdx >= 0 && victimIdx < n) {
            ui.destroyTabWebView(ui.tabs.get(victimIdx));
            return true;
        }
        return false;
    }

    /** (1.1.6) Keeps how far the tab's page was read ("Đọc tiếp"); normal tabs only. */
    void rememberReadingPosition(BrowserTab t) {
        if (t == null || ui.isIncognitoMode() || t.isNtp() || t.readPermille < 0) {
            return;
        }
        // 1.1.7: saved under the page that was read. A typed address sets tab.url before the old page is
        // left, so tab.url could name the next page (its position was lost, or the wrong page resumed).
        ReadingPositions.save(ui, t.readUrl != null ? t.readUrl : t.url, t.readPermille);
    }

    /**
     * (1.1.6) A page read before opens again at its top: continue at the saved place (once per load) and
     * offer "Về đầu trang" for a few seconds.
     */
    void maybeResumeReading(final BrowserTab tab, final WebView view, String url) {
        if (ui.isIncognitoMode() || tab.readPermille >= 0 || url.equals(tab.readResumedUrl)
                || VeloYoutubeExtractor.isYoutubeUrl(url)) {
            return;
        }
        final int permille = ReadingPositions.lookup(ui, url);
        if (permille < 0) {
            return;
        }
        tab.readResumedUrl = url;
        view.evaluateJavascript(ReadingPositions.resumeScript(permille), null);
        if (tab == ui.activeTab()) {
            ui.showUndoBar("Đọc tiếp ở " + Math.round(permille / 10f) + "%", "Về đầu trang", new Runnable() {
                @Override
                public void run() {
                    if (tab.webView == view) {
                        view.evaluateJavascript("window.scrollTo(0,0);", null);
                        ReadingPositions.forget(ui, tab.url);
                    }
                }
            });
        }
    }

    /** Loading, playing, or being read aloud: such a tab keeps its page. */
    private boolean isBusy(BrowserTab t) {
        return t.loading || holdsRenderer(t);
    }

    private boolean holdsRenderer(BrowserTab t) {
        if (t.webView == null) {
            return false;
        }
        return VeloVideoBridge.shouldKeepWebViewAwake(ui, t.webView)
                || (ui.pageReader != null && ui.pageReader.isActive() && ui.pageReader.tabKey() == t)
                || (ui.activeCustomVideoView != null && t == ui.activeTab());
    }

    /**
     * (1.3.4) Hidden pages no longer hold their renderer at the app's own priority: Android may take that
     * memory back first. A page that plays or is read aloud keeps it, or background music would stop.
     */
    void syncRendererPriority() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
            return;
        }
        for (int i = 0; i < ui.tabs.size(); i++) {
            BrowserTab t = ui.tabs.get(i);
            if (t.webView != null) {
                t.webView.setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT, !holdsRenderer(t));
            }
        }
    }

    /** One look at the moment the next background tab is due; nothing is scheduled without such a tab. */
    private final Handler idleHandler = new Handler(Looper.getMainLooper());
    private final Runnable idleCheck = new Runnable() {
        @Override
        public void run() {
            if (ui.tabCarousel != null && ui.tabCarousel.isBusy()) {
                idleHandler.postDelayed(this, MemoryGuard.IDLE_CHECK_MIN_MS); // a swipe shows the neighbour tabs
                return;
            }
            sleepIdleTabs();
        }
    };

    void stopIdleChecks() {
        idleHandler.removeCallbacks(idleCheck);
    }

    /** (1.1.6) Smart tab sleep: background tabs unused for 30 minutes release their page. */
    int sleepIdleTabs() {
        stopIdleChecks();
        if (!VeloConfig.isTabSleep(ui)) {
            return 0;
        }
        long now = System.currentTimeMillis();
        long next = Long.MAX_VALUE;
        int slept = 0;
        for (int i = 0; i < ui.tabs.size(); i++) {
            BrowserTab t = ui.tabs.get(i);
            boolean live = t.webView != null;
            boolean awake = isBusy(t);
            boolean active = i == ui.activeTabIndex;
            if (MemoryGuard.shouldSleepIdleTab(active, live, awake, t.lastUsedMs, now)) {
                rememberReadingPosition(t);
                ui.destroyTabWebView(t);
                slept++;
            } else if (live && !active) {
                next = Math.min(next, MemoryGuard.idleCheckDelayMs(awake, t.lastUsedMs, now));
            }
        }
        if (next != Long.MAX_VALUE) {
            idleHandler.postDelayed(idleCheck, next);
        }
        return slept;
    }

    boolean anyTabKeepingMediaAwake() {
        for (int i = 0; i < ui.tabs.size(); i++) {
            WebView wv = ui.tabs.get(i).webView;
            if (wv != null && VeloVideoBridge.shouldKeepWebViewAwake(ui, wv)) {
                return true;
            }
        }
        return false;
    }

    void resumeWebViewTimersIfFrozen() {
        if (!ui.webViewTimersFrozen) {
            return;
        }
        for (int i = 0; i < ui.tabs.size(); i++) {
            WebView wv = ui.tabs.get(i).webView;
            if (wv != null) {
                wv.resumeTimers();
                ui.webViewTimersFrozen = false;
                return;
            }
        }
        // No live page: the pause is still on for the next one, ensureWebView() ends it.
    }
}
