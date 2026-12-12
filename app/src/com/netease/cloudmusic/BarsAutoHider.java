package com.netease.cloudmusic;

import android.content.Context;
import android.os.SystemClock;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.Interpolator;
import android.widget.LinearLayout;

import java.util.ArrayList;
import java.util.List;

/**
 * Auto-hiding address / bottom bars. Reading down hides them; a swipe back up (or reaching the top) shows
 * them. The page and the bars move together by translation; the layout changes once, at the end of a hide
 * or the start of a show, so the WebView is resized once per toggle and its content never jumps.
 *
 * <p>The browser screen owns the views; this class owns only the hide/show state and animations.
 */
final class BarsAutoHider {

    interface Host {
        /** Setting on, and no mode that needs fixed bars (YouTube app mode, fullscreen video, PiP). */
        boolean autoHideAllowed();

        /** A web page (not the new-tab page) is shown and no find bar / address editor is open. */
        boolean pageAllowsHiding();

        LinearLayout column();

        LinearLayout topBar();

        /** May be null (single top bar layouts). */
        LinearLayout bottomBar();

        View bottomBarDivider();

        /** The Back button rests dimmed while disabled. */
        View backButton();

        /** The bars finished hiding (true) or start showing again (false): the reading island follows. */
        void onBarsHidden(boolean hidden);
    }

    private final Context ctx;
    private final Host host;

    private boolean hidden = false;
    private boolean animating = false;
    private int scrollAccum = 0;
    private long ignoreScrollUntil = 0L;
    private int topH = 0;
    private int botH = 0;
    private boolean topHidden = false;
    private boolean bottomHidden = false;

    BarsAutoHider(Context ctx, Host host) {
        this.ctx = ctx;
        this.host = host;
    }

    boolean isHidden() {
        return hidden;
    }

    /** While hidden: the bottom bar is the one that went away (the island sits at the bottom). */
    boolean bottomHidden() {
        return bottomHidden;
    }

    /** WebView scroll (main document). */
    void onPageScrolled(int y, int oldY) {
        if (!host.autoHideAllowed() || animating) {
            return;
        }
        long now = SystemClock.uptimeMillis();
        if (now < ignoreScrollUntil) {
            scrollAccum = 0;
            return;
        }
        int dy = y - oldY;
        if (dy == 0) {
            return;
        }
        if ((dy > 0) != (scrollAccum > 0)) {
            scrollAccum = 0;
        }
        scrollAccum += dy;
        int threshold = VeloTheme.dp(ctx, 28);
        if (y <= VeloTheme.dp(ctx, 8)) {
            show(true); // back at the top of the page
        } else if (!hidden && scrollAccum > threshold && y > VeloTheme.dp(ctx, 64)) {
            hide();
        } else if (hidden && scrollAccum < -threshold) {
            show(true);
        }
    }

    /** Scroll inside an element of the page (reported by the page script, already thresholded). */
    void onInnerScroll(int dy, int top) {
        if (!host.autoHideAllowed() || animating || SystemClock.uptimeMillis() < ignoreScrollUntil) {
            return;
        }
        if (dy < 0) {
            show(true);
        } else if (dy > 0 && top > 48 && !hidden) {
            hide();
        }
    }

    /** Views below the address bar in the column (divider, progress, find bar, page…) move with it. */
    private List<View> viewsBelowTopBar() {
        List<View> out = new ArrayList<View>();
        LinearLayout column = host.column();
        int idx = column.indexOfChild(host.topBar());
        if (idx < 0) {
            return out;
        }
        for (int i = idx + 1; i < column.getChildCount(); i++) {
            View c = column.getChildAt(i);
            if (c != host.bottomBar() && c != host.bottomBarDivider()) {
                out.add(c);
            }
        }
        return out;
    }

    private boolean bottomBarInUse() {
        LinearLayout b = host.bottomBar();
        return b != null && b.getVisibility() == View.VISIBLE && b.getParent() == host.column();
    }

    /** The address bar is the top bar only when it really sits in the column with content in it. */
    private boolean topBarInUse() {
        LinearLayout t = host.topBar();
        return t.getParent() == host.column() && t.getChildCount() > 0 && t.getVisibility() == View.VISIBLE;
    }

    void hide() {
        if (hidden || host.column() == null) {
            return;
        }
        final LinearLayout topBar = host.topBar();
        final LinearLayout bottomBar = host.bottomBar();
        final boolean top = topBarInUse() && topBar.getHeight() > 0;
        final boolean bottom = bottomBarInUse() && bottomBar.getHeight() > 0;
        if ((!top && !bottom) || !host.pageAllowsHiding()) {
            return;
        }
        hidden = true;
        scrollAccum = 0;
        final int tH = top ? topBar.getHeight() - topBar.getPaddingTop() : 0;
        final int bH = bottom ? bottomBar.getHeight() - bottomBar.getPaddingBottom() : 0;
        final List<View> below = top ? viewsBelowTopBar() : new ArrayList<View>();
        topH = tH;
        botH = bH;
        topHidden = top;
        bottomHidden = bottom;
        final long d = VeloMotion.duration(ctx, VeloMotion.SMALL_MS, true);
        final Runnable collapse = new Runnable() {
            @Override
            public void run() {
                animating = false;
                if (!hidden) {
                    return;
                }
                ignoreScrollUntil = SystemClock.uptimeMillis() + 250;
                if (top) {
                    setContentVisible(topBar, false);
                    setFixedHeight(topBar, topBar.getPaddingTop());
                }
                if (bottom) {
                    setContentVisible(bottomBar, false);
                    setFixedHeight(bottomBar, bottomBar.getPaddingBottom());
                    host.bottomBarDivider().setVisibility(View.GONE);
                    bottomBar.setTranslationY(0f);
                }
                for (View v : below) {
                    v.setTranslationY(0f);
                }
                host.onBarsHidden(true);
            }
        };
        if (d <= 0) {
            collapse.run();
            return;
        }
        animating = true;
        Interpolator curve = VeloMotion.EMPHASIZED;
        if (top) {
            for (int i = 0; i < topBar.getChildCount(); i++) {
                VeloMotion.animate(topBar.getChildAt(i), d, curve, false).alpha(0f).start();
            }
        }
        for (View v : below) {
            VeloMotion.animate(v, d, curve, false).translationY(-tH).start();
        }
        if (bottom) {
            VeloMotion.animate(bottomBar, d, curve, false).translationY(bH).start();
        }
        host.column().postDelayed(collapse, d + 16);
    }

    /** Shows the bars again (animated when {@code animate} and motion is on). */
    void show(boolean animate) {
        if (!hidden || host.column() == null) {
            return;
        }
        hidden = false;
        animating = false;
        scrollAccum = 0;
        ignoreScrollUntil = SystemClock.uptimeMillis() + 250;
        final LinearLayout topBar = host.topBar();
        final LinearLayout bottomBar = host.bottomBar();
        final boolean top = topHidden;
        final boolean bottom = bottomHidden && bottomBar != null;
        host.onBarsHidden(false);
        topHidden = false;
        bottomHidden = false;
        final List<View> below = top ? viewsBelowTopBar() : new ArrayList<View>();
        long d = animate ? VeloMotion.duration(ctx, VeloMotion.SMALL_MS, false) : 0L;
        if (top) {
            setFixedHeight(topBar, ViewGroup.LayoutParams.WRAP_CONTENT);
            setContentVisible(topBar, true);
        }
        if (bottom) {
            setFixedHeight(bottomBar, ViewGroup.LayoutParams.WRAP_CONTENT);
            setContentVisible(bottomBar, true);
            host.bottomBarDivider().setVisibility(View.VISIBLE);
        }
        if (d <= 0) {
            for (int i = 0; i < topBar.getChildCount(); i++) {
                View c = topBar.getChildAt(i);
                c.animate().cancel();
                c.setAlpha(restAlpha(c));
            }
            for (View v : below) {
                v.animate().cancel();
                v.setTranslationY(0f);
            }
            if (bottomBar != null) {
                bottomBar.animate().cancel();
                bottomBar.setTranslationY(0f);
            }
            return;
        }
        Interpolator curve = VeloMotion.EMPHASIZED;
        if (top && topH > 0) {
            for (View v : below) {
                v.animate().cancel();
                v.setTranslationY(-topH);
                VeloMotion.animate(v, d, curve, false).translationY(0f).start();
            }
            for (int i = 0; i < topBar.getChildCount(); i++) {
                View c = topBar.getChildAt(i);
                c.setAlpha(0f);
                VeloMotion.animate(c, d, curve, false).alpha(restAlpha(c)).start();
            }
        }
        if (bottom) {
            bottomBar.setTranslationY(Math.max(botH, VeloTheme.dp(ctx, 40)));
            VeloMotion.animate(bottomBar, d, curve, false).translationY(0f).start();
        }
    }

    /** Layout changes (placement switch, YouTube mode): drop any hidden state without animation. */
    void reset() {
        if (hidden) {
            show(false);
        }
        animating = false;
    }

    /** A disabled Back button rests dimmed, everything else opaque. */
    float restAlpha(View c) {
        View back = host.backButton();
        return c == back && back != null && !back.isEnabled() ? 0.36f : 1f;
    }

    private static void setFixedHeight(View v, int h) {
        ViewGroup.LayoutParams lp = v.getLayoutParams();
        if (lp != null && lp.height != h) {
            lp.height = h;
            v.setLayoutParams(lp);
        }
    }

    private void setContentVisible(ViewGroup bar, boolean visible) {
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
}
