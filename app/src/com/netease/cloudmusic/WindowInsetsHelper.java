package com.netease.cloudmusic;

/**
 * Pure-Java safe-inset resolver preventing status-bar & punch-hole camera overlap
 * across Android 7..16 Edge-to-Edge windows.
 */
public final class WindowInsetsHelper {

    private WindowInsetsHelper() {
    }

    public static int resolveTopInsetPx(int systemBarsTop, int displayCutoutTop, int fallbackStatusBarPx) {
        return resolveTopInsetPx(systemBarsTop, displayCutoutTop, fallbackStatusBarPx, 0);
    }

    public static int resolveTopInsetPx(int systemBarsTop, int displayCutoutTop,
                                        int fallbackStatusBarPx, int viewScreenY) {
        int best = Math.max(systemBarsTop, displayCutoutTop);
        if (best > 0) {
            // Only the part of the status bar / cutout that actually overlaps the view needs padding:
            // a window already laid out below the status bar must not be padded a second time.
            return Math.max(0, best - Math.max(0, viewScreenY));
        }
        if (viewScreenY > 0) {
            return 0;
        }
        return Math.max(0, fallbackStatusBarPx);
    }

    public static int resolveBottomInsetPx(int systemBarsBottom, int imeBottom) {
        return Math.max(0, Math.max(systemBarsBottom, imeBottom));
    }
}
