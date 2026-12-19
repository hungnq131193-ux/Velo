package com.velo.browser;

import java.io.File;

/** Velo 1.3.4: hidden pages give memory back, idle check on time, short CPU lease, split browser screen. */
public final class Velo134Test {

    public static void main(String[] args) throws Exception {
        idleCheck();
        wakeLease();
        rendererPriority();
        mediaLocks();
        browserScreenIsSplit();
        System.out.println("Velo134Test OK");
    }

    static void idleCheck() throws Exception {
        long idle = MemoryGuard.TAB_IDLE_SLEEP_MS;
        long now = 100 * idle;
        assert MemoryGuard.idleCheckDelayMs(false, now, now) == idle;
        long used = now - idle + 5 * 60_000L;
        long d = MemoryGuard.idleCheckDelayMs(false, used, now);
        assert d == 5 * 60_000L : "looks exactly when the tab is due";
        assert MemoryGuard.shouldSleepIdleTab(false, true, false, used, now + d) : "and it sleeps at that look";
        assert MemoryGuard.idleCheckDelayMs(false, 1L, now) == MemoryGuard.IDLE_CHECK_MIN_MS : "never a tight loop";
        assert MemoryGuard.idleCheckDelayMs(false, now + 10 * idle, now) == idle : "clock moved back";
        assert MemoryGuard.idleCheckDelayMs(true, used, now) == idle : "a playing tab is looked at later";

        String act = Velo113FeaturesTest.browserSrc();
        String sleep = Velo113FeaturesTest.body(act, act.indexOf("int sleepIdleTabs()"));
        assert sleep.contains("next != Long.MAX_VALUE") : "no background tab, nothing scheduled";
        String busy = Velo113FeaturesTest.body(act, act.indexOf("boolean holdsRenderer("));
        assert busy.contains("shouldKeepWebViewAwake") && busy.contains("pageReader.isActive()");
        assert Velo113FeaturesTest.body(act, act.indexOf("protected void onDestroy()")).contains("stopIdleChecks()");
    }

    static void wakeLease() {
        assert MediaKeepAlive.WAKE_LEASE_MS > 3 * MediaKeepAlive.WAKE_RENEW_MS
                : "two silent moments (buffering) at a renewal do not end the lock";
        assert MediaKeepAlive.WAKE_LEASE_MS <= 10L * 60_000L;
        assert MediaKeepAlive.WAKE_LEASE_MS - MediaKeepAlive.WAKE_RENEW_MS > MediaKeepAlive.PAUSE_GRACE_MS;
        assert MediaKeepAlive.shouldTakeLock(false, false, false) : "a new playback always gets it";
        assert !MediaKeepAlive.shouldTakeLock(true, true, true) : "held: the renewal extends it";
        assert !MediaKeepAlive.shouldTakeLock(false, true, false) : "ran out and silent: a wrong report does not take it back";
        assert MediaKeepAlive.shouldTakeLock(false, true, true) : "sound again";
    }

    static void rendererPriority() throws Exception {
        String act = Velo113FeaturesTest.browserSrc();
        assert act.contains("setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT, true)");
        assert act.contains("setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT, !holdsRenderer(t))")
                : "background music keeps its page";
        assert Velo113FeaturesTest.body(act, act.indexOf("protected void onStop()")).contains("syncRendererPriority()");
        String gone = Velo113FeaturesTest.body(act, act.indexOf("void onTabRendererGone("));
        assert gone.contains("tab == activeTab() && !activityStopped") : "no reload while hidden";
        String start = Velo113FeaturesTest.body(act, act.indexOf("protected void onStart()"));
        assert start.indexOf("switchToTab(activeTabIndex)") > 0
                && start.indexOf("switchToTab(activeTabIndex)") < start.indexOf("resumeWebViewTimersIfFrozen()");
        String resume = Velo113FeaturesTest.body(act, act.indexOf("void resumeWebViewTimersIfFrozen()"));
        assert resume.indexOf("webViewTimersFrozen = false") == resume.lastIndexOf("webViewTimersFrozen = false")
                : "the pause is only forgotten once a live page really resumed the timers";
        assert Velo113FeaturesTest.body(act, act.indexOf("WebView ensureWebView(")).contains("resumeWebViewTimersIfFrozen()");
    }

    static void mediaLocks() throws Exception {
        String s = Velo113FeaturesTest.src("VeloMediaService.java");
        assert !s.contains("LOW_LATENCY") && !s.contains("HIGH_PERF") : "Wi-Fi power saving stays on";
        assert !s.contains("6 * 60 * 60") && s.contains("acquire(MediaKeepAlive.WAKE_LEASE_MS)");
        String release = Velo113FeaturesTest.body(s, s.indexOf("void releaseLocks()"));
        assert release.contains("removeCallbacks(renewWakeLease)");
    }

    static void browserScreenIsSplit() throws Exception {
        int lines = Velo113FeaturesTest.src("VeloBrowserActivity.java").split("\n").length;
        assert lines < 3000 : "new browser code goes to the Browser* class of its topic, not here: " + lines;
        for (String n : new String[] {"BrowserTab", "BrowserTabSleep", "BrowserBars", "BrowserBarColors", "BrowserFindBar",
                "BrowserTabMotion", "BrowserTabGestures", "BrowserMediaIsland", "BrowserThumbs", "BrowserMenus",
                "BrowserPageTools", "BrowserWebViews", "BrowserPageClient", "BrowserChromeClient",
                "BrowserSitePermissions", "BrowserPageScripts", "BrowserTranslate", "BrowserJumpGuard", "BrowserPip"}) {
            assert new File("app/src/com/velo/browser/" + n + ".java").isFile() : n;
        }
    }
}
