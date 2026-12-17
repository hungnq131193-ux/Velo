package com.velo.browser;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;

/**
 * 1.3.0: per-gesture switches for the fullscreen video players ("Tùy chỉnh các cử chỉ"):
 * swipe sideways to seek, swipe up/down for volume & brightness, touch and hold for 2x.
 * All on by default (the behaviour before 1.3.0).
 */
final class VideoGestures {
    static final String PREFS = "velo_video_gestures";
    static final String KEY_SEEK = "swipe_seek";
    static final String KEY_VERTICAL = "swipe_volume_brightness";
    static final String KEY_HOLD = "hold_fast";

    static final String TITLE = "Tùy chỉnh các cử chỉ";
    static final String LABEL_SEEK = "Vuốt ngang để tua nhanh";
    static final String LABEL_VERTICAL = "Vuốt dọc để điều chỉnh âm lượng & ánh sáng";
    static final String LABEL_HOLD = "Nhấn giữ để phát nhanh 2x";

    /** Hand with a pointing finger and two motion arcs. */
    static final String ICON = "M9.4 11.6V5.4a1.6 1.6 0 0 1 3.2 0v5.2M12.6 10.2V9a1.6 1.6 0 0 1 3.2 0v1.6"
            + "M15.8 10.4a1.6 1.6 0 0 1 3.2 0V15a6.2 6.2 0 0 1-6.2 6.2h-.9a5.6 5.6 0 0 1-4.5-2.3l-3-4.1"
            + "a1.5 1.5 0 0 1 2.3-1.9l2.1 2.2M5.2 6.4a5 5 0 0 1 2.1-3M16.8 3.4a5 5 0 0 1 2 3";

    private VideoGestures() {
    }

    private static SharedPreferences prefs(Context ctx) {
        return ctx.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    static boolean seek(Context ctx) {
        return prefs(ctx).getBoolean(KEY_SEEK, true);
    }

    static boolean vertical(Context ctx) {
        return prefs(ctx).getBoolean(KEY_VERTICAL, true);
    }

    static boolean hold(Context ctx) {
        return prefs(ctx).getBoolean(KEY_HOLD, true);
    }

    static void set(Context ctx, String key, boolean on) {
        prefs(ctx).edit().putBoolean(key, on).apply();
    }

    /**
     * Full-size dim scrim with the centred card; tapping the scrim or OK runs {@code onClose}.
     * The caller adds it on top of the player and removes / hides it in {@code onClose}.
     */
    static FrameLayout buildPanel(final Context ctx, final Runnable onClose) {
        FrameLayout scrim = new FrameLayout(ctx);
        scrim.setBackgroundColor(0x8C000000);
        scrim.setClickable(true);
        scrim.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                onClose.run();
            }
        });

        LinearLayout card = new LinearLayout(ctx);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setClickable(true); // taps on the card never close it
        card.setPadding(dp(ctx, 24), dp(ctx, 22), dp(ctx, 18), dp(ctx, 16));
        card.setBackground(VeloTheme.rounded(ctx, 0xF22A2C31, 28f, 1, 0x22FFFFFF));
        card.setElevation(dp(ctx, 12));

        TextView title = new TextView(ctx);
        title.setText(TITLE);
        title.setTextColor(Color.WHITE);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f);
        title.setTypeface(VeloTheme.medium());
        title.setPadding(0, 0, 0, dp(ctx, 10));
        card.addView(title);

        card.addView(row(ctx, LABEL_SEEK, KEY_SEEK, seek(ctx)));
        card.addView(row(ctx, LABEL_VERTICAL, KEY_VERTICAL, vertical(ctx)));
        card.addView(row(ctx, LABEL_HOLD, KEY_HOLD, hold(ctx)));

        TextView ok = new TextView(ctx);
        ok.setText("OK");
        ok.setTextColor(0xFF0B1A12);
        ok.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f);
        ok.setTypeface(VeloTheme.medium());
        ok.setGravity(Gravity.CENTER);
        ok.setMinWidth(dp(ctx, 84));
        ok.setPadding(dp(ctx, 22), 0, dp(ctx, 22), 0);
        ok.setBackground(VeloTheme.rounded(ctx, VeloTheme.DARK_ACCENT, 999f, 0, 0));
        ok.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                onClose.run();
            }
        });
        LinearLayout.LayoutParams olp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(ctx, 44));
        olp.gravity = Gravity.END;
        olp.topMargin = dp(ctx, 14);
        card.addView(ok, olp);

        ScrollView scroll = new ScrollView(ctx);
        scroll.setFillViewport(false);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.addView(card);
        int maxW = Math.min(dp(ctx, 560), ctx.getResources().getDisplayMetrics().widthPixels - dp(ctx, 32));
        FrameLayout.LayoutParams clp = new FrameLayout.LayoutParams(maxW,
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER);
        clp.topMargin = dp(ctx, 16);
        clp.bottomMargin = dp(ctx, 16);
        scrim.addView(scroll, clp);
        return scrim;
    }

    private static View row(final Context ctx, String label, final String key, boolean on) {
        LinearLayout row = new LinearLayout(ctx);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(dp(ctx, 56));
        row.setPadding(0, dp(ctx, 4), 0, dp(ctx, 4));
        row.setBackground(VeloTheme.ripple(ctx, Color.TRANSPARENT, 12f, true));
        TextView t = new TextView(ctx);
        t.setText(label);
        t.setTextColor(0xFFE8EAED);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f);
        t.setTypeface(VeloTheme.regular());
        row.addView(t, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        final Switch sw = new Switch(ctx);
        sw.setChecked(on);
        sw.setContentDescription(label);
        int acc = VeloTheme.DARK_ACCENT;
        int[][] st = {{android.R.attr.state_checked}, {}};
        sw.setThumbTintList(new ColorStateList(st, new int[]{acc, 0xFFB9BDC7}));
        sw.setTrackTintList(new ColorStateList(st, new int[]{(acc & 0x00FFFFFF) | 0x77000000, 0xFF4A4D55}));
        sw.setOnCheckedChangeListener(new android.widget.CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(android.widget.CompoundButton b, boolean checked) {
                set(ctx, key, checked);
            }
        });
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        slp.leftMargin = dp(ctx, 16);
        row.addView(sw, slp);
        row.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                sw.setChecked(!sw.isChecked());
            }
        });
        return row;
    }

    private static int dp(Context ctx, float v) {
        return VeloTheme.dp(ctx, v);
    }
}
