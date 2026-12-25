package com.velo.browser;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Shader;
import android.view.View;

/**
 * (1.1.5) "Gương Velo": a tiny live browser in the Settings header. Every change made below
 * (bar layout, Back button, auto-hide island, page-coloured bars, dark pages, theme) shows up here
 * at once, morphing from the old look to the new one, with a light sweep when action light is on.
 * Paints are built once; draw() only sets colours and rectangles.
 */
final class SettingsMirror extends View {

    /** Everything the mirror shows. Plain fields: the activity fills it from VeloConfig. */
    static final class State {
        int layout;          // 0 merged top, 1 merged bottom, 2 split
        boolean showBack;
        boolean autoHide;
        boolean hideFully;
        boolean pageTint;
        boolean webDark;
        boolean dark;

        State copy() {
            State s = new State();
            s.layout = layout;
            s.showBack = showBack;
            s.autoHide = autoHide;
            s.hideFully = hideFully;
            s.pageTint = pageTint;
            s.webDark = webDark;
            s.dark = dark;
            return s;
        }
    }

    /** Sample site colour of the page in the mirror (a teal header). */
    static final int SITE = 0xFF12A39A;

    private final Paint frame = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint sweep = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF r = new RectF();
    private final android.graphics.Matrix sweepMatrix = new android.graphics.Matrix();
    private LinearGradient sweepShader;
    private final float d;
    private final int accent;
    private State state = new State();

    // Animated amounts (0..1), eased toward the targets of the current state.
    private float topBar;
    private float bottomBar;
    private float merged;     // 1 = bottom bar is a full address bar (merged bottom), 0 = tool dots
    private float back;
    private float tint;
    private float webDark;
    private float island;     // 1 = bars folded into the island (auto-hide demo)
    private float gleam = -1f;
    private ValueAnimator morph;
    private ValueAnimator loop;
    private float[] from = new float[7];

    /** The mirror is also a control: drag its bar up/down, or tap it to try the next layout. */
    interface Listener {
        void onBarDropped(int layout);

        void onMirrorTapped();
    }

    private Listener listener;
    private final Paint zone = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final int slop;
    private float downY;
    private boolean dragging;
    private float dragY = -1f;

    void setListener(Listener l) {
        listener = l;
    }

    SettingsMirror(Context ctx, int accent) {
        super(ctx);
        this.accent = accent;
        d = ctx.getResources().getDisplayMetrics().density;
        frame.setStyle(Paint.Style.STROKE);
        frame.setStrokeWidth(2f * d);
        zone.setStyle(Paint.Style.STROKE);
        zone.setStrokeWidth(1.5f * d);
        zone.setPathEffect(new android.graphics.DashPathEffect(new float[]{4f * d, 3f * d}, 0f));
        slop = android.view.ViewConfiguration.get(ctx).getScaledTouchSlop();
        setClickable(true);
        setContentDescription("Xem trước giao diện Velo");
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_YES);
    }

    /** Sets the state; {@code animate} morphs from the old look (and lights a sweep). */
    void setState(State s, boolean animate) {
        wakeIdle();
        state = s.copy();
        float[] to = targets(state);
        long dur = animate ? VeloMotion.duration(getContext(), 420, false) : 0;
        if (morph != null) {
            morph.cancel();
            morph = null;
        }
        if (dur <= 0) {
            apply(to, 1f, to);
            invalidate();
            updateLoop();
            return;
        }
        from = current();
        final float[] f = from;
        final float[] t = to;
        ValueAnimator a = ValueAnimator.ofFloat(0f, 1f);
        a.setDuration(dur);
        a.setInterpolator(VeloMotion.EMPHASIZED);
        final boolean light = VeloActionLight.enabled(getContext());
        a.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
            @Override
            public void onAnimationUpdate(ValueAnimator va) {
                float k = (Float) va.getAnimatedValue();
                apply(f, k, t);
                gleam = light ? k : -1f;
                invalidate();
            }
        });
        a.addListener(new android.animation.AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(android.animation.Animator animation) {
                gleam = -1f;
                invalidate();
                updateLoop();
            }
        });
        morph = a;
        a.start();
    }

    static float[] targets(State s) {
        return new float[]{
                s.layout == 1 ? 0f : 1f,               // top bar
                s.layout == 0 ? 0f : 1f,               // bottom bar
                s.layout == 1 ? 1f : 0f,               // bottom bar is the address bar
                s.showBack ? 1f : 0f,
                s.pageTint ? 1f : 0f,
                s.webDark ? 1f : 0f,
                0f                                     // island (driven by the loop)
        };
    }

    private float[] current() {
        return new float[]{topBar, bottomBar, merged, back, tint, webDark, island};
    }

    private void apply(float[] f, float k, float[] t) {
        topBar = f[0] + (t[0] - f[0]) * k;
        bottomBar = f[1] + (t[1] - f[1]) * k;
        merged = f[2] + (t[2] - f[2]) * k;
        back = f[3] + (t[3] - f[3]) * k;
        tint = f[4] + (t[4] - f[4]) * k;
        webDark = f[5] + (t[5] - f[5]) * k;
        island = f[6] + (t[6] - f[6]) * k;
    }

    // ---- auto-hide demo: bars fold into the island and come back, only while on screen

    private static final long IDLE_REST_MS = 20_000L;
    private long activeUntil = android.os.SystemClock.uptimeMillis() + IDLE_REST_MS;

    void wakeIdle() {
        activeUntil = android.os.SystemClock.uptimeMillis() + IDLE_REST_MS;
        if (loop == null) {
            updateLoop();
        }
    }

    private void updateLoop() {
        boolean want = state.autoHide && isAttachedToWindow() && getWindowVisibility() == VISIBLE
                && hasWindowFocus()
                && android.os.SystemClock.uptimeMillis() < activeUntil
                && VeloMotion.enabled(getContext());
        if (!want) {
            if (loop != null) {
                loop.cancel();
                loop = null;
            }
            if (island != 0f) {
                island = 0f;
                invalidate();
            }
            return;
        }
        if (loop != null) {
            return;
        }
        ValueAnimator a = ValueAnimator.ofFloat(0f, 1f);
        a.setDuration(4200);
        a.setRepeatCount(ValueAnimator.INFINITE);
        a.setInterpolator(null);
        a.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
            @Override
            public void onAnimationUpdate(ValueAnimator va) {
                if (!hasWindowFocus() || android.os.SystemClock.uptimeMillis() >= activeUntil) {
                    updateLoop();
                    return;
                }
                if (morph != null && morph.isRunning()) {
                    return;
                }
                float next = SettingsSpec.islandCycle((Float) va.getAnimatedValue());
                if (Math.abs(next - island) >= 0.002f) {
                    island = next;
                    invalidate();
                }
            }
        });
        loop = a;
        a.start();
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        updateLoop();
    }

    @Override
    protected void onDetachedFromWindow() {
        if (loop != null) {
            loop.cancel();
            loop = null;
        }
        if (morph != null) {
            morph.cancel();
            morph = null;
        }
        super.onDetachedFromWindow();
    }

    /** 1.1.6: the demo loop stops while Settings sits in the background (no frames for nobody). */
    @Override
    protected void onWindowVisibilityChanged(int visibility) {
        super.onWindowVisibilityChanged(visibility);
        if (visibility == VISIBLE) {
            activeUntil = android.os.SystemClock.uptimeMillis() + IDLE_REST_MS;
        }
        updateLoop();
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) {
            activeUntil = android.os.SystemClock.uptimeMillis() + IDLE_REST_MS;
        }
        updateLoop();
    }

    @Override
    protected void onVisibilityChanged(View changedView, int visibility) {
        super.onVisibilityChanged(changedView, visibility);
        if (loop != null && visibility != VISIBLE) {
            loop.cancel();
            loop = null;
        } else if (visibility == VISIBLE) {
            updateLoop();
        }
    }

    // ---- touch: drag the bar to the top or the bottom of the mirror

    @Override
    public boolean onTouchEvent(android.view.MotionEvent e) {
        float y = e.getY();
        switch (e.getActionMasked()) {
            case android.view.MotionEvent.ACTION_DOWN:
                wakeIdle();
                downY = y;
                dragging = false;
                if (getParent() != null) {
                    getParent().requestDisallowInterceptTouchEvent(true);
                }
                setPressed(true);
                return true;
            case android.view.MotionEvent.ACTION_MOVE:
                if (!dragging && Math.abs(y - downY) > slop) {
                    dragging = true;
                    performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK);
                }
                if (dragging) {
                    boolean wasTop = dragY >= 0f && dragY < getHeight() / 2f;
                    dragY = Math.max(0f, Math.min(getHeight(), y));
                    boolean nowTop = dragY < getHeight() / 2f;
                    if (wasTop != nowTop) {
                        performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK);
                    }
                    invalidate();
                }
                return true;
            case android.view.MotionEvent.ACTION_UP: {
                setPressed(false);
                boolean wasDrag = dragging;
                float at = dragY;
                dragging = false;
                dragY = -1f;
                invalidate();
                if (listener != null) {
                    if (wasDrag) {
                        listener.onBarDropped(SettingsSpec.dropLayout(at, getHeight()));
                    } else {
                        performClick();
                        listener.onMirrorTapped();
                    }
                }
                return true;
            }
            case android.view.MotionEvent.ACTION_CANCEL:
                setPressed(false);
                dragging = false;
                dragY = -1f;
                invalidate();
                return true;
            default:
                return super.onTouchEvent(e);
        }
    }

    @Override
    public boolean performClick() {
        return super.performClick();
    }

    // ---- drawing

    @Override
    protected void onSizeChanged(int w, int h, int ow, int oh) {
        super.onSizeChanged(w, h, ow, oh);
        sweepShader = new LinearGradient(-30f * d, 0, 30f * d, h * 0.3f,
                new int[]{0x00FFFFFF, (accent & 0x00FFFFFF) | 0x55000000, 0x00FFFFFF}, null, Shader.TileMode.CLAMP);
        sweep.setShader(sweepShader);
    }

    private static int mix(int a, int b, float t) {
        return PageTint.blend(a, b, Math.max(0f, Math.min(1f, t)));
    }

    @Override
    protected void onDraw(Canvas c) {
        float w = getWidth();
        float h = getHeight();
        if (w <= 0 || h <= 0) {
            return;
        }
        boolean dark = state.dark;
        int screen = dark ? 0xFF15161B : 0xFFFFFFFF;
        int barBase = dark ? 0xFF22242B : 0xFFF1F3F8;
        int ink = dark ? 0xFFE6E8EE : 0xFF1C1F26;
        int soft = dark ? 0x33FFFFFF : 0x1F000000;
        float pad = 2f * d;
        float rad = 14f * d;

        // phone body + screen
        r.set(pad, pad, w - pad, h - pad);
        fill.setShader(null);
        fill.setColor(screen);
        c.drawRoundRect(r, rad, rad, fill);
        frame.setColor(dark ? 0xFF3A3D46 : 0xFFCDD2DC);
        c.drawRoundRect(r, rad, rad, frame);

        float in = 7f * d;
        float left = pad + in;
        float right = w - pad - in;
        float top = pad + 9f * d;
        float bottom = h - pad - 9f * d;
        float barH = 15f * d;

        // page colour that the bars take on
        // web pages keep their own (white) colours unless "Làm tối trang web" is on
        int pageBg = mix(0xFFFFFFFF, 0xFF17181D, webDark);
        int siteHead = mix(SITE, PageTint.blend(SITE, 0xFF000000, 0.45f), webDark);
        int barCol = mix(barBase, siteHead, tint);
        int barInk = mix(ink, 0xFFFFFFFF, tint);

        float topH = barH * topBar * (1f - island);
        float botH = barH * bottomBar * (1f - island);

        // page
        float pageTop = top + topH + (topH > 0 ? 3f * d : 0f);
        float pageBottom = bottom - botH - (botH > 0 ? 3f * d : 0f);
        r.set(left, pageTop, right, pageBottom);
        fill.setColor(pageBg);
        c.drawRoundRect(r, 6f * d, 6f * d, fill);
        // site header block
        float headH = Math.min(26f * d, (pageBottom - pageTop) * 0.3f);
        r.set(left, pageTop, right, pageTop + headH);
        fill.setColor(siteHead);
        c.drawRoundRect(r, 6f * d, 6f * d, fill);
        // text lines
        int lineCol = mix(0x26000000, 0x40FFFFFF, webDark);
        fill.setColor(lineCol);
        float y = pageTop + headH + 7f * d;
        int n = 0;
        while (y + 3f * d < pageBottom - 4f * d) {
            float lw = (n % 4 == 3) ? (right - left - 10f * d) * 0.55f : (right - left - 10f * d);
            r.set(left + 5f * d, y, left + 5f * d + lw, y + 3f * d);
            c.drawRoundRect(r, 1.5f * d, 1.5f * d, fill);
            y += 7.5f * d;
            n++;
        }

        // top bar: address pill (+ back dot)
        if (topH > 0.5f) {
            drawAddressBar(c, left, top, right, top + topH, barCol, barInk, soft, topBar);
        }
        // bottom bar: address pill (merged bottom) cross-fading with tool dots (split)
        if (botH > 0.5f) {
            float bt = bottom - botH;
            if (merged > 0.01f) {
                drawAddressBar(c, left, bt, right, bottom, barCol, barInk, soft, merged);
            }
            if (merged < 0.99f) {
                r.set(left, bt, right, bottom);
                fill.setColor(barCol);
                fill.setAlpha(Math.round(255 * (1f - merged)));
                c.drawRoundRect(r, botH / 2f, botH / 2f, fill);
                fill.setColor(barInk);
                fill.setAlpha(Math.round(200 * (1f - merged)));
                float cx = (left + right) / 2f;
                float cy = bt + botH / 2f;
                for (int k = -2; k <= 2; k++) {
                    c.drawCircle(cx + k * 12f * d, cy, 1.8f * d * Math.min(1f, botH / barH), fill);
                }
                fill.setAlpha(255);
            }
        }
        // island (auto-hide)
        if (island > 0.01f && state.hideFully) { // 1.3.8: only the handle at the edge
            float hy = top + (bottom - top) * 0.68f;
            r.set(right - 4f * d, hy - 9f * d, right, hy + 9f * d);
            fill.setColor(accent);
            fill.setAlpha(Math.round(255 * island));
            c.drawRoundRect(r, 2f * d, 2f * d, fill);
            fill.setAlpha(255);
        } else if (island > 0.01f) {
            float iw = (right - left) * 0.5f;
            float ih = 9f * d;
            float cx = (left + right) / 2f;
            float iy = state.layout == 1 ? bottom - ih : top;
            r.set(cx - iw / 2f, iy, cx + iw / 2f, iy + ih);
            fill.setColor(barCol);
            fill.setAlpha(Math.round(255 * island));
            c.drawRoundRect(r, ih / 2f, ih / 2f, fill);
            fill.setColor(accent);
            fill.setAlpha(Math.round(255 * island));
            c.drawCircle(r.left + ih / 2f + 1f * d, r.centerY(), 2f * d, fill);
            fill.setColor(barInk);
            fill.setAlpha(Math.round(150 * island));
            r.set(r.left + ih + 3f * d, r.centerY() - 1.2f * d, r.right - 6f * d, r.centerY() + 1.2f * d);
            c.drawRoundRect(r, d, d, fill);
            fill.setAlpha(255);
        }

        // dragging the bar: two drop zones, the nearer one lit, and the bar under the finger
        if (dragY >= 0f) {
            boolean nearTop = dragY < h / 2f;
            float zh = barH + 6f * d;
            zone.setColor(nearTop ? accent : soft);
            r.set(left - 2f * d, top - 3f * d, right + 2f * d, top - 3f * d + zh);
            c.drawRoundRect(r, zh / 2f, zh / 2f, zone);
            zone.setColor(nearTop ? soft : accent);
            r.set(left - 2f * d, bottom + 3f * d - zh, right + 2f * d, bottom + 3f * d);
            c.drawRoundRect(r, zh / 2f, zh / 2f, zone);
            float gy = Math.max(top, Math.min(bottom - barH, dragY - barH / 2f));
            drawAddressBar(c, left, gy, right, gy + barH, barCol, barInk, soft, 1f);
        }

        // light sweep across the screen after a change
        if (gleam >= 0f && sweepShader != null) {
            sweepMatrix.setTranslate(-w * 0.4f + gleam * w * 1.8f, 0f);
            sweepShader.setLocalMatrix(sweepMatrix);
            r.set(pad, pad, w - pad, h - pad);
            c.drawRoundRect(r, rad, rad, sweep);
        }
    }

    private void drawAddressBar(Canvas c, float l, float t, float rr, float b, int barCol, int barInk, int soft, float alpha) {
        int a = Math.round(255 * Math.max(0f, Math.min(1f, alpha)));
        float h = b - t;
        r.set(l, t, rr, b);
        fill.setColor(barCol);
        fill.setAlpha(a);
        c.drawRoundRect(r, h / 2f, h / 2f, fill);
        float cy = (t + b) / 2f;
        float x = l + 6f * d;
        if (back > 0.01f) {
            // back chevron as a small "<"
            fill.setColor(barInk);
            fill.setAlpha(Math.round(a * back));
            float s = 2.6f * d * Math.min(1f, h / (15f * d));
            c.drawCircle(x + s, cy, s * 0.55f, fill);
            x += (2 * s + 4f * d) * back;
        }
        // site dot + host line
        fill.setColor(accent);
        fill.setAlpha(a);
        c.drawCircle(x + 2.5f * d, cy, 2.5f * d * Math.min(1f, h / (15f * d)), fill);
        fill.setColor(barInk);
        fill.setAlpha(Math.round(a * 0.6f));
        r.set(x + 8f * d, cy - 1.3f * d, rr - 22f * d, cy + 1.3f * d);
        if (r.right > r.left) {
            c.drawRoundRect(r, d, d, fill);
        }
        // tab count square + menu dots
        fill.setAlpha(Math.round(a * 0.8f));
        float sq = 4.5f * d * Math.min(1f, h / (15f * d));
        r.set(rr - 16f * d - sq, cy - sq, rr - 16f * d + sq, cy + sq);
        fill.setStyle(Paint.Style.STROKE);
        fill.setStrokeWidth(1.2f * d);
        c.drawRoundRect(r, 1.5f * d, 1.5f * d, fill);
        fill.setStyle(Paint.Style.FILL);
        c.drawCircle(rr - 6f * d, cy, 1.2f * d, fill);
        fill.setAlpha(255);
    }
}
