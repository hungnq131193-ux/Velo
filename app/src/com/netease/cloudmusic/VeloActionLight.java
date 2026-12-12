package com.netease.cloudmusic;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.RadialGradient;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.SweepGradient;
import android.graphics.drawable.Drawable;
import android.os.SystemClock;
import android.view.View;

/**
 * Action light (1.1.3): small self-drawn light layers that answer a touch, a swipe, a key press or a page
 * load, then go dark again.
 *
 * <p>Rules shared by every layer: paints, paths and shaders are built when the size or colour changes,
 * never per frame (frames only move a shader's local matrix or the canvas); a layer asks for the next frame
 * (invalidateSelf) only while its light is still fading, so an idle screen costs nothing; when the view is
 * detached the drawable loses its callback and the loop ends by itself. Timing math lives in
 * {@link VeloMotionSpec} so it is unit-tested.</p>
 */
final class VeloActionLight {

    private VeloActionLight() {
    }

    /** Light effects run only with the setting on and full system/app motion. */
    static boolean enabled(Context ctx) {
        return ctx != null && VeloMotionSpec.photonAllowed(VeloMotion.mode(ctx), VeloConfig.isPhotonFx(ctx));
    }

    static long now() {
        return SystemClock.uptimeMillis();
    }

    static int withAlpha(int color, int alpha) {
        return (color & 0x00FFFFFF) | (Math.max(0, Math.min(255, alpha)) << 24);
    }

    /** Adds a light layer above {@code host}'s content (ViewOverlay: no layout change, no touch handling). */
    static <T extends Drawable> T attach(View host, T layer) {
        if (host != null && layer != null) {
            layer.setBounds(0, 0, Math.max(1, host.getWidth()), Math.max(1, host.getHeight()));
            host.getOverlay().add(layer);
        }
        return layer;
    }

    /** Keeps an overlay layer the size of its host (call before firing; cheap when unchanged). */
    static void fit(View host, Drawable layer) {
        if (host == null || layer == null) {
            return;
        }
        Rect b = layer.getBounds();
        if (b.width() != host.getWidth() || b.height() != host.getHeight()) {
            layer.setBounds(0, 0, Math.max(1, host.getWidth()), Math.max(1, host.getHeight()));
        }
    }

    private abstract static class Layer extends Drawable {
        protected int layerAlpha = 255;

        @Override
        public void setAlpha(int alpha) {
            if (alpha != layerAlpha) {
                layerAlpha = alpha;
                invalidateSelf();
            }
        }

        @Override
        public void setColorFilter(ColorFilter cf) {
        }

        @Override
        public int getOpacity() {
            return PixelFormat.TRANSLUCENT;
        }
    }

    // ------------------------------------------------------------------ orbit border

    /**
     * Rounded glass rim (1 px, bright at the top, gone at the bottom) with an optional light that runs around
     * the edge: {@link #surge()} = one fast lap; {@link #pulse()} = keeps circling while keys are pressed and
     * fades {@link VeloMotionSpec#PULSE_IDLE_MS} after the last one; {@link #flash()} = the whole rim lights
     * once (toggle confirmation). Set it as a view's foreground.
     */
    static final class OrbitBorder extends Layer {
        private final float density;
        private final float radiusPx;
        private final boolean dark;
        private final Paint rim = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint sweep = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint bloom = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint flashPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF rect = new RectF();
        private final Matrix matrix = new Matrix();
        private int color;
        private boolean rimVisible;
        private boolean fx = true;
        private float steady = 0f;
        private long surgeAt = -1L;
        private long keyAt = -1L;
        private long pulseEpoch = 0L;
        private long flashAt = -1L;
        private Shader sweepShader;

        OrbitBorder(Context ctx, float radiusDp, int color, boolean dark, boolean rimVisible) {
            this.density = ctx.getResources().getDisplayMetrics().density;
            this.radiusPx = radiusDp * density;
            this.dark = dark;
            this.color = color;
            this.rimVisible = rimVisible;
            rim.setStyle(Paint.Style.STROKE);
            rim.setStrokeWidth(Math.max(1f, density * 0.75f));
            sweep.setStyle(Paint.Style.STROKE);
            sweep.setStrokeWidth(1.6f * density);
            sweep.setStrokeCap(Paint.Cap.ROUND);
            bloom.setStyle(Paint.Style.STROKE);
            bloom.setStrokeWidth(4.5f * density);
            flashPaint.setStyle(Paint.Style.STROKE);
            flashPaint.setStrokeWidth(2f * density);
            fx = enabled(ctx);
        }

        void setColor(int c) {
            if (c != color) {
                color = c;
                buildShaders();
                invalidateSelf();
            }
        }

        int getColor() {
            return color;
        }

        void setFx(boolean on) {
            fx = on;
            invalidateSelf();
        }

        /** A resting glow of the moving light (selected tab card): 0 = none, 1 = full. */
        void setSteady(float level) {
            level = Math.max(0f, Math.min(1f, level));
            if (level != steady) {
                steady = level;
                invalidateSelf();
            }
        }

        void surge() {
            if (fx) {
                surgeAt = now();
                invalidateSelf();
            }
        }

        void pulse() {
            if (!fx) {
                return;
            }
            long n = now();
            if (keyAt < 0) {
                pulseEpoch = n;
            }
            keyAt = n;
            invalidateSelf();
        }

        void flash() {
            if (fx) {
                flashAt = now();
                invalidateSelf();
            }
        }

        boolean isLit() {
            return surgeAt >= 0 || keyAt >= 0 || flashAt >= 0;
        }

        @Override
        protected void onBoundsChange(Rect b) {
            super.onBoundsChange(b);
            buildShaders();
        }

        private void buildShaders() {
            Rect b = getBounds();
            if (b.width() <= 0 || b.height() <= 0) {
                return;
            }
            float inset = Math.max(rim.getStrokeWidth(), sweep.getStrokeWidth()) / 2f;
            rect.set(b.left + inset, b.top + inset, b.right - inset, b.bottom - inset);
            int top = dark ? 0x4DFFFFFF : 0x80FFFFFF;
            rim.setShader(new LinearGradient(0f, b.top, 0f, b.top + Math.max(1f, b.height() * 0.9f),
                    new int[]{top, withAlpha(0xFFFFFF, dark ? 0x14 : 0x22), 0x00FFFFFF},
                    new float[]{0f, 0.45f, 1f}, Shader.TileMode.CLAMP));
            int head = dark ? 0xFFFFFFFF : color;
            sweepShader = new SweepGradient(b.exactCenterX(), b.exactCenterY(),
                    new int[]{withAlpha(color, 0), withAlpha(color, 0), withAlpha(color, 0x70), color, head,
                            withAlpha(color, 0)},
                    new float[]{0f, 0.62f, 0.84f, 0.95f, 0.985f, 1f});
            sweep.setShader(sweepShader);
            bloom.setShader(sweepShader);
            flashPaint.setColor(color);
        }

        @Override
        public void draw(Canvas canvas) {
            if (rect.isEmpty()) {
                return;
            }
            if (rimVisible) {
                rim.setAlpha(layerAlpha);
                canvas.drawRoundRect(rect, radiusPx, radiusPx, rim);
            }
            if (!fx || sweepShader == null) {
                return;
            }
            long n = now();
            float level = 0f;
            float angle = -90f;
            boolean animating = false;
            if (surgeAt >= 0) {
                long t = n - surgeAt;
                long total = VeloMotionSpec.ORBIT_SWEEP_MS + VeloMotionSpec.PHOTON_DECAY_MS;
                if (t > total) {
                    surgeAt = -1L;
                } else {
                    angle = VeloMotionSpec.orbitAngle(t, VeloMotionSpec.ORBIT_SWEEP_MS);
                    if (t < VeloMotionSpec.PHOTON_ATTACK_MS) {
                        level = t / (float) VeloMotionSpec.PHOTON_ATTACK_MS;
                    } else if (t <= VeloMotionSpec.ORBIT_SWEEP_MS) {
                        level = 1f;
                    } else {
                        float d = (t - VeloMotionSpec.ORBIT_SWEEP_MS) / (float) VeloMotionSpec.PHOTON_DECAY_MS;
                        level = (1f - d) * (1f - d);
                    }
                    animating = true;
                }
            }
            if (keyAt >= 0) {
                float pl = VeloMotionSpec.pulseLevel(n - keyAt, VeloMotionSpec.PULSE_IDLE_MS,
                        VeloMotionSpec.PHOTON_DECAY_MS);
                if (pl <= 0f) {
                    keyAt = -1L;
                } else {
                    animating = true;
                    if (pl * 0.8f > level) {
                        level = pl * 0.8f;
                        angle = -90f + (n - pulseEpoch) * VeloMotionSpec.PULSE_DEG_PER_MS;
                    }
                }
            }
            if (steady > 0f && steady * 0.55f > level) {
                level = steady * 0.55f;
                angle = -90f + (n % 6000L) * 0.06f;
                animating = true;
            }
            if (level > 0.004f) {
                // the gradient's bright end sits at 0 deg (3 o'clock); turn it to the head angle
                matrix.setRotate(angle, getBounds().exactCenterX(), getBounds().exactCenterY());
                sweepShader.setLocalMatrix(matrix);
                bloom.setAlpha(Math.round(layerAlpha * 0.35f * level));
                canvas.drawRoundRect(rect, radiusPx, radiusPx, bloom);
                sweep.setAlpha(Math.round(layerAlpha * level));
                canvas.drawRoundRect(rect, radiusPx, radiusPx, sweep);
            }
            if (flashAt >= 0) {
                long t = n - flashAt;
                float f = VeloMotionSpec.attackDecay(t, 60L, VeloMotionSpec.TOGGLE_PULSE_MS - 60L);
                if (t > VeloMotionSpec.TOGGLE_PULSE_MS) {
                    flashAt = -1L;
                } else {
                    animating = true;
                    flashPaint.setAlpha(Math.round(layerAlpha * 0.9f * f));
                    canvas.drawRoundRect(rect, radiusPx, radiusPx, flashPaint);
                }
            }
            if (animating) {
                invalidateSelf();
            }
        }
    }

    /** Glass rim only (no moving light): sheets, cards. */
    static OrbitBorder rim(Context ctx, float radiusDp, boolean dark) {
        OrbitBorder o = new OrbitBorder(ctx, radiusDp, VeloTheme.accent(ctx, false), dark, true);
        o.setFx(false);
        return o;
    }

    // ------------------------------------------------------------------ shockwave

    /** Thin rings of light that open from a point (refresh released, shield toggled, video lock). */
    static final class Shockwave extends Layer {
        private static final int MAX = 4;
        private final float density;
        private final Paint ring = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint core = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final float[] x = new float[MAX];
        private final float[] y = new float[MAX];
        private final float[] maxR = new float[MAX];
        private final long[] start = new long[MAX];
        private final int[] color = new int[MAX];
        private final boolean[] live = new boolean[MAX];
        private final boolean[] withCore = new boolean[MAX];

        Shockwave(Context ctx) {
            density = ctx.getResources().getDisplayMetrics().density;
            ring.setStyle(Paint.Style.STROKE);
            core.setShader(new RadialGradient(0f, 0f, 1f, new int[]{0xCCFFFFFF, 0x40FFFFFF, 0x00FFFFFF},
                    new float[]{0f, 0.4f, 1f}, Shader.TileMode.CLAMP));
        }

        void fire(float cx, float cy, int c, float radius) {
            fire(cx, cy, c, radius, 0L, true);
        }

        /** {@code delayMs} lets callers stack two rings (an echo) without a timer. */
        void fire(float cx, float cy, int c, float radius, long delayMs, boolean flashCore) {
            int slot = 0;
            long oldest = Long.MAX_VALUE;
            for (int i = 0; i < MAX; i++) {
                if (!live[i]) {
                    slot = i;
                    break;
                }
                if (start[i] < oldest) {
                    oldest = start[i];
                    slot = i;
                }
            }
            x[slot] = cx;
            y[slot] = cy;
            maxR[slot] = radius;
            color[slot] = c;
            start[slot] = now() + delayMs;
            live[slot] = true;
            withCore[slot] = flashCore;
            invalidateSelf();
        }

        @Override
        public void draw(Canvas canvas) {
            long n = now();
            boolean any = false;
            int save = canvas.save();
            canvas.clipRect(getBounds());
            for (int i = 0; i < MAX; i++) {
                if (!live[i]) {
                    continue;
                }
                long t = n - start[i];
                if (t < 0) {
                    any = true;
                    continue;
                }
                float a = VeloMotionSpec.shockAlpha(t, VeloMotionSpec.SHOCKWAVE_MS);
                if (a <= 0f) {
                    live[i] = false;
                    continue;
                }
                any = true;
                float r = Math.max(1f, VeloMotionSpec.shockRadius(t, VeloMotionSpec.SHOCKWAVE_MS, maxR[i]));
                ring.setColor(color[i]);
                ring.setStrokeWidth(density * (0.8f + 2.4f * a));
                ring.setAlpha(Math.round(layerAlpha * 0.85f * a));
                canvas.drawCircle(x[i], y[i], r, ring);
                ring.setStrokeWidth(density);
                ring.setAlpha(Math.round(layerAlpha * 0.35f * a));
                canvas.drawCircle(x[i], y[i], r * 0.7f, ring);
                if (withCore[i] && t < 200L) {
                    float ca = 1f - t / 200f;
                    float cr = 10f * density + r * 0.35f;
                    int cs = canvas.save();
                    canvas.translate(x[i], y[i]);
                    canvas.scale(cr, cr);
                    core.setAlpha(Math.round(layerAlpha * ca));
                    canvas.drawCircle(0f, 0f, 1f, core);
                    canvas.restoreToCount(cs);
                }
            }
            canvas.restoreToCount(save);
            if (any) {
                invalidateSelf();
            }
        }
    }

    // ------------------------------------------------------------------ edge glow (swipe ribbon)

    /**
     * Soft arc of light on the left or right edge of a host plus a streak along the bar edge, driven by a
     * gesture: {@link #drag} while the finger moves, {@link #burst} when the action fires, {@link #release}
     * when it is cancelled.
     */
    static final class EdgeGlow extends Layer {
        private final float density;
        private final Paint glow = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint line = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint streak = new Paint(Paint.ANTI_ALIAS_FLAG);
        private int color = 0;
        private int side = 1;
        private float level = 0f;
        private float barEdgeY = 0f;
        private long fadeAt = -1L;
        private float fadeFrom = 0f;
        private long fadeMs = VeloMotionSpec.EDGE_FADE_MS;

        EdgeGlow(Context ctx) {
            density = ctx.getResources().getDisplayMetrics().density;
        }

        private void setColor(int c) {
            if (c == color) {
                return;
            }
            color = c;
            glow.setShader(new RadialGradient(0f, 0f, 1f,
                    new int[]{withAlpha(c, 0xB0), withAlpha(c, 0x40), withAlpha(c, 0)},
                    new float[]{0f, 0.45f, 1f}, Shader.TileMode.CLAMP));
            line.setShader(new LinearGradient(0f, -1f, 0f, 1f,
                    new int[]{withAlpha(c, 0), c, 0xFFFFFFFF, c, withAlpha(c, 0)},
                    new float[]{0f, 0.3f, 0.5f, 0.7f, 1f}, Shader.TileMode.CLAMP));
            streak.setShader(new LinearGradient(0f, 0f, 1f, 0f,
                    new int[]{0xFFFFFFFF, c, withAlpha(c, 0)}, new float[]{0f, 0.25f, 1f},
                    Shader.TileMode.CLAMP));
        }

        /** y of the bar edge the streak runs along (host coordinates). */
        void setBarEdge(float y) {
            barEdgeY = y;
        }

        void drag(int edgeSide, float intensity, int c) {
            setColor(c);
            side = edgeSide >= 0 ? 1 : -1;
            level = Math.max(0f, Math.min(1.3f, intensity));
            fadeAt = -1L;
            invalidateSelf();
        }

        void burst(int edgeSide, int c) {
            setColor(c);
            side = edgeSide >= 0 ? 1 : -1;
            fadeFrom = 1.3f;
            fadeMs = VeloMotionSpec.EDGE_FADE_MS + 140L;
            fadeAt = now();
            invalidateSelf();
        }

        void release() {
            if (level <= 0f && fadeAt < 0) {
                return;
            }
            fadeFrom = currentLevel(now());
            fadeMs = VeloMotionSpec.EDGE_FADE_MS;
            fadeAt = now();
            invalidateSelf();
        }

        private float currentLevel(long n) {
            if (fadeAt < 0) {
                return level;
            }
            float p = (n - fadeAt) / (float) fadeMs;
            if (p >= 1f) {
                return 0f;
            }
            return fadeFrom * (1f - p) * (1f - p);
        }

        @Override
        public void draw(Canvas canvas) {
            long n = now();
            float lv = currentLevel(n);
            if (fadeAt >= 0 && lv <= 0f) {
                fadeAt = -1L;
                level = 0f;
                return;
            }
            if (lv <= 0.005f || color == 0) {
                return;
            }
            Rect b = getBounds();
            float w = b.width();
            float h = b.height();
            float ex = side > 0 ? b.right : b.left;
            float cy = b.top + h * 0.5f;
            int save = canvas.save();
            canvas.clipRect(b);
            // edge arc
            int s1 = canvas.save();
            canvas.translate(ex, cy);
            canvas.scale(w * (0.10f + 0.10f * Math.min(1f, lv)), h * (0.30f + 0.18f * Math.min(1f, lv)));
            glow.setAlpha(Math.round(layerAlpha * Math.min(1f, lv)));
            canvas.drawCircle(0f, 0f, 1f, glow);
            canvas.restoreToCount(s1);
            // bright hairline on the edge
            int s2 = canvas.save();
            float lw = 2.5f * density;
            canvas.translate(side > 0 ? ex - lw : ex, cy);
            canvas.scale(lw, h * 0.42f * Math.min(1f, lv));
            line.setAlpha(Math.round(layerAlpha * Math.min(1f, lv)));
            canvas.drawRect(0f, -1f, 1f, 1f, line);
            canvas.restoreToCount(s2);
            // streak along the bar edge, from the lit side inward
            int s3 = canvas.save();
            float len = w * 0.55f * Math.min(1f, lv);
            float sh = 2f * density;
            float sy = Math.max(b.top, Math.min(b.bottom - sh, barEdgeY));
            canvas.translate(ex, sy);
            canvas.scale(side > 0 ? -len : len, sh);
            streak.setAlpha(Math.round(layerAlpha * 0.9f * Math.min(1f, lv)));
            canvas.drawRect(0f, 0f, 1f, 1f, streak);
            canvas.restoreToCount(s3);
            canvas.restoreToCount(save);
            if (fadeAt >= 0) {
                invalidateSelf();
            }
        }
    }

    // ------------------------------------------------------------------ level column (video gestures)

    /** A soft column on the left or right edge whose height follows a 0..1 level (brightness / volume). */
    static final class LevelColumn extends Layer {
        private final float density;
        private final Paint body = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint cap = new Paint(Paint.ANTI_ALIAS_FLAG);
        private int color = 0;
        private int side = -1;
        private float value = 0f;
        private float shown = 0f;
        private long fadeAt = -1L;

        LevelColumn(Context ctx) {
            density = ctx.getResources().getDisplayMetrics().density;
        }

        void show(int edgeSide, float level, int c) {
            if (c != color) {
                color = c;
                body.setShader(new LinearGradient(0f, 0f, 1f, 0f,
                        new int[]{withAlpha(c, 0xC0), withAlpha(c, 0x30), withAlpha(c, 0)},
                        new float[]{0f, 0.35f, 1f}, Shader.TileMode.CLAMP));
                cap.setShader(new LinearGradient(0f, 0f, 0f, 1f,
                        new int[]{withAlpha(c, 0), withAlpha(c, 0xFF)}, null, Shader.TileMode.CLAMP));
            }
            side = edgeSide >= 0 ? 1 : -1;
            value = Math.max(0f, Math.min(1f, level));
            shown = 1f;
            fadeAt = -1L;
            invalidateSelf();
        }

        void hide() {
            if (shown > 0f && fadeAt < 0) {
                fadeAt = now();
                invalidateSelf();
            }
        }

        @Override
        public void draw(Canvas canvas) {
            if (color == 0 || shown <= 0f) {
                return;
            }
            float a = 1f;
            if (fadeAt >= 0) {
                float p = (now() - fadeAt) / (float) (VeloMotionSpec.EDGE_FADE_MS + 140L);
                if (p >= 1f) {
                    shown = 0f;
                    fadeAt = -1L;
                    return;
                }
                a = 1f - p;
            }
            Rect b = getBounds();
            float h = b.height();
            float colW = 26f * density;
            float top = b.top + h * (1f - value);
            float ex = side > 0 ? b.right : b.left;
            int save = canvas.save();
            canvas.translate(ex, top);
            canvas.scale(side > 0 ? -colW : colW, Math.max(1f, b.bottom - top));
            body.setAlpha(Math.round(layerAlpha * a));
            canvas.drawRect(0f, 0f, 1f, 1f, body);
            canvas.restoreToCount(save);
            // a short bright cap marks the level
            int s2 = canvas.save();
            float capH = 18f * density;
            canvas.translate(side > 0 ? ex - 3f * density : ex, top - capH * 0.5f);
            canvas.scale(3f * density, capH);
            cap.setAlpha(Math.round(layerAlpha * a));
            canvas.drawRect(0f, 0f, 1f, 1f, cap);
            canvas.restoreToCount(s2);
            if (fadeAt >= 0) {
                invalidateSelf();
            }
        }
    }

    // ------------------------------------------------------------------ laser progress

    /**
     * Page-load bar: a fine beam with a white-hot head that leads the progress; at 100 % a short flash runs
     * out to both edges. Used as the progress layer (android.R.id.progress) of the bar's LayerDrawable, so
     * ProgressBar drives it through {@link #setLevel}.
     */
    static final class LaserProgress extends Layer {
        private final float density;
        private final Paint body = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint head = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint tip = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint flash = new Paint(Paint.ANTI_ALIAS_FLAG);
        private int lastLevel = 0;
        private long flashAt = -1L;

        LaserProgress(Context ctx, int color, boolean dark) {
            density = ctx.getResources().getDisplayMetrics().density;
            int glowTail = dark ? 0xFFB79CFF : 0xFF7B5CF0;
            body.setShader(new LinearGradient(0f, 0f, 1f, 0f,
                    new int[]{withAlpha(color, 0x30), withAlpha(color, 0xB0), color, glowTail}, new float[]{0f, 0.45f, 0.85f, 1f},
                    Shader.TileMode.CLAMP));
            head.setShader(new LinearGradient(0f, 0f, 1f, 0f,
                    new int[]{withAlpha(glowTail, 0), glowTail, 0xFFFFFFFF}, new float[]{0f, 0.6f, 1f},
                    Shader.TileMode.CLAMP));
            tip.setColor(0xFFFFFFFF);
            flash.setShader(new LinearGradient(0f, 0f, 1f, 0f,
                    new int[]{withAlpha(color, 0), 0xFFFFFFFF, withAlpha(color, 0)}, null, Shader.TileMode.CLAMP));
        }

        @Override
        protected boolean onLevelChange(int level) {
            if (level >= 10000 && lastLevel < 10000 && lastLevel > 0) {
                flashAt = now();
            } else if (level < lastLevel) {
                flashAt = -1L;
            }
            lastLevel = level;
            invalidateSelf();
            return true;
        }

        @Override
        public void draw(Canvas canvas) {
            Rect b = getBounds();
            float w = b.width();
            float h = b.height();
            if (w <= 0 || h <= 0) {
                return;
            }
            float hx = VeloMotionSpec.laserHead(getLevel(), w);
            if (hx > 0.5f) {
                int s = canvas.save();
                canvas.translate(b.left, b.top);
                canvas.scale(hx, h);
                body.setAlpha(layerAlpha);
                canvas.drawRect(0f, 0f, 1f, 1f, body);
                canvas.restoreToCount(s);
                float len = Math.min(hx, 44f * density);
                int s2 = canvas.save();
                canvas.translate(b.left + hx - len, b.top);
                canvas.scale(len, h);
                head.setAlpha(layerAlpha);
                canvas.drawRect(0f, 0f, 1f, 1f, head);
                canvas.restoreToCount(s2);
                tip.setAlpha(layerAlpha);
                canvas.drawCircle(b.left + hx - h * 0.5f, b.top + h * 0.5f, h * 0.75f, tip);
            }
            if (flashAt >= 0) {
                long t = now() - flashAt;
                if (t > VeloMotionSpec.LASER_FLASH_MS) {
                    flashAt = -1L;
                    return;
                }
                float p = t / (float) VeloMotionSpec.LASER_FLASH_MS;
                float half = w * 0.5f * (0.25f + 0.75f * (1f - (1f - p) * (1f - p)));
                int s3 = canvas.save();
                canvas.translate(b.left + w * 0.5f - half, b.top);
                canvas.scale(half * 2f, h);
                flash.setAlpha(Math.round(layerAlpha * (1f - p)));
                canvas.drawRect(0f, 0f, 1f, 1f, flash);
                canvas.restoreToCount(s3);
                invalidateSelf();
            }
        }
    }
}
