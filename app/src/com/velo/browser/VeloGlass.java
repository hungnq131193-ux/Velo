package com.velo.browser;

import android.content.Context;
import android.content.res.Resources;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.RuntimeShader;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;
import android.os.Build;
import android.util.DisplayMetrics;
import android.view.View;
import android.view.ViewTreeObserver;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.function.BooleanSupplier;

/**
 * Liquid glass (1.3.7). A {@link Backdrop} is the picture a screen, a sheet or a toolbar stands on; every
 * {@link Pane} above it shows the part of that picture lying behind it, bent at the rim like a lens and slightly
 * enlarged inside, under a thin tint. All of it only in the liquid look ({@link #on}): in the default look a room is a
 * flat colour, a pane a plain rounded shape in its tint, and no picture is loaded. Panes find their backdrop by walking up the view tree, so a screen only needs
 * {@link #room}. Android 13+ bends the picture; older versions show it enlarged and out of focus.
 */
final class VeloGlass {

    private VeloGlass() {
    }

    private static volatile Boolean liquid;

    /** The liquid look is chosen in Settings; false = the default flat look. */
    static boolean on(Context ctx) {
        Boolean b = liquid;
        if (b == null) {
            if (ctx == null) {
                return false;
            }
            b = VeloConfig.isLiquidLook(ctx);
            liquid = b;
        }
        return b;
    }

    static void setOn(boolean on) {
        liquid = on;
    }

    /** A size or colour that differs between the two looks. */
    static int pick(Context ctx, int liquidLook, int defaultLook) {
        return on(ctx) ? liquidLook : defaultLook;
    }

    static float pick(Context ctx, float liquidLook, float defaultLook) {
        return on(ctx) ? liquidLook : defaultLook;
    }

    static final int DARK = 0;
    static final int LIGHT = 1;
    static final int INCOGNITO = 2;

    static int mode(Context ctx, boolean incognito) {
        return incognito ? INCOGNITO : VeloTheme.isDark(ctx, false) ? DARK : LIGHT;
    }

    // ================================================================== the picture

    private static final class Art {
        Bitmap sharp;
        Bitmap soft;
        BitmapShader sharpShader;
        BitmapShader softShader;
        /** Screen pixels per picture pixel. */
        float scale;
        float softScale;
        /** Average colour, 0..1. */
        final float[] mean = new float[3];
    }

    private static final Art[] ARTS = new Art[3];
    /** Goes up when a picture is laid out for another screen size. */
    private static int artVersion;

    /** Main thread only. Null when the picture cannot be loaded (out of memory): the callers paint plain colours. */
    private static Art art(Resources res, int mode) {
        DisplayMetrics dm = res.getDisplayMetrics();
        Art a = ARTS[mode];
        if (a == null) {
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inScaled = false;
            int id = res.getIdentifier(mode == DARK ? "velo_glass_dark" : mode == LIGHT ? "velo_glass_light"
                    : "velo_glass_incognito", "drawable", "com.velo.browser");
            a = new Art();
            try {
                a.sharp = id != 0 ? BitmapFactory.decodeResource(res, id, o) : null;
                if (a.sharp == null) {
                    return null;
                }
                a.soft = soften(a.sharp);
            } catch (OutOfMemoryError e) {
                return null;
            }
            average(a.soft, a.mean);
            ARTS[mode] = a;
        }
        float scale = Math.max(dm.widthPixels / (float) a.sharp.getWidth(), dm.heightPixels / (float) a.sharp.getHeight());
        if (scale != a.scale) {
            a.scale = scale;
            a.softScale = scale * a.sharp.getWidth() / a.soft.getWidth();
            a.sharpShader = shader(a.sharp, scale);
            a.softShader = shader(a.soft, a.softScale);
            artVersion++;
        }
        return a;
    }

    /** Out of focus: halved until small (each step averages four pixels), drawn enlarged it hides detail behind text. */
    private static Bitmap soften(Bitmap b) {
        Bitmap s = b;
        for (int i = 0; i < 4; i++) {
            Bitmap half = Bitmap.createScaledBitmap(s, Math.max(1, s.getWidth() / 2), Math.max(1, s.getHeight() / 2), true);
            if (s != b && s != half) {
                s.recycle();
            }
            s = half;
        }
        return s;
    }

    private static void average(Bitmap b, float[] out) {
        int[] px = new int[b.getWidth() * b.getHeight()];
        b.getPixels(px, 0, b.getWidth(), 0, 0, b.getWidth(), b.getHeight());
        long r = 0;
        long g = 0;
        long bl = 0;
        for (int c : px) {
            r += c >> 16 & 255;
            g += c >> 8 & 255;
            bl += c & 255;
        }
        out[0] = r / (255f * px.length);
        out[1] = g / (255f * px.length);
        out[2] = bl / (255f * px.length);
    }

    private static BitmapShader shader(Bitmap b, float scale) {
        BitmapShader s = new BitmapShader(b, Shader.TileMode.MIRROR, Shader.TileMode.MIRROR);
        if (Build.VERSION.SDK_INT >= 33) {
            s.setFilterMode(BitmapShader.FILTER_MODE_LINEAR);
        }
        Matrix m = new Matrix();
        m.setScale(scale, scale);
        s.setLocalMatrix(m);
        return s;
    }

    // ================================================================== shaders

    /** A page colour takes the picture over but keeps its folds: colour + how far the picture is from its average. */
    private static final String TONE =
            "uniform float4 uTone;"
            + "uniform float3 uMean;"
            + "uniform float uSwing;"
            + "float3 toned(float3 c) {"
            + "  return mix(c, clamp(uTone.rgb + (c - uMean) * uSwing, 0.0, 1.0), uTone.a);"
            + "}";

    /** Slow waves in the picture: phase, height, waves per pixel. The floor and the lenses on it use the same ones. */
    private static final String WAVE = "uniform float3 uWave;"
            + "float2 wavy(float2 q) {"
            + "  return q + uWave.y * float2(sin(q.y * uWave.z + uWave.x * 1.7), cos(q.x * uWave.z * 0.8 + uWave.x * 1.3));"
            + "}";

    private static final String FLOOR = "uniform shader art; uniform float2 uAt;" + TONE + WAVE
            + "half4 main(float2 p) { return half4(half3(toned(float3(art.eval(wavy(p + uAt)).rgb))), 1.0); }";

    private static final String LENS =
            "uniform shader art;"
            + "uniform shader soft;"
            + "uniform float2 uAt;"
            + "uniform float4 uBox;"
            + "uniform float uCorner;"
            + "uniform float uDp;"
            + "uniform float uBend;"
            + "uniform float uEdge;"
            + "uniform float uRim;"
            + "uniform float uShade;"
            + "uniform float uHaze;"
            + "uniform float4 uTint;"
            + "uniform float uZoom;"
            + TONE
            + WAVE
            + "float edge(float2 p) {"
            + "  float2 h = (uBox.zw - uBox.xy) * 0.5;"
            + "  float2 a = abs(p - (uBox.xy + uBox.zw) * 0.5) - h + uCorner;"
            + "  return length(max(a, float2(0.0))) + min(max(a.x, a.y), 0.0) - uCorner;"
            + "}"
            + "half4 main(float2 p) {"
            + "  float d = edge(p);"
            + "  float cover = clamp(0.5 - d, 0.0, 1.0);"
            + "  if (cover <= 0.0) return half4(0.0);"
            + "  float t = clamp(1.0 + d / uEdge, 0.0, 1.0);"
            // the body of the pane is a weak magnifier, so lines behind it break at the edge
            + "  float2 q = p - (p - (uBox.xy + uBox.zw) * 0.5) * 0.10 + uAt;"
            // toolbar only: a smaller picture, so that folds pass through every button
            + "  q = wavy(q * uZoom);"
            + "  float3 c;"
            + "  float shine = 0.0;"
            + "  float dim = 0.0;"
            + "  if (t > 0.0) {"
            + "    float2 n = float2(edge(p + float2(1.0, 0.0)) - d, edge(p + float2(0.0, 1.0)) - d);"
            + "    n /= max(length(n), 0.001);"
            // a lens turns the picture round near its rim, a little differently for each colour
            + "    float k = (1.0 - sqrt(max(1.0 - t * t, 0.0))) * uBend;"
            + "    c = float3(art.eval(q - n * k * 1.14).r, art.eval(q - n * k).g, art.eval(q - n * k * 0.86).b);"
            + "    c = mix(c, float3(soft.eval(q - n * k).rgb), uHaze * (1.0 - smoothstep(0.0, 0.45, t)));"
            + "    float facing = dot(n, float2(-0.6, -0.8));"
            + "    float line = (d + 0.7 * uDp) / (0.55 * uDp);"
            + "    line = exp(-line * line);"
            + "    shine = line * mix(0.25, 1.0, facing * facing) + 0.20 * t * t * t * t * abs(facing);"
            // the side away from the light, so that clear glass still has an edge on a pale picture
            + "    dim = uShade * (t * t * t * t * (0.55 - 0.45 * facing));"
            + "  } else {"
            + "    c = mix(float3(art.eval(q).rgb), float3(soft.eval(q).rgb), uHaze);"
            + "  }"
            + "  c = toned(c);"
            + "  c = mix(c, uTint.rgb, uTint.a * (1.0 - 0.70 * t * t));"
            + "  c *= 1.0 - dim;"
            + "  c = mix(c, float3(1.0), clamp(shine * uRim, 0.0, 1.0));"
            + "  return half4(half3(c * cover), half(cover));"
            + "}";

    private static Object newShader(String src) {
        if (Build.VERSION.SDK_INT < 33) {
            return null;
        }
        try {
            return new RuntimeShader(src);
        } catch (RuntimeException e) {
            VeloLog.w("VeloGlass", "shader", e);
            return null;
        }
    }

    /** How strongly the folds show through a page colour: the dark picture has far brighter lines than the pale one. */
    private static float swing(int mode) {
        return mode == LIGHT ? 0.85f : 0.42f;
    }

    // ================================================================== backdrop

    /** Puts the picture behind {@code v} (a screen, a sheet or a bar); the glass above it follows by itself. */
    static Backdrop room(View v, boolean incognito) {
        return room(v, mode(v.getContext(), incognito), 0f);
    }

    static Backdrop room(final View v, int mode, float cornerDp) {
        Backdrop b = new Backdrop(v.getResources(), mode, cornerDp);
        if (!on(v.getContext())) {
            b.plain(mode == LIGHT ? VeloTheme.LIGHT_BG : mode == DARK ? VeloTheme.DARK_BG : VeloTheme.INCOGNITO_BG);
        }
        boolean first = !(v.getBackground() instanceof Backdrop);
        if (!first) {
            b.drift.set((Backdrop) v.getBackground()); // rebuilt in place: the waves go on from where they were
        }
        int l = v.getPaddingLeft();
        int t = v.getPaddingTop();
        int r = v.getPaddingRight();
        int bt = v.getPaddingBottom();
        v.setBackground(b);
        v.setPadding(l, t, r, bt);
        if (first && v.getTag(TAG_SYNC) == null) {
            Sync s = new Sync(v);
            v.setTag(TAG_SYNC, s);
            v.addOnAttachStateChangeListener(s);
            if (v.isAttachedToWindow()) {
                s.onViewAttachedToWindow(v);
            }
        }
        return b;
    }

    /** A bottom sheet: its own piece of the picture with round corners; the rows on it are separate panes. */
    static void sheet(View v, boolean incognito) {
        Context ctx = v.getContext();
        if (on(ctx)) {
            liquidSheet(v, incognito);
        } else {
            v.setBackground(VeloTheme.rounded(ctx, VeloTheme.surfaceElevated(ctx, incognito), 24f, 1,
                    VeloTheme.divider(ctx, incognito)));
        }
    }

    static Backdrop liquidSheet(View v, boolean incognito) {
        int mode = mode(v.getContext(), incognito);
        Backdrop b = room(v, mode, 26f).from(0f, 150f).grounded();
        // titles and explanations stand on the picture itself here: a thin veil keeps them easy to read
        b.setTone(mode == LIGHT ? 0x66EEF2FC : mode == DARK ? 0x66070B1C : 0x66100D17);
        return b;
    }

    private static final int TAG_SYNC = 0x7f5e0137;

    /** How far the picture has flowed. */
    private static final class Drift {
        float phase;
        float x;
        float y;

        /** The gentle pace: a third of the toolbar's. */
        void calm(float seconds, float dp) {
            phase = seconds * 0.45f;
            x = seconds * 4f * dp;
            y = seconds * 1.5f * dp;
        }

        void set(Backdrop b) {
            phase = b.drift.phase;
            x = b.drift.x;
            y = b.drift.y;
        }
    }

    /**
     * Before each frame: panes that moved over their backdrop have something else behind them. Also keeps the gentle
     * waves of a room going while it is looked at (1.3.8); a {@link Backdrop#lively} one is moved by its owner.
     */
    private static final class Sync implements View.OnAttachStateChangeListener, ViewTreeObserver.OnPreDrawListener,
            ViewTreeObserver.OnScrollChangedListener, ViewTreeObserver.OnWindowFocusChangeListener,
            BarWaves.Water, BarWaves.Stage {
        private final View v;
        private ViewTreeObserver on;
        private BarWaves waves;
        private boolean seen;

        Sync(View v) {
            this.v = v;
        }

        private void wake() {
            if (on(v.getContext()) && v.getBackground() instanceof Backdrop && !((Backdrop) v.getBackground()).lively) {
                if (waves == null) {
                    waves = new BarWaves(v, new BarWaves.Water[]{this}, BarWaves.CALM_FRAME_MS, this);
                }
                waves.wake();
            }
        }

        @Override
        public void flow(float phase) {
            if (v.getBackground() instanceof Backdrop) {
                ((Backdrop) v.getBackground()).calm(phase);
            }
        }

        @Override
        public boolean inFront() {
            return v.isShown() && v.hasWindowFocus() && v.getBackground() instanceof Backdrop;
        }

        @Override
        public boolean hold() {
            BooleanSupplier c = ((Backdrop) v.getBackground()).covered;
            return v.getTranslationY() != 0f || c != null && c.getAsBoolean(); // sliding, or nothing of it to see
        }

        @Override
        public void onScrollChanged() {
            if (seen) {
                wake();
            }
        }

        @Override
        public void onWindowFocusChanged(boolean hasFocus) {
            if (hasFocus && seen) {
                wake();
            }
        }

        @Override
        public void onViewAttachedToWindow(View view) {
            if (on == null) {
                on = v.getViewTreeObserver();
                on.addOnPreDrawListener(this);
                on.addOnScrollChangedListener(this);
                on.addOnWindowFocusChangeListener(this);
            }
        }

        @Override
        public void onViewDetachedFromWindow(View view) {
            ViewTreeObserver o = on != null && on.isAlive() ? on : v.getViewTreeObserver();
            o.removeOnPreDrawListener(this);
            o.removeOnScrollChangedListener(this);
            o.removeOnWindowFocusChangeListener(this);
            on = null;
            seen = false;
        }

        @Override
        public boolean onPreDraw() {
            Drawable bg = v.getBackground();
            boolean shown = bg instanceof Backdrop && v.isShown();
            if (shown) {
                ((Backdrop) bg).sync();
            }
            if (shown != seen) {
                seen = shown;
                if (shown) {
                    wake();
                }
            }
            return true;
        }
    }

    static final class Backdrop extends Drawable implements BarWaves.Water {
        final int mode;
        private final Resources res;
        private final float corner;
        private final float dp;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG | Paint.DITHER_FLAG);
        private final Paint edge = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF box = new RectF();
        private final Set<Pane> panes = Collections.newSetFromMap(new WeakHashMap<Pane, Boolean>());
        private final List<Pane> scratch = new ArrayList<>();
        private final Object floor;
        /** The part of the picture that lies at the top-left corner, in screen pixels. */
        private float atX;
        private float atY;
        private int tone;
        private int solidEdge;
        private int flat;
        private final Drift drift = new Drift();
        private boolean lively;
        private BooleanSupplier covered;
        private boolean grounded;
        private Shader rim;
        private float rimH;
        private Drawable over;
        private int version;

        private Backdrop(Resources res, int mode, float cornerDp) {
            this.res = res;
            this.mode = mode;
            dp = res.getDisplayMetrics().density;
            corner = cornerDp * dp;
            floor = newShader(FLOOR);
            edge.setStyle(Paint.Style.STROKE);
            edge.setStrokeWidth(Math.max(1f, dp));
        }

        /** Starts at another place of the picture, in dp (a bar only shows a strip of it). */
        Backdrop from(float xDp, float yDp) {
            atX = xDp * dp;
            atY = yDp * dp;
            return this;
        }

        /**
         * The system bars above and below are painted in {@code color} before Android 15: the picture fades into it
         * at the top so that no seam shows. From Android 15 on the picture itself runs under them.
         */
        Backdrop meets(int color) {
            solidEdge = Build.VERSION.SDK_INT < 35 ? color | 0xFF000000 : 0;
            return this;
        }

        /**
         * A bar: one flat colour, the same as the system bar next to it. The picture shows only inside the panes,
         * so each button is a piece of glass and the bar itself is not.
         */
        Backdrop plain(int color) {
            int c = color | 0xFF000000;
            if (c != flat) {
                flat = c;
                invalidateSelf();
            }
            return this;
        }

        /** Moves the picture inside the panes, not the bar: a slow drift with waves; {@code phase} in seconds. */
        @Override
        public void flow(float phase) {
            drift.phase = phase;
            drift.x = phase * 15f * dp;
            drift.y = phase * 5f * dp;
            moved();
        }

        /** The gentle waves: the picture and the glass on it move as one, so lenses keep fitting it. */
        private void calm(float phase) {
            drift.calm(phase, dp);
            if (flat == 0) {
                invalidateSelf();
            }
            moved();
        }

        /** The owner moves this one with {@link #flow}. */
        Backdrop lively() {
            lively = true;
            return this;
        }

        /** True while something else lies over the whole room: its waves wait. */
        Backdrop restWhile(BooleanSupplier covered) {
            this.covered = covered;
            return this;
        }

        private void moved() {
            scratch.addAll(panes);
            for (int i = 0; i < scratch.size(); i++) {
                Pane p = scratch.get(i);
                if (p.locate() && p.room == this) {
                    p.invalidateSelf();
                }
            }
            scratch.clear();
        }

        /** Stands on the bottom edge of the screen: no round corners there. */
        Backdrop grounded() {
            grounded = true;
            return this;
        }

        /** Light drawn on the picture, under the glass (stars, the assistant's glow). */
        Backdrop over(Drawable d) {
            over = d;
            d.setCallback(new Callback() {
                @Override
                public void invalidateDrawable(Drawable who) {
                    invalidateSelf();
                }

                @Override
                public void scheduleDrawable(Drawable who, Runnable what, long when) {
                    scheduleSelf(what, when);
                }

                @Override
                public void unscheduleDrawable(Drawable who, Runnable what) {
                    unscheduleSelf(what);
                }
            });
            d.setBounds(getBounds());
            return this;
        }

        @Override
        protected void onBoundsChange(Rect b) {
            super.onBoundsChange(b);
            if (over != null) {
                over.setBounds(b);
            }
        }

        /** Colours the picture; the alpha says how much (0 = its own colours). */
        void setTone(int argb) {
            if (argb != tone) {
                tone = argb;
                version++;
                invalidateSelf();
            }
        }

        private void sync() {
            if (panes.isEmpty()) {
                return;
            }
            scratch.addAll(panes);
            for (int i = 0; i < scratch.size(); i++) {
                scratch.get(i).follow(this);
            }
            scratch.clear();
        }

        @Override
        public void draw(Canvas canvas) {
            box.set(getBounds());
            if (box.isEmpty()) {
                return;
            }
            if (grounded) {
                box.bottom += corner;
            }
            if (flat != 0) {
                paint.setShader(null);
                paint.setColor(flat);
                canvas.drawRoundRect(box, corner, corner, paint);
                if (over != null) {
                    over.draw(canvas);
                }
                drawRim(canvas);
                return;
            }
            Art a = art(res, mode);
            if (a == null) {
                paint.setShader(null);
                paint.setColor(mode == LIGHT ? VeloTheme.LIGHT_SURFACE : mode == DARK ? VeloTheme.DARK_BG : VeloTheme.INCOGNITO_BG);
                canvas.drawRoundRect(box, corner, corner, paint);
                return;
            }
            boolean gpu = floor != null && canvas.isHardwareAccelerated();
            if (gpu) {
                RuntimeShader s = (RuntimeShader) floor;
                s.setInputShader("art", a.sharpShader);
                s.setFloatUniform("uAt", atX + drift.x - box.left, atY + drift.y - box.top);
                s.setFloatUniform("uWave", drift.phase, ROOM_WAVE * dp, ROOM_WAVES / dp);
                VeloGlass.setTone(s, a, tone, mode);
                paint.setShader(s);
                canvas.drawRoundRect(box, corner, corner, paint);
            } else {
                int save = canvas.save();
                paint.setShader(a.sharpShader);
                float x = atX + drift.x;
                float y = atY + drift.y;
                canvas.translate(box.left - x, box.top - y);
                canvas.drawRoundRect(x, y, x + box.width(), y + box.height(), corner, corner, paint);
                canvas.restoreToCount(save);
                if (Color.alpha(tone) != 0) {
                    paint.setShader(null);
                    paint.setColor((tone & 0x00FFFFFF) | Math.round(Color.alpha(tone) * 0.80f) << 24);
                    canvas.drawRoundRect(box, corner, corner, paint);
                    paint.setColor(0xFF000000);
                }
            }
            if (solidEdge != 0) {
                float h = Math.min(20 * dp, box.height() * 0.5f);
                edge.setStyle(Paint.Style.FILL);
                edge.setShader(new LinearGradient(0, box.top, 0, box.top + h, solidEdge, solidEdge & 0x00FFFFFF, Shader.TileMode.CLAMP));
                canvas.drawRect(box.left, box.top, box.right, box.top + h, edge);
                edge.setStyle(Paint.Style.STROKE);
            }
            if (over != null) {
                over.draw(canvas);
            }
            drawRim(canvas);
        }

        private void drawRim(Canvas canvas) {
            if (corner > 0) {
                float in = edge.getStrokeWidth() * 0.5f;
                float h = Math.min(box.height(), 120 * dp);
                if (rim == null || rimH != h) { // the waves draw this often
                    rimH = h;
                    rim = new LinearGradient(0, box.top, 0, box.top + h,
                            mode == LIGHT ? 0xFFFFFFFF : 0x80FFFFFF, 0x0FFFFFFF, Shader.TileMode.CLAMP);
                }
                edge.setShader(rim);
                canvas.drawRoundRect(box.left + in, box.top + in, box.right - in, box.bottom - in, corner, corner, edge);
            }
        }

        @Override
        public void getOutline(Outline outline) {
            Rect b = getBounds();
            outline.setRoundRect(b.left, b.top, b.right, b.bottom + (grounded ? Math.round(corner) : 0), corner);
        }

        @Override
        public void setAlpha(int alpha) {
        }

        @Override
        public void setColorFilter(ColorFilter cf) {
        }

        @Override
        public int getOpacity() {
            return corner > 0 ? PixelFormat.TRANSLUCENT : PixelFormat.OPAQUE;
        }
    }

    private static void setTone(RuntimeShader s, Art a, int tone, int mode) {
        s.setFloatUniform("uTone", Color.red(tone) / 255f, Color.green(tone) / 255f, Color.blue(tone) / 255f,
                Color.alpha(tone) / 255f);
        s.setFloatUniform("uMean", a.mean[0], a.mean[1], a.mean[2]);
        s.setFloatUniform("uSwing", swing(mode));
    }

    // ================================================================== panes

    private static final float BAR_ZOOM = 2.6f;
    /** Waves in a whole picture: lower and longer than in the small buttons (dp, radians per dp). */
    private static final float ROOM_WAVE = 7f;
    private static final float ROOM_WAVES = 0.022f;

    /** Glass standing in for a neutral surface colour; {@code cornerDp} above half the height gives a capsule. */
    static Pane pane(Context ctx, float cornerDp, int tint) {
        return new Pane(ctx, cornerDp, tint);
    }

    /** Tint over the picture behind text: enough to read on, thin enough to see through. */
    static int bodyTint(int mode) {
        return mode == LIGHT ? 0x85FFFFFF : mode == DARK ? 0x75080D20 : 0x75120F19;
    }

    /** Buttons, fields and tracks: a little lighter than the cards they often stand on. */
    static int controlTint(int mode) {
        return mode == LIGHT ? 0x66FFFFFF : mode == DARK ? 0x66111B40 : 0x5E241E36;
    }

    /** The chosen one among several. */
    static int chosenTint(int mode) {
        return mode == LIGHT ? 0xB3D3DEFF : mode == DARK ? 0xA8223A96 : 0xA8453576;
    }

    /** Coloured glass: the main button. */
    static int strong(int color) {
        return (color & 0x00FFFFFF) | 0xDB000000;
    }

    /**
     * The glass that stands in for one of the theme's surface colours, or null when {@code fill} is not one of them
     * (pictures' own colours, warnings, see-through washes stay as they are).
     */
    static Pane forToken(Context ctx, int fill, float cornerDp) {
        switch (fill) {
            case VeloTheme.LIGHT_SURFACE:
            case VeloTheme.LIGHT_ELEVATED:
                return pane(ctx, cornerDp, bodyTint(LIGHT)).floating(LIGHT);
            case VeloTheme.DARK_SURFACE:
            case VeloTheme.DARK_ELEVATED:
                return pane(ctx, cornerDp, bodyTint(DARK)).floating(DARK);
            case VeloTheme.INCOGNITO_SURFACE:
            case VeloTheme.INCOGNITO_ELEVATED:
                return pane(ctx, cornerDp, bodyTint(INCOGNITO)).floating(INCOGNITO);
            case VeloTheme.LIGHT_OMNIBOX:
                return pane(ctx, cornerDp, controlTint(LIGHT)).floating(LIGHT);
            case VeloTheme.DARK_OMNIBOX:
                return pane(ctx, cornerDp, controlTint(DARK)).floating(DARK);
            case VeloTheme.INCOGNITO_OMNIBOX:
                return pane(ctx, cornerDp, controlTint(INCOGNITO)).floating(INCOGNITO);
            case VeloTheme.LIGHT_ACCENT_SOFT:
                return pane(ctx, cornerDp, chosenTint(LIGHT)).floating(LIGHT);
            case VeloTheme.DARK_ACCENT_SOFT:
                return pane(ctx, cornerDp, chosenTint(DARK)).floating(DARK);
            case VeloTheme.LIGHT_ACCENT:
            case VeloTheme.DARK_ACCENT:
            case VeloTheme.GLASS_LIGHT_ACCENT:
            case VeloTheme.GLASS_DARK_ACCENT:
                return pane(ctx, cornerDp, strong(fill)).clear();
            default:
                return null;
        }
    }

    static class Pane extends Drawable implements BarWaves.Water {
        private final Resources res;
        private final float dp;
        private final float cornerDp;
        /** The picture used where there is no backdrop below (glass floating over a web page). */
        private int mode;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        private final Paint edge = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF box = new RectF();
        private final Matrix matrix = new Matrix();
        private final Object lens;
        /** Default look: just the tint as a plain rounded shape. */
        private final boolean solid;
        private BitmapShader still;
        private Bitmap stillOf;
        private int tint;
        private int stroke;
        private float strokePx;
        /** Glass floating over a web page: no room below, its picture flows by itself. */
        private Drift own;
        private float haze = 0.75f;
        private float discDp;
        private int alpha = 255;

        private float atX;
        private float atY;
        private Backdrop room;
        private float drawnX = Float.NaN;
        private float drawnY;
        private Backdrop drawnRoom;
        private int drawnRoomVersion;
        private int drawnArt;

        Pane(Context ctx, float cornerDp, int tint) {
            res = ctx.getResources();
            dp = res.getDisplayMetrics().density;
            this.cornerDp = cornerDp;
            this.tint = tint;
            mode = VeloTheme.isDark(ctx, false) ? DARK : LIGHT;
            solid = !on(ctx);
            lens = solid ? null : newShader(LENS);
        }

        Pane floating(int mode) {
            if (mode != this.mode) {
                this.mode = mode;
                invalidateSelf();
            }
            return this;
        }

        /** A small control without text: all lens, nothing out of focus. */
        Pane clear() {
            haze = 0.12f;
            return this;
        }

        @Override
        public void flow(float phase) {
            if (own == null) {
                own = new Drift();
            }
            own.calm(phase, dp);
            invalidateSelf();
        }

        /** A round button of this diameter in the middle of the view, whatever the view's size. */
        Pane disc(float diameterDp) {
            discDp = diameterDp;
            return this;
        }

        Pane outline(float px, int color) {
            strokePx = px;
            stroke = color;
            return this;
        }

        @Override
        public void setTint(int argb) {
            if (argb != tint) {
                tint = argb;
                invalidateSelf();
            }
        }

        private View host() {
            Callback c = getCallback();
            while (c instanceof Drawable) {
                c = ((Drawable) c).getCallback();
            }
            return c instanceof View ? (View) c : null;
        }

        /** Finds the backdrop below and where on it the host lies; false when the host is hidden. */
        private boolean locate() {
            View v = host();
            atX = 0f;
            atY = 0f;
            room = null;
            if (v == null) {
                return false;
            }
            while (true) {
                if (v.getVisibility() != View.VISIBLE) {
                    return false;
                }
                atX += v.getX();
                atY += v.getY();
                if (!(v.getParent() instanceof View)) {
                    return true;
                }
                v = (View) v.getParent();
                atX -= v.getScrollX();
                atY -= v.getScrollY();
                if (v.getBackground() instanceof Backdrop) {
                    room = (Backdrop) v.getBackground();
                    atX += room.atX;
                    atY += room.atY;
                    return v.getVisibility() == View.VISIBLE;
                }
            }
        }

        private void follow(Backdrop from) {
            if (!locate()) {
                return;
            }
            if (room != from) {
                from.panes.remove(this);
            }
            if (atX != drawnX || atY != drawnY || room != drawnRoom || drawnArt != artVersion
                    || (room != null && room.version != drawnRoomVersion)) {
                // asked for once per place: a pane the system does not draw must not ask for frames for ever
                drawnX = atX;
                drawnY = atY;
                drawnRoom = room;
                drawnArt = artVersion;
                drawnRoomVersion = room != null ? room.version : 0;
                invalidateSelf();
            }
        }

        private void setBox(Rect b) {
            box.set(b);
            if (discDp > 0) {
                float r = Math.min(discDp * dp, Math.min(box.width(), box.height())) * 0.5f;
                float cx = box.centerX();
                float cy = box.centerY();
                box.set(cx - r, cy - r, cx + r, cy + r);
            }
        }

        private float corner() {
            float half = Math.min(box.width(), box.height()) * 0.5f;
            return discDp > 0 ? half : Math.min(cornerDp * dp, half);
        }

        @Override
        public void draw(Canvas canvas) {
            setBox(getBounds());
            if (box.isEmpty() || alpha == 0) {
                return;
            }
            if (solid) {
                paint.setColor(tint);
                paint.setAlpha(Color.alpha(tint) * alpha / 255);
                float r = corner();
                box.inset(strokePx / 2f, strokePx / 2f);
                canvas.drawRoundRect(box, r, r, paint);
                if (strokePx > 0 && Color.alpha(stroke) != 0) {
                    edge.setShader(null);
                    edge.setStyle(Paint.Style.STROKE);
                    edge.setStrokeWidth(strokePx);
                    edge.setColor(stroke);
                    canvas.drawRoundRect(box, r, r, edge);
                }
                return;
            }
            locate();
            drawnX = atX;
            drawnY = atY;
            drawnRoom = room;
            if (room != null) {
                room.panes.add(this);
                drawnRoomVersion = room.version;
            }
            int m = room != null ? room.mode : mode;
            Art a = art(res, m);
            drawnArt = artVersion;
            float corner = corner();
            if (a != null && lens != null && canvas.isHardwareAccelerated()) {
                setLens((RuntimeShader) lens, a, m, corner);
                paint.setAlpha(alpha);
                canvas.drawRect(box, paint);
            } else {
                drawStill(canvas, a, m, corner);
            }
            if (strokePx > 0 && Color.alpha(stroke) != 0) {
                float in = strokePx * 0.5f;
                edge.setStyle(Paint.Style.STROKE);
                edge.setShader(null);
                edge.setStrokeWidth(strokePx);
                edge.setColor(stroke);
                canvas.drawRoundRect(box.left + in, box.top + in, box.right - in, box.bottom - in, corner - in, corner - in, edge);
            }
        }

        private void setLens(RuntimeShader s, Art a, int m, float corner) {
            float small = Math.min(box.width(), box.height());
            s.setInputShader("art", a.sharpShader);
            s.setInputShader("soft", a.softShader);
            Drift f = room != null ? room.drift : own;
            boolean bar = room != null ? room.flat != 0 : own != null;
            s.setFloatUniform("uAt", f != null ? atX + f.x : atX, f != null ? atY + f.y : atY);
            s.setFloatUniform("uZoom", bar ? BAR_ZOOM : 1f);
            s.setFloatUniform("uWave", f != null ? f.phase : 0f, f == null ? 0f : (bar ? 9f : ROOM_WAVE) * dp,
                    (bar ? 0.045f : ROOM_WAVES) / dp);
            s.setFloatUniform("uBox", box.left, box.top, box.right, box.bottom);
            s.setFloatUniform("uCorner", corner);
            s.setFloatUniform("uDp", dp);
            s.setFloatUniform("uBend", Math.min(46f * dp, small * 0.9f));
            s.setFloatUniform("uEdge", Math.min(24f * dp, small * 0.5f));
            s.setFloatUniform("uRim", m == LIGHT ? 1f : 0.78f);
            s.setFloatUniform("uShade", m == LIGHT ? 0.16f : 0f);
            s.setFloatUniform("uHaze", haze);
            s.setFloatUniform("uTint", Color.red(tint) / 255f, Color.green(tint) / 255f, Color.blue(tint) / 255f,
                    Color.alpha(tint) / 255f);
            VeloGlass.setTone(s, a, room != null ? room.tone : 0, m);
            paint.setShader(s);
        }

        /** Before Android 13, or into a plain bitmap, there are no such shaders: the picture enlarged and out of focus. */
        private void drawStill(Canvas canvas, Art a, int m, float corner) {
            if (a != null) {
                Bitmap b = haze > 0.5f ? a.soft : a.sharp;
                float k = (haze > 0.5f ? a.softScale : a.scale) * 1.25f;
                if (stillOf != b) { // first use, or the bar went from the dark picture to the pale one
                    stillOf = b;
                    still = new BitmapShader(b, Shader.TileMode.MIRROR, Shader.TileMode.MIRROR);
                }
                float cx = box.centerX();
                float cy = box.centerY();
                matrix.setScale(k, k);
                Drift f = room != null ? room.drift : own;
                float x = f != null ? atX + f.x : atX;
                float y = f != null ? atY + f.y : atY;
                matrix.postTranslate(cx - (cx + x) * 1.25f, cy - (cy + y) * 1.25f);
                still.setLocalMatrix(matrix);
                paint.setShader(still);
                paint.setAlpha(alpha);
                canvas.drawRoundRect(box, corner, corner, paint);
                int tone = room != null ? room.tone : 0;
                if (Color.alpha(tone) != 0) {
                    paint.setShader(null);
                    paint.setColor((tone & 0x00FFFFFF) | Math.round(Color.alpha(tone) * 0.80f) << 24);
                    canvas.drawRoundRect(box, corner, corner, paint);
                }
            }
            paint.setShader(null);
            paint.setColor(tint);
            paint.setAlpha(Color.alpha(tint) * alpha / 255);
            canvas.drawRoundRect(box, corner, corner, paint);
            paint.setColor(0xFF000000);
            int lit = m == LIGHT ? 0xF2FFFFFF : 0x80FFFFFF;
            float in = dp * 0.5f;
            edge.setStyle(Paint.Style.STROKE);
            edge.setStrokeWidth(dp);
            edge.setColor(0xFFFFFFFF);
            edge.setAlpha(alpha);
            edge.setShader(new LinearGradient(box.left, box.top, box.right, box.bottom,
                    new int[]{lit, 0x24FFFFFF, 0x24FFFFFF, lit}, null, Shader.TileMode.CLAMP));
            canvas.drawRoundRect(box.left + in, box.top + in, box.right - in, box.bottom - in, corner, corner, edge);
        }

        /** Clips children to the glass; no shadow, it would show through. */
        @Override
        public void getOutline(Outline outline) {
            setBox(getBounds());
            outline.setRoundRect(Math.round(box.left), Math.round(box.top), Math.round(box.right), Math.round(box.bottom), corner());
            outline.setAlpha(solid && Color.alpha(tint) == 255 ? 1f : 0f);
        }

        @Override
        public void setAlpha(int a) {
            if (a != alpha) {
                alpha = a;
                invalidateSelf();
            }
        }

        @Override
        public int getAlpha() {
            return alpha;
        }

        @Override
        public void setColorFilter(ColorFilter cf) {
        }

        @Override
        public int getOpacity() {
            return PixelFormat.TRANSLUCENT;
        }
    }
}
