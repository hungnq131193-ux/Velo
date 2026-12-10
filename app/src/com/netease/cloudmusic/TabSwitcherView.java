package com.netease.cloudmusic;

import android.content.Context;
import android.graphics.Bitmap;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.util.List;

/**
 * Full-screen 2-column Card-Grid Tab Switcher with live Bitmap tab thumbnails,
 * Normal / Incognito mode switcher, quick + New Tab, individual card close, and Close All.
 */
public final class TabSwitcherView extends LinearLayout {

    public static final class TabCardModel {
        public final int index;
        public final String title;
        public final String url;
        public final Bitmap thumbnail;
        public final boolean selected;

        public TabCardModel(int index, String title, String url, Bitmap thumbnail, boolean selected) {
            this.index = index;
            this.title = title != null ? title : "";
            this.url = url != null ? url : "";
            this.thumbnail = thumbnail;
            this.selected = selected;
        }
    }

    public interface Listener {
        void onSelectTab(int index);
        void onCloseTab(int index);
        void onNewTab();
        void onSwitchBrowserMode(boolean targetIncognito);
        void onCloseAllTabs();
        void onDismissSwitcher();
    }

    private final boolean incognito;
    private final Listener listener;
    private final LinearLayout topHeader;
    private final LinearLayout newTabBtn;
    private final ImageView plusIcon;
    private final TextView newLbl;
    private final LinearLayout segWrap;
    private final ImageView closeAllBtn;
    private final ImageView doneBtn;
    private final View dividerLine;
    private final LinearLayout gridRowsContainer;
    private final TextView normalSegment;
    private final TextView incognitoSegment;

    public TabSwitcherView(Context ctx, final boolean incognito, final Listener listener) {
        super(ctx);
        this.incognito = incognito;
        this.listener = listener;
        setOrientation(VERTICAL);
        setTag("velo_tab_switcher_overlay");
        setClickable(true);
        setFocusable(true);
        setBackgroundColor(VeloTheme.bg(ctx, incognito));

        boolean dark = VeloTheme.isDark(ctx, incognito);

        // Top 56dp header bar
        topHeader = new LinearLayout(ctx);
        topHeader.setOrientation(HORIZONTAL);
        topHeader.setGravity(Gravity.CENTER_VERTICAL);
        topHeader.setMinimumHeight(VeloTheme.dp(ctx, 56));
        topHeader.setPadding(VeloTheme.dp(ctx, 10), VeloTheme.dp(ctx, 6),
                VeloTheme.dp(ctx, 10), VeloTheme.dp(ctx, 6));
        topHeader.setBackgroundColor(VeloTheme.toolbarBg(ctx, incognito));

        // Left: "+ Tab mới" button
        newTabBtn = new LinearLayout(ctx);
        newTabBtn.setOrientation(HORIZONTAL);
        newTabBtn.setGravity(Gravity.CENTER_VERTICAL);
        newTabBtn.setPadding(VeloTheme.dp(ctx, 12), VeloTheme.dp(ctx, 8),
                VeloTheme.dp(ctx, 14), VeloTheme.dp(ctx, 8));
        newTabBtn.setBackground(VeloTheme.ripple(ctx, VeloTheme.omniboxBg(ctx, incognito), 20f, dark));
        newTabBtn.setContentDescription("Mở tab mới");
        plusIcon = new ImageView(ctx);
        plusIcon.setImageDrawable(VeloIcons.stroke(ctx, VeloIcons.PLUS, 18, VeloTheme.textPrimary(ctx, incognito)));
        newTabBtn.addView(plusIcon, new LayoutParams(VeloTheme.dp(ctx, 18), VeloTheme.dp(ctx, 18)));
        newLbl = VeloTheme.text(ctx, "Tab mới", 13.5f, VeloTheme.textPrimary(ctx, incognito), true);
        newLbl.setPadding(VeloTheme.dp(ctx, 6), 0, 0, 0);
        newTabBtn.addView(newLbl);
        newTabBtn.setOnClickListener(new OnClickListener() {
            @Override
            public void onClick(View v) {
                if (listener != null) listener.onNewTab();
            }
        });
        topHeader.addView(newTabBtn);

        topHeader.addView(new View(ctx), new LayoutParams(0, 1, 1f));

        // Center: Segmented [ Thường | Ẩn danh ] switcher
        segWrap = new LinearLayout(ctx);
        segWrap.setOrientation(HORIZONTAL);
        segWrap.setPadding(VeloTheme.dp(ctx, 3), VeloTheme.dp(ctx, 3),
                VeloTheme.dp(ctx, 3), VeloTheme.dp(ctx, 3));
        segWrap.setBackground(VeloTheme.rounded(ctx, VeloTheme.omniboxBg(ctx, incognito), 20f, 0, 0));

        normalSegment = VeloTheme.text(ctx, "Thường", 13f,
                !incognito ? VeloTheme.accent(ctx, false) : VeloTheme.textSecondary(ctx, true), true);
        normalSegment.setPadding(VeloTheme.dp(ctx, 12), VeloTheme.dp(ctx, 6),
                VeloTheme.dp(ctx, 12), VeloTheme.dp(ctx, 6));
        if (!incognito) {
            normalSegment.setBackground(VeloTheme.rounded(ctx, VeloTheme.surfaceElevated(ctx, false), 17f, 0, 0));
        }
        normalSegment.setOnClickListener(new OnClickListener() {
            @Override
            public void onClick(View v) {
                if (incognito && listener != null) {
                    listener.onSwitchBrowserMode(false);
                }
            }
        });
        segWrap.addView(normalSegment);

        incognitoSegment = VeloTheme.text(ctx, "Ẩn danh", 13f,
                incognito ? VeloTheme.DARK_ACCENT : VeloTheme.textSecondary(ctx, false), true);
        incognitoSegment.setPadding(VeloTheme.dp(ctx, 12), VeloTheme.dp(ctx, 6),
                VeloTheme.dp(ctx, 12), VeloTheme.dp(ctx, 6));
        if (incognito) {
            incognitoSegment.setBackground(VeloTheme.rounded(ctx, VeloTheme.INCOGNITO_SURFACE, 17f, 0, 0));
        }
        incognitoSegment.setOnClickListener(new OnClickListener() {
            @Override
            public void onClick(View v) {
                if (!incognito && listener != null) {
                    listener.onSwitchBrowserMode(true);
                }
            }
        });
        segWrap.addView(incognitoSegment);
        topHeader.addView(segWrap);

        topHeader.addView(new View(ctx), new LayoutParams(0, 1, 1f));

        // Right: Close All + Dismiss
        closeAllBtn = new ImageView(ctx);
        closeAllBtn.setImageDrawable(VeloIcons.stroke(ctx, VeloIcons.DELETE, 19, VeloTheme.textSecondary(ctx, incognito)));
        int cp = VeloTheme.dp(ctx, 10);
        closeAllBtn.setPadding(cp, cp, cp, cp);
        closeAllBtn.setContentDescription("Đóng tất cả các tab");
        closeAllBtn.setOnClickListener(new OnClickListener() {
            @Override
            public void onClick(View v) {
                if (listener != null) listener.onCloseAllTabs();
            }
        });
        topHeader.addView(closeAllBtn, new LayoutParams(VeloTheme.dp(ctx, 40), VeloTheme.dp(ctx, 40)));

        doneBtn = new ImageView(ctx);
        doneBtn.setImageDrawable(VeloIcons.stroke(ctx, VeloIcons.CLOSE, 20, VeloTheme.textPrimary(ctx, incognito)));
        doneBtn.setPadding(cp, cp, cp, cp);
        doneBtn.setContentDescription("Đóng trình chuyển tab");
        doneBtn.setOnClickListener(new OnClickListener() {
            @Override
            public void onClick(View v) {
                if (listener != null) listener.onDismissSwitcher();
            }
        });
        topHeader.addView(doneBtn, new LayoutParams(VeloTheme.dp(ctx, 40), VeloTheme.dp(ctx, 40)));

        addView(topHeader);

        dividerLine = new View(ctx);
        dividerLine.setBackgroundColor(VeloTheme.divider(ctx, incognito));
        addView(dividerLine, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1));

        ScrollView scroll = new ScrollView(ctx);
        scroll.setFillViewport(true);
        gridRowsContainer = new LinearLayout(ctx);
        gridRowsContainer.setOrientation(VERTICAL);
        int gp = VeloTheme.dp(ctx, 10);
        gridRowsContainer.setPadding(gp, gp, gp, VeloTheme.dp(ctx, 24));
        scroll.addView(gridRowsContainer);
        addView(scroll, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
    }

    public void applyTheme() {
        Context ctx = getContext();
        boolean dark = VeloTheme.isDark(ctx, incognito);
        setBackgroundColor(VeloTheme.bg(ctx, incognito));
        topHeader.setBackgroundColor(VeloTheme.toolbarBg(ctx, incognito));
        dividerLine.setBackgroundColor(VeloTheme.divider(ctx, incognito));
        newTabBtn.setBackground(VeloTheme.ripple(ctx, VeloTheme.omniboxBg(ctx, incognito), 20f, dark));
        plusIcon.setImageDrawable(VeloIcons.stroke(ctx, VeloIcons.PLUS, 18, VeloTheme.textPrimary(ctx, incognito)));
        newLbl.setTextColor(VeloTheme.textPrimary(ctx, incognito));
        segWrap.setBackground(VeloTheme.rounded(ctx, VeloTheme.omniboxBg(ctx, incognito), 20f, 0, 0));
        normalSegment.setTextColor(!incognito ? VeloTheme.accent(ctx, false) : VeloTheme.textSecondary(ctx, true));
        if (!incognito) {
            normalSegment.setBackground(VeloTheme.rounded(ctx, VeloTheme.surfaceElevated(ctx, false), 17f, 0, 0));
        }
        incognitoSegment.setTextColor(incognito ? VeloTheme.DARK_ACCENT : VeloTheme.textSecondary(ctx, false));
        closeAllBtn.setImageDrawable(VeloIcons.stroke(ctx, VeloIcons.DELETE, 19, VeloTheme.textSecondary(ctx, incognito)));
        doneBtn.setImageDrawable(VeloIcons.stroke(ctx, VeloIcons.CLOSE, 20, VeloTheme.textPrimary(ctx, incognito)));
    }

    public void renderTabs(List<TabCardModel> tabs) {
        applyTheme();
        Context ctx = getContext();
        gridRowsContainer.removeAllViews();
        if (tabs == null || tabs.isEmpty()) {
            return;
        }
        if (!incognito) {
            normalSegment.setText("Thường (" + tabs.size() + ")");
        } else {
            incognitoSegment.setText("Ẩn danh (" + tabs.size() + ")");
        }

        LinearLayout currentRow = null;
        for (int i = 0; i < tabs.size(); i++) {
            if (i % 2 == 0) {
                currentRow = new LinearLayout(ctx);
                currentRow.setOrientation(HORIZONTAL);
                LayoutParams rlp = new LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                if (i > 0) {
                    rlp.topMargin = VeloTheme.dp(ctx, 10);
                }
                gridRowsContainer.addView(currentRow, rlp);
            }
            View card = buildTabCard(ctx, tabs.get(i));
            LayoutParams clp = new LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            if (i % 2 == 0) {
                clp.rightMargin = VeloTheme.dp(ctx, 5);
            } else {
                clp.leftMargin = VeloTheme.dp(ctx, 5);
            }
            currentRow.addView(card, clp);
        }
        if (tabs.size() % 2 == 1 && currentRow != null) {
            View placeholder = new View(ctx);
            LayoutParams plp = new LayoutParams(0, 1, 1f);
            plp.leftMargin = VeloTheme.dp(ctx, 5);
            currentRow.addView(placeholder, plp);
        }
    }

    private View buildTabCard(Context ctx, final TabCardModel model) {
        int strokeW = model.selected ? VeloTheme.dp(ctx, 2) : 1;
        int strokeC = model.selected
                ? VeloTheme.accent(ctx, incognito)
                : VeloTheme.divider(ctx, incognito);

        LinearLayout card = new LinearLayout(ctx);
        card.setOrientation(VERTICAL);
        card.setBackground(VeloTheme.rounded(ctx, VeloTheme.surface(ctx, incognito), 14f, strokeW, strokeC));
        card.setPadding(VeloTheme.dp(ctx, 4), VeloTheme.dp(ctx, 2),
                VeloTheme.dp(ctx, 4), VeloTheme.dp(ctx, 6));

        // Card header: [Globe/Incognito] [Title] [x]
        LinearLayout head = new LinearLayout(ctx);
        head.setOrientation(HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.setMinimumHeight(VeloTheme.dp(ctx, 34));
        head.setPadding(VeloTheme.dp(ctx, 6), 0, VeloTheme.dp(ctx, 2), 0);

        ImageView fav = new ImageView(ctx);
        fav.setImageDrawable(VeloIcons.stroke(ctx,
                incognito ? VeloIcons.INCOGNITO : VeloIcons.GLOBE, 15,
                VeloTheme.textSecondary(ctx, incognito)));
        head.addView(fav, new LayoutParams(VeloTheme.dp(ctx, 15), VeloTheme.dp(ctx, 15)));

        String displayTitle = !TextUtils.isEmpty(model.title) ? model.title
                : (model.url.startsWith("velo://") ? "Tab mới" : UrlClassifier.formatDisplayHost(model.url));
        TextView titleTv = VeloTheme.text(ctx, displayTitle, 12.5f,
                VeloTheme.textPrimary(ctx, incognito), true);
        titleTv.setSingleLine(true);
        titleTv.setEllipsize(TextUtils.TruncateAt.END);
        titleTv.setPadding(VeloTheme.dp(ctx, 6), 0, VeloTheme.dp(ctx, 4), 0);
        head.addView(titleTv, new LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        ImageView closeBtn = new ImageView(ctx);
        closeBtn.setImageDrawable(VeloIcons.stroke(ctx, VeloIcons.CLOSE, 15,
                VeloTheme.textSecondary(ctx, incognito)));
        int cp = VeloTheme.dp(ctx, 7);
        closeBtn.setPadding(cp, cp, cp, cp);
        closeBtn.setContentDescription("Đóng tab " + displayTitle);
        closeBtn.setOnClickListener(new OnClickListener() {
            @Override
            public void onClick(View v) {
                if (listener != null) listener.onCloseTab(model.index);
            }
        });
        head.addView(closeBtn, new LayoutParams(VeloTheme.dp(ctx, 30), VeloTheme.dp(ctx, 30)));
        card.addView(head);

        // Card thumbnail preview
        int thumbH = VeloTheme.dp(ctx, 154);
        if (model.thumbnail != null && !model.thumbnail.isRecycled()) {
            ImageView preview = new ImageView(ctx);
            preview.setImageBitmap(model.thumbnail);
            preview.setScaleType(ImageView.ScaleType.CENTER_CROP);
            preview.setBackground(VeloTheme.rounded(ctx, VeloTheme.bg(ctx, incognito), 10f, 0, 0));
            preview.setClipToOutline(true);
            card.addView(preview, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, thumbH));
        } else {
            LinearLayout fallback = new LinearLayout(ctx);
            fallback.setOrientation(VERTICAL);
            fallback.setGravity(Gravity.CENTER);
            fallback.setBackground(VeloTheme.rounded(ctx, VeloTheme.bg(ctx, incognito), 10f, 0, 0));
            TextView hostLbl = VeloTheme.text(ctx,
                    model.url.startsWith("velo://") ? "Velo" : UrlClassifier.formatDisplayHost(model.url),
                    15f, VeloTheme.textSecondary(ctx, incognito), true);
            fallback.addView(hostLbl);
            card.addView(fallback, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, thumbH));
        }

        card.setOnClickListener(new OnClickListener() {
            @Override
            public void onClick(View v) {
                if (listener != null) listener.onSelectTab(model.index);
            }
        });
        return card;
    }
}
