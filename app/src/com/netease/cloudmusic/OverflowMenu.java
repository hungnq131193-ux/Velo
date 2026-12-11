package com.netease.cloudmusic;

import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.PopupWindow;
import android.widget.ScrollView;
import android.widget.TextView;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * Top-right overflow menu (`⋮`):
 * - Top 5-icon Quick Action Bar (Forward, Bookmark, Downloads, Site Info, Reload/Stop)
 * - 4-column icon grid (icon tile + two-line label); toggles show an accent tile when on
 */
public final class OverflowMenu {

    public static final int ACTION_FORWARD = 1;
    public static final int ACTION_TOGGLE_BOOKMARK = 2;
    public static final int ACTION_DOWNLOADS = 3;
    public static final int ACTION_SITE_INFO = 4;
    public static final int ACTION_RELOAD_OR_STOP = 5;

    public static final int ACTION_NEW_TAB = 10;
    public static final int ACTION_NEW_INCOGNITO_TAB = 11;
    public static final int ACTION_HISTORY = 12;
    public static final int ACTION_BOOKMARKS = 13;
    public static final int ACTION_FIND_IN_PAGE = 14;
    public static final int ACTION_TOGGLE_DESKTOP = 15;
    public static final int ACTION_SHIELDS = 16;
    public static final int ACTION_SECURE_DNS = 17;
    public static final int ACTION_SETTINGS = 18;
    public static final int ACTION_TRANSLATE = 19;
    public static final int ACTION_TOGGLE_WEB_DARK = 20;
    public static final int ACTION_READER = 21;
    public static final int ACTION_MEDIA = 22;
    public static final int ACTION_ZAPPER = 23;
    public static final int ACTION_SAVE_PAGE = 24;

    public interface Callback {
        void onMenuAction(int actionId);
    }

    private static final List<String> QUICK_LABELS = Collections.unmodifiableList(Arrays.asList(
            "Tiến tới",
            "Đánh dấu trang",
            "Tệp đã tải xuống",
            "Thông tin trang",
            "Tải lại"
    ));

    private static final List<String> ROW_LABELS = Collections.unmodifiableList(Arrays.asList(
            "Tab mới",
            "Tab ẩn danh mới",
            "Lịch sử",
            "Tệp đã tải xuống",
            "Dấu trang",
            "Tìm trong trang",
            "Dịch trang",
            "Chế độ đọc",
            "Trang web cho máy tính",
            "Làm tối trang web",
            "Âm thanh & phát nhạc",
            "Lưu trang & ngoại tuyến",
            "Chặn quảng cáo",
            "Ẩn phần tử trên trang",
            "DNS bảo mật",
            "Cài đặt"
    ));

    private OverflowMenu() {
    }

    public static List<String> quickActionLabels() {
        return QUICK_LABELS;
    }

    public static List<String> menuRowLabels() {
        return ROW_LABELS;
    }

    public static boolean shouldAnchorPopupUpward(int anchorScreenY, int screenHeightPx) {
        return screenHeightPx > 0 && anchorScreenY > (screenHeightPx / 2);
    }

    public static void show(Context ctx, View anchor, boolean incognito,
                            boolean canGoForward, boolean isBookmarked, boolean isLoading,
                            boolean isDesktopSite, long blockedCount, final Callback cb) {
        show(ctx, anchor, incognito, canGoForward, isBookmarked, isLoading, isDesktopSite,
                blockedCount, false, false, true, cb);
    }

    public static void show(Context ctx, View anchor, boolean incognito,
                            boolean canGoForward, boolean isBookmarked, boolean isLoading,
                            boolean isDesktopSite, long blockedCount, boolean isTranslated,
                            boolean webDarkOn, boolean onWebPage, final Callback cb) {
        if (ctx == null || anchor == null) {
            return;
        }
        boolean dark = VeloTheme.isDark(ctx, incognito);
        int cardBg = VeloTheme.surfaceElevated(ctx, incognito);
        int border = VeloTheme.divider(ctx, incognito);
        int textPri = VeloTheme.textPrimary(ctx, incognito);
        int textSec = VeloTheme.textSecondary(ctx, incognito);
        int accent = VeloTheme.accent(ctx, incognito);

        LinearLayout card = new LinearLayout(ctx);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(VeloTheme.rounded(ctx, cardBg, 24f, dark ? 1 : 0, border));
        card.setPadding(VeloTheme.dp(ctx, 6), VeloTheme.dp(ctx, 8), VeloTheme.dp(ctx, 6), VeloTheme.dp(ctx, 8));

        int screenW = ctx.getResources().getDisplayMetrics().widthPixels;
        int width = Math.min(screenW - VeloTheme.dp(ctx, 16), VeloTheme.dp(ctx, 360));
        final PopupWindow popup = new AnimatedPopup(card, width);
        // The popup background carries the rounded shape so the elevation shadow follows it.
        popup.setBackgroundDrawable(card.getBackground());
        card.setBackground(null);
        popup.setElevation(VeloTheme.dp(ctx, 16));
        if (android.os.Build.VERSION.SDK_INT >= 23) {
            popup.setEnterTransition(null);
        }
        // The window itself does not animate; the content grows from the menu button's corner instead.
        popup.setAnimationStyle(0);
        popup.setOutsideTouchable(true);

        // 1. Top 5-icon Quick Action Bar 
        LinearLayout quickBar = new LinearLayout(ctx);
        quickBar.setOrientation(LinearLayout.HORIZONTAL);
        quickBar.setGravity(Gravity.CENTER_VERTICAL);
        quickBar.setMinimumHeight(VeloTheme.dp(ctx, 52));
        quickBar.setPadding(VeloTheme.dp(ctx, 2), VeloTheme.dp(ctx, 2),
                VeloTheme.dp(ctx, 2), VeloTheme.dp(ctx, 6));

        quickBar.addView(quickIcon(ctx, dark, VeloIcons.FORWARD, QUICK_LABELS.get(0),
                canGoForward ? textPri : textSec, canGoForward, popup, cb, ACTION_FORWARD));
        quickBar.addView(quickIcon(ctx, dark, VeloIcons.STAR, QUICK_LABELS.get(1),
                isBookmarked ? accent : textPri, true, popup, cb, ACTION_TOGGLE_BOOKMARK));
        quickBar.addView(quickIcon(ctx, dark, VeloIcons.DOWNLOAD, QUICK_LABELS.get(2),
                textPri, true, popup, cb, ACTION_DOWNLOADS));
        quickBar.addView(quickIcon(ctx, dark, VeloIcons.INFO, QUICK_LABELS.get(3),
                textPri, true, popup, cb, ACTION_SITE_INFO));
        quickBar.addView(quickIcon(ctx, dark, isLoading ? VeloIcons.CLOSE : VeloIcons.REFRESH,
                isLoading ? "Dừng tải" : QUICK_LABELS.get(4),
                textPri, true, popup, cb, ACTION_RELOAD_OR_STOP));
        card.addView(quickBar);
        card.addView(dividerView(ctx, border));

        // 2. Icon grid (4 columns, scrolls when the screen is short)
        ScrollView scroll = new ScrollView(ctx);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        GridBuilder grid = new GridBuilder(ctx, dark, incognito, popup, cb);
        grid.add(VeloIcons.PLUS, "Tab mới", ACTION_NEW_TAB);
        grid.add(VeloIcons.INCOGNITO, "Tab ẩn danh mới", ACTION_NEW_INCOGNITO_TAB);
        grid.add(VeloIcons.CLOCK, "Lịch sử", ACTION_HISTORY);
        grid.add(VeloIcons.BOOKMARK, "Dấu trang", ACTION_BOOKMARKS);
        grid.add(VeloIcons.FIND, "Tìm trong trang", ACTION_FIND_IN_PAGE);
        if (onWebPage) {
            grid.addToggle(VeloIcons.TRANSLATE, isTranslated ? "Xem bản gốc" : "Dịch trang",
                    isTranslated, ACTION_TRANSLATE);
            grid.add(VeloIcons.BOOK, "Chế độ đọc", ACTION_READER);
        }
        grid.addToggle(VeloIcons.MONITOR, "Trang web cho máy tính", isDesktopSite, ACTION_TOGGLE_DESKTOP);
        grid.addToggle(VeloIcons.MOON, "Làm tối trang web", webDarkOn, ACTION_TOGGLE_WEB_DARK);
        grid.add(VeloIcons.VOLUME, "Âm thanh & phát nhạc", ACTION_MEDIA);
        grid.add(VeloIcons.PAGE, "Lưu trang & ngoại tuyến", ACTION_SAVE_PAGE);
        grid.addBadge(VeloIcons.SHIELD, "Chặn quảng cáo", formatBadge(blockedCount), ACTION_SHIELDS);
        if (onWebPage) {
            grid.add(VeloIcons.TARGET, "Ẩn phần tử trên trang", ACTION_ZAPPER);
        }
        grid.add(VeloIcons.DNS, "DNS bảo mật", ACTION_SECURE_DNS);
        grid.add(VeloIcons.SETTINGS, "Cài đặt", ACTION_SETTINGS);
        scroll.addView(grid.finish());
        int maxMenuH = Math.round(ctx.getResources().getDisplayMetrics().heightPixels * 0.72f);
        int scrollH = maxMenuH >= VeloTheme.dp(ctx, 520)
                ? ViewGroup.LayoutParams.WRAP_CONTENT
                : maxMenuH;
        card.addView(scroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                scrollH));

        int[] loc = new int[2];
        anchor.getLocationOnScreen(loc);
        int screenH = ctx.getResources().getDisplayMetrics().heightPixels;
        boolean upward = shouldAnchorPopupUpward(loc[1], screenH);
        if (upward) {
            int bottomOffset = Math.max(VeloTheme.dp(ctx, 8),
                    (screenH - loc[1]) + VeloTheme.dp(ctx, 4));
            popup.showAtLocation(anchor, Gravity.BOTTOM | Gravity.END,
                    VeloTheme.dp(ctx, 8), bottomOffset);
        } else {
            popup.showAsDropDown(anchor, -width + anchor.getWidth() - VeloTheme.dp(ctx, 6),
                    -anchor.getHeight() + VeloTheme.dp(ctx, 6));
        }
        ((AnimatedPopup) popup).animateIn(upward);
    }

    /**
     * Popup whose content scales from 0.92 to 1 and fades in from the menu button's corner (160 ms); a
     * dismiss runs the reverse (70 % of the time) before the window is removed.
     */
    private static final class AnimatedPopup extends PopupWindow {
        private boolean closing = false;

        AnimatedPopup(View content, int width) {
            super(content, width, ViewGroup.LayoutParams.WRAP_CONTENT, true);
        }

        private View frame() {
            View c = getContentView();
            View root = c != null ? c.getRootView() : null;
            return root != null ? root : c;
        }

        void animateIn(final boolean upward) {
            final View f = frame();
            if (f == null || !VeloMotion.enabled(f.getContext())) {
                return;
            }
            f.setAlpha(0f);
            f.post(new Runnable() {
                @Override
                public void run() {
                    f.setPivotX(f.getWidth());
                    f.setPivotY(upward ? f.getHeight() : 0f);
                    VeloMotion.show(f, VeloMotion.SMALL_MS, 0.92f, 0f, null);
                }
            });
        }

        @Override
        public void dismiss() {
            final View f = frame();
            if (closing || f == null || !isShowing() || !VeloMotion.enabled(f.getContext())) {
                superDismiss();
                return;
            }
            closing = true;
            f.animate().cancel();
            f.animate().alpha(0f).scaleX(0.96f).scaleY(0.96f)
                    .setDuration(VeloMotion.duration(f.getContext(), VeloMotion.SMALL_MS, true))
                    .setInterpolator(VeloMotion.ACCELERATE)
                    .withEndAction(new Runnable() {
                        @Override
                        public void run() {
                            superDismiss();
                        }
                    }).start();
        }

        private void superDismiss() {
            try {
                super.dismiss();
            } catch (RuntimeException e) {
                VeloLog.w("OverflowMenu", "popup already gone", e);
            }
        }
    }

    private static View quickIcon(Context ctx, boolean dark, String path, String desc,
                                  int tint, final boolean enabled, final PopupWindow popup,
                                  final Callback cb, final int actionId) {
        ImageView iv = new ImageView(ctx);
        iv.setImageDrawable(VeloIcons.stroke(ctx, path, 20, tint));
        int p = VeloTheme.dp(ctx, 12);
        iv.setPadding(p, p, p, p);
        iv.setContentDescription(desc);
        iv.setAlpha(enabled ? 1.0f : 0.35f);
        iv.setEnabled(enabled);
        if (enabled) {
            iv.setBackground(VeloTheme.ripple(ctx, dark ? 0x14FFFFFF : 0x0B17191F, 22f, dark));
            iv.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    popup.dismiss();
                    if (cb != null) cb.onMenuAction(actionId);
                }
            });
        }
        return new LinearLayout.LayoutParams(0, VeloTheme.dp(ctx, 44), 1f) != null ? applyWeight(iv, ctx) : iv;
    }

    private static View applyWeight(View v, Context ctx) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, VeloTheme.dp(ctx, 44), 1f);
        lp.leftMargin = VeloTheme.dp(ctx, 3);
        lp.rightMargin = VeloTheme.dp(ctx, 3);
        v.setLayoutParams(lp);
        return v;
    }

    private static View menuRow(Context ctx, boolean dark, String iconPath,
                                String label, String badge, int textPri, int badgeColor,
                                final PopupWindow popup, final Callback cb, final int actionId) {
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(VeloTheme.dp(ctx, 46));
        row.setPadding(VeloTheme.dp(ctx, 12), VeloTheme.dp(ctx, 10),
                VeloTheme.dp(ctx, 14), VeloTheme.dp(ctx, 10));
        row.setBackground(VeloTheme.ripple(ctx, Color.TRANSPARENT, 14f, dark));

        ImageView ic = new ImageView(ctx);
        ic.setImageDrawable(VeloIcons.stroke(ctx, iconPath, 20, textPri));
        row.addView(ic, new LinearLayout.LayoutParams(VeloTheme.dp(ctx, 22), VeloTheme.dp(ctx, 22)));

        TextView tv = VeloTheme.text(ctx, label, 15f, textPri, false);
        tv.setPadding(VeloTheme.dp(ctx, 16), 0, VeloTheme.dp(ctx, 8), 0);
        row.addView(tv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        if (badge != null && !badge.isEmpty()) {
            TextView b = VeloTheme.text(ctx, badge, 11.5f, badgeColor, true);
            b.setPadding(VeloTheme.dp(ctx, 8), VeloTheme.dp(ctx, 3), VeloTheme.dp(ctx, 8), VeloTheme.dp(ctx, 3));
            b.setBackground(VeloTheme.rounded(ctx, VeloTheme.accentSoft(ctx, dark), 10f, 0, 0));
            row.addView(b);
        }

        row.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                popup.dismiss();
                if (cb != null) cb.onMenuAction(actionId);
            }
        });
        return row;
    }

    private static View toggleRow(Context ctx, boolean dark, String icon, String label, boolean checked,
                                  int textPri, int textSec, int accent,
                                  final PopupWindow popup, final Callback cb, final int actionId) {
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(VeloTheme.dp(ctx, 46));
        row.setPadding(VeloTheme.dp(ctx, 12), VeloTheme.dp(ctx, 8),
                VeloTheme.dp(ctx, 12), VeloTheme.dp(ctx, 8));
        row.setBackground(VeloTheme.ripple(ctx, Color.TRANSPARENT, 14f, dark));

        ImageView ic = new ImageView(ctx);
        ic.setImageDrawable(VeloIcons.stroke(ctx, icon, 20, textPri));
        row.addView(ic, new LinearLayout.LayoutParams(VeloTheme.dp(ctx, 22), VeloTheme.dp(ctx, 22)));

        TextView tv = VeloTheme.text(ctx, label, 15f, textPri, false);
        tv.setPadding(VeloTheme.dp(ctx, 16), 0, VeloTheme.dp(ctx, 8), 0);
        row.addView(tv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        View sw = VeloTheme.toggle(ctx, checked, accent, dark ? 0xFF3A3D45 : 0xFFD5D8E0);
        row.addView(sw);

        row.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                popup.dismiss();
                if (cb != null) cb.onMenuAction(actionId);
            }
        });
        return row;
    }

    static String formatBadge(long n) {
        if (n <= 0) return null;
        if (n < 1000) return String.valueOf(n);
        if (n < 1000000) return (n / 1000) + "K";
        return (n / 1000000) + "M";
    }

    /** Builds the grid rows: each cell is a rounded icon tile with the label under it. */
    private static final class GridBuilder {
        private static final int COLUMNS = 4;
        private final Context ctx;
        private final boolean dark;
        private final PopupWindow popup;
        private final Callback cb;
        private final int textPri;
        private final int accent;
        private final int tileBg;
        private final int tileOnBg;
        private final LinearLayout root;
        private LinearLayout row;
        private int inRow = 0;

        GridBuilder(Context ctx, boolean dark, boolean incognito, PopupWindow popup, Callback cb) {
            this.ctx = ctx;
            this.dark = dark;
            this.popup = popup;
            this.cb = cb;
            this.textPri = VeloTheme.textPrimary(ctx, incognito);
            this.accent = VeloTheme.accent(ctx, incognito);
            this.tileBg = dark ? 0x1AFFFFFF : 0x0D17191F;
            this.tileOnBg = VeloTheme.accentSoft(ctx, incognito);
            root = new LinearLayout(ctx);
            root.setOrientation(LinearLayout.VERTICAL);
            root.setPadding(0, VeloTheme.dp(ctx, 4), 0, VeloTheme.dp(ctx, 2));
        }

        void add(String icon, String label, int action) {
            cell(icon, label, false, null, action);
        }

        void addToggle(String icon, String label, boolean on, int action) {
            cell(icon, label, on, null, action);
        }

        void addBadge(String icon, String label, String badge, int action) {
            cell(icon, label, false, badge, action);
        }

        private void cell(String icon, String label, boolean on, String badge, final int action) {
            if (row == null || inRow == COLUMNS) {
                row = new LinearLayout(ctx);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setBaselineAligned(false);
                root.addView(row, new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
                inRow = 0;
            }
            LinearLayout c = new LinearLayout(ctx);
            c.setOrientation(LinearLayout.VERTICAL);
            c.setGravity(Gravity.CENTER_HORIZONTAL);
            c.setPadding(VeloTheme.dp(ctx, 2), VeloTheme.dp(ctx, 8), VeloTheme.dp(ctx, 2), VeloTheme.dp(ctx, 6));
            c.setBackground(VeloTheme.ripple(ctx, Color.TRANSPARENT, 16f, dark));
            c.setContentDescription(label);

            android.widget.FrameLayout tile = new android.widget.FrameLayout(ctx);
            tile.setBackground(VeloTheme.rounded(ctx, on ? tileOnBg : tileBg, 16f, 0, 0));
            ImageView ic = new ImageView(ctx);
            ic.setImageDrawable(VeloIcons.stroke(ctx, icon, 22, on ? accent : textPri));
            android.widget.FrameLayout.LayoutParams ilp = new android.widget.FrameLayout.LayoutParams(
                    VeloTheme.dp(ctx, 24), VeloTheme.dp(ctx, 24), Gravity.CENTER);
            tile.addView(ic, ilp);
            if (on) {
                View dot = new View(ctx);
                dot.setBackground(VeloTheme.rounded(ctx, accent, 4f, 0, 0));
                android.widget.FrameLayout.LayoutParams dlp = new android.widget.FrameLayout.LayoutParams(
                        VeloTheme.dp(ctx, 7), VeloTheme.dp(ctx, 7), Gravity.TOP | Gravity.END);
                dlp.topMargin = VeloTheme.dp(ctx, 6);
                dlp.rightMargin = VeloTheme.dp(ctx, 6);
                tile.addView(dot, dlp);
            }
            if (badge != null) {
                TextView b = VeloTheme.text(ctx, badge, 9.5f, 0xFFFFFFFF, true);
                b.setPadding(VeloTheme.dp(ctx, 5), VeloTheme.dp(ctx, 1), VeloTheme.dp(ctx, 5), VeloTheme.dp(ctx, 1));
                b.setBackground(VeloTheme.rounded(ctx, accent, 8f, 0, 0));
                android.widget.FrameLayout.LayoutParams blp = new android.widget.FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                        Gravity.TOP | Gravity.END);
                tile.addView(b, blp);
            }
            c.addView(tile, new LinearLayout.LayoutParams(VeloTheme.dp(ctx, 50), VeloTheme.dp(ctx, 50)));

            TextView tv = VeloTheme.text(ctx, label, 11.5f, on ? accent : textPri, false);
            tv.setGravity(Gravity.CENTER_HORIZONTAL);
            tv.setMaxLines(2);
            tv.setEllipsize(android.text.TextUtils.TruncateAt.END);
            tv.setLineSpacing(0f, 0.95f);
            LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            tlp.topMargin = VeloTheme.dp(ctx, 6);
            c.addView(tv, tlp);

            c.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    popup.dismiss();
                    if (cb != null) cb.onMenuAction(action);
                }
            });
            VeloMotion.pressFeedback(c);
            row.addView(c, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            inRow++;
        }

        View finish() {
            if (row != null) {
                while (inRow < COLUMNS) {
                    row.addView(new View(ctx), new LinearLayout.LayoutParams(0, 1, 1f));
                    inRow++;
                }
            }
            return root;
        }
    }

    private static View dividerView(Context ctx, int color) {
        View v = new View(ctx);
        v.setBackgroundColor(color);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 1);
        lp.topMargin = VeloTheme.dp(ctx, 4);
        lp.bottomMargin = VeloTheme.dp(ctx, 4);
        lp.leftMargin = VeloTheme.dp(ctx, 12);
        lp.rightMargin = VeloTheme.dp(ctx, 12);
        v.setLayoutParams(lp);
        return v;
    }
}
