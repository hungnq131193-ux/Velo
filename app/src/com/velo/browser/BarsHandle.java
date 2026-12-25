package com.velo.browser;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Rect;
import android.graphics.drawable.Drawable;
import android.os.Build;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.widget.FrameLayout;

import java.util.Collections;

/**
 * "Ẩn hẳn" (1.3.8): the small handle at the screen edge while web pages are read without any bars. A tap or a pull
 * inwards calls the bars up; dragged up or down it stays where it is left. It fades a little when not touched.
 */
final class BarsHandle extends View {

    private static final int WIDE_DP = 34;
    private static final int TALL_DP = 76;
    private static final float RESTING = 0.55f;

    private final Runnable call;
    private final VeloGlass.Pane glass;
    private final Paint ink = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path chevron = new Path();
    private final float dp;
    private final int slop;
    private View watched;
    private boolean left;
    private float downX;
    private float downY;
    private float startShift;
    private boolean dragging;
    private boolean called;

    BarsHandle(Context ctx, Runnable call) {
        super(ctx);
        this.call = call;
        dp = getResources().getDisplayMetrics().density;
        slop = ViewConfiguration.get(ctx).getScaledTouchSlop();
        glass = VeloGlass.pane(ctx, 99f, 0).clear();
        glass.setCallback(this);
        ink.setStyle(Paint.Style.STROKE);
        ink.setStrokeWidth(2f * dp);
        ink.setStrokeCap(Paint.Cap.ROUND);
        ink.setStrokeJoin(Paint.Join.ROUND);
        setClickable(true);
        setFocusable(true);
        setTag("velo_bars_handle");
        setContentDescription("Hiện thanh công cụ");
    }

    /** Dark glass on pale pages and the other way round, like the reading island. */
    void style(boolean dark, boolean leftHanded) {
        int fill = dark ? 0xECEEF3 : 0x171A22;
        glass.floating(dark ? VeloGlass.LIGHT : VeloGlass.DARK)
                .setTint(VeloGlass.pick(getContext(), 0x8C000000, 0xD9000000) | fill);
        ink.setColor(dark ? 0xFF15171D : 0xFFF4F5F8);
        if (left != leftHanded && getLayoutParams() != null) {
            left = leftHanded;
            setLayoutParams(place());
        }
        left = leftHanded;
        shape();
        invalidate();
    }

    FrameLayout.LayoutParams place() {
        return new FrameLayout.LayoutParams(Math.round(WIDE_DP * dp), Math.round(TALL_DP * dp),
                Gravity.TOP | (left ? Gravity.LEFT : Gravity.RIGHT));
    }

    /** Pure rule (unit-tested): the top of the handle for a saved place, clear of the status and gesture bars. */
    static float shift(float place, int parentH, int ownH) {
        float free = Math.max(0, parentH - ownH);
        return Math.max(free * 0.08f, Math.min(free * 0.92f, free * place));
    }

    void comeIn() {
        animate().cancel();
        long d = VeloMotion.duration(getContext(), VeloMotion.SMALL_MS, false);
        setAlpha(1f);
        if (d > 0) {
            setTranslationX((left ? -1 : 1) * 20f * dp);
            VeloMotion.animate(this, d, VeloMotion.EMPHASIZED, false).translationX(0f).start();
        } else {
            setTranslationX(0f);
        }
        restSoon();
    }

    private final Runnable rest = new Runnable() {
        @Override
        public void run() {
            long d = VeloMotion.duration(getContext(), VeloMotion.SMALL_MS, false);
            if (d > 0) {
                VeloMotion.animate(BarsHandle.this, d, VeloMotion.EMPHASIZED, false).alpha(RESTING).start();
            } else {
                setAlpha(RESTING);
            }
        }
    };

    private void restSoon() {
        removeCallbacks(rest);
        postDelayed(rest, 2000L);
    }

    /** Rotated, unfolded or resized: the same place on the new height. */
    private final OnLayoutChangeListener follow = new OnLayoutChangeListener() {
        @Override
        public void onLayoutChange(View v, int l, int t, int r, int b, int ol, int ot, int or, int ob) {
            if (b - t != ob - ot) {
                toPlace(b - t);
            }
        }
    };

    private void toPlace(int parentH) {
        if (!dragging) {
            setTranslationY(shift(VeloConfig.getBarsHandleY(getContext()), parentH, Math.round(TALL_DP * dp)));
        }
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        watched = (View) getParent();
        watched.addOnLayoutChangeListener(follow);
        toPlace(watched.getHeight());
    }

    @Override
    protected void onDetachedFromWindow() {
        if (watched != null) {
            watched.removeOnLayoutChangeListener(follow);
            watched = null;
        }
        removeCallbacks(rest);
        animate().cancel();
        dragging = false;
        super.onDetachedFromWindow();
    }

    @Override
    protected void onLayout(boolean changed, int l, int t, int r, int b) {
        super.onLayout(changed, l, t, r, b);
        shape();
        if (Build.VERSION.SDK_INT >= 29) { // the pull inwards is ours here, not the system's Back
            setSystemGestureExclusionRects(Collections.singletonList(new Rect(0, 0, r - l, b - t)));
        }
    }

    /** A drop hanging from the edge: half of the capsule lies outside the screen. */
    private void shape() {
        int w = getWidth();
        int h = getHeight();
        int out = Math.round(18 * dp);
        int half = Math.round(24 * dp);
        glass.setBounds(left ? -out : w - out, h / 2 - half, left ? out : w + out, h / 2 + half);
        float in = left ? 1 : -1;
        float cx = left ? 8.5f * dp : w - 8.5f * dp;
        chevron.rewind();
        chevron.moveTo(cx - in * 2f * dp, h / 2f - 4.5f * dp);
        chevron.lineTo(cx + in * 2f * dp, h / 2f);
        chevron.lineTo(cx - in * 2f * dp, h / 2f + 4.5f * dp);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        glass.draw(canvas);
        canvas.drawPath(chevron, ink);
    }

    @Override
    protected boolean verifyDrawable(Drawable who) {
        return who == glass || super.verifyDrawable(who);
    }

    @Override
    public boolean onTouchEvent(MotionEvent ev) {
        float dx = ev.getRawX() - downX;
        float dy = ev.getRawY() - downY;
        switch (ev.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                downX = ev.getRawX();
                downY = ev.getRawY();
                startShift = getTranslationY();
                dragging = false;
                called = false;
                removeCallbacks(rest);
                animate().cancel();
                setTranslationX(0f);
                setAlpha(1f);
                return true;
            case MotionEvent.ACTION_MOVE:
                if (!dragging && !called && (left ? dx : -dx) > 20f * dp && Math.abs(dx) > Math.abs(dy)) {
                    called = true;
                    post(call); // it takes this view away: not in the middle of a touch
                } else if (!called && (dragging || Math.abs(dy) > slop) && getParent() instanceof View) {
                    dragging = true;
                    int h = ((View) getParent()).getHeight();
                    setTranslationY(shift((startShift + dy) / Math.max(1, h - getHeight()), h, getHeight()));
                }
                return true;
            case MotionEvent.ACTION_UP:
                if (dragging && getParent() instanceof View) {
                    VeloConfig.setBarsHandleY(getContext(), getTranslationY()
                            / Math.max(1, ((View) getParent()).getHeight() - getHeight()));
                } else if (!called) {
                    performClick();
                }
                dragging = false;
                restSoon();
                return true;
            case MotionEvent.ACTION_CANCEL:
                dragging = false;
                restSoon();
                return true;
            default:
                return true;
        }
    }

    @Override
    public boolean performClick() {
        super.performClick();
        post(call);
        return true;
    }
}
