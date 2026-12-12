package com.netease.cloudmusic;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.text.TextPaint;
import android.text.TextUtils;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;

/**
 * 1.1.4 tab strip: pulling the address bar away from its screen edge lifts a row of tab previews out of
 * the bar. Sliding the finger sideways picks a tab (the whole screen width maps onto the tab list, so
 * many tabs stay reachable), lifting the finger opens it. A short flick leaves the strip open: then a
 * tap opens a tab and a tap on the dimmed page closes the strip.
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
    private final Paint scrim = new Paint();
    private final Paint card = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint img = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final Paint ring = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint label = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint hint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final Path cardPath = new Path();
    private final Path imgPath = new Path();
    private final RectF rect = new RectF();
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
    /** Screen y of the bar edge the strip grows from. */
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
    private int pickedOnClose = -1;
    private String hintText = "";

    TabStrip(Context ctx, Host host) {
        super(ctx);
        this.host = host;
        density = ctx.getResources().getDisplayMetrics().density;
        cardW = 96f * density;
        imgH = cardW * 338f / 270f;
        cardH = imgH + 26f * density;
        gap = 10f * density;
        margin = 16f * density;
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
        return getParent() != null && !closing;
    }

    boolean isScrubbing() {
        return scrubbing;
    }

    // ------------------------------------------------------------------ open / close

    /**
     * Opens over {@code parent}, growing from the bar edge at window y {@code anchorY} in
     * {@code direction} (-1 up, +1 down); {@code fingerX} = where the pull started.
     */
    void open(FrameLayout parent, float anchorY, int direction, float fingerX) {
        count = host.count();
        if (count <= 0) {
            return;
        }
        labels = new String[count];
        thumbs = new Bitmap[count];
        for (int i = 0; i < count; i++) {
            String l = host.label(i);
            labels[i] = TextUtils.ellipsize(l != null ? l : "", label, cardW - 12f * density,
                    TextUtils.TruncateAt.END).toString();
            Bitmap b = host.thumbnail(i);
            thumbs[i] = b != null && !b.isRecycled() ? b : null;
        }
        selected = Math.max(0, Math.min(count - 1, host.active()));
        this.direction = direction;
        int[] loc = new int[2];
        parent.getLocationInWindow(loc);
        this.anchorY = anchorY - loc[1];
        openX = fingerX;
        scrubbing = true;
        movedSinceOpen = false;
        tapMode = false;
        closing = false;
        pickedOnClose = -1;
        hintText = "Rê để chọn tab · thả tay để mở";
        if (getParent() != parent) {
            if (getParent() instanceof ViewGroup) {
                ((ViewGroup) getParent()).removeView(this);
            }
            parent.addView(this, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        }
        scroll = targetScroll(parent.getWidth());
        appear = 0f;
        startPhase(false);
        performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
    }

    /** Closes; {@code pick} >= 0 opens that tab once the strip is gone (or right away without motion). */
    void close(int pick) {
        if (getParent() == null || closing) {
            return;
        }
        closing = true;
        scrubbing = false;
        pickedOnClose = pick;
        if (pick >= 0) {
            // the tab opens at once; the strip fades over it
            host.select(pick);
            pickedOnClose = -1;
        }
        startPhase(true);
    }

    /** Removes at once (layout change, pause, fullscreen video). */
    void dismissNow() {
        removeCallbacks(tick);
        closing = false;
        scrubbing = false;
        boolean was = getParent() != null;
        if (getParent() instanceof ViewGroup) {
            ((ViewGroup) getParent()).removeView(this);
        }
        thumbs = new Bitmap[0];
        if (was) {
            host.onStripClosed();
        }
    }

    private void startPhase(boolean out) {
        phaseStart = android.os.SystemClock.uptimeMillis();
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
        removeCallbacks(tick);
        postOnAnimation(tick);
    }

    private void frame() {
        if (getParent() == null) {
            return;
        }
        long t = android.os.SystemClock.uptimeMillis() - phaseStart;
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
            float e = 1f - (1f - f) * (1f - f) * (1f - f);
            appear = phaseFrom + (1f - phaseFrom) * e;
            again = f < 1f;
        }
        // the row glides to keep the picked card in view
        float want = targetScroll(getWidth());
        float d = want - scroll;
        if (Math.abs(d) > 0.5f) {
            scroll += d * 0.28f;
            again = true;
        } else {
            scroll = want;
        }
        invalidate();
        if (again && isAttachedToWindow()) {
            postOnAnimation(tick);
        }
    }

    private void kick() {
        removeCallbacks(tick);
        if (isAttachedToWindow()) {
            postOnAnimation(tick);
        }
    }

    // ------------------------------------------------------------------ geometry

    private float rowWidth() {
        return count * cardW + Math.max(0, count - 1) * gap;
    }

    /** Scroll that centres the picked card, clamped so the row never leaves a margin empty. */
    private float targetScroll(int width) {
        float row = rowWidth();
        if (row + 2 * margin <= width) {
            return -(width - row) / 2f;
        }
        float centre = selected * (cardW + gap) + cardW / 2f;
        float s = centre - width / 2f;
        return Math.max(-margin, Math.min(row + margin - width, s));
    }

    private float rowTop() {
        float lift = (1f - appear) * 24f * density;
        float off = 14f * density;
        if (direction < 0) {
            return anchorY - off - cardH + lift;
        }
        return anchorY + off - lift;
    }

    private int cardAt(float x, float y) {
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

    /** While the pull that opened the strip continues (screen x of the finger). */
    void scrubTo(float x) {
        if (!scrubbing || count == 0) {
            return;
        }
        if (Math.abs(x - openX) > 16f * density) {
            movedSinceOpen = true;
        }
        if (!movedSinceOpen) {
            return;
        }
        int w = getWidth();
        int i = VeloMotionSpec.stripIndexForX(x - margin, Math.max(1f, w - 2 * margin), count);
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
        } else if (movedSinceOpen) {
            close(selected);
        } else {
            // a flick: stay open for taps
            tapMode = true;
            hintText = "Chạm để mở tab";
            invalidate();
        }
    }

    private void setSelected(int i) {
        if (i != selected && i >= 0 && i < count) {
            selected = i;
            performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
            kick();
        }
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
                downX = ev.getX();
                downY = ev.getY();
                int i = cardAt(downX, downY);
                downOnCards = i >= 0;
                if (i >= 0) {
                    setSelected(i);
                }
                return true;
            }
            case MotionEvent.ACTION_MOVE: {
                if (downOnCards) {
                    int i = VeloMotionSpec.stripIndexForX(ev.getX() - margin, Math.max(1f, getWidth() - 2 * margin), count);
                    if (Math.abs(ev.getX() - downX) > 12f * density) {
                        setSelected(i);
                    }
                }
                return true;
            }
            case MotionEvent.ACTION_UP: {
                boolean still = Math.abs(ev.getX() - downX) < 12f * density && Math.abs(ev.getY() - downY) < 12f * density;
                if (downOnCards) {
                    close(selected);
                } else if (still) {
                    close(-1);
                }
                return true;
            }
            case MotionEvent.ACTION_CANCEL:
                return true;
            default:
                return true;
        }
    }

    // ------------------------------------------------------------------ drawing

    @Override
    protected void onDraw(Canvas canvas) {
        if (count == 0) {
            return;
        }
        scrim.setAlpha(Math.round(0x73 * appear));
        canvas.drawRect(0f, 0f, getWidth(), getHeight(), scrim);
        float top = rowTop();
        int alpha = Math.round(255 * Math.min(1f, appear * 1.4f));
        card.setAlpha(alpha);
        img.setAlpha(alpha);
        label.setAlpha(alpha);
        int bg = host.pageBackground();
        for (int i = 0; i < count; i++) {
            float left = i * (cardW + gap) - scroll;
            if (left > getWidth() || left + cardW < 0f) {
                continue;
            }
            boolean sel = i == selected;
            float s = sel ? 1.08f : 0.96f;
            int save = canvas.save();
            canvas.translate(left, top);
            canvas.scale(s, s, cardW / 2f, direction < 0 ? cardH : 0f);
            canvas.drawPath(cardPath, card);
            canvas.save();
            canvas.clipPath(imgPath);
            int c = card.getColor();
            card.setColor(bg);
            card.setAlpha(alpha);
            canvas.drawRect(0f, 0f, cardW, imgH, card);
            card.setColor(c);
            card.setAlpha(alpha);
            Bitmap b = thumbs[i];
            if (b != null && !b.isRecycled() && b.getWidth() > 0) {
                float k = cardW / b.getWidth();
                matrix.setScale(k, k);
                canvas.drawBitmap(b, matrix, img);
            }
            canvas.restore();
            canvas.drawText(labels[i], cardW / 2f, imgH + 17f * density, label);
            if (sel) {
                ring.setAlpha(alpha);
                canvas.drawPath(cardPath, ring);
            }
            canvas.restoreToCount(save);
        }
        hint.setAlpha(Math.round(0xE6 * appear));
        float hy = direction < 0 ? top - 14f * density : top + cardH + 24f * density;
        canvas.drawText(hintText, getWidth() / 2f, hy, hint);
    }

    @Override
    protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        removeCallbacks(tick);
    }
}
