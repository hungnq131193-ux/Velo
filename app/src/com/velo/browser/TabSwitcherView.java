package com.velo.browser;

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
        public final String id;
        public final int index;
        public final String title;
        public final String url;
        public final Bitmap thumbnail;
        /** Bumped whenever the thumbnail pixels change (the Bitmap object is reused). */
        public final long thumbVersion;
        public final boolean selected;
        /** Page colour of the tab (0 = none), for the selected card's light rim. */
        public final int tint;
        /** Site icon (may be null): shown in the card header and on the placeholder. */
        public final Bitmap favicon;
        /** (1.1.6) The tab's page is asleep (released to save memory): muted preview + moon badge. */
        public boolean sleeping;

        public TabCardModel(int index, String title, String url, Bitmap thumbnail, boolean selected) {
            this(String.valueOf(index), index, title, url, thumbnail, 0L, selected);
        }

        public TabCardModel(String id, int index, String title, String url, Bitmap thumbnail,
                            long thumbVersion, boolean selected) {
            this(id, index, title, url, thumbnail, thumbVersion, selected, 0);
        }

        public TabCardModel(String id, int index, String title, String url, Bitmap thumbnail,
                            long thumbVersion, boolean selected, int tint) {
            this(id, index, title, url, thumbnail, thumbVersion, selected, tint, null);
        }

        public TabCardModel(String id, int index, String title, String url, Bitmap thumbnail,
                            long thumbVersion, boolean selected, int tint, Bitmap favicon) {
            this.favicon = favicon;
            this.tint = tint;
            this.id = id != null ? id : String.valueOf(index);
            this.index = index;
            this.title = title != null ? title : "";
            this.url = url != null ? url : "";
            this.thumbnail = thumbnail;
            this.thumbVersion = thumbVersion;
            this.selected = selected;
        }
    }

    /** Pure diff helper (unit-tested): ids to remove from the current card set. */
    public static java.util.Set<String> staleIds(java.util.Collection<String> current, List<TabCardModel> next) {
        java.util.Set<String> keep = new java.util.HashSet<String>();
        for (TabCardModel m : next) {
            keep.add(m.id);
        }
        java.util.Set<String> out = new java.util.LinkedHashSet<String>();
        for (String id : current) {
            if (!keep.contains(id)) {
                out.add(id);
            }
        }
        return out;
    }

    /** 2 columns on phones, 3 on unfolded foldables / small tablets (>= 600 dp), 4 on wide tablets (>= 960 dp). */
    static int gridColumnsForWidthDp(int widthDp) {
        return VeloScreen.gridColumns(widthDp, 2);
    }

    /** Scales preview height proportionally with column width so wide-screen cards never squash flat. */
    static int cardThumbHeightPx(int colWidthPx, int minPx, int maxPx) {
        return Math.max(minPx, Math.min(maxPx, Math.round(colWidthPx * 0.96f)));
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
    private final View dividerLine;
    private final LinearLayout newTabBtn;
    private final ImageView plusIcon;
    private final TextView newLbl;
    private final LinearLayout segWrap;
    private final ImageView closeAllBtn;
    private final ImageView doneBtn;
    private final CardGrid grid;
    private final ScrollView scroll;
    /** Cards kept between openings, keyed by tab id; only changed parts are updated. */
    private final java.util.Map<String, CardHolder> cards = new java.util.HashMap<String, CardHolder>();
    private int lastThemeKey = Integer.MIN_VALUE;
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
        VeloGlass.room(this, incognito).meets(VeloTheme.toolbarBg(ctx, incognito));

        boolean dark = VeloTheme.isDark(ctx, incognito);

        // Top 56dp header bar
        topHeader = new LinearLayout(ctx);
        topHeader.setOrientation(HORIZONTAL);
        topHeader.setGravity(Gravity.CENTER_VERTICAL);
        topHeader.setMinimumHeight(VeloTheme.dp(ctx, 56));
        topHeader.setPadding(VeloTheme.dp(ctx, 10), VeloTheme.dp(ctx, 6),
                VeloTheme.dp(ctx, 10), VeloTheme.dp(ctx, 6));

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
        newLbl.setSingleLine(true);
        newLbl.setEllipsize(TextUtils.TruncateAt.END);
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
        segWrap.setBackground(VeloTheme.panel(ctx, VeloTheme.omniboxBg(ctx, incognito), 20f, 0, 0));

        normalSegment = VeloTheme.text(ctx, "Thường", 13f,
                !incognito ? VeloTheme.accent(ctx, false) : VeloTheme.textSecondary(ctx, true), true);
        normalSegment.setSingleLine(true);
        normalSegment.setEllipsize(TextUtils.TruncateAt.END);
        normalSegment.setPadding(VeloTheme.dp(ctx, 10), VeloTheme.dp(ctx, 6),
                VeloTheme.dp(ctx, 10), VeloTheme.dp(ctx, 6));
        if (!incognito) {
            normalSegment.setBackground(VeloTheme.panel(ctx, VeloGlass.pick(ctx, VeloTheme.accentSoft(ctx, false),
                    VeloTheme.surfaceElevated(ctx, false)), 17f, 0, 0));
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
                incognito ? VeloTheme.accent(ctx, true) : VeloTheme.textSecondary(ctx, false), true);
        incognitoSegment.setSingleLine(true);
        incognitoSegment.setEllipsize(TextUtils.TruncateAt.END);
        incognitoSegment.setPadding(VeloTheme.dp(ctx, 10), VeloTheme.dp(ctx, 6),
                VeloTheme.dp(ctx, 10), VeloTheme.dp(ctx, 6));
        if (incognito) {
            incognitoSegment.setBackground(VeloTheme.panel(ctx,
                    VeloGlass.pick(ctx, VeloTheme.DARK_ACCENT_SOFT, VeloTheme.INCOGNITO_SURFACE), 17f, 0, 0));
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
        dividerLine = VeloTheme.hairline(this, incognito);
        VeloTheme.header(topHeader, dividerLine, incognito);

        scroll = new ScrollView(ctx);
        scroll.setFillViewport(true);
        grid = new CardGrid(ctx);
        int gp = VeloTheme.dp(ctx, 10);
        grid.setPadding(gp, gp, gp, VeloTheme.dp(ctx, 24));
        android.animation.LayoutTransition lt = new android.animation.LayoutTransition();
        lt.enableTransitionType(android.animation.LayoutTransition.CHANGING);
        lt.setDuration(VeloMotion.LARGE_MS);
        lt.setInterpolator(android.animation.LayoutTransition.CHANGE_DISAPPEARING, VeloMotion.EMPHASIZED);
        lt.setInterpolator(android.animation.LayoutTransition.CHANGING, VeloMotion.EMPHASIZED);
        lt.setAnimator(android.animation.LayoutTransition.APPEARING, null);
        lt.setAnimator(android.animation.LayoutTransition.DISAPPEARING, null);
        grid.setLayoutTransition(lt);
        // 1.1.6: "Tìm tab" field at the top of the list (shown from 4 tabs), filters as you type
        LinearLayout body = new LinearLayout(ctx);
        body.setOrientation(VERTICAL);
        searchField = new android.widget.EditText(ctx);
        searchField.setSingleLine(true);
        searchField.setHint("Tìm tab theo tên hoặc địa chỉ");
        searchField.setTextSize(14f);
        searchField.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH);
        searchField.setCompoundDrawablePadding(VeloTheme.dp(ctx, 10));
        int sp = VeloTheme.dp(ctx, 14);
        searchField.setPadding(sp, VeloTheme.dp(ctx, 9), sp, VeloTheme.dp(ctx, 9));
        searchField.addTextChangedListener(new android.text.TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence c, int a, int b, int d) {
            }

            @Override
            public void onTextChanged(CharSequence c, int a, int b, int d) {
                applyFilter();
            }

            @Override
            public void afterTextChanged(android.text.Editable e) {
            }
        });
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        slp.leftMargin = gp;
        slp.rightMargin = gp;
        slp.topMargin = gp;
        body.addView(searchField, slp);
        emptyLbl = VeloTheme.text(ctx, "Không có tab nào khớp", 14f, VeloTheme.textSecondary(ctx, incognito), false);
        emptyLbl.setGravity(Gravity.CENTER);
        emptyLbl.setPadding(0, VeloTheme.dp(ctx, 32), 0, 0);
        emptyLbl.setVisibility(GONE);
        body.addView(emptyLbl);
        body.addView(grid);
        scroll.addView(body);
        addView(scroll, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        styleSearch(ctx);
        syncWidePadding(0);
    }

    private void syncWidePadding(int viewWidthPx) {
        Context ctx = getContext();
        int w = viewWidthPx > 0 ? viewWidthPx : VeloTheme.dp(ctx, VeloScreen.widthDp(ctx));
        float fontScale = ctx.getResources().getConfiguration().fontScale;
        boolean compactHeader = w < Math.round(VeloTheme.dp(ctx, 386) * Math.max(1f, fontScale));
        int wantLblVis = compactHeader ? GONE : VISIBLE;
        if (newLbl != null && newLbl.getVisibility() != wantLblVis) {
            newLbl.setVisibility(wantLblVis);
            int hpL = VeloTheme.dp(ctx, compactHeader ? 11 : 12);
            int hpR = VeloTheme.dp(ctx, compactHeader ? 11 : 14);
            newTabBtn.setPadding(hpL, VeloTheme.dp(ctx, 8), hpR, VeloTheme.dp(ctx, 8));
        }
        int gp = VeloTheme.dp(ctx, 10);
        int maxGridPx = VeloTheme.dp(ctx, 1080);
        int gridSide = gp + Math.max(0, (w - maxGridPx) / 2);
        int gridBottom = VeloTheme.dp(ctx, 24);
        if (grid.getPaddingLeft() != gridSide || grid.getPaddingRight() != gridSide) {
            grid.setPadding(gridSide, gp, gridSide, gridBottom);
        }
        if (searchField.getLayoutParams() instanceof LinearLayout.LayoutParams) {
            LinearLayout.LayoutParams slp = (LinearLayout.LayoutParams) searchField.getLayoutParams();
            int searchSide = gp + Math.max(0, (w - VeloScreen.contentMaxWidthPx(ctx)) / 2);
            if (slp.leftMargin != searchSide || slp.rightMargin != searchSide) {
                slp.leftMargin = searchSide;
                slp.rightMargin = searchSide;
                searchField.setLayoutParams(slp);
            }
        }
    }

    @Override
    protected void onMeasure(int widthSpec, int heightSpec) {
        if (MeasureSpec.getMode(widthSpec) != MeasureSpec.UNSPECIFIED) {
            int w = MeasureSpec.getSize(widthSpec);
            if (w > 0) {
                syncWidePadding(w);
            }
        }
        super.onMeasure(widthSpec, heightSpec);
    }

    @Override
    protected void onConfigurationChanged(android.content.res.Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        requestLayout();
        grid.requestLayout();
    }

    private final android.widget.EditText searchField;
    private final TextView emptyLbl;

    private void styleSearch(Context ctx) {
        searchField.setBackground(VeloTheme.panel(ctx, VeloTheme.omniboxBg(ctx, incognito), 20f, 0, 0));
        searchField.setTextColor(VeloTheme.textPrimary(ctx, incognito));
        searchField.setHintTextColor(VeloTheme.textSecondary(ctx, incognito));
        searchField.setCompoundDrawablesWithIntrinsicBounds(
                VeloIcons.stroke(ctx, VeloIcons.SEARCH, 17, VeloTheme.textSecondary(ctx, incognito)), null, null, null);
    }

    /** True when the card's title / address contains every word of the query (accents ignored). */
    static boolean matches(String title, String url, String query) {
        String q = SettingsSpec.fold(query == null ? "" : query).trim();
        if (q.isEmpty()) {
            return true;
        }
        String hay = SettingsSpec.fold((title == null ? "" : title) + " " + (url == null ? "" : url));
        for (String w : q.split("\\s+")) {
            if (!w.isEmpty() && !hay.contains(w)) {
                return false;
            }
        }
        return true;
    }

    private void applyFilter() {
        String q = searchField.getText().toString();
        int shown = 0;
        for (CardHolder h : cards.values()) {
            boolean ok = h.model == null || matches(h.model.title, h.model.url, q);
            h.card.setVisibility(ok ? VISIBLE : GONE);
            if (ok) {
                shown++;
            }
        }
        emptyLbl.setVisibility(shown == 0 && !cards.isEmpty() ? VISIBLE : GONE);
    }

    /** Focuses "Tìm tab" with the keyboard up (from the tab button's hold menu). */
    public void openSearch() {
        searchField.setVisibility(VISIBLE);
        searchField.requestFocus();
        android.view.inputmethod.InputMethodManager im = (android.view.inputmethod.InputMethodManager)
                getContext().getSystemService(Context.INPUT_METHOD_SERVICE);
        if (im != null) {
            im.showSoftInput(searchField, 0);
        }
    }

    /** Empties the search and hides the keyboard (the switcher closed). */
    public void resetSearch() {
        if (searchField.getText().length() > 0) {
            searchField.setText("");
        }
        searchField.clearFocus();
        android.view.inputmethod.InputMethodManager im = (android.view.inputmethod.InputMethodManager)
                getContext().getSystemService(Context.INPUT_METHOD_SERVICE);
        if (im != null) {
            im.hideSoftInputFromWindow(searchField.getWindowToken(), 0);
        }
    }

    public void applyTheme() {
        Context ctx = getContext();
        boolean dark = VeloTheme.isDark(ctx, incognito);
        VeloGlass.room(this, incognito).meets(VeloTheme.toolbarBg(ctx, incognito));
        VeloTheme.header(topHeader, dividerLine, incognito);
        newTabBtn.setBackground(VeloTheme.ripple(ctx, VeloTheme.omniboxBg(ctx, incognito), 20f, dark));
        plusIcon.setImageDrawable(VeloIcons.stroke(ctx, VeloIcons.PLUS, 18, VeloTheme.textPrimary(ctx, incognito)));
        newLbl.setTextColor(VeloTheme.textPrimary(ctx, incognito));
        segWrap.setBackground(VeloTheme.panel(ctx, VeloTheme.omniboxBg(ctx, incognito), 20f, 0, 0));
        normalSegment.setTextColor(!incognito ? VeloTheme.accent(ctx, false) : VeloTheme.textSecondary(ctx, true));
        if (!incognito) {
            normalSegment.setBackground(VeloTheme.panel(ctx, VeloGlass.pick(ctx, VeloTheme.accentSoft(ctx, false),
                    VeloTheme.surfaceElevated(ctx, false)), 17f, 0, 0));
        }
        incognitoSegment.setTextColor(incognito ? VeloTheme.accent(ctx, true) : VeloTheme.textSecondary(ctx, false));
        closeAllBtn.setImageDrawable(VeloIcons.stroke(ctx, VeloIcons.DELETE, 19, VeloTheme.textSecondary(ctx, incognito)));
        doneBtn.setImageDrawable(VeloIcons.stroke(ctx, VeloIcons.CLOSE, 20, VeloTheme.textPrimary(ctx, incognito)));
        if (emptyLbl != null) {
            emptyLbl.setTextColor(VeloTheme.textSecondary(ctx, incognito));
        }
        if (searchField != null) {
            styleSearch(ctx);
        }
    }

    public void renderTabs(List<TabCardModel> tabs) {
        Context ctx = getContext();
        int themeKey = (VeloTheme.isDark(ctx, incognito) ? 1 : 0);
        if (themeKey != lastThemeKey) {
            applyTheme();
            for (CardHolder h : cards.values()) {
                grid.removeView(h.card);
            }
            cards.clear();
            lastThemeKey = themeKey;
        }
        if (tabs == null) {
            tabs = new java.util.ArrayList<TabCardModel>();
        }
        if (!incognito) {
            normalSegment.setText("Thường (" + tabs.size() + ")");
        } else {
            incognitoSegment.setText("Ẩn danh (" + tabs.size() + ")");
        }
        for (String id : staleIds(cards.keySet(), tabs)) {
            CardHolder h = cards.remove(id);
            if (h != null) {
                grid.removeView(h.card);
            }
        }
        for (int i = 0; i < tabs.size(); i++) {
            TabCardModel m = tabs.get(i);
            CardHolder h = cards.get(m.id);
            if (h == null) {
                h = new CardHolder(ctx);
                cards.put(m.id, h);
            }
            h.bind(ctx, m);
            if (grid.getChildAt(i) != h.card) {
                if (h.card.getParent() == grid) {
                    grid.removeView(h.card);
                }
                grid.addView(h.card, Math.min(i, grid.getChildCount()));
            }
        }
        boolean searching = searchField.getText().length() > 0 || searchField.hasFocus();
        searchField.setVisibility(tabs.size() >= 4 || searching ? VISIBLE : GONE);
        applyFilter();
    }

    /** Updates one card's preview after an asynchronous capture; no other card is touched. */
    public void updateThumbnail(String tabId, Bitmap bmp, long version) {
        CardHolder h = cards.get(tabId);
        if (h != null && h.model != null) {
            TabCardModel m = new TabCardModel(h.model.id, h.model.index, h.model.title, h.model.url,
                    bmp, version, h.model.selected, h.model.tint, h.model.favicon);
            m.sleeping = h.model.sleeping; // 1.1.6: keep icon and sleep state on a preview refresh
            h.bind(getContext(), m);
        }
    }

    /** Screen rectangle + preview of a card (for the zoom-into-tab transition). */
    public View findCardPreview(String tabId) {
        CardHolder h = cards.get(tabId);
        return h != null ? h.thumbFrame : null;
    }

    /**
     * (1.1.7) "Xòe bài": the cards on screen first appear as a hand of cards fanned out at the bottom of
     * the screen (held a moment so the fan is seen), then are dealt one by one to their places in the grid.
     * Only the first 8 cards on screen; the rest simply appear.
     */
    public void dealIn() {
        final Context ctx = getContext();
        if (!VeloPlayFx.on(ctx)) {
            return;
        }
        scroll.post(new Runnable() {
            @Override
            public void run() {
                int top = scroll.getScrollY();
                int bottom = top + scroll.getHeight();
                int gridTop = grid.getTop();
                java.util.List<View> hand = new java.util.ArrayList<View>();
                for (int i = 0; i < grid.getChildCount() && PlayFxSpec.dealt(hand.size()); i++) {
                    View c = grid.getChildAt(i);
                    Object h = c.getTag();
                    if (c.getVisibility() != VISIBLE || c.getWidth() == 0
                            || (h instanceof CardHolder && ((CardHolder) h).closing)) {
                        continue; // a card on its way out keeps its own animation
                    }
                    int ct = gridTop + c.getTop();
                    if (ct + c.getHeight() < top || ct > bottom) {
                        continue;
                    }
                    hand.add(c);
                }
                int n = hand.size();
                if (n == 0) {
                    return;
                }
                // the hand: bottom centre of what is on screen (grid coordinates)
                float handX = grid.getWidth() / 2f;
                float handY = bottom - gridTop - VeloTheme.dp(ctx, 24);
                android.view.animation.Interpolator deal = new android.view.animation.OvershootInterpolator(0.8f);
                android.view.animation.Interpolator open = VeloMotion.DECELERATE;
                for (int k = 0; k < n; k++) {
                    final View c = hand.get(k);
                    final CardHolder holder = (CardHolder) c.getTag();
                    if (holder.dealRun != null) {
                        c.removeCallbacks(holder.dealRun); // reopened before the last deal finished
                    }
                    c.animate().cancel();
                    // held at the bottom edge like real cards: they turn around the bottom centre
                    c.setPivotX(c.getWidth() / 2f);
                    c.setPivotY(c.getHeight());
                    float tx = handX - (c.getLeft() + c.getWidth() / 2f);
                    float ty = handY - (c.getTop() + c.getHeight());
                    c.setTranslationX(tx);
                    c.setTranslationY(ty);
                    c.setScaleX(PlayFxSpec.HAND_SCALE);
                    c.setScaleY(PlayFxSpec.HAND_SCALE);
                    c.setRotation(0f);
                    c.setAlpha(1f);
                    // later cards lie on top of the pile
                    c.setTranslationZ(k);
                    // 1) the closed pile opens into a fan
                    c.animate().rotation(PlayFxSpec.fanAngle(k, n)).setStartDelay(0)
                            .setDuration(PlayFxSpec.FAN_OPEN_MS).setInterpolator(open).start();
                    final long delay = PlayFxSpec.dealDelay(k) - PlayFxSpec.FAN_HOLD_MS;
                    final android.view.animation.Interpolator dealCurve = deal;
                    // 2) after the hold, each card flies to its place, straightening and growing
                    holder.dealRun = new Runnable() {
                        @Override
                        public void run() {
                            holder.dealRun = null;
                            if (holder.closing) {
                                return;
                            }
                            c.animate().translationX(0f).translationY(0f).rotation(0f).scaleX(1f).scaleY(1f)
                                    .setStartDelay(0).setDuration(PlayFxSpec.DEAL_MS).setInterpolator(dealCurve)
                                    .withEndAction(new Runnable() {
                                        @Override
                                        public void run() {
                                            c.setTranslationZ(0f);
                                            c.setPivotX(c.getWidth() / 2f);
                                            c.setPivotY(c.getHeight() / 2f);
                                        }
                                    }).start();
                        }
                    };
                    c.postDelayed(holder.dealRun, PlayFxSpec.FAN_HOLD_MS + delay);
                }
            }
        });
    }

    /** Snaps every card to its place at once (the switcher closed, or a card is grabbed mid-deal). */
    void settleDeal(View c) {
        c.animate().cancel();
        c.setTranslationX(0f);
        c.setTranslationY(0f);
        c.setTranslationZ(0f);
        c.setRotation(0f);
        c.setScaleX(1f);
        c.setScaleY(1f);
        c.setAlpha(1f);
        c.setPivotX(c.getWidth() / 2f);
        c.setPivotY(c.getHeight() / 2f);
    }

    /** Scrolls so the selected tab is visible when the switcher opens. */
    public void revealSelected() {
        for (CardHolder h : cards.values()) {
            if (h.model != null && h.model.selected) {
                final View c = h.card;
                if (h.light != null) {
                    h.light.surge(); // the open tab's rim: one lap of light as the grid appears
                }
                scroll.post(new Runnable() {
                    @Override
                    public void run() {
                        int top = c.getTop() - VeloTheme.dp(getContext(), 10);
                        if (top < scroll.getScrollY() || c.getBottom() > scroll.getScrollY() + scroll.getHeight()) {
                            scroll.scrollTo(0, Math.max(0, top));
                        }
                    }
                });
                return;
            }
        }
    }

    private final class CardHolder {
        final LinearLayout card;
        final ImageView fav;
        final TextView titleTv;
        final ImageView closeBtn;
        final android.widget.FrameLayout thumbFrame;
        final ImageView preview;
        final TextView hostLbl;
        TabCardModel model;
        Bitmap boundBmp;
        long boundVersion = -1;
        boolean boundSelected;
        int boundTint;
        boolean first = true;
        /** Action light on the card: lap on the open tab, flash when a card is closed. */
        VeloActionLight.OrbitBorder light;

        CardHolder(final Context ctx) {
            card = new LinearLayout(ctx);
            card.setTag(this); // 1.1.7: dealIn finds the holder of each grid child
            card.setOrientation(VERTICAL);
            card.setPadding(VeloTheme.dp(ctx, 4), VeloTheme.dp(ctx, 2), VeloTheme.dp(ctx, 4), VeloTheme.dp(ctx, 6));
            LinearLayout head = new LinearLayout(ctx);
            head.setOrientation(HORIZONTAL);
            head.setGravity(Gravity.CENTER_VERTICAL);
            head.setMinimumHeight(VeloTheme.dp(ctx, 34));
            head.setPadding(VeloTheme.dp(ctx, 6), 0, VeloTheme.dp(ctx, 2), 0);
            fav = new ImageView(ctx);
            fav.setImageDrawable(VeloIcons.stroke(ctx, incognito ? VeloIcons.INCOGNITO : VeloIcons.GLOBE, 15,
                    VeloTheme.textSecondary(ctx, incognito)));
            head.addView(fav, new LayoutParams(VeloTheme.dp(ctx, 15), VeloTheme.dp(ctx, 15)));
            titleTv = VeloTheme.text(ctx, "", 12.5f, VeloTheme.textPrimary(ctx, incognito), true);
            titleTv.setSingleLine(true);
            titleTv.setEllipsize(TextUtils.TruncateAt.END);
            titleTv.setPadding(VeloTheme.dp(ctx, 6), 0, VeloTheme.dp(ctx, 4), 0);
            head.addView(titleTv, new LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            closeBtn = new ImageView(ctx);
            closeBtn.setImageDrawable(VeloIcons.stroke(ctx, VeloIcons.CLOSE, 15, VeloTheme.textSecondary(ctx, incognito)));
            int cp = VeloTheme.dp(ctx, 7);
            closeBtn.setPadding(cp, cp, cp, cp);
            closeBtn.setOnClickListener(new OnClickListener() {
                @Override
                public void onClick(View v) {
                    dismissCard(false);
                }
            });
            head.addView(closeBtn, new LayoutParams(VeloTheme.dp(ctx, 30), VeloTheme.dp(ctx, 30)));
            card.addView(head);

            thumbFrame = new android.widget.FrameLayout(ctx);
            thumbFrame.setBackground(VeloTheme.rounded(ctx, VeloTheme.bg(ctx, incognito), VeloGlass.pick(ctx, 14f, 10f), 0, 0));
            thumbFrame.setClipToOutline(true);
            preview = new ImageView(ctx);
            preview.setScaleType(ImageView.ScaleType.CENTER_CROP);
            thumbFrame.addView(preview, new android.widget.FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            hostLbl = VeloTheme.text(ctx, "", 13.5f, VeloTheme.textSecondary(ctx, incognito), true);
            hostLbl.setGravity(Gravity.CENTER);
            hostLbl.setCompoundDrawablePadding(VeloTheme.dp(ctx, 10));
            hostLbl.setPadding(VeloTheme.dp(ctx, 8), 0, VeloTheme.dp(ctx, 8), 0);
            thumbFrame.addView(hostLbl, new android.widget.FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            card.addView(thumbFrame, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, VeloTheme.dp(ctx, 154)));

            card.setOnClickListener(new OnClickListener() {
                @Override
                public void onClick(View v) {
                    if (listener != null && model != null) listener.onSelectTab(model.index);
                }
            });
            card.setOnTouchListener(new SwipeToClose());
        }

        void bind(Context ctx, TabCardModel m) {
            boolean firstBind = first;
            first = false;
            TabCardModel old = model;
            model = m;
            String displayTitle = !TextUtils.isEmpty(m.title) ? m.title
                    : (m.url.startsWith("velo://") ? "Tab mới" : UrlClassifier.formatDisplayHost(m.url));
            if (old == null || !displayTitle.contentEquals(titleTv.getText())) {
                titleTv.setText(displayTitle);
                closeBtn.setContentDescription("Đóng tab " + displayTitle);
            }
            if (firstBind || boundSelected != m.selected || boundTint != m.tint) {
                boolean becameSelected = m.selected && !boundSelected;
                boundSelected = m.selected;
                boundTint = m.tint;
                boolean dark = VeloTheme.isDark(ctx, incognito);
                boolean fx = VeloActionLight.enabled(ctx);
                int lightC = VeloMotionSpec.photonTone(fx ? m.tint : 0, VeloTheme.accent(ctx, incognito), dark);
                int strokeW = m.selected ? VeloTheme.dp(ctx, 2) : 1;
                int strokeC = m.selected ? lightC : VeloTheme.divider(ctx, incognito);
                card.setBackground(VeloTheme.panel(ctx, VeloTheme.surface(ctx, incognito), VeloGlass.pick(ctx, 18f, 14f), strokeW, strokeC));
                card.setElevation(m.selected ? VeloTheme.dp(ctx, 6) : 0f);
                if (fx) {
                    if (light == null) {
                        light = new VeloActionLight.OrbitBorder(ctx, VeloGlass.pick(ctx, 18f, 14f), lightC, dark, false);
                        card.setForeground(light);
                    } else {
                        light.setColor(lightC);
                    }
                    if (becameSelected && !firstBind) {
                        light.surge();
                    }
                } else if (light != null) {
                    light = null;
                    card.setForeground(null);
                }
            }
            boolean hasBmp = m.thumbnail != null && !m.thumbnail.isRecycled();
            if (hasBmp) {
                if (boundBmp != m.thumbnail || boundVersion != m.thumbVersion) {
                    if (boundBmp != m.thumbnail) {
                        preview.setImageBitmap(m.thumbnail);
                    } else {
                        preview.invalidate();
                    }
                    boundBmp = m.thumbnail;
                    boundVersion = m.thumbVersion;
                }
                preview.setVisibility(VISIBLE);
                hostLbl.setVisibility(GONE);
            } else {
                if (boundBmp != null) {
                    preview.setImageDrawable(null);
                    boundBmp = null;
                }
                preview.setVisibility(GONE);
                hostLbl.setVisibility(VISIBLE);
                bindPlaceholder(ctx, m);
            }
            bindHeaderIcon(ctx, m);
            bindSleep(ctx, m.sleeping && !m.selected);
        }

        private TextView sleepBadge;
        private boolean boundSleep;

        /** Asleep: the preview fades to soft greys and a small moon badge says so. */
        private void bindSleep(Context ctx, boolean asleep) {
            if (asleep == boundSleep && (sleepBadge != null || !asleep)) {
                return;
            }
            boundSleep = asleep;
            if (asleep) {
                android.graphics.ColorMatrix cm = new android.graphics.ColorMatrix();
                cm.setSaturation(0.15f);
                preview.setColorFilter(new android.graphics.ColorMatrixColorFilter(cm));
                preview.setImageAlpha(205);
                if (sleepBadge == null) {
                    sleepBadge = VeloTheme.text(ctx, "Đang ngủ", 11f, 0xFFF4F5F8, true);
                    sleepBadge.setCompoundDrawablesWithIntrinsicBounds(
                            VeloIcons.stroke(ctx, VeloIcons.MOON, 12, 0xFFF4F5F8), null, null, null);
                    sleepBadge.setCompoundDrawablePadding(VeloTheme.dp(ctx, 4));
                    sleepBadge.setPadding(VeloTheme.dp(ctx, 7), VeloTheme.dp(ctx, 3), VeloTheme.dp(ctx, 8),
                            VeloTheme.dp(ctx, 3));
                    sleepBadge.setBackground(VeloTheme.panel(ctx, 0xB3171A22, 10f, 0, 0));
                    android.widget.FrameLayout.LayoutParams lp = new android.widget.FrameLayout.LayoutParams(
                            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                            Gravity.BOTTOM | Gravity.START);
                    lp.leftMargin = VeloTheme.dp(ctx, 6);
                    lp.bottomMargin = VeloTheme.dp(ctx, 6);
                    thumbFrame.addView(sleepBadge, lp);
                }
                sleepBadge.setVisibility(VISIBLE);
            } else {
                preview.clearColorFilter();
                preview.setImageAlpha(255);
                if (sleepBadge != null) {
                    sleepBadge.setVisibility(GONE);
                }
            }
        }

        private String placeholderKey;
        private String headerKey;

        /**
         * No preview yet (tab restored but not opened since): a soft wash of the site's colour with
         * its icon (or first letter) and name, instead of grey text on white.
         */
        private void bindPlaceholder(Context ctx, TabCardModel m) {
            boolean ntp = m.url.startsWith("velo://");
            String host = ntp ? "" : UrlClassifier.extractHost(m.url);
            String key = m.url + "|" + m.tint + "|" + (m.favicon != null ? System.identityHashCode(m.favicon) : 0);
            if (key.equals(placeholderKey)) {
                return;
            }
            placeholderKey = key;
            boolean dark = VeloTheme.isDark(ctx, incognito);
            int base = ntp || host.isEmpty() ? VeloTheme.accent(ctx, incognito)
                    : (m.tint != 0 ? VeloMotionSpec.photonTone(m.tint, VeloTheme.accent(ctx, incognito), dark)
                    : VeloMotionSpec.badgeColor(host));
            int bg = VeloTheme.bg(ctx, incognito);
            thumbFrame.setBackground(VeloTheme.gradient(PageTint.blend(bg, base, dark ? 0.30f : 0.20f),
                    PageTint.blend(bg, base, dark ? 0.08f : 0.05f), VeloTheme.dp(ctx, VeloGlass.pick(ctx, 14f, 10f))));
            android.graphics.drawable.Drawable badge = new CapsuleBar.Badge(ctx, m.favicon,
                    ntp ? "V" : VeloMotionSpec.badgeLetter(host), base, dark);
            int sz = VeloTheme.dp(ctx, 44);
            badge.setBounds(0, 0, sz, sz);
            hostLbl.setCompoundDrawables(null, badge, null, null);
            hostLbl.setText(ntp ? "Trang chủ Velo" : UrlClassifier.formatDisplayHost(m.url));
        }

        private void bindHeaderIcon(Context ctx, TabCardModel m) {
            if (incognito) {
                return;
            }
            boolean ntp = m.url.startsWith("velo://");
            String host = ntp ? "" : UrlClassifier.extractHost(m.url);
            String key = host + "|" + (m.favicon != null ? System.identityHashCode(m.favicon) : 0) + "|" + m.tint;
            if (key.equals(headerKey)) {
                return;
            }
            headerKey = key;
            if (ntp || host.isEmpty()) {
                fav.setImageDrawable(VeloIcons.stroke(ctx, ntp ? VeloIcons.HOME : VeloIcons.GLOBE, 15,
                        VeloTheme.textSecondary(ctx, incognito)));
                return;
            }
            boolean dark = VeloTheme.isDark(ctx, incognito);
            int color = m.tint != 0 ? VeloMotionSpec.photonTone(m.tint, VeloTheme.accent(ctx, incognito), dark)
                    : VeloMotionSpec.badgeColor(host);
            fav.setImageDrawable(new CapsuleBar.Badge(ctx, m.favicon, VeloMotionSpec.badgeLetter(host), color, dark));
        }

        /** Drops the card's preview bitmap (the tab is going away). */
        /**
         * (1.1.7) The card's tab position now, or -1 when it is gone. Closing is delayed by the animation;
         * closing a second card meanwhile shifts the indices, and the captured one would close the wrong tab.
         */
        /** The card is on its way out (animation running). */
        boolean closing;
        /** Pending "deal this card" step of the fan (null when dealt). */
        Runnable dealRun;

        /** Stops a deal in progress for this card and puts it in its place. */
        void cancelDeal() {
            if (dealRun != null) {
                card.removeCallbacks(dealRun);
                dealRun = null;
            }
            settleDeal(card);
        }

        int liveIndex() {
            return model != null && cards.get(model.id) == this ? model.index : -1;
        }

        void releasePreview() {
            preview.setImageDrawable(null);
            boundBmp = null;
            boundVersion = -1L;
        }

        /** Slides the card out (swipe or the close button), then tells the activity to close the tab. */
        void dismissCard(boolean toRight) {
            if (model == null || closing) {
                return; // 1.1.7: a second tap on × while the card is leaving closes nothing more
            }
            final int index = model.index;
            if (light != null) {
                light.flash(); // the rim lights once and shrinks away with the card
            }
            long d = VeloMotion.duration(getContext(), VeloMotion.LARGE_MS, true);
            if (d <= 0) {
                releasePreview();
                if (listener != null) listener.onCloseTab(index);
                return;
            }
            if (dealRun != null) {
                card.removeCallbacks(dealRun); // closed while still in the hand
                dealRun = null;
            }
            closing = true;
            if (shatter(index, toRight)) {
                return;
            }
            float target = (toRight ? 1 : -1) * Math.max(card.getWidth(), VeloTheme.dp(getContext(), 120));
            if (!toRight && card.getTranslationX() == 0f) {
                target = 0f;
            }
            card.animate().cancel();
            card.animate().setStartDelay(0);
            card.animate().translationX(target).alpha(0f)
                    .scaleX(target == 0f ? 0.9f : 1f).scaleY(target == 0f ? 0.9f : 1f)
                    .setDuration(d).setInterpolator(VeloMotion.ACCELERATE)
                    .withEndAction(new Runnable() {
                        @Override
                        public void run() {
                            VeloMotion.resetTransforms(card);
                            card.setRotation(0f);
                            card.setTranslationZ(0f);
                            card.setPivotX(card.getWidth() / 2f);
                            card.setPivotY(card.getHeight() / 2f);
                            card.setVisibility(INVISIBLE);
                            // the closed tab's preview must not be drawn again (switcher fade-out)
                            releasePreview();
                            closing = false;
                            int at = liveIndex();
                            if (at >= 0 && listener != null) listener.onCloseTab(at);
                            card.setVisibility(VISIBLE);
                        }
                    }).start();
        }

        /**
         * (1.1.7) "Vụn giấy": the card breaks into 42 pieces that fly apart (incognito: drift up like smoke)
         * while the grid closes the gap. False when effects are off or the card cannot be drawn.
         */
        private boolean shatter(final int index, boolean toRight) {
            Context ctx = getContext();
            if (!VeloPlayFx.on(ctx) || card.getWidth() <= 0 || !card.isShown()) {
                return false;
            }
            if (card.getScaleX() < 0.99f) {
                settleDeal(card); // closed while still in the hand: break it where it belongs
            }
            card.setTranslationZ(0f);
            float rot = card.getRotation();
            float tx = card.getTranslationX();
            float ty = card.getTranslationY();
            float px = card.getPivotX();
            float py = card.getPivotY();
            float alpha = card.getAlpha();
            card.animate().cancel();
            VeloMotion.resetTransforms(card);
            card.setRotation(0f);
            Bitmap shot = VeloPlayFx.snapshot(card, 0.5f);
            if (shot == null) {
                card.setTranslationX(tx);
                card.setTranslationY(ty);
                card.setRotation(rot);
                card.setAlpha(alpha);
                return false;
            }
            int[] a = new int[2];
            int[] b = new int[2];
            card.getLocationInWindow(a);
            TabSwitcherView.this.getLocationInWindow(b);
            float dir = tx > 0f ? 1f : (tx < 0f ? -1f : (toRight ? 1f : 0f));
            VeloPlayFx.Particles.shatter(ctx, shot, 0.5f, a[0] - b[0] + tx, a[1] - b[1] + ty,
                    card.getWidth(), card.getHeight(), rot, px, py, dir, incognito).play(TabSwitcherView.this);
            card.setPivotX(card.getWidth() / 2f);
            card.setPivotY(card.getHeight() / 2f);
            card.setVisibility(INVISIBLE);
            releasePreview();
            // the grid starts closing the gap while the pieces are still in the air
            card.postDelayed(new Runnable() {
                @Override
                public void run() {
                    closing = false;
                    int at = liveIndex();
                    if (at >= 0 && listener != null) listener.onCloseTab(at);
                    card.setVisibility(VISIBLE);
                }
            }, 90);
            return true;
        }

        /** Horizontal drag follows the finger and fades; past 35 % of the width (or a fling) closes. */
        private final class SwipeToClose implements OnTouchListener {
            private float downX;
            private float downY;
            private boolean dragging;
            private boolean tilting;
            private android.view.VelocityTracker vt;

            @Override
            public boolean onTouch(View v, android.view.MotionEvent e) {
                int slop = android.view.ViewConfiguration.get(v.getContext()).getScaledTouchSlop();
                switch (e.getActionMasked()) {
                    case android.view.MotionEvent.ACTION_DOWN:
                        if (closing) {
                            dragging = false;
                            return true; // the card is leaving: nothing to grab
                        }
                        downX = e.getRawX();
                        downY = e.getRawY();
                        dragging = false;
                        if (vt != null) vt.recycle();
                        vt = android.view.VelocityTracker.obtain();
                        vt.addMovement(e);
                        return false;
                    case android.view.MotionEvent.ACTION_MOVE: {
                        if (closing) {
                            return true;
                        }
                        if (vt != null) vt.addMovement(e);
                        float dx = e.getRawX() - downX;
                        float dy = e.getRawY() - downY;
                        if (!dragging && Math.abs(dx) > slop * 1.5f && Math.abs(dx) > Math.abs(dy) * 1.4f) {
                            dragging = true;
                            v.setPressed(false);
                            v.getParent().requestDisallowInterceptTouchEvent(true);
                            v.cancelLongPress();
                            // 1.1.7: a card still being dealt settles at once under the finger
                            cancelDeal();
                            tilting = VeloPlayFx.on(v.getContext());
                            if (tilting) {
                                // held at the bottom like a playing card
                                card.setPivotX(card.getWidth() / 2f);
                                card.setPivotY(card.getHeight() * 1.6f);
                            }
                        }
                        if (dragging) {
                            card.setTranslationX(dx);
                            card.setAlpha(Math.max(0.15f, 1f - Math.abs(dx) / Math.max(1f, card.getWidth())));
                            if (tilting) {
                                card.setRotation(PlayFxSpec.swipeTilt(dx, card.getWidth()));
                            }
                            return true;
                        }
                        return false;
                    }
                    case android.view.MotionEvent.ACTION_UP:
                    case android.view.MotionEvent.ACTION_CANCEL: {
                        boolean was = dragging;
                        dragging = false;
                        float vx = 0f;
                        if (vt != null) {
                            vt.addMovement(e);
                            vt.computeCurrentVelocity(1000);
                            vx = vt.getXVelocity();
                            vt.recycle();
                            vt = null;
                        }
                        if (!was) {
                            return false;
                        }
                        float dx = card.getTranslationX();
                        boolean fling = Math.abs(vx) > VeloTheme.dp(v.getContext(), 800) && Math.signum(vx) == Math.signum(dx);
                        if (e.getActionMasked() == android.view.MotionEvent.ACTION_UP
                                && (Math.abs(dx) > card.getWidth() * 0.35f || fling)) {
                            dismissCard(dx > 0);
                        } else {
                            card.animate().setStartDelay(0);
                            card.animate().translationX(0f).alpha(1f).rotation(0f).setDuration(VeloMotion.SMALL_MS)
                                    .setInterpolator(VeloMotion.EMPHASIZED).withEndAction(new Runnable() {
                                        @Override
                                        public void run() {
                                            card.setPivotX(card.getWidth() / 2f);
                                            card.setPivotY(card.getHeight() / 2f);
                                        }
                                    }).start();
                        }
                        tilting = false;
                        return true;
                    }
                    default:
                        return dragging;
                }
            }
        }
    }

    /** Responsive 2/3/4-column grid: children are laid out in order, row height = taller card of the row. */
    private static final class CardGrid extends ViewGroup {
        CardGrid(Context ctx) {
            super(ctx);
            setClipChildren(false);
        }

        private View[] shown = new View[0];

        /** 1.1.6: cards hidden by "Tìm tab" take no place in the grid. */
        private int visible() {
            int n = getChildCount();
            if (shown.length < n) {
                shown = new View[n];
            }
            int k = 0;
            for (int i = 0; i < n; i++) {
                View c = getChildAt(i);
                if (c.getVisibility() != GONE) {
                    shown[k++] = c;
                }
            }
            return k;
        }

        private int columnsFor(int innerWidthPx) {
            Context ctx = getContext();
            int effPx = innerWidthPx + VeloTheme.dp(ctx, 20);
            int wDp = Math.round(effPx / Math.max(0.5f, getResources().getDisplayMetrics().density));
            return Math.max(2, gridColumnsForWidthDp(wDp));
        }

        @Override
        protected void onMeasure(int widthSpec, int heightSpec) {
            Context ctx = getContext();
            int w = MeasureSpec.getSize(widthSpec);
            int gap = VeloTheme.dp(ctx, 10);
            int innerW = Math.max(0, w - getPaddingLeft() - getPaddingRight());
            int cols = columnsFor(innerW);
            int colW = Math.max(0, (innerW - gap * (cols - 1)) / cols);
            int wantThumbH = cardThumbHeightPx(colW, VeloTheme.dp(ctx, 148), VeloTheme.dp(ctx, 224));
            int cs = MeasureSpec.makeMeasureSpec(colW, MeasureSpec.EXACTLY);
            int h = getPaddingTop();
            int n = visible();
            for (int i = 0; i < n; i += cols) {
                int rowH = 0;
                for (int j = i; j < Math.min(n, i + cols); j++) {
                    View c = shown[j];
                    Object tag = c.getTag();
                    if (tag instanceof CardHolder) {
                        ViewGroup.LayoutParams tlp = ((CardHolder) tag).thumbFrame.getLayoutParams();
                        if (tlp != null && tlp.height != wantThumbH) {
                            tlp.height = wantThumbH;
                        }
                    }
                    c.measure(cs, MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED));
                    rowH = Math.max(rowH, c.getMeasuredHeight());
                }
                h += rowH + (i + cols < n ? gap : 0);
            }
            h += getPaddingBottom();
            setMeasuredDimension(w, resolveSize(h, heightSpec));
        }

        @Override
        protected void onLayout(boolean changed, int l, int t, int r, int b) {
            int gap = VeloTheme.dp(getContext(), 10);
            int innerW = Math.max(0, r - l - getPaddingLeft() - getPaddingRight());
            int cols = columnsFor(innerW);
            int colW = Math.max(0, (innerW - gap * (cols - 1)) / cols);
            int y = getPaddingTop();
            int n = visible();
            for (int i = 0; i < n; i += cols) {
                int rowH = 0;
                for (int j = i; j < Math.min(n, i + cols); j++) {
                    View c = shown[j];
                    int x = getPaddingLeft() + (j - i) * (colW + gap);
                    c.layout(x, y, x + colW, y + c.getMeasuredHeight());
                    rowH = Math.max(rowH, c.getMeasuredHeight());
                }
                y += rowH + gap;
            }
        }
    }
}
