package com.velo.browser;

import android.content.Context;
import android.graphics.Color;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

/** The strip under the address bar while a page is shown translated: status, "Ngôn ngữ", "Bản gốc". */
final class TranslateBar extends LinearLayout {

    interface Listener {
        void onPickLanguage();

        void onShowOriginal();
    }

    private final ImageView icon;
    private final TextView text;
    private final TextView langBtn;
    private final TextView origBtn;

    TranslateBar(Context ctx, final Listener listener) {
        super(ctx);
        setTag("velo_translate_bar");
        setOrientation(HORIZONTAL);
        setGravity(Gravity.CENTER_VERTICAL);
        setMinimumHeight(dp(44));
        setPadding(dp(14), dp(4), dp(6), dp(4));
        setVisibility(GONE);

        icon = new ImageView(ctx);
        addView(icon, new LayoutParams(dp(20), dp(20)));

        text = VeloTheme.text(ctx, "", 13.5f, VeloTheme.textPrimary(ctx, false), true);
        text.setSingleLine(true);
        text.setEllipsize(TextUtils.TruncateAt.END);
        text.setPadding(dp(10), 0, dp(6), 0);
        addView(text, new LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        langBtn = VeloTheme.text(ctx, "Ngôn ngữ", 13f, VeloTheme.accent(ctx, false), true);
        langBtn.setPadding(dp(10), dp(7), dp(10), dp(7));
        langBtn.setOnClickListener(new OnClickListener() {
            @Override
            public void onClick(View v) {
                listener.onPickLanguage();
            }
        });
        addView(langBtn);

        origBtn = VeloTheme.text(ctx, "Bản gốc", 13f, VeloTheme.accent(ctx, false), true);
        origBtn.setPadding(dp(10), dp(7), dp(10), dp(7));
        origBtn.setOnClickListener(new OnClickListener() {
            @Override
            public void onClick(View v) {
                listener.onShowOriginal();
            }
        });
        addView(origBtn);
    }

    void applyTheme(boolean incognito) {
        Context ctx = getContext();
        boolean dark = VeloTheme.isDark(ctx, incognito);
        int accent = VeloTheme.accent(ctx, incognito);
        VeloGlass.room(this, incognito).from(0f, 140f).plain(VeloTheme.accentSoft(ctx, incognito));
        text.setTextColor(VeloTheme.textPrimary(ctx, incognito));
        icon.setImageDrawable(VeloIcons.stroke(ctx, VeloIcons.TRANSLATE, 20, accent));
        langBtn.setTextColor(accent);
        origBtn.setTextColor(accent);
        langBtn.setBackground(VeloTheme.ripple(ctx, VeloTheme.lit(ctx, VeloTheme.accentSoft(ctx, incognito)), VeloGlass.pick(ctx, 17f, 14f), dark));
        origBtn.setBackground(VeloTheme.ripple(ctx, VeloTheme.lit(ctx, VeloTheme.accentSoft(ctx, incognito)), VeloGlass.pick(ctx, 17f, 14f), dark));
    }

    /** {@code target} null hides the bar; {@code source} null means the translation is still running. */
    void update(String target, String source) {
        boolean show = target != null;
        setVisibility(show ? VISIBLE : GONE);
        if (show) {
            String to = VeloTranslator.labelFor(target);
            text.setText(source != null ? ("Đã dịch sang " + to) : ("Đang dịch sang " + to));
        }
    }

    private int dp(float v) {
        return VeloTheme.dp(getContext(), v);
    }
}
