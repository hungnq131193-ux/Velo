package com.velo.browser;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.text.Editable;
import android.text.InputType;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.CompoundButton;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;

/**
 * Settings ("Cài đặt"), 1.1.5: a status card, a search box and seven drawers. Pull a drawer's
 * header down (or tap it) to unfold its rows; only one drawer stays open. Every choice is made in
 * place (segments, chips, bar-layout tiles) instead of pop-up dialogs.
 */
public class VeloSettingsActivity extends Activity implements SettingsKit.DrawerHost {

    public static final String EXTRA_INCognito = "incognito";
    public static final String EXTRA_PAGE_URL = "active_page_url";

    private static final String STATE_OPEN = "settings_open_drawer";
    private static final String STATE_SCROLL = "settings_scroll_y";

    static final String[] LOOK_SHORT = {"Mặc định", "Liquid"};
    static final String[] THEME_SHORT = {"Theo máy", "Sáng", "Tối"};
    static final String[] YT_SHORT = {"Tự động", "720p", "1080p", "Tối đa"};
    static final String[] BAR_SHORT = {"Trên", "Dưới", "Tách đôi"};

    private LinearLayout appBarRef;
    private LinearLayout bodyRef;
    private ScrollView scroll;
    private View hero;
    private TextView emptyView;
    private boolean incognito;
    private boolean searching;
    private String openBeforeSearch;
    private final List<SettingsKit.Drawer> drawers = new ArrayList<>();
    /** Re-read on resume: status lines that other screens can change. */
    private final List<Runnable> refreshers = new ArrayList<>();
    /** Header status lines (not rebuilt with the drawers). */
    private final List<Runnable> heroRefreshers = new ArrayList<>();
    private String query = "";
    private SettingsFx.Aurora aurora;
    private SettingsFx.Sparks sparks;
    private TextView snackbar;
    private Runnable snackHide;

    public static void launch(Context ctx, boolean incognito, String activePageUrl) {
        if (ctx == null) {
            return;
        }
        Intent i = new Intent(ctx, VeloSettingsActivity.class);
        i.putExtra(EXTRA_INCognito, incognito);
        if (!TextUtils.isEmpty(activePageUrl)) {
            i.putExtra(EXTRA_PAGE_URL, activePageUrl);
        }
        if (!(ctx instanceof Activity)) {
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        }
        VeloMotion.startActivity(ctx, i);
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        VeloMotion.onScreenCreated(this);
        requestWindowFeature(Window.FEATURE_NO_TITLE);
        incognito = getIntent() != null && getIntent().getBooleanExtra(EXTRA_INCognito, false);
        Window w = getWindow();
        w.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS);
        w.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
                | WindowManager.LayoutParams.SOFT_INPUT_STATE_HIDDEN);
        int bg = VeloTheme.bg(this, incognito);
        w.setStatusBarColor(bg);
        w.setNavigationBarColor(bg);
        builtDark = VeloTheme.isDark(this, incognito);
        VeloTheme.applySystemBars(w, bg, bg, builtDark);

        View content = buildContent();
        setContentView(content);
        WindowInsetsApplier.applyHeaderAndBodyInsets(content, appBarRef, bodyRef);

        final String openKey = savedInstanceState != null ? savedInstanceState.getString(STATE_OPEN) : null;
        final int scrollY = savedInstanceState != null ? savedInstanceState.getInt(STATE_SCROLL, 0) : 0;
        for (SettingsKit.Drawer d : drawers) {
            if (d.key.equals(openKey)) {
                d.settle(true, false);
            }
        }
        if (savedInstanceState != null) {
            scroll.post(new Runnable() {
                @Override
                public void run() {
                    scroll.scrollTo(0, scrollY);
                }
            });
        } else {
            VeloMotion.staggerChildren(bodyRef, 0);
        }
        VeloMotion.consumeThemeFade(this);
    }

    @Override
    protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        SettingsKit.Drawer d = openDrawer();
        if (d != null && !searching) {
            out.putString(STATE_OPEN, d.key);
        }
        if (scroll != null) {
            out.putInt(STATE_SCROLL, scroll.getScrollY());
        }
    }

    private static final int REQ_LOCATION = 7410;
    /** The location switch waiting for Android's answer. */
    private CompoundButton locationSwitch;

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(requestCode, permissions, results);
        if (requestCode != REQ_LOCATION) {
            return;
        }
        boolean ok = VeloAssistantPlace.granted(this);
        VeloAssistant.setLocationOn(this, ok);
        if (!ok) {
            if (locationSwitch != null) {
                locationSwitch.setChecked(false);
            }
            Toast.makeText(this, "Chưa có quyền vị trí. Có thể cấp trong Cài đặt máy › Ứng dụng › Velo",
                    Toast.LENGTH_LONG).show();
        }
        locationSwitch = null;
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, android.content.Intent data) {
        if (requestCode == REQ_BOOKMARKS_EXPORT || requestCode == REQ_BOOKMARKS_IMPORT) {
            android.net.Uri uri = resultCode == RESULT_OK && data != null ? data.getData() : null;
            if (uri != null) {
                if (requestCode == REQ_BOOKMARKS_EXPORT) {
                    exportBookmarksTo(uri);
                } else {
                    importBookmarksFrom(uri);
                }
            }
            return;
        }
        if (!VeloDefaultBrowser.onActivityResult(this, requestCode)) {
            super.onActivityResult(requestCode, resultCode, data);
        }
    }

    // ---- 1.2.4: bookmarks to / from a standard bookmark file (VeloBookmarkBackup)

    private static final int REQ_BOOKMARKS_EXPORT = 4201;
    private static final int REQ_BOOKMARKS_IMPORT = 4202;

    private void pickBookmarkFile(boolean export) {
        Intent i = new Intent(export ? Intent.ACTION_CREATE_DOCUMENT : Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("text/html");
        if (export) {
            i.putExtra(Intent.EXTRA_TITLE, VeloBookmarkBackup.fileName(System.currentTimeMillis()));
        }
        try {
            startActivityForResult(i, export ? REQ_BOOKMARKS_EXPORT : REQ_BOOKMARKS_IMPORT);
        } catch (RuntimeException e) {
            VeloLog.w("VeloSettings", "bookmark file picker", e);
            Toast.makeText(this, "Máy không có trình chọn tệp", Toast.LENGTH_SHORT).show();
        }
    }

    private void exportBookmarksTo(final android.net.Uri uri) {
        final Context app = getApplicationContext();
        VeloExecutors.io(new Runnable() {
            @Override
            public void run() {
                int count = -1;
                try {
                    List<BrowserStorage.BookmarkItem> list = new BrowserStorage(app.getFilesDir()).loadBookmarks();
                    byte[] bytes = VeloBookmarkBackup.toHtml(list).getBytes(java.nio.charset.StandardCharsets.UTF_8);
                    java.io.OutputStream os = app.getContentResolver().openOutputStream(uri, "wt");
                    if (os != null) {
                        try {
                            os.write(bytes);
                        } finally {
                            os.close();
                        }
                        count = list.size();
                    }
                } catch (java.io.IOException | RuntimeException e) {
                    VeloLog.w("VeloSettings", "bookmark export", e);
                }
                final int n = count;
                VeloExecutors.main(new Runnable() {
                    @Override
                    public void run() {
                        Toast.makeText(app, n >= 0 ? "Đã xuất " + n + " dấu trang" : "Không ghi được tệp dấu trang",
                                Toast.LENGTH_SHORT).show();
                    }
                });
            }
        });
    }

    private void importBookmarksFrom(final android.net.Uri uri) {
        final Context app = getApplicationContext();
        VeloExecutors.io(new Runnable() {
            @Override
            public void run() {
                int added = -1;
                int found = 0;
                try {
                    java.io.InputStream in = app.getContentResolver().openInputStream(uri);
                    if (in != null) {
                        java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
                        try {
                            byte[] buf = new byte[16384];
                            int n;
                            while ((n = in.read(buf)) > 0 && bo.size() <= VeloBookmarkBackup.MAX_IMPORT_BYTES) {
                                bo.write(buf, 0, n);
                            }
                        } finally {
                            in.close();
                        }
                        if (bo.size() <= VeloBookmarkBackup.MAX_IMPORT_BYTES) {
                            List<BrowserStorage.BookmarkItem> imported = VeloBookmarkBackup.parseHtml(
                                    new String(bo.toByteArray(), java.nio.charset.StandardCharsets.UTF_8));
                            found = imported.size();
                            BrowserStorage st = new BrowserStorage(app.getFilesDir());
                            int[] cnt = new int[1];
                            List<BrowserStorage.BookmarkItem> merged = VeloBookmarkBackup.merge(st.loadBookmarks(),
                                    imported, System.currentTimeMillis(), cnt);
                            if (cnt[0] > 0) {
                                st.saveBookmarks(merged);
                            }
                            added = cnt[0];
                        }
                    }
                } catch (java.io.IOException | RuntimeException e) {
                    VeloLog.w("VeloSettings", "bookmark import", e);
                }
                final int a = added;
                final int f = found;
                VeloExecutors.main(new Runnable() {
                    @Override
                    public void run() {
                        String msg = a < 0 ? "Không đọc được tệp dấu trang"
                                : f == 0 ? "Tệp không có dấu trang nào"
                                : a == 0 ? "Các dấu trang trong tệp đã có sẵn"
                                : "Đã thêm " + a + " dấu trang";
                        Toast.makeText(app, msg, Toast.LENGTH_SHORT).show();
                    }
                });
            }
        });
    }

    /** (1.1.8) A Gemini connect sheet just closed: show the new status at once. */
    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) {
            for (Runnable r : refreshers) {
                r.run();
            }
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        VeloUpdateManager.resumePendingInstallIfPermitted(this);
        // Coming back from Google / Vault / DNS / default-app screens: refresh their status lines
        // in place, so the open drawer and the scroll position stay where they were.
        for (Runnable r : heroRefreshers) {
            r.run();
        }
        for (Runnable r : refreshers) {
            r.run();
        }
    }

    // ================================================================== layout

    private View buildContent() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setFocusableInTouchMode(true);

        LinearLayout appBar = new LinearLayout(this);
        appBarRef = appBar;
        appBar.setOrientation(LinearLayout.HORIZONTAL);
        appBar.setGravity(Gravity.CENTER_VERTICAL);
        appBar.setPadding(dp(6), dp(8), dp(16), dp(4));
        appBar.setMinimumHeight(dp(56));
        ImageView backBtn = new ImageView(this);
        backBtn.setImageDrawable(VeloIcons.stroke(this, VeloIcons.BACK, 22, VeloTheme.textPrimary(this, incognito)));
        int bp = dp(10);
        backBtn.setPadding(bp, bp, bp, bp);
        backBtn.setContentDescription("Quay lại");
        backBtn.setBackground(VeloTheme.ripple(this, VeloTheme.lit(this, VeloTheme.omniboxBg(this, incognito)), 22f, VeloTheme.isDark(this, incognito)));
        backBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                finish();
            }
        });
        appBar.addView(backBtn, new LinearLayout.LayoutParams(dp(44), dp(44)));
        TextView title = VeloTheme.text(this, "Cài đặt", 22f, VeloTheme.textPrimary(this, incognito), true);
        title.setPadding(dp(8), 0, 0, 0);
        appBar.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        root.addView(appBar);

        scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setVerticalFadingEdgeEnabled(VeloGlass.on(this)); // glass melts away under the title
        scroll.setFadingEdgeLength(dp(18));
        scroll.setOverScrollMode(View.OVER_SCROLL_IF_CONTENT_SCROLLS);

        LinearLayout body = new LinearLayout(this);
        bodyRef = body;
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(dp(16), dp(4), dp(16), dp(32));

        body.addView(buildSearchBox(), blockLp(0));
        hero = buildHero();
        body.addView(hero, blockLp(12));

        buildDrawers();
        drawerArea = new LinearLayout(this);
        drawerArea.setOrientation(LinearLayout.VERTICAL);
        body.addView(drawerArea, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        layoutDrawers(true);

        emptyView = VeloTheme.text(this, "Không có cài đặt nào khớp", 14f, VeloTheme.textSecondary(this, incognito), false);
        emptyView.setGravity(Gravity.CENTER);
        emptyView.setPadding(0, dp(40), 0, dp(40));
        emptyView.setVisibility(View.GONE);
        body.addView(emptyView);

        TextView about = VeloTheme.text(this, "Velo " + VeloUpdateManager.getCurrentInstalledVersion(this)
                + " • com.velo.browser", 12f, VeloTheme.textSecondary(this, incognito), false);
        about.setGravity(Gravity.CENTER);
        about.setPadding(0, dp(22), 0, dp(4));
        body.addView(about);

        scroll.addView(body, new android.widget.FrameLayout.LayoutParams(bodyWidth(),
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER_HORIZONTAL));
        root.addView(scroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        // Snackbar ("Đã bật … · Hoàn tác") floats over the list.
        // Layers: aurora (the room's light) → the list → sparks (touch-through) → snackbar.
        android.widget.FrameLayout stack = new android.widget.FrameLayout(this);
        VeloGlass.room(stack, incognito).meets(VeloTheme.bg(this, incognito));
        aurora = new SettingsFx.Aurora(this, VeloTheme.accent(this, incognito),
                VeloTheme.isDark(this, incognito));
        if (VeloGlass.on(this)) {
            aurora.setVisibility(View.INVISIBLE); // its glow muddied the picture
        }
        stack.addView(aurora, new android.widget.FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        stack.addView(root, new android.widget.FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        sparks = new SettingsFx.Sparks(this, VeloTheme.isDark(this, incognito));
        stack.addView(sparks, new android.widget.FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        scroll.setOnScrollChangeListener(new View.OnScrollChangeListener() {
            @Override
            public void onScrollChange(View v, int sx, int sy, int osx, int osy) {
                aurora.setScroll(sy);
                aurora.track(lightY());
                if (mirror != null) {
                    mirror.wakeIdle();
                }
            }
        });
        snackbar = VeloTheme.text(this, "", 14f, VeloTheme.isDark(this, incognito) ? 0xFF17191F : 0xFFFFFFFF, true);
        snackbar.setGravity(Gravity.CENTER_VERTICAL);
        snackbar.setPadding(dp(18), dp(14), dp(18), dp(14));
        snackbar.setBackground(VeloTheme.panel(this, VeloTheme.isDark(this, incognito) ? 0xFFECEDF1 : 0xFF23252B, 16f, 0, 0));
        snackbar.setElevation(dp(8));
        snackbar.setVisibility(View.GONE);
        android.widget.FrameLayout.LayoutParams slp = new android.widget.FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM);
        slp.leftMargin = dp(16);
        slp.rightMargin = dp(16);
        slp.bottomMargin = dp(40);
        stack.addView(snackbar, slp);
        return stack;
    }

    private LinearLayout.LayoutParams blockLp(int topDp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(topDp);
        return lp;
    }

    // ---- search

    private View buildSearchBox() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.HORIZONTAL);
        box.setGravity(Gravity.CENTER_VERTICAL);
        box.setPadding(dp(14), 0, dp(6), 0);
        box.setBackground(VeloTheme.panel(this, VeloTheme.omniboxBg(this, incognito), VeloGlass.pick(this, 23f, 16f), 0, 0));
        box.setMinimumHeight(dp(46));
        ImageView ic = new ImageView(this);
        ic.setImageDrawable(VeloIcons.stroke(this, VeloIcons.SEARCH, 18, VeloTheme.textSecondary(this, incognito)));
        box.addView(ic, new LinearLayout.LayoutParams(dp(20), dp(20)));
        final EditText input = new EditText(this);
        input.setBackground(null);
        input.setHint("Tìm cài đặt");
        input.setHintTextColor(VeloTheme.textSecondary(this, incognito));
        input.setTextColor(VeloTheme.textPrimary(this, incognito));
        input.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f);
        input.setTypeface(VeloTheme.regular());
        input.setSingleLine(true);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        input.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        input.setPadding(dp(10), dp(10), dp(4), dp(10));
        box.addView(input, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        final ImageView clear = new ImageView(this);
        clear.setImageDrawable(VeloIcons.stroke(this, VeloIcons.CLOSE, 18, VeloTheme.textSecondary(this, incognito)));
        clear.setScaleType(ImageView.ScaleType.CENTER);
        clear.setContentDescription("Xoá tìm kiếm");
        clear.setBackground(VeloTheme.ripple(this, 0, 18f, VeloTheme.isDark(this, incognito)));
        clear.setVisibility(View.GONE);
        clear.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                input.setText("");
                input.clearFocus();
                InputMethodManager imm = (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
                if (imm != null) {
                    imm.hideSoftInputFromWindow(input.getWindowToken(), 0);
                }
            }
        });
        box.addView(clear, new LinearLayout.LayoutParams(dp(36), dp(36)));
        input.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int a, int b, int c) {
            }

            @Override
            public void onTextChanged(CharSequence s, int a, int b, int c) {
            }

            @Override
            public void afterTextChanged(Editable s) {
                String q = s.toString();
                query = q;
                clear.setVisibility(q.isEmpty() ? View.GONE : View.VISIBLE);
                applySearch(q);
            }
        });
        return box;
    }

    private void applySearch(String q) {
        boolean now = !SettingsSpec.fold(q).isEmpty();
        if (now && !searching) {
            SettingsKit.Drawer d = openDrawer();
            openBeforeSearch = d != null ? d.key : null;
        }
        searching = now;
        hero.setVisibility(now ? View.GONE : View.VISIBLE);
        int total = 0;
        for (SettingsKit.Drawer d : drawers) {
            int n = d.filter(now ? q : "");
            total += n;
            if (now) {
                d.setVisibility(n > 0 ? View.VISIBLE : View.GONE);
                d.setLocked(true);
                d.settle(true, false);
            } else {
                d.setVisibility(View.VISIBLE);
                d.setLocked(false);
                d.settle(d.key.equals(openBeforeSearch), false);
            }
        }
        emptyView.setVisibility(now && total == 0 ? View.VISIBLE : View.GONE);
        if (!now) {
            openBeforeSearch = null;
        }
    }

    // ---- hero

    private View buildHero() {
        final boolean dark = VeloTheme.isDark(this, incognito);
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.HORIZONTAL);
        card.setGravity(Gravity.CENTER_VERTICAL);
        card.setPadding(dp(18), dp(16), dp(14), dp(16));
        int acc = VeloTheme.accent(this, incognito);
        if (VeloGlass.on(this)) {
            card.setBackground(VeloTheme.panel(this, VeloTheme.surface(this, incognito), 26f, 0, 0));
        } else {
            int top = PageTint.blend(VeloTheme.surface(this, incognito), acc, dark ? 0.22f : 0.14f);
            int clear = dark ? 0xC8000000 : 0xD6000000;
            card.setBackground(VeloTheme.gradient((top & 0x00FFFFFF) | clear,
                    (VeloTheme.surface(this, incognito) & 0x00FFFFFF) | clear, dp(24)));
        }

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        ImageView mark = new ImageView(this);
        int wmTop = VeloTheme.textPrimary(this, incognito);
        mark.setImageDrawable(VeloWordmark.drawable(this, wmTop, PageTint.blend(wmTop, acc, 0.45f)));
        mark.setScaleType(ImageView.ScaleType.FIT_START);
        mark.setContentDescription("Velo");
        int markH = dp(22);
        row.addView(mark, new LinearLayout.LayoutParams(Math.round(markH * VeloWordmark.aspect(this)), markH));
        TextView ver = VeloTheme.text(this, "v" + VeloUpdateManager.getCurrentInstalledVersion(this), 11.5f, acc, true);
        ver.setPadding(dp(8), dp(4), dp(8), dp(4));
        ver.setBackground(VeloTheme.panel(this, VeloTheme.accentSoft(this, incognito), 10f, 0, 0));
        LinearLayout.LayoutParams vlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        vlp.leftMargin = dp(10);
        row.addView(ver, vlp);
        col.addView(row);

        TextView hint = VeloTheme.text(this, incognito
                        ? "Đang ẩn danh: tài khoản, mật khẩu và trình duyệt mặc định chỉnh ở tab thường."
                        : "Gương bên cạnh là Velo của bạn. Kéo thanh trong gương lên/xuống hoặc chạm vào gương để đổi vị trí thanh.",
                12.5f, VeloTheme.textSecondary(this, incognito), false);
        hint.setPadding(0, dp(10), dp(6), 0);
        hint.setLineSpacing(dp(1.5f), 1f);
        col.addView(hint);

        if (!incognito) {
            final TextView def = heroChip(VeloIcons.GLOBE, "");
            def.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    VeloDefaultBrowser.request(VeloSettingsActivity.this);
                }
            });
            heroRefreshers.add(new Runnable() {
                @Override
                public void run() {
                    boolean isDef = VeloDefaultBrowser.isDefault(VeloSettingsActivity.this);
                    def.setText(isDef ? "Đang là mặc định" : "Đặt làm mặc định");
                    def.setCompoundDrawablesWithIntrinsicBounds(VeloIcons.stroke(VeloSettingsActivity.this,
                            isDef ? VeloIcons.CHECK : VeloIcons.GLOBE, 15,
                            VeloTheme.accent(VeloSettingsActivity.this, incognito)), null, null, null);
                }
            });
            col.addView(def, chipLp(12));
        }
        TextView upd = heroChip(VeloIcons.REFRESH, "Kiểm tra cập nhật");
        upd.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                VeloUpdateManager.checkForUpdatesInteractive(VeloSettingsActivity.this);
            }
        });
        col.addView(upd, chipLp(incognito ? 12 : 8));
        card.addView(col, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        mirror = new SettingsMirror(this, acc);
        mirror.setListener(new SettingsMirror.Listener() {
            @Override
            public void onBarDropped(int layout) {
                setLayoutFromMirror(layout);
            }

            @Override
            public void onMirrorTapped() {
                setLayoutFromMirror(SettingsSpec.nextLayout(clamp(VeloConfig.getToolbarPositionIndex(VeloSettingsActivity.this), 3)));
            }
        });
        card.addView(mirror, new LinearLayout.LayoutParams(dp(96), dp(172)));
        return card;
    }

    private static final String[] LAYOUT_NAMES = {"một thanh ở trên", "một thanh ở dưới", "thanh tách đôi"};

    private void setLayoutFromMirror(int layout) {
        int before = clamp(VeloConfig.getToolbarPositionIndex(this), 3);
        if (layout == before) {
            return;
        }
        VeloConfig.setToolbarLayout(this, layout);
        rebuildDrawers();
        refreshSummaries();
        if (sparks != null && mirror != null) {
            sparks.ignite(mirror, VeloTheme.accent(this, incognito), 26);
        }
        showSnack("Thanh: " + LAYOUT_NAMES[layout], before);
    }

    /** {@code undoLayout} ≥ 0: undo puts that bar layout back. */
    private void showSnack(String text, final int undoLayout) {
        if (snackbar == null) {
            return;
        }
        final boolean undo = undoLayout >= 0;
        android.text.SpannableStringBuilder sb = new android.text.SpannableStringBuilder(text);
        if (undo) {
            int st = sb.length();
            sb.append("    HOÀN TÁC");
            sb.setSpan(new android.text.style.ForegroundColorSpan(VeloTheme.isDark(this, incognito)
                    ? VeloGlass.pick(this, VeloTheme.GLASS_LIGHT_ACCENT, VeloTheme.LIGHT_ACCENT)
                    : VeloGlass.pick(this, VeloTheme.GLASS_DARK_ACCENT, VeloTheme.DARK_ACCENT)), st, sb.length(), 0);
        }
        snackbar.setText(sb);
        snackbar.setOnClickListener(!undo ? null : new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                VeloConfig.setToolbarLayout(VeloSettingsActivity.this, undoLayout);
                rebuildDrawers();
                refreshSummaries();
                hideSnack();
            }
        });
        if (snackHide != null) {
            snackbar.removeCallbacks(snackHide);
        }
        if (snackbar.getLayoutParams() instanceof android.widget.FrameLayout.LayoutParams) {
            android.widget.FrameLayout.LayoutParams slp = (android.widget.FrameLayout.LayoutParams) snackbar.getLayoutParams();
            int bodyPadB = bodyRef != null ? bodyRef.getPaddingBottom() : 0;
            int wantBottom = Math.max(dp(40), bodyPadB + dp(14));
            if (slp.bottomMargin != wantBottom) {
                slp.bottomMargin = wantBottom;
                snackbar.setLayoutParams(slp);
            }
        }
        if (snackbar.getVisibility() != View.VISIBLE) {
            snackbar.setVisibility(View.VISIBLE);
            VeloMotion.show(snackbar, VeloMotion.LARGE_MS, 0.96f, 16f, null);
        }
        snackHide = new Runnable() {
            @Override
            public void run() {
                hideSnack();
            }
        };
        snackbar.postDelayed(snackHide, 5000);
    }

    private void hideSnack() {
        if (snackbar == null || snackbar.getVisibility() != View.VISIBLE) {
            return;
        }
        VeloMotion.hide(snackbar, VeloMotion.SMALL_MS, 0.96f, 16f, new Runnable() {
            @Override
            public void run() {
                snackbar.setVisibility(View.GONE);
            }
        });
    }

    /** Settings changed from outside the drawers (mirror, undo): rebuild their controls in place. */
    private void rebuildDrawers() {
        if (drawers.isEmpty()) {
            return;
        }
        SettingsKit.Drawer open = openDrawer();
        String openKey = open != null ? open.key : null;
        for (SettingsKit.Drawer d : drawers) {
            detach(d);
        }
        drawers.clear();
        refreshers.clear();
        gAccount = null;
        buildDrawers();
        layoutDrawers(true);
        for (SettingsKit.Drawer d : drawers) {
            if (d.key.equals(openKey)) {
                d.settle(true, false);
            }
        }
        for (Runnable r : refreshers) {
            r.run();
        }
        if (searching) {
            searching = false;
            applySearch(query);
        }
    }

    private LinearLayout.LayoutParams chipLp(int topDp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(topDp);
        return lp;
    }

    private SettingsMirror mirror;
    private SettingsMirror.State mirrorShown;

    private SettingsMirror.State mirrorState() {
        SettingsMirror.State st = new SettingsMirror.State();
        st.layout = clamp(VeloConfig.getToolbarPositionIndex(this), 3);
        st.showBack = VeloConfig.isShowBackButton(this);
        st.autoHide = VeloConfig.isAutoHideBars(this);
        st.hideFully = VeloConfig.isHideBarsFully(this);
        st.pageTint = VeloConfig.isPageTint(this) && !incognito;
        st.webDark = VeloConfig.isWebDarkForced(this);
        st.dark = VeloTheme.isDark(this, incognito);
        return st;
    }

    private boolean builtDark;
    /** The screen is about to be made again in other colours. */
    private boolean swapping;

    private boolean systemDark() {
        if (VeloConfig.getThemeMode(this) != 0) { // the phone's own setting, not the one chosen in Velo
            return ((android.app.UiModeManager) getSystemService(UI_MODE_SERVICE)).getNightMode()
                    == android.app.UiModeManager.MODE_NIGHT_YES;
        }
        return (getResources().getConfiguration().uiMode & android.content.res.Configuration.UI_MODE_NIGHT_MASK)
                == android.content.res.Configuration.UI_MODE_NIGHT_YES;
    }

    /** Mirrors the current settings; morphs only when something it shows really changed. */
    private void syncMirror() {
        if (mirror == null) {
            return;
        }
        SettingsMirror.State st = mirrorState();
        boolean same = mirrorShown != null && mirrorShown.layout == st.layout && mirrorShown.showBack == st.showBack
                && mirrorShown.autoHide == st.autoHide && mirrorShown.hideFully == st.hideFully
                && mirrorShown.pageTint == st.pageTint
                && mirrorShown.webDark == st.webDark && mirrorShown.dark == st.dark;
        if (same) {
            return;
        }
        mirror.setState(st, mirrorShown != null);
        mirrorShown = st;
    }

    private TextView heroChip(String icon, String label) {
        TextView tv = VeloTheme.text(this, label, 13f, VeloTheme.textPrimary(this, incognito), true);
        tv.setGravity(Gravity.CENTER_VERTICAL);
        tv.setSingleLine(true);
        tv.setMinHeight(dp(34));
        tv.setPadding(dp(11), 0, dp(13), 0);
        tv.setCompoundDrawablePadding(dp(6));
        tv.setCompoundDrawablesWithIntrinsicBounds(VeloIcons.stroke(this, icon, 15, VeloTheme.accent(this, incognito)),
                null, null, null);
        boolean dark = VeloTheme.isDark(this, incognito);
        tv.setBackground(VeloTheme.ripple(this, dark ? 0x14FFFFFF : 0xB3FFFFFF, 17f, dark));
        return tv;
    }

    // ---- drawers

    private SettingsKit.Drawer drawer(String key, String icon, String title, int hue) {
        SettingsKit.Drawer d = new SettingsKit.Drawer(this, incognito, key, icon, title, hue, this);
        drawers.add(d);
        return d;
    }

    private SettingsKit.Row backRow;
    private boolean syncingBack;

    /** Shows the Back switch's current value without writing it (it follows the bar layout by default). */
    private void syncBackSwitch() {
        if (backRow == null) {
            return;
        }
        for (int i = backRow.getChildCount() - 1; i >= 0; i--) {
            View c = backRow.getChildAt(i);
            if (c instanceof CompoundButton) {
                boolean want = VeloConfig.isShowBackButton(this);
                if (((CompoundButton) c).isChecked() != want) {
                    syncingBack = true;
                    try {
                        ((CompoundButton) c).setChecked(want);
                    } finally {
                        syncingBack = false;
                    }
                }
                return;
            }
        }
    }

    private SettingsKit.Row toggle(SettingsKit.Drawer d, String title, String sub, boolean on,
                                   final CompoundButton.OnCheckedChangeListener l) {
        final int hue = d.hue;
        SettingsKit.Row r = SettingsKit.switchRow(this, incognito, d.groupTitle, title, sub, on,
                new CompoundButton.OnCheckedChangeListener() {
                    @Override
                    public void onCheckedChanged(CompoundButton b, boolean checked) {
                        l.onCheckedChanged(b, checked);
                        refreshSummaries();
                        if (sparks != null) {
                            if (checked) {
                                sparks.ignite(b, hue, 22);
                            } else {
                                sparks.douse(b, hue);
                            }
                        }
                    }
                });
        d.addRow(r);
        return r;
    }

    private void choice(SettingsKit.Drawer d, String title, String sub, String[] items, View picker) {
        d.addRow(SettingsKit.choiceRow(this, incognito, d.groupTitle, title, sub, TextUtils.join(" ", items), picker));
    }

    private TextView link(SettingsKit.Drawer d, String icon, String title, String sub, View.OnClickListener l) {
        TextView[] out = new TextView[1];
        d.addRow(SettingsKit.linkRow(this, incognito, d.groupTitle, icon, title, sub, out, l));
        return out[0];
    }

    private SettingsKit.Drawer gAccount, gLook, gBars, gSearch, gVideo, gPrivacy, gApp;

    private void buildDrawers() {
        final Activity a = this;

        // 1. Account & security (normal tabs only)
        if (!incognito) {
            gAccount = drawer("account", VeloIcons.USER, "Tài khoản & bảo mật", 0xFF5B6CFF);
            final TextView gSub = link(gAccount, VeloIcons.USER, "Tài khoản Google & đồng bộ",
                    VeloGoogleSyncManager.getSettingsSubtitle(this), new View.OnClickListener() {
                        @Override
                        public void onClick(View v) {
                            VeloGoogleSyncActivity.launch(a);
                        }
                    });
            final TextView vSub = link(gAccount, VeloIcons.LOCK, "Mật khẩu", vaultLine(), new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    VeloVaultActivity.launch(a);
                }
            });
            final TextView aiSub = link(gAccount, VeloIcons.SPARK, "Trợ lý Gemini", VeloGemini.statusLine(this),
                    new View.OnClickListener() {
                        @Override
                        public void onClick(View v) {
                            // connect, or replace the key when already connected
                            VeloGeminiSheet.showConnect(a, null);
                        }
                    });
            final TextView aiOff = link(gAccount, VeloIcons.CLOSE, "Ngắt kết nối Gemini", geminiOffLine(),
                    new View.OnClickListener() {
                        @Override
                        public void onClick(View v) {
                            if (VeloGemini.isConnected(a)) {
                                VeloGemini.disconnect(a);
                                Toast.makeText(a, "Đã xoá key Gemini khỏi máy", Toast.LENGTH_SHORT).show();
                            }
                            for (Runnable r : refreshers) {
                                r.run();
                            }
                        }
                    });
            // 1.2.3 Trợ lý Velo
            final TextView asSub = link(gAccount, VeloIcons.ASSISTANT, "Trợ lý Velo", VeloAssistant.statusLine(this),
                    new View.OnClickListener() {
                        @Override
                        public void onClick(View v) {
                            VeloAssistantActivity.launch(a, false);
                        }
                    });
            link(gAccount, VeloIcons.SETTINGS, "Đặt Velo làm trợ lý mặc định",
                    "Giữ nút Home / nút nguồn hoặc vuốt từ góc dưới màn hình để gọi Velo ở bất cứ đâu",
                    new View.OnClickListener() {
                        @Override
                        public void onClick(View v) {
                            VeloAssistant.openAssistantSettings(a);
                        }
                    });
            link(gAccount, VeloIcons.HOME, "Thêm Trợ lý Velo ra màn hình chính",
                    "Một chạm là nói chuyện. Cũng có ô \"Trợ lý Velo\" trong Cài đặt nhanh (kéo thanh thông báo)",
                    new View.OnClickListener() {
                        @Override
                        public void onClick(View v) {
                            VeloAssistantTile.requestPinShortcut(a);
                        }
                    });
            toggle(gAccount, "Trò chuyện liên tục", "Hỏi bằng giọng nói: Velo trả lời xong sẽ nghe tiếp, đến khi bạn im lặng hoặc nói \"thôi\".",
                    VeloAssistant.isContinuous(this), new CompoundButton.OnCheckedChangeListener() {
                        @Override
                        public void onCheckedChanged(CompoundButton b, boolean checked) {
                            VeloAssistant.setContinuous(a, checked);
                        }
                    });
            toggle(gAccount, "Tự đọc câu trả lời", "Khi bạn hỏi bằng giọng nói, Velo đọc to câu trả lời.",
                    VeloAssistant.isAutoSpeak(this), new CompoundButton.OnCheckedChangeListener() {
                        @Override
                        public void onCheckedChanged(CompoundButton b, boolean checked) {
                            VeloAssistant.setAutoSpeak(a, checked);
                        }
                    });
            toggle(gAccount, "Trợ lý tìm trên web", "Tìm kiếm web đa nguồn, đọc sâu bài viết và cập nhật trực tuyến thời tiết, giá vàng, xăng dầu, tỷ giá, chứng khoán kèm nguồn.",
                    VeloAssistant.isWebSearch(this), new CompoundButton.OnCheckedChangeListener() {
                        @Override
                        public void onCheckedChanged(CompoundButton b, boolean checked) {
                            VeloAssistant.setWebSearch(a, checked);
                        }
                    });
            toggle(gAccount, "Cho trợ lý dùng vị trí", "Chỉ lấy vị trí gần đúng (khoảng 1 km) khi câu hỏi cần: thời tiết, quán ăn, cây xăng, ATM gần đây. "
                            + "Vị trí đã làm tròn được gửi cho Gemini và dịch vụ thời tiết; không theo dõi, không lưu, không dùng khi ẩn danh.",
                    VeloAssistant.isLocationOn(this) && VeloAssistantPlace.granted(this), new CompoundButton.OnCheckedChangeListener() {
                        @Override
                        public void onCheckedChanged(CompoundButton b, boolean checked) {
                            if (checked && !VeloAssistantPlace.granted(a)) {
                                locationSwitch = b;
                                requestPermissions(new String[]{VeloAssistantPlace.PERMISSION}, REQ_LOCATION);
                                return;
                            }
                            VeloAssistant.setLocationOn(a, checked);
                        }
                    });
            choice(gAccount, "Phong cách trả lời", "Chọn cá tính cho Trợ lý Velo (Chuẩn mực, Dễ thương, Giang hồ, Cà khịa). Cả 4 chế độ đều giữ chuẩn nguyên tắc thông tin chính xác 100%, không bịa số liệu.",
                    VeloAssistant.STYLE_LABELS, new SettingsKit.Chips(this, incognito,
                            VeloAssistant.STYLE_LABELS, VeloAssistant.getAnswerStyle(this), new SettingsKit.OnPick() {
                                @Override
                                public void pick(int i) {
                                    VeloAssistant.setAnswerStyle(a, i);
                                    refreshSummaries();
                                }
                            }));
            choice(gAccount, "Giọng đọc", "Giọng nữ và giọng nam tự nhiên, ấm, dễ nghe, đọc được nhiều ngôn ngữ. Giọng Google hoàn toàn miễn phí, không giới hạn, hơn 50 ngôn ngữ (tự chuyển ngoại tuyến khi mất mạng).",
                    VeloConfig.SPEECH_VOICE_LABELS, new SettingsKit.Chips(this, incognito,
                            VeloConfig.SPEECH_VOICE_LABELS, VeloConfig.getSpeechVoice(this), new SettingsKit.OnPick() {
                                @Override
                                public void pick(int i) {
                                    VeloConfig.setSpeechVoice(a, i);
                                    refreshSummaries();
                                }
                            }));
            refreshers.add(new Runnable() {
                @Override
                public void run() {
                    gSub.setText(VeloGoogleSyncManager.getSettingsSubtitle(a));
                    vSub.setText(vaultLine());
                    aiSub.setText(VeloGemini.statusLine(a));
                    asSub.setText(VeloAssistant.statusLine(a));
                    aiOff.setText(geminiOffLine());
                }
            });
        }

        // 2. Look
        gLook = drawer("look", VeloIcons.SUN, "Giao diện", 0xFFF59E0B);
        final View[] themePicker = new View[1];
        choice(gLook, "Chủ đề", null, THEME_SHORT, themePicker[0] = new SettingsKit.Segmented(this, incognito, THEME_SHORT,
                clamp(VeloConfig.getThemeMode(this), 3), new SettingsKit.OnPick() {
                    @Override
                    public void pick(final int i) {
                        if (mirror != null) {
                            SettingsMirror.State st = mirrorState();
                            st.dark = i == 2 || (i == 0 && systemDark());
                            mirror.setState(st, true);
                        }
                        // Let the pill and the mirror finish, then swap the whole screen's colours.
                        scroll.postDelayed(new Runnable() {
                            @Override
                            public void run() {
                                swapping = true;
                                VeloConfig.setThemeMode(a, i);
                                VeloMotion.recreateWithFade(a, themePicker[0]); // 1.1.7: ink spreads from here
                            }
                        }, VeloMotion.duration(a, 420, false));
                    }
                }));
        final View[] lookPicker = new View[1];
        choice(gLook, "Kiểu giao diện", "Liquid: kính trong như giọt nước trên một nền luôn sáng. Khi đó chủ đề Tối chỉ áp dụng cho trang web.", LOOK_SHORT,
                lookPicker[0] = new SettingsKit.Segmented(this, incognito, LOOK_SHORT, VeloConfig.isLiquidLook(this) ? 1 : 0,
                        new SettingsKit.OnPick() {
                            @Override
                            public void pick(final int i) {
                                scroll.postDelayed(new Runnable() {
                                    @Override
                                    public void run() {
                                        VeloConfig.setLiquidLook(a, i == 1);
                                        VeloMotion.recreateWithFade(a, lookPicker[0]);
                                    }
                                }, VeloMotion.duration(a, 420, false));
                            }
                        }));
        toggle(gLook, "Màu thanh theo trang web", "Thanh địa chỉ và thanh trạng thái đổi màu mượt theo trang đang xem.",
                VeloConfig.isPageTint(this), new CompoundButton.OnCheckedChangeListener() {
                    @Override
                    public void onCheckedChanged(CompoundButton b, boolean checked) {
                        VeloConfig.setPageTint(a, checked);
                    }
                });
        toggle(gLook, "Làm tối trang web", "Tự làm tối cả trang không có giao diện tối. Tắt để trang giữ màu gốc."
                        + (VeloWebViewCompat.canDarken() && VeloTheme.isThemeDark(this, incognito) ? ""
                        : " Trên máy này, trang nặng có thể cuộn chậm hơn khi bật."),
                VeloConfig.isWebDarkForced(this), new CompoundButton.OnCheckedChangeListener() {
                    @Override
                    public void onCheckedChanged(CompoundButton b, boolean checked) {
                        VeloConfig.setWebDarkForced(a, checked);
                    }
                });
        choice(gLook, "Hiệu ứng chuyển động", null, VeloConfig.MOTION_LABELS, new SettingsKit.Segmented(this, incognito,
                VeloConfig.MOTION_LABELS, clamp(VeloConfig.getMotionMode(this), 3), new SettingsKit.OnPick() {
                    @Override
                    public void pick(int i) {
                        VeloConfig.setMotionMode(a, i);
                        refreshSummaries();
                    }
                }));
        toggle(gLook, "Hiệu ứng ánh sáng động", "Viền sáng khi gõ, tia tải trang, vuốt đổi tab. Chỉ chạy khi chuyển động Đầy đủ.",
                VeloConfig.isPhotonFx(this), new CompoundButton.OnCheckedChangeListener() {
                    @Override
                    public void onCheckedChanged(CompoundButton b, boolean checked) {
                        VeloConfig.setPhotonFx(a, checked);
                    }
                });
        toggle(gLook, "Hiệu ứng sáng tạo", "Chia bài khi mở tab, vỡ vụn khi đóng tab, vệ tinh chặn quảng cáo khi kéo làm mới, "
                        + "trang chủ nghiêng theo máy, nhuộm màu khi đổi chủ đề, nhật thực khi vào ẩn danh, pháo giấy khi tải xong. "
                        + "Chỉ chạy khi chuyển động Đầy đủ.",
                VeloConfig.isPlayFx(this), new CompoundButton.OnCheckedChangeListener() {
                    @Override
                    public void onCheckedChanged(CompoundButton b, boolean checked) {
                        VeloConfig.setPlayFx(a, checked);
                    }
                });

        // 3. Bars & gestures
        gBars = drawer("bars", VeloIcons.MONITOR, "Thanh địa chỉ & cử chỉ", 0xFF14B8A6);
        choice(gBars, "Vị trí thanh", null, VeloConfig.TOOLBAR_POSITION_LABELS,
                SettingsKit.barLayoutPicker(this, incognito, BAR_SHORT, clamp(VeloConfig.getToolbarPositionIndex(this), 3),
                        new SettingsKit.OnPick() {
                            @Override
                            public void pick(int i) {
                                VeloConfig.setToolbarLayout(a, i);
                                syncBackSwitch(); // 1.3.0: Back follows the layout until set by hand
                                refreshSummaries();
                            }
                        }));
        choice(gBars, "Thanh công cụ khi xem trang", "Tự ẩn: cuộn xuống chỉ còn một đảo nhỏ, vuốt lên để hiện lại. "
                        + "Ẩn hẳn: trang chiếm trọn màn hình; chạm tay nắm nhỏ ở mép để gọi thanh, chạm vào trang để cất đi. "
                        + "Kéo tay nắm lên xuống để đổi chỗ.",
                VeloConfig.BARS_HIDING_LABELS, new SettingsKit.Segmented(this, incognito, VeloConfig.BARS_HIDING_LABELS,
                        VeloConfig.getBarsHiding(this), new SettingsKit.OnPick() {
                    @Override
                    public void pick(int i) {
                        VeloConfig.setBarsHiding(a, i);
                        refreshSummaries();
                    }
                }));
        toggle(gBars, "Chế độ tay trái", "Các nút trên thanh đảo chiều: nút 3 chấm ở góc trái, dễ bấm bằng ngón cái trái (mọi bố cục thanh).",
                VeloConfig.isLeftHanded(this), new CompoundButton.OnCheckedChangeListener() {
                    @Override
                    public void onCheckedChanged(CompoundButton b, boolean checked) {
                        VeloConfig.setLeftHanded(a, checked);
                    }
                });
        backRow = toggle(gBars, "Hiện nút Trang chủ trên thanh địa chỉ", "Quay lại trang trước bằng cử chỉ hoặc phím Quay lại của máy. Giữ ô địa chỉ để xem các trang đã qua.",
                VeloConfig.isShowBackButton(this), new CompoundButton.OnCheckedChangeListener() {
                    @Override
                    public void onCheckedChanged(CompoundButton b, boolean checked) {
                        if (!syncingBack) {
                            VeloConfig.setShowBackButton(a, checked);
                        }
                    }
                });

        // 4. Search & pages
        gSearch = drawer("search", VeloIcons.SEARCH, "Tìm kiếm & trang web", 0xFF3B82F6);
        choice(gSearch, "Công cụ tìm kiếm", null, VeloConfig.SEARCH_LABELS, new SettingsKit.Chips(this, incognito,
                VeloConfig.SEARCH_LABELS, VeloConfig.getSearchEngineIndex(this), new SettingsKit.OnPick() {
                    @Override
                    public void pick(int i) {
                        VeloConfig.setSearchEngineIndex(a, i);
                        refreshSummaries();
                    }
                }));
        choice(gSearch, "Dịch trang sang", null, VeloTranslator.TARGET_LABELS, new SettingsKit.Chips(this, incognito,
                VeloTranslator.TARGET_LABELS, translateIndex(), new SettingsKit.OnPick() {
                    @Override
                    public void pick(int i) {
                        VeloConfig.setTranslateTarget(a, VeloTranslator.TARGET_CODES[i]);
                        refreshSummaries();
                    }
                }));
        toggle(gSearch, "Mặc định mở bản cho máy tính", "Trang web hiện bố cục desktop. Từng trang có thể đổi riêng trong menu ⋮.",
                VeloConfig.isDesktopDefault(this), new CompoundButton.OnCheckedChangeListener() {
                    @Override
                    public void onCheckedChanged(CompoundButton b, boolean checked) {
                        VeloConfig.setDesktopDefault(a, checked);
                    }
                });

        // 5. Video
        gVideo = drawer("video", VeloIcons.VIDEO, "Video & YouTube", 0xFFEF4444);
        choice(gVideo, "Chất lượng YouTube", "Dùng dữ liệu di động thì tối đa 720p.", YT_SHORT,
                new SettingsKit.Segmented(this, incognito, YT_SHORT,
                        clamp(VeloConfig.getYoutubeQuality(this), YT_SHORT.length), new SettingsKit.OnPick() {
                    @Override
                    public void pick(int i) {
                        VeloConfig.setYoutubeQuality(a, i);
                        refreshSummaries();
                    }
                }));
        toggle(gVideo, "YouTube như ứng dụng", "Ẩn thanh địa chỉ khi xem YouTube; thanh dưới vẫn có Tìm kiếm, Tab, Menu.",
                VeloConfig.isYoutubeAppMode(this), new CompoundButton.OnCheckedChangeListener() {
                    @Override
                    public void onCheckedChanged(CompoundButton b, boolean checked) {
                        VeloConfig.setYoutubeAppMode(a, checked);
                    }
                });
        toggle(gVideo, "Thanh công cụ nổi trên video", "Chạm vào video để hiện PiP, thu nhỏ, toàn màn hình.",
                VeloConfig.isVideoBarEnabled(this), new CompoundButton.OnCheckedChangeListener() {
                    @Override
                    public void onCheckedChanged(CompoundButton b, boolean checked) {
                        VeloConfig.setVideoBarEnabled(a, checked);
                    }
                });
        toggle(gVideo, "Phát nền khi tắt màn hình", "Âm thanh video vẫn phát khi rời ứng dụng hoặc khoá máy.",
                VeloConfig.isBgPlayEnabled(this), new CompoundButton.OnCheckedChangeListener() {
                    @Override
                    public void onCheckedChanged(CompoundButton b, boolean checked) {
                        VeloConfig.setBgPlayEnabled(a, checked);
                    }
                });
        toggle(gVideo, VideoGestures.LABEL_SEEK, "Khi xem video toàn màn hình: kéo sang trái / phải để lùi / tới.",
                VideoGestures.seek(this), new CompoundButton.OnCheckedChangeListener() {
                    @Override
                    public void onCheckedChanged(CompoundButton b, boolean checked) {
                        VideoGestures.set(a, VideoGestures.KEY_SEEK, checked);
                    }
                });
        toggle(gVideo, VideoGestures.LABEL_VERTICAL, "Nửa trái: độ sáng · nửa phải: âm lượng.",
                VideoGestures.vertical(this), new CompoundButton.OnCheckedChangeListener() {
                    @Override
                    public void onCheckedChanged(CompoundButton b, boolean checked) {
                        VideoGestures.set(a, VideoGestures.KEY_VERTICAL, checked);
                    }
                });
        toggle(gVideo, VideoGestures.LABEL_HOLD, "Giữ ngón tay trên video, thả ra là về tốc độ cũ.",
                VideoGestures.hold(this), new CompoundButton.OnCheckedChangeListener() {
                    @Override
                    public void onCheckedChanged(CompoundButton b, boolean checked) {
                        VideoGestures.set(a, VideoGestures.KEY_HOLD, checked);
                    }
                });
        final TextView[] dspSubRef = {null};
        dspSubRef[0] = link(gVideo, VeloIcons.EQ, "Âm thanh Velo (XEQ)", VeloAudioDsp.summaryLine(this),
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        VeloAudioDspSheet.show(a, incognito, new Runnable() {
                            @Override
                            public void run() {
                                if (dspSubRef[0] != null) {
                                    dspSubRef[0].setText(VeloAudioDsp.summaryLine(a));
                                }
                            }
                        });
                    }
                });
        refreshers.add(new Runnable() {
            @Override
            public void run() {
                if (dspSubRef[0] != null) {
                    dspSubRef[0].setText(VeloAudioDsp.summaryLine(a));
                }
            }
        });

        // 6. Blocking & privacy
        gPrivacy = drawer("privacy", VeloIcons.SHIELD, "Chặn quảng cáo & riêng tư", 0xFF22C55E);
        link(gPrivacy, VeloIcons.SHIELD, "Bộ lọc quảng cáo & trình theo dõi", "Danh sách lọc, cookie, ngoại lệ cho từng trang",
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        String url = getIntent() != null ? getIntent().getStringExtra(EXTRA_PAGE_URL) : null;
                        VeloShieldsActivity.launch(a, incognito ? null : url);
                    }
                });
        toggle(gPrivacy, "Khoá tab ẩn danh", IncognitoLock.isDeviceSecure(this)
                        ? "Mở tab ẩn danh bằng vân tay, khuôn mặt hoặc mã khoá máy. Rời Velo quá 30 giây sẽ khoá lại."
                        : "Cần đặt khoá màn hình của máy (vân tay, khuôn mặt, mã PIN) để dùng.",
                IncognitoLock.isEnabled(this), new CompoundButton.OnCheckedChangeListener() {
                    @Override
                    public void onCheckedChanged(CompoundButton b, boolean checked) {
                        IncognitoLock.setEnabled(a, checked);
                        if (checked && !IncognitoLock.isDeviceSecure(a)) {
                            android.widget.Toast.makeText(a, "Máy chưa đặt khoá màn hình", android.widget.Toast.LENGTH_SHORT).show();
                        }
                    }
                });
        toggle(gPrivacy, "Chặn cửa sổ bật lên", "Ngăn trang tự mở tab quảng cáo (popup / popunder).",
                VeloConfig.isBlockPopupsEnabled(this), new CompoundButton.OnCheckedChangeListener() {
                    @Override
                    public void onCheckedChanged(CompoundButton b, boolean checked) {
                        VeloConfig.setBlockPopupsEnabled(a, checked);
                    }
                });
        toggle(gPrivacy, "Chặn trang tự chuyển hướng", "Ngăn trang tự nhảy sang quảng cáo hoặc tự mở ứng dụng khác.",
                VeloConfig.isBlockAutoRedirectsEnabled(this), new CompoundButton.OnCheckedChangeListener() {
                    @Override
                    public void onCheckedChanged(CompoundButton b, boolean checked) {
                        VeloConfig.setBlockAutoRedirectsEnabled(a, checked);
                    }
                });
        toggle(gPrivacy, "Mở liên kết bằng ứng dụng", "Bấm vào link của trang có ứng dụng trên máy (Shopee, TikTok, Facebook...) sẽ mở thẳng ứng dụng đó.",
                VeloConfig.isOpenAppLinksEnabled(this), new CompoundButton.OnCheckedChangeListener() {
                    @Override
                    public void onCheckedChanged(CompoundButton b, boolean checked) {
                        VeloConfig.setOpenAppLinksEnabled(a, checked);
                    }
                });
        toggle(gPrivacy, "Vượt chặn nhà mạng", "Trang bị nhà mạng chặn bằng DNS (ví dụ trả về 127.0.0.1) tự mở qua DNS-over-HTTPS, không cần VPN.",
                VeloUnblock.isEnabled(this), new CompoundButton.OnCheckedChangeListener() {
                    @Override
                    public void onCheckedChanged(CompoundButton b, boolean checked) {
                        VeloUnblock.setEnabled(a, checked);
                    }
                });
        if (!incognito) {
            // 1.3.0: pick what to clear + time range; and clearing when Velo closes
            link(gPrivacy, VeloIcons.DELETE, "Xoá dữ liệu duyệt web", "Lịch sử, cookie, bộ nhớ đệm, tab, quyền trang",
                    new View.OnClickListener() {
                        @Override
                        public void onClick(View v) {
                            VeloClearData.show(a, false, null);
                        }
                    });
            choice(gPrivacy, "Xoá dữ liệu khi thoát", "Khi đóng hẳn Velo (thoát hoặc vuốt khỏi đa nhiệm). Tab đang mở luôn được giữ.", VeloClearData.EXIT_LABELS,
                    new SettingsKit.Segmented(this, incognito, VeloClearData.EXIT_LABELS, VeloClearData.exitMode(this),
                            new SettingsKit.OnPick() {
                                @Override
                                public void pick(int i) {
                                    VeloClearData.setExitMode(a, i);
                                    android.widget.Toast.makeText(a, VeloClearData.exitSubtitle(a),
                                            android.widget.Toast.LENGTH_SHORT).show();
                                    refreshSummaries();
                                }
                            }));
        }
        final TextView dnsSub = link(gPrivacy, VeloIcons.DNS, "DNS bảo mật (DoH)", dnsLine(), new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                VeloSecureDnsActivity.launch(a);
            }
        });
        refreshers.add(new Runnable() {
            @Override
            public void run() {
                dnsSub.setText(dnsLine());
            }
        });

        // 7. App
        gApp = drawer("app", VeloIcons.DOWNLOAD, "Tải xuống & ứng dụng", 0xFF8B5CF6);
        link(gApp, VeloIcons.DOWNLOAD, "Tệp đã tải xuống", "Mở lại tệp, ảnh, video đã tải", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                VeloDownloadsActivity.launch(a, incognito);
            }
        });
        if (!incognito) {
            buildStorageRows(gApp);
        }
        if (!incognito) {
            // 1.2.4: bookmarks as a standard bookmark file (backup, or moving to / from another browser)
            link(gApp, VeloIcons.BOOKMARK, "Xuất dấu trang", "Lưu thành tệp HTML để sao lưu hoặc chuyển sang trình duyệt khác",
                    new View.OnClickListener() {
                        @Override
                        public void onClick(View v) {
                            pickBookmarkFile(true);
                        }
                    });
            link(gApp, VeloIcons.BOOKMARK, "Nhập dấu trang", "Thêm dấu trang từ tệp HTML xuất ra từ trình duyệt khác",
                    new View.OnClickListener() {
                        @Override
                        public void onClick(View v) {
                            pickBookmarkFile(false);
                        }
                    });
        }
        if (!incognito) {
            final TextView defSub = link(gApp, VeloIcons.GLOBE, "Trình duyệt mặc định", VeloDefaultBrowser.subtitle(this),
                    new View.OnClickListener() {
                        @Override
                        public void onClick(View v) {
                            VeloDefaultBrowser.request(a);
                        }
                    });
            refreshers.add(new Runnable() {
                @Override
                public void run() {
                    defSub.setText(VeloDefaultBrowser.subtitle(a));
                }
            });
        }
        link(gApp, VeloIcons.SPEED, "Tốc độ mở ứng dụng", VeloStartupStats.summary(this), new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                android.content.ClipboardManager cm = (android.content.ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
                if (cm != null) {
                    cm.setPrimaryClip(android.content.ClipData.newPlainText("Velo",
                            "Velo v" + VeloUpdateManager.getCurrentInstalledVersion(a) + " · mở app: " + VeloStartupStats.summary(a)));
                    android.widget.Toast.makeText(a, "Đã chép số đo", android.widget.Toast.LENGTH_SHORT).show();
                }
            }
        });
        link(gApp, VeloIcons.REFRESH, "Cập nhật ứng dụng", "Đang dùng v" + VeloUpdateManager.getCurrentInstalledVersion(this)
                + " • chạm để kiểm tra bản mới", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                VeloUpdateManager.checkForUpdatesInteractive(a);
            }
        });

        refreshers.add(new Runnable() {
            @Override
            public void run() {
                refreshSummaries();
            }
        });
    }

    // ---- 1.1.6 storage: liquid gauge, "Dọn ngay", smart cleaning switch

    private SettingsTank tank;
    private TextView storageSub;
    private TextView cleanBtn;
    private boolean cleaning;

    private void buildStorageRows(final SettingsKit.Drawer d) {
        final Activity a = this;
        SettingsKit.Row row = new SettingsKit.Row(this, incognito,
                d.groupTitle + " Bộ nhớ đệm dung lượng dọn cache bộ nhớ");
        row.setOrientation(LinearLayout.VERTICAL);
        row.setPadding(dp(16), dp(13), dp(16), dp(14));
        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        TextView[] sub = new TextView[1];
        head.addView(SettingsKit.textColumn(this, incognito, "Bộ nhớ đệm", "Đang đo…", sub),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        storageSub = sub[0];
        int acc = VeloTheme.accent(this, incognito);
        cleanBtn = VeloTheme.text(this, "Dọn ngay", 13.5f, acc, true);
        cleanBtn.setGravity(Gravity.CENTER);
        cleanBtn.setPadding(dp(14), dp(7), dp(14), dp(7));
        cleanBtn.setBackground(VeloTheme.panel(this, VeloGlass.pick(this, VeloTheme.accentSoft(this, incognito), (acc & 0x00FFFFFF) | 0x1F000000),
                VeloGlass.pick(this, 17f, 16f), 0, 0));
        cleanBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                cleanNow(d.hue);
            }
        });
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        blp.leftMargin = dp(10);
        head.addView(cleanBtn, blp);
        row.addView(head);
        tank = new SettingsTank(this, incognito);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        tlp.topMargin = dp(12);
        row.addView(tank, tlp);
        d.addRow(row);
        toggle(d, "Tự dọn thông minh",
                "Khi Velo chạy nền (tối đa 12 giờ/lần): xoá tệp tạm, làm trống bộ nhớ đệm khi vượt giới hạn "
                        + "theo dung lượng trống của máy, xoá dữ liệu lớn của trang đã 45 ngày không mở. "
                        + "Không bao giờ đụng tới đăng nhập, tab đang mở, dấu trang.",
                VeloCacheJanitor.isEnabled(this), new CompoundButton.OnCheckedChangeListener() {
                    @Override
                    public void onCheckedChanged(CompoundButton b, boolean checked) {
                        VeloCacheJanitor.setEnabled(a, checked);
                        measureStorage();
                    }
                });
        toggle(d, "Tab tự ngủ", "Tab không dùng 30 phút sẽ nhả bộ nhớ (vẫn giữ lịch sử và chỗ đang đọc), "
                        + "mở lại là tải tiếp. Tab đang phát nhạc/video không ngủ.",
                VeloConfig.isTabSleep(this), new CompoundButton.OnCheckedChangeListener() {
                    @Override
                    public void onCheckedChanged(CompoundButton b, boolean checked) {
                        VeloConfig.setTabSleep(a, checked);
                    }
                });
        final SettingsTank built = tank;
        refreshers.add(new Runnable() {
            @Override
            public void run() {
                // after the screen has settled: the site-storage query may wake the WebView engine
                built.postDelayed(new Runnable() {
                    @Override
                    public void run() {
                        if (built == tank) {
                            measureStorage();
                        }
                    }
                }, 350);
            }
        });
    }

    private void measureStorage() {
        final SettingsTank t = tank;
        final TextView sub = storageSub;
        if (t == null || sub == null) {
            return;
        }
        VeloCacheJanitor.measure(this, new VeloCacheJanitor.Done() {
            @Override
            public void onDone(VeloCacheJanitor.Report r) {
                if (isFinishing() || t != tank) {
                    return;
                }
                showStorage(r);
            }
        });
    }

    private void showStorage(VeloCacheJanitor.Report r) {
        float fill = r.cap > 0 ? r.httpCache / (float) r.cap : 0f;
        String line = VeloCacheJanitor.storageLine(r, VeloCacheJanitor.freedTotal(this),
                VeloCacheJanitor.isEnabled(this));
        storageSub.setText(line);
        tank.setLevel(fill, "Bộ nhớ đệm " + VeloCacheJanitor.formatBytes(r.httpCache) + " trên giới hạn "
                + VeloCacheJanitor.formatBytes(r.cap));
    }

    private void cleanNow(final int hue) {
        if (cleaning || tank == null) {
            return;
        }
        cleaning = true;
        cleanBtn.setText("Đang dọn…");
        cleanBtn.setEnabled(false);
        android.webkit.WebView tmp = null;
        try {
            tmp = new android.webkit.WebView(this);
        } catch (RuntimeException e) {
            VeloLog.w("VeloSettings", "no WebView for cache clearing", e);
        }
        final android.webkit.WebView helper = tmp;
        VeloCacheJanitor.runIfDue(this, VeloCacheJanitor.standardHost(new BrowserStorage(getFilesDir()), null,
                helper, VeloMediaService.isAnyActive()), true, new VeloCacheJanitor.Done() {
            @Override
            public void onDone(VeloCacheJanitor.Report r) {
                if (helper != null) {
                    helper.destroy();
                }
                cleaning = false;
                if (isFinishing() || cleanBtn == null) {
                    return;
                }
                cleanBtn.setText("Dọn ngay");
                cleanBtn.setEnabled(true);
                if (sparks != null) {
                    sparks.ignite(cleanBtn, hue, 30);
                }
                showSnack(r.freed > 0 ? "Đã giải phóng " + VeloCacheJanitor.formatBytes(r.freed)
                        : "Bộ nhớ đệm đã gọn sẵn", -1);
                measureStorage(); // the tank drains to the new level
            }
        });
    }

    /** One line under each drawer title: the current values, so nothing has to be opened to check. */
    private void refreshSummaries() {
        syncMirror();
        if (gAccount != null) {
            gAccount.setSummary(SettingsSpec.summary(2,
                    VeloGoogleSyncManager.isGoogleSignedIn(this) ? "Đã đăng nhập Google" : "Chưa đăng nhập",
                    VeloVault.isSetUp(this) ? "Kho mật khẩu bật" : "Chưa có kho mật khẩu"));
        }
        gLook.setSummary(SettingsSpec.summary(3,
                THEME_SHORT[clamp(VeloConfig.getThemeMode(this), 3)],
                VeloConfig.isLiquidLook(this) ? LOOK_SHORT[1] : null,
                VeloConfig.isPageTint(this) ? "Màu theo trang" : null,
                VeloConfig.isWebDarkForced(this) ? "Làm tối trang" : null,
                "Chuyển động " + VeloConfig.MOTION_LABELS[clamp(VeloConfig.getMotionMode(this), 3)].toLowerCase()));
        gBars.setSummary(SettingsSpec.summary(3,
                "Thanh " + BAR_SHORT[clamp(VeloConfig.getToolbarPositionIndex(this), 3)].toLowerCase(),
                VeloConfig.getBarsHiding(this) > 0 ? VeloConfig.BARS_HIDING_LABELS[VeloConfig.getBarsHiding(this)] : null,
                VeloConfig.isShowBackButton(this) ? "Có nút Trang chủ" : null));
        gSearch.setSummary(SettingsSpec.summary(3,
                VeloConfig.SEARCH_LABELS[clamp(VeloConfig.getSearchEngineIndex(this), VeloConfig.SEARCH_LABELS.length)],
                "Dịch sang " + VeloTranslator.labelFor(VeloConfig.getTranslateTarget(this)).replace("Tiếng ", "tiếng "),
                VeloConfig.isDesktopDefault(this) ? "Bản máy tính" : null));
        gVideo.setSummary(SettingsSpec.summary(3,
                "YouTube " + YT_SHORT[clamp(VeloConfig.getYoutubeQuality(this), YT_SHORT.length)].toLowerCase(),
                VeloConfig.isBgPlayEnabled(this) ? "Phát nền" : null,
                VeloConfig.isYoutubeAppMode(this) ? "Như ứng dụng" : null));
        int blocks = (VeloConfig.isBlockPopupsEnabled(this) ? 1 : 0) + (VeloConfig.isBlockAutoRedirectsEnabled(this) ? 1 : 0);
        gPrivacy.setSummary(SettingsSpec.summary(2,
                blocks == 2 ? "Chặn popup & chuyển hướng" : blocks == 1 ? "Chặn một phần" : "Không chặn popup",
                VeloConfig.isDnsEnabled(this) ? "DNS bảo mật bật" : "DNS thường"));
        gApp.setSummary(SettingsSpec.summary(2, "Tải xuống, biểu tượng, cập nhật",
                "v" + VeloUpdateManager.getCurrentInstalledVersion(this)));
    }

    private String geminiOffLine() {
        return VeloGemini.isConnected(this) ? "Xoá key khỏi máy này" : "Chưa kết nối";
    }

    private String vaultLine() {
        return VeloVault.isSetUp(this) ? (VeloVault.isUnlocked() ? "Kho đang mở" : "Kho đã khoá • mở bằng vân tay")
                : "Lưu và tự điền mật khẩu, mã hoá trên máy";
    }

    private String dnsLine() {
        return VeloDnsVpnService.getSecureDnsSubtitle(this) + " • chỉ chạy khi mở ứng dụng";
    }

    private int translateIndex() {
        String code = VeloConfig.getTranslateTarget(this);
        for (int i = 0; i < VeloTranslator.TARGET_CODES.length; i++) {
            if (VeloTranslator.TARGET_CODES[i].equals(code)) {
                return i;
            }
        }
        return 0;
    }

    private static int clamp(int v, int n) {
        return Math.max(0, Math.min(n - 1, v));
    }

    // ================================================================== DrawerHost

    private SettingsKit.Drawer openDrawer() {
        for (SettingsKit.Drawer d : drawers) {
            if (d.isOpen()) {
                return d;
            }
        }
        return null;
    }

    @Override
    public void onDrawerOpening(SettingsKit.Drawer opening) {
        if (searching) {
            return;
        }
        for (SettingsKit.Drawer d : drawers) {
            if (d != opening && d.isOpen()) {
                d.settle(false, true);
            }
        }
        if (aurora != null) {
            aurora.tintTo(opening.hue); // the room takes the group's colour
            aurora.focusOn(lightY());
        }
    }

    @Override
    public void onDrawerClosing(SettingsKit.Drawer closing) {
        if (searching || aurora == null) {
            return;
        }
        for (SettingsKit.Drawer d : drawers) {
            if (d != closing && d.isOpen()) {
                return; // another drawer is taking the light
            }
        }
        aurora.tintTo(VeloTheme.accent(this, incognito));
        aurora.focusOn(lightY());
    }

    @Override
    public void onDrawerBurst(SettingsKit.Drawer d, View icon) {
        if (sparks != null) {
            sparks.ignite(icon, d.hue, 30);
        }
    }

    /** Where the room's main light should sit: behind the open drawer, else behind the mirror. */
    private float lightY() {
        if (aurora == null) {
            return 0f;
        }
        SettingsKit.Drawer open = searching ? null : openDrawer();
        View anchor = open != null ? open : hero;
        if (anchor == null || !anchor.isAttachedToWindow() || anchor.getVisibility() != View.VISIBLE) {
            return aurora.getHeight() * 0.18f;
        }
        int[] a = new int[2];
        int[] b = new int[2];
        anchor.getLocationInWindow(a);
        aurora.getLocationInWindow(b);
        float y = a[1] - b[1] + Math.min(anchor.getHeight(), aurora.getHeight()) * 0.4f;
        return Math.max(-aurora.getHeight() * 0.2f, Math.min(aurora.getHeight() * 1.1f, y));
    }

    @Override
    public void onDrawerOpened(final SettingsKit.Drawer d) {
        if (searching || scroll == null) {
            return;
        }
        if (aurora != null) {
            aurora.focusOn(lightY());
        }
        // Bring the whole drawer into view (its header first if it is taller than the screen).
        int margin = dp(12);
        int viewTop = scroll.getScrollY();
        int viewH = scroll.getHeight() - scroll.getPaddingBottom();
        int top = topInScroll(d) - margin;
        int bottom = top + margin + d.getHeight() + margin;
        int target = viewTop;
        if (bottom > viewTop + viewH) {
            target = Math.min(top, bottom - viewH);
        }
        if (top < target) {
            target = top;
        }
        if (target != viewTop) {
            if (VeloMotion.enabled(this)) {
                scroll.smoothScrollTo(0, Math.max(0, target));
            } else {
                scroll.scrollTo(0, Math.max(0, target));
            }
        }
    }

    // ---- 1.3.0 foldables / tablets: drawers in two columns on a wide window, content never wider than it reads well

    private LinearLayout drawerArea;
    private int drawerCols = -1;

    /** 2 columns from 760 dp (unfolded foldable, tablet, landscape); the body stays readable (≤ 720 / 1120 dp). */
    static int settingsColumns(int widthDp) {
        return widthDp >= 760 ? 2 : 1;
    }

    private int bodyWidth() {
        int w = VeloScreen.widthDp(this);
        int maxDp = settingsColumns(w) == 2 ? 1120 : VeloScreen.CONTENT_MAX_DP;
        return w > maxDp ? dp(maxDp) : ViewGroup.LayoutParams.MATCH_PARENT;
    }

    private static void detach(View v) {
        if (v.getParent() instanceof ViewGroup) {
            ((ViewGroup) v.getParent()).removeView(v);
        }
    }

    /** Puts the drawers in one or two columns (first half left, rest right, in order). */
    private void layoutDrawers(boolean force) {
        if (drawerArea == null) {
            return;
        }
        int cols = settingsColumns(VeloScreen.widthDp(this));
        if (!force && cols == drawerCols) {
            return;
        }
        drawerCols = cols;
        for (SettingsKit.Drawer d : drawers) {
            detach(d);
        }
        drawerArea.removeAllViews();
        if (cols == 1) {
            for (SettingsKit.Drawer d : drawers) {
                drawerArea.addView(d, blockLp(10));
            }
            return;
        }
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setBaselineAligned(false);
        LinearLayout left = new LinearLayout(this);
        left.setOrientation(LinearLayout.VERTICAL);
        LinearLayout right = new LinearLayout(this);
        right.setOrientation(LinearLayout.VERTICAL);
        int half = (drawers.size() + 1) / 2;
        for (int i = 0; i < drawers.size(); i++) {
            (i < half ? left : right).addView(drawers.get(i), blockLp(10));
        }
        LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        llp.rightMargin = dp(6);
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        rlp.leftMargin = dp(6);
        row.addView(left, llp);
        row.addView(right, rlp);
        drawerArea.addView(row, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
    }

    /** Top of {@code v} inside the scrolled body (drawers may sit in a column now). */
    private int topInScroll(View v) {
        int y = 0;
        View cur = v;
        while (cur != null && cur != bodyRef) {
            y += cur.getTop();
            cur = cur.getParent() instanceof View ? (View) cur.getParent() : null;
        }
        return y;
    }

    @Override
    public void onConfigurationChanged(android.content.res.Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        if (!swapping && builtDark != VeloTheme.isDark(this, incognito)) {
            swapping = true;
            VeloMotion.recreateWithFade(this); // 1.4.2: "Theo máy" and the phone changed
            return;
        }
        // 1.3.0: fold / unfold / rotate without a restart: re-flow the columns and the readable width
        if (bodyRef != null && bodyRef.getLayoutParams() != null) {
            ViewGroup.LayoutParams lp = bodyRef.getLayoutParams();
            int w = bodyWidth();
            if (lp.width != w) {
                lp.width = w;
                bodyRef.setLayoutParams(lp);
            }
        }
        layoutDrawers(false);
    }

    private int dp(float v) {
        return VeloTheme.dp(this, v);
    }

    @Override
    public void finish() {
        super.finish();
        VeloMotion.onScreenFinished(this);
    }
}
