package com.velo.browser;

import android.content.Context;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Build;
import android.util.TypedValue;
import android.widget.TextView;

/**
 * Material 3 Neutral design tokens (Light, Dark, Incognito).
 * Pure system sans-serif typography; surfaces are flat, or liquid glass when
 * that look is chosen, see {@link VeloGlass}.
 */
public final class VeloTheme {

    // Light tokens (1.0.9 refresh: soft neutral surfaces + indigo accent)
    public static final int LIGHT_BG = 0xFFFFFFFF;
    public static final int LIGHT_TOOLBAR = 0xFFFFFFFF;
    public static final int LIGHT_OMNIBOX = 0xFFEFF1F6;
    public static final int LIGHT_SURFACE = 0xFFF5F6FA;
    public static final int LIGHT_ELEVATED = 0xFFFFFFFF;
    public static final int LIGHT_TEXT = 0xFF17191F;
    public static final int LIGHT_SECONDARY = 0xFF656B78;
    public static final int LIGHT_DIVIDER = 0xFFE7E9EF;
    public static final int LIGHT_ACCENT = 0xFF3557E8;
    public static final int LIGHT_ACCENT_SOFT = 0xFFE4EAFD;

    // Dark tokens
    public static final int DARK_BG = 0xFF121317;
    public static final int DARK_TOOLBAR = 0xFF17181D;
    public static final int DARK_OMNIBOX = 0xFF25272D;
    public static final int DARK_SURFACE = 0xFF1C1E23;
    public static final int DARK_ELEVATED = 0xFF24262C;
    public static final int DARK_TEXT = 0xFFECEDF1;
    public static final int DARK_SECONDARY = 0xFF9EA3AF;
    public static final int DARK_DIVIDER = 0xFF2F3138;
    public static final int DARK_ACCENT = 0xFF93A9FF;
    public static final int DARK_ACCENT_SOFT = 0xFF27315A;

    // Incognito tokens (deep violet-grey)
    public static final int INCOGNITO_BG = 0xFF16141B;
    public static final int INCOGNITO_TOOLBAR = 0xFF1E1B25;
    public static final int INCOGNITO_OMNIBOX = 0xFF2C2836;
    public static final int INCOGNITO_SURFACE = 0xFF231F2B;
    public static final int INCOGNITO_ELEVATED = 0xFF2B2734;

    // On glass: stronger, so that text keeps its contrast over the picture
    static final int GLASS_LIGHT_SECONDARY = 0xFF464C5B;
    static final int GLASS_LIGHT_ACCENT = 0xFF2A48CF;
    static final int GLASS_DARK_SECONDARY = 0xFFC6CBD9;
    static final int GLASS_DARK_ACCENT = 0xFFB3C2FF;

    private static volatile int forcedThemeMode = 0; // 0=System, 1=Light, 2=Dark
    private static volatile Typeface cachedRegular;
    private static volatile Typeface cachedMedium;

    private VeloTheme() {
    }

    public static void setThemeMode(int mode) {
        forcedThemeMode = mode;
    }

    /**
     * Sets status + navigation bar colours and picks dark icons on light backgrounds, so the
     * system bar icons never disappear (white-on-white) in light mode.
     */
    public static void applySystemBars(android.view.Window w, int statusColor, int navColor, boolean darkTheme) {
        if (w == null) {
            return;
        }
        w.addFlags(android.view.WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS);
        w.setStatusBarColor(statusColor);
        w.setNavigationBarColor(navColor);
        // 1.4.2: with a theme chosen in Velo the window itself kept the phone's colour and showed through
        // while the keyboard opened or closed
        w.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(navColor));
        w.getDecorView().setSystemUiVisibility(
                BrowserBarColors.computeBrowserSystemUiFlags(darkTheme, android.os.Build.VERSION.SDK_INT));
    }

    /** Velo's own surfaces. Liquid is one bright look in both themes (1.4.2). */
    public static boolean isDark(Context ctx, boolean incognito) {
        return incognito || !VeloGlass.on(ctx) && isThemeDark(ctx, false);
    }

    /** System dialogs follow the phone's theme: bright ones on the bright look. 0 = as usual. */
    static int dialogTheme(Context ctx) {
        return VeloGlass.on(ctx) && !(ctx instanceof VeloIncognitoActivity) && !(ctx instanceof VeloIncognitoDownloadsActivity)
                && !(ctx instanceof VeloIncognitoReaderActivity) ? android.R.style.Theme_DeviceDefault_Light_Dialog_Alert : 0;
    }

    /** A text field inside such a dialog: made from the same theme, or it writes white on white. */
    static android.widget.EditText dialogField(Context ctx) {
        int theme = dialogTheme(ctx);
        return new android.widget.EditText(theme == 0 ? ctx : new android.view.ContextThemeWrapper(ctx, theme));
    }

    /** The theme itself, which web pages follow in every look. */
    static boolean isThemeDark(Context ctx, boolean incognito) {
        if (incognito || forcedThemeMode == 2) {
            return true;
        }
        if (forcedThemeMode == 1) {
            return false;
        }
        if (ctx == null) {
            return false;
        }
        return (ctx.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                == Configuration.UI_MODE_NIGHT_YES;
    }

    public static int bg(Context ctx, boolean incognito) {
        if (incognito) {
            return INCOGNITO_BG;
        }
        return isDark(ctx, false) ? DARK_BG : LIGHT_BG;
    }

    public static int toolbarBg(Context ctx, boolean incognito) {
        if (incognito) {
            return INCOGNITO_TOOLBAR;
        }
        return isDark(ctx, false) ? DARK_TOOLBAR : LIGHT_TOOLBAR;
    }

    public static int omniboxBg(Context ctx, boolean incognito) {
        if (incognito) {
            return INCOGNITO_OMNIBOX;
        }
        return isDark(ctx, false) ? DARK_OMNIBOX : LIGHT_OMNIBOX;
    }

    public static int surface(Context ctx, boolean incognito) {
        if (incognito) {
            return INCOGNITO_SURFACE;
        }
        return isDark(ctx, false) ? DARK_SURFACE : LIGHT_SURFACE;
    }

    public static int surfaceElevated(Context ctx, boolean incognito) {
        if (incognito) {
            return INCOGNITO_ELEVATED;
        }
        return isDark(ctx, false) ? DARK_ELEVATED : LIGHT_ELEVATED;
    }

    public static int textPrimary(Context ctx, boolean incognito) {
        return isDark(ctx, incognito) ? DARK_TEXT : LIGHT_TEXT;
    }

    public static int textSecondary(Context ctx, boolean incognito) {
        if (VeloGlass.on(ctx)) {
            return isDark(ctx, incognito) ? GLASS_DARK_SECONDARY : GLASS_LIGHT_SECONDARY;
        }
        return isDark(ctx, incognito) ? DARK_SECONDARY : LIGHT_SECONDARY;
    }

    public static int divider(Context ctx, boolean incognito) {
        return isDark(ctx, incognito) ? DARK_DIVIDER : LIGHT_DIVIDER;
    }

    public static int accent(Context ctx, boolean incognito) {
        if (VeloGlass.on(ctx)) {
            return isDark(ctx, incognito) ? GLASS_DARK_ACCENT : GLASS_LIGHT_ACCENT;
        }
        return isDark(ctx, incognito) ? DARK_ACCENT : LIGHT_ACCENT;
    }

    public static int accentSoft(Context ctx, boolean incognito) {
        return isDark(ctx, incognito) ? DARK_ACCENT_SOFT : LIGHT_ACCENT_SOFT;
    }

    public static int dp(Context ctx, float value) {
        return Math.round(value * ctx.getResources().getDisplayMetrics().density);
    }

    public static Typeface regular() {
        Typeface tf = cachedRegular;
        if (tf == null) {
            tf = Typeface.create("sans-serif", Typeface.NORMAL);
            cachedRegular = tf;
        }
        return tf;
    }

    public static Typeface medium() {
        Typeface tf = cachedMedium;
        if (tf == null) {
            tf = Typeface.create("sans-serif-medium", Typeface.NORMAL);
            cachedMedium = tf;
        }
        return tf;
    }

    public static GradientDrawable rounded(Context ctx, int fillColor, float radiusDp, int strokePx, int strokeColor) {
        GradientDrawable gd = new GradientDrawable();
        gd.setShape(GradientDrawable.RECTANGLE);
        gd.setColor(fillColor);
        gd.setCornerRadius(dp(ctx, radiusDp));
        if (strokePx > 0) {
            gd.setStroke(strokePx, strokeColor);
        }
        return gd;
    }

    /** Fill of a control that is bare in the default look and a piece of glass in the liquid one. */
    static int lit(Context ctx, int color) {
        return VeloGlass.on(ctx) ? color : 0;
    }

    /** The line under a header: only the default look has one. */
    static android.view.View hairline(android.widget.LinearLayout column, boolean incognito) {
        Context ctx = column.getContext();
        if (!VeloGlass.on(ctx)) {
            android.view.View line = new android.view.View(ctx);
            line.setBackgroundColor(divider(ctx, incognito));
            column.addView(line, new android.widget.LinearLayout.LayoutParams(
                    android.view.ViewGroup.LayoutParams.MATCH_PARENT, 1));
            return line;
        }
        return null;
    }

    /** Header of a full-screen overlay and the line under it: painted in the default look, see-through on glass. */
    static void header(android.view.View bar, android.view.View line, boolean incognito) {
        Context ctx = bar.getContext();
        if (!VeloGlass.on(ctx)) {
            bar.setBackgroundColor(toolbarBg(ctx, incognito));
            if (line != null) { // null: built in the liquid look, which was switched off in Settings meanwhile
                line.setBackgroundColor(divider(ctx, incognito));
            }
        }
    }

    /** A surface: in the liquid look glass where {@code fillColor} is one of the theme's surface colours, else the plain colour. */
    public static Drawable panel(Context ctx, int fillColor, float radiusDp, int strokePx, int strokeColor) {
        VeloGlass.Pane glass = VeloGlass.on(ctx) ? VeloGlass.forToken(ctx, fillColor, radiusDp) : null;
        if (glass == null) {
            return rounded(ctx, fillColor, radiusDp, strokePx, strokeColor);
        }
        // the glass has its own lit rim: hairlines go, only a real outline (the chosen item) stays
        boolean hairline = strokeColor >>> 24 != 0xFF || strokeColor == LIGHT_DIVIDER || strokeColor == DARK_DIVIDER;
        return strokePx > 0 && !hairline ? glass.outline(strokePx, strokeColor) : glass;
    }

    public static Drawable ripple(Context ctx, int fillColor, float radiusDp, boolean dark) {
        return ripple(ctx, fillColor == 0 ? null : panel(ctx, fillColor, radiusDp, 0, 0), radiusDp, dark);
    }

    static Drawable ripple(Context ctx, Drawable content, float radiusDp, boolean dark) {
        GradientDrawable mask = rounded(ctx, 0xFFFFFFFF, radiusDp, 0, 0);
        int rippleColor = dark ? 0x26FFFFFF : 0x1A1F1F1F;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            return new RippleDrawable(ColorStateList.valueOf(rippleColor), content, mask);
        }
        return content != null ? content : rounded(ctx, 0, radiusDp, 0, 0);
    }

    /** Elevated rounded card: soft shadow via view elevation (no bitmaps, no extra APK weight). */
    public static void card(android.view.View v, int fillColor, float radiusDp, float elevationDp, boolean dark) {
        Context ctx = v.getContext();
        v.setBackground(panel(ctx, fillColor, radiusDp, dark ? 1 : 0, dark ? 0x14FFFFFF : 0));
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            v.setElevation(dp(ctx, elevationDp));
            v.setOutlineProvider(android.view.ViewOutlineProvider.BACKGROUND);
        }
    }

    /** Small iOS/M3-style toggle track + knob drawn with plain shapes. */
    public static android.view.View toggle(Context ctx, boolean on, int accent, int offTrack) {
        android.widget.FrameLayout track = new android.widget.FrameLayout(ctx);
        track.setBackground(rounded(ctx, on ? accent : offTrack, 12f, 0, 0));
        android.view.View knob = new android.view.View(ctx);
        knob.setBackground(rounded(ctx, 0xFFFFFFFF, 9f, 0, 0));
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            knob.setElevation(dp(ctx, 1.5f));
        }
        android.widget.FrameLayout.LayoutParams klp = new android.widget.FrameLayout.LayoutParams(
                dp(ctx, 18), dp(ctx, 18), android.view.Gravity.CENTER_VERTICAL
                | (on ? android.view.Gravity.END : android.view.Gravity.START));
        klp.leftMargin = dp(ctx, 3);
        klp.rightMargin = dp(ctx, 3);
        track.addView(knob, klp);
        track.setLayoutParams(new android.widget.LinearLayout.LayoutParams(dp(ctx, 42), dp(ctx, 24)));
        return track;
    }

    /** Vertical two-stop gradient (hero banners, brand wordmark backdrop). */
    public static GradientDrawable gradient(int top, int bottom, float radiusPx) {
        GradientDrawable gd = new GradientDrawable(GradientDrawable.Orientation.TL_BR, new int[]{top, bottom});
        gd.setCornerRadius(radiusPx);
        return gd;
    }

    public static TextView text(Context ctx, String str, float sp, int color, boolean mediumWeight) {
        TextView tv = new TextView(ctx);
        tv.setText(str);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        tv.setTextColor(color);
        tv.setTypeface(mediumWeight ? medium() : regular());
        tv.setIncludeFontPadding(false);
        return tv;
    }
}
