package com.velo.browser;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.Shader;
import android.os.SystemClock;
import android.view.View;

import java.util.Random;

/**
 * Settings special effects.
 * <ul>
 *   <li>{@link Aurora}: the screen's living backdrop. Three soft lights drift slowly; the main one
 *   pools behind the open drawer and takes its colour, so every group lights the room in its hue.</li>
 *   <li>{@link Sparks}: a touch-through overlay. Turning a setting on fires sparks and a shock ring
 *   from the switch; turning it off draws the light back in; opening a drawer bursts from its icon.</li>
 * </ul>
 * Both are still when motion is off, stop off screen and allocate nothing per frame.
 */
final class SettingsFx {

    private SettingsFx() {
    }

    // ================================================================== aurora

    static final class Aurora extends View {
        private static final int N = 3;
        private final Paint[] paints = new Paint[N];
        private final int[] cur = new int[N];
        private final int[] from = new int[N];
        private final int[] to = new int[N];
        private final float[] hsv = new float[3];
        private final boolean dark;
        private final boolean liquid;
        private float radius;
        private float focusY = -1f;
        private float focusFrom;
        private float focusTo = -1f;
        private float scrollShift;
        private ValueAnimator tint;
        private ValueAnimator glide;
        private static final long IDLE_REST_MS = 20_000L;
        private final long start = SystemClock.uptimeMillis();
        private long activeUntil = SystemClock.uptimeMillis() + IDLE_REST_MS;
        private boolean live;

        private void wake() {
            activeUntil = SystemClock.uptimeMillis() + IDLE_REST_MS;
            if (live) {
                invalidate();
            }
        }

        Aurora(Context ctx, int hue, boolean dark) {
            super(ctx);
            liquid = VeloGlass.on(ctx);
            this.dark = dark;
            for (int i = 0; i < N; i++) {
                paints[i] = new Paint(Paint.ANTI_ALIAS_FLAG);
            }
            palette(hue, cur);
            setWillNotDraw(false);
        }

        /** Main light = the hue, the two others lean ±38° around the colour wheel. */
        private void palette(int hue, int[] out) {
            Color.colorToHSV(hue, hsv);
            float h = hsv[0];
            out[0] = hue;
            hsv[0] = (h + 38f) % 360f;
            out[1] = Color.HSVToColor(hsv);
            hsv[0] = (h + 322f) % 360f;
            out[2] = Color.HSVToColor(hsv);
        }

        private void rebuild() {
            if (radius <= 0f) {
                return;
            }
            int a = liquid ? (dark ? 0x40 : 0x2A) : dark ? 0x66 : 0x3A; // fainter on the picture, between the pieces of glass
            for (int i = 0; i < N; i++) {
                int c = cur[i] & 0x00FFFFFF;
                float r = radius * (i == 0 ? 1f : 0.82f);
                paints[i].setShader(new RadialGradient(0f, 0f, r,
                        new int[]{c | (a << 24), c | ((a / 3) << 24), c},
                        new float[]{0f, 0.55f, 1f}, Shader.TileMode.CLAMP));
            }
        }

        @Override
        protected void onSizeChanged(int w, int h, int ow, int oh) {
            radius = Math.max(w, h) * 0.52f;
            if (focusY < 0f) {
                focusY = h * 0.18f;
                focusTo = focusY;
            }
            rebuild();
        }

        /** The room takes this colour (the open drawer's hue, or the accent when all are folded). */
        void tintTo(int hue) {
            activeUntil = SystemClock.uptimeMillis() + IDLE_REST_MS;
            palette(hue, to);
            if (tint != null) {
                tint.cancel();
            }
            System.arraycopy(cur, 0, from, 0, N);
            long d = VeloMotion.duration(getContext(), 620, false);
            if (d <= 0) {
                System.arraycopy(to, 0, cur, 0, N);
                rebuild();
                invalidate();
                return;
            }
            ValueAnimator a = ValueAnimator.ofFloat(0f, 1f);
            a.setDuration(d);
            a.setInterpolator(VeloMotion.DECELERATE);
            a.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
                @Override
                public void onAnimationUpdate(ValueAnimator va) {
                    float f = (Float) va.getAnimatedValue();
                    for (int i = 0; i < N; i++) {
                        cur[i] = PageTint.blend(from[i], to[i], f);
                    }
                    rebuild();
                    invalidate();
                }
            });
            tint = a;
            a.start();
        }

        /** The main light glides to sit behind this y (in this view). */
        void focusOn(float y) {
            activeUntil = SystemClock.uptimeMillis() + IDLE_REST_MS;
            if (Math.abs(y - focusTo) < 1f) {
                return;
            }
            focusTo = y;
            if (glide != null) {
                glide.cancel();
            }
            focusFrom = focusY;
            long d = VeloMotion.duration(getContext(), 760, false);
            if (d <= 0 || focusY < 0f) {
                focusY = y;
                invalidate();
                return;
            }
            ValueAnimator a = ValueAnimator.ofFloat(0f, 1f);
            a.setDuration(d);
            a.setInterpolator(VeloMotion.EMPHASIZED);
            a.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
                @Override
                public void onAnimationUpdate(ValueAnimator va) {
                    focusY = focusFrom + (focusTo - focusFrom) * (Float) va.getAnimatedValue();
                    invalidate();
                }
            });
            glide = a;
            a.start();
        }

        /** Follows a moving target (scrolling): jumps there, or retargets a glide in flight. */
        void track(float y) {
            activeUntil = SystemClock.uptimeMillis() + IDLE_REST_MS;
            focusTo = y;
            if (glide == null || !glide.isRunning()) {
                focusY = y;
                invalidate();
            }
        }

        /** Scrolling moves the side lights a little slower than the page (depth). */
        void setScroll(int y) {
            scrollShift = -y * 0.18f;
            wake();
        }

        @Override
        protected void onAttachedToWindow() {
            super.onAttachedToWindow();
            live = true;
            wake();
        }

        @Override
        protected void onDetachedFromWindow() {
            live = false;
            if (tint != null) {
                tint.cancel();
            }
            if (glide != null) {
                glide.cancel();
            }
            super.onDetachedFromWindow();
        }

        @Override
        protected void onWindowVisibilityChanged(int v) {
            super.onWindowVisibilityChanged(v);
            live = v == VISIBLE;
            if (live) {
                wake();
            }
        }

        @Override
        protected void onDraw(Canvas c) {
            int w = getWidth();
            int h = getHeight();
            if (w == 0 || radius <= 0f) {
                return;
            }
            long now = SystemClock.uptimeMillis();
            boolean moving = live && now < activeUntil && VeloMotion.enabled(getContext());
            float t = VeloMotion.enabled(getContext()) ? (Math.min(now, activeUntil) - start) / 1000f : 0f;
            for (int i = N - 1; i >= 0; i--) {
                float cx = SettingsSpec.auroraX(t, i) * w;
                float cy = i == 0
                        ? focusY + (float) Math.sin(t * 0.37f) * h * 0.03f
                        : SettingsSpec.auroraY(t, i) * h + scrollShift % (h * 0.4f);
                c.save();
                c.translate(cx, cy);
                float s = 1f + 0.08f * (float) Math.sin(t * 0.21f + i * 2.1f);
                c.scale(s, s);
                c.drawCircle(0f, 0f, radius * (i == 0 ? 1f : 0.82f), paints[i]);
                c.restore();
            }
            if (moving) {
                postInvalidateDelayed(33); // slow drift: 30 fps is plenty
            }
        }
    }

    // ================================================================== sparks

    static final class Sparks extends View {
        private static final int MAX = 140;
        private static final int RINGS = 6;
        private final float[] x = new float[MAX];
        private final float[] y = new float[MAX];
        private final float[] vx = new float[MAX];
        private final float[] vy = new float[MAX];
        private final float[] age = new float[MAX];
        private final float[] life = new float[MAX];
        private final float[] size = new float[MAX];
        private final float[] grav = new float[MAX];
        private final int[] color = new int[MAX];
        private final boolean[] star = new boolean[MAX];
        private int count;
        private final float[] rx = new float[RINGS];
        private final float[] ry = new float[RINGS];
        private final float[] rAge = new float[RINGS];
        private final float[] rMax = new float[RINGS];
        private final int[] rColor = new int[RINGS];
        private final boolean[] rIn = new boolean[RINGS];
        private final Paint spark = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint ring = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final int[] at = new int[2];
        private final int[] me = new int[2];
        private final Random rnd = new Random();
        private final float density;
        private final boolean dark;
        private long last;

        Sparks(Context ctx, boolean dark) {
            super(ctx);
            this.dark = dark;
            density = ctx.getResources().getDisplayMetrics().density;
            spark.setStrokeCap(Paint.Cap.ROUND);
            spark.setStyle(Paint.Style.STROKE);
            ring.setStyle(Paint.Style.STROKE);
            setClickable(false);
            setFocusable(false);
            setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        }

        private boolean centreOf(View v) {
            if (v == null || !v.isAttachedToWindow() || !isAttachedToWindow()) {
                return false;
            }
            v.getLocationInWindow(at);
            getLocationInWindow(me);
            at[0] = at[0] - me[0] + v.getWidth() / 2;
            at[1] = at[1] - me[1] + v.getHeight() / 2;
            return true;
        }

        /** Something switched on at {@code from}: sparks fly out, a ring rolls away. */
        void ignite(View from, int hue, int n) {
            if (!VeloMotion.enabled(getContext()) || !centreOf(from)) {
                return;
            }
            float cx = at[0];
            float cy = at[1];
            int tone = SettingsKit.Drawer.hueTone(hue, dark);
            int bright = PageTint.blend(hue, dark ? 0xFFFFFFFF : 0xFFFFE9A8, 0.45f);
            boolean full = VeloMotion.spatial(getContext());
            int k = full ? n : n / 2;
            for (int i = 0; i < k; i++) {
                double ang = (Math.PI * 2 * i) / k + rnd.nextFloat() * 0.5;
                float sp = (160f + rnd.nextFloat() * 380f) * density;
                add(cx, cy, (float) Math.cos(ang) * sp, (float) Math.sin(ang) * sp - 60f * density,
                        0.45f + rnd.nextFloat() * 0.40f, (1.6f + rnd.nextFloat() * 2.2f) * density,
                        520f * density, i % 3 == 0 ? bright : tone, i % 4 == 0);
            }
            addRing(cx, cy, (full ? 70f : 44f) * density, tone, false);
            if (full) {
                addRing(cx, cy, 40f * density, bright, false);
            }
            kick();
        }

        /** Something switched off: the light is drawn back into the switch and goes out. */
        void douse(View from, int hue) {
            if (!VeloMotion.enabled(getContext()) || !centreOf(from)) {
                return;
            }
            float cx = at[0];
            float cy = at[1];
            int tone = PageTint.blend(SettingsKit.Drawer.hueTone(hue, dark), dark ? 0xFF8A8F99 : 0xFF9AA0AA, 0.45f);
            int k = 14;
            float r0 = 34f * density;
            for (int i = 0; i < k; i++) {
                double ang = (Math.PI * 2 * i) / k;
                float l = 0.34f + rnd.nextFloat() * 0.10f;
                float px = cx + (float) Math.cos(ang) * r0;
                float py = cy + (float) Math.sin(ang) * r0;
                add(px, py, (cx - px) / l, (cy - py) / l, l, 1.6f * density, 0f, tone, false);
            }
            addRing(cx, cy, 36f * density, tone, true);
            kick();
        }

        private void add(float px, float py, float pvx, float pvy, float l, float sz, float g, int c, boolean st) {
            int i = count < MAX ? count++ : rnd.nextInt(MAX);
            x[i] = px;
            y[i] = py;
            vx[i] = pvx;
            vy[i] = pvy;
            age[i] = 0f;
            life[i] = l;
            size[i] = sz;
            grav[i] = g;
            color[i] = c;
            star[i] = st;
        }

        private void addRing(float cx, float cy, float max, int c, boolean in) {
            int slot = 0;
            float oldest = -1f;
            for (int i = 0; i < RINGS; i++) {
                if (rMax[i] <= 0f) {
                    slot = i;
                    break;
                }
                if (rAge[i] > oldest) {
                    oldest = rAge[i];
                    slot = i;
                }
            }
            rx[slot] = cx;
            ry[slot] = cy;
            rAge[slot] = 0f;
            rMax[slot] = max;
            rColor[slot] = c;
            rIn[slot] = in;
        }

        private void kick() {
            last = 0L;
            postInvalidateOnAnimation();
        }

        @Override
        protected void onDetachedFromWindow() {
            count = 0;
            for (int i = 0; i < RINGS; i++) {
                rMax[i] = 0f;
            }
            super.onDetachedFromWindow();
        }

        @Override
        protected void onDraw(Canvas c) {
            long now = SystemClock.uptimeMillis();
            float dt = last == 0L ? 0.016f : Math.min(0.05f, (now - last) / 1000f);
            last = now;
            boolean any = false;
            for (int i = 0; i < RINGS; i++) {
                if (rMax[i] <= 0f) {
                    continue;
                }
                rAge[i] += dt;
                float f = rAge[i] / SettingsSpec.RING_S;
                if (f >= 1f) {
                    rMax[i] = 0f;
                    continue;
                }
                any = true;
                float r = SettingsSpec.ringRadius(f, rMax[i], rIn[i]);
                ring.setColor(rColor[i]);
                ring.setAlpha(Math.round(220 * (1f - f)));
                ring.setStrokeWidth(Math.max(1f, (1f - f) * 3.5f * density));
                c.drawCircle(rx[i], ry[i], r, ring);
            }
            int n = 0;
            for (int i = 0; i < count; i++) {
                age[i] += dt;
                if (age[i] >= life[i]) {
                    continue;
                }
                // keep alive particles packed at the front
                if (n != i) {
                    x[n] = x[i];
                    y[n] = y[i];
                    vx[n] = vx[i];
                    vy[n] = vy[i];
                    age[n] = age[i];
                    life[n] = life[i];
                    size[n] = size[i];
                    grav[n] = grav[i];
                    color[n] = color[i];
                    star[n] = star[i];
                }
                float drag = grav[n] > 0f ? (1f - 2.6f * dt) : 1f;
                vx[n] *= drag;
                vy[n] = vy[n] * drag + grav[n] * dt;
                x[n] += vx[n] * dt;
                y[n] += vy[n] * dt;
                float a = SettingsSpec.sparkAlpha(age[n] / life[n]);
                spark.setColor(color[n]);
                spark.setAlpha(Math.round(255 * a));
                float sw = size[n] * (0.4f + 0.6f * a);
                spark.setStrokeWidth(sw);
                if (star[n]) {
                    float arm = sw * 2.6f;
                    c.drawLine(x[n] - arm, y[n], x[n] + arm, y[n], spark);
                    c.drawLine(x[n], y[n] - arm, x[n], y[n] + arm, spark);
                } else {
                    c.drawLine(x[n], y[n], x[n] - vx[n] * 0.028f, y[n] - vy[n] * 0.028f, spark);
                }
                n++;
            }
            count = n;
            if (any || count > 0) {
                postInvalidateOnAnimation();
            } else {
                last = 0L;
            }
        }
    }
}
