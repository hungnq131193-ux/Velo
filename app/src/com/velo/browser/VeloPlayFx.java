package com.velo.browser;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.SweepGradient;
import android.graphics.drawable.Drawable;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.view.ViewGroup;

/**
 * (1.1.7) "Hiệu ứng sáng tạo": the playful layer on top of the motion system.
 *
 * <ul>
 *   <li>{@link Particles}: shards of a closed tab card, incognito "ghost" smoke, download confetti.
 *   It is a Drawable in the host's {@code ViewOverlay}: no view, no layout, no touch; it removes itself.</li>
 *   <li>{@link Eclipse}: night closing in from the edges before incognito opens, and opening on the other side.</li>
 *   <li>{@link Dye}: the new theme spreads like ink in water over a snapshot of the old one.</li>
 *   <li>{@link ClockView}: small analog clock on the new tab page (redraws once a minute).</li>
 *   <li>{@link Tilt}: gravity sensor parallax for the new tab page (only while the page breathes).</li>
 *   <li>{@link #energyIcon}: Velo logo inside a progress ring for download notifications.</li>
 * </ul>
 *
 * Everything is off unless "Hiệu ứng sáng tạo" is on and motion is Đầy đủ ({@link #on}). Per-frame draw
 * methods never allocate; every animation stops by itself.
 */
final class VeloPlayFx {

    private VeloPlayFx() {
    }

    static boolean on(Context ctx) {
        return ctx != null && PlayFxSpec.allowed(VeloMotion.mode(ctx), VeloConfig.isPlayFx(ctx));
    }

    // ------------------------------------------------------------------ particles

    static final class Particles extends Drawable {
        static final int SHARDS = 0;
        static final int GHOST = 1;
        static final int CONFETTI = 2;

        private static final int[] CONFETTI_COLORS = {0xFF93A9FF, 0xFF7B5CF0, 0xFFFF8FA8, 0xFFFFD166,
                0xFF4ADE80, 0xFF38BDF8, 0xFFF472B6};

        private final int kind;
        private final int n;
        private final float[] x0;
        private final float[] y0;
        private final float[] vx;
        private final float[] vy;
        private final float[] spin;
        private final float[] phase;
        private final float[] rot0;
        private final int[] color;
        private final int[] srcL;
        private final int[] srcT;
        private final float halfW;
        private final float halfH;
        private final Bitmap bmp;
        private final float gravity;
        private final long life;
        private final float flutterPx;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        private final android.graphics.Rect src = new android.graphics.Rect();
        private final RectF dst = new RectF();
        private final float[] st = new float[5];
        private final int srcW;
        private final int srcH;
        private long start = -1L;
        private View host;
        private boolean removing = false;

        private final Runnable remove = new Runnable() {
            @Override
            public void run() {
                View h = host;
                host = null;
                if (h != null) {
                    h.getOverlay().remove(Particles.this);
                }
            }
        };

        /**
         * Shards of {@code snapshot} (a card drawn at {@code scale} of its size), laid over the card at
         * ({@code left}, {@code top}) in host coordinates, rotated by {@code rotation} around the card's pivot.
         */
        static Particles shatter(Context ctx, Bitmap snapshot, float scale, float left, float top, float w, float h,
                                 float rotation, float pivotX, float pivotY, float dirX, boolean ghost) {
            return new Particles(ctx, ghost ? GHOST : SHARDS, snapshot, scale, left, top, w, h, rotation, dirX,
                    pivotX, pivotY);
        }

        /** A fountain of paper confetti from (x, y) in host coordinates. */
        static Particles confetti(Context ctx, float x, float y) {
            return new Particles(ctx, CONFETTI, null, 1f, 0f, 0f, 0f, 0f, 0f, 0f, x, y);
        }

        private Particles(Context ctx, int kind, Bitmap snapshot, float scale, float left, float top, float w, float h,
                          float rotation, float dirX, float ox, float oy) {
            // ox, oy: confetti origin (host coordinates), or the card's rotation pivot (card coordinates)
            this.kind = kind;
            float d = ctx.getResources().getDisplayMetrics().density;
            java.util.Random r = new java.util.Random(SystemClock.uptimeMillis());
            n = kind == CONFETTI ? PlayFxSpec.CONFETTI_COUNT : PlayFxSpec.SHARD_COLS * PlayFxSpec.SHARD_ROWS;
            x0 = new float[n];
            y0 = new float[n];
            vx = new float[n];
            vy = new float[n];
            spin = new float[n];
            phase = new float[n];
            rot0 = new float[n];
            color = new int[n];
            srcL = new int[n];
            srcT = new int[n];
            float[] o = new float[5];
            if (kind == CONFETTI) {
                bmp = null;
                srcW = 0;
                srcH = 0;
                halfW = 2.6f * d;
                halfH = 5f * d;
                gravity = PlayFxSpec.CONFETTI_GRAVITY_DP * d;
                life = PlayFxSpec.CONFETTI_MS;
                flutterPx = 7f * d;
                for (int i = 0; i < n; i++) {
                    PlayFxSpec.confettiLaunch(d, r, o);
                    x0[i] = ox + (r.nextFloat() - 0.5f) * 18f * d;
                    y0[i] = oy;
                    vx[i] = o[0];
                    vy[i] = o[1];
                    spin[i] = o[2];
                    phase[i] = o[3];
                    color[i] = CONFETTI_COLORS[i % CONFETTI_COLORS.length];
                }
            } else {
                bmp = snapshot;
                boolean ghost = kind == GHOST;
                srcW = Math.max(1, Math.round(w * scale / PlayFxSpec.SHARD_COLS));
                srcH = Math.max(1, Math.round(h * scale / PlayFxSpec.SHARD_ROWS));
                halfW = w / PlayFxSpec.SHARD_COLS / 2f;
                halfH = h / PlayFxSpec.SHARD_ROWS / 2f;
                gravity = ghost ? -0.00006f * d : PlayFxSpec.SHARD_GRAVITY_DP * d;
                life = ghost ? PlayFxSpec.GHOST_MS : PlayFxSpec.SHATTER_MS;
                flutterPx = 0f;
                float[] p = new float[2];
                int i = 0;
                for (int row = 0; row < PlayFxSpec.SHARD_ROWS; row++) {
                    for (int col = 0; col < PlayFxSpec.SHARD_COLS; col++, i++) {
                        PlayFxSpec.shardLaunch(col, row, w, h, dirX, ghost, d, r, o);
                        PlayFxSpec.rotateAround(ox, oy, rotation, o[0], o[1], p);
                        x0[i] = left + p[0];
                        y0[i] = top + p[1];
                        vx[i] = o[2];
                        vy[i] = o[3];
                        spin[i] = o[4];
                        rot0[i] = rotation;
                        srcL[i] = Math.round(col * w * scale / PlayFxSpec.SHARD_COLS);
                        srcT[i] = Math.round(row * h * scale / PlayFxSpec.SHARD_ROWS);
                    }
                }
            }
        }

        /** Starts in {@code host}'s overlay (sized to the host); the drawable removes itself at the end. */
        void play(View host) {
            if (host == null || host.getWidth() <= 0 || host.getHeight() <= 0) {
                return;
            }
            this.host = host;
            setBounds(0, 0, host.getWidth(), host.getHeight());
            host.getOverlay().add(this);
            start = SystemClock.uptimeMillis();
            invalidateSelf();
        }

        @Override
        public void draw(Canvas canvas) {
            if (start < 0L || removing) {
                return;
            }
            float t = SystemClock.uptimeMillis() - start;
            if (t > life) {
                removing = true;
                View h = host;
                if (h != null) {
                    h.post(remove);
                }
                return;
            }
            boolean any = false;
            for (int i = 0; i < n; i++) {
                PlayFxSpec.particleAt(x0[i], y0[i], vx[i], vy[i], spin[i], gravity, t, life, kind != CONFETTI, st);
                float a = st[4];
                if (kind == GHOST) {
                    a *= 0.75f;
                } else if (kind == CONFETTI) {
                    a = Math.min(1f, a * 1.6f);
                }
                if (a <= 0.01f) {
                    continue;
                }
                any = true;
                int sv = canvas.save();
                float x = st[0];
                if (kind == CONFETTI) {
                    x += PlayFxSpec.flutter(t, phase[i], flutterPx);
                }
                canvas.translate(x, st[1]);
                canvas.rotate(rot0[i] + st[2]);
                float sx = st[3];
                if (kind == CONFETTI) {
                    sx *= PlayFxSpec.flip(t, phase[i]);
                }
                canvas.scale(sx, st[3]);
                paint.setAlpha(Math.round(255f * a));
                dst.set(-halfW, -halfH, halfW, halfH);
                if (bmp != null && !bmp.isRecycled()) {
                    src.set(srcL[i], srcT[i], srcL[i] + srcW, srcT[i] + srcH);
                    canvas.drawBitmap(bmp, src, dst, paint);
                } else {
                    paint.setColor(color[i]);
                    paint.setAlpha(Math.round(255f * a));
                    canvas.drawRect(dst, paint);
                }
                canvas.restoreToCount(sv);
            }
            if (any) {
                invalidateSelf();
            } else {
                start = SystemClock.uptimeMillis() - life - 1L;
                invalidateSelf();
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
            return PixelFormat.TRANSLUCENT;
        }
    }

    /** A card (any view) drawn into a bitmap at half size, or null (hardware bitmaps, no memory, no size). */
    static Bitmap snapshot(View v, float scale) {
        int w = Math.round(v.getWidth() * scale);
        int h = Math.round(v.getHeight() * scale);
        if (w <= 0 || h <= 0) {
            return null;
        }
        Bitmap b = null;
        try {
            b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
            Canvas c = new Canvas(b);
            c.scale(scale, scale);
            v.draw(c);
            return b;
        } catch (RuntimeException | OutOfMemoryError e) {
            // e.g. a hardware bitmap inside the card cannot be drawn in software: the plain slide-out is used
            return null;
        }
    }

    /** Download finished while Velo is in front: confetti from the bottom bar and a double tick. */
    static void celebrate(ViewGroup root, View from) {
        if (root == null || !on(root.getContext()) || root.getWidth() <= 0) {
            return;
        }
        float x = root.getWidth() / 2f;
        float y = root.getHeight() * 0.82f;
        if (from != null && from.isShown() && from.getWidth() > 0) {
            int[] a = new int[2];
            int[] b = new int[2];
            from.getLocationInWindow(a);
            root.getLocationInWindow(b);
            x = a[0] - b[0] + from.getWidth() / 2f;
            y = a[1] - b[1] + from.getHeight() / 2f;
        }
        Particles.confetti(root.getContext(), x, y).play(root);
        tick(root);
        root.postDelayed(new Runnable() {
            @Override
            public void run() {
                tick(root);
            }
        }, 130);
    }

    static void tick(View v) {
        if (v == null) {
            return;
        }
        v.performHapticFeedback(android.os.Build.VERSION.SDK_INT >= 30
                ? HapticFeedbackConstants.CONFIRM : HapticFeedbackConstants.KEYBOARD_TAP);
    }

    // ------------------------------------------------------------------ in-app download celebration hook

    interface Celebrator {
        void onDownloadFinished(String name);
    }

    private static java.lang.ref.WeakReference<Celebrator> celebrator;
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    static void setCelebrator(Celebrator c) {
        celebrator = c != null ? new java.lang.ref.WeakReference<Celebrator>(c) : null;
    }

    static void clearCelebrator(Celebrator c) {
        java.lang.ref.WeakReference<Celebrator> ref = celebrator;
        if (ref != null && ref.get() == c) {
            celebrator = null;
        }
    }

    /** Called from any thread when a download completes. */
    static void downloadFinished(final String name) {
        MAIN.post(new Runnable() {
            @Override
            public void run() {
                java.lang.ref.WeakReference<Celebrator> ref = celebrator;
                Celebrator c = ref != null ? ref.get() : null;
                if (c != null) {
                    c.onDownloadFinished(name);
                }
            }
        });
    }

    // ------------------------------------------------------------------ eclipse (incognito)

    static final String EXTRA_ECLIPSE = "velo_eclipse_v117";
    private static final String ECLIPSE_TAG = "velo_eclipse";

    static final class Eclipse extends View {
        private final boolean closing;
        private final int night;
        private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint corona = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint glow = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Runnable end;
        private long start = -1L;
        private boolean ended = false;

        Eclipse(Context ctx, boolean closing, Runnable end) {
            super(ctx);
            this.closing = closing;
            this.end = end;
            float d = ctx.getResources().getDisplayMetrics().density;
            night = VeloTheme.INCOGNITO_BG;
            fill.setStyle(Paint.Style.STROKE);
            fill.setColor(night);
            corona.setStyle(Paint.Style.STROKE);
            corona.setStrokeWidth(2.5f * d);
            corona.setColor(0xFFC9B8FF);
            glow.setStyle(Paint.Style.STROKE);
            glow.setStrokeWidth(16f * d);
            glow.setColor(0xFF7B5CF0);
            setTag(ECLIPSE_TAG);
            setClickable(closing); // the closing night swallows taps until the incognito screen is up
        }

        @Override
        protected void onAttachedToWindow() {
            super.onAttachedToWindow();
            start = SystemClock.uptimeMillis();
        }

        @Override
        protected void onDraw(Canvas canvas) {
            int w = getWidth();
            int h = getHeight();
            if (w <= 0 || h <= 0) {
                return;
            }
            long t = start < 0L ? 0L : SystemClock.uptimeMillis() - start;
            float cx = w / 2f;
            float cy = h * 0.42f;
            float maxR = PlayFxSpec.maxRadius(w, h, cx, cy) + 2f;
            float hole = closing ? PlayFxSpec.eclipseCloseHole(t, maxR) : PlayFxSpec.eclipseOpenHole(t, maxR);
            long dur = closing ? PlayFxSpec.ECLIPSE_CLOSE_MS : PlayFxSpec.ECLIPSE_OPEN_MS;
            if (hole <= 0.5f) {
                canvas.drawColor(night);
            } else if (hole < maxR) {
                float width = maxR - hole;
                fill.setStrokeWidth(width + 2f);
                canvas.drawCircle(cx, cy, hole + width / 2f, fill);
                float p = Math.min(1f, t / (float) dur);
                // the corona: brightest mid-way, gone at both ends
                float c = (float) Math.sin(Math.PI * p);
                glow.setAlpha(Math.round(60f * c));
                canvas.drawCircle(cx, cy, hole, glow);
                corona.setAlpha(Math.round(220f * c));
                canvas.drawCircle(cx, cy, hole, corona);
            }
            if (t < dur) {
                postInvalidateOnAnimation();
            } else if (!ended) {
                ended = true;
                if (end != null) {
                    post(end);
                }
            }
        }
    }

    /** Normal side: the night closes in, then {@code then} runs (opens the incognito screen). */
    static boolean eclipseThen(ViewGroup root, Runnable then) {
        if (root == null || !on(root.getContext()) || root.getWidth() <= 0) {
            return false;
        }
        clearEclipse(root);
        root.addView(new Eclipse(root.getContext(), true, then), new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        return true;
    }

    /** Removes a closed night left on the normal screen (call once it is no longer visible). */
    static void clearEclipse(ViewGroup root) {
        if (root == null) {
            return;
        }
        View e = root.findViewWithTag(ECLIPSE_TAG);
        if (e != null && e.getParent() == root) {
            root.removeView(e);
        }
    }

    /** Incognito side (separate process): opens the night if the intent asks for it. */
    static void consumeEclipse(android.app.Activity a) {
        if (a == null || a.getIntent() == null || !a.getIntent().getBooleanExtra(EXTRA_ECLIPSE, false)
                || a.getWindow() == null) {
            return;
        }
        a.getIntent().removeExtra(EXTRA_ECLIPSE); // not again on recreate
        if (!on(a)) {
            return;
        }
        final ViewGroup decor = (ViewGroup) a.getWindow().getDecorView();
        final View[] self = new View[1];
        self[0] = new Eclipse(a, false, new Runnable() {
            @Override
            public void run() {
                if (self[0].getParent() == decor) {
                    decor.removeView(self[0]);
                }
            }
        });
        decor.addView(self[0], new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
    }

    // ------------------------------------------------------------------ dye (theme change)

    /** The old theme's snapshot with a growing, rippling hole: the new colours spread like ink. */
    static final class Dye extends View {
        private static final int EDGE_POINTS = 72;
        private final Bitmap bmp;
        private final Paint shot = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        private final Paint ink = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint inkGlow = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path path = new Path();
        private final android.graphics.Matrix m = new android.graphics.Matrix();
        private final float ox;
        private final float oy;
        private final float[] cos = new float[EDGE_POINTS];
        private final float[] sin = new float[EDGE_POINTS];
        private final double[] theta = new double[EDGE_POINTS];
        private final Runnable end;
        private long start = -1L;
        private boolean ended = false;

        /** ({@code ox}, {@code oy}): where the ink drops, as fractions of the screen. */
        Dye(Context ctx, Bitmap bmp, float ox, float oy, int inkColor, Runnable end) {
            super(ctx);
            this.bmp = bmp;
            this.ox = ox;
            this.oy = oy;
            this.end = end;
            float d = ctx.getResources().getDisplayMetrics().density;
            shot.setShader(new BitmapShader(bmp, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP));
            path.setFillType(Path.FillType.INVERSE_WINDING);
            ink.setStyle(Paint.Style.STROKE);
            ink.setStrokeWidth(3f * d);
            ink.setColor(inkColor);
            inkGlow.setStyle(Paint.Style.STROKE);
            inkGlow.setStrokeWidth(22f * d);
            inkGlow.setColor(inkColor);
            for (int i = 0; i < EDGE_POINTS; i++) {
                theta[i] = i * 2.0 * Math.PI / EDGE_POINTS;
                cos[i] = (float) Math.cos(theta[i]);
                sin[i] = (float) Math.sin(theta[i]);
            }
        }

        @Override
        protected void onAttachedToWindow() {
            super.onAttachedToWindow();
            start = SystemClock.uptimeMillis();
        }

        @Override
        protected void onSizeChanged(int w, int h, int ow, int oh) {
            super.onSizeChanged(w, h, ow, oh);
            m.setScale(w / (float) Math.max(1, bmp.getWidth()), h / (float) Math.max(1, bmp.getHeight()));
            shot.getShader().setLocalMatrix(m);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            int w = getWidth();
            int h = getHeight();
            if (w <= 0 || h <= 0 || bmp.isRecycled()) {
                return;
            }
            long t = start < 0L ? 0L : SystemClock.uptimeMillis() - start;
            float cx = w * ox;
            float cy = h * oy;
            float maxR = PlayFxSpec.maxRadius(w, h, cx, cy);
            float r = PlayFxSpec.dyeRadius(t, maxR);
            if (r < 1f) {
                canvas.drawPaint(shot);
            } else {
                path.rewind();
                path.setFillType(Path.FillType.INVERSE_WINDING);
                for (int i = 0; i < EDGE_POINTS; i++) {
                    float rr = r * PlayFxSpec.dyeWobble(theta[i], t);
                    float x = cx + cos[i] * rr;
                    float y = cy + sin[i] * rr;
                    if (i == 0) {
                        path.moveTo(x, y);
                    } else {
                        path.lineTo(x, y);
                    }
                }
                path.close();
                canvas.drawPath(path, shot);
                float p = Math.min(1f, t / (float) PlayFxSpec.DYE_MS);
                float fade = 1f - p;
                inkGlow.setAlpha(Math.round(70f * fade));
                canvas.drawPath(path, inkGlow);
                ink.setAlpha(Math.round(200f * fade));
                canvas.drawPath(path, ink);
            }
            if (t < PlayFxSpec.DYE_MS) {
                postInvalidateOnAnimation();
            } else if (!ended) {
                ended = true;
                if (end != null) {
                    post(end);
                }
            }
        }
    }

    // ------------------------------------------------------------------ analog clock (new tab page)

    static final class ClockView extends View {
        private final Paint face = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint rim = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint tick = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint hourHand = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint minuteHand = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint dot = new Paint(Paint.ANTI_ALIAS_FLAG);
        private float hourDeg;
        private float minuteDeg;
        private final Runnable minuteTick = new Runnable() {
            @Override
            public void run() {
                update();
                postDelayed(this, PlayFxSpec.msToNextMinute(System.currentTimeMillis()));
            }
        };

        ClockView(Context ctx, int faceColor, int ink, int accent) {
            super(ctx);
            float d = ctx.getResources().getDisplayMetrics().density;
            face.setColor(faceColor);
            rim.setStyle(Paint.Style.STROKE);
            rim.setStrokeWidth(1f * d);
            rim.setColor((ink & 0x00FFFFFF) | 0x33000000);
            tick.setStrokeWidth(1.2f * d);
            tick.setStrokeCap(Paint.Cap.ROUND);
            tick.setColor((ink & 0x00FFFFFF) | 0x66000000);
            hourHand.setStrokeWidth(2.2f * d);
            hourHand.setStrokeCap(Paint.Cap.ROUND);
            hourHand.setColor(ink);
            minuteHand.setStrokeWidth(1.6f * d);
            minuteHand.setStrokeCap(Paint.Cap.ROUND);
            minuteHand.setColor(accent);
            dot.setColor(accent);
            setContentDescription("Đồng hồ");
            update();
        }

        private void update() {
            java.util.Calendar c = java.util.Calendar.getInstance();
            float[] a = PlayFxSpec.handAngles(c.get(java.util.Calendar.HOUR_OF_DAY), c.get(java.util.Calendar.MINUTE));
            hourDeg = a[0];
            minuteDeg = a[1];
            setContentDescription(String.format(java.util.Locale.ROOT, "%d:%02d",
                    c.get(java.util.Calendar.HOUR_OF_DAY), c.get(java.util.Calendar.MINUTE)));
            invalidate();
        }

        private void syncClockTick() {
            removeCallbacks(minuteTick);
            if (isAttachedToWindow() && getWindowVisibility() == VISIBLE && isShown()) {
                update();
                postDelayed(minuteTick, PlayFxSpec.msToNextMinute(System.currentTimeMillis()));
            }
        }

        @Override
        protected void onAttachedToWindow() {
            super.onAttachedToWindow();
            syncClockTick();
        }

        @Override
        protected void onWindowVisibilityChanged(int visibility) {
            super.onWindowVisibilityChanged(visibility);
            syncClockTick();
        }

        @Override
        protected void onVisibilityChanged(View changedView, int visibility) {
            super.onVisibilityChanged(changedView, visibility);
            syncClockTick();
        }

        @Override
        protected void onDetachedFromWindow() {
            removeCallbacks(minuteTick);
            super.onDetachedFromWindow();
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float r = Math.min(getWidth(), getHeight()) / 2f - rim.getStrokeWidth();
            if (r <= 0f) {
                return;
            }
            float cx = getWidth() / 2f;
            float cy = getHeight() / 2f;
            canvas.drawCircle(cx, cy, r, face);
            canvas.drawCircle(cx, cy, r, rim);
            for (int i = 0; i < 12; i += 3) {
                int s = canvas.save();
                canvas.rotate(i * 30f, cx, cy);
                canvas.drawLine(cx, cy - r * 0.86f, cx, cy - r * 0.68f, tick);
                canvas.restoreToCount(s);
            }
            int s = canvas.save();
            canvas.rotate(hourDeg, cx, cy);
            canvas.drawLine(cx, cy + r * 0.08f, cx, cy - r * 0.48f, hourHand);
            canvas.restoreToCount(s);
            s = canvas.save();
            canvas.rotate(minuteDeg, cx, cy);
            canvas.drawLine(cx, cy + r * 0.1f, cx, cy - r * 0.74f, minuteHand);
            canvas.restoreToCount(s);
            canvas.drawCircle(cx, cy, Math.max(1.5f, r * 0.09f), dot);
        }
    }

    // ------------------------------------------------------------------ tilt (gravity parallax)

    interface TiltListener {
        void onTilt(float dxPx, float dyPx);
    }

    /** Gravity sensor at UI rate, low-passed and measured from how the phone is held (slow baseline). */
    static final class Tilt implements SensorEventListener {
        private final SensorManager sm;
        private final Sensor sensor;
        private final TiltListener listener;
        private final float maxPx;
        private boolean running = false;
        private boolean primed = false;
        private float gx;
        private float gy;
        private float bx;
        private float by;
        private float lastDx;
        private float lastDy;

        Tilt(Context ctx, TiltListener listener) {
            this.listener = listener;
            this.maxPx = PlayFxSpec.TILT_MAX_DP * ctx.getResources().getDisplayMetrics().density;
            SensorManager m = (SensorManager) ctx.getApplicationContext().getSystemService(Context.SENSOR_SERVICE);
            Sensor s = null;
            if (m != null) {
                s = m.getDefaultSensor(Sensor.TYPE_GRAVITY);
                if (s == null) {
                    s = m.getDefaultSensor(Sensor.TYPE_ACCELEROMETER);
                }
            }
            sm = m;
            sensor = s;
        }

        void start() {
            if (running || sm == null || sensor == null) {
                return;
            }
            try {
                running = sm.registerListener(this, sensor, SensorManager.SENSOR_DELAY_UI);
            } catch (RuntimeException e) {
                VeloLog.w("VeloPlayFx", "tilt sensor unavailable", e);
                running = false;
            }
            primed = false;
        }

        void stop() {
            if (!running) {
                return;
            }
            running = false;
            try {
                sm.unregisterListener(this);
            } catch (RuntimeException e) {
                VeloLog.w("VeloPlayFx", "tilt sensor release failed", e);
            }
            if (lastDx != 0f || lastDy != 0f) {
                lastDx = 0f;
                lastDy = 0f;
                listener.onTilt(0f, 0f);
            }
        }

        @Override
        public void onSensorChanged(SensorEvent e) {
            if (!running || e == null || e.values == null || e.values.length < 2) {
                return;
            }
            float x = e.values[0];
            float y = e.values[1];
            if (!primed) {
                gx = x;
                gy = y;
                bx = x;
                by = y;
                primed = true;
            }
            gx = PlayFxSpec.lowPass(gx, x, 0.25f);
            gy = PlayFxSpec.lowPass(gy, y, 0.25f);
            bx = PlayFxSpec.lowPass(bx, gx, 0.012f);
            by = PlayFxSpec.lowPass(by, gy, 0.012f);
            // device x gravity grows when tilted left: layers drift the way the phone leans
            float dx = -PlayFxSpec.tiltOffset(gx, bx, maxPx);
            float dy = PlayFxSpec.tiltOffset(gy, by, maxPx);
            if (Math.abs(dx - lastDx) >= 0.4f || Math.abs(dy - lastDy) >= 0.4f) {
                lastDx = dx;
                lastDy = dy;
                listener.onTilt(dx, dy);
            }
        }

        @Override
        public void onAccuracyChanged(Sensor sensor, int accuracy) {
        }
    }

    // ------------------------------------------------------------------ download energy ring (notification)

    private static Bitmap logo;
    private static boolean logoFailed = false;

    private static synchronized Bitmap logo(Context ctx, int size) {
        if (logo == null && !logoFailed) {
            java.io.InputStream in = null;
            try {
                in = ctx.getAssets().open("velo_icon.png");
                Bitmap raw = BitmapFactory.decodeStream(in);
                if (raw != null) {
                    logo = Bitmap.createScaledBitmap(raw, size, size, true);
                }
            } catch (java.io.IOException | RuntimeException | OutOfMemoryError e) {
                VeloLog.w("VeloPlayFx", "logo decode failed", e);
                logoFailed = true;
            } finally {
                if (in != null) {
                    try {
                        in.close();
                    } catch (java.io.IOException e) {
                        VeloLog.w("VeloPlayFx", "logo stream close failed", e);
                    }
                }
            }
        }
        return logo;
    }

    /**
     * Large icon for a download notification: the Velo logo inside an energy ring filled to {@code percent}
     * (with a spark at its head); {@code done}: a full ring. Null when effects are off or on failure.
     */
    static Bitmap energyIcon(Context ctx, int percent, boolean done) {
        if (ctx == null || !on(ctx)) {
            return null;
        }
        try {
            int s = 128;
            Bitmap out = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888);
            Canvas c = new Canvas(out);
            float cx = s / 2f;
            float stroke = 9f;
            float rr = s / 2f - stroke;
            Bitmap l = logo(ctx.getApplicationContext(), 84);
            Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
            if (l != null) {
                p.setShader(new BitmapShader(l, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP));
                c.save();
                c.translate(cx - l.getWidth() / 2f, cx - l.getHeight() / 2f);
                c.drawCircle(l.getWidth() / 2f, l.getHeight() / 2f, l.getWidth() / 2f, p);
                c.restore();
                p.setShader(null);
            }
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(stroke);
            p.setStrokeCap(Paint.Cap.ROUND);
            p.setColor(0x33808080);
            RectF arc = new RectF(cx - rr, cx - rr, cx + rr, cx + rr);
            c.drawOval(arc, p);
            float sweep = done ? 360f : PlayFxSpec.ringSweep(percent);
            if (sweep > 0f) {
                SweepGradient g = new SweepGradient(cx, cx, new int[]{0xFF7B5CF0, 0xFF93A9FF, 0xFF38BDF8, 0xFF7B5CF0},
                        null);
                android.graphics.Matrix m = new android.graphics.Matrix();
                m.setRotate(-90f, cx, cx);
                g.setLocalMatrix(m);
                p.setShader(g);
                c.drawArc(arc, -90f, sweep, false, p);
                p.setShader(null);
                if (!done && sweep < 360f) {
                    double a = Math.toRadians(-90f + sweep);
                    float hx = cx + (float) Math.cos(a) * rr;
                    float hy = cx + (float) Math.sin(a) * rr;
                    p.setStyle(Paint.Style.FILL);
                    p.setColor(0x5538BDF8);
                    c.drawCircle(hx, hy, stroke * 1.4f, p);
                    p.setColor(0xFFFFFFFF);
                    c.drawCircle(hx, hy, stroke * 0.45f, p);
                }
            }
            return out;
        } catch (RuntimeException | OutOfMemoryError e) {
            return null;
        }
    }
}
