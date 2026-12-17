package com.velo.browser;

import android.content.Context;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;

/**
 * 1.3.0: foldables and tablets. One place that says how wide the window is and what that means for
 * sheets, grids and Settings. Uses the window's {@code screenWidthDp} (not the display), so a split
 * screen, an unfolded phone or a rotation each get the right layout; Velo is not recreated on a fold
 * (configChanges), so callers re-ask on {@code onConfigurationChanged}.
 */
final class VeloScreen {

    /** Unfolded foldable / small tablet. */
    static final int WIDE_DP = 600;
    /** Big tablet, unfolded foldable in landscape. */
    static final int XWIDE_DP = 960;
    static final int SHEET_MAX_DP = 560;
    static final int CONTENT_MAX_DP = 720;

    private VeloScreen() {
    }

    static int widthDp(Context ctx) {
        int w = ctx.getResources().getConfiguration().screenWidthDp;
        if (w <= 0) {
            android.util.DisplayMetrics m = ctx.getResources().getDisplayMetrics();
            w = Math.round(m.widthPixels / Math.max(0.5f, m.density));
        }
        return w;
    }

    static boolean isWide(Context ctx) {
        return widthDp(ctx) >= WIDE_DP;
    }

    static boolean isXWide(Context ctx) {
        return widthDp(ctx) >= XWIDE_DP;
    }

    /** 1 column on a phone, 2 when wide, 3 when extra wide. */
    static int columns(int widthDp) {
        return widthDp >= XWIDE_DP ? 3 : widthDp >= WIDE_DP ? 2 : 1;
    }

    /** A grid that has {@code phoneCols} on a phone gets one more column when wide, two more when extra wide. */
    static int gridColumns(int widthDp, int phoneCols) {
        return phoneCols + columns(widthDp) - 1;
    }

    /** Width a bottom sheet should have: the whole width on a phone, at most 560 dp (centred) on big screens. */
    static int sheetWidthDp(int widthDp) {
        return Math.min(widthDp, SHEET_MAX_DP);
    }

    static int sheetWidthPx(Context ctx) {
        return VeloTheme.dp(ctx, sheetWidthDp(widthDp(ctx)));
    }

    static int contentMaxWidthPx(Context ctx) {
        return VeloTheme.dp(ctx, Math.min(widthDp(ctx), CONTENT_MAX_DP));
    }

    /**
     * Narrows {@code v} (a child of a FrameLayout or LinearLayout) to the sheet width, centred
     * horizontally; on a phone it stays full width. Safe to call again after a fold / rotation.
     */
    static void fitSheet(View v) {
        if (v == null) {
            return;
        }
        Context ctx = v.getContext();
        ViewGroup.LayoutParams lp = v.getLayoutParams();
        int want = isWide(ctx) ? sheetWidthPx(ctx) : ViewGroup.LayoutParams.MATCH_PARENT;
        if (lp == null) {
            v.setLayoutParams(new FrameLayout.LayoutParams(want, ViewGroup.LayoutParams.WRAP_CONTENT,
                    android.view.Gravity.BOTTOM | android.view.Gravity.CENTER_HORIZONTAL));
            return;
        }
        if (lp.width == want) {
            return;
        }
        lp.width = want;
        if (lp instanceof FrameLayout.LayoutParams) {
            FrameLayout.LayoutParams f = (FrameLayout.LayoutParams) lp;
            f.gravity = (f.gravity & android.view.Gravity.VERTICAL_GRAVITY_MASK) | android.view.Gravity.CENTER_HORIZONTAL;
            if ((f.gravity & android.view.Gravity.VERTICAL_GRAVITY_MASK) == 0) {
                f.gravity |= android.view.Gravity.BOTTOM;
            }
        } else if (lp instanceof android.widget.LinearLayout.LayoutParams) {
            ((android.widget.LinearLayout.LayoutParams) lp).gravity = android.view.Gravity.CENTER_HORIZONTAL;
        }
        v.setLayoutParams(lp);
    }
}
