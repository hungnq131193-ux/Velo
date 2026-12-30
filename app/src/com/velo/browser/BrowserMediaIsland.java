package com.velo.browser;

import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.WebView;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

/** The reading / media island and the "Âm thanh Velo" controls on the bars. */
final class BrowserMediaIsland {

    private final VeloBrowserActivity ui;

    BrowserMediaIsland(VeloBrowserActivity ui) {
        this.ui = ui;
    }

    private boolean barsAutoHiddenForIsland = false;
    private LinearLayout dspAutoPill;
    private ImageView dspAutoPillIcon;
    private TextView dspAutoPillLabel;
    private String dspPillDismissedHost = "";

    void dropMediaIslandDeck() {
        if (ui.mediaIslandDeck != null && ui.mediaIslandDeck.getParent() instanceof ViewGroup) {
            ui.mediaIslandDeck.animate().cancel();
            ((ViewGroup) ui.mediaIslandDeck.getParent()).removeView(ui.mediaIslandDeck);
        }
    }

    void dropReadingIslandNow() {
        if (dspAutoPill != null && dspAutoPill.getParent() == ui.rootStack) {
            dspAutoPill.animate().cancel();
            ui.rootStack.removeView(dspAutoPill); // 1.4.1: it lay over the video in the PiP window
        }
        if (ui.rootStack != null) {
            ui.rootStack.removeCallbacks(ui.mediaIslandTick);
        }
        dropMediaIslandDeck();
        if (ui.readingIsland != null && ui.readingIsland.getParent() instanceof ViewGroup) {
            ui.readingIsland.animate().cancel();
            ((ViewGroup) ui.readingIsland.getParent()).removeView(ui.readingIsland);
        }
    }

    private BrowserTab backgroundMediaTab() {
        BrowserTab front = ui.activeTab();
        WebView frontWv = front != null ? front.webView : null;
        WebView sess = VeloMediaService.sessionOwner();
        if (sess != null && sess != frontWv && VeloMediaService.isActiveIn(sess)) {
            for (int i = 0; i < ui.tabs.size(); i++) {
                if (ui.tabs.get(i).webView == sess) {
                    return ui.tabs.get(i);
                }
            }
        }
        for (int i = 0; i < ui.tabs.size(); i++) {
            BrowserTab t = ui.tabs.get(i);
            if (t != front && t.webView != null && VeloVideoBridge.isAudibleMediaPlaying(t.webView)) {
                return t;
            }
        }
        return null;
    }

    private boolean isBackgroundReaderActive() {
        return ui.pageReader != null && ui.pageReader.isActive() && ui.pageReader.tabKey() != ui.activeTab();
    }

    private boolean hasBackgroundMedia() {
        return isBackgroundReaderActive() || backgroundMediaTab() != null;
    }

    void refreshIslandVisibility() {
        setReadingIslandShown(barsAutoHiddenForIsland);
        refreshDspUiControls();
    }

    private final Runnable dimDspAutoPill = new Runnable() {
        @Override
        public void run() {
            if (dspAutoPill != null && dspAutoPill.getParent() == ui.rootStack && dspAutoPill.getAlpha() > 0.85f) {
                dspAutoPill.animate().alpha(0.84f).setDuration(260L).start();
            }
        }
    };

    void openAudioDspStudio() {
        VeloAudioDspSheet.show(ui, ui.isIncognitoMode(), new Runnable() {
            @Override
            public void run() {
                refreshDspUiControls();
                updateReadingIsland();
            }
        });
    }

    private String appliedDspIconKey;

    void styleDspToolbarIcons(int barForeground) {
        boolean inc = ui.isIncognitoMode();
        boolean dark = VeloTheme.isDark(ui, inc);
        boolean dspOn = VeloAudioDsp.isEnabled(ui);
        String key = dspOn + ":" + barForeground + ":" + dark + ":" + inc;
        if (key.equals(appliedDspIconKey)) {
            return;
        }
        appliedDspIconKey = key;
        if (ui.dspBarBtn != null) {
            int ic = dspOn ? 0xFF00E0C8 : VeloTheme.accent(ui, inc);
            int bg = dspOn ? (dark ? 0x387C5CFF : 0x247C5CFF) : VeloTheme.accentSoft(ui, inc);
            ui.dspBarBtn.setImageDrawable(VeloIcons.chipLayer(ui, VeloIcons.EQ, 30, 6, ic, bg));
        }
        if (ui.ytDspBtn != null) {
            ui.ytDspBtn.setImageDrawable(VeloIcons.stroke(ui, VeloIcons.EQ, 20,
                    dspOn ? 0xFF00E0C8 : barForeground));
        }
    }

    void refreshDspUiControls() {
        if (ui.rootStack == null) {
            return;
        }
        BrowserTab cur = ui.activeTab();
        boolean isNtp = cur == null || cur.isNtp();
        boolean dspOn = VeloAudioDsp.isEnabled(ui);
        // 1.2.1: "playing" means sound is going out now: a paused or merely present player does not count
        boolean tabAudible = !isNtp && cur.webView != null
                && (VeloVideoBridge.isAudibleMediaPlaying(cur.webView)
                || VeloMediaService.isPlayingIn(cur.webView));
        WebView frontWv = isNtp || cur == null ? null : cur.webView;
        boolean bgPlaying = false;
        if (VeloMediaService.isAnyPlaying() && VeloMediaService.sessionOwner() != frontWv) {
            bgPlaying = true;
        } else {
            for (int i = 0; i < ui.tabs.size(); i++) {
                BrowserTab t = ui.tabs.get(i);
                if (t != cur && t.webView != null && VeloVideoBridge.isAudibleMediaPlaying(t.webView)) {
                    bgPlaying = true;
                    break;
                }
            }
        }

        styleDspToolbarIcons(ui.barColors.pageTint().shownForeground());
        if (ui.dspBarBtn != null) {
            boolean showToolbar = VeloAudioDsp.shouldShowToolbarDsp(isNtp, tabAudible, bgPlaying)
                    // 1.3.0: one-row bar + video chip: the capsule is too narrow for both (the site name was
                    // squeezed to a few letters); sound stays one tap away (floating pill, menu › Âm thanh)
                    && !(ui.mergedBarLayout && ui.videoChipBtn.getVisibility() == View.VISIBLE);
            int want = showToolbar ? View.VISIBLE : View.GONE;
            if (ui.dspBarBtn.getVisibility() != want) {
                ui.dspBarBtn.setVisibility(want);
            }
        }

        // Auto-detected floating "Chỉnh âm" pill when audible sound plays on the active tab
        String curHost = isNtp ? "" : UrlClassifier.extractHost(cur.url);
        if (!curHost.isEmpty() && !dspPillDismissedHost.isEmpty() && !curHost.equals(dspPillDismissedHost)) {
            // Navigated to a new site: re-arm automatic audio pill discovery
            dspPillDismissedHost = "";
        }
        boolean dismissedHere = !curHost.isEmpty() && curHost.equals(dspPillDismissedHost);
        boolean showPill = VeloAudioDsp.shouldShowFloatingDspPill(
                tabAudible,
                dismissedHere,
                ui.activeCustomVideoView != null,
                ui.pip.isInPipCompat() || ui.pipSessionFromFullscreen,
                ui.imeKeyboardVisible,
                ui.thumbs.overlayCoversPage());

        if (!showPill) {
            ui.rootStack.removeCallbacks(dimDspAutoPill);
            if (dspAutoPill != null && dspAutoPill.getParent() == ui.rootStack) {
                final View pill = dspAutoPill;
                pill.animate().cancel();
                long d = VeloMotion.duration(ui, VeloMotion.PRESS_MS, true);
                if (d <= 0) {
                    ui.rootStack.removeView(pill);
                } else {
                    pill.setClickable(false);
                    VeloMotion.animate(pill, d, VeloMotion.ACCELERATE, false).alpha(0f).scaleX(0.88f).scaleY(0.88f)
                            .withEndAction(new Runnable() {
                                @Override
                                public void run() {
                                    if (pill.getAlpha() == 0f && pill.getParent() == ui.rootStack) {
                                        ui.rootStack.removeView(pill);
                                    }
                                }
                            }).start();
                }
            }
            return;
        }

        if (dspAutoPill == null) {
            dspAutoPill = new LinearLayout(ui);
            dspAutoPill.setTag("velo_dsp_auto_pill");
            dspAutoPill.setOrientation(LinearLayout.HORIZONTAL);
            dspAutoPill.setGravity(Gravity.CENTER_VERTICAL);
            dspAutoPill.setElevation(ui.dp(7));

            LinearLayout tapMain = new LinearLayout(ui);
            tapMain.setOrientation(LinearLayout.HORIZONTAL);
            tapMain.setGravity(Gravity.CENTER_VERTICAL);
            tapMain.setPadding(ui.dp(11), ui.dp(7), ui.dp(8), ui.dp(7));
            tapMain.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    openAudioDspStudio();
                }
            });

            dspAutoPillIcon = new ImageView(ui);
            tapMain.addView(dspAutoPillIcon, new LinearLayout.LayoutParams(ui.dp(16), ui.dp(16)));

            dspAutoPillLabel = new TextView(ui);
            dspAutoPillLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
            dspAutoPillLabel.setTypeface(VeloTheme.medium());
            dspAutoPillLabel.setSingleLine(true);
            dspAutoPillLabel.setPadding(ui.dp(6), 0, 0, 0);
            tapMain.addView(dspAutoPillLabel);
            dspAutoPill.addView(tapMain);

            ImageView closePill = new ImageView(ui);
            closePill.setScaleType(ImageView.ScaleType.CENTER);
            closePill.setContentDescription("Ẩn nút nổi Chỉnh âm");
            closePill.setPadding(ui.dp(4), ui.dp(6), ui.dp(9), ui.dp(6));
            closePill.setImageDrawable(VeloIcons.stroke(ui, VeloIcons.CLOSE, 13, 0xB8FFFFFF));
            closePill.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    BrowserTab t = ui.activeTab();
                    dspPillDismissedHost = t != null ? UrlClassifier.extractHost(t.url) : "";
                    refreshDspUiControls();
                }
            });
            dspAutoPill.addView(closePill, new LinearLayout.LayoutParams(ui.dp(28), ui.dp(32)));
        }

        int pillFg = dspOn ? 0xFF00E0C8 : 0xFFF2F4FA;
        dspAutoPillIcon.setImageDrawable(VeloIcons.stroke(ui, VeloIcons.EQ, 16, pillFg));
        dspAutoPillLabel.setText(dspOn ? ("Chỉnh âm \u2022 " + VeloAudioDsp.shortBadgeLabel(ui)) : "Chỉnh âm");
        dspAutoPillLabel.setTextColor(pillFg);
        dspAutoPill.setBackground(VeloTheme.panel(ui,
                dspOn ? 0xEB15182B : 0xE6181B24,
                20f, 1, dspOn ? 0x9900D4C8 : 0x427C5CFF));

        int clearBottom = activeBottomUiClearancePx();
        boolean islandAtBottom = ui.readingIsland != null && ui.readingIsland.getParent() == ui.rootStack
                && ui.readingIsland.getAlpha() > 0.2f
                && (barsAutoHiddenForIsland ? ui.barsHider().bottomHidden() : VeloConfig.isBottomToolbar(ui));
        FrameLayout.LayoutParams plp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM | Gravity.END);
        plp.rightMargin = ui.dp(12);
        plp.bottomMargin = clearBottom + ui.dp(islandAtBottom ? 50 : 12);

        boolean alreadyVisible = dspAutoPill.getParent() == ui.rootStack && dspAutoPill.getAlpha() > 0.5f;
        dspAutoPill.setClickable(true);
        if (dspAutoPill.getParent() != ui.rootStack) {
            BrowserBars.detachFromParent(dspAutoPill);
            int idx = ui.rootStack.indexOfChild(ui.mainBarsColumn) + 1;
            ui.rootStack.addView(dspAutoPill, Math.max(0, idx), plp);
        } else {
            dspAutoPill.setLayoutParams(plp);
        }
        if (!alreadyVisible) {
            dspAutoPill.animate().cancel();
            long d = VeloMotion.duration(ui, VeloMotion.SMALL_MS, false);
            if (d <= 0) {
                dspAutoPill.setAlpha(1f);
                dspAutoPill.setScaleX(1f);
                dspAutoPill.setScaleY(1f);
            } else {
                dspAutoPill.setAlpha(0f);
                dspAutoPill.setScaleX(0.82f);
                dspAutoPill.setScaleY(0.82f);
                VeloMotion.animate(dspAutoPill, d, VeloMotion.EMPHASIZED, false)
                        .alpha(1f).scaleX(1f).scaleY(1f).start();
            }
            ui.rootStack.removeCallbacks(dimDspAutoPill);
            ui.rootStack.postDelayed(dimDspAutoPill, 5500L);
        }
    }

    int activeBottomUiClearancePx() {
        int clearBottom = 0;
        if (!ui.barsHider().bottomHidden() && ui.bottomNavToolbar != null
                && ui.bottomNavToolbar.getParent() != null && ui.bottomNavToolbar.getVisibility() == View.VISIBLE) {
            clearBottom = ui.bottomNavToolbar.getHeight() > 0 ? ui.bottomNavToolbar.getHeight() : ui.dp(54);
        } else if (ui.bottomNavToolbar != null && ui.bottomNavToolbar.getVisibility() == View.VISIBLE) {
            clearBottom = ui.bottomNavToolbar.getPaddingBottom();
        }
        if (ui.viewportContainer != null) {
            clearBottom = Math.max(clearBottom, ui.viewportContainer.getPaddingBottom());
        }
        return clearBottom;
    }

    /** Shown while the bars are hidden ("● host · 2/3") or while another tab plays video/speech (1.2.1 F2). */
    void setReadingIslandShown(boolean shown) {
        barsAutoHiddenForIsland = shown;
        if (ui.rootStack == null) {
            return;
        }
        boolean bgMedia = CapsuleBar.shouldShowMediaIsland(hasBackgroundMedia(),
                ui.activeCustomVideoView != null, ui.pip.isInPipCompat() || ui.pipSessionFromFullscreen,
                ui.imeKeyboardVisible, ui.thumbs.overlayCoversPage());
        boolean covered = ui.activeCustomVideoView != null || ui.pip.isInPipCompat()
                || ui.imeKeyboardVisible || ui.thumbs.overlayCoversPage();
        boolean fully = shown && VeloConfig.isHideBarsFully(ui);
        // the only way back to the bars: a tab grid or a page still being uncovered lies over it, never removes it
        showBarsHandle(fully && ui.activeCustomVideoView == null && !ui.pip.isInPipCompat() && !ui.imeKeyboardVisible);
        if (fully) {
            shown = false; // 1.3.8 "Ẩn hẳn": the page keeps the whole screen, no pill either
        }
        if (bgMedia) {
            shown = true;
        }
        if (shown && covered) {
            shown = false; // 1.2.0: the "host · 2/3" pill floated over fullscreen video and the PiP window
        }
        if (!shown) {
            ui.rootStack.removeCallbacks(ui.mediaIslandTick);
            dropMediaIslandDeck();
            if (ui.readingIsland != null && ui.readingIsland.getParent() != null) {
                final CapsuleBar.Island isl = ui.readingIsland;
                isl.animate().cancel();
                long d = VeloMotion.duration(ui, VeloMotion.PRESS_MS, true);
                if (d <= 0) {
                    ui.rootStack.removeView(isl);
                } else {
                    isl.setClickable(false);
                    VeloMotion.animate(isl, d, VeloMotion.ACCELERATE, false).alpha(0f).scaleX(0.85f).scaleY(0.85f)
                            .withEndAction(new Runnable() {
                                @Override
                                public void run() {
                                    if (isl.getAlpha() == 0f) {
                                        ui.rootStack.removeView(isl);
                                    }
                                }
                            }).start();
                }
            }
            return;
        }
        if (ui.readingIsland == null) {
            ui.readingIsland = new CapsuleBar.Island(ui);
            ui.readingIsland.setTag("velo_reading_island");
            ui.readingIsland.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    if (ui.readingIsland != null && ui.readingIsland.isMediaMode()) {
                        toggleMediaIslandDeck();
                    } else {
                        ui.showBars(true);
                    }
                }
            });
            ui.readingIsland.dismissListener = new CapsuleBar.Island.DismissListener() {
                @Override
                public void onSwipeDismiss() {
                    stopBackgroundIslandMedia();
                }
            };
        }
        boolean bottom = barsAutoHiddenForIsland ? ui.barsHider().bottomHidden() : VeloConfig.isBottomToolbar(ui);
        View edgeBar = bottom ? ui.bottomNavToolbar : (ui.ytStatusSpacer != null && ui.ytStatusSpacer.getParent() == ui.mainBarsColumn
                ? ui.ytStatusSpacer : ui.topToolbar);
        int clearBar = 0;
        if (!barsAutoHiddenForIsland && edgeBar != null && edgeBar.getVisibility() == View.VISIBLE) {
            clearBar = edgeBar.getHeight() > 0 ? edgeBar.getHeight() : ui.dp(54);
        }
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER_HORIZONTAL | (bottom ? Gravity.BOTTOM : Gravity.TOP));
        if (bottom) {
            lp.bottomMargin = (barsAutoHiddenForIsland && edgeBar != null ? edgeBar.getPaddingBottom() : clearBar) + ui.dp(6);
        } else {
            lp.topMargin = (barsAutoHiddenForIsland && edgeBar != null ? edgeBar.getPaddingTop() : clearBar) + ui.dp(6);
        }
        boolean alreadyShown = ui.readingIsland.getParent() == ui.rootStack && ui.readingIsland.getAlpha() > 0.9f;
        ui.readingIsland.setClickable(true);
        if (ui.readingIsland.getParent() != ui.rootStack) {
            if (ui.readingIsland.getParent() instanceof ViewGroup) {
                ((ViewGroup) ui.readingIsland.getParent()).removeView(ui.readingIsland);
            }
            // above the page, under the full-screen layers (video, switcher, address editor)
            int idx = ui.rootStack.indexOfChild(ui.mainBarsColumn) + 1;
            ui.rootStack.addView(ui.readingIsland, Math.max(0, idx), lp);
        } else {
            ui.readingIsland.setLayoutParams(lp);
        }
        updateReadingIsland();
        if (!alreadyShown) {
            ui.readingIsland.animate().cancel();
            long d = VeloMotion.duration(ui, VeloMotion.SMALL_MS, false);
            if (d <= 0) {
                ui.readingIsland.setAlpha(1f);
                ui.readingIsland.setScaleX(1f);
                ui.readingIsland.setScaleY(1f);
            } else {
                ui.readingIsland.setAlpha(0f);
                ui.readingIsland.setScaleX(0.7f);
                ui.readingIsland.setScaleY(0.7f);
                // 1.2.5: comes up while the bars slide away; a short head start for the bars keeps the two apart
                VeloMotion.animate(ui.readingIsland, d, VeloMotion.EMPHASIZED, false)
                        .setStartDelay(barsAutoHiddenForIsland ? d / 3 : 0L)
                        .alpha(1f).scaleX(1f).scaleY(1f).start();
            }
        }
    }

    private BarsHandle barsHandle;

    /** 1.3.8 "Ẩn hẳn": the small handle at the screen edge that brings the bars back. */
    private void showBarsHandle(boolean show) {
        if (!show) {
            if (barsHandle != null) {
                ui.rootStack.removeView(barsHandle);
            }
            return;
        }
        if (barsHandle == null) {
            barsHandle = new BarsHandle(ui, new Runnable() {
                @Override
                public void run() {
                    ui.barsHider().callUp();
                }
            });
        }
        barsHandle.style(VeloTheme.isDark(ui, ui.isIncognitoMode()), VeloConfig.isLeftHanded(ui));
        if (barsHandle.getParent() == null) {
            // above the page, under the full-screen layers, like the island
            ui.rootStack.addView(barsHandle, ui.rootStack.indexOfChild(ui.mainBarsColumn) + 1, barsHandle.place());
            barsHandle.comeIn();
        }
    }

    void updateReadingIsland() {
        if (ui.readingIsland == null || ui.readingIsland.getParent() == null) {
            return;
        }
        boolean inc = ui.isIncognitoMode();
        boolean dark = VeloTheme.isDark(ui, inc);
        ui.readingIsland.setColors(dark ? 0xF0ECEEF3 : 0xF0171A22, dark ? 0xFF15171D : 0xFFF4F5F8);
        if (isBackgroundReaderActive()) {
            boolean playing = ui.pageReader.isPlaying();
            int accent = VeloTheme.accent(ui, inc);
            ui.readingIsland.setMediaContent(playing, ui.pageReader.elapsedSeconds(), accent, ui.pageReader.progressFraction());
            bindMediaIslandDeckIfOpen("\u0110\u1ecdc to \u00b7 " + UrlClassifier.formatDisplayHost(ui.pageReader.pageUrl()),
                    playing, ui.pageReader.currentRateLabel());
            if (playing) {
                scheduleMediaIslandTick();
            } else {
                ui.rootStack.removeCallbacks(ui.mediaIslandTick);
            }
            return;
        }
        BrowserTab bgTab = backgroundMediaTab();
        if (bgTab != null) {
            VeloMediaService.Info info = VeloMediaService.currentInfo();
            boolean playing = info != null ? info.playing : VeloVideoBridge.isAudibleVideoPlaying(bgTab.webView);
            int sec = VeloMediaService.estimatedPositionSeconds();
            int accent = VeloTheme.accent(ui, inc);
            ui.readingIsland.setMediaContent(playing, sec, accent, VeloMediaService.estimatedProgress());
            String title = info != null && !TextUtils.isEmpty(info.title)
                    ? info.title : UrlClassifier.formatDisplayHost(bgTab.url);
            float rate = info != null && info.rate > 0f ? info.rate : 1f;
            bindMediaIslandDeckIfOpen(title, playing, VeloMediaFx.RATE_LABELS[VeloMediaFx.rateIndex(rate)]);
            if (playing) {
                scheduleMediaIslandTick();
            } else {
                ui.rootStack.removeCallbacks(ui.mediaIslandTick);
            }
            return;
        }
        ui.rootStack.removeCallbacks(ui.mediaIslandTick);
        dropMediaIslandDeck();
        BrowserTab cur = ui.activeTab();
        String host = cur == null || cur.isNtp() ? "Tab m\u1edbi" : UrlClassifier.formatDisplayHost(cur.url);
        int dot = cur != null && cur.pageTint != 0 && !inc
                ? VeloMotionSpec.photonTone(cur.pageTint, VeloTheme.accent(ui, inc), dark)
                : VeloMotionSpec.badgeColor(UrlClassifier.extractHost(cur != null ? cur.url : ""));
        ui.readingIsland.setContent(host, ui.activeTabIndex, ui.tabs.size(), dot);
        ui.readingIsland.setProgress(cur == null || cur.isNtp() ? -1f : VeloMotionSpec.readFraction(cur.readPermille));
    }

    private void scheduleMediaIslandTick() {
        if (ui.rootStack != null && ui.activityResumed) {
            ui.rootStack.removeCallbacks(ui.mediaIslandTick);
            ui.rootStack.postDelayed(ui.mediaIslandTick, 1000L);
        }
    }

    private void bindMediaIslandDeckIfOpen(String title, boolean playing, String speedLabel) {
        if (ui.mediaIslandDeck != null && ui.mediaIslandDeck.getParent() == ui.rootStack) {
            ui.mediaIslandDeck.bind(title, playing, speedLabel, ui.isIncognitoMode());
        }
    }

    private void toggleMediaIslandDeck() {
        if (ui.rootStack == null || ui.readingIsland == null || !ui.readingIsland.isMediaMode()) {
            return;
        }
        if (ui.mediaIslandDeck != null && ui.mediaIslandDeck.getParent() == ui.rootStack && ui.mediaIslandDeck.getVisibility() == View.VISIBLE) {
            final View deck = ui.mediaIslandDeck;
            VeloMotion.hide(deck, VeloMotion.SMALL_MS, 0.92f, 0f, new Runnable() {
                @Override
                public void run() {
                    if (deck.getParent() == ui.rootStack) {
                        ui.rootStack.removeView(deck);
                    }
                }
            });
            return;
        }
        if (ui.mediaIslandDeck == null) {
            ui.mediaIslandDeck = new CapsuleBar.MediaDeck(ui, ui.isIncognitoMode(), new CapsuleBar.MediaDeck.Listener() {
                @Override
                public void onJumpToTab() {
                    dropMediaIslandDeck();
                    if (isBackgroundReaderActive()) {
                        int idx = ui.tabs.indexOf(ui.pageReader.tabKey());
                        if (idx >= 0) {
                            ui.switchToTab(idx);
                        }
                        return;
                    }
                    BrowserTab bg = backgroundMediaTab();
                    if (bg != null) {
                        int idx = ui.tabs.indexOf(bg);
                        if (idx >= 0) {
                            ui.switchToTab(idx);
                        }
                    }
                }

                @Override
                public void onStep(int dir) {
                    if (isBackgroundReaderActive()) {
                        ui.pageReader.stepParagraph(dir);
                    } else {
                        VeloMediaService.islandCommand(dir < 0 ? "rw" : "ff", 0f);
                    }
                    updateReadingIsland();
                }

                @Override
                public void onTogglePlay() {
                    if (isBackgroundReaderActive()) {
                        ui.pageReader.togglePause();
                    } else {
                        VeloMediaService.Info info = VeloMediaService.currentInfo();
                        BrowserTab bg = backgroundMediaTab();
                        boolean playing = info != null ? info.playing
                                : (bg != null && VeloVideoBridge.isAudibleVideoPlaying(bg.webView));
                        VeloMediaService.islandCommand(playing ? "pause" : "play", 0f);
                    }
                    updateReadingIsland();
                }

                @Override
                public void onCycleSpeed() {
                    if (isBackgroundReaderActive()) {
                        ui.pageReader.cycleRate();
                    } else {
                        VeloMediaService.Info info = VeloMediaService.currentInfo();
                        float curR = info != null && info.rate > 0f ? info.rate : 1f;
                        int next = (VeloMediaFx.rateIndex(curR) + 1) % VeloMediaFx.RATES.length;
                        VeloMediaService.islandCommand("rate", VeloMediaFx.RATES[next]);
                    }
                    updateReadingIsland();
                }

                @Override
                public void onOpenDsp() {
                    dropMediaIslandDeck();
                    openAudioDspStudio();
                }

                @Override
                public void onStopMedia() {
                    stopBackgroundIslandMedia();
                }
            });
        }
        boolean bottom = ((FrameLayout.LayoutParams) ui.readingIsland.getLayoutParams()).gravity != (Gravity.CENTER_HORIZONTAL | Gravity.TOP);
        FrameLayout.LayoutParams dlp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER_HORIZONTAL | (bottom ? Gravity.BOTTOM : Gravity.TOP));
        FrameLayout.LayoutParams ilp = (FrameLayout.LayoutParams) ui.readingIsland.getLayoutParams();
        if (bottom) {
            dlp.bottomMargin = ilp.bottomMargin + ui.dp(38);
        } else {
            dlp.topMargin = ilp.topMargin + ui.dp(38);
        }
        if (ui.mediaIslandDeck.getParent() instanceof ViewGroup) {
            ((ViewGroup) ui.mediaIslandDeck.getParent()).removeView(ui.mediaIslandDeck);
        }
        int idx = ui.rootStack.indexOfChild(ui.readingIsland) + 1;
        ui.rootStack.addView(ui.mediaIslandDeck, Math.max(0, idx), dlp);
        updateReadingIsland();
        VeloMotion.show(ui.mediaIslandDeck, VeloMotion.SMALL_MS, 0.92f, bottom ? 6f : -6f, null);
    }

    private void stopBackgroundIslandMedia() {
        dropMediaIslandDeck();
        if (isBackgroundReaderActive()) {
            ui.pageReader.stop();
            refreshIslandVisibility();
            return;
        }
        BrowserTab bg = backgroundMediaTab();
        if (bg != null && bg.webView != null) {
            bg.webView.evaluateJavascript("if(window.__veloUserPaused)window.__veloUserPaused();"
                    + "if(window.__veloMediaCmd)window.__veloMediaCmd('pause',0);"
                    + FullscreenVideoLayer.commandJs("pause", 0), null);
            VeloMediaService.clearFor(bg.webView);
            VeloVideoBridge.TabMediaState st = VeloVideoBridge.stateFor(bg.webView);
            if (st != null) {
                VeloVideoBridge.setPlaying(bg.webView, st, false);
            }
        } else {
            VeloMediaService.islandCommand("dismiss", 0f);
        }
        refreshIslandVisibility();
    }
}
