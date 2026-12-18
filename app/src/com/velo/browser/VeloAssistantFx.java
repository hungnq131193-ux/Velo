package com.velo.browser;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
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
 * 1.2.3 drawing pieces of the Velo assistant and the sound studio, in Velo's aurora colours (blue → violet →
 * teal, the same light as the address-bar orbit and the DSP studio).
 *
 * <p>Rules (as {@link VeloActionLight}): shaders, paths and rects are built when the size changes, frames
 * only move shader matrices; nothing is allocated in {@code onDraw}; a view asks for frames only while it is
 * shown and animating, and runs slower and calmer with reduced motion.
 */
final class VeloAssistantFx {

    static final int BLUE = 0xFF3D6BFF;
    static final int VIOLET = 0xFF8B5CFF;
    static final int TEAL = 0xFF19D3C5;
    static final int PINK = 0xFFFF6FB1;
    static final int SKY = 0xFF5CC8FF;

    /** Assistant orb colours / sound orb colours. */
    static final int[] PALETTE_ASSISTANT = {BLUE, VIOLET, TEAL, SKY};
    static final int[] PALETTE_SOUND = {VIOLET, TEAL, PINK, 0xFF7C5CFF};

    private VeloAssistantFx() {
    }

    static int withAlpha(int color, int alpha) {
        return (color & 0x00FFFFFF) | (Math.max(0, Math.min(255, alpha)) << 24);
    }

    /** Level from a recogniser RMS dB value (about -2 … 10) to 0 … 1. */
    static float levelFromRms(float rmsDb) {
        float l = (rmsDb + 2f) / 11f;
        return l < 0f ? 0f : (l > 1f ? 1f : l);
    }

    // ================================================================== EdgeGlow

    /**
     * Invocation light: when the assistant is called from the power / Home button, Velo's aurora runs out from
     * the bottom centre along both screen edges and meets at the top, then breathes around the screen with the
     * voice while listening, and fades when the answer comes. Paths are built per size; frames move the
     * gradient only (the full outline is static once revealed).
     */
    static final class EdgeGlow extends View {
        private final float density;
        private final boolean calm;
        private final Paint wide = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint mid = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint thin = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path outline = new Path();
        private final Path segA = new Path();
        private final Path segB = new Path();
        private final android.graphics.PathMeasure measure = new android.graphics.PathMeasure();
        private final Matrix m = new Matrix();
        private final RectF box = new RectF();
        private SweepGradient sweep;
        private float length;
        private float cornerRadius;
        private long revealStart = -1L;
        private long fadeStart = -1L;
        private float level;
        private float levelTarget;
        private boolean running;
        private float cx;
        private float cy;
        private final long t0 = SystemClock.uptimeMillis();
        static final long REVEAL_MS = 560L;
        static final long FADE_MS = 420L;

        EdgeGlow(Context ctx) {
            super(ctx);
            density = ctx.getResources().getDisplayMetrics().density;
            calm = !VeloMotion.enabled(ctx);
            Paint[] ps = {wide, mid, thin};
            for (Paint p : ps) {
                p.setStyle(Paint.Style.STROKE);
                p.setStrokeCap(Paint.Cap.ROUND);
                p.setStrokeJoin(Paint.Join.ROUND);
            }
            setClickable(false);
            setFocusable(false);
            setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
            setVisibility(INVISIBLE);
            cornerRadius = 30f * density;
        }

        /** Corner radius of the display (Android 12+ reports it), so the light follows the glass. */
        void setCornerRadius(float px) {
            if (px > 0f && Math.abs(px - cornerRadius) > 0.5f) {
                cornerRadius = px;
                rebuild(getWidth(), getHeight());
            }
        }

        void reveal() {
            fadeStart = -1L;
            revealStart = SystemClock.uptimeMillis();
            setAlpha(1f);
            setVisibility(VISIBLE);
            kick();
        }

        void fade() {
            if (getVisibility() != VISIBLE || fadeStart >= 0L) {
                return;
            }
            fadeStart = SystemClock.uptimeMillis();
            kick();
        }

        boolean isShown2() {
            return getVisibility() == VISIBLE && fadeStart < 0L;
        }

        void setLevel(float l) {
            levelTarget = l < 0f ? 0f : (l > 1f ? 1f : l);
            kick();
        }

        private void kick() {
            if (!running && getVisibility() == VISIBLE && isAttachedToWindow()) {
                running = true;
                postInvalidateOnAnimation();
            }
        }

        @Override
        protected void onAttachedToWindow() {
            super.onAttachedToWindow();
            kick();
        }

        @Override
        protected void onDetachedFromWindow() {
            running = false;
            super.onDetachedFromWindow();
        }

        @Override
        protected void onSizeChanged(int w, int h, int ow, int oh) {
            super.onSizeChanged(w, h, ow, oh);
            rebuild(w, h);
        }

        private void rebuild(int w, int h) {
            if (w <= 0 || h <= 0) {
                return;
            }
            float in = 1.5f * density;
            box.set(in, in, w - in, h - in);
            float r = Math.min(cornerRadius, Math.min(w, h) / 2f) - in;
            r = Math.max(0f, r);
            cx = w / 2f;
            cy = h / 2f;
            // start at the bottom centre, run clockwise (left side up, over the top, down the right side)
            outline.reset();
            outline.moveTo(cx, box.bottom);
            outline.lineTo(box.left + r, box.bottom);
            outline.quadTo(box.left, box.bottom, box.left, box.bottom - r);
            outline.lineTo(box.left, box.top + r);
            outline.quadTo(box.left, box.top, box.left + r, box.top);
            outline.lineTo(box.right - r, box.top);
            outline.quadTo(box.right, box.top, box.right, box.top + r);
            outline.lineTo(box.right, box.bottom - r);
            outline.quadTo(box.right, box.bottom, box.right - r, box.bottom);
            outline.close();
            measure.setPath(outline, false);
            length = measure.getLength();
            sweep = new SweepGradient(cx, cy, new int[]{BLUE, VIOLET, PINK, TEAL, SKY, BLUE}, null);
            wide.setShader(sweep);
            mid.setShader(sweep);
            thin.setShader(sweep);
        }

        @Override
        protected void onDraw(Canvas c) {
            if (length <= 0f || sweep == null) {
                running = false;
                return;
            }
            long now = SystemClock.uptimeMillis();
            float t = (now - t0) / 1000f;
            level += (levelTarget - level) * 0.25f;
            float reveal = 1f;
            if (revealStart >= 0L) {
                float p = (now - revealStart) / (float) (calm ? 1L : REVEAL_MS);
                if (p >= 1f) {
                    revealStart = -1L;
                } else {
                    reveal = 1f - (1f - p) * (1f - p) * (1f - p); // ease out
                }
            }
            float fadeA = 1f;
            if (fadeStart >= 0L) {
                float p = (now - fadeStart) / (float) (calm ? 1L : FADE_MS);
                if (p >= 1f) {
                    fadeStart = -1L;
                    running = false;
                    setVisibility(INVISIBLE);
                    return;
                }
                fadeA = 1f - p;
            }
            m.setRotate((calm ? 0f : 70f) * t, cx, cy);
            sweep.setLocalMatrix(m);
            float breathe = calm ? 0.88f : 0.78f + 0.22f * (float) Math.sin(t * 2.4f);
            float swell = 1f + level * 0.9f;
            wide.setStrokeWidth(16f * density * swell * (0.6f + 0.4f * reveal));
            mid.setStrokeWidth(7f * density * (1f + level * 0.5f));
            thin.setStrokeWidth(2.4f * density);
            wide.setAlpha((int) (70f * breathe * fadeA));
            mid.setAlpha((int) (120f * breathe * fadeA));
            thin.setAlpha((int) (235f * fadeA));
            if (reveal < 1f) {
                float half = length * 0.5f * reveal;
                segA.reset();
                segB.reset();
                measure.getSegment(0f, half, segA, true);
                measure.getSegment(length - half, length, segB, true);
                drawPath(c, segA);
                drawPath(c, segB);
            } else {
                drawPath(c, outline);
            }
            boolean keep = !calm || revealStart >= 0L || fadeStart >= 0L || Math.abs(levelTarget - level) > 0.01f;
            if (running && keep && isShown()) {
                postInvalidateOnAnimation();
            } else {
                running = false;
            }
        }

        private void drawPath(Canvas c, Path p) {
            c.drawPath(p, wide);
            c.drawPath(p, mid);
            c.drawPath(p, thin);
        }
    }

    // ================================================================== Orb

    /**
     * The Velo orb: a glass sphere with aurora light swirling inside. Idle it breathes; listening it swells
     * with the voice and sends rings out; thinking the light spins fast and a comet circles it; speaking it
     * pulses like a voice.
     */
    static final class Orb extends View {
        static final int IDLE = 0;
        static final int LISTEN = 1;
        static final int THINK = 2;
        static final int SPEAK = 3;
        static final int OFF = 4;

        private final float density;
        private final boolean calm;
        private final int[] palette;
        private int state = IDLE;
        private float level;
        private float levelTarget;
        private float energy = 0.35f;
        private boolean showGlyph;
        private boolean running;
        private final long t0 = SystemClock.uptimeMillis();

        private final Paint halo = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint core = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint[] blob = {new Paint(Paint.ANTI_ALIAS_FLAG), new Paint(Paint.ANTI_ALIAS_FLAG),
                new Paint(Paint.ANTI_ALIAS_FLAG)};
        private final Paint spec = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint rim = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint ring = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint comet = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint glyph = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Matrix m = new Matrix();
        private final Path clip = new Path();
        private final Path glyphPath = new Path();
        private final Path glyphSrc;
        private final RectF arcRect = new RectF();
        private SweepGradient coreShader;
        private SweepGradient cometShader;
        private final RadialGradient[] blobShader = new RadialGradient[3];
        private float cx;
        private float cy;
        private float r;

        Orb(Context ctx, int[] palette, boolean glyph) {
            super(ctx);
            density = ctx.getResources().getDisplayMetrics().density;
            calm = !VeloMotion.spatial(ctx);
            this.palette = palette;
            this.showGlyph = glyph;
            glyphSrc = glyph ? VeloIcons.buildPath(VeloIcons.MIC) : null;
            rim.setStyle(Paint.Style.STROKE);
            ring.setStyle(Paint.Style.STROKE);
            comet.setStyle(Paint.Style.STROKE);
            comet.setStrokeCap(Paint.Cap.ROUND);
            this.glyph.setStyle(Paint.Style.STROKE);
            this.glyph.setStrokeCap(Paint.Cap.ROUND);
            this.glyph.setStrokeJoin(Paint.Join.ROUND);
            this.glyph.setColor(0xFFFFFFFF);
        }

        private static final long IDLE_REST_MS = 20_000L;
        private long activeUntil = SystemClock.uptimeMillis() + IDLE_REST_MS;

        void setState(int s) {
            activeUntil = SystemClock.uptimeMillis() + IDLE_REST_MS;
            if (s == state) {
                kick();
                return;
            }
            state = s;
            if (s != LISTEN) {
                levelTarget = 0f;
            }
            kick();
        }

        /** Voice level 0..1 while listening. */
        void setLevel(float l) {
            activeUntil = SystemClock.uptimeMillis() + IDLE_REST_MS;
            levelTarget = Math.max(0f, Math.min(1f, l));
            kick();
        }

        void setGlyph(boolean on) {
            if (on != showGlyph) {
                showGlyph = on && glyphSrc != null;
                invalidate();
            }
        }

        private void kick() {
            if (!running && isShown() && getWindowVisibility() == VISIBLE) {
                running = true;
                postInvalidateOnAnimation();
            }
        }

        @Override
        public void onWindowFocusChanged(boolean hasFocus) {
            super.onWindowFocusChanged(hasFocus);
            if (hasFocus) {
                activeUntil = SystemClock.uptimeMillis() + IDLE_REST_MS;
                kick();
            } else {
                running = false;
            }
        }

        @Override
        public boolean onTouchEvent(android.view.MotionEvent event) {
            if (event != null && event.getActionMasked() == android.view.MotionEvent.ACTION_DOWN) {
                activeUntil = SystemClock.uptimeMillis() + IDLE_REST_MS;
                kick();
            }
            return super.onTouchEvent(event);
        }

        @Override
        protected void onAttachedToWindow() {
            super.onAttachedToWindow();
            kick();
        }

        @Override
        protected void onDetachedFromWindow() {
            running = false;
            super.onDetachedFromWindow();
        }

        @Override
        protected void onVisibilityChanged(View changedView, int visibility) {
            super.onVisibilityChanged(changedView, visibility);
            if (visibility == VISIBLE) {
                kick();
            } else {
                running = false;
            }
        }

        @Override
        protected void onWindowVisibilityChanged(int visibility) {
            super.onWindowVisibilityChanged(visibility);
            if (visibility == VISIBLE) {
                kick();
            } else {
                running = false;
            }
        }

        @Override
        protected void onSizeChanged(int w, int h, int ow, int oh) {
            super.onSizeChanged(w, h, ow, oh);
            cx = w / 2f;
            cy = h / 2f;
            r = Math.min(w, h) / 2f * 0.64f;
            if (r <= 0f) {
                return;
            }
            halo.setShader(new RadialGradient(cx, cy, r * 1.55f,
                    new int[]{withAlpha(palette[1], 150), withAlpha(palette[0], 70), withAlpha(palette[2], 0)},
                    new float[]{0.45f, 0.72f, 1f}, Shader.TileMode.CLAMP));
            coreShader = new SweepGradient(cx, cy,
                    new int[]{palette[0], palette[1], palette[2], palette[3], palette[0]}, null);
            core.setShader(coreShader);
            for (int i = 0; i < 3; i++) {
                int c = palette[(i + 1) % palette.length];
                blobShader[i] = new RadialGradient(cx, cy, r * 0.78f,
                        new int[]{withAlpha(i == 2 ? 0xFFFFFFFF : c, i == 2 ? 120 : 235), withAlpha(c, 0)},
                        null, Shader.TileMode.CLAMP);
                blob[i].setShader(blobShader[i]);
            }
            spec.setShader(new RadialGradient(cx - r * 0.32f, cy - r * 0.4f, r * 0.62f,
                    new int[]{0x8CFFFFFF, 0x00FFFFFF}, null, Shader.TileMode.CLAMP));
            rim.setStrokeWidth(Math.max(1f, r * 0.045f));
            rim.setShader(new LinearGradient(cx, cy - r, cx, cy + r, 0x99FFFFFF, 0x14FFFFFF, Shader.TileMode.CLAMP));
            ring.setStrokeWidth(Math.max(1.2f, 1.6f * density));
            comet.setStrokeWidth(Math.max(1.5f, r * 0.09f));
            cometShader = new SweepGradient(cx, cy, new int[]{withAlpha(palette[2], 0), withAlpha(palette[2], 0),
                    palette[2], 0xFFFFFFFF}, new float[]{0f, 0.55f, 0.97f, 1f});
            comet.setShader(cometShader);
            arcRect.set(cx - r * 1.24f, cy - r * 1.24f, cx + r * 1.24f, cy + r * 1.24f);
            clip.reset();
            clip.addCircle(cx, cy, r, Path.Direction.CW);
            glyph.setStrokeWidth(Math.max(1.4f, r * 0.11f));
            if (glyphSrc != null) {
                m.setScale(r * 1.0f / 24f, r * 1.0f / 24f);
                m.postTranslate(cx - r * 0.5f, cy - r * 0.5f);
                glyphSrc.transform(m, glyphPath);
            }
        }

        @Override
        protected void onDraw(Canvas c) {
            if (r <= 0f || coreShader == null) {
                return;
            }
            float t = (SystemClock.uptimeMillis() - t0) / 1000f;
            level += (levelTarget - level) * 0.28f;
            float wantEnergy = state == OFF ? 0.12f : state == IDLE ? 0.38f : state == LISTEN ? 0.7f + level * 0.3f : 0.85f;
            energy += (wantEnergy - energy) * 0.08f;
            float speed = calm ? 0.35f : (state == THINK ? 3.2f : state == LISTEN ? 1.3f : state == SPEAK ? 1.6f : 0.6f);

            float scale;
            if (state == LISTEN) {
                scale = 1f + level * 0.2f + 0.015f * (float) Math.sin(t * 3f);
            } else if (state == SPEAK) {
                float a = 0.5f + 0.5f * (float) Math.sin(t * 8.6f);
                float b = 0.6f + 0.4f * (float) Math.sin(t * 2.3f + 1f);
                scale = 1f + (calm ? 0.02f : 0.075f) * a * b;
            } else if (state == THINK) {
                scale = 0.94f + 0.03f * (float) Math.sin(t * 5f);
            } else {
                scale = 1f + (calm ? 0.008f : 0.03f) * (float) Math.sin(t * 1.7f);
            }

            // halo
            halo.setAlpha((int) (255 * Math.min(1f, energy * (state == LISTEN ? 1.1f : 0.85f))));
            c.save();
            c.scale(scale * (1f + level * 0.15f), scale * (1f + level * 0.15f), cx, cy);
            c.drawCircle(cx, cy, r * 1.55f, halo);
            c.restore();

            // listening rings
            if (state == LISTEN && !calm) {
                for (int k = 0; k < 2; k++) {
                    float ph = (t * 0.85f + k * 0.5f) % 1f;
                    float rr = r * (1.05f + ph * 0.55f);
                    ring.setColor(withAlpha(k == 0 ? palette[2] : palette[1], (int) ((1f - ph) * 170 * (0.35f + level))));
                    c.drawCircle(cx, cy, rr * scale, ring);
                }
            }

            c.save();
            c.scale(scale, scale, cx, cy);
            // core: rotating sweep of the palette
            m.setRotate(t * speed * 40f, cx, cy);
            coreShader.setLocalMatrix(m);
            core.setAlpha(state == OFF ? 120 : 255);
            c.drawCircle(cx, cy, r, core);
            // aurora blobs inside the glass
            c.save();
            c.clipPath(clip);
            for (int i = 0; i < 3; i++) {
                float ang = t * speed * (0.9f + i * 0.35f) + i * 2.1f;
                float bx = cx + (float) Math.cos(ang) * r * (0.42f + 0.08f * i);
                float by = cy + (float) Math.sin(ang * 1.27f + i) * r * 0.4f;
                m.setTranslate(bx - cx, by - cy);
                blobShader[i].setLocalMatrix(m);
                blob[i].setAlpha(state == OFF ? 90 : 255);
                c.drawCircle(bx, by, r * 0.8f, blob[i]);
            }
            c.restore();
            c.drawCircle(cx, cy, r, spec);
            c.drawCircle(cx, cy, r - rim.getStrokeWidth() / 2f, rim);
            if (showGlyph && (state == IDLE || state == OFF)) {
                glyph.setAlpha(state == OFF ? 150 : 240);
                c.drawPath(glyphPath, glyph);
            }
            c.restore();

            // thinking comet
            if (state == THINK) {
                m.setRotate((t * (calm ? 120f : 330f)) % 360f, cx, cy);
                cometShader.setLocalMatrix(m);
                c.drawArc(arcRect, 0f, 360f, false, comet);
            }

            boolean activeState = state == LISTEN || state == THINK
                    || (state != OFF && SystemClock.uptimeMillis() < activeUntil);
            boolean anim = activeState || Math.abs(energy - wantEnergy) > 0.01f;
            if (running && anim && isShown() && getWindowVisibility() == VISIBLE && hasWindowFocus()) {
                postInvalidateOnAnimation();
            } else {
                running = false;
            }
        }
    }

    // ================================================================== Voice wave

    /** Three soft sine ribbons whose height follows the voice while listening. */
    static final class VoiceWave extends View {
        private final float density;
        private final boolean calm;
        private final boolean off;
        private final Paint[] p = {new Paint(Paint.ANTI_ALIAS_FLAG), new Paint(Paint.ANTI_ALIAS_FLAG),
                new Paint(Paint.ANTI_ALIAS_FLAG)};
        private final Path path = new Path();
        private final long t0 = SystemClock.uptimeMillis();
        private float level;
        private float levelTarget;
        private boolean running;
        private float amp = 0f;

        VoiceWave(Context ctx) {
            super(ctx);
            density = ctx.getResources().getDisplayMetrics().density;
            calm = !VeloMotion.spatial(ctx);
            off = !VeloMotion.enabled(ctx);
            for (int i = 0; i < 3; i++) {
                p[i].setStyle(Paint.Style.STROKE);
                p[i].setStrokeCap(Paint.Cap.ROUND);
                p[i].setStrokeWidth((i == 0 ? 2.6f : 1.6f) * density);
            }
        }

        void setLevel(float l) {
            levelTarget = Math.max(0f, Math.min(1f, l));
            kick();
        }

        private void kick() {
            if (!running && isShown() && getWindowVisibility() == VISIBLE) {
                running = true;
                postInvalidateOnAnimation();
            }
        }

        @Override
        public void onWindowFocusChanged(boolean hasFocus) {
            super.onWindowFocusChanged(hasFocus);
            if (hasFocus) {
                kick();
            } else {
                running = false;
            }
        }

        @Override
        protected void onVisibilityChanged(View changedView, int visibility) {
            super.onVisibilityChanged(changedView, visibility);
            if (visibility == VISIBLE) {
                kick();
            } else {
                running = false;
            }
        }

        @Override
        protected void onDetachedFromWindow() {
            running = false;
            super.onDetachedFromWindow();
        }

        @Override
        protected void onWindowVisibilityChanged(int visibility) {
            super.onWindowVisibilityChanged(visibility);
            if (visibility == VISIBLE) {
                kick();
            } else {
                running = false;
            }
        }

        @Override
        protected void onSizeChanged(int w, int h, int ow, int oh) {
            super.onSizeChanged(w, h, ow, oh);
            int[][] cols = {{BLUE, VIOLET, TEAL}, {SKY, BLUE, VIOLET}, {VIOLET, TEAL, SKY}};
            for (int i = 0; i < 3; i++) {
                p[i].setShader(new LinearGradient(0, 0, w, 0,
                        new int[]{withAlpha(cols[i][0], 0), cols[i][0], cols[i][1], cols[i][2], withAlpha(cols[i][2], 0)},
                        new float[]{0f, 0.2f, 0.5f, 0.8f, 1f}, Shader.TileMode.CLAMP));
                p[i].setAlpha(i == 0 ? 255 : 150);
            }
        }

        @Override
        protected void onDraw(Canvas c) {
            int w = getWidth();
            int h = getHeight();
            if (w <= 0 || h <= 0) {
                return;
            }
            float t = (SystemClock.uptimeMillis() - t0) / 1000f;
            level += (levelTarget - level) * 0.25f;
            float target = 0.08f + level * 0.92f;
            amp += (target - amp) * 0.18f;
            float mid = h / 2f;
            float maxA = h * 0.42f;
            int steps = 56;
            float speed = off ? 0f : (calm ? 0.45f : 1f);
            for (int i = 0; i < 3; i++) {
                float freq = 1.6f + i * 0.55f;
                float phase = t * speed * (2.4f + i * 0.9f) + i * 1.3f;
                float a = maxA * amp * (i == 0 ? 1f : 0.62f - i * 0.12f);
                path.reset();
                for (int s = 0; s <= steps; s++) {
                    float x = w * s / (float) steps;
                    float u = (2f * s / steps) - 1f; // -1..1
                    float env = (1f - u * u);
                    env = env * env;
                    float y = mid + (float) Math.sin(u * Math.PI * freq + phase) * a * env;
                    if (s == 0) {
                        path.moveTo(x, y);
                    } else {
                        path.lineTo(x, y);
                    }
                }
                c.drawPath(path, p[i]);
            }
            boolean keep = !off || Math.abs(target - amp) > 0.01f || Math.abs(levelTarget - level) > 0.01f;
            if (running && keep && isShown() && getWindowVisibility() == VISIBLE && hasWindowFocus()) {
                postInvalidateOnAnimation();
            } else {
                running = false;
            }
        }
    }

    // ================================================================== Aurora backdrop

    /**
     * Card background: the surface colour with three soft aurora lights along the top edge and a hairline
     * glass rim. {@link #setEnergy} brightens the lights (listening / thinking) with a short fade.
     */
    static final class Aurora extends Drawable {
        private final float radius;
        private final boolean dark;
        private final int fill;
        private final int[] palette;
        private final Paint base = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint[] glow = {new Paint(Paint.ANTI_ALIAS_FLAG), new Paint(Paint.ANTI_ALIAS_FLAG),
                new Paint(Paint.ANTI_ALIAS_FLAG)};
        private final RectF rect = new RectF();
        private final Path clip = new Path();
        private final float[] gx = new float[3];
        private final float[] gy = new float[3];
        private final float[] gr = new float[3];
        private float energy = 0.5f;
        private float shown = 0.5f;
        private int drawableAlpha = 255;
        private boolean squareBottom;

        Aurora(Context ctx, int fill, boolean dark, float radiusDp, int[] palette) {
            this.radius = radiusDp * ctx.getResources().getDisplayMetrics().density;
            this.dark = dark;
            this.fill = fill;
            this.palette = palette;
            base.setColor(fill);
            stroke.setStyle(Paint.Style.STROKE);
            stroke.setStrokeWidth(Math.max(1f, ctx.getResources().getDisplayMetrics().density));
        }

        /** Rounded only at the top (a sheet that runs to the bottom edge). */
        Aurora squareBottom() {
            squareBottom = true;
            return this;
        }

        void setEnergy(float e) {
            energy = Math.max(0f, Math.min(1f, e));
            invalidateSelf();
        }

        @Override
        protected void onBoundsChange(Rect b) {
            super.onBoundsChange(b);
            rect.set(b);
            float w = b.width();
            float h = b.height();
            clip.reset();
            if (squareBottom) {
                clip.addRoundRect(rect, new float[]{radius, radius, radius, radius, 0, 0, 0, 0}, Path.Direction.CW);
            } else {
                clip.addRoundRect(rect, radius, radius, Path.Direction.CW);
            }
            float[][] spots = {{0.12f, -0.05f, 0.62f}, {0.55f, -0.12f, 0.7f}, {0.95f, 0.02f, 0.55f}};
            for (int i = 0; i < 3; i++) {
                gx[i] = b.left + w * spots[i][0];
                gy[i] = b.top + Math.min(h, w) * spots[i][1];
                gr[i] = Math.max(1f, w * spots[i][2]);
                int c = palette[i % palette.length];
                glow[i].setShader(new RadialGradient(gx[i], gy[i], gr[i],
                        new int[]{withAlpha(c, dark ? 110 : 70), withAlpha(c, dark ? 38 : 22), withAlpha(c, 0)},
                        new float[]{0f, 0.5f, 1f}, Shader.TileMode.CLAMP));
            }
            stroke.setShader(new LinearGradient(0, b.top, 0, b.top + Math.max(1f, h * 0.5f),
                    dark ? 0x40FFFFFF : 0x1A000000, dark ? 0x0FFFFFFF : 0x0A000000, Shader.TileMode.CLAMP));
        }

        @Override
        public void draw(Canvas c) {
            if (rect.isEmpty() || drawableAlpha == 0) {
                return;
            }
            shown += (energy - shown) * 0.2f;
            c.drawPath(clip, base);
            c.save();
            c.clipPath(clip);
            int a = (int) (drawableAlpha * (0.45f + 0.55f * shown));
            for (int i = 0; i < 3; i++) {
                glow[i].setAlpha(a);
                c.drawCircle(gx[i], gy[i], gr[i], glow[i]);
            }
            c.restore();
            c.drawPath(clip, stroke);
            if (Math.abs(energy - shown) > 0.01f) {
                invalidateSelf();
            }
        }

        @Override
        public void setAlpha(int alpha) {
            drawableAlpha = Math.max(0, Math.min(255, alpha));
            base.setAlpha(drawableAlpha);
            stroke.setAlpha(drawableAlpha);
            invalidateSelf();
        }

        @Override
        public void setColorFilter(ColorFilter cf) {
        }

        @Override
        public int getOpacity() {
            return PixelFormat.TRANSLUCENT;
        }

        @Override
        public void getOutline(android.graphics.Outline outline) {
            if (!squareBottom) {
                outline.setRoundRect(getBounds(), radius);
            } else {
                super.getOutline(outline);
            }
        }
    }

    // ================================================================== Gradient text

    /** Paints a text view with the aurora gradient (updates smoothly on both layout and dynamic text changes). */
    static void gradientText(final android.widget.TextView tv, final int[] colors) {
        final int[] lastW = {-1};
        final String[] lastTxt = {""};
        final Runnable apply = new Runnable() {
            @Override
            public void run() {
                int w = tv.getWidth();
                if (w <= 0) {
                    return;
                }
                CharSequence cs = tv.getText();
                String s = cs != null ? cs.toString() : "";
                if (w == lastW[0] && s.equals(lastTxt[0])) {
                    return;
                }
                lastW[0] = w;
                lastTxt[0] = s;
                float maxLine = 0f;
                int start = 0;
                int len = s.length();
                while (start <= len) {
                    int nl = s.indexOf('\n', start);
                    int end = nl >= 0 ? nl : len;
                    float lw = tv.getPaint().measureText(s, start, end);
                    if (lw > maxLine) {
                        maxLine = lw;
                    }
                    if (nl < 0) {
                        break;
                    }
                    start = nl + 1;
                }
                float x0 = tv.getPaddingLeft();
                float span = maxLine > 1f ? Math.min(w, x0 + maxLine) : w;
                tv.getPaint().setShader(new LinearGradient(x0, 0, Math.max(x0 + 2f, span), 0, colors, null,
                        Shader.TileMode.CLAMP));
                tv.invalidate();
            }
        };
        tv.addOnLayoutChangeListener(new View.OnLayoutChangeListener() {
            @Override
            public void onLayoutChange(View v, int l, int t, int r, int b, int ol, int ot, int or, int ob) {
                if (r - l > 0) {
                    apply.run();
                }
            }
        });
        tv.addTextChangedListener(new android.text.TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
            }

            @Override
            public void afterTextChanged(android.text.Editable s) {
                apply.run();
            }
        });
    }

    // ================================================================== static avatar

    /** Small static orb (message avatar, menu icon): gradient sphere with a highlight. */
    static Drawable avatar(Context ctx, int sizeDp, int[] palette) {
        final float s = sizeDp * ctx.getResources().getDisplayMetrics().density;
        final int[] pal = palette;
        return new Drawable() {
            private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
            private final Paint hl = new Paint(Paint.ANTI_ALIAS_FLAG);
            private float cx;
            private float cy;
            private float w;

            @Override
            protected void onBoundsChange(Rect b) {
                super.onBoundsChange(b);
                w = Math.min(b.width(), b.height());
                cx = b.exactCenterX();
                cy = b.exactCenterY();
                if (w > 0f) {
                    p.setShader(new LinearGradient(cx - w / 2f, cy - w / 2f, cx + w / 2f, cy + w / 2f,
                            new int[]{pal[0], pal[1], pal[2]}, null, Shader.TileMode.CLAMP));
                    hl.setShader(new RadialGradient(cx - w * 0.16f, cy - w * 0.2f, w * 0.36f, 0xA6FFFFFF, 0x00FFFFFF,
                            Shader.TileMode.CLAMP));
                }
            }

            @Override
            public void draw(Canvas c) {
                if (w <= 0f) {
                    return;
                }
                c.drawCircle(cx, cy, w / 2f, p);
                c.drawCircle(cx, cy, w / 2f, hl);
            }

            @Override
            public int getIntrinsicWidth() {
                return (int) s;
            }

            @Override
            public int getIntrinsicHeight() {
                return (int) s;
            }

            @Override
            public void setAlpha(int alpha) {
                p.setAlpha(alpha);
                hl.setAlpha(alpha);
                invalidateSelf();
            }

            @Override
            public void setColorFilter(ColorFilter cf) {
            }

            @Override
            public int getOpacity() {
                return PixelFormat.TRANSLUCENT;
            }
        };
    }
}
