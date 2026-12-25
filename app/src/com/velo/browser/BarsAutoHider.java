package com.velo.browser;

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
 * them.
 *
 * <p>1.2.5: a WebView resize makes the next frame wait for the page to lay out again (a visible hitch),
 * so the page is never resized while the bars move. As soon as the page starts scrolling down, the page box
 * is "stretched": it is given the full height it has with the bars gone and reaches under them (the views
 * below the address bar are shifted back by translation, so the picture does not move). Hiding and showing
 * are then translations only. The page box returns to its normal size only once the bars are shown and the
 * page has been still for a moment, where the one resize cannot be seen.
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

        /** 1.3.8: "Ẩn hẳn": pages are read without bars; only the handle at the edge brings them up. */
        boolean hideFully();

        /** 1.2.5: split layout keeps the address bar on screen; only the bottom toolbar hides. */
        boolean keepTopBar();

        LinearLayout topBar();

        /** May be null (single top bar layouts). */
        LinearLayout bottomBar();

        View bottomBarDivider();

        /** The Home button rests dimmed while disabled. */
        View homeButton();

        /** The bars finished hiding (true) or start showing again (false): the reading island follows. */
        void onBarsHidden(boolean hidden);

        /** 1.3.7: runs {@link PageBottomFit} in the shown page, then {@code done}. */
        void fitPageBottom(int stripPx, int fullPx, int widePx, Runnable done);

        /** 1.3.7: what the page keeps at its bottom edge goes up / down with the bottom toolbar. */
        void liftPageBottom(boolean lift, long ms);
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

    /** 1.3.8, "Ẩn hẳn": called up with the handle; they stay until the page is touched again. */
    private boolean called = false;
    private boolean putAway = false;

    /** The handle at the edge was used. */
    void callUp() {
        called = true;
        show(true);
    }

    /** "Ẩn hẳn": a page that starts to load does not bring the bars back. */
    boolean staysHidden() {
        return hidden && host.hideFully() && host.autoHideAllowed();
    }

    private void hideIfFully() {
        if (!called && !hidden && !fingerDown && host.hideFully() && host.autoHideAllowed()) {
            hide();
        }
    }

    boolean isHidden() {
        return hidden;
    }

    /** While hidden: the bottom bar is the one that went away (the island sits at the bottom). */
    boolean bottomHidden() {
        return bottomHidden;
    }

    // ---------------------------------------------------------------- stretched page box (1.2.5)

    private boolean stretched = false;
    private int stretchTop = 0;
    private int stretchBottom = 0;
    private int boxBaseH = 0;
    private View stretchedAfterBox;
    /** The bottom bar's own height while stretched (Integer.MIN_VALUE: not pinned). */
    private int bottomBarLpHeight = Integer.MIN_VALUE;
    private boolean bottomDividerMoved = false;
    private boolean fingerDown = false;
    /** The address bar's items were made invisible at the end of a hide (a show fades them in from 0). */
    private boolean topContentOff = false;
    private long lastMoveMs = 0L;
    private boolean layoutWatch = false;
    /** Bumped by each stretch(): a queued column-height fix from an older stretch is dropped. */
    private int stretchGen = 0;
    private static final long SETTLE_MS = 300L;

    /**
     * Page still (no finger, no scroll for a moment, bars shown): the only moment the page box changes size.
     * A web page with auto-hide gets the stretched box; anything else (new tab page, address editor, find
     * bar, video, YouTube mode) the normal one. Never during a scroll: a WebView resize mid-scroll makes the
     * page re-anchor its scroll position, which read as a swipe back up and bounced the bars.
     */
    private final Runnable settle = new Runnable() {
        @Override
        public void run() {
            if (hidden || host.column() == null) {
                return;
            }
            long wait = lastMoveMs + SETTLE_MS - SystemClock.uptimeMillis();
            if (fingerDown || animating || wait > 0) {
                host.column().postDelayed(this, Math.max(120L, wait));
                return;
            }
            boolean want = host.autoHideAllowed() && host.pageAllowsHiding();
            int strip = stretched ? stretchBottom : bottomContentHeight();
            View box = pageBox();
            if (!want || strip <= 0 || box == null) {
                sizeBox(want);
                return;
            }
            // 1.3.7: the page makes room for the bottom toolbar first; a busy page is not waited for
            int full = box.getHeight() + (stretched ? 0 : strip);
            host.fitPageBottom(strip, full, box.getWidth(), stretched ? null : growBox);
            if (!stretched) {
                host.column().removeCallbacks(growBox);
                host.column().postDelayed(growBox, PAGE_ANSWER_MS);
            } else {
                hideIfFully();
            }
        }
    };

    private static final long PAGE_ANSWER_MS = 150L;

    private final Runnable growBox = new Runnable() {
        @Override
        public void run() {
            if (host.column() == null) {
                return;
            }
            host.column().removeCallbacks(this);
            if (hidden || stretched) {
                return;
            }
            if (fingerDown || animating || SystemClock.uptimeMillis() - lastMoveMs < SETTLE_MS) {
                scheduleSettle();
                return;
            }
            sizeBox(host.autoHideAllowed() && host.pageAllowsHiding());
        }
    };

    /** 1.3.7: a swipe down came before the box was sized; the bars go as soon as it is. */
    private boolean hideWanted = false;

    private void sizeBox(boolean want) {
        if (want && !stretched) {
            if (stretch()) {
                if (hideWanted) {
                    hide();
                } else {
                    hideIfFully();
                }
            }
        } else if (want) {
            hideIfFully();
        } else if (stretched) {
            unstretch();
        }
    }

    private final Runnable hideEnd = new Runnable() {
        @Override
        public void run() {
            animating = false;
            if (!hidden) {
                return;
            }
            if (topHidden) {
                setContentVisible(host.topBar(), false);
                topContentOff = true;
            }
            if (bottomHidden && host.bottomBar() != null) {
                setContentVisible(host.bottomBar(), false);
            }
        }
    };

    private final Runnable showEnd = new Runnable() {
        @Override
        public void run() {
            animating = false;
            scheduleSettle();
        }
    };

    /** The page box (the weighted view of the column, the one that holds the WebView). */
    private View pageBox() {
        LinearLayout column = host.column();
        for (int i = 0; i < column.getChildCount(); i++) {
            View c = column.getChildAt(i);
            ViewGroup.LayoutParams lp = c.getLayoutParams();
            if (lp instanceof LinearLayout.LayoutParams
                    && (((LinearLayout.LayoutParams) lp).weight > 0f || c.getTag(R_BOX) != null)) {
                return c;
            }
        }
        return null;
    }

    /** Marks the page box while its weight is lifted (a key outside the app's id range). */
    private static final int R_BOX = 0x7f7e0b05;

    /** First shown view after the page box (the bottom divider or the bottom bar). */
    private View firstAfter(View box) {
        LinearLayout column = host.column();
        for (int i = column.indexOfChild(box) + 1; i < column.getChildCount(); i++) {
            View c = column.getChildAt(i);
            if (c.getVisibility() != View.GONE) {
                return c;
            }
        }
        return null;
    }

    private View visibleDivider() {
        View d = host.bottomBarDivider();
        return d != null && d.getVisibility() == View.VISIBLE && d.getParent() == host.column() ? d : null;
    }

    private int topContentHeight() {
        if (host.keepTopBar()) {
            return 0;
        }
        LinearLayout t = host.topBar();
        return topBarInUse() && t.getHeight() > 0 ? t.getHeight() - t.getPaddingTop() : 0;
    }

    private int bottomContentHeight() {
        LinearLayout b = host.bottomBar();
        if (!bottomBarInUse() || b.getHeight() <= 0) {
            return 0;
        }
        View d = visibleDivider();
        return b.getHeight() - b.getPaddingBottom() + (d != null ? d.getHeight() : 0);
    }

    /**
     * Gives the page box the height it has with both bars gone, reaching under them; the picture stays
     * where it is (views under the address bar are shifted back by translation). One resize, page still.
     */
    private boolean stretch() {
        if (stretched) {
            return true;
        }
        View box = pageBox();
        if (box == null || box.getHeight() <= 0 || !(box.getLayoutParams() instanceof LinearLayout.LayoutParams)) {
            return false;
        }
        int top = topContentHeight();
        int bottom = bottomContentHeight();
        if (top <= 0 && bottom <= 0) {
            return false;
        }
        watchLayout();
        stretched = true;
        stretchGen++;
        ignoreScrollUntil = SystemClock.uptimeMillis() + 300; // the page may re-anchor after the resize
        stretchTop = top;
        stretchBottom = bottom;
        boxBaseH = box.getHeight();
        if (top > 0) {
            setMargin(host.topBar(), false, -top);
            for (View v : viewsBelowTopBar()) {
                v.animate().cancel();
                v.setTranslationY(top);
            }
        }
        // a weighted child ignores a negative margin (LinearLayout clamps it), so the box gets a fixed height
        LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams) box.getLayoutParams();
        box.setTag(R_BOX, Boolean.TRUE);
        lp.weight = 0f;
        lp.height = boxBaseH + top + bottom;
        box.setLayoutParams(lp);
        stretchedAfterBox = bottom > 0 ? firstAfter(box) : null;
        if (stretchedAfterBox != null) {
            setMargin(stretchedAfterBox, true, -bottom);
        }
        // without weights the bars after the box are measured against what is left: pin the bar's height
        LinearLayout bar = host.bottomBar();
        if (bottom > 0 && bar != null && bar.getLayoutParams() != null) {
            ViewGroup.LayoutParams blp = bar.getLayoutParams();
            bottomBarLpHeight = blp.height;
            blp.height = bar.getHeight();
            bar.setLayoutParams(blp);
        }
        return true;
    }

    private void unstretch() {
        if (!stretched) {
            return;
        }
        if (host.column() != null) {
            host.column().removeCallbacks(settle);
        }
        stretched = false;
        ignoreScrollUntil = SystemClock.uptimeMillis() + 300;
        setMargin(host.topBar(), false, 0);
        if (stretchedAfterBox != null) {
            setMargin(stretchedAfterBox, true, 0);
            stretchedAfterBox = null;
        }
        LinearLayout bar = host.bottomBar();
        if (bottomBarLpHeight != Integer.MIN_VALUE && bar != null && bar.getLayoutParams() != null) {
            ViewGroup.LayoutParams blp = bar.getLayoutParams();
            blp.height = bottomBarLpHeight;
            bar.setLayoutParams(blp);
        }
        bottomBarLpHeight = Integer.MIN_VALUE;
        LinearLayout column = host.column();
        for (int i = 0; column != null && i < column.getChildCount(); i++) {
            View c = column.getChildAt(i);
            if (c.getTag(R_BOX) != null && c.getLayoutParams() instanceof LinearLayout.LayoutParams) {
                LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams) c.getLayoutParams();
                c.setTag(R_BOX, null);
                lp.weight = 1f;
                lp.height = 0;
                c.setLayoutParams(lp);
            }
        }
        if (stretchTop > 0) {
            for (View v : viewsBelowTopBar()) {
                v.animate().cancel();
                v.setTranslationY(0f);
            }
        }
        stretchTop = 0;
        stretchBottom = 0;
    }

    /** The column changed height (keyboard, rotation, insets) while stretched: the box follows. */
    private void watchLayout() {
        if (layoutWatch || host.column() == null) {
            return;
        }
        layoutWatch = true;
        host.column().addOnLayoutChangeListener(new View.OnLayoutChangeListener() {
            @Override
            public void onLayoutChange(View v, int l, int t, int r, int b, int ol, int ot, int or, int ob) {
                final int delta = (b - t) - (ob - ot);
                if (!stretched || delta == 0 || ob == ot) {
                    return;
                }
                final int gen = stretchGen;
                v.post(new Runnable() {
                    @Override
                    public void run() {
                        View box = pageBox();
                        // 1.3.0: an unstretch + stretch in between measured a new base already
                        if (!stretched || gen != stretchGen || box == null || !(box.getLayoutParams() instanceof LinearLayout.LayoutParams)) {
                            return;
                        }
                        boxBaseH += delta;
                        LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams) box.getLayoutParams();
                        lp.height = Math.max(0, boxBaseH + stretchTop + stretchBottom);
                        box.setLayoutParams(lp);
                    }
                });
            }
        });
    }

    /** Page finished loading / became the shown tab: the page box gets its size once the page is still. */
    void pageSettled() {
        scheduleSettle();
    }

    /** 1.3.7: a new page just appeared: sized at once, so that the very first swipe hides the bars. */
    void pageArrived() {
        hideWanted = false;
        called = false;
        lastMoveMs = 0L;
        if (!hidden && host.column() != null) {
            host.column().removeCallbacks(settle);
            host.column().post(settle);
        }
    }

    private void scheduleSettle() {
        if (!hidden && host.column() != null) {
            host.column().removeCallbacks(settle);
            host.column().postDelayed(settle, SETTLE_MS);
        }
    }

    private static void setMargin(View v, boolean top, int px) {
        if (v == null || !(v.getLayoutParams() instanceof ViewGroup.MarginLayoutParams)) {
            return;
        }
        ViewGroup.MarginLayoutParams lp = (ViewGroup.MarginLayoutParams) v.getLayoutParams();
        if (top ? lp.topMargin != px : lp.bottomMargin != px) {
            if (top) {
                lp.topMargin = px;
            } else {
                lp.bottomMargin = px;
            }
            v.setLayoutParams(lp);
        }
    }

    boolean isFingerDown() {
        return fingerDown;
    }

    /** Finger on the screen (from the activity's touch dispatch): the box never shrinks under a finger. */
    void onTouch(int actionMasked, boolean onPage) {
        if (actionMasked == android.view.MotionEvent.ACTION_DOWN) {
            fingerDown = true;
            putAway = called && onPage && !hidden; // not the pull on the handle that calls the bars
        } else if (actionMasked == android.view.MotionEvent.ACTION_UP
                || actionMasked == android.view.MotionEvent.ACTION_CANCEL) {
            fingerDown = false;
            if (putAway) {
                putAway = false;
                called = false; // back to reading: settle takes the bars away
            }
            lastMoveMs = SystemClock.uptimeMillis();
            scheduleSettle();
        }
    }

    // ---------------------------------------------------------------- scroll input

    /** WebView scroll (main document). */
    void onPageScrolled(int y, int oldY) {
        lastMoveMs = SystemClock.uptimeMillis();
        if (!host.autoHideAllowed()) {
            return;
        }
        int dy = y - oldY;
        if (dy == 0) {
            return;
        }
        if (host.hideFully()) {
            hideOnMove(dy);
            return;
        }
        if (y <= VeloTheme.dp(ctx, 8)) {
            show(true); // back at the top of the page
            return;
        }
        if (SystemClock.uptimeMillis() < ignoreScrollUntil) {
            scrollAccum = 0;
            return;
        }
        if ((dy > 0) != (scrollAccum > 0)) {
            scrollAccum = 0;
        }
        scrollAccum += dy;
        int threshold = VeloTheme.dp(ctx, 28);
        if (!hidden && scrollAccum > threshold && y > VeloTheme.dp(ctx, 64)) {
            hide();
        } else if (!hidden && scrollAccum < -threshold) {
            hideWanted = false;
        } else if (hidden && scrollAccum < -threshold) {
            show(true);
        }
    }

    /** 1.3.8, "Ẩn hẳn": any scrolling, up or down, sends the bars away; none brings them back. */
    private void hideOnMove(int dy) {
        if (hidden || SystemClock.uptimeMillis() < ignoreScrollUntil) {
            scrollAccum = 0;
            return;
        }
        scrollAccum += Math.abs(dy);
        if (scrollAccum > VeloTheme.dp(ctx, 28)) {
            hide();
        }
    }

    /** Scroll inside an element of the page (reported by the page script, already thresholded). */
    void onInnerScroll(int dy, int top) {
        lastMoveMs = SystemClock.uptimeMillis();
        if (!host.autoHideAllowed() || SystemClock.uptimeMillis() < ignoreScrollUntil) {
            return;
        }
        if (host.hideFully()) {
            if (!hidden) {
                hide();
            }
        } else if (dy < 0) {
            show(true);
        } else if (dy > 0 && top > 48 && !hidden) {
            hide();
        }
    }

    /** Views below the address bar in the column (divider, progress, find bar, page…) move with it. */
    private List<View> viewsBelowTopBar() {
        List<View> out = new ArrayList<View>();
        LinearLayout column = host.column();
        if (column == null) {
            return out;
        }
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

    // ---------------------------------------------------------------- hide / show (translation only)

    void hide() {
        if (hidden || host.column() == null || !host.pageAllowsHiding()) {
            return;
        }
        if (!stretched) {
            // 1.3.6: scrolled before the page box was sized (right after loading): the bars stay for this swipe.
            // Resizing now would lay the page out again mid-scroll; settle does it once the page is still.
            hideWanted = true;
            return;
        }
        host.column().removeCallbacks(settle);
        host.column().removeCallbacks(showEnd);
        hidden = true;
        called = false;
        hideWanted = false;
        scrollAccum = 0;
        final LinearLayout topBar = host.topBar();
        final LinearLayout bottomBar = host.bottomBar();
        final boolean top = stretchTop > 0;
        final boolean bottom = stretchBottom > 0 && bottomBar != null;
        topH = stretchTop;
        botH = stretchBottom;
        topHidden = top;
        bottomHidden = bottom;
        final View divider = bottom ? visibleDivider() : null;
        bottomDividerMoved = divider != null;
        final List<View> below = top ? viewsBelowTopBar() : new ArrayList<View>();
        host.onBarsHidden(true); // the island comes up while the bars go
        final long d = VeloMotion.duration(ctx, VeloMotion.SMALL_MS, true);
        Interpolator curve = VeloMotion.EMPHASIZED;
        if (top) {
            for (int i = 0; i < topBar.getChildCount(); i++) {
                View c = topBar.getChildAt(i);
                if (d <= 0) {
                    c.animate().cancel();
                    c.setAlpha(0f);
                    c.setTranslationY(-stretchTop);
                } else {
                    // 1.2.5: the capsule slides up with the page, like the bottom bar slides down; drawn on
                    // its own layer (a plain alpha fade re-rendered the capsule offscreen every frame)
                    VeloMotion.animate(c, d, curve, true).alpha(0f).translationY(-stretchTop).start();
                }
            }
        }
        for (View v : below) {
            if (d <= 0) {
                v.animate().cancel();
                v.setTranslationY(0f);
            } else {
                VeloMotion.animate(v, d, curve, false).translationY(0f).start();
            }
        }
        if (bottom) {
            host.liftPageBottom(false, d);
            if (d <= 0) {
                bottomBar.animate().cancel();
                bottomBar.setTranslationY(botH);
                if (divider != null) {
                    divider.animate().cancel();
                    divider.setTranslationY(botH);
                }
            } else {
                VeloMotion.animate(bottomBar, d, curve, false).translationY(botH).start();
                if (divider != null) {
                    VeloMotion.animate(divider, d, curve, false).translationY(botH).start();
                }
            }
        }
        host.column().removeCallbacks(hideEnd);
        if (d <= 0) {
            hideEnd.run();
        } else {
            animating = true;
            host.column().postDelayed(hideEnd, d + 16);
        }
    }

    /** Shows the bars again (animated when {@code animate} and motion is on). */
    void show(boolean animate) {
        if (host.column() == null) {
            return;
        }
        hideWanted = false;
        if (!hidden) {
            if (!animate && stretched) {
                unstretch(); // mode change (address editor, video, new tab page): plain layout right away
            }
            scheduleSettle();
            return;
        }
        host.column().removeCallbacks(hideEnd);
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
        final View divider = bottomDividerMoved ? host.bottomBarDivider() : null;
        bottomDividerMoved = false;
        final List<View> below = top ? viewsBelowTopBar() : new ArrayList<View>();
        long d = animate ? VeloMotion.duration(ctx, VeloMotion.SMALL_MS, false) : 0L;
        if (top) {
            boolean wasGone = topContentOff;
            topContentOff = false;
            setContentVisible(topBar, true);
            if (d > 0) {
                for (int i = 0; i < topBar.getChildCount(); i++) {
                    View c = topBar.getChildAt(i);
                    if (wasGone) {
                        c.setAlpha(0f);
                        c.setTranslationY(-topH);
                    }
                }
            }
        }
        if (bottom) {
            setContentVisible(bottomBar, true);
        }
        if (d <= 0) {
            for (int i = 0; i < topBar.getChildCount(); i++) {
                View c = topBar.getChildAt(i);
                c.animate().cancel();
                c.setAlpha(restAlpha(c));
                c.setTranslationY(0f);
            }
            if (bottomBar != null) {
                bottomBar.animate().cancel();
                bottomBar.setTranslationY(0f);
            }
            if (divider != null) {
                divider.animate().cancel();
                divider.setTranslationY(0f);
            }
            for (View v : below) {
                v.animate().cancel();
                v.setTranslationY(stretched ? stretchTop : 0f);
            }
            unstretch();
            scheduleSettle();
            return;
        }
        Interpolator curve = VeloMotion.EMPHASIZED;
        if (top) {
            for (View v : below) {
                VeloMotion.animate(v, d, curve, false).translationY(stretched ? stretchTop : 0f).start();
            }
            for (int i = 0; i < topBar.getChildCount(); i++) {
                View c = topBar.getChildAt(i);
                VeloMotion.animate(c, d, curve, true).alpha(restAlpha(c)).translationY(0f).start();
            }
        }
        if (bottom) {
            host.liftPageBottom(true, d);
            VeloMotion.animate(bottomBar, d, curve, false).translationY(0f).start();
            if (divider != null) {
                VeloMotion.animate(divider, d, curve, false).translationY(0f).start();
            }
        }
        animating = true;
        host.column().removeCallbacks(showEnd);
        host.column().postDelayed(showEnd, d + 16);
    }

    /** Layout changes (placement switch, YouTube mode): drop any hidden state without animation. */
    void reset() {
        if (hidden) {
            show(false);
        }
        called = false;
        unstretch();
        animating = false;
    }

    /** A disabled Home button rests dimmed, everything else opaque. */
    float restAlpha(View c) {
        View home = host.homeButton();
        return c == home && home != null && !home.isEnabled() ? 0.36f : 1f;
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
