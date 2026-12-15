package com.velo.browser;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 24dp vector icon engine backed by {@link SvgPathParser} (including elliptical arcs A/a).
 */
public final class VeloIcons {

    // Navigation & toolbar
    public static final String MORE_VERT = "M12 5.2a1.3 1.3 0 1 0 0 2.6 1.3 1.3 0 0 0 0-2.6zM12 10.7a1.3 1.3 0 1 0 0 2.6 1.3 1.3 0 0 0 0-2.6zM12 16.2a1.3 1.3 0 1 0 0 2.6 1.3 1.3 0 0 0 0-2.6z";
    public static final String MENU = "M4 7.2H19.2M4 12H15.4M4 16.8H19.2";
    public static final String BACK = "M19 12H5.6M11.6 6L5.6 12l6 6";
    public static final String FORWARD = "M5 12h13.4M12.4 6l6 6-6 6";
    public static final String HOME = "M4.2 10.3L12 4l7.8 6.3V19a1.2 1.2 0 0 1-1.2 1.2h-4.2v-5.6H9.6v5.6H5.4A1.2 1.2 0 0 1 4.2 19z";
    public static final String TABS = "M8.6 3.4h10.2a1.8 1.8 0 0 1 1.8 1.8v9.4M3.4 8.4h10.4a1.8 1.8 0 0 1 1.8 1.8v8.6a1.8 1.8 0 0 1-1.8 1.8H5.2a1.8 1.8 0 0 1-1.8-1.8z";
    public static final String SEARCH = "M11 3.8a7.2 7.2 0 1 0 0 14.4 7.2 7.2 0 0 0 0-14.4zM16.3 16.3L20.8 20.8";
    public static final String MIC = "M12 3.2c-1.6 0-2.9 1.3-2.9 2.9v5.6c0 1.6 1.3 2.9 2.9 2.9s2.9-1.3 2.9-2.9V6.1C14.9 4.5 13.6 3.2 12 3.2zM5.6 11c0 3.5 2.9 6.4 6.4 6.4s6.4-2.9 6.4-6.4M12 17.4V21M8.6 21h6.8";
    public static final String CLOSE = VeloVideoGlyphs.CLOSE;
    public static final String PLUS = "M12 4.8v14.4M4.8 12h14.4";
    public static final String CHEVRON_UP = "M6 14.5l6-6 6 6";
    public static final String CHEVRON_DOWN = "M6 9.5l6 6 6-6";
    public static final String REFRESH = "M19.4 10.4A7.6 7.6 0 1 0 17.6 17M19.4 5.2v5.2h-5.2";

    // Privacy, media & menu glyphs
    public static final String SHIELD = "M12 3.2l7 2.5v5.5c0 4.5-3.2 7.7-7 9.6-3.8-1.9-7-5.1-7-9.6V5.7zM8.8 11.6l2.3 2.3 4.2-4.6";
    public static final String PLAY = "M8.6 5.6L18.8 12 8.6 18.4z";
    public static final String PAUSE = "M8.8 5.4v13.2M15.2 5.4v13.2";
    public static final String REWIND = "M3.8 12a8.2 8.2 0 1 1 2.4 5.8M3.8 5.4v5.4h5.4";
    public static final String FORWARD_10 = "M20.2 12a8.2 8.2 0 1 0-2.4 5.8M20.2 5.4v5.4h-5.4";
    public static final String SUN = "M12 8.2a3.8 3.8 0 1 0 0 7.6 3.8 3.8 0 0 0 0-7.6zM12 2.8v2M12 19.2v2M2.8 12h2M19.2 12h2M5.5 5.5l1.4 1.4M17.1 17.1l1.4 1.4M18.5 5.5l-1.4 1.4M6.9 17.1l-1.4 1.4";
    public static final String VOLUME = "M4.4 9.6h3.2L12 6.2v11.6L7.6 14.4H4.4zM15.6 9.4a3.8 3.8 0 0 1 0 5.2M18.2 6.8a7.4 7.4 0 0 1 0 10.4";
    public static final String ASPECT = "M3.6 5.6h16.8v12.8H3.6zM7 9.2h4.4v3.2H7zM14.4 14.6h2.8";
    public static final String SPEED = "M4.4 17.2a8 8 0 1 1 15.2 0M12 12.6l3.2-3.2M11.9 17.2h.2";
    public static final String VIDEO = "M3.6 6.2a1.6 1.6 0 0 1 1.6-1.6h13.6a1.6 1.6 0 0 1 1.6 1.6v11.6a1.6 1.6 0 0 1-1.6 1.6H5.2a1.6 1.6 0 0 1-1.6-1.6zM10 9.4l5.2 2.6-5.2 2.6z";
    public static final String LOCK = "M7.6 10.2V8a4.4 4.4 0 0 1 8.8 0v2.2M5.8 10.2h12.4a1.4 1.4 0 0 1 1.4 1.4v7.2a1.4 1.4 0 0 1-1.4 1.4H5.8a1.4 1.4 0 0 1-1.4-1.4v-7.2a1.4 1.4 0 0 1 1.4-1.4zM12 13.8v2.4";
    public static final String UNLOCK = "M7.6 10.2V8a4.4 4.4 0 0 1 8.4-1.6M5.8 10.2h12.4a1.4 1.4 0 0 1 1.4 1.4v7.2a1.4 1.4 0 0 1-1.4 1.4H5.8a1.4 1.4 0 0 1-1.4-1.4v-7.2a1.4 1.4 0 0 1 1.4-1.4zM12 13.8v2.4";
    public static final String WARNING = "M12 4L2.8 19.6h18.4zM12 10.2v4.6M12 17.4h.1";
    public static final String GLOBE = "M12 3.4a8.6 8.6 0 1 0 0 17.2 8.6 8.6 0 0 0 0-17.2zM3.6 12h16.8M12 3.6c2.8 3.4 2.8 13.4 0 16.8M12 3.6c-2.8 3.4-2.8 13.4 0 16.8";
    public static final String DOWNLOAD = VeloVideoGlyphs.DOWNLOAD;
    public static final String SHARE = "M17.4 8.6a3 3 0 1 0 0-6 3 3 0 0 0 0 6zM6.6 15a3 3 0 1 0 0-6 3 3 0 0 0 0 6zM17.4 21.4a3 3 0 1 0 0-6 3 3 0 0 0 0 6zM9.3 10.8l5.4-3M9.3 13.2l5.4 3";
    public static final String STAR = "M12 3.6l2.6 5.3 5.8.8-4.2 4.1 1 5.8-5.2-2.7-5.2 2.7 1-5.8-4.2-4.1 5.8-.8z";
    public static final String CLOCK = "M12 3.6a8.4 8.4 0 1 0 0 16.8 8.4 8.4 0 0 0 0-16.8zM12 7.2V12l3.4 2";
    public static final String MOON = "M20.2 14.6A8.6 8.6 0 0 1 9.4 3.8 8.6 8.6 0 1 0 20.2 14.6z";
    public static final String INCOGNITO = "M4 10.5h16M6.5 10.5L8.4 5h7.2l1.9 5.5M8.2 15.5a2.6 2.6 0 1 0 0 5.2 2.6 2.6 0 0 0 0-5.2zM15.8 15.5a2.6 2.6 0 1 0 0 5.2 2.6 2.6 0 0 0 0-5.2zM10.8 18h2.4";
    public static final String GHOST = "M5.4 19.8V9.4a6.6 6.6 0 0 1 13.2 0v10.4l-2.4-1.8-2.4 1.8-2.4-1.8-2.4 1.8zM9.4 10.4h.1M14.5 10.4h.1";
    public static final String MONITOR = VeloVideoGlyphs.MONITOR;
    public static final String PIP = VeloVideoGlyphs.PIP_WINDOW;
    public static final String BOOKMARK = "M6.4 3.8h11.2v16.4L12 16.4l-5.6 3.8z";
    public static final String INFO = "M12 3.6a8.4 8.4 0 1 0 0 16.8 8.4 8.4 0 0 0 0-16.8zM12 10.8v5.6M12 7.6h.1";
    public static final String FIND = "M4 6.5h11M4 11.5h7M4 16.5h7M16.2 12.2a3.4 3.4 0 1 0 0 6.8 3.4 3.4 0 0 0 0-6.8zM18.8 18.2l2.4 2.4";
    public static final String DNS = "M4 6h16v4.5H4zM4 13.5h16V18H4zM7.2 8.2h.2M7.2 15.7h.2";
    public static final String DELETE = "M5 7h14M9.2 7V4.8h5.6V7M7.2 7l.8 12.4h8L16.8 7";
    public static final String COPY = "M8.8 8.8h10.4v11.4H8.8zM5.2 15.2H4.4V4.2h10.4v1.4";
    public static final String SETTINGS = "M12 8.4a3.6 3.6 0 1 0 0 7.2 3.6 3.6 0 0 0 0-7.2zM19.2 12c0-.5-.1-1-.2-1.4l2-1.5-2-3.4-2.4 1a7.8 7.8 0 0 0-2.4-1.4L13.8 3h-3.6l-.4 2.3c-.9.3-1.7.8-2.4 1.4l-2.4-1-2 3.4 2 1.5c-.1.4-.2.9-.2 1.4s.1 1 .2 1.4l-2 1.5 2 3.4 2.4-1c.7.6 1.5 1.1 2.4 1.4l.4 2.3h3.6l.4-2.3c.9-.3 1.7-.8 2.4-1.4l2.4 1 2-3.4-2-1.5c.1-.4.2-.9.2-1.4z";
    public static final String CHECK = "M5 12.4l4.2 4.2L19 6.8";
    public static final String POWER = "M12 3.4v8.2M6.4 6.6a7.5 7.5 0 1 0 11.2 0";
    public static final String FULLSCREEN = VeloVideoGlyphs.FULLSCREEN;
    public static final String ROTATE = VeloVideoGlyphs.ROTATE;
    public static final String EXTERNAL = VeloVideoGlyphs.EXTERNAL;
    /** 1.1.8 Gemini sparkle and send arrow. */
    /** 1.2.3 Trợ lý Velo: a sparkle with a small companion star. */
    /** 1.2.3 assistant actions: handset, chat bubble, camera. */
    public static final String PHONE = "M6.6 3.6h2.9l1.4 4.1-2 1.4a11.4 11.4 0 0 0 6 6l1.4-2 4.1 1.4v2.9c0 .9-.7 1.6-1.6 1.6A15.6 15.6 0 0 1 5 5.2c0-.9.7-1.6 1.6-1.6z";
    public static final String MESSAGE = "M4.6 5.2h14.8c.7 0 1.2.5 1.2 1.2v9c0 .7-.5 1.2-1.2 1.2H10l-4.4 3.4v-3.4h-1c-.7 0-1.2-.5-1.2-1.2v-9c0-.7.5-1.2 1.2-1.2zM8 10.8h8M8 13.4h5";
    public static final String CAMERA = "M4.4 7.6h3.2l1.6-2.2h5.6l1.6 2.2h3.2c.7 0 1.2.5 1.2 1.2v9c0 .7-.5 1.2-1.2 1.2H4.4c-.7 0-1.2-.5-1.2-1.2v-9c0-.7.5-1.2 1.2-1.2zM12 9.8a3.4 3.4 0 1 0 0 6.8 3.4 3.4 0 0 0 0-6.8z";
    public static final String ASSISTANT = "M10.5 3C11 7.6 13 9.5 17.5 10 13 10.5 11 12.4 10.5 17 10 12.4 8 10.5 3.5 10 8 9.5 10 7.6 10.5 3z"
            + "M18 14.6C18.2 16.8 19 17.6 21.2 17.8 19 18 18.2 18.8 18 21 17.8 18.8 17 18 14.8 17.8 17 17.6 17.8 16.8 18 14.6z";
    public static final String SPARK = "M12 3.2C12.6 8.3 15.7 11.4 20.8 12 15.7 12.6 12.6 15.7 12 20.8 11.4 15.7 8.3 12.6 3.2 12 8.3 11.4 11.4 8.3 12 3.2z";
    /** 1.1.8: page with sound waves ("Đọc to trang"). */
    public static final String READ_ALOUD = "M4.5 4.5h8.5v15H4.5zM7.3 8.6h3M7.3 12h3M7.3 15.4h2M16 9.4a3.8 3.8 0 0 1 0 5.2M18.6 6.8a7.4 7.4 0 0 1 0 10.4";
    public static final String SEND = "M4 12h13M12.6 6.2l6 5.8-6 5.8";
    public static final String EDIT = "M16.2 3.8l4 4L7.8 20.2H3.8v-4zM13.6 6.4l4 4";
    public static final String TRANSLATE = "M3.8 5.6h9.4M8.5 3.6v2M11.4 5.6c-.9 3.6-3.4 6.4-6.6 8M6.6 8.6c1.2 2.2 3 3.9 5.2 4.8M12.6 20.4l3.8-9.2 3.8 9.2M14 17.2h4.8";
    public static final String BOOK = "M3.8 5.4c2.9-.9 5.8-.5 8.2 1.3v13.1c-2.4-1.8-5.3-2.2-8.2-1.3zM20.2 5.4c-2.9-.9-5.8-.5-8.2 1.3v13.1c2.4-1.8 5.3-2.2 8.2-1.3z";
    public static final String TARGET = "M12 4.6a7.4 7.4 0 1 0 0 14.8 7.4 7.4 0 0 0 0-14.8zM12 2.4v4M12 17.6v4M2.4 12h4M17.6 12h4M12 11.2v1.6";
    public static final String PAGE = "M6.4 3.4h7.4l4.6 4.6v12.6H6.4zM13.6 3.6v4.6h4.6M9.2 13h5.6M9.2 16.4h5.6";
    public static final String USER = "M12 4.4a3.6 3.6 0 1 0 0 7.2 3.6 3.6 0 0 0 0-7.2zM4.8 19.6c0-3.3 3.2-5.8 7.2-5.8s7.2 2.5 7.2 5.8";
    /** 1.2.1: 3-fader graphic equalizer / XDPER DSP audio studio icon. */
    public static final String EQ = "M6 4v6.2M6 14.6V20M12 4v1.8M12 10.2V20M18 4v9.4M18 17.8V20"
            + "M6 10.2a2.2 2.2 0 1 0 0 4.4 2.2 2.2 0 0 0 0-4.4z"
            + "M12 5.8a2.2 2.2 0 1 0 0 4.4 2.2 2.2 0 0 0 0-4.4z"
            + "M18 13.4a2.2 2.2 0 1 0 0 4.4 2.2 2.2 0 0 0 0-4.4z";

    private VeloIcons() {
    }

    public static Map<String, String> allPathsForTest() {
        Map<String, String> m = new LinkedHashMap<String, String>();
        m.put("MORE_VERT", MORE_VERT);
        m.put("MENU", MENU);
        m.put("BACK", BACK);
        m.put("FORWARD", FORWARD);
        m.put("HOME", HOME);
        m.put("TABS", TABS);
        m.put("SEARCH", SEARCH);
        m.put("MIC", MIC);
        m.put("CLOSE", CLOSE);
        m.put("PLUS", PLUS);
        m.put("CHEVRON_UP", CHEVRON_UP);
        m.put("CHEVRON_DOWN", CHEVRON_DOWN);
        m.put("REFRESH", REFRESH);
        m.put("SHIELD", SHIELD);
        m.put("PLAY", PLAY);
        m.put("PAUSE", PAUSE);
        m.put("REWIND", REWIND);
        m.put("FORWARD_10", FORWARD_10);
        m.put("SUN", SUN);
        m.put("VOLUME", VOLUME);
        m.put("ASPECT", ASPECT);
        m.put("SPEED", SPEED);
        m.put("VIDEO", VIDEO);
        m.put("LOCK", LOCK);
        m.put("UNLOCK", UNLOCK);
        m.put("WARNING", WARNING);
        m.put("GLOBE", GLOBE);
        m.put("DOWNLOAD", DOWNLOAD);
        m.put("SHARE", SHARE);
        m.put("TRANSLATE", TRANSLATE);
        m.put("STAR", STAR);
        m.put("CLOCK", CLOCK);
        m.put("MOON", MOON);
        m.put("INCOGNITO", INCOGNITO);
        m.put("GHOST", GHOST);
        m.put("MONITOR", MONITOR);
        m.put("PIP", PIP);
        m.put("BOOKMARK", BOOKMARK);
        m.put("INFO", INFO);
        m.put("FIND", FIND);
        m.put("DNS", DNS);
        m.put("DELETE", DELETE);
        m.put("COPY", COPY);
        m.put("SETTINGS", SETTINGS);
        m.put("CHECK", CHECK);
        m.put("POWER", POWER);
        m.put("FULLSCREEN", FULLSCREEN);
        m.put("ROTATE", ROTATE);
        m.put("EXTERNAL", EXTERNAL);
        m.put("EDIT", EDIT);
        m.put("USER", USER);
        m.put("BOOK", BOOK);
        m.put("TARGET", TARGET);
        m.put("PAGE", PAGE);
        m.put("SPARK", SPARK);
        m.put("SEND", SEND);
        m.put("READ_ALOUD", READ_ALOUD);
        m.put("EQ", EQ);
        m.put("ASSISTANT", ASSISTANT);
        m.put("PHONE", PHONE);
        m.put("MESSAGE", MESSAGE);
        m.put("CAMERA", CAMERA);
        return Collections.unmodifiableMap(m);
    }

    static int[] chipSpecForTest(int chipColor, int iconColor) {
        return new int[]{chipColor, iconColor};
    }

    public static Drawable stroke(Context ctx, String pathData, int sizeDp, int color) {
        return stroke(ctx, pathData, sizeDp, color, 1.85f);
    }

    public static Drawable stroke(Context ctx, String pathData, int sizeDp, int color, float strokeUnits) {
        float density = ctx.getResources().getDisplayMetrics().density;
        int px = Math.max(1, Math.round(sizeDp * density));
        return new StrokePathDrawable(pathData, 24f, 24f, px, px, color, strokeUnits);
    }

    public static Drawable fill(Context ctx, String pathData, int sizeDp, int color) {
        float density = ctx.getResources().getDisplayMetrics().density;
        int px = Math.max(1, Math.round(sizeDp * density));
        return new FillPathDrawable(pathData, 24f, 24f, px, px, color);
    }

    /**
     * Builds a 2-layer icon chip: [0] = rounded background Drawable using {@code chipColor},
     * [1] = crisp foreground {@link StrokePathDrawable} using {@code iconColor}.
     */
    public static Drawable[] chip(Context ctx, String pathData, int sizeDp, int iconColor, int chipColor) {
        float density = ctx.getResources().getDisplayMetrics().density;
        int px = Math.max(1, Math.round(sizeDp * density));
        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.RECTANGLE);
        bg.setColor(chipColor);
        bg.setCornerRadius(px * 0.5f);
        bg.setSize(px, px);
        StrokePathDrawable glyph = new StrokePathDrawable(pathData, 24f, 24f, px, px, iconColor, 1.8f);
        int[] spec = chipSpecForTest(chipColor, iconColor);
        if (spec[0] != chipColor) {
            throw new IllegalStateException("Chip color mismatch");
        }
        return new Drawable[]{bg, glyph};
    }

    public static LayerDrawable chipLayer(Context ctx, String pathData, int boxSizeDp, int insetDp, int iconColor, int chipColor) {
        Drawable[] layers = chip(ctx, pathData, boxSizeDp, iconColor, chipColor);
        LayerDrawable ld = new LayerDrawable(layers);
        int ins = Math.round(insetDp * ctx.getResources().getDisplayMetrics().density);
        ld.setLayerInset(1, ins, ins, ins, ins);
        return ld;
    }

    public static Bitmap renderBitmap(Context ctx, String pathData, int sizeDp, int color) {
        float density = ctx.getResources().getDisplayMetrics().density;
        int px = Math.max(24, Math.round(sizeDp * density));
        Bitmap bmp = Bitmap.createBitmap(px, px, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(bmp);
        Drawable d = new StrokePathDrawable(pathData, 24f, 24f, px, px, color, 2.0f);
        d.setBounds(0, 0, px, px);
        d.draw(canvas);
        return bmp;
    }

    public static Path buildPath(String pathData) {
        Path p = new Path();
        p.setFillType(Path.FillType.EVEN_ODD);
        List<SvgPathParser.Cmd> cmds = SvgPathParser.parse(pathData);
        for (int i = 0; i < cmds.size(); i++) {
            SvgPathParser.Cmd c = cmds.get(i);
            switch (c.type) {
                case 'M':
                    p.moveTo(c.args[0], c.args[1]);
                    break;
                case 'L':
                    p.lineTo(c.args[0], c.args[1]);
                    break;
                case 'C':
                    p.cubicTo(c.args[0], c.args[1], c.args[2], c.args[3], c.args[4], c.args[5]);
                    break;
                case 'Q':
                    p.quadTo(c.args[0], c.args[1], c.args[2], c.args[3]);
                    break;
                case 'Z':
                    p.close();
                    break;
                default:
                    break;
            }
        }
        return p;
    }

    private static final class StrokePathDrawable extends Drawable {
        private final Path basePath;
        private final Path scaledPath = new Path();
        private final Matrix matrix = new Matrix();
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final float vpW;
        private final float vpH;
        private final int intrinsicW;
        private final int intrinsicH;
        private final float strokeUnits;

        StrokePathDrawable(String pathData, float vpW, float vpH, int w, int h, int color, float strokeUnits) {
            this.basePath = buildPath(pathData);
            this.vpW = vpW;
            this.vpH = vpH;
            this.intrinsicW = w;
            this.intrinsicH = h;
            this.strokeUnits = strokeUnits;
            this.paint.setStyle(Paint.Style.STROKE);
            this.paint.setStrokeCap(Paint.Cap.ROUND);
            this.paint.setStrokeJoin(Paint.Join.ROUND);
            this.paint.setColor(color);
            setBounds(0, 0, w, h);
        }

        @Override
        protected void onBoundsChange(Rect bounds) {
            super.onBoundsChange(bounds);
            rebuild(bounds);
        }

        private void rebuild(Rect b) {
            if (b == null || b.width() <= 0 || b.height() <= 0) {
                return;
            }
            matrix.reset();
            float scale = Math.min(b.width() / vpW, b.height() / vpH);
            matrix.setScale(scale, scale);
            matrix.postTranslate(b.left + (b.width() - vpW * scale) / 2f,
                    b.top + (b.height() - vpH * scale) / 2f);
            scaledPath.reset();
            basePath.transform(matrix, scaledPath);
            paint.setStrokeWidth(Math.max(1.2f, strokeUnits * scale));
        }

        @Override
        public void draw(Canvas canvas) {
            if (scaledPath.isEmpty()) {
                rebuild(getBounds());
            }
            canvas.drawPath(scaledPath, paint);
        }

        @Override
        public int getIntrinsicWidth() {
            return intrinsicW;
        }

        @Override
        public int getIntrinsicHeight() {
            return intrinsicH;
        }

        @Override
        public void setAlpha(int alpha) {
            paint.setAlpha(alpha);
            invalidateSelf();
        }

        @Override
        public void setColorFilter(ColorFilter colorFilter) {
            paint.setColorFilter(colorFilter);
            invalidateSelf();
        }

        @Override
        @SuppressWarnings("deprecation")
        public int getOpacity() {
            return PixelFormat.TRANSLUCENT;
        }
    }

    private static final class FillPathDrawable extends Drawable {
        private final Path basePath;
        private final Path scaledPath = new Path();
        private final Matrix matrix = new Matrix();
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final float vpW;
        private final float vpH;
        private final int intrinsicW;
        private final int intrinsicH;

        FillPathDrawable(String pathData, float vpW, float vpH, int w, int h, int color) {
            this.basePath = buildPath(pathData);
            this.vpW = vpW;
            this.vpH = vpH;
            this.intrinsicW = w;
            this.intrinsicH = h;
            this.paint.setStyle(Paint.Style.FILL);
            this.paint.setColor(color);
            setBounds(0, 0, w, h);
        }

        @Override
        protected void onBoundsChange(Rect bounds) {
            super.onBoundsChange(bounds);
            if (bounds == null || bounds.width() <= 0 || bounds.height() <= 0) {
                return;
            }
            matrix.reset();
            float scale = Math.min(bounds.width() / vpW, bounds.height() / vpH);
            matrix.setScale(scale, scale);
            matrix.postTranslate(bounds.left + (bounds.width() - vpW * scale) / 2f,
                    bounds.top + (bounds.height() - vpH * scale) / 2f);
            scaledPath.reset();
            scaledPath.setFillType(Path.FillType.EVEN_ODD);
            basePath.transform(matrix, scaledPath);
        }

        @Override
        public void draw(Canvas canvas) {
            if (scaledPath.isEmpty()) {
                onBoundsChange(getBounds());
            }
            canvas.drawPath(scaledPath, paint);
        }

        @Override
        public int getIntrinsicWidth() {
            return intrinsicW;
        }

        @Override
        public int getIntrinsicHeight() {
            return intrinsicH;
        }

        @Override
        public void setAlpha(int alpha) {
            paint.setAlpha(alpha);
            invalidateSelf();
        }

        @Override
        public void setColorFilter(ColorFilter colorFilter) {
            paint.setColorFilter(colorFilter);
            invalidateSelf();
        }

        @Override
        @SuppressWarnings("deprecation")
        public int getOpacity() {
            return PixelFormat.TRANSLUCENT;
        }
    }
}
