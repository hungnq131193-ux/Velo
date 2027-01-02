package com.velo.browser;

import android.app.AlertDialog;
import android.content.Context;
import android.content.DialogInterface;
import android.graphics.Color;
import android.text.InputType;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 0ms native New Tab Page (Normal & Incognito).
 * Clean system typography, capsule search bar, 4x2 circular shortcuts, subtle privacy status chip.
 */
public final class NewTabPageView extends ScrollView {

    public interface Listener {
        void onOpenSearchOverlay();
        void onOpenVoiceSearch();

        /** 1.2.3: the Velo orb in the search capsule (talk to Trợ lý Velo). */
        default void onOpenAssistant() {
        }
        void onOpenUrl(String url);

        /** 1.2.9: the incognito page's "Về tab thường" chip. */
        default void onSwitchToNormal() {
        }
        void onOpenShields();
        void onOpenDns();
        /** True while an overlay (search, tab grid) covers the page: warp layers wait and breathing pauses. */
        boolean isSearchOverlayOpen();
    }

    private static final int[] TILE_ACCENTS_LIGHT = {
            0xFF1A73E8, 0xFFD93025, 0xFF188038, 0xFF8E24AA,
            0xFFE37400, 0xFF007B83, 0xFF3C4043, 0xFF1967D2
    };
    private static final int[] TILE_ACCENTS_DARK = {
            0xFF8AB4F8, 0xFFF28B82, 0xFF81C995, 0xFFD7AEFB,
            0xFFFCAD70, 0xFF78D9EC, 0xFFBDC1C6, 0xFFA8C7FA
    };

    private final boolean incognito;
    private final BrowserStorage storage;
    private final Listener listener;
    private final LinearLayout container;

    public NewTabPageView(Context ctx, boolean incognito, BrowserStorage storage, Listener listener) {
        super(ctx);
        this.incognito = incognito;
        this.storage = storage;
        this.listener = listener;
        setTag("velo_ntp_view");
        setFillViewport(true);
        setVerticalScrollBarEnabled(false);

        container = new LinearLayout(ctx);
        container.setOrientation(LinearLayout.VERTICAL);
        container.setGravity(Gravity.CENTER_HORIZONTAL);
        addView(container, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        rebuild();
    }

    private String builtSignature = null;
    /** Search or the tab grid lies over the page: its waves wait. */
    private final java.util.function.BooleanSupplier covered = new java.util.function.BooleanSupplier() {
        @Override
        public boolean getAsBoolean() {
            return listener != null && listener.isSearchOverlayOpen();
        }
    };
    private VeloWarpBackdrop backdrop;
    private View logoView;
    private float logoContentX = -1f;
    private float logoContentY = -1f;
    private float logoHalf = 0f;
    private TextView blockedValueTv;
    private int lastMeasuredWidthPx = 0;

    /** 4 shortcut columns on phones, 5 when wide (>= 600 dp), 6 when extra-wide (>= 960 dp). */
    static int shortcutColumns(int widthDp) {
        return VeloScreen.gridColumns(widthDp, 4);
    }

    /** Centers the New Tab content column within maxContentPx while keeping full-bleed background/scroll. */
    static int sidePaddingPx(int viewWidthPx, int maxContentPx, int basePadPx) {
        if (viewWidthPx <= 0 || viewWidthPx <= maxContentPx) {
            return basePadPx;
        }
        return Math.max(basePadPx, (viewWidthPx - maxContentPx) / 2 + basePadPx);
    }

    private int effectiveWidthDp() {
        int w = lastMeasuredWidthPx > 0 ? lastMeasuredWidthPx : (lastMeasuredWidthPx == 0 ? getWidth() : 0);
        if (w > 0) {
            return Math.round(w / Math.max(0.5f, getResources().getDisplayMetrics().density));
        }
        return VeloScreen.widthDp(getContext());
    }

    private void applyContainerPadding(int viewWidthPx) {
        Context ctx = getContext();
        int effW = viewWidthPx > 0 ? viewWidthPx : VeloTheme.dp(ctx, VeloScreen.widthDp(ctx));
        int side = sidePaddingPx(effW, VeloScreen.contentMaxWidthPx(ctx), VeloTheme.dp(ctx, 20));
        int top = VeloTheme.dp(ctx, 16);
        int bot = VeloTheme.dp(ctx, 20);
        if (container.getPaddingLeft() != side || container.getPaddingRight() != side
                || container.getPaddingTop() != top || container.getPaddingBottom() != bot) {
            container.setPadding(side, top, side, bot);
        }
    }

    /**
     * What the page shows, cheaply: sign-in state, theme, shortcut/bookmark changes and DNS label. The
     * blocked-ads counter is excluded; it is updated in place by {@link #refreshIfStale()}.
     */
    private String signature() {
        Context ctx = getContext();
        return VeloTheme.isDark(ctx, incognito) + "|" + VeloGoogleSyncManager.isGoogleSignedIn(ctx)
                + "|" + VeloGoogleSyncManager.getAccountEmail(ctx)
                + "|" + BrowserStorage.generation("velo_shortcuts.tsv")
                + "|" + VeloDnsVpnService.getSecureDnsSubtitle(ctx)
                + "|" + shortcutColumns(effectiveWidthDp())
                + "|" + ContinueWatching.signature(ctx)
                + "|" + VeloPlayFx.on(ctx) + "|" + VeloActionLight.enabled(ctx); // effects switched in Settings
    }

    /** Rebuilds only when something shown on the page changed; otherwise just refreshes the counter. */
    public void refreshIfStale() {
        if (editing) {
            editing = false; // the page is opened again: its tiles open pages
            rebuild();
            return;
        }
        if (builtSignature == null || !builtSignature.equals(signature())) {
            rebuild();
            return;
        }
        if (blockedValueTv != null) {
            String v = formatCount(ShieldsEngine.getTotalBlockedCount());
            if (!v.contentEquals(blockedValueTv.getText())) {
                blockedValueTv.setText(v);
            }
        }
    }

    public void rebuild() {
        Context ctx = getContext();
        builtSignature = signature();
        blockedValueTv = null;
        boolean dark = VeloTheme.isDark(ctx, incognito);
        stopWarpAnimators();
        logoView = null;
        logoContentX = -1f;
        photon = VeloActionLight.enabled(ctx);
        playFx = VeloPlayFx.on(ctx);
        if (tilt != null) {
            tilt.stop();
        }
        tiltNear = null;
        tiltFar = null;
        wordmarkDrawable = null;
        if (incognito && photon) {
            // Stealth violet aura: still the incognito background colour, only a quiet light on top.
            backdrop = new VeloWarpBackdrop(getResources().getDisplayMetrics().density, true, true).on(ctx);
            backdrop.setMidnight(playFx);
            VeloGlass.room(this, incognito).from(0f, VeloConfig.isBottomToolbar(ctx) ? 36f : 92f).over(backdrop).restWhile(covered);
            if (android.os.Build.VERSION.SDK_INT >= 23) {
                setForeground(null);
            }
        } else if (incognito) {
            backdrop = null;
            if (android.os.Build.VERSION.SDK_INT >= 23) {
                setForeground(null);
            }
            VeloGlass.room(this, true).from(0f, 92f).restWhile(covered);
        } else {
            backdrop = new VeloWarpBackdrop(getResources().getDisplayMetrics().density, dark).on(ctx);
            VeloGlass.room(this, incognito).from(0f, VeloConfig.isBottomToolbar(ctx) ? 36f : 92f).over(backdrop).restWhile(covered);
            if (android.os.Build.VERSION.SDK_INT >= 23) {
                setForeground(null);
            }
        }
        container.removeAllViews();
        applyContainerPadding(lastMeasuredWidthPx > 0 ? lastMeasuredWidthPx : getWidth());

        if (incognito) {
            buildIncognitoBody(ctx, dark);
        } else {
            buildNormalBody(ctx, dark);
        }
        noteInteraction();
        syncTilt(breathing);
    }

    /** "Ủng hộ" chip shown to the left of the Google account chip; opens the VietQR sheet. */
    private View buildDonateChip(final Context ctx, boolean dark) {
        LinearLayout chip = new LinearLayout(ctx);
        chip.setTag("ntp_donate_btn");
        chip.setOrientation(LinearLayout.HORIZONTAL);
        chip.setGravity(Gravity.CENTER_VERTICAL);
        chip.setPadding(VeloTheme.dp(ctx, 4), VeloTheme.dp(ctx, 4), VeloTheme.dp(ctx, 12), VeloTheme.dp(ctx, 4));
        chip.setBackground(VeloTheme.ripple(ctx, VeloTheme.surface(ctx, false), 18f, dark));
        View heart = new View(ctx);
        android.graphics.drawable.LayerDrawable bg = new android.graphics.drawable.LayerDrawable(
                new android.graphics.drawable.Drawable[]{
                        VeloTheme.rounded(ctx, dark ? 0xFF4A2230 : 0xFFFDE4EA, 13f, 0, 0),
                        VeloIcons.stroke(ctx, VeloDonate.HEART_ICON, 16, dark ? 0xFFFF8FA8 : 0xFFE5486B)});
        int in = VeloTheme.dp(ctx, 5);
        bg.setLayerInset(1, in, in, in, in);
        heart.setBackground(bg);
        chip.addView(heart, new LinearLayout.LayoutParams(VeloTheme.dp(ctx, 26), VeloTheme.dp(ctx, 26)));
        TextView tv = VeloTheme.text(ctx, "Ủng hộ", 12.5f, VeloTheme.textPrimary(ctx, false), true);
        tv.setPadding(VeloTheme.dp(ctx, 8), 0, 0, 0);
        chip.addView(tv);
        chip.setContentDescription("Ủng hộ tác giả");
        chip.setOnClickListener(new OnClickListener() {
            @Override
            public void onClick(View v) {
                VeloDonate.show(ctx, false);
            }
        });
        VeloMotion.pressFeedback(chip);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.rightMargin = VeloTheme.dp(ctx, 8);
        chip.setLayoutParams(lp);
        return chip;
    }

    private void buildNormalBody(final Context ctx, boolean dark) {
        // Top row: account chip (right)
        LinearLayout topAccountRow = new LinearLayout(ctx);
        topAccountRow.setOrientation(LinearLayout.HORIZONTAL);
        topAccountRow.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        boolean gSigned = VeloGoogleSyncManager.isGoogleSignedIn(ctx);
        String gEmail = VeloGoogleSyncManager.getAccountEmail(ctx);
        String chipLabel = gSigned
                ? (!TextUtils.isEmpty(gEmail) ? gEmail : "Đã đăng nhập Google")
                : "Đăng nhập Google";
        if (chipLabel.length() > 24) {
            chipLabel = chipLabel.substring(0, 23) + "…";
        }
        LinearLayout gChip = new LinearLayout(ctx);
        gChip.setTag("ntp_google_sync_btn");
        gChip.setOrientation(LinearLayout.HORIZONTAL);
        gChip.setGravity(Gravity.CENTER_VERTICAL);
        gChip.setPadding(VeloTheme.dp(ctx, 4), VeloTheme.dp(ctx, 4),
                VeloTheme.dp(ctx, 12), VeloTheme.dp(ctx, 4));
        gChip.setBackground(VeloTheme.ripple(ctx, VeloTheme.surface(ctx, false), 18f, dark));
        TextView avatar = VeloTheme.text(ctx,
                gSigned && !TextUtils.isEmpty(gEmail) ? monogram(gEmail, "") : "",
                12f, 0xFFFFFFFF, true);
        avatar.setGravity(Gravity.CENTER);
        if (gSigned && !TextUtils.isEmpty(gEmail)) {
            avatar.setBackground(VeloTheme.gradient(0xFF3557E8, 0xFF7B5CF0, VeloTheme.dp(ctx, 13)));
        } else {
            avatar.setBackground(new android.graphics.drawable.LayerDrawable(new android.graphics.drawable.Drawable[]{
                    VeloTheme.rounded(ctx, VeloTheme.accentSoft(ctx, false), 13f, 0, 0),
                    VeloIcons.stroke(ctx, VeloIcons.USER, 16, VeloTheme.accent(ctx, false))}));
            ((android.graphics.drawable.LayerDrawable) avatar.getBackground()).setLayerInset(1,
                    VeloTheme.dp(ctx, 5), VeloTheme.dp(ctx, 5), VeloTheme.dp(ctx, 5), VeloTheme.dp(ctx, 5));
        }
        gChip.addView(avatar, new LinearLayout.LayoutParams(VeloTheme.dp(ctx, 26), VeloTheme.dp(ctx, 26)));
        TextView gTv = VeloTheme.text(ctx, chipLabel, 12.5f, VeloTheme.textPrimary(ctx, false), true);
        gTv.setPadding(VeloTheme.dp(ctx, 8), 0, 0, 0);
        gTv.setSingleLine(true);
        gTv.setEllipsize(TextUtils.TruncateAt.END);
        gChip.addView(gTv);
        if (playFx) {
            // 1.1.7: a small analog clock on the left (redraws once a minute)
            VeloPlayFx.ClockView clock = new VeloPlayFx.ClockView(ctx, VeloTheme.surface(ctx, false),
                    VeloTheme.textPrimary(ctx, false), VeloTheme.accent(ctx, false));
            topAccountRow.addView(clock, new LinearLayout.LayoutParams(VeloTheme.dp(ctx, 30), VeloTheme.dp(ctx, 30)));
            topAccountRow.addView(new View(ctx), new LinearLayout.LayoutParams(0, 1, 1f));
        }
        gChip.setOnClickListener(new OnClickListener() {
            @Override
            public void onClick(View v) {
                VeloGoogleSyncActivity.launch(ctx);
            }
        });
        VeloMotion.pressFeedback(gChip);
        topAccountRow.addView(buildDonateChip(ctx, dark));
        topAccountRow.addView(gChip);
        container.addView(topAccountRow, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // Brand: the "VELO" letters only (vector, assets/velo_wordmark.svg), in the theme's text colour.
        LinearLayout brandRow = new LinearLayout(ctx);
        brandRow.setOrientation(LinearLayout.HORIZONTAL);
        brandRow.setGravity(Gravity.CENTER);
        android.widget.ImageView mark = new android.widget.ImageView(ctx);
        int wmTop = VeloTheme.textPrimary(ctx, incognito);
        int wmBottom = PageTint.blend(wmTop, VeloTheme.accent(ctx, incognito), 0.35f);
        wordmarkDrawable = VeloWordmark.drawable(ctx, wmTop, wmBottom);
        mark.setImageDrawable(wordmarkDrawable);
        mark.setOnClickListener(new OnClickListener() {
            @Override
            public void onClick(View v) {
                shimmerWordmark(true);
            }
        });
        mark.setScaleType(android.widget.ImageView.ScaleType.FIT_CENTER);
        mark.setContentDescription("Velo");
        int wmW = VeloTheme.dp(ctx, 176);
        brandRow.addView(mark, new LinearLayout.LayoutParams(wmW, Math.round(wmW / VeloWordmark.aspect(ctx))));
        logoView = mark;
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        blp.topMargin = VeloTheme.dp(ctx, 30);
        blp.bottomMargin = VeloTheme.dp(ctx, 30);
        container.addView(brandRow, blp);
        tiltFar = brandRow;
        shimmerPending = true;

        container.addView(buildSearchCapsule(ctx, dark));

        // 1.1.6 "Xem tiếp": half-watched videos, one swipeable row
        View cw = buildContinueWatching(ctx, dark);
        if (cw != null) {
            LinearLayout.LayoutParams cwlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            cwlp.topMargin = VeloTheme.dp(ctx, 18);
            container.addView(cw, cwlp);
        }

        // Shortcuts card: squircle tiles, as many rows as there are shortcuts
        List<BrowserStorage.ShortcutItem> items = storage != null
                ? storage.loadShortcuts() : new ArrayList<BrowserStorage.ShortcutItem>();
        LinearLayout gridWrap = new LinearLayout(ctx);
        gridWrap.setOrientation(LinearLayout.VERTICAL);
        gridWrap.setPadding(VeloTheme.dp(ctx, 6), VeloTheme.dp(ctx, 8), VeloTheme.dp(ctx, 6), VeloTheme.dp(ctx, 14));
        gridWrap.setBackground(VeloTheme.panel(ctx, VeloTheme.surface(ctx, false), 24f, 0, 0));
        if (dark) {
            gridWrap.setForeground(VeloActionLight.rim(ctx, 24f, true));
        }
        LinearLayout.LayoutParams gwlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        gwlp.topMargin = VeloTheme.dp(ctx, 22);

        gridWrap.addView(buildShortcutsHeader(ctx, dark));
        int cols = shortcutColumns(effectiveWidthDp());
        int maxShortcuts = items.size(); // 1.4.2: those after the seventh were saved but never shown
        int activeCells = maxShortcuts + 1;
        int totalCells = ((activeCells + cols - 1) / cols) * cols;
        LinearLayout currentRow = null;
        for (int i = 0; i < totalCells; i++) {
            if (i % cols == 0) {
                currentRow = new LinearLayout(ctx);
                currentRow.setOrientation(LinearLayout.HORIZONTAL);
                LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                if (i > 0) {
                    rlp.topMargin = VeloTheme.dp(ctx, 12);
                }
                gridWrap.addView(currentRow, rlp);
            }
            View cell;
            if (i < maxShortcuts) {
                cell = buildShortcutTile(ctx, dark, items.get(i), i);
            } else if (i == maxShortcuts) {
                cell = buildAddShortcutTile(ctx, dark);
            } else {
                cell = new View(ctx);
            }
            currentRow.addView(cell, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        }
        container.addView(gridWrap, gwlp);
        tiltNear = gridWrap;

        View spacer = new View(ctx);
        container.addView(spacer, new LinearLayout.LayoutParams(1, 0, 1f));

        // Privacy status: two compact cards
        LinearLayout statusRow = new LinearLayout(ctx);
        statusRow.setOrientation(LinearLayout.HORIZONTAL);
        long blocked = ShieldsEngine.getTotalBlockedCount();
        View shieldCard = statusCard(ctx, dark, VeloIcons.SHIELD, formatCount(blocked), "Đã chặn",
                new OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        if (listener != null) listener.onOpenShields();
                    }
                });
        shieldCard.setTag("ntp_shields_card");
        blockedValueTv = (TextView) shieldCard.getTag(STATUS_VALUE_TAG);
        statusRow.addView(shieldCard, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        View gap = new View(ctx);
        statusRow.addView(gap, new LinearLayout.LayoutParams(VeloTheme.dp(ctx, 10), 1));
        String dns = VeloDnsVpnService.getSecureDnsSubtitle(ctx);
        if (dns.length() > 16) {
            dns = dns.substring(0, 15) + "…";
        }
        statusRow.addView(statusCard(ctx, dark, VeloIcons.DNS, dns, "DNS bảo mật",
                new OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        if (listener != null) listener.onOpenDns();
                    }
                }), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        slp.topMargin = VeloTheme.dp(ctx, 22);
        container.addView(statusRow, slp);
    }

    private static String formatCount(long n) {
        if (n >= 1000000L) {
            return String.format(Locale.ROOT, "%.1fM", n / 1000000f);
        }
        if (n >= 10000L) {
            return String.format(Locale.ROOT, "%.1fK", n / 1000f);
        }
        return String.valueOf(n);
    }

    private View statusCard(Context ctx, boolean dark, String icon, String value, String label, OnClickListener click) {
        LinearLayout card = new LinearLayout(ctx);
        card.setOrientation(LinearLayout.HORIZONTAL);
        card.setGravity(Gravity.CENTER_VERTICAL);
        card.setPadding(VeloTheme.dp(ctx, 12), VeloTheme.dp(ctx, 12), VeloTheme.dp(ctx, 10), VeloTheme.dp(ctx, 12));
        card.setBackground(VeloTheme.ripple(ctx, VeloTheme.surface(ctx, false), 18f, dark));
        if (dark) {
            card.setForeground(VeloActionLight.rim(ctx, 18f, true));
        }
        ImageView ic = new ImageView(ctx);
        ic.setImageDrawable(VeloIcons.chipLayer(ctx, icon, 34, 8,
                VeloTheme.accent(ctx, false), VeloTheme.accentSoft(ctx, false)));
        card.addView(ic, new LinearLayout.LayoutParams(VeloTheme.dp(ctx, 34), VeloTheme.dp(ctx, 34)));
        LinearLayout col = new LinearLayout(ctx);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(VeloTheme.dp(ctx, 10), 0, 0, 0);
        TextView v = VeloTheme.text(ctx, value, 14.5f, VeloTheme.textPrimary(ctx, false), true);
        card.setTag(STATUS_VALUE_TAG, v);
        v.setSingleLine(true);
        v.setEllipsize(TextUtils.TruncateAt.END);
        col.addView(v);
        TextView l = VeloTheme.text(ctx, label, 11.5f, VeloTheme.textSecondary(ctx, false), false);
        l.setSingleLine(true);
        l.setEllipsize(TextUtils.TruncateAt.END);
        l.setPadding(0, VeloTheme.dp(ctx, 3), 0, 0);
        col.addView(l);
        card.addView(col, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        card.setOnClickListener(click);
        VeloMotion.pressFeedback(card);
        return card;
    }

    private static final int STATUS_VALUE_TAG = 0x7f0b1002;

    /** (1.1.6) "Xem tiếp" row, or null when nothing is half-watched. */
    private View buildContinueWatching(final Context ctx, boolean dark) {
        List<ContinueWatching.Entry> list = ContinueWatching.list(ctx);
        if (list.isEmpty()) {
            return null;
        }
        LinearLayout box = new LinearLayout(ctx);
        box.setOrientation(LinearLayout.VERTICAL);
        TextView head = VeloTheme.text(ctx, "Xem tiếp", 15f, VeloTheme.textPrimary(ctx, false), true);
        head.setCompoundDrawablesWithIntrinsicBounds(
                VeloIcons.stroke(ctx, VeloIcons.PLAY, 16, VeloTheme.accent(ctx, false)), null, null, null);
        head.setCompoundDrawablePadding(VeloTheme.dp(ctx, 6));
        head.setPadding(VeloTheme.dp(ctx, 4), 0, 0, VeloTheme.dp(ctx, 8));
        box.addView(head);
        android.widget.HorizontalScrollView hs = new android.widget.HorizontalScrollView(ctx);
        hs.setHorizontalScrollBarEnabled(false);
        hs.setClipToPadding(false);
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        for (int i = 0; i < list.size(); i++) {
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(VeloTheme.dp(ctx, 228),
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            if (i > 0) {
                lp.leftMargin = VeloTheme.dp(ctx, 10);
            }
            row.addView(watchCard(ctx, dark, list.get(i)), lp);
        }
        hs.addView(row);
        box.addView(hs);
        return box;
    }

    private View watchCard(final Context ctx, boolean dark, final ContinueWatching.Entry e) {
        String host = UrlClassifier.extractHost(e.url);
        int color = VeloMotionSpec.badgeColor(host);
        LinearLayout card = new LinearLayout(ctx);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(VeloTheme.dp(ctx, 12), VeloTheme.dp(ctx, 11), VeloTheme.dp(ctx, 12), VeloTheme.dp(ctx, 12));
        card.setBackground(VeloTheme.ripple(ctx, VeloTheme.surface(ctx, false), 18f, dark));
        if (dark) {
            card.setForeground(VeloActionLight.rim(ctx, 18f, true));
        }
        LinearLayout top = new LinearLayout(ctx);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        ImageView badge = new ImageView(ctx);
        badge.setImageDrawable(new CapsuleBar.Badge(ctx, null, VeloMotionSpec.badgeLetter(host), color, dark));
        top.addView(badge, new LinearLayout.LayoutParams(VeloTheme.dp(ctx, 22), VeloTheme.dp(ctx, 22)));
        TextView site = VeloTheme.text(ctx, UrlClassifier.formatDisplayHost(e.url) + " · " + ContinueWatching.remaining(e),
                11.5f, VeloTheme.textSecondary(ctx, false), false);
        site.setSingleLine(true);
        site.setEllipsize(TextUtils.TruncateAt.END);
        site.setPadding(VeloTheme.dp(ctx, 8), 0, 0, 0);
        top.addView(site, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        card.addView(top);
        TextView title = VeloTheme.text(ctx, TextUtils.isEmpty(e.title) ? UrlClassifier.formatDisplayHost(e.url) : e.title,
                13.5f, VeloTheme.textPrimary(ctx, false), true);
        title.setMaxLines(2);
        title.setMinLines(2);
        title.setEllipsize(TextUtils.TruncateAt.END);
        title.setPadding(0, VeloTheme.dp(ctx, 8), 0, VeloTheme.dp(ctx, 10));
        card.addView(title);
        // progress: a thin bar in the site's colour
        LinearLayout bar = new LinearLayout(ctx);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setBackground(VeloTheme.panel(ctx, dark ? 0x26FFFFFF : 0x1A000000, 3f, 0, 0));
        bar.setClipToOutline(true);
        float p = Math.max(0.03f, e.progress());
        View fill = new View(ctx);
        fill.setBackground(VeloTheme.panel(ctx, color, 3f, 0, 0));
        bar.addView(fill, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, p));
        bar.addView(new View(ctx), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f - p));
        card.addView(bar, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, VeloTheme.dp(ctx, 4)));
        card.setContentDescription("Xem tiếp " + title.getText() + ", " + ContinueWatching.remaining(e));
        card.setOnClickListener(new OnClickListener() {
            @Override
            public void onClick(View v) {
                if (listener != null) {
                    listener.onOpenUrl(ContinueWatching.resumeUrl(e));
                }
            }
        });
        card.setOnLongClickListener(new OnLongClickListener() {
            @Override
            public boolean onLongClick(View v) {
                ContinueWatching.remove(ctx, e.key);
                v.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS);
                android.widget.Toast.makeText(ctx, "Đã bỏ khỏi Xem tiếp", android.widget.Toast.LENGTH_SHORT).show();
                rebuild();
                return true;
            }
        });
        VeloMotion.pressFeedback(card);
        return card;
    }

    private void buildIncognitoBody(Context ctx, boolean dark) {
        ImageView hat = new ImageView(ctx);
        hat.setImageDrawable(VeloIcons.chipLayer(ctx, VeloIcons.INCOGNITO, 64, 14,
                VeloTheme.DARK_TEXT, VeloTheme.INCOGNITO_OMNIBOX));
        LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(
                VeloTheme.dp(ctx, 64), VeloTheme.dp(ctx, 64));
        hlp.topMargin = VeloTheme.dp(ctx, 24);
        hlp.bottomMargin = VeloTheme.dp(ctx, 16);
        container.addView(hat, hlp);
        logoView = hat;
        tiltFar = hat;

        TextView title = VeloTheme.text(ctx, "Bạn đã chuyển sang chế độ ẩn danh", 19f,
                VeloTheme.DARK_TEXT, true);
        title.setGravity(Gravity.CENTER);
        LinearLayout intro = container;
        if (VeloGlass.on(ctx)) { // small text does not read on the bare picture: it gets a pane of its own
            intro = new LinearLayout(ctx);
            intro.setOrientation(LinearLayout.VERTICAL);
            intro.setGravity(Gravity.CENTER_HORIZONTAL);
            intro.setPadding(VeloTheme.dp(ctx, 12), VeloTheme.dp(ctx, 16), VeloTheme.dp(ctx, 12), 0);
            intro.setBackground(VeloGlass.pane(ctx, 24f, VeloGlass.bodyTint(VeloGlass.INCOGNITO)).floating(VeloGlass.INCOGNITO));
            LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            ilp.bottomMargin = VeloTheme.dp(ctx, 18);
            container.addView(intro, ilp);
        }
        intro.addView(title);

        TextView desc = VeloTheme.text(ctx,
                "Tab ẩn danh chạy trên vùng dữ liệu tách biệt. Lịch sử, cookie và dữ liệu trang sẽ bị xóa sạch ngay khi bạn đóng tất cả tab ẩn danh.",
                13.5f, VeloTheme.textSecondary(ctx, true), false);
        desc.setGravity(Gravity.CENTER);
        desc.setLineSpacing(VeloTheme.dp(ctx, 3), 1f);
        desc.setPadding(VeloTheme.dp(ctx, 8), VeloTheme.dp(ctx, 10),
                VeloTheme.dp(ctx, 8), VeloTheme.dp(ctx, intro == container ? 26 : 16));
        intro.addView(desc);

        container.addView(buildSearchCapsule(ctx, dark));
        container.addView(buildBackToNormalChip(ctx, dark));
    }

    /** 1.2.9: a clear way from incognito back to the normal tabs (the incognito tabs are kept). */
    private View buildBackToNormalChip(Context ctx, boolean dark) {
        LinearLayout chip = new LinearLayout(ctx);
        chip.setTag("ntp_back_to_normal");
        chip.setOrientation(LinearLayout.HORIZONTAL);
        chip.setGravity(Gravity.CENTER_VERTICAL);
        chip.setPadding(VeloTheme.dp(ctx, 14), VeloTheme.dp(ctx, 9), VeloTheme.dp(ctx, 16), VeloTheme.dp(ctx, 9));
        chip.setBackground(VeloTheme.ripple(ctx, VeloTheme.INCOGNITO_OMNIBOX, 20f, true));
        ImageView ic = new ImageView(ctx);
        ic.setImageDrawable(VeloIcons.stroke(ctx, VeloIcons.TABS, 18, VeloTheme.DARK_TEXT));
        chip.addView(ic, new LinearLayout.LayoutParams(VeloTheme.dp(ctx, 18), VeloTheme.dp(ctx, 18)));
        TextView tv = VeloTheme.text(ctx, "Về tab thường", 13.5f, VeloTheme.DARK_TEXT, true);
        tv.setPadding(VeloTheme.dp(ctx, 8), 0, 0, 0);
        chip.addView(tv);
        chip.setContentDescription("Về tab thường");
        chip.setOnClickListener(new OnClickListener() {
            @Override
            public void onClick(View v) {
                if (listener != null) {
                    listener.onSwitchToNormal();
                }
            }
        });
        VeloMotion.pressFeedback(chip);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.gravity = Gravity.CENTER_HORIZONTAL;
        lp.topMargin = VeloTheme.dp(ctx, 18);
        chip.setLayoutParams(lp);
        return chip;
    }

    private View buildSearchCapsule(Context ctx, boolean dark) {
        LinearLayout pill = new LinearLayout(ctx);
        pill.setOrientation(LinearLayout.HORIZONTAL);
        pill.setGravity(Gravity.CENTER_VERTICAL);
        int h = VeloTheme.dp(ctx, 54);
        pill.setMinimumHeight(h);
        pill.setPadding(VeloTheme.dp(ctx, 16), 0, VeloTheme.dp(ctx, 8), 0);
        int bgColor = incognito ? VeloTheme.INCOGNITO_OMNIBOX
                : (dark ? VeloTheme.omniboxBg(ctx, false) : VeloTheme.surfaceElevated(ctx, false));
        pill.setBackground(VeloTheme.ripple(ctx, bgColor, 27f, dark));
        final VeloActionLight.OrbitBorder pillLight = new VeloActionLight.OrbitBorder(ctx, 27f,
                VeloTheme.accent(ctx, incognito), dark, dark);
        pill.setForeground(pillLight);
        if (android.os.Build.VERSION.SDK_INT >= 21 && !dark && !incognito) {
            pill.setElevation(VeloTheme.dp(ctx, 3));
            pill.setOutlineProvider(android.view.ViewOutlineProvider.BACKGROUND);
        }
        pill.setContentDescription("Tìm kiếm hoặc nhập địa chỉ web");

        ImageView searchIc = new ImageView(ctx);
        searchIc.setImageDrawable(VeloIcons.stroke(ctx, VeloIcons.SEARCH, 20,
                VeloTheme.textSecondary(ctx, incognito)));
        pill.addView(searchIc, new LinearLayout.LayoutParams(VeloTheme.dp(ctx, 20), VeloTheme.dp(ctx, 20)));

        TextView hint = VeloTheme.text(ctx, "Tìm kiếm hoặc nhập địa chỉ web", 15f,
                VeloTheme.textSecondary(ctx, incognito), false);
        hint.setSingleLine(true);
        hint.setEllipsize(TextUtils.TruncateAt.END);
        hint.setPadding(VeloTheme.dp(ctx, 12), 0, VeloTheme.dp(ctx, 8), 0);
        pill.addView(hint, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        if (!incognito) {
            // 1.2.3: Trợ lý Velo orb (tap: talk; the mic beside it stays voice search)
            ImageView orb = new ImageView(ctx);
            orb.setImageDrawable(VeloAssistantFx.avatar(ctx, 26, VeloAssistantFx.PALETTE_ASSISTANT));
            orb.setScaleType(ImageView.ScaleType.CENTER);
            orb.setContentDescription("Trợ lý Velo");
            orb.setBackground(VeloTheme.ripple(ctx, 0, 99f, dark));
            orb.setOnClickListener(new OnClickListener() {
                @Override
                public void onClick(View v) {
                    if (listener != null) listener.onOpenAssistant();
                }
            });
            VeloMotion.pressFeedback(orb);
            pill.addView(orb, new LinearLayout.LayoutParams(VeloTheme.dp(ctx, 40), VeloTheme.dp(ctx, 40)));
        }

        ImageView mic = new ImageView(ctx);
        mic.setImageDrawable(VeloIcons.stroke(ctx, VeloIcons.MIC, 20,
                VeloTheme.accent(ctx, incognito)));
        int mp = VeloTheme.dp(ctx, 10);
        mic.setPadding(mp, mp, mp, mp);
        mic.setContentDescription("Tìm bằng giọng nói");
        mic.setOnClickListener(new OnClickListener() {
            @Override
            public void onClick(View v) {
                if (listener != null) listener.onOpenVoiceSearch();
            }
        });
        pill.addView(mic, new LinearLayout.LayoutParams(VeloTheme.dp(ctx, 40), VeloTheme.dp(ctx, 40)));

        pill.setOnClickListener(new OnClickListener() {
            @Override
            public void onClick(View v) {
                pillLight.surge();
                warpOut();
                if (listener != null) listener.onOpenSearchOverlay();
            }
        });

        return pill;
    }

    /** (1.4.2) Tiles open their page; after "Sửa" they open their own name and address instead. */
    private boolean editing = false;

    private View buildShortcutsHeader(Context ctx, boolean dark) {
        LinearLayout row = new LinearLayout(ctx);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(VeloTheme.dp(ctx, 12), 0, VeloTheme.dp(ctx, 4), VeloTheme.dp(ctx, 4));
        TextView head = VeloTheme.text(ctx, editing ? "Chạm vào ô để sửa" : "Lối tắt", 13.5f,
                VeloTheme.textSecondary(ctx, false), true);
        row.addView(head, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView edit = VeloTheme.text(ctx, editing ? "Xong" : "Sửa", 13.5f, VeloTheme.accent(ctx, false), true);
        edit.setTag("ntp_edit_shortcuts");
        edit.setGravity(Gravity.CENTER);
        edit.setMinHeight(VeloTheme.dp(ctx, 40));
        edit.setPadding(VeloTheme.dp(ctx, 14), 0, VeloTheme.dp(ctx, 14), 0);
        edit.setBackground(VeloTheme.ripple(ctx, 0, 20f, dark));
        edit.setContentDescription(editing ? "Xong, ngừng sửa lối tắt" : "Sửa lối tắt");
        edit.setOnClickListener(new OnClickListener() {
            @Override
            public void onClick(View v) {
                editing = !editing;
                rebuild();
            }
        });
        row.addView(edit);
        return row;
    }

    private View buildShortcutTile(final Context ctx, boolean dark,
                                   final BrowserStorage.ShortcutItem item, final int index) {
        LinearLayout col = new LinearLayout(ctx);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setGravity(Gravity.CENTER_HORIZONTAL);
        col.setPadding(VeloTheme.dp(ctx, 4), VeloTheme.dp(ctx, 4),
                VeloTheme.dp(ctx, 4), VeloTheme.dp(ctx, 4));

        int fg = dark
                ? TILE_ACCENTS_DARK[index % TILE_ACCENTS_DARK.length]
                : TILE_ACCENTS_LIGHT[index % TILE_ACCENTS_LIGHT.length];
        int circleBg = blend(VeloTheme.surfaceElevated(ctx, false), fg, dark ? 0.22f : 0.12f);

        TextView badge = VeloTheme.text(ctx, monogram(item.title, item.url), 19f, fg, true);
        badge.setGravity(Gravity.CENTER);
        badge.setBackground(VeloTheme.ripple(ctx, circleBg, 17f, dark));
        if (editing && android.os.Build.VERSION.SDK_INT >= 23) {
            android.graphics.drawable.Drawable pen = VeloIcons.chipLayer(ctx, VeloIcons.EDIT, 20, 4, 0xFFFFFFFF, 0xFF3557E8);
            int in = VeloTheme.dp(ctx, 32);
            badge.setForeground(new android.graphics.drawable.InsetDrawable(pen, in, 0, 0, in));
            badge.setContentDescription("Sửa " + item.title);
        }
        int sz = VeloTheme.dp(ctx, 52);
        col.addView(badge, new LinearLayout.LayoutParams(sz, sz));

        String lblText = item.title.isEmpty() ? UrlClassifier.formatDisplayHost(item.url) : item.title;
        TextView lbl = VeloTheme.text(ctx, lblText, 12f, VeloTheme.textPrimary(ctx, false), false);
        lbl.setSingleLine(true);
        lbl.setEllipsize(TextUtils.TruncateAt.END);
        lbl.setGravity(Gravity.CENTER);
        lbl.setPadding(0, VeloTheme.dp(ctx, 7), 0, 0);
        col.addView(lbl, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        OnClickListener openClick = new OnClickListener() {
            @Override
            public void onClick(View v) {
                if (editing) {
                    showEditShortcutDialog(ctx, index, item);
                } else if (listener != null) {
                    listener.onOpenUrl(item.url);
                }
            }
        };
        OnLongClickListener editLong = new OnLongClickListener() {
            @Override
            public boolean onLongClick(View v) {
                showEditShortcutDialog(ctx, index, item);
                return true;
            }
        };
        col.setOnClickListener(openClick);
        badge.setOnClickListener(openClick);
        VeloMotion.pressFeedback(col);
        col.setOnLongClickListener(editLong);
        badge.setOnLongClickListener(editLong);
        return col;
    }

    private View buildAddShortcutTile(final Context ctx, boolean dark) {
        LinearLayout col = new LinearLayout(ctx);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setGravity(Gravity.CENTER_HORIZONTAL);
        col.setPadding(VeloTheme.dp(ctx, 4), VeloTheme.dp(ctx, 4),
                VeloTheme.dp(ctx, 4), VeloTheme.dp(ctx, 4));

        ImageView plus = new ImageView(ctx);
        plus.setImageDrawable(VeloIcons.stroke(ctx, VeloIcons.PLUS, 20, VeloTheme.textSecondary(ctx, false)));
        int p = VeloTheme.dp(ctx, 14);
        plus.setPadding(p, p, p, p);
        plus.setBackground(VeloTheme.ripple(ctx, VeloTheme.surfaceElevated(ctx, false), 17f, dark));
        plus.setContentDescription("Thêm lối tắt");
        int sz = VeloTheme.dp(ctx, 52);
        col.addView(plus, new LinearLayout.LayoutParams(sz, sz));

        TextView lbl = VeloTheme.text(ctx, "Thêm lối tắt", 12f, VeloTheme.textSecondary(ctx, false), false);
        lbl.setSingleLine(true);
        lbl.setGravity(Gravity.CENTER);
        lbl.setPadding(0, VeloTheme.dp(ctx, 7), 0, 0);
        col.addView(lbl);

        OnClickListener addClick = new OnClickListener() {
            @Override
            public void onClick(View v) {
                showEditShortcutDialog(ctx, -1, null);
            }
        };
        col.setOnClickListener(addClick);
        plus.setOnClickListener(addClick);
        VeloMotion.pressFeedback(col);
        return col;
    }

    private void showEditShortcutDialog(final Context ctx, final int index, BrowserStorage.ShortcutItem existing) {
        if (storage == null) {
            return;
        }
        LinearLayout box = new LinearLayout(ctx);
        box.setOrientation(LinearLayout.VERTICAL);
        int p = VeloTheme.dp(ctx, 18);
        box.setPadding(p, VeloTheme.dp(ctx, 12), p, VeloTheme.dp(ctx, 6));

        final EditText nameIn = VeloTheme.dialogField(ctx);
        nameIn.setHint("Tên trang (ví dụ: Báo mới)");
        nameIn.setSingleLine(true);
        if (existing != null) nameIn.setText(existing.title);
        box.addView(nameIn);

        final EditText urlIn = VeloTheme.dialogField(ctx);
        urlIn.setHint("Địa chỉ URL (ví dụ: baomoi.com)");
        urlIn.setSingleLine(true);
        urlIn.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        if (existing != null) urlIn.setText(existing.url);
        box.addView(urlIn);

        AlertDialog.Builder b = new AlertDialog.Builder(ctx, VeloTheme.dialogTheme(ctx))
                .setTitle(index >= 0 ? "Sửa lối tắt" : "Thêm lối tắt")
                .setView(box)
                .setPositiveButton("Lưu", null)
                .setNegativeButton("Hủy", null);
        final Runnable[] close = new Runnable[1];
        final OnClickListener save = new OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        String rawU = urlIn.getText() != null ? urlIn.getText().toString().trim() : "";
                        if (rawU.isEmpty()) {
                            urlIn.setError("Nhập địa chỉ trang web");
                            urlIn.requestFocus();
                            return;
                        }
                        String resolved = UrlClassifier.resolveInput(rawU, UrlClassifier.DEFAULT_SEARCH_TEMPLATE);
                        String title = nameIn.getText() != null ? nameIn.getText().toString().trim() : "";
                        if (title.isEmpty()) title = UrlClassifier.formatDisplayHost(resolved);
                        List<BrowserStorage.ShortcutItem> list = new ArrayList<BrowserStorage.ShortcutItem>(storage.loadShortcuts());
                        BrowserStorage.ShortcutItem item = new BrowserStorage.ShortcutItem(title, resolved);
                        if (index >= 0 && index < list.size()) {
                            list.set(index, item);
                        } else {
                            list.add(item);
                        }
                        storage.saveShortcuts(list);
                        close[0].run();
                        rebuild();
                    }
                };
        if (index >= 0) {
            b.setNeutralButton("Xóa", new DialogInterface.OnClickListener() {
                @Override
                public void onClick(DialogInterface d, int w) {
                    List<BrowserStorage.ShortcutItem> list = new ArrayList<BrowserStorage.ShortcutItem>(storage.loadShortcuts());
                    if (index < list.size()) {
                        list.remove(index);
                        storage.saveShortcuts(list);
                        rebuild();
                    }
                }
            });
        }
        final AlertDialog dialog = b.create();
        close[0] = new Runnable() {
            @Override
            public void run() {
                dialog.dismiss();
            }
        };
        dialog.show();
        dialog.getButton(DialogInterface.BUTTON_POSITIVE).setOnClickListener(save); // stays open without an address
    }

    // ------------------------------------------------------------------ Velo Warp layers

    private android.animation.ValueAnimator warpAnim;
    private boolean breathing = false;
    private final long breathEpoch = android.os.SystemClock.uptimeMillis();

    // ------------------------------------------------------------------ action light (1.1.3)

    private boolean photon = false;
    private android.graphics.drawable.Drawable wordmarkDrawable;
    private boolean shimmerPending = false;
    private long lastShimmerAt = 0L;
    private boolean fingerDown = false;
    private float fingerX;
    private float fingerY;
    private long touchTickAt = 0L;

    /** The one-shot shimmer over VELO: when a new tab page appears, or when the letters are tapped. */
    private void shimmerWordmark(boolean force) {
        if (!photon || wordmarkDrawable == null || !isShown()) {
            return;
        }
        long now = android.os.SystemClock.uptimeMillis();
        if (!force && now - lastShimmerAt < 1500L) {
            return;
        }
        lastShimmerAt = now;
        shimmerPending = false;
        VeloWordmark.shimmer(wordmarkDrawable);
    }

    private final Runnable shimmerSoon = new Runnable() {
        @Override
        public void run() {
            if (shimmerPending || isShown()) {
                shimmerWordmark(false);
            }
        }
    };

    /**
     * Interactive gravity warp: the finger is only observed (scrolling and taps work as before); while it
     * is down the light leans toward it, after it lifts the pull fades with the photon decay.
     */
    @Override
    public boolean dispatchTouchEvent(android.view.MotionEvent ev) {
        noteInteraction();
        if (photon && backdrop != null && !backdrop.isBare()) {
            int a = ev.getActionMasked();
            if (a == android.view.MotionEvent.ACTION_DOWN || a == android.view.MotionEvent.ACTION_MOVE) {
                fingerX = ev.getX();
                fingerY = ev.getY();
                if (a == android.view.MotionEvent.ACTION_DOWN) {
                    fingerDown = true;
                    startTouchTick();
                }
            } else if (a == android.view.MotionEvent.ACTION_UP || a == android.view.MotionEvent.ACTION_CANCEL
                    || a == android.view.MotionEvent.ACTION_POINTER_DOWN) {
                fingerDown = false;
                startTouchTick();
            }
        }
        return super.dispatchTouchEvent(ev);
    }

    private void startTouchTick() {
        removeCallbacks(touchTick);
        touchTickAt = android.os.SystemClock.uptimeMillis();
        postOnAnimation(touchTick);
    }

    /** Moves the touch strength toward 1 (finger down, 100 ms attack) or 0 (lifted, 340 ms decay). */
    private final Runnable touchTick = new Runnable() {
        @Override
        public void run() {
            VeloWarpBackdrop bd = backdrop;
            if (bd == null || !isAttachedToWindow()) {
                return;
            }
            long now = android.os.SystemClock.uptimeMillis();
            float dt = Math.max(1L, now - touchTickAt);
            touchTickAt = now;
            float s = bd.getTouchStrength();
            if (fingerDown) {
                s = Math.min(1f, s + dt / VeloMotionSpec.PHOTON_ATTACK_MS);
            } else {
                s = Math.max(0f, s - dt / VeloMotionSpec.PHOTON_DECAY_MS);
            }
            bd.setTouch(fingerX, fingerY, s);
            if (fingerDown || s > 0f) {
                postOnAnimation(this);
            }
        }
    };

    @Override
    protected void onMeasure(int widthSpec, int heightSpec) {
        int w = MeasureSpec.getMode(widthSpec) != MeasureSpec.UNSPECIFIED ? MeasureSpec.getSize(widthSpec) : 0;
        if (w > 0 && w != lastMeasuredWidthPx) {
            lastMeasuredWidthPx = w;
            applyContainerPadding(w);
            if (builtSignature != null && !builtSignature.equals(signature())) {
                final int sy = getScrollY();
                refreshIfStale();
                if (sy > 0) {
                    post(new Runnable() {
                        @Override
                        public void run() {
                            scrollTo(0, sy);
                        }
                    });
                }
            }
        }
        super.onMeasure(widthSpec, heightSpec);
    }

    @Override
    protected void onConfigurationChanged(android.content.res.Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        lastMeasuredWidthPx = -1;
        requestLayout();
    }

    @Override
    protected void onLayout(boolean changed, int l, int t, int r, int b) {
        super.onLayout(changed, l, t, r, b);
        measureLogo();
        updateFocal();
    }

    @Override
    protected void onScrollChanged(int l, int t, int oldl, int oldt) {
        super.onScrollChanged(l, t, oldl, oldt);
        noteInteraction();
        updateFocal();
    }

    /** Logo centre in content coordinates (relative to this ScrollView's child). */
    private void measureLogo() {
        View v = logoView;
        if (v == null || v.getWidth() == 0) {
            logoContentX = -1f;
            return;
        }
        float x = v.getWidth() / 2f;
        float y = v.getHeight() / 2f;
        View cur = v;
        while (cur != null && cur != this) {
            x += cur.getLeft();
            y += cur.getTop();
            Object p = cur.getParent();
            cur = p instanceof View ? (View) p : null;
        }
        if (cur != this) {
            logoContentX = -1f;
            return;
        }
        logoContentX = x;
        logoContentY = y;
        logoHalf = v.getWidth() / 2f;
    }

    /** The light layers follow the logo at 0.7x of the scroll, so they lag 0.3x behind it (parallax). */
    private void updateFocal() {
        if (backdrop == null || logoContentX < 0) {
            return;
        }
        float sy = getScrollY();
        backdrop.setFocal(logoContentX, logoContentY - sy * VeloMotionSpec.PARALLAX, logoHalf);
    }

    /** Search tapped: rays + aura zoom 1.0 → 1.15 and vanish in 180 ms ("jumping wavelength"). */
    private void warpOut() {
        if (backdrop == null) {
            return;
        }
        animateWarp(1f, VeloMotion.WARP_MS);
        postDelayed(warpWatch, 300);
    }

    /** Brings the layers back softly once the search overlay is gone. */
    public void warpIn() {
        removeCallbacks(warpWatch);
        activeUntilUptime = android.os.SystemClock.uptimeMillis() + IDLE_REST_MS;
        updateBreathing();
        if (backdrop == null || backdrop.getWarp() == 0f) {
            return;
        }
        animateWarp(0f, VeloMotion.SCREEN_MS);
    }

    private final Runnable warpWatch = new Runnable() {
        @Override
        public void run() {
            if (backdrop == null || !isAttachedToWindow() || getWindowVisibility() != VISIBLE || !hasWindowFocus()) {
                return;
            }
            if (listener != null && listener.isSearchOverlayOpen()) {
                postDelayed(this, 300);
            } else {
                warpIn();
            }
        }
    };

    private void animateWarp(float to, long baseMs) {
        if (warpAnim != null) {
            warpAnim.cancel();
            warpAnim = null;
        }
        final VeloWarpBackdrop bd = backdrop;
        long d = VeloMotion.duration(getContext(), baseMs, false);
        if (d <= 0 || !VeloMotion.spatial(getContext()) || !isShown()) {
            bd.setWarp(to);
            return;
        }
        warpAnim = android.animation.ValueAnimator.ofFloat(bd.getWarp(), to);
        warpAnim.setDuration(d);
        warpAnim.setInterpolator(to > 0f ? VeloMotion.EMPHASIZED : VeloMotion.DECELERATE);
        warpAnim.addUpdateListener(new android.animation.ValueAnimator.AnimatorUpdateListener() {
            @Override
            public void onAnimationUpdate(android.animation.ValueAnimator a) {
                bd.setWarp((Float) a.getAnimatedValue());
            }
        });
        warpAnim.start();
    }

    private void stopWarpAnimators() {
        if (warpAnim != null) {
            warpAnim.cancel();
            warpAnim = null;
        }
        removeCallbacks(warpWatch);
    }

    // breathing: ~30 fps, only while visible, focused and full motion
    private final Runnable breathTick = new Runnable() {
        @Override
        public void run() {
            if (!breathing) {
                return;
            }
            if (!shouldBreathe()) {
                if (tilt != null) {
                    tilt.stop(); // covered or hidden: no sensor
                }
                breathing = false;
                return;
            }
            if (tilt != null && playFx) {
                tilt.start(); // no-op while already running
            }
            VeloWarpBackdrop bd = backdrop;
            if (bd != null && !bd.isBare() && bd.getWarp() < 1f) {
                long now = android.os.SystemClock.uptimeMillis();
                bd.setBreath(VeloMotionSpec.breathPhase(now - breathEpoch, VeloMotionSpec.BREATH_MS));
                bd.step(now);
            }
            postDelayed(this, bd != null && bd.isStealth() ? 50 : 33); // midnight stars: 20 fps is plenty
        }
    };

    private static final long IDLE_REST_MS = 20_000L;
    private long activeUntilUptime = android.os.SystemClock.uptimeMillis() + IDLE_REST_MS;

    private void noteInteraction() {
        activeUntilUptime = android.os.SystemClock.uptimeMillis() + IDLE_REST_MS;
        if (!breathing && shouldBreathe()) {
            updateBreathing();
        }
    }

    private boolean shouldBreathe() {
        if (backdrop == null || (backdrop.isStealth() && !playFx) || !isAttachedToWindow() || !isShown()
                || !hasWindowFocus()
                || (!fingerDown && android.os.SystemClock.uptimeMillis() >= activeUntilUptime)
                || !VeloMotion.spatial(getContext())
                || (listener != null && listener.isSearchOverlayOpen())) {
            return false;
        }
        return true;
    }

    // ------------------------------------------------------------------ 1.1.7 tilt parallax + clock

    private boolean playFx = false;
    private View tiltNear;
    private View tiltFar;
    private VeloPlayFx.Tilt tilt;

    /** Shortcuts drift with the tilt, the logo half as much the other way, the stars further back. */
    private void syncTilt(boolean on) {
        if (!on || !playFx || (tiltNear == null && tiltFar == null)) {
            if (tilt != null) {
                tilt.stop();
            }
            return;
        }
        if (tilt == null) {
            tilt = new VeloPlayFx.Tilt(getContext(), new VeloPlayFx.TiltListener() {
                @Override
                public void onTilt(float dx, float dy) {
                    if (tiltNear != null) {
                        tiltNear.setTranslationX(dx);
                        tiltNear.setTranslationY(dy);
                    }
                    if (tiltFar != null) {
                        tiltFar.setTranslationX(-dx * 0.5f);
                        tiltFar.setTranslationY(-dy * 0.5f);
                    }
                    if (backdrop != null) {
                        backdrop.setStarShift(-dx * 0.8f, -dy * 0.8f);
                    }
                }
            });
        }
        tilt.start();
    }

    private void updateBreathing() {
        if (shouldBreathe()) {
            if (!breathing) {
                breathing = true;
                removeCallbacks(breathTick);
                post(breathTick);
            }
        } else if (breathing) {
            breathing = false;
            removeCallbacks(breathTick);
        }
        syncTilt(breathing);
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        updateBreathing();
        postDelayed(shimmerSoon, 220);
    }

    @Override
    protected void onDetachedFromWindow() {
        if (tilt != null) {
            tilt.stop();
        }
        breathing = false;
        removeCallbacks(breathTick);
        removeCallbacks(touchTick);
        removeCallbacks(shimmerSoon);
        fingerDown = false;
        stopWarpAnimators();
        if (backdrop != null) {
            backdrop.setWarp(0f);
        }
        super.onDetachedFromWindow();
    }

    @Override
    protected void onVisibilityChanged(View changedView, int visibility) {
        super.onVisibilityChanged(changedView, visibility);
        if (backdrop != null && visibility == VISIBLE && isShown()
                && (listener == null || !listener.isSearchOverlayOpen())) {
            stopWarpAnimators();
            backdrop.setWarp(0f);
        }
        if (visibility == VISIBLE && isShown()) {
            activeUntilUptime = android.os.SystemClock.uptimeMillis() + IDLE_REST_MS;
            removeCallbacks(shimmerSoon);
            postDelayed(shimmerSoon, 220);
        }
        updateBreathing();
    }

    @Override
    protected void onWindowVisibilityChanged(int visibility) {
        super.onWindowVisibilityChanged(visibility);
        if (visibility != VISIBLE) {
            removeCallbacks(warpWatch);
        } else if (backdrop != null && backdrop.getWarp() > 0f) {
            if (listener != null && listener.isSearchOverlayOpen()) {
                removeCallbacks(warpWatch);
                postDelayed(warpWatch, 300);
            } else {
                warpIn();
            }
        }
        updateBreathing();
    }

    @Override
    public void onWindowFocusChanged(boolean hasWindowFocus) {
        super.onWindowFocusChanged(hasWindowFocus);
        if (hasWindowFocus) {
            activeUntilUptime = android.os.SystemClock.uptimeMillis() + IDLE_REST_MS;
            if (backdrop != null && backdrop.getWarp() > 0f) {
                if (listener != null && listener.isSearchOverlayOpen()) {
                    removeCallbacks(warpWatch);
                    postDelayed(warpWatch, 300);
                } else {
                    warpIn();
                }
            }
        } else {
            removeCallbacks(warpWatch);
        }
        updateBreathing();
    }

    private static int blend(int base, int over, float a) {
        int r = Math.round(((base >> 16) & 0xFF) * (1 - a) + ((over >> 16) & 0xFF) * a);
        int g = Math.round(((base >> 8) & 0xFF) * (1 - a) + ((over >> 8) & 0xFF) * a);
        int b = Math.round((base & 0xFF) * (1 - a) + (over & 0xFF) * a);
        return 0xFF000000 | (r << 16) | (g << 8) | b;
    }

    private static String monogram(String title, String url) {
        String src = !TextUtils.isEmpty(title) ? title : UrlClassifier.formatDisplayHost(url);
        for (int i = 0; i < src.length(); i++) {
            char c = src.charAt(i);
            if (Character.isLetterOrDigit(c)) {
                return String.valueOf(c).toUpperCase(Locale.ROOT);
            }
        }
        return Color.WHITE != 0 ? "W" : "V";
    }
}
