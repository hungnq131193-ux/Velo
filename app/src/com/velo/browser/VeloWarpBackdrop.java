package com.velo.browser;

import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.RadialGradient;
import android.graphics.Rect;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;

/**
 * "Velo Warp" new-tab backdrop, drawn with two gradient shaders (no bitmaps): a deep base colour, a soft
 * multi-stop aura behind the logo and 16 hair-thin light rays fanning from the logo to the four corners.
 *
 * <p>Shaders are built once per size; per frame only the canvas transform and paint alpha change, so the
 * breathing / warp animations never allocate. The focal point is set by {@link NewTabPageView}.</p>
 */
final class VeloWarpBackdrop extends Drawable {

    private static final int RAYS_PER_CORNER = 4;
    private static final float[] RAY_SPREAD_DEG = {-13f, -4.5f, 4.5f, 13f};
    private static final float[] RAY_ALPHA = {0.07f, 0.18f, 0.12f, 0.08f};

    private final boolean dark;
    /** Incognito variant (1.1.3): violet smoke aura and fine rays, no stars or shooting stars. */
    private final boolean stealth;
    private final float density;
    private final Paint auraPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint rayPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final float[] rayLines = new float[4 * RAYS_PER_CORNER * 4];

    private float focalX = -1f;
    private float focalY = -1f;
    private float logoRadius;
    private float auraRadius;
    private float rayReach;
    private boolean raysDirty = true;
    /** 0 = at rest, 1 = fully "warped" (scaled up 15 % and faded out). */
    private float warp = 0f;
    /** 0..1 breathing phase. */
    private float breath = 0f;

    /** Finger the light leans toward (backdrop coordinates) and how strongly (0..1). */
    private float touchX;
    private float touchY;
    private float touchStrength = 0f;
    private float builtOx = 0f;
    private float builtOy = 0f;

    /** Default look: the colour under the light; 0 = drawn over the liquid look's picture. */
    private int ground;

    VeloWarpBackdrop on(android.content.Context ctx) {
        ground = VeloGlass.on(ctx) ? 0 : stealth ? VeloTheme.INCOGNITO_BG : dark ? 0xFF07090F : 0xFFF5F7FA;
        return this;
    }

    VeloWarpBackdrop(float density, boolean dark) {
        this(density, dark, false);
    }

    VeloWarpBackdrop(float density, boolean dark, boolean stealth) {
        this.density = density;
        this.dark = dark || stealth;
        this.stealth = stealth;
        rayPaint.setStyle(Paint.Style.STROKE);
        rayPaint.setStrokeWidth(Math.max(1f, density));
        rayPaint.setStrokeCap(Paint.Cap.ROUND);
        logoRadius = 46f * density;
    }

    void setFocal(float x, float y, float logoHalf) {
        if (x == focalX && y == focalY && logoHalf == logoRadius) {
            return;
        }
        focalX = x;
        focalY = y;
        logoRadius = logoHalf > 0 ? logoHalf : logoRadius;
        raysDirty = true;
        invalidateSelf();
    }

    /** Interactive gravity warp: rays and aura lean toward ({@code x}, {@code y}) by {@code strength}. */
    void setTouch(float x, float y, float strength) {
        strength = Math.max(0f, Math.min(1f, strength));
        if (x == touchX && y == touchY && strength == touchStrength) {
            return;
        }
        touchX = x;
        touchY = y;
        touchStrength = strength;
        invalidateSelf();
    }

    float getTouchStrength() {
        return touchStrength;
    }

    boolean isStealth() {
        return stealth;
    }

    void setWarp(float w) {
        w = Math.max(0f, Math.min(1f, w));
        if (w != warp) {
            warp = w;
            invalidateSelf();
        }
    }

    float getWarp() {
        return warp;
    }

    void setBreath(float b) {
        if (b != breath) {
            breath = b;
            invalidateSelf();
        }
    }

    @Override
    protected void onBoundsChange(Rect b) {
        super.onBoundsChange(b);
        buildShaders();
        raysDirty = true;
        starsBuilt = false;
    }

    private void buildShaders() {
        Rect b = getBounds();
        float w = Math.max(1, b.width());
        float h = Math.max(1, b.height());
        auraRadius = Math.max(150f * density, Math.min(w, h) * 0.62f);
        int[] auraColors = stealth
                ? new int[]{0x527B5CF0, 0x2E5B45C8, 0x122C2836, 0x00000000}
                : dark
                ? new int[]{0x704C7DFF, 0x3A6A5CF0, 0x147B5CF0, 0x00000000}
                : new int[]{0x66A9C2FF, 0x40D7C4FF, 0x18FFD6E8, 0x00FFFFFF};
        auraPaint.setShader(new RadialGradient(0f, 0f, auraRadius, auraColors,
                new float[]{0f, 0.32f, 0.66f, 1f}, Shader.TileMode.CLAMP));
        rayReach = (float) Math.hypot(w, h);
        int rc = stealth ? 0xFFB9A8FF : (dark ? 0xFFC8D6FF : 0xFF4E5F95);
        int rcFade = rc & 0x00FFFFFF;
        rayPaint.setShader(new RadialGradient(0f, 0f, rayReach * 0.85f, new int[]{rc, rc, rcFade},
                new float[]{0f, 0.18f, 1f}, Shader.TileMode.CLAMP));
    }

    /** Rays relative to the focal point: four per corner, fanned a few degrees around the corner direction. */
    private void buildRays(float ox, float oy) {
        Rect b = getBounds();
        int k = 0;
        float start = logoRadius * 1.3f;
        float fx = focalX + ox;
        float fy = focalY + oy;
        for (int ci = 0; ci < 4; ci++) {
            float cx = (ci & 1) == 0 ? b.left : b.right;
            float cy = ci < 2 ? b.top : b.bottom;
            double base = Math.atan2(cy - fy, cx - fx);
            float len = (float) Math.hypot(cx - fx, cy - fy) * 1.08f;
            for (int i = 0; i < RAYS_PER_CORNER; i++) {
                double a = base + Math.toRadians(RAY_SPREAD_DEG[i]);
                float cos = (float) Math.cos(a);
                float sin = (float) Math.sin(a);
                rayLines[k++] = cos * start;
                rayLines[k++] = sin * start;
                rayLines[k++] = cos * Math.max(start, len);
                rayLines[k++] = sin * Math.max(start, len);
            }
        }
        builtOx = ox;
        builtOy = oy;
        raysDirty = false;
    }

    @Override
    public void draw(Canvas canvas) {
        if (ground != 0) {
            canvas.drawColor(ground);
        }
        Rect b = getBounds();
        if (focalX < 0 || auraPaint.getShader() == null) {
            return;
        }
        float fade = 1f - warp;
        if (fade <= 0.001f) {
            return;
        }
        float cap = 56f * density;
        float ox = touchStrength > 0f ? VeloMotionSpec.rayBendOffset(focalX, touchX, touchStrength, cap) : 0f;
        float oy = touchStrength > 0f ? VeloMotionSpec.rayBendOffset(focalY, touchY, touchStrength, cap) : 0f;
        if (raysDirty || Math.abs(ox - builtOx) > 0.5f || Math.abs(oy - builtOy) > 0.5f) {
            buildRays(ox, oy);
        }
        float lift = 1f + 0.6f * touchStrength;
        int save = canvas.save();
        canvas.clipRect(b);
        canvas.translate(focalX + builtOx, focalY + builtOy);
        float ws = 1f + (VeloMotionSpec.WARP_SCALE - 1f) * warp;
        canvas.scale(ws, ws);
        // rays: one shader, four alpha bands (16 rays, no allocation)
        for (int band = 0; band < RAY_SPREAD_DEG.length; band++) {
            float ra = Math.min(1f, RAY_ALPHA[band] * lift * (stealth ? 0.75f : 1f));
            rayPaint.setAlpha(Math.round(255f * ra * fade * (dark ? 1f : 0.9f)));
            for (int corner = 0; corner < 4; corner++) {
                int o = (corner * RAYS_PER_CORNER + band) * 4;
                canvas.drawLine(rayLines[o], rayLines[o + 1], rayLines[o + 2], rayLines[o + 3], rayPaint);
            }
        }
        // aura: breathes 4.5 s (scale +7 %, alpha 70 → 100 %)
        float bs = 1f + 0.07f * breath + 0.05f * touchStrength;
        canvas.scale(bs, bs);
        auraPaint.setAlpha(Math.round(255f * Math.min(1f, 0.7f + 0.3f * breath + 0.15f * touchStrength) * fade));
        canvas.drawCircle(0f, 0f, auraRadius, auraPaint);
        canvas.restoreToCount(save);
        if (stealth) {
            if (midnight) {
                drawStars(canvas, fade); // 1.1.7 "Midnight": a few violet stars twinkle in incognito
            }
            return;
        }
        drawStars(canvas, fade);
        if (!meteorsOnTop) {
            drawMeteors(canvas, fade);
        }
    }

    private boolean meteorsOnTop = false;
    /** (1.1.7) Incognito stars (Hiệu ứng sáng tạo). */
    private boolean midnight = false;
    /** (1.1.7) Tilt parallax: the star field drifts against the tilt (px). */
    private float starShiftX = 0f;
    private float starShiftY = 0f;

    void setMidnight(boolean on) {
        midnight = on;
    }

    void setStarShift(float x, float y) {
        if (x != starShiftX || y != starShiftY) {
            starShiftX = x;
            starShiftY = y;
            invalidateSelf();
        }
    }

    /** A foreground drawable that paints the shooting stars above the page content (cards, search bar). */
    Drawable meteorLayer() {
        meteorsOnTop = true;
        return new Drawable() {
            @Override
            public void draw(Canvas canvas) {
                drawMeteors(canvas, 1f - warp);
            }

            @Override
            public void setAlpha(int alpha) {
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

    // ------------------------------------------------------------------ stars + shooting stars

    private static final int STAR_COUNT = 42;
    private static final int MAX_METEORS = 6;
    private final java.util.Random rnd = new java.util.Random();
    private final float[] starX = new float[STAR_COUNT];
    private final float[] starY = new float[STAR_COUNT];
    private final float[] starR = new float[STAR_COUNT];
    private final float[] starPhase = new float[STAR_COUNT];
    private final float[] starSpeed = new float[STAR_COUNT];
    private final Paint starPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint tailPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint headPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final android.graphics.Path tailPath = new android.graphics.Path();
    private boolean starsBuilt = false;
    private long nowMs = 0L;
    private long nextMeteorAt = 0L;
    // per meteor: start time, duration, start x/y, dx/dy (px over the whole flight), tail length, angle (deg)
    private final long[] mStart = new long[MAX_METEORS];
    private final long[] mDur = new long[MAX_METEORS];
    private final float[] mX = new float[MAX_METEORS];
    private final float[] mY = new float[MAX_METEORS];
    private final float[] mDx = new float[MAX_METEORS];
    private final float[] mDy = new float[MAX_METEORS];
    private final float[] mTail = new float[MAX_METEORS];
    private final float[] mAngle = new float[MAX_METEORS];
    private final boolean[] mLive = new boolean[MAX_METEORS];

    private void buildStars() {
        Rect b = getBounds();
        if (b.width() <= 0 || b.height() <= 0) {
            return;
        }
        java.util.Random r = new java.util.Random(0x7E10L);
        for (int i = 0; i < STAR_COUNT; i++) {
            starX[i] = b.left + r.nextFloat() * b.width();
            starY[i] = b.top + r.nextFloat() * b.height();
            starR[i] = density * (0.5f + r.nextFloat() * 0.9f);
            starPhase[i] = r.nextFloat() * 6.2832f;
            starSpeed[i] = 0.6f + r.nextFloat() * 1.6f;
        }
        starPaint.setColor(stealth ? 0xFFD9CCFF : (dark ? 0xFFE6ECFF : 0xFF7F93C8));
        // tail: unit triangle from the head (0, ±w) to the tip (-1, 0), scaled per meteor along x
        float hw = Math.max(1.5f, 1.6f * density);
        tailPath.reset();
        tailPath.moveTo(0f, -hw);
        tailPath.lineTo(0f, hw);
        tailPath.lineTo(-1f, 0f);
        tailPath.close();
        int mc = dark ? 0xFFFFFFFF : 0xFF3F63E0;
        int tailCol = dark ? 0xFFBFD0FF : 0xFF7B6CF0;
        tailPaint.setShader(new android.graphics.LinearGradient(0f, 0f, -1f, 0f,
                new int[]{mc, tailCol & 0xCCFFFFFF, tailCol & 0x00FFFFFF}, new float[]{0f, 0.3f, 1f},
                Shader.TileMode.CLAMP));
        headPaint.setShader(new RadialGradient(0f, 0f, 1f, new int[]{mc, (mc & 0x00FFFFFF) | 0x88000000,
                mc & 0x00FFFFFF}, new float[]{0f, 0.35f, 1f}, Shader.TileMode.CLAMP));
        starsBuilt = true;
    }

    /**
     * Advances the clock. Returns true while a shooting star is in flight (caller then ticks every vsync),
     * false between flights (caller can tick slowly).
     */
    boolean step(long now) {
        nowMs = now;
        Rect b = getBounds();
        if (!starsBuilt) {
            buildStars();
        }
        if (nextMeteorAt == 0L) {
            nextMeteorAt = now + 250L + rnd.nextInt(400);
        }
        boolean any = false;
        for (int i = 0; i < MAX_METEORS; i++) {
            if (mLive[i] && now - mStart[i] > mDur[i]) {
                mLive[i] = false;
            }
            any |= mLive[i];
        }
        if (!stealth && now >= nextMeteorAt && warp < 0.5f && b.width() > 0) {
            // a meteor every 0.4–1.2 s, and now and then a small shower of two or three
            int want = rnd.nextFloat() < 0.22f ? 2 + rnd.nextInt(2) : 1;
            for (int i = 0; i < MAX_METEORS && want > 0; i++) {
                if (!mLive[i]) {
                    spawn(i, now + (want > 1 ? rnd.nextInt(180) : 0), b);
                    any = true;
                    want--;
                }
            }
            nextMeteorAt = now + 400L + rnd.nextInt(800);
        }
        invalidateSelf();
        return any;
    }

    /**
     * A shooting star that crosses ({@code tx}, {@code ty}) (the tapped shortcut, in the meteor layer's
     * coordinates) mid-flight, falling the usual way, top-right to bottom-left.
     */
    void spawnTargetedMeteor(float tx, float ty, long now) {
        if (stealth) {
            return;
        }
        Rect b = getBounds();
        if (b.width() <= 0) {
            return;
        }
        if (!starsBuilt) {
            buildStars();
        }
        int slot = -1;
        for (int i = 0; i < MAX_METEORS; i++) {
            if (!mLive[i]) {
                slot = i;
                break;
            }
        }
        if (slot < 0) {
            slot = 0;
        }
        double ang = Math.toRadians(180f - 34f);
        float travel = (float) Math.hypot(b.width(), b.height()) * 0.55f;
        mDx[slot] = (float) Math.cos(ang) * travel;
        mDy[slot] = (float) Math.sin(ang) * travel;
        // eased position at p = 0.5 is 0.75 of the flight: start so the head is on the target then
        mX[slot] = tx - mDx[slot] * 0.75f;
        mY[slot] = ty - mDy[slot] * 0.75f;
        mAngle[slot] = (float) Math.toDegrees(ang);
        mTail[slot] = density * 210f;
        mDur[slot] = 640L;
        mStart[slot] = now;
        mLive[slot] = true;
        nowMs = now;
        invalidateSelf();
    }

    /** A meteor falls diagonally, top-right to bottom-left (sometimes the mirror), in 0.7–1.1 s. */
    private void spawn(int i, long now, Rect b) {
        boolean leftward = rnd.nextFloat() < 0.75f;
        double ang = Math.toRadians((leftward ? 180f - 32f : 32f) + (rnd.nextFloat() - 0.5f) * 14f);
        float travel = (float) Math.hypot(b.width(), b.height()) * (0.45f + rnd.nextFloat() * 0.25f);
        mX[i] = b.left + b.width() * (leftward ? 0.35f + rnd.nextFloat() * 0.75f : -0.1f + rnd.nextFloat() * 0.75f);
        mY[i] = b.top + b.height() * (-0.05f + rnd.nextFloat() * 0.4f);
        mDx[i] = (float) Math.cos(ang) * travel;
        mDy[i] = (float) Math.sin(ang) * travel;
        mAngle[i] = (float) Math.toDegrees(ang);
        mTail[i] = density * (150f + rnd.nextFloat() * 110f);
        mDur[i] = 800L + rnd.nextInt(400);
        mStart[i] = now;
        mLive[i] = true;
    }

    private void drawStars(Canvas canvas, float fade) {
        if (!starsBuilt || nowMs == 0L) {
            return;
        }
        float t = nowMs / 1000f;
        float base = stealth ? 0.42f : (dark ? 0.55f : 0.28f);
        int every = stealth ? 2 : 1; // midnight sky: half the stars, slower twinkle
        float speed = stealth ? 0.6f : 1f;
        int sv = canvas.save();
        canvas.translate(starShiftX, starShiftY);
        for (int i = 0; i < STAR_COUNT; i += every) {
            float tw = 0.35f + 0.65f * (0.5f + 0.5f * (float) Math.sin(t * starSpeed[i] * speed + starPhase[i]));
            starPaint.setAlpha(Math.round(255f * base * tw * fade));
            canvas.drawCircle(starX[i], starY[i], starR[i], starPaint);
        }
        canvas.restoreToCount(sv);
    }

    private void drawMeteors(Canvas canvas, float fade) {
        for (int i = 0; i < MAX_METEORS; i++) {
            if (!mLive[i]) {
                continue;
            }
            float p = (nowMs - mStart[i]) / (float) mDur[i];
            if (p < 0f || p > 1f) {
                continue;
            }
            float e = 1f - (1f - p) * (1f - p); // fast start, soft end
            float env = p < 0.15f ? p / 0.15f : (p > 0.65f ? Math.max(0f, (1f - p) / 0.35f) : 1f);
            float a = env * fade;
            if (a <= 0.01f) {
                continue;
            }
            float hx = mX[i] + mDx[i] * e;
            float hy = mY[i] + mDy[i] * e;
            float tail = mTail[i] * (0.4f + 0.6f * Math.min(1f, p * 3f));
            int sv = canvas.save();
            canvas.translate(hx, hy);
            canvas.rotate(mAngle[i]);
            int ts = canvas.save();
            canvas.scale(tail, 1f);
            tailPaint.setAlpha(Math.round(255f * a));
            canvas.drawPath(tailPath, tailPaint);
            canvas.restoreToCount(ts);
            float hr = 6f * density;
            canvas.scale(hr, hr);
            headPaint.setAlpha(Math.round(255f * a));
            canvas.drawCircle(0f, 0f, 1f, headPaint);
            canvas.restoreToCount(sv);
        }
    }

    @Override
    public void setAlpha(int alpha) {
    }

    @Override
    public void setColorFilter(ColorFilter cf) {
    }

    @Override
    public int getOpacity() {
        return PixelFormat.OPAQUE;
    }
}
