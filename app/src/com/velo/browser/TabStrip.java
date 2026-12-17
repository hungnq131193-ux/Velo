package com.velo.browser;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Typeface;
import android.os.SystemClock;
import android.text.TextPaint;
import android.text.TextUtils;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;

/**
 * Tab strip (1.1.4): pulling the address bar away from its screen edge lifts a row of tab previews out of
 * the bar. Sliding the finger sideways picks a tab (the whole screen width maps onto the tab list, so
 * many tabs stay reachable), lifting the finger opens it. A short flick leaves the strip open: then a
 * tap opens a tab and a tap on the dimmed page closes the strip.
 *
 * <p>1.2.8 swipe to close: a card dragged up or down off the row (open strip), or the picked card pushed
 * on past the row by the opening pull, is thrown off and its tab closes; the cards beside it slide
 * together and the strip stays open for more.
 *
 * <p>One view drawing everything; added to the screen only while open. Per-frame work is transforms
 * and draws of bitmaps already in memory (the tab previews), nothing is allocated in {@code onDraw}.
 */
final class TabStrip extends View {

    interface Host {
        int count();

        int active();

        /** May be null. */
        Bitmap thumbnail(int index);

        String label(int index);

        int pageBackground();

        void select(int index);

        /** Closes tab {@code index} (with the usual "Hoàn tác" bar). */
        void closeTab(int index);

        void onStripClosed();
    }

    private static final long IN_MS = 220L;
    private static final long OUT_MS = 160L;

    private final Host host;
    private final float density;
    private final float cardW;
    private final float cardH;
    private final float imgH;
    private final float gap;
    private final float margin;
    private final float dragStart;
    private final float flingPx;
    private final Paint scrim = new Paint();
    private final Paint card = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint img = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final Paint ring = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint label = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint hint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final Path cardPath = new Path();
    private final Path imgPath = new Path();
    private final Matrix matrix = new Matrix();
    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            frame();
        }
    };

    private String[] labels = new String[0];
    private Bitmap[] thumbs = new Bitmap[0];
    private int count = 0;
    private int selected = -1;
    /** Up from a bottom bar (-1) or down from a top bar (+1). */
    private int direction = -1;
    /** Strip y of the bar edge the strip grows from. */
    private float anchorY = 0f;
    private float scroll = 0f;
    private float appear = 0f;
    private boolean closing = false;
    private long phaseStart = 0L;
    private float phaseFrom = 0f;
    private boolean scrubbing = false;
    private float openX = 0f;
    private boolean movedSinceOpen = false;
    private boolean tapMode = false;
    private float downX = 0f;
    private float downY = 0f;
    private boolean downOnCards = false;
    private String hintText = "";

    // ---- 1.2.8 swipe to close
    /** Card being dragged off the row (-1 none) and its vertical offset in px. */
    private int dragIdx = -1;
    private float dragDy = 0f;
    /** The finger on an open strip is dragging card {@link #dragIdx} up or down. */
    private boolean dragging = false;
    /** The drag was let go short of the threshold: the card springs back. */
    private boolean dragReturning = false;
    /** While scrubbing, the picked card is lifted past the release-to-close line. */
    private boolean liftArmed = false;
    private VelocityTracker velocity;
    /** The thrown card, drawn on its own until it has left (its tab is already closed). */
    private Bitmap ghostThumb;
    private String ghostLabel = "";
    private float ghostX = 0f;
    private float ghostDy = 0f;
    private float ghostFromDy = 0f;
    private float ghostToDy = 0f;
    private long ghostStart = 0L;
    private boolean ghostOn = false;
    private final int[] winLoc = new int[2];
    private long lastFrameMs;
    /** Tab of a thrown card, closed once its motion ends (-1 none). */
    private int pendingClose = -1;
    /** Cards right of a closed one start one slot to the right and slide in. */
    private int collapseFrom = -1;
    private long collapseStart = 0L;
    private float collapse = 0f;
    private int maxSpanPx;

    TabStrip(Context ctx, Host host) {
        super(ctx);
        this.host = host;
        density = ctx.getResources().getDisplayMetrics().density;
        maxSpanPx = VeloScreen.contentMaxWidthPx(ctx);
        cardW = 96f * density;
        imgH = cardW * 338f / 270f;
        cardH = imgH + 26f * density;
        gap = 10f * density;
        margin = 16f * density;
        dragStart = VeloMotionSpec.STRIP_DRAG_START_DP * density;
        flingPx = VeloMotionSpec.STRIP_DISMISS_FLING_DP_S * density;
        label.setTextSize(11.5f * density);
        label.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        label.setTextAlign(Paint.Align.CENTER);
        hint.setTextSize(12f * density);
        hint.setTextAlign(Paint.Align.CENTER);
        ring.setStyle(Paint.Style.STROKE);
        ring.setStrokeWidth(2.2f * density);
        float r = 14f * density;
        cardPath.addRoundRect(0f, 0f, cardW, cardH, r, r, Path.Direction.CW);
        imgPath.addRoundRect(0f, 0f, cardW, imgH, new float[]{r, r, r, r, 0f, 0f, 0f, 0f}, Path.Direction.CW);
        setClickable(true);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
    }

    void setColors(boolean dark, int accent) {
        card.setColor(dark ? 0xFF1E222B : 0xFFFFFFFF);
        label.setColor(dark ? 0xFFE8ECF4 : 0xFF1A1F2B);
        hint.setColor(0xE6FFFFFF);
        ring.setColor(accent);
        scrim.setColor(0xFF000000);
    }

    boolean isOpen() {
        return isShowing() && !closing;
    }

    /**
     * On screen (also while fading out). 1.2.8: after its first use the strip stays in the view tree,
     * hidden, so the next pull shows it at once instead of adding a full-screen view (a layout pass of
     * the whole browser right when the finger starts moving).
     */
    boolean isShowing() {
        return getParent() != null && getVisibility() == VISIBLE;
    }

    /** Strip y (px) of the row edge farthest from the bar, past the hint line: keep pop-ups beyond it. */
    float farEdge() {
        float top = rowTop();
        return direction < 0 ? top - 30f * density : top + cardH + 34f * density;
    }

    int direction() {
        return direction;
    }

    // ------------------------------------------------------------------ open / close

    /**
     * Opens over {@code parent}, growing from the bar edge at window y {@code anchorY} in
     * {@code direction} (-1 up, +1 down); {@code fingerX} = where the pull started.
     */
    void open(FrameLayout parent, float anchorY, int direction, float fingerX) {
        if (host.count() <= 0) {
            return;
        }
        boolean wasFading = isShowing() && closing;
        loadTabs();
        this.direction = direction;
        parent.getLocationInWindow(winLoc);
        this.anchorY = anchorY - winLoc[1];
        openX = fingerX;
        scrubbing = true;
        movedSinceOpen = false;
        tapMode = false;
        closing = false;
        resetDrag();
        ghostOn = false;
        ghostThumb = null;
        collapseFrom = -1;
        collapse = 0f;
        hintText = direction < 0 ? "Rê để chọn tab · thả tay để mở · đẩy lên để đóng"
                : "Rê để chọn tab · thả tay để mở · kéo xuống để đóng";
        if (getParent() != parent) {
            if (getParent() instanceof ViewGroup) {
                ((ViewGroup) getParent()).removeView(this);
            }
            parent.addView(this, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        } else if (parent.getChildAt(parent.getChildCount() - 1) != this) {
            bringToFront(); // something was added above it since last time
        }
        setVisibility(VISIBLE);
        maxSpanPx = VeloScreen.contentMaxWidthPx(getContext());
        scroll = targetScroll(parent.getWidth());
        if (!wasFading) {
            appear = 0f;
        } // pulled again while it faded out: it comes back from where it is, no blink
        startPhase(false);
        performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
    }

    /** Reads the tab list again (after a close, or "Hoàn tác" brought a tab back while open). */
    void reload() {
        if (!isShowing() || closing || pendingClose >= 0) {
            return;
        }
        if (host.count() <= 0) {
            close(-1);
            return;
        }
        loadTabs();
        kick();
    }

    /** A tab preview arrived (the current page copied just as the strip opened): draw the new one. */
    void refreshThumbs() {
        if (!isShowing() || pendingClose >= 0 || count != host.count()) {
            return;
        }
        for (int i = 0; i < count; i++) {
            Bitmap b = host.thumbnail(i);
            thumbs[i] = b != null && !b.isRecycled() ? b : null;
        }
        invalidate();
    }

    private void loadTabs() {
        count = host.count();
        labels = new String[count];
        thumbs = new Bitmap[count];
        for (int i = 0; i < count; i++) {
            String l = host.label(i);
            labels[i] = TextUtils.ellipsize(l != null ? l : "", label, cardW - 12f * density,
                    TextUtils.TruncateAt.END).toString();
            Bitmap b = host.thumbnail(i);
            thumbs[i] = b != null && !b.isRecycled() ? b : null;
        }
        selected = count > 0 ? Math.max(0, Math.min(count - 1, host.active())) : -1;
    }

    /** Closes; {@code pick} >= 0 opens that tab right away while the strip fades over it. */
    void close(int pick) {
        if (!isShowing() || closing) {
            return;
        }
        if (pendingClose >= 0) {
            pick = -1; // indices are about to shift: just close
            flushPendingClose();
            if (!isShowing() || closing) {
                return;
            }
        }
        closing = true;
        scrubbing = false;
        resetDrag();
        if (pick >= 0) {
            host.select(pick);
        }
        startPhase(true);
    }

    /** Removes at once (layout change, pause, fullscreen video). */
    void dismissNow() {
        removeCallbacks(tick);
        closing = false;
        scrubbing = false;
        resetDrag();
        ghostOn = false;
        ghostThumb = null;
        flushPendingClose();
        boolean was = isShowing();
        setVisibility(INVISIBLE);
        thumbs = new Bitmap[0];
        labels = new String[0];
        count = 0;
        if (was) {
            host.onStripClosed();
        }
    }

    private void resetDrag() {
        dragIdx = -1;
        dragDy = 0f;
        dragging = false;
        dragReturning = false;
        liftArmed = false;
        if (velocity != null) {
            velocity.recycle();
            velocity = null;
        }
    }

    private void startPhase(boolean out) {
        phaseStart = SystemClock.uptimeMillis();
        phaseFrom = appear;
        if (!VeloMotion.enabled(getContext())) {
            appear = out ? 0f : 1f;
            if (out) {
                dismissNow();
                return;
            }
            invalidate();
            return;
        }
        kick();
    }

    private void frame() {
        if (!isShowing()) {
            return;
        }
        long now = SystemClock.uptimeMillis();
        long t = now - phaseStart;
        // same glide speed at 60, 90 and 120 Hz, and no jump after a dropped frame
        float frames = VeloMotionSpec.frameSteps(lastFrameMs <= 0L ? 16L : now - lastFrameMs);
        lastFrameMs = now;
        boolean again = false;
        if (closing) {
            float f = Math.min(1f, t / (float) OUT_MS);
            appear = phaseFrom * (1f - f * f);
            if (f >= 1f) {
                dismissNow();
                return;
            }
            again = true;
        } else if (appear < 1f) {
            float f = Math.min(1f, t / (float) IN_MS);
            appear = phaseFrom + (1f - phaseFrom) * easeOut(f);
            again = f < 1f;
        }
        // the row glides to keep the picked card in view
        float want = targetScroll(getWidth());
        float d = want - scroll;
        if (Math.abs(d) > 0.5f) {
            scroll += d * VeloMotionSpec.perFrame(0.28f, frames);
            again = true;
        } else {
            scroll = want;
        }
        if (dragReturning) {
            dragDy *= (float) Math.pow(0.62f, frames);
            if (Math.abs(dragDy) < 0.5f) {
                dragDy = 0f;
                dragReturning = false;
                dragIdx = -1;
            } else {
                again = true;
            }
        }
        if (ghostOn) {
            float f = Math.min(1f, (now - ghostStart) / (float) VeloMotionSpec.STRIP_FLY_MS);
            ghostDy = ghostFromDy + (ghostToDy - ghostFromDy) * easeIn(f);
            if (f >= 1f) {
                ghostOn = false;
                ghostThumb = null;
            } else {
                again = true;
            }
        }
        if (collapseFrom >= 0) {
            float f = Math.min(1f, (now - collapseStart) / (float) VeloMotionSpec.STRIP_COLLAPSE_MS);
            collapse = 1f - easeOut(f);
            if (f >= 1f) {
                collapseFrom = -1;
                collapse = 0f;
            } else {
                again = true;
            }
        }
        if (pendingClose >= 0 && !ghostOn && collapseFrom < 0) {
            // the card has gone and the row has closed up: only now close the tab itself (the heavy part)
            flushPendingClose();
            if (!isShowing()) {
                return;
            }
        }
        invalidate();
        if (again && isAttachedToWindow()) {
            postOnAnimation(tick);
        }
    }

    private static float easeOut(float f) {
        return 1f - (1f - f) * (1f - f) * (1f - f);
    }

    private static float easeIn(float f) {
        return f * f;
    }

    private void kick() {
        removeCallbacks(tick);
        if (!VeloMotion.enabled(getContext())) {
            // no motion: jump every running piece to its end
            scroll = targetScroll(getWidth());
            if (dragReturning) {
                dragReturning = false;
                dragIdx = -1;
                dragDy = 0f;
            }
            ghostOn = false;
            ghostThumb = null;
            collapseFrom = -1;
            collapse = 0f;
            invalidate();
            return;
        }
        if (isAttachedToWindow()) {
            postOnAnimation(tick);
        }
    }

    // ------------------------------------------------------------------ geometry

    /** Width of the active tab-strip band: full width on phones, capped to maxContentPx on tablets/foldables. */
    static int stripSpanPx(int viewWidthPx, int maxContentPx) {
        return viewWidthPx <= 0 ? 0 : Math.min(viewWidthPx, Math.max(1, maxContentPx));
    }

    /** Left/right inset from the view edge to the first/last card slot when centered on a wide screen. */
    static float stripSideInsetPx(int viewWidthPx, int maxContentPx, float baseMarginPx) {
        int span = stripSpanPx(viewWidthPx, maxContentPx);
        return (viewWidthPx - span) / 2f + baseMarginPx;
    }

    @Override
    protected void onSizeChanged(int w, int h, int ow, int oh) {
        super.onSizeChanged(w, h, ow, oh);
        maxSpanPx = VeloScreen.contentMaxWidthPx(getContext());
        if (isShowing() && w > 0) {
            if (direction < 0 && oh > 0 && h != oh) {
                anchorY += (h - oh);
            }
            if (w != ow) {
                scroll = targetScroll(w);
            }
            invalidate();
        }
    }

    @Override
    protected void onConfigurationChanged(android.content.res.Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        maxSpanPx = VeloScreen.contentMaxWidthPx(getContext());
        if (isShowing() && getWidth() > 0) {
            scroll = targetScroll(getWidth());
            invalidate();
        }
    }

    private float rowWidth() {
        return count * cardW + Math.max(0, count - 1) * gap;
    }

    /** Scroll that centres the picked card, clamped so the row never leaves the centered strip band empty. */
    private float targetScroll(int width) {
        float row = rowWidth();
        float inset = stripSideInsetPx(width, maxSpanPx, margin);
        if (row + 2f * inset <= width) {
            return -(width - row) / 2f;
        }
        float centre = Math.max(0, selected) * (cardW + gap) + cardW / 2f;
        float s = centre - width / 2f;
        return Math.max(-inset, Math.min(row + inset - width, s));
    }

    private float rowTop() {
        float lift = (1f - appear) * 24f * density;
        float off = 14f * density;
        if (direction < 0) {
            return anchorY - off - cardH + lift;
        }
        return anchorY + off - lift;
    }

    private float cardLeft(int i) {
        float x = i * (cardW + gap) - scroll;
        if (collapseFrom >= 0 && i >= collapseFrom) {
            x += collapse * (cardW + gap);
        }
        return x;
    }

    static boolean inStripBand(float x, int viewWidthPx, int maxSpanPx) {
        if (viewWidthPx <= 0) {
            return true;
        }
        float bandPad = Math.max(0f, (viewWidthPx - stripSpanPx(viewWidthPx, maxSpanPx)) / 2f);
        return x >= bandPad && x <= viewWidthPx - bandPad;
    }

    private int cardAt(float x, float y) {
        if (!inStripBand(x, getWidth(), maxSpanPx)) {
            return -1;
        }
        float top = rowTop();
        if (y < top - 12f * density || y > top + cardH + 12f * density) {
            return -1;
        }
        float rx = x + scroll;
        if (rx < 0f) {
            return -1;
        }
        int i = (int) (rx / (cardW + gap));
        if (i >= count || rx - i * (cardW + gap) > cardW) {
            return -1;
        }
        return i;
    }

    // ------------------------------------------------------------------ input

    /** While the pull that opened the strip continues (window x/y of the finger). */
    void scrubTo(float x, float y) {
        if (!scrubbing || count == 0) {
            return;
        }
        getLocationInWindow(winLoc);
        float sy = y - winLoc[1];
        // 1.2.8: pushed on past the row, the picked card follows the finger; let go there = close it
        float lift = VeloMotionSpec.stripScrubLift(sy, rowTop(), cardH, direction, VeloMotionSpec.STRIP_SCRUB_LIFT_START);
        if (lift > 0f && selected >= 0) {
            dragIdx = selected;
            dragReturning = false;
            dragDy = direction < 0 ? -lift : lift;
            boolean armed = lift >= cardH * VeloMotionSpec.STRIP_DISMISS_FRACTION;
            if (armed != liftArmed) {
                liftArmed = armed;
                hintText = armed ? "Thả tay để đóng tab" : "Rê để chọn tab · thả tay để mở";
                performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
            }
            invalidate();
            return; // the picked card stays picked while it is lifted
        }
        if (dragIdx >= 0 && !dragReturning) {
            // came back down into the row: the card settles again
            dragReturning = true;
            if (liftArmed) {
                liftArmed = false;
                hintText = "Rê để chọn tab · thả tay để mở";
            }
            kick();
        }
        if (Math.abs(x - openX) > 16f * density) {
            movedSinceOpen = true;
        }
        if (!movedSinceOpen) {
            return;
        }
        int w = getWidth();
        float inset = stripSideInsetPx(w, maxSpanPx, margin);
        int i = VeloMotionSpec.stripIndexForX(x - inset, Math.max(1f, w - 2f * inset), count);
        setSelected(i);
    }

    /** The finger of the opening pull lifted. */
    void endScrub(boolean cancelled) {
        if (!scrubbing) {
            return;
        }
        scrubbing = false;
        if (cancelled) {
            close(-1);
        } else if (liftArmed && dragIdx >= 0) {
            // thrown off: close that tab, keep the strip open for more
            liftArmed = false;
            enterTapMode();
            dismissCard(dragIdx, dragDy, 0f);
        } else if (dragIdx >= 0) {
            dragReturning = true;
            enterTapMode();
            kick();
        } else if (movedSinceOpen) {
            close(selected);
        } else {
            // a flick: stay open for taps
            enterTapMode();
            invalidate();
        }
    }

    private void enterTapMode() {
        tapMode = true;
        hintText = direction < 0 ? "Chạm để mở tab · vuốt thẻ lên để đóng" : "Chạm để mở tab · vuốt thẻ xuống để đóng";
    }

    private void setSelected(int i) {
        if (i != selected && i >= 0 && i < count) {
            selected = i;
            performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
            kick();
        }
    }

    /**
     * Throws card {@code index} off (from offset {@code fromDy}). The card leaves the row at once; its tab is
     * closed when the motion has finished ({@link #flushPendingClose}), so closing never stalls the throw.
     */
    private void dismissCard(int index, float fromDy, float vy) {
        flushPendingClose();
        if (index < 0 || index >= count) {
            resetDrag();
            return;
        }
        int dir = fromDy != 0f ? (fromDy < 0f ? -1 : 1) : (vy < 0f ? -1 : 1);
        ghostThumb = thumbs[index];
        ghostLabel = labels[index];
        ghostX = cardLeft(index);
        ghostFromDy = fromDy;
        ghostDy = fromDy;
        ghostToDy = dir * (getHeight() + cardH);
        ghostStart = SystemClock.uptimeMillis();
        ghostOn = true;
        dragIdx = -1;
        dragDy = 0f;
        dragging = false;
        dragReturning = false;
        liftArmed = false;
        performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
        // drop the card from the row now
        int n = count - 1;
        String[] l2 = new String[n];
        Bitmap[] t2 = new Bitmap[n];
        for (int i = 0, j = 0; i < count; i++) {
            if (i != index) {
                l2[j] = labels[i];
                t2[j] = thumbs[i];
                j++;
            }
        }
        labels = l2;
        thumbs = t2;
        count = n;
        selected = VeloMotionSpec.stripSelectionAfterClose(selected, index, count);
        pendingClose = index;
        if (count <= 0 || !VeloMotion.enabled(getContext())) {
            flushPendingClose();
            if (!isShowing() || closing) {
                return;
            }
        } else if (index < count) {
            collapseFrom = index;
            collapseStart = SystemClock.uptimeMillis();
            collapse = 1f;
        }
        kick();
    }

    /** Closes the tab of the last thrown card, if that has not happened yet. */
    private void flushPendingClose() {
        int i = pendingClose;
        if (i < 0) {
            return;
        }
        pendingClose = -1;
        host.closeTab(i);
        if (!isShowing() || closing) {
            return; // the host closed the strip (last tab)
        }
        if (host.count() <= 0) {
            close(-1);
            return;
        }
        loadTabs();
        invalidate();
    }

    @Override
    public boolean onTouchEvent(MotionEvent ev) {
        if (closing) {
            return true;
        }
        if (!tapMode) {
            return true; // the opening gesture is fed through scrubTo / endScrub
        }
        switch (ev.getActionMasked()) {
            case MotionEvent.ACTION_DOWN: {
                flushPendingClose(); // a new touch works on the real tab list
                if (!isShowing() || closing) {
                    return true;
                }
                downX = ev.getX();
                downY = ev.getY();
                int i = cardAt(downX, downY);
                downOnCards = i >= 0;
                resetDrag();
                if (i >= 0) {
                    dragIdx = i; // candidate until the finger moves
                    velocity = VelocityTracker.obtain();
                    velocity.addMovement(ev);
                }
                return true;
            }
            case MotionEvent.ACTION_MOVE: {
                if (velocity != null) {
                    velocity.addMovement(ev);
                }
                float dx = ev.getX() - downX;
                float dy = ev.getY() - downY;
                if (downOnCards && dragIdx >= 0 && !dragging
                        && Math.abs(dy) > dragStart && Math.abs(dy) > Math.abs(dx) * 1.2f) {
                    // a vertical move on a card: drag it off to close (start from here, no jump by the slop)
                    dragging = true;
                    downY += dy > 0 ? dragStart : -dragStart;
                    if (getParent() != null) {
                        getParent().requestDisallowInterceptTouchEvent(true);
                    }
                }
                if (dragging) {
                    dragDy = ev.getY() - downY;
                    boolean armed = Math.abs(dragDy) >= cardH * VeloMotionSpec.STRIP_DISMISS_FRACTION;
                    if (armed != liftArmed) {
                        liftArmed = armed;
                        performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                    }
                    invalidate();
                    return true;
                }
                if (downOnCards && Math.abs(dx) > 12f * density) {
                    dragIdx = -1; // sideways: pick instead
                    int w = getWidth();
                    float inset = stripSideInsetPx(w, maxSpanPx, margin);
                    int i = VeloMotionSpec.stripIndexForX(ev.getX() - inset, Math.max(1f, w - 2f * inset), count);
                    setSelected(i);
                }
                return true;
            }
            case MotionEvent.ACTION_UP: {
                boolean still = Math.abs(ev.getX() - downX) < 12f * density && Math.abs(ev.getY() - downY) < 12f * density;
                if (dragging && dragIdx >= 0) {
                    dragging = false;
                    float vy = 0f;
                    if (velocity != null) {
                        velocity.addMovement(ev);
                        velocity.computeCurrentVelocity(1000);
                        vy = velocity.getYVelocity();
                    }
                    if (VeloMotionSpec.stripDismissOnRelease(dragDy, vy, cardH, flingPx)) {
                        dismissCard(dragIdx, dragDy, vy);
                    } else {
                        liftArmed = false;
                        dragReturning = true;
                        kick();
                    }
                    if (velocity != null) {
                        velocity.recycle();
                        velocity = null;
                    }
                    return true;
                }
                if (downOnCards) {
                    int i = cardAt(ev.getX(), ev.getY());
                    close(still && i >= 0 ? i : selected);
                } else if (still) {
                    close(-1);
                }
                resetDrag();
                return true;
            }
            case MotionEvent.ACTION_CANCEL:
                if (dragging && dragIdx >= 0) {
                    dragging = false;
                    dragReturning = true;
                    liftArmed = false;
                    kick();
                }
                if (velocity != null) {
                    velocity.recycle();
                    velocity = null;
                }
                return true;
            default:
                return true;
        }
    }

    // ------------------------------------------------------------------ drawing

    @Override
    protected void onDraw(Canvas canvas) {
        if (count == 0 && !ghostOn) {
            return;
        }
        int w = getWidth();
        int h = getHeight();
        scrim.setAlpha(Math.round(0x73 * appear));
        canvas.drawRect(0f, 0f, w, h, scrim);
        float top = rowTop();
        int alpha = Math.round(255 * Math.min(1f, appear * 1.4f));
        int bg = host.pageBackground();
        int span = stripSpanPx(w, maxSpanPx);
        float bandPad = Math.max(0f, (w - span) / 2f);
        float minX = bandPad;
        float maxX = w - bandPad;
        int bandSave = bandPad > 0f ? canvas.save() : -1;
        if (bandSave >= 0) {
            canvas.clipRect(minX, 0f, maxX, h);
        }
        for (int i = 0; i < count; i++) {
            float left = cardLeft(i);
            if (left > maxX || left + cardW < minX) {
                continue;
            }
            float dy = i == dragIdx ? dragDy : 0f;
            int a = dy != 0f ? Math.round(alpha * VeloMotionSpec.stripDragAlpha(dy, cardH)) : alpha;
            drawCard(canvas, left, top + dy, thumbs[i], labels[i], i == selected, a, bg);
        }
        if (ghostOn) {
            float a = VeloMotionSpec.stripDragAlpha(ghostDy, cardH);
            drawCard(canvas, ghostX, top + ghostDy, ghostThumb, ghostLabel, false, Math.round(alpha * a), bg);
        }
        if (bandSave >= 0) {
            canvas.restoreToCount(bandSave);
        }
        hint.setAlpha(Math.round(0xE6 * appear));
        float hy = direction < 0 ? top - 14f * density : top + cardH + 24f * density;
        canvas.drawText(hintText, w / 2f, hy, hint);
    }

    private void drawCard(Canvas canvas, float left, float top, Bitmap b, String text, boolean sel, int alpha, int bg) {
        float s = sel ? 1.08f : 0.96f;
        int save = canvas.save();
        canvas.translate(left, top);
        canvas.scale(s, s, cardW / 2f, direction < 0 ? cardH : 0f);
        card.setAlpha(alpha);
        canvas.drawPath(cardPath, card);
        canvas.save();
        canvas.clipPath(imgPath);
        int c = card.getColor();
        card.setColor(bg);
        card.setAlpha(alpha);
        canvas.drawRect(0f, 0f, cardW, imgH, card);
        card.setColor(c);
        card.setAlpha(alpha);
        if (b != null && !b.isRecycled() && b.getWidth() > 0) {
            float k = cardW / b.getWidth();
            matrix.setScale(k, k);
            img.setAlpha(alpha);
            canvas.drawBitmap(b, matrix, img);
        }
        canvas.restore();
        label.setAlpha(alpha);
        canvas.drawText(text, cardW / 2f, imgH + 17f * density, label);
        if (sel) {
            ring.setAlpha(alpha);
            canvas.drawPath(cardPath, ring);
        }
        canvas.restoreToCount(save);
    }

    @Override
    protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        removeCallbacks(tick);
        if (velocity != null) {
            velocity.recycle();
            velocity = null;
        }
    }
}
