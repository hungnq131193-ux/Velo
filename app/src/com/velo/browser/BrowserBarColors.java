package com.velo.browser;

import android.graphics.Color;
import android.graphics.PorterDuff;
import android.os.Build;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.webkit.ValueCallback;
import android.webkit.WebView;
import android.widget.FrameLayout;
import android.widget.ImageView;
import java.util.ArrayList;
import java.util.List;

/** Colours of the bars and the system bars: theme, page tint, progress bar. */
final class BrowserBarColors {

    private final VeloBrowserActivity ui;

    BrowserBarColors(VeloBrowserActivity ui) {
        this.ui = ui;
    }

    /** What the bar colours depend on (1.3.0: the full restyle + New Tab page rebuild only when it changes). */
    String barThemeKey() {
        boolean inc = ui.isIncognitoMode();
        return inc + "|" + VeloTheme.isDark(ui, inc) + "|" + VeloTheme.accent(ui, inc) + "|"
                + VeloActionLight.enabled(ui) + "|" + VeloConfig.getMotionMode(ui);
    }

    void applyThemeColorsToBars() {
        ui.appliedBarThemeKey = barThemeKey();
        boolean inc = ui.isIncognitoMode();
        boolean dark = VeloTheme.isDark(ui, inc);
        int acc = VeloTheme.accent(ui, inc);
        int pri = VeloTheme.textPrimary(ui, inc);
        int sec = VeloTheme.textSecondary(ui, inc);

        ui.rootStack.setBackgroundColor(VeloTheme.bg(ui, inc));
        // compact capsule: a long lens over the bar's picture, full radius
        ui.omniboxPillShape = VeloGlass.pane(ui, VeloGlass.pick(ui, 99f, 20f), pillFill(pageTint().pillColor()));
        applyPillStroke();
        ui.omniboxPill.setBackground(new android.graphics.drawable.RippleDrawable(
                android.content.res.ColorStateList.valueOf(dark ? 0x22FFFFFF : 0x14000000), ui.omniboxPillShape, null));
        // bar / pill / divider backgrounds, status bar, then icons and text
        pageTint().reapply();
        applyBarForeground();
        updateSystemBars();

        ui.videoChipBtn.setImageDrawable(VeloIcons.chipLayer(ui, VeloIcons.VIDEO, 30, 6,
                acc, VeloTheme.accentSoft(ui, inc)));
        ui.island.styleDspToolbarIcons(pageTint().shownForeground());

        applyProgressDrawable();
        ui.appliedPhoton = VeloActionLight.enabled(ui);

        VeloGlass.room(ui.findBar, inc).from(0f, 180f).plain(VeloTheme.surface(ui, inc));
        ui.translate.styleTranslateBar();
        ui.findInput.setTextColor(pri);
        ui.findInput.setHintTextColor(sec);
        if (ui.findCountTv != null) {
            ui.findCountTv.setTextColor(sec);
        }
        if (ui.findPrevBtn != null) {
            ui.findPrevBtn.setImageDrawable(VeloIcons.stroke(ui, VeloIcons.CHEVRON_UP, 18, pri));
        }
        if (ui.findNextBtn != null) {
            ui.findNextBtn.setImageDrawable(VeloIcons.stroke(ui, VeloIcons.CHEVRON_DOWN, 18, pri));
        }
        if (ui.findCloseBtn != null) {
            ui.findCloseBtn.setImageDrawable(VeloIcons.stroke(ui, VeloIcons.CLOSE, 18, pri));
        }

        if (ui.swipeRefreshLayout != null) {
            ui.swipeRefreshLayout.applyTheme(inc);
        }
        if (ui.ntpView != null) {
            ui.ntpView.rebuild();
        }
        if (ui.omniboxOverlay != null) {
            ui.omniboxOverlay.applyTheme();
        }
        if (ui.tabSwitcherOverlay != null) {
            ui.tabSwitcherOverlay.applyTheme();
            if (ui.tabSwitcherOverlay.getVisibility() == View.VISIBLE) {
                ui.refreshTabSwitcherCards();
            }
        }
        ui.bars.refreshToolbarForActiveTab();
    }

    PageTintController pageTint() {
        if (ui.pageTint == null) {
            ui.pageTint = new PageTintController(ui, new PageTintController.Host() {
                @Override
                public boolean tintAllowed() {
                    return !ui.isIncognitoMode() && !ui.ytModeApplied && VeloConfig.isPageTint(ui)
                            && !ui.pageScripts.webDarkFor(ui.activeTab() != null ? ui.activeTab().url : null);
                }

                @Override
                public int themeBar() {
                    return VeloTheme.toolbarBg(ui, ui.isIncognitoMode());
                }

                @Override
                public int themePill() {
                    return VeloTheme.omniboxBg(ui, ui.isIncognitoMode());
                }

                @Override
                public int themeForeground() {
                    return VeloTheme.textPrimary(ui, ui.isIncognitoMode());
                }

                @Override
                public int themeSecondary() {
                    return VeloTheme.textSecondary(ui, ui.isIncognitoMode());
                }

                @Override
                public int themeDivider() {
                    return VeloTheme.divider(ui, ui.isIncognitoMode());
                }

                @Override
                public boolean themeDark() {
                    return VeloTheme.isDark(ui, ui.isIncognitoMode());
                }

                @Override
                public void paintBars(int bar, int pill, int divider, int fg, int sec) {
                    paintBarColors(bar, pill, divider, fg, sec);
                }

                @Override
                public void onSystemIconsChanged() {
                    updateSystemBars();
                }

                @Override
                public void onForegroundChanged() {
                    applyBarForeground();
                }
            });
        }
        return ui.pageTint;
    }

    /** Every frame of a page-colour fade: bar backgrounds, pill fill, hairlines, system bars. */
    private void paintBarColors(int bar, int pill, int divider, int fg, int sec) {
        tintIcon(ui.navBackBtn, fg);
        tintIcon(ui.navForwardBtn, fg);
        tintIcon(ui.homeBtn, fg);
        tintIcon(ui.ytSearchBtn, fg);
        for (int i = 0; i < barChips.size(); i++) {
            barChips.get(i).setInk(fg);
        }
        if (ui.ytDspBtn != null && !VeloAudioDsp.isEnabled(ui)) {
            tintIcon(ui.ytDspBtn, fg);
        }
        if (ui.bars.siteIconFollowsBar()) {
            tintIcon(ui.siteInfoBtn, sec);
        }
        tintIcon(ui.pillReloadBtn, sec);
        BrowserTab cur = ui.activeTab();
        ui.omniboxText.setTextColor(cur == null || cur.isNtp() ? sec : fg);
        boolean split = ui.tabCounterBtn.getParent() == ui.tabSplitBtn;
        if (split) {
            // default look: the split button is the bar's ink colour with the bar colour cut out of it
            boolean liquid = VeloGlass.on(ui);
            int ink = liquid ? fg : bar | 0xFF000000;
            ui.tabSplitShape.setTint(liquid ? BarChip.glassTint(fg) : fg);
            ui.tabCounterBox.setTextColor(ink);
            tintIcon(ui.newTabBtn, ink);
            ui.tabSplitDivider.setBackgroundColor(CapsuleBar.alpha(ink, 0x40));
        } else {
            ui.tabCounterBox.setTextColor(fg);
            tintIcon(ui.newTabBtn, fg);
            if (tabCounterFrame != null) {
                tabCounterFrame.setStroke(Math.max(2, ui.dp(1.7f)), fg);
            }
        }
        if (ui.tabDots != null) {
            ui.tabDots.setColors(fg, CapsuleBar.alpha(fg, 0x4D));
        }
        if (ui.omniboxGhostText != null) {
            ui.omniboxGhostText.setTextColor(fg);
        }
        for (VeloGlass.Backdrop b : barGlass) {
            if (b != null) {
                b.plain(bar).setTone(barTone(bar, b.mode == VeloGlass.INCOGNITO ? VeloTheme.INCOGNITO_TOOLBAR
                        : b.mode == VeloGlass.DARK ? VeloTheme.DARK_TOOLBAR : VeloTheme.LIGHT_TOOLBAR));
            }
        }
        if (!ui.ytModeApplied && ui.ytStatusSpacer != null) {
            ui.ytStatusSpacer.setBackgroundColor(bar);
        }
        if (ui.omniboxPillShape != null) {
            ui.omniboxPillShape.setTint(pillFill(pill));
        }
        int hairline = (divider & 0x00FFFFFF) | 0x99000000;
        ui.toolbarBottomDivider.setBackgroundColor(hairline);
        if (ui.bottomToolbarTopDivider != null) {
            ui.bottomToolbarTopDivider.setBackgroundColor(hairline);
        }
        if (!ui.ytModeApplied && ui.activeCustomVideoView == null && !ui.pip.isInPipCompat()) {
            Window w = ui.getWindow();
            if (w.getStatusBarColor() != bar) {
                w.setStatusBarColor(bar);
            }
            if (VeloConfig.isBottomToolbar(ui) && w.getNavigationBarColor() != bar) {
                w.setNavigationBarColor(bar);
            }
        }
    }

    /** Recolours a single-colour stroke icon without building a new drawable (cheap, every frame). */
    static void tintIcon(ImageView v, int color) {
        if (v != null) {
            v.setColorFilter(color, android.graphics.PorterDuff.Mode.SRC_IN);
        }
    }

    private android.graphics.drawable.GradientDrawable tabCounterFrame;

    /** Frosted discs behind the bar buttons; recoloured with the bar in {@link #paintBarColors}. */
    private final List<BarChip> barChips = new ArrayList<>();

    private android.graphics.drawable.Drawable chipFor(int fg, boolean dark) {
        BarChip c = BarChip.tone(ui, fg);
        barChips.add(c);
        return BarChip.pressable(ui, c, dark);
    }

    private void styleBarButton(ImageView b, String icon, int fg, boolean dark) {
        b.setImageDrawable(VeloIcons.stroke(ui, icon, 20, fg, 2.1f));
        b.setBackground(chipFor(fg, dark));
        VeloMotion.pressFeedback(b); // same listener each time: a soft press-in
    }

    /** Top and bottom bar: flat in the page colour like the status bar, with a picture only their buttons show. */
    private final VeloGlass.Backdrop[] barGlass = new VeloGlass.Backdrop[2];
    BarWaves waves;

    /** The bars stand on the dark or the pale picture, whichever their icons read on. */
    private void layBarGlass(boolean dark) {
        int mode = ui.isIncognitoMode() ? VeloGlass.INCOGNITO : dark ? VeloGlass.DARK : VeloGlass.LIGHT;
        if (barGlass[0] != null && barGlass[0].mode == mode) {
            return;
        }
        barGlass[0] = VeloGlass.room(ui.topToolbar, mode, 0f).from(0f, 36f).lively();
        barGlass[1] = VeloGlass.room(ui.bottomNavToolbar, mode, 0f)
                .from(0f, ui.getResources().getConfiguration().screenHeightDp - 24f).lively();
    }

    /**
     * Pure rule (unit-tested): the page colour laid over the picture in the bars' buttons. A plain white or dark bar leaves the
     * picture as it is, a colour far from it takes over fully, so a page's colour fades in without a jump.
     */
    static int barTone(int bar, int themeBar) {
        int far = Math.max(Math.abs((bar >> 16 & 255) - (themeBar >> 16 & 255)),
                Math.max(Math.abs((bar >> 8 & 255) - (themeBar >> 8 & 255)), Math.abs((bar & 255) - (themeBar & 255))));
        return (bar & 0x00FFFFFF) | Math.min(255, far * 6) << 24;
    }

    private int pillFill(int pill) {
        return VeloGlass.on(ui) ? (pill & 0x00FFFFFF) | 0x7A000000 : pill;
    }

    /** Default look: a hairline round the address pill (the glass one has its own lit rim). */
    private void applyPillStroke() {
        if (ui.omniboxPillShape != null && !VeloGlass.on(ui)) {
            ui.omniboxPillShape.outline(Math.max(1, ui.dp(0.8f)), pageTint().barDark() ? 0x1FFFFFFF : 0x14000000);
        }
    }

    /** Icons and text on the bars, in the colour that reads on the current bar colour. */
    void applyBarForeground() {
        PageTintController t = pageTint();
        boolean dark = t.barDark();
        int pri = t.foreground();
        applyPillStroke();
        layBarGlass(dark);
        if (waves == null) {
            waves = new BarWaves(ui.rootStack, barGlass, BarWaves.FRAME_MS, new BarWaves.Stage() {
                @Override
                public boolean inFront() {
                    return ui.activityResumed && ui.hasWindowFocus() && ui.activeCustomVideoView == null;
                }

                @Override
                public boolean hold() {
                    // the split layout keeps its top bar; a page being scrolled gets every frame
                    return ui.barsHider().isHidden() && (VeloConfig.getToolbarLayout(ui) != VeloConfig.LAYOUT_SPLIT
                            || VeloConfig.isHideBarsFully(ui))
                            || android.os.SystemClock.uptimeMillis() - ui.lastPageTouchMs <= 500L;
                }
            });
        }
        waves.wake();
        ui.siteInfoBtn.setBackground(VeloTheme.ripple(ui, Color.TRANSPARENT, 16f, dark));
        ui.pillReloadBtn.setBackground(VeloTheme.ripple(ui, Color.TRANSPARENT, 17f, dark));
        // 1.3.0 look: every bar button sits on a frosted disc in the bar's ink colour (it follows the page
        // colour), bolder icons; the menu is the main button on a blue-violet gradient disc
        barChips.clear();
        if (ui.navBackBtn != null) {
            styleBarButton(ui.navBackBtn, VeloIcons.BACK, pri, dark);
        }
        if (ui.navForwardBtn != null) {
            styleBarButton(ui.navForwardBtn, VeloIcons.FORWARD, pri, dark);
        }
        styleBarButton(ui.homeBtn, VeloIcons.HOME, pri, dark);
        ui.menuBtn.setScaleType(ImageView.ScaleType.CENTER);
        ui.menuBtn.setImageDrawable(VeloIcons.stroke(ui, VeloIcons.MORE_VERT, 21, Color.WHITE, 2.4f));
        ui.menuBtn.setColorFilter(dark ? BarChip.HERO_ICON_DARK : BarChip.HERO_ICON_LIGHT,
                android.graphics.PorterDuff.Mode.SRC_IN);
        ui.menuBtn.setBackground(BarChip.pressable(ui, BarChip.hero(ui, dark), dark));
        VeloMotion.pressFeedback(ui.menuBtn);
        VeloMotion.pressFeedback(ui.tabCounterBtn);
        if (ui.ytDspBtn != null) {
            ui.ytDspBtn.setBackground(chipFor(pri, dark));
            ui.island.styleDspToolbarIcons(pri);
        }
        ui.tabCounterBox.setTextColor(pri);
        if (ui.tabCounterBtn.getParent() == ui.tabSplitBtn) {
            // inside [count | +]: a plain bold number, the split button is the frame
            tabCounterFrame = null;
            ui.tabCounterBox.setBackground(null);
            ui.tabCounterBox.setLayoutParams(new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));
            ui.tabCounterBox.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 13.5f);
            ui.tabCounterBtn.setBackground(VeloTheme.ripple(ui, Color.TRANSPARENT, 20f, dark == VeloGlass.on(ui)));
            ui.newTabBtn.setScaleType(ImageView.ScaleType.FIT_CENTER);
            ui.newTabBtn.setImageDrawable(VeloIcons.stroke(ui, VeloIcons.PLUS, 20, Color.WHITE));
            ui.newTabBtn.setBackground(VeloTheme.ripple(ui, Color.TRANSPARENT, 20f, dark == VeloGlass.on(ui)));
        } else {
            tabCounterFrame = VeloTheme.rounded(ui, Color.TRANSPARENT, 6.5f, Math.max(2, ui.dp(1.9f)), pri);
            ui.tabCounterBox.setBackground(tabCounterFrame);
            ui.tabCounterBox.setLayoutParams(new FrameLayout.LayoutParams(ui.dp(20), ui.dp(20), Gravity.CENTER));
            ui.tabCounterBox.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 10.5f);
            ui.tabCounterBox.setTypeface(android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.BOLD));
            ui.tabCounterBtn.setBackground(chipFor(pri, dark));
            ui.newTabBtn.setScaleType(ImageView.ScaleType.CENTER);
            ui.newTabBtn.setImageDrawable(VeloIcons.stroke(ui, VeloIcons.PLUS, 20, pri, 2.1f));
            ui.newTabBtn.setBackground(chipFor(pri, dark));
        }
        styleBarButton(ui.ytSearchBtn, VeloIcons.SEARCH, pri, dark);
        // keep the on-screen (possibly mid-fade) colours
        PageTintController tc = pageTint();
        paintBarColors(tc.barColor(), tc.pillColor(), tc.dividerColor(), tc.shownForeground(), tc.shownSecondary());
    }

    /** Reads the page colour (theme-color meta, header, background) and fades the bars to it. */
    void probePageTint(final BrowserTab tab, final WebView view, long delayMs) {
        probePageTint(tab, view, delayMs, false);
    }

    private static final int TAG_TINT_PROBE = 0x7f7e0b19;

    /** {@code acceptNone}: a page that names no colour at all returns the bars to the theme colour. */
    void probePageTint(final BrowserTab tab, final WebView view, long delayMs, final boolean acceptNone) {
        if (ui.isIncognitoMode() || view == null || !VeloConfig.isPageTint(ui)) {
            return;
        }
        Object prev = view.getTag(TAG_TINT_PROBE);
        if (prev instanceof Runnable) {
            view.removeCallbacks((Runnable) prev);
        }
        final Runnable probe = new Runnable() {
            @Override
            public void run() {
                if (view.getTag(TAG_TINT_PROBE) == this) {
                    view.setTag(TAG_TINT_PROBE, null);
                }
                if (tab.webView != view || tab.isNtp() || ui.isFinishing()) {
                    return;
                }
                view.evaluateJavascript(PageTint.PROBE_JS, new ValueCallback<String>() {
                    @Override
                    public void onReceiveValue(String value) {
                        if (tab.webView != view || tab.isNtp()) {
                            return;
                        }
                        int c = PageTint.pick(value);
                        if (c != 0 || acceptNone) {
                            PageTint.remember(UrlClassifier.extractHost(tab.url), c);
                        }
                        if ((c != 0 || acceptNone) && c != tab.pageTint) {
                            tab.pageTint = c;
                            if (tab == ui.activeTab()) {
                                ui.bars.refreshToolbarForActiveTab();
                            }
                        }
                    }
                });
            }
        };
        if (delayMs <= 0) {
            probe.run();
        } else {
            view.setTag(TAG_TINT_PROBE, probe);
            view.postDelayed(probe, delayMs);
        }
    }

    /**
     * Some pages reach 100% but never send onPageFinished (aborted sub-loads, long-polling, SPA quirks):
     * the stop button and pull-to-refresh spinner then stay stuck. Settle the UI if the page stays at 100%.
     */
    void armLoadWatchdog(final BrowserTab tab, final WebView view) {
        if (view == null || tab.loadWatchdogArmed) {
            return;
        }
        tab.loadWatchdogArmed = true;
        view.postDelayed(new Runnable() {
            @Override
            public void run() {
                tab.loadWatchdogArmed = false;
                if (tab.webView != view || !tab.loading || view.getProgress() < 100) {
                    return;
                }
                tab.loading = false;
                if (tab == ui.activeTab()) {
                    if (ui.swipeRefreshLayout != null) {
                        ui.swipeRefreshLayout.setRefreshing(false);
                    }
                    VeloMotion.progressTo(ui.loadProgressBar, 100);
                    ui.bars.refreshToolbarForActiveTab();
                }
            }
        }, PageInject.LOAD_SETTLE_MS);
    }

    /** Rounded accent gradient progress line on a transparent track. */
    private android.graphics.drawable.Drawable buildProgressDrawable(int accent, boolean dark) {
        if (VeloActionLight.enabled(ui)) {
            // Laser beam: white-hot head leading the progress, short flash to both edges at 100 %.
            android.graphics.drawable.LayerDrawable laser = new android.graphics.drawable.LayerDrawable(
                    new android.graphics.drawable.Drawable[]{
                            new android.graphics.drawable.ColorDrawable(Color.TRANSPARENT),
                            new VeloActionLight.LaserProgress(ui, accent, dark)});
            laser.setId(0, android.R.id.background);
            laser.setId(1, android.R.id.progress);
            return laser;
        }
        android.graphics.drawable.GradientDrawable fill = new android.graphics.drawable.GradientDrawable(
                android.graphics.drawable.GradientDrawable.Orientation.LEFT_RIGHT,
                new int[]{(accent & 0x00FFFFFF) | 0x66000000, accent, dark ? 0xFFB79CFF : 0xFF7B5CF0});
        fill.setCornerRadius(ui.dp(2));
        android.graphics.drawable.ClipDrawable clip = new android.graphics.drawable.ClipDrawable(
                fill, Gravity.START, android.graphics.drawable.ClipDrawable.HORIZONTAL);
        android.graphics.drawable.ColorDrawable track = new android.graphics.drawable.ColorDrawable(Color.TRANSPARENT);
        android.graphics.drawable.LayerDrawable ld = new android.graphics.drawable.LayerDrawable(
                new android.graphics.drawable.Drawable[]{track, clip});
        ld.setId(0, android.R.id.background);
        ld.setId(1, android.R.id.progress);
        return ld;
    }

    /** Ring over the capsule border, or the strip (laser) when the capsule is not shown (YouTube app mode). */
    private void applyProgressDrawable() {
        boolean inc = ui.isIncognitoMode();
        if (ui.progressInCapsule) {
            if (ui.pillRing == null) {
                ui.pillRing = new CapsuleBar.Ring(ui, ringColor());
            } else {
                ui.pillRing.setColor(ringColor());
            }
            android.graphics.drawable.LayerDrawable ring = new android.graphics.drawable.LayerDrawable(
                    new android.graphics.drawable.Drawable[]{
                            new android.graphics.drawable.ColorDrawable(Color.TRANSPARENT), ui.pillRing});
            ring.setId(0, android.R.id.background);
            ring.setId(1, android.R.id.progress);
            ui.loadProgressBar.setProgressDrawable(ring);
        } else {
            ui.loadProgressBar.setProgressDrawable(buildProgressDrawable(VeloTheme.accent(ui, inc),
                    VeloTheme.isDark(ui, inc)));
        }
    }

    /** The ring takes the page's colour when it has one (kept vivid by photonTone), else the accent. */
    int ringColor() {
        boolean inc = ui.isIncognitoMode();
        int acc = VeloTheme.accent(ui, inc);
        BrowserTab cur = ui.activeTab();
        if (cur == null || cur.isNtp() || cur.pageTint == 0 || inc) {
            return acc;
        }
        return VeloMotionSpec.photonTone(cur.pageTint, acc, VeloTheme.isDark(ui, inc));
    }

    /** Puts the progress bar over the capsule (or back into the bar column as a strip). */
    void placeProgressBar(boolean inCapsule) {
        BrowserBars.detachFromParent(ui.loadProgressBar);
        ui.progressInCapsule = inCapsule;
        if (inCapsule) {
            ui.loadProgressBar.setClickable(false);
            ui.loadProgressBar.setFocusable(false);
            ui.loadProgressBar.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            ui.capsuleFrame.addView(ui.loadProgressBar, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        }
        applyProgressDrawable();
    }

    void updateSystemBars() {
        boolean inc = ui.isIncognitoMode();
        boolean dark = VeloTheme.isDark(ui, inc);
        boolean bottomBar = VeloConfig.isBottomToolbar(ui);
        Window w = ui.getWindow();
        w.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS);
        android.view.WindowInsetsController sic = ui.activeCustomVideoView == null ? VeloBrowserActivity.insetsController(w) : null;
        if (sic != null) {
            // 1.2.0: undo the player's insets-controller hide (the legacy flags below do not)
            sic.show(android.view.WindowInsets.Type.systemBars());
        }
        int barColor = VeloTheme.toolbarBg(ui, inc);
        int pageBg = VeloTheme.bg(ui, inc);
        if (ui.ytModeApplied) {
            BrowserTab yc = ui.activeTab();
            boolean ytDark = yc != null && yc.ytDark;
            int ytColor = ytDark ? 0xFF0F0F0F : 0xFFFFFFFF;
            if (ui.ytStatusSpacer != null) {
                ui.ytStatusSpacer.setBackgroundColor(ytColor);
            }
            w.setStatusBarColor(ytColor);
            w.setNavigationBarColor(barColor);
            int flags = View.SYSTEM_UI_FLAG_VISIBLE;
            if (!ytDark && Build.VERSION.SDK_INT >= 23) {
                flags |= View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
            }
            if (!dark && Build.VERSION.SDK_INT >= 26) {
                flags |= View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
            }
            w.getDecorView().setSystemUiVisibility(flags);
            return;
        }
        // The status bar (and the navigation bar under a bottom toolbar) take the bar colour, which follows
        // the page colour when "Màu thanh theo trang" is on.
        barColor = pageTint().barColor();
        boolean barDark = pageTint().barDark();
        if (ui.ytStatusSpacer != null) {
            ui.ytStatusSpacer.setBackgroundColor(barColor); // single bottom bar: the spacer under the status bar
        }
        w.setStatusBarColor(barColor);
        w.setNavigationBarColor(bottomBar ? barColor : pageBg);
        // Rebuild the flags from scratch: leaving fullscreen video must also drop the
        // HIDE_NAVIGATION / FULLSCREEN / IMMERSIVE flags, not just toggle the light-bar bits.
        w.getDecorView().setSystemUiVisibility(computeBrowserSystemUiFlags(barDark, bottomBar ? barDark : dark,
                Build.VERSION.SDK_INT));
    }

    /** Status-bar and navigation-bar icon colours chosen separately (each follows the colour behind it). */
    public static int computeBrowserSystemUiFlags(boolean darkStatusBar, boolean darkNavBar, int sdkInt) {
        int flags = View.SYSTEM_UI_FLAG_VISIBLE;
        if (!darkStatusBar && sdkInt >= 23) {
            flags |= View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
        }
        if (!darkNavBar && sdkInt >= 26) {
            flags |= View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
        }
        return flags;
    }

    /** Light status/navigation-bar icons on light themes so system buttons stay visible. */
    public static int computeBrowserSystemUiFlags(boolean darkTheme, int sdkInt) {
        int flags = View.SYSTEM_UI_FLAG_VISIBLE;
        if (!darkTheme) {
            if (sdkInt >= 23) {
                flags |= View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
            }
            if (sdkInt >= 26) {
                flags |= View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
            }
        }
        return flags;
    }
}
