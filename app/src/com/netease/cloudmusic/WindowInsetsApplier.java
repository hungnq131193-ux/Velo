package com.netease.cloudmusic;

import android.content.Context;
import android.content.res.Resources;
import android.graphics.Insets;
import android.os.Build;
import android.view.DisplayCutout;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;

/**
 * Applies Android 15/16 Edge-to-Edge WindowInsets (status bar + camera punch-hole + nav bar + IME)
 * so top toolbars, full-screen overlays, and bottom panels never collide with system bars.
 */
public final class WindowInsetsApplier {

    private static final int R_TAG_INSET_RELAYOUT = 0x7f5e0001;
    private static final int R_TAG_INSET_LAST_Y = 0x7f5e0002;
    private static final int R_TAG_INSET_LAST_INSETS = 0x7f5e0003;
    private static final int R_TAG_INSET_LISTENER = 0x7f5e0004;
    private static final int R_TAG_BASE_PADDING = 0x7f5e0005;

    private static int[] currentPadding(View v) {
        return v == null ? new int[4]
                : new int[]{v.getPaddingLeft(), v.getPaddingTop(), v.getPaddingRight(), v.getPaddingBottom()};
    }

    /** The view's own padding before any inset was added (remembered on first use). */
    static int[] basePadding(View v) {
        if (v == null) {
            return new int[4];
        }
        Object t = v.getTag(R_TAG_BASE_PADDING);
        if (t instanceof int[]) {
            return (int[]) t;
        }
        int[] p = {v.getPaddingLeft(), v.getPaddingTop(), v.getPaddingRight(), v.getPaddingBottom()};
        v.setTag(R_TAG_BASE_PADDING, p);
        return p;
    }

    private WindowInsetsApplier() {
    }

    public static int getStatusBarFallbackPx(Context ctx) {
        if (ctx == null) {
            return 0;
        }
        Resources res = ctx.getResources();
        int resId = res.getIdentifier("status_bar_height", "dimen", "android");
        if (resId > 0) {
            int px = res.getDimensionPixelSize(resId);
            if (px > 0) {
                return px;
            }
        }
        return Math.round(28f * res.getDisplayMetrics().density);
    }

    public static void applyHeaderAndBodyInsets(final View root, final View header, final View body,
                                                final ViewGroup... extraOverlayStacks) {
        applySplitBrowserBarsInsets(root, header, body, null, extraOverlayStacks);
    }

    public static void applyBrowserBarsInsets(final View root, final View header, final View body,
                                                final boolean toolbarAtBottom,
                                                final ViewGroup... extraOverlayStacks) {
        applySplitBrowserBarsInsets(root, header, body, null, extraOverlayStacks);
    }

    public static void applySplitBrowserBarsInsets(final View root, final View topHeader,
                                                     final View body, final View bottomBar,
                                                     final ViewGroup... extraOverlayStacks) {
        if (root == null) {
            return;
        }
        final Context ctx = root.getContext();
        final int fallbackTop = getStatusBarFallbackPx(ctx);
        // The caller resets the bars' padding before each call; overlay stacks are never reset, so
        // their base padding is remembered once (otherwise each YouTube-mode switch adds the status
        // bar height again and the address editor slides down).
        final int[] hp = currentPadding(topHeader);
        final int hPadL = hp[0], hPadT = hp[1], hPadR = hp[2], hPadB = hp[3];
        final int[] bp = currentPadding(body);
        final int bPadL = bp[0], bPadT = bp[1], bPadR = bp[2], bPadB = bp[3];
        final int[] np = currentPadding(bottomBar);
        final int nPadL = np[0], nPadT = np[1], nPadR = np[2], nPadB = np[3];

        final int overlayCount = extraOverlayStacks != null ? extraOverlayStacks.length : 0;
        final View[] ovHeaders = new View[overlayCount];
        final View[] ovBodies = new View[overlayCount];
        final int[][] ovBasePad = new int[overlayCount][8];
        for (int i = 0; i < overlayCount; i++) {
            ViewGroup vg = extraOverlayStacks[i];
            if (vg != null && vg.getChildCount() >= 2) {
                View oh = vg.getChildAt(0);
                View ob = vg.getChildAt(vg.getChildCount() - 1);
                ovHeaders[i] = oh;
                ovBodies[i] = ob;
                int[] a = basePadding(oh);
                int[] b = basePadding(ob);
                System.arraycopy(a, 0, ovBasePad[i], 0, 4);
                System.arraycopy(b, 0, ovBasePad[i], 4, 4);
            }
        }

        if (root.getTag(R_TAG_INSET_RELAYOUT) == null) {
            root.setTag(R_TAG_INSET_RELAYOUT, Boolean.TRUE);
            // Leaving fullscreen video moves the window content back below the status bar a few frames
            // after the insets were dispatched (and the re-dispatch is consumed above us): re-run the
            // current listener with the last insets once the root really settled at a new Y.
            root.getViewTreeObserver().addOnGlobalLayoutListener(new android.view.ViewTreeObserver.OnGlobalLayoutListener() {
                @Override
                public void onGlobalLayout() {
                    Object last = root.getTag(R_TAG_INSET_LAST_Y);
                    Object li = root.getTag(R_TAG_INSET_LAST_INSETS);
                    Object cb = root.getTag(R_TAG_INSET_LISTENER);
                    if (!(last instanceof Integer) || !(li instanceof WindowInsets)
                            || !(cb instanceof View.OnApplyWindowInsetsListener)) {
                        return;
                    }
                    int[] loc = new int[2];
                    root.getLocationOnScreen(loc);
                    if (loc[1] != (Integer) last) {
                        ((View.OnApplyWindowInsetsListener) cb).onApplyWindowInsets(root, (WindowInsets) li);
                    }
                }
            });
        }
        final View.OnApplyWindowInsetsListener insetsListener = new View.OnApplyWindowInsetsListener() {
            @Override
            public WindowInsets onApplyWindowInsets(View v, WindowInsets insets) {
                if (insets == null) {
                    return null;
                }
                v.setTag(R_TAG_INSET_LAST_INSETS, insets);
                int sysTop = 0;
                int cutTop = 0;
                int sysBottom = 0;
                int imeBottom = 0;
                int sideL = 0;
                int sideR = 0;

                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    Insets bars = insets.getInsets(WindowInsets.Type.systemBars());
                    Insets cut = insets.getInsets(WindowInsets.Type.displayCutout());
                    Insets ime = insets.getInsets(WindowInsets.Type.ime());
                    sysTop = bars.top;
                    sysBottom = bars.bottom;
                    sideL = Math.max(bars.left, cut.left);
                    sideR = Math.max(bars.right, cut.right);
                    cutTop = cut.top;
                    imeBottom = ime.bottom;
                } else {
                    sysTop = insets.getSystemWindowInsetTop();
                    sysBottom = insets.getSystemWindowInsetBottom();
                    sideL = insets.getSystemWindowInsetLeft();
                    sideR = insets.getSystemWindowInsetRight();
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                        DisplayCutout dc = insets.getDisplayCutout();
                        if (dc != null) {
                            cutTop = dc.getSafeInsetTop();
                        }
                    }
                }

                int[] loc = new int[2];
                v.getLocationOnScreen(loc);
                v.setTag(R_TAG_INSET_LAST_Y, loc[1]);
                int safeTop = WindowInsetsHelper.resolveTopInsetPx(sysTop, cutTop, fallbackTop, loc[1]);
                int safeBottom = WindowInsetsHelper.resolveBottomInsetPx(sysBottom, imeBottom);

                // Top address bar ALWAYS stays at the top and receives status-bar / cutout safeTop
                if (topHeader != null) {
                    topHeader.setPadding(hPadL + sideL, hPadT + safeTop, hPadR + sideR, hPadB);
                }
                if (bottomBar != null) {
                    if (body != null) {
                        body.setPadding(bPadL + sideL, bPadT, bPadR + sideR, bPadB);
                    }
                    bottomBar.setPadding(nPadL + sideL, nPadT, nPadR + sideR, nPadB + safeBottom);
                } else {
                    if (body != null) {
                        body.setPadding(bPadL + sideL, bPadT, bPadR + sideR, bPadB + safeBottom);
                    }
                }
                for (int i = 0; i < overlayCount; i++) {
                    if (ovHeaders[i] != null) {
                        ovHeaders[i].setPadding(ovBasePad[i][0] + sideL, ovBasePad[i][1] + safeTop,
                                ovBasePad[i][2] + sideR, ovBasePad[i][3]);
                    }
                    if (ovBodies[i] != null) {
                        ovBodies[i].setPadding(ovBasePad[i][4] + sideL, ovBasePad[i][5],
                                ovBasePad[i][6] + sideR, ovBasePad[i][7] + safeBottom);
                    }
                }
                return insets;
            }
        };
        root.setTag(R_TAG_INSET_LISTENER, insetsListener);
        root.setOnApplyWindowInsetsListener(insetsListener);
        root.requestApplyInsets();
    }
}
