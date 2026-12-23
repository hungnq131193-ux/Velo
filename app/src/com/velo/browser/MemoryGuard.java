package com.velo.browser;

import android.content.ComponentCallbacks2;

/**
 * What Velo gives back when Android asks for memory ({@code onTrimMemory}). Pure policy, so it is unit
 * tested; {@link VeloBrowserActivity} applies it (hibernates background tabs, drops tab thumbnails and
 * in-memory caches).
 *
 * <p>After a warning the lower tab budget stays for {@link #PRESSURE_HOLD_MS}, so the next tab switches
 * do not immediately bring all WebViews back.
 */
public final class MemoryGuard {

    public static final long PRESSURE_HOLD_MS = 90_000L;

    /**
     * (1.3.6) Live pages (the one on screen included) by the phone's real memory. The app heap class alone gave
     * 4-6 GB phones the same six pages as large ones. {@code totalMem} is what Android reports: a "4 GB" phone
     * says about 3.6, "6 GB" about 5.6, "8 GB" about 7.4.
     */
    public static int normalLiveTabs(long totalMem, boolean lowRam, int heapClassMb) {
        double gb = totalMem / (double) (1L << 30);
        if (lowRam || gb < 4.5) {
            return 2;
        }
        if (gb < 6.5) {
            return 3;
        }
        return heapClassMb >= 256 ? 6 : 4;
    }

    /** Free memory is looked at after a page load / tab switch, at most this often. */
    public static final long CHECK_MIN_MS = 5_000L;

    /**
     * (1.3.6) Android 14+ no longer sends the RUNNING_* warnings to an app on screen, so Velo reads the free
     * memory itself and maps it to the same levels. 0: enough memory.
     */
    public static int pressureLevel(long availMem, long threshold, boolean lowMemory) {
        if (lowMemory) {
            return ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL;
        }
        return threshold > 0L && availMem < threshold + threshold / 2 ? ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW : 0;
    }

    private int pressureBudget = Integer.MAX_VALUE;
    private long pressureUntilMs = 0L;

    /** How many tabs may keep a live WebView after a trim at {@code level} (normal limit = normalMax). */
    public static int liveTabBudget(int level, int normalMax) {
        int max = Math.max(1, normalMax);
        switch (level) {
            case ComponentCallbacks2.TRIM_MEMORY_RUNNING_MODERATE:
                return Math.max(2, max - 1);
            case ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW:
            case ComponentCallbacks2.TRIM_MEMORY_BACKGROUND:
                return Math.min(max, 2);
            case ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL:
            case ComponentCallbacks2.TRIM_MEMORY_MODERATE:
            case ComponentCallbacks2.TRIM_MEMORY_COMPLETE:
                return 1;
            default:
                // UI_HIDDEN and unknown levels: the system is not short of memory, keep the tabs
                return max;
        }
    }

    /** Tab thumbnails (bitmaps for the tab grid) are dropped only when memory is really short. */
    public static boolean shouldDropThumbnails(int level) {
        return level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL
                || level >= ComponentCallbacks2.TRIM_MEMORY_MODERATE;
    }

    /** In-memory caches (storage lists, CSS, suggestion data) are flushed and dropped from LOW upwards. */
    public static boolean shouldTrimCaches(int level) {
        return level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW;
    }

    /** Records a trim; returns the live-tab budget to enforce now. */
    public synchronized int onTrim(int level, int normalMax, long nowMs) {
        int b = liveTabBudget(level, normalMax);
        if (b < normalMax) {
            pressureBudget = Math.min(effectiveBudgetLocked(normalMax, nowMs), b);
            pressureUntilMs = nowMs + PRESSURE_HOLD_MS;
        }
        return effectiveBudgetLocked(normalMax, nowMs);
    }

    /** The live-tab limit to use now: lowered for a while after memory pressure. */
    public synchronized int effectiveBudget(int normalMax, long nowMs) {
        return effectiveBudgetLocked(normalMax, nowMs);
    }

    private int effectiveBudgetLocked(int normalMax, long nowMs) {
        if (nowMs >= pressureUntilMs) {
            pressureBudget = Integer.MAX_VALUE;
            return normalMax;
        }
        return Math.min(normalMax, pressureBudget);
    }

    /** (1.1.6) A background tab left alone this long falls asleep. */
    public static final long TAB_IDLE_SLEEP_MS = 30L * 60L * 1000L;

    /**
     * (1.1.6) Smart tab sleep: a live tab that is not in front, not loading, not playing and was last
     * used {@link #TAB_IDLE_SLEEP_MS} ago gives its page back. Unknown use time (0) never sleeps.
     */
    public static boolean shouldSleepIdleTab(boolean active, boolean live, boolean awake, long lastUsedMs, long nowMs) {
        if (active || !live || awake || lastUsedMs <= 0L) {
            return false;
        }
        return nowMs - lastUsedMs >= TAB_IDLE_SLEEP_MS;
    }

    /** Never look again sooner than this (a gesture is running, or a tab is just past its time). */
    public static final long IDLE_CHECK_MIN_MS = 60_000L;

    /** (1.3.4) When to look again at a live background tab: at the moment its 30 idle minutes are over. */
    public static long idleCheckDelayMs(boolean awake, long lastUsedMs, long nowMs) {
        if (awake || lastUsedMs <= 0L) {
            return TAB_IDLE_SLEEP_MS;
        }
        long left = lastUsedMs + TAB_IDLE_SLEEP_MS - nowMs;
        return Math.max(IDLE_CHECK_MIN_MS, Math.min(TAB_IDLE_SLEEP_MS, left));
    }
}
