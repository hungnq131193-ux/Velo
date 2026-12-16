package com.velo.browser;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.app.DownloadManager;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.webkit.CookieManager;
import android.webkit.WebStorage;
import android.webkit.WebView;
import android.widget.CompoundButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * Clean Material 3 bottom sheets & dialogs:
 * Site Info, Bookmarks, History + Clear Browsing Data, Downloads, Settings, and Long-Press Context Menu.
 */
public final class VeloSheets {

    public interface BrowserActions {
        void openUrlInCurrentTab(String url);
        void openUrlInNewTab(String url, boolean incognito);
        /** Opens {@code url} in a new tab of the current mode without leaving the current page. */
        void openUrlInBackgroundTab(String url);
        void reloadCurrentTab();
        void clearAllWebViewCaches();
        void onThemeChanged();
    }

    private VeloSheets() {
    }

    public static void showSiteInfoSheet(final Activity act, final String currentUrl,
                                         final boolean incognito, final BrowserActions actions) {
        if (act == null) {
            return;
        }
        final Dialog d = bottomDialog(act);
        LinearLayout sheet = sheetRoot(act, incognito);

        boolean isNtp = currentUrl == null || currentUrl.startsWith("velo://");
        boolean isHttps = !isNtp && currentUrl.startsWith("https://");
        boolean isLoopback = !isNtp && UrlClassifier.isLoopbackUrl(currentUrl);

        LinearLayout head = new LinearLayout(act);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);

        ImageView lockIc = new ImageView(act);
        lockIc.setImageDrawable(VeloIcons.stroke(act,
                isHttps ? VeloIcons.LOCK : (isNtp ? VeloIcons.INFO : VeloIcons.WARNING), 21,
                isHttps ? VeloTheme.accent(act, incognito) : VeloTheme.textPrimary(act, incognito)));
        head.addView(lockIc, new LinearLayout.LayoutParams(VeloTheme.dp(act, 24), VeloTheme.dp(act, 24)));

        LinearLayout titleCol = new LinearLayout(act);
        titleCol.setOrientation(LinearLayout.VERTICAL);
        titleCol.setPadding(VeloTheme.dp(act, 12), 0, 0, 0);
        String statusTitle = isNtp ? "Trang Tab mới Velo"
                : (isHttps ? "Kết nối an toàn (HTTPS)" : (isLoopback ? "Máy chủ cục bộ (Loopback)" : "Kết nối không mã hóa"));
        titleCol.addView(VeloTheme.text(act, statusTitle, 16f, VeloTheme.textPrimary(act, incognito), true));
        TextView fullUrlTv = VeloTheme.text(act, isNtp ? "velo://newtab" : currentUrl, 12f,
                VeloTheme.textSecondary(act, incognito), false);
        fullUrlTv.setMaxLines(2);
        fullUrlTv.setEllipsize(TextUtils.TruncateAt.END);
        fullUrlTv.setPadding(0, VeloTheme.dp(act, 2), 0, 0);
        titleCol.addView(fullUrlTv);
        head.addView(titleCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        sheet.addView(head);

        if (!isNtp) {
            final String host = UrlClassifier.extractHost(currentUrl);
            boolean shieldsOn = ShieldsEngine.isSiteShieldsEnabled(currentUrl);
            int blockedHere = ShieldsEngine.getSiteBlockedCount(currentUrl);

            LinearLayout shieldRow = new LinearLayout(act);
            shieldRow.setOrientation(LinearLayout.HORIZONTAL);
            shieldRow.setGravity(Gravity.CENTER_VERTICAL);
            shieldRow.setPadding(VeloTheme.dp(act, 12), VeloTheme.dp(act, 12),
                    VeloTheme.dp(act, 12), VeloTheme.dp(act, 12));
            shieldRow.setBackground(VeloTheme.rounded(act, VeloTheme.surface(act, incognito),
                    14f, 1, VeloTheme.divider(act, incognito)));

            LinearLayout sCol = new LinearLayout(act);
            sCol.setOrientation(LinearLayout.VERTICAL);
            sCol.addView(VeloTheme.text(act, "Chặn quảng cáo trên " + host, 14.5f,
                    VeloTheme.textPrimary(act, incognito), true));
            sCol.addView(VeloTheme.text(act, "Đã chặn " + blockedHere + " mục trên tên miền này",
                    12f, VeloTheme.textSecondary(act, incognito), false));
            shieldRow.addView(sCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            Switch sw = new Switch(act);
            sw.setChecked(shieldsOn);
            sw.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
                @Override
                public void onCheckedChanged(CompoundButton btn, boolean checked) {
                    ShieldsEngine.setSiteShieldsEnabled(act, currentUrl, checked, incognito);
                    if (actions != null) actions.reloadCurrentTab();
                }
            });
            shieldRow.addView(sw);
            LinearLayout.LayoutParams srlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            srlp.topMargin = VeloTheme.dp(act, 14);
            sheet.addView(shieldRow, srlp);

            sheet.addView(sheetActionRow(act, incognito, VeloIcons.COPY, "Sao chép địa chỉ trang", new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    d.dismiss();
                    copyText(act, currentUrl);
                }
            }));

            sheet.addView(sheetActionRow(act, incognito, VeloIcons.SHARE, "Chia sẻ liên kết", new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    d.dismiss();
                    shareUrl(act, currentUrl);
                }
            }));

            sheet.addView(sheetActionRow(act, incognito, VeloIcons.DELETE, "Xóa cookie & dữ liệu trang", new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    d.dismiss();
                    clearSiteCookiesAndStorage(act, currentUrl, incognito);
                    if (actions != null) actions.reloadCurrentTab();
                }
            }));
        }

        showSheet(d, sheet);
    }

    public static void showBookmarksSheet(final Activity act, final boolean incognito,
                                          final BrowserStorage storage, final BrowserActions actions) {
        if (act == null || storage == null) {
            return;
        }
        final Dialog d = bottomDialog(act);
        final LinearLayout sheet = sheetRoot(act, incognito);
        sheet.addView(VeloTheme.text(act, "Dấu trang", 18f, VeloTheme.textPrimary(act, incognito), true));

        ScrollView scroll = new ScrollView(act);
        final LinearLayout listBox = new LinearLayout(act);
        listBox.setOrientation(LinearLayout.VERTICAL);
        listBox.setPadding(0, VeloTheme.dp(act, 10), 0, 0);

        final Runnable render = new Runnable() {
            @Override
            public void run() {
                listBox.removeAllViews();
                List<BrowserStorage.BookmarkItem> items = storage.loadBookmarks();
                if (items.isEmpty()) {
                    TextView empty = VeloTheme.text(act, "Chưa có dấu trang nào đã lưu.", 14f,
                            VeloTheme.textSecondary(act, incognito), false);
                    empty.setPadding(0, VeloTheme.dp(act, 18), 0, VeloTheme.dp(act, 18));
                    listBox.addView(empty);
                    return;
                }
                for (final BrowserStorage.BookmarkItem b : items) {
                    final Runnable self = this;
                    listBox.addView(urlItemRow(act, incognito, b.title, b.url, new View.OnClickListener() {
                        @Override
                        public void onClick(View v) {
                            d.dismiss();
                            if (actions != null) actions.openUrlInCurrentTab(b.url);
                        }
                    }, new View.OnClickListener() {
                        @Override
                        public void onClick(View v) {
                            storage.toggleBookmark(b.title, b.url);
                            self.run();
                        }
                    }));
                }
            }
        };
        render.run();
        scroll.addView(listBox);
        int maxH = Math.round(act.getResources().getDisplayMetrics().heightPixels * 0.62f);
        sheet.addView(scroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, maxH));
        showSheet(d, sheet);
    }

    public static void showHistorySheet(final Activity act, final boolean incognito,
                                        final BrowserStorage storage, final BrowserActions actions) {
        if (act == null || storage == null) {
            return;
        }
        final Dialog d = bottomDialog(act);
        LinearLayout sheet = sheetRoot(act, incognito);

        LinearLayout top = new LinearLayout(act);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.addView(VeloTheme.text(act, "Lịch sử duyệt web", 18f,
                VeloTheme.textPrimary(act, incognito), true),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView clearBtn = VeloTheme.text(act, "Xóa dữ liệu...", 13.5f,
                VeloTheme.accent(act, incognito), true);
        clearBtn.setPadding(VeloTheme.dp(act, 10), VeloTheme.dp(act, 6),
                VeloTheme.dp(act, 4), VeloTheme.dp(act, 6));
        clearBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                d.dismiss();
                confirmClearBrowsingData(act, storage, actions);
            }
        });
        top.addView(clearBtn);
        sheet.addView(top);

        ScrollView scroll = new ScrollView(act);
        final LinearLayout listBox = new LinearLayout(act);
        listBox.setOrientation(LinearLayout.VERTICAL);
        listBox.setPadding(0, VeloTheme.dp(act, 10), 0, 0);

        final Runnable render = new Runnable() {
            @Override
            public void run() {
                listBox.removeAllViews();
                List<BrowserStorage.HistoryItem> items = storage.loadHistory();
                if (items.isEmpty()) {
                    TextView empty = VeloTheme.text(act, "Lịch sử duyệt web trống.", 14f,
                            VeloTheme.textSecondary(act, incognito), false);
                    empty.setPadding(0, VeloTheme.dp(act, 18), 0, VeloTheme.dp(act, 18));
                    listBox.addView(empty);
                    return;
                }
                for (final BrowserStorage.HistoryItem h : items) {
                    final Runnable self = this;
                    listBox.addView(urlItemRow(act, incognito, h.title, h.url, new View.OnClickListener() {
                        @Override
                        public void onClick(View v) {
                            d.dismiss();
                            if (actions != null) actions.openUrlInCurrentTab(h.url);
                        }
                    }, new View.OnClickListener() {
                        @Override
                        public void onClick(View v) {
                            storage.deleteHistoryItem(h.url);
                            self.run();
                        }
                    }));
                }
            }
        };
        render.run();
        scroll.addView(listBox);
        int maxH = Math.round(act.getResources().getDisplayMetrics().heightPixels * 0.62f);
        sheet.addView(scroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, maxH));
        showSheet(d, sheet);
    }

    private static void confirmClearBrowsingData(final Activity act, final BrowserStorage storage,
                                                 final BrowserActions actions) {
        new AlertDialog.Builder(act)
                .setTitle("Xóa dữ liệu duyệt web")
                .setMessage("Xóa toàn bộ lịch sử duyệt web, bộ nhớ đệm hình ảnh, cookie và dữ liệu trang web?")
                .setPositiveButton("Xóa dữ liệu", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int w) {
                        storage.clearHistory();
                        try {
                            CookieManager cm = CookieManager.getInstance();
                            cm.removeAllCookies(null);
                            cm.flush();
                            WebStorage.getInstance().deleteAllData();
                        } catch (RuntimeException e) {
                            VeloLog.w("VeloSheets", "Cookie/WebStorage clear warning", e);
                        }
                        if (actions != null) {
                            actions.clearAllWebViewCaches();
                        }
                        Toast.makeText(act, "Đã xóa dữ liệu duyệt web", Toast.LENGTH_SHORT).show();
                    }
                })
                .setNegativeButton("Hủy", null)
                .show();
    }

    public static void showDownloadsSheet(final Activity act, boolean incognito, BrowserStorage storage) {
        VeloDownloadsActivity.launch(act, incognito);
    }

    public static void showLongPressMenu(final Activity act, WebView.HitTestResult hit,
                                         final String linkUrl, final boolean incognito,
                                         final BrowserActions actions) {
        if (act == null || hit == null) {
            return;
        }
        int type = hit.getType();
        final String extra = hit.getExtra();
        final String targetUrl = !TextUtils.isEmpty(linkUrl) ? linkUrl : extra;
        if (TextUtils.isEmpty(targetUrl)) {
            return;
        }
        final boolean isImage = (type == WebView.HitTestResult.IMAGE_TYPE
                || type == WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE);

        final Dialog d = bottomDialog(act);
        LinearLayout sheet = sheetRoot(act, incognito);
        TextView head = VeloTheme.text(act, targetUrl, 12.5f, VeloTheme.textSecondary(act, incognito), false);
        head.setMaxLines(2);
        head.setEllipsize(TextUtils.TruncateAt.END);
        head.setPadding(0, 0, 0, VeloTheme.dp(act, 8));
        sheet.addView(head);

        sheet.addView(sheetActionRow(act, incognito, VeloIcons.PLUS, "Mở trong tab mới", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                d.dismiss();
                if (actions != null) actions.openUrlInNewTab(targetUrl, incognito);
            }
        }));

        sheet.addView(sheetActionRow(act, incognito, VeloIcons.TABS, "Mở trong tab nền", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                d.dismiss();
                if (actions != null) actions.openUrlInBackgroundTab(targetUrl);
            }
        }));

        if (!incognito) {
            sheet.addView(sheetActionRow(act, false, VeloIcons.INCOGNITO, "Mở trong tab ẩn danh", new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    d.dismiss();
                    if (actions != null) actions.openUrlInNewTab(targetUrl, true);
                }
            }));
        }

        sheet.addView(sheetActionRow(act, incognito, VeloIcons.COPY, "Sao chép địa chỉ liên kết", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                d.dismiss();
                copyText(act, targetUrl);
            }
        }));

        final boolean imageIsWeb = isImage && extra != null
                && (extra.startsWith("https://") || extra.startsWith("http://"));
        if (imageIsWeb && !extra.equals(targetUrl)) {
            sheet.addView(sheetActionRow(act, incognito, VeloIcons.EXTERNAL, "Xem hình ảnh trong tab mới", new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    d.dismiss();
                    if (actions != null) actions.openUrlInNewTab(extra, incognito);
                }
            }));
        }
        if (imageIsWeb) {
            sheet.addView(sheetActionRow(act, incognito, VeloIcons.COPY, "Sao chép địa chỉ hình ảnh", new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    d.dismiss();
                    copyText(act, extra);
                }
            }));
        }

        if (isImage && !TextUtils.isEmpty(extra)) {
            sheet.addView(sheetActionRow(act, incognito, VeloIcons.DOWNLOAD, "Tải hình ảnh xuống", new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    d.dismiss();
                    downloadImage(act, extra, incognito);
                }
            }));
        }

        sheet.addView(sheetActionRow(act, incognito, VeloIcons.SHARE, "Chia sẻ liên kết", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                d.dismiss();
                shareUrl(act, targetUrl);
            }
        }));

        showSheet(d, sheet);
    }

    /** 1.2.6: an image is saved as an image (its own format), never through the video downloader. */
    static void downloadImage(Activity act, String imageUrl, boolean incognito) {
        if (act instanceof VeloBrowserActivity) {
            ((VeloBrowserActivity) act).downloadImageFromPage(imageUrl);
            return;
        }
        if (imageUrl.regionMatches(true, 0, "data:", 0, 5)) {
            PageDownloads.saveDataUri(act, imageUrl, "velo_image", incognito);
            return;
        }
        if (imageUrl.startsWith("https://") || imageUrl.startsWith("http://")) {
            String cookie = null;
            if (!incognito) {
                try {
                    cookie = CookieManager.getInstance().getCookie(imageUrl);
                } catch (RuntimeException e) {
                    cookie = null;
                }
            }
            VeloFileDownloader.start(act, imageUrl, null, null, cookie, null, null, -1L, incognito);
        }
    }

    public static void resolveLinkHrefThenShowMenu(final Activity act, final WebView wv,
                                                   final WebView.HitTestResult hit,
                                                   final boolean incognito,
                                                   final BrowserActions actions) {
        int type = hit.getType();
        if (type == WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE || type == WebView.HitTestResult.SRC_ANCHOR_TYPE) {
            Handler h = new Handler(Looper.getMainLooper()) {
                @Override
                public void handleMessage(android.os.Message msg) {
                    String url = msg.getData().getString("url");
                    showLongPressMenu(act, hit, url, incognito, actions);
                }
            };
            wv.requestFocusNodeHref(h.obtainMessage());
        } else {
            showLongPressMenu(act, hit, null, incognito, actions);
        }
    }

    private static Dialog bottomDialog(Context ctx) {
        Dialog dialog = new Dialog(ctx);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        Window w = dialog.getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            w.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            WindowManager.LayoutParams lp = new WindowManager.LayoutParams();
            lp.copyFrom(w.getAttributes());
            lp.width = WindowManager.LayoutParams.MATCH_PARENT;
            lp.height = WindowManager.LayoutParams.WRAP_CONTENT;
            lp.gravity = Gravity.BOTTOM;
            lp.dimAmount = 0.45f;
            w.setAttributes(lp);
        }
        dialog.setCanceledOnTouchOutside(true);
        return dialog;
    }

    /**
     * Shows a bottom sheet full-width. The window size must be applied after the content is set: with the
     * DayNight theme the floating dialog decor otherwise falls back to WRAP_CONTENT width and the sheet
     * collapses into a narrow strip (History / Bookmarks showed only the delete buttons).
     */
    private static void showSheet(Dialog d, View sheet) {
        d.setContentView(sheet, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        if (d.getWindow() != null) {
            d.getWindow().setWindowAnimations(0); // the sheet slides up with the shared Velo motion instead
        }
        d.show();
        VeloSheet.animateIn(sheet);
        Window w = d.getWindow();
        if (w != null) {
            w.setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.WRAP_CONTENT);
            w.setGravity(Gravity.BOTTOM);
        }
    }

    private static LinearLayout sheetRoot(Context ctx, boolean incognito) {
        LinearLayout sheet = new LinearLayout(ctx);
        sheet.setOrientation(LinearLayout.VERTICAL);
        sheet.setBackground(VeloTheme.rounded(ctx, VeloTheme.surfaceElevated(ctx, incognito),
                24f, 1, VeloTheme.divider(ctx, incognito)));
        int p = VeloTheme.dp(ctx, 18);
        sheet.setPadding(p, VeloTheme.dp(ctx, 12), p, VeloTheme.dp(ctx, 20));

        View handle = new View(ctx);
        handle.setBackground(VeloTheme.rounded(ctx, VeloTheme.divider(ctx, incognito), 99f, 0, 0));
        LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(VeloTheme.dp(ctx, 36), VeloTheme.dp(ctx, 4));
        hlp.gravity = Gravity.CENTER_HORIZONTAL;
        hlp.bottomMargin = VeloTheme.dp(ctx, 14);
        sheet.addView(handle, hlp);
        return sheet;
    }

    private static View sheetActionRow(Context ctx, boolean incognito, String iconPath,
                                       String label, View.OnClickListener listener) {
        boolean dark = VeloTheme.isDark(ctx, incognito);
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(VeloTheme.dp(ctx, 48));
        row.setPadding(VeloTheme.dp(ctx, 12), VeloTheme.dp(ctx, 10),
                VeloTheme.dp(ctx, 12), VeloTheme.dp(ctx, 10));
        row.setBackground(VeloTheme.ripple(ctx, VeloTheme.surfaceElevated(ctx, incognito), 12f, dark));

        ImageView ic = new ImageView(ctx);
        ic.setImageDrawable(VeloIcons.stroke(ctx, iconPath, 20, VeloTheme.textPrimary(ctx, incognito)));
        row.addView(ic, new LinearLayout.LayoutParams(VeloTheme.dp(ctx, 22), VeloTheme.dp(ctx, 22)));

        TextView tv = VeloTheme.text(ctx, label, 15f, VeloTheme.textPrimary(ctx, incognito), false);
        tv.setPadding(VeloTheme.dp(ctx, 14), 0, 0, 0);
        row.addView(tv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        row.setOnClickListener(listener);

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = VeloTheme.dp(ctx, 4);
        row.setLayoutParams(lp);
        return row;
    }

    private static View urlItemRow(Context ctx, boolean incognito, String title, String subtitle,
                                   View.OnClickListener openClick, View.OnClickListener deleteClick) {
        boolean dark = VeloTheme.isDark(ctx, incognito);
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(VeloTheme.dp(ctx, 8), VeloTheme.dp(ctx, 10),
                VeloTheme.dp(ctx, 4), VeloTheme.dp(ctx, 10));
        row.setBackground(VeloTheme.ripple(ctx, VeloTheme.surfaceElevated(ctx, incognito), 10f, dark));

        LinearLayout col = new LinearLayout(ctx);
        col.setOrientation(LinearLayout.VERTICAL);
        TextView t1 = VeloTheme.text(ctx, TextUtils.isEmpty(title) ? subtitle : title,
                14.5f, VeloTheme.textPrimary(ctx, incognito), true);
        t1.setSingleLine(true);
        t1.setEllipsize(TextUtils.TruncateAt.END);
        col.addView(t1);
        TextView t2 = VeloTheme.text(ctx, subtitle, 12f, VeloTheme.textSecondary(ctx, incognito), false);
        t2.setSingleLine(true);
        t2.setEllipsize(TextUtils.TruncateAt.END);
        col.addView(t2);
        row.addView(col, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        if (deleteClick != null) {
            ImageView del = new ImageView(ctx);
            del.setImageDrawable(VeloIcons.stroke(ctx, VeloIcons.CLOSE, 17, VeloTheme.textSecondary(ctx, incognito)));
            int p = VeloTheme.dp(ctx, 9);
            del.setPadding(p, p, p, p);
            del.setContentDescription("Xóa mục");
            del.setOnClickListener(deleteClick);
            row.addView(del, new LinearLayout.LayoutParams(VeloTheme.dp(ctx, 36), VeloTheme.dp(ctx, 36)));
        }
        row.setOnClickListener(openClick);
        return row;
    }

    private static void clearSiteCookiesAndStorage(Context ctx, String pageUrl, boolean incognito) {
        String host = UrlClassifier.extractHost(pageUrl);
        if (TextUtils.isEmpty(host)) {
            return;
        }
        try {
            if (!incognito || android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.P) {
                CookieManager cm = CookieManager.getInstance();
                for (String originUrl : new String[]{"https://" + host, "http://" + host, pageUrl}) {
                    String raw = cm.getCookie(originUrl);
                    if (!TextUtils.isEmpty(raw)) {
                        for (String pair : raw.split(";")) {
                            int eq = pair.indexOf('=');
                            String name = (eq > 0 ? pair.substring(0, eq) : pair).trim();
                            if (!name.isEmpty()) {
                                cm.setCookie(originUrl, name + "=; Expires=Thu, 01 Jan 1970 00:00:01 GMT; Path=/");
                                cm.setCookie(originUrl, name + "=; Expires=Thu, 01 Jan 1970 00:00:01 GMT; Domain=." + host + "; Path=/");
                            }
                        }
                    }
                }
                cm.flush();
                WebStorage ws = WebStorage.getInstance();
                ws.deleteOrigin("https://" + host);
                ws.deleteOrigin("http://" + host);
                String norm = UrlClassifier.extractNormalizedOrigin(pageUrl);
                if (!norm.isEmpty()) {
                    ws.deleteOrigin(norm);
                }
            }
            Toast.makeText(ctx, "Đã xóa cookie & dữ liệu của " + host, Toast.LENGTH_SHORT).show();
        } catch (RuntimeException e) {
            VeloLog.w("VeloSheets", "Failed clearing site cookies/storage", e);
        }
    }

    private static void copyText(Context ctx, String text) {
        ClipboardManager cm = (ClipboardManager) ctx.getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null) {
            cm.setPrimaryClip(ClipData.newPlainText("URL", text));
            Toast.makeText(ctx, "Đã sao chép liên kết", Toast.LENGTH_SHORT).show();
        }
    }

    private static void shareUrl(Context ctx, String url) {
        try {
            Intent s = new Intent(Intent.ACTION_SEND);
            s.setType("text/plain");
            s.putExtra(Intent.EXTRA_TEXT, url);
            ctx.startActivity(Intent.createChooser(s, "Chia sẻ liên kết"));
        } catch (ActivityNotFoundException e) {
            VeloLog.w("VeloSheets", "Share target unavailable", e);
        }
    }
}
