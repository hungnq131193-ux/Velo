package com.velo.browser;

import android.app.Activity;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.DashPathEffect;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Shader;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;
import java.util.Arrays;
import java.util.Locale;

/**
 * Native Velo 10-band XDPER DSP Audio Studio bottom sheet:
 * <ul>
 *   <li>Master DSP toggle + live status summary (Preset, Bass average dB, 3D Surround %, Speaker profile)</li>
 *   <li>Tab 1 (Hiệu chỉnh & EQ): 9 Preset grid, zero-allocation 120fps Cubic-Bezier response curve + 10 touch vertical faders, and 5 Bass Engine toggles (including Woofer linkage)</li>
 *   <li>Tab 2 (Không gian 3D & Hồ sơ): 3D Surround switch + Wide/Cinema/Close modes + 0..100% intensity, 4 Spatial Detail toggles, K90PM/K100PM/Auto device profile selector, Pre-gain & Punch envelope sliders, and Reset.</li>
 * </ul>
 */
public final class VeloAudioDspSheet {

    private static final int COL_VIOLET = 0xFF7C5CFF;
    private static final int COL_TEAL = 0xFF00D4C8;
    private static final int COL_AMBER = 0xFFFFB86B;
    private static final int COL_RED = 0xFFFF6B81;

    // Pre-built [-15.0 .. +15.0] labels in 0.5 dB steps (61 entries) for zero-allocation onDraw
    private static final String[] DB_STEP_LABELS = new String[61];
    static {
        for (int i = 0; i <= 60; i++) {
            float v = (i - 30) * 0.5f;
            if (Math.abs(v) < 0.01f) {
                DB_STEP_LABELS[i] = "0";
            } else if (Math.abs(v - Math.round(v)) < 0.01f) {
                int iv = Math.round(v);
                DB_STEP_LABELS[i] = (iv > 0 ? "+" : "") + iv;
            } else {
                DB_STEP_LABELS[i] = String.format(Locale.ROOT, "%+.1f", v);
            }
        }
    }

    private VeloAudioDspSheet() {
    }

    public static void show(final Activity act, final boolean incognito, final Runnable onChanged) {
        if (act == null || act.isFinishing()) {
            return;
        }
        final boolean dark = VeloTheme.isDark(act, incognito);
        final String detectedProfile = VeloAudioDsp.getDetectedProfile();
        final VeloAudioDsp.State[] stateRef = {VeloAudioDsp.getState(act)};

        final VeloSheet sheet = new VeloSheet(act, incognito);
        if (onChanged != null) {
            sheet.setOnDismiss(new VeloSheet.OnDismiss() {
                @Override
                public void onDismissed() {
                    onChanged.run();
                }
            });
        }

        LinearLayout root = sheet.body();

        // Top Studio Header Row: Icon + Title/Status + Master Toggle
        LinearLayout hdr = new LinearLayout(act);
        hdr.setOrientation(LinearLayout.HORIZONTAL);
        hdr.setGravity(Gravity.CENTER_VERTICAL);
        hdr.setPadding(dp(act, 12), dp(act, 10), dp(act, 12), dp(act, 10));
        hdr.setBackground(VeloTheme.rounded(act,
                dark ? 0xFF131726 : VeloTheme.surface(act, incognito),
                16f, 1, dark ? 0x337C5CFF : VeloTheme.divider(act, incognito)));

        final ImageView hdrIcon = new ImageView(act);
        hdrIcon.setScaleType(ImageView.ScaleType.CENTER);
        LinearLayout.LayoutParams icLp = new LinearLayout.LayoutParams(dp(act, 40), dp(act, 40));
        icLp.rightMargin = dp(act, 12);
        hdr.addView(hdrIcon, icLp);

        LinearLayout hdrTextCol = new LinearLayout(act);
        hdrTextCol.setOrientation(LinearLayout.VERTICAL);
        TextView hdrTitle = VeloTheme.text(act, "Chỉnh âm XDPER DSP", 16f,
                VeloTheme.textPrimary(act, incognito), true);
        final TextView hdrSub = VeloTheme.text(act, "", 12f,
                VeloTheme.textSecondary(act, incognito), false);
        hdrSub.setPadding(0, dp(act, 2), 0, 0);
        hdrTextCol.addView(hdrTitle);
        hdrTextCol.addView(hdrSub);
        hdr.addView(hdrTextCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        final LinearLayout masterSwitchSlot = new LinearLayout(act);
        masterSwitchSlot.setGravity(Gravity.CENTER);
        hdr.addView(masterSwitchSlot, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(hdr);

        // 2-Tab Segmented Bar: [ Hiệu chỉnh & EQ ] | [ Không gian 3D & Hồ sơ ]
        LinearLayout tabBar = new LinearLayout(act);
        tabBar.setOrientation(LinearLayout.HORIZONTAL);
        tabBar.setPadding(dp(act, 3), dp(act, 3), dp(act, 3), dp(act, 3));
        tabBar.setBackground(VeloTheme.rounded(act, VeloTheme.surface(act, incognito),
                13f, 1, VeloTheme.divider(act, incognito)));
        LinearLayout.LayoutParams tblp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tblp.topMargin = dp(act, 10);
        tblp.bottomMargin = dp(act, 8);

        final TextView tabEq = makeTabBtn(act, "Hiệu chỉnh & EQ");
        final TextView tabSpace = makeTabBtn(act, "Không gian 3D & Hồ sơ");
        tabBar.addView(tabEq, new LinearLayout.LayoutParams(0, dp(act, 34), 1f));
        tabBar.addView(tabSpace, new LinearLayout.LayoutParams(0, dp(act, 34), 1f));
        root.addView(tabBar, tblp);

        // Scrollable Pages Container (works smoothly in both portrait & fullscreen landscape)
        ScrollView scroll = new ScrollView(act);
        scroll.setVerticalScrollBarEnabled(false);
        LinearLayout pagesWrap = new LinearLayout(act);
        pagesWrap.setOrientation(LinearLayout.VERTICAL);

        final LinearLayout pageEq = new LinearLayout(act);
        pageEq.setOrientation(LinearLayout.VERTICAL);
        final LinearLayout pageSpace = new LinearLayout(act);
        pageSpace.setOrientation(LinearLayout.VERTICAL);
        pageSpace.setVisibility(View.GONE);

        pagesWrap.addView(pageEq);
        pagesWrap.addView(pageSpace);
        scroll.addView(pagesWrap);

        int screenH = act.getResources().getDisplayMetrics().heightPixels;
        int screenW = act.getResources().getDisplayMetrics().widthPixels;
        boolean isLandscape = screenW > screenH;
        int maxScrollH = Math.round(screenH * (isLandscape ? 0.56f : 0.62f));
        root.addView(scroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, maxScrollH));

        // -------------------- Page 1: 9 Presets + 10-Band Curve/Sliders + 5 Bass Engine Toggles --------------------
        LinearLayout presetHdr = new LinearLayout(act);
        presetHdr.setOrientation(LinearLayout.HORIZONTAL);
        presetHdr.setGravity(Gravity.CENTER_VERTICAL);
        presetHdr.setPadding(dp(act, 2), dp(act, 4), dp(act, 2), dp(act, 6));
        presetHdr.addView(VeloTheme.text(act, "Bộ cân bằng (9 chế độ)", 13f,
                VeloTheme.textPrimary(act, incognito), true),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView flatBtn = VeloTheme.text(act, "Về 0 dB", 11.5f, COL_TEAL, true);
        flatBtn.setPadding(dp(act, 10), dp(act, 4), dp(act, 10), dp(act, 4));
        flatBtn.setBackground(VeloTheme.rounded(act, dark ? 0x2200D4C8 : 0x1600A89E, 10f, 1, 0x4400D4C8));
        presetHdr.addView(flatBtn);
        pageEq.addView(presetHdr);

        final TextView[] presetChips = new TextView[VeloAudioDsp.PRESET_IDS.length];
        for (int rowIdx = 0; rowIdx < 3; rowIdx++) {
            LinearLayout pRow = new LinearLayout(act);
            pRow.setOrientation(LinearLayout.HORIZONTAL);
            LinearLayout.LayoutParams prlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            prlp.bottomMargin = dp(act, 6);
            for (int colIdx = 0; colIdx < 3; colIdx++) {
                final int idx = rowIdx * 3 + colIdx;
                TextView chip = VeloTheme.text(act, VeloAudioDsp.PRESET_NAMES[idx], 12.5f,
                        VeloTheme.textPrimary(act, incognito), true);
                chip.setGravity(Gravity.CENTER);
                chip.setSingleLine(true);
                chip.setPadding(dp(act, 6), dp(act, 9), dp(act, 6), dp(act, 9));
                LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                if (colIdx < 2) clp.rightMargin = dp(act, 6);
                pRow.addView(chip, clp);
                presetChips[idx] = chip;
            }
            pageEq.addView(pRow, prlp);
        }

        final EqStudioView eqView = new EqStudioView(act, dark);
        LinearLayout.LayoutParams eqlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(act, 208));
        eqlp.topMargin = dp(act, 4);
        eqlp.bottomMargin = dp(act, 8);
        pageEq.addView(eqView, eqlp);

        pageEq.addView(sectionHeading(act, incognito, "Engine âm trầm"));
        final SwitchItem swBassEnh = new SwitchItem(act, incognito,
                "Tăng âm trầm", "Đậm và dứt khoát, không ì ạch (+4 dB dải trầm)");
        final SwitchItem swDynBass = new SwitchItem(act, incognito,
                "Âm trầm ảo (MBC)", "Nén âm trầm động < 120 Hz + đẩy 4 dải, nghe rõ cả khi mở nhỏ");
        final SwitchItem swAdapt = new SwitchItem(act, incognito,
                "Thích ứng âm lượng", "Tự bù bass khi âm lượng nhỏ, tự thu gọn khi mở lớn chống ù");
        final SwitchItem swSub = new SwitchItem(act, incognito,
                "Xung kích siêu trầm", "Hạ sâu 20-45 Hz chuẩn rạp phim, hợp xem phim & nhạc điện tử");
        final SwitchItem swWoofer = new SwitchItem(act, incognito,
                "Chế độ loa sub (Max)", "Đường cong V cực đại + liên động âm trầm ảo & siêu trầm");
        pageEq.addView(swBassEnh.row);
        pageEq.addView(swDynBass.row);
        pageEq.addView(swAdapt.row);
        pageEq.addView(swSub.row);
        pageEq.addView(swWoofer.row);

        // -------------------- Page 2: 3D Surround + Spatial Detail + Device Profile + Preamp/Punch --------------------
        pageSpace.addView(sectionHeading(act, incognito, "Hiệu ứng vòm 3D"));
        final SwitchItem swSurround = new SwitchItem(act, incognito,
                "Công tắc vòm 3D tổng", "Mở rộng âm trường và không gian khi xem video / nghe nhạc");
        pageSpace.addView(swSurround.row);

        LinearLayout surModeRow = new LinearLayout(act);
        surModeRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams smrlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        smrlp.topMargin = dp(act, 6);
        smrlp.bottomMargin = dp(act, 6);
        final TextView[] surModeChips = new TextView[3];
        String[] surFullLabels = {"Rộng \u2022 Nhạc", "Phim \u2022 Điện ảnh", "Gần \u2022 Giọng hát"};
        for (int i = 0; i < 3; i++) {
            TextView c = VeloTheme.text(act, surFullLabels[i], 12f,
                    VeloTheme.textPrimary(act, incognito), true);
            c.setGravity(Gravity.CENTER);
            c.setPadding(dp(act, 6), dp(act, 8), dp(act, 6), dp(act, 8));
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            if (i < 2) clp.rightMargin = dp(act, 6);
            surModeRow.addView(c, clp);
            surModeChips[i] = c;
        }
        pageSpace.addView(surModeRow, smrlp);

        final SliderItem slSurround = new SliderItem(act, incognito, "Cường độ vòm", 20);
        pageSpace.addView(slSurround.row);

        pageSpace.addView(sectionHeading(act, incognito, "Chi tiết không gian & giọng hát"));
        final SwitchItem swAir = new SwitchItem(act, incognito,
                "Không khí tần cao", "Nâng harmonic 8-16 kHz giúp âm thanh thoáng đãng");
        final SwitchItem swVocalCla = new SwitchItem(act, incognito,
                "Rõ giọng hát & lời thoại", "Làm sáng dải 500 Hz - 2 kHz, hội thoại video rõ nét");
        final SwitchItem swWide = new SwitchItem(act, incognito,
                "Âm trường rộng", "Tách bạch nhạc cụ hai bên stereo");
        final SwitchItem swLoud = new SwitchItem(act, incognito,
                "Bù độ lớn ban đêm", " Cân bằng Fletcher-Munson: bù chi tiết trầm-cao khi nghe khuya");
        pageSpace.addView(swAir.row);
        pageSpace.addView(swVocalCla.row);
        pageSpace.addView(swWide.row);
        pageSpace.addView(swLoud.row);

        pageSpace.addView(sectionHeading(act, incognito, "Hồ sơ loa & tinh chỉnh Engine"));
        LinearLayout profRow = new LinearLayout(act);
        profRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams prfLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        prfLp.topMargin = dp(act, 4);
        prfLp.bottomMargin = dp(act, 6);
        final String[] profIds = {VeloAudioDsp.PROFILE_AUTO, VeloAudioDsp.PROFILE_K90PM, VeloAudioDsp.PROFILE_K100PM};
        String[] profLabels = {"Tự động", "K90 ProMax", "K100 ProMax"};
        final TextView[] profChips = new TextView[3];
        for (int i = 0; i < 3; i++) {
            TextView c = VeloTheme.text(act, profLabels[i], 12f,
                    VeloTheme.textPrimary(act, incognito), true);
            c.setGravity(Gravity.CENTER);
            c.setPadding(dp(act, 6), dp(act, 8), dp(act, 6), dp(act, 8));
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            if (i < 2) clp.rightMargin = dp(act, 6);
            profRow.addView(c, clp);
            profChips[i] = c;
        }
        pageSpace.addView(profRow, prfLp);

        final SliderItem slPreamp = new SliderItem(act, incognito, "Pre-gain (-6 ~ +6 dB)", 24);
        final SliderItem slPunch = new SliderItem(act, incognito, "Tốc độ xung kích trầm", 20);
        pageSpace.addView(slPreamp.row);
        pageSpace.addView(slPunch.row);

        TextView resetBtn = VeloTheme.text(act, "Khôi phục mặc định XDPER", 13f, COL_RED, true);
        resetBtn.setGravity(Gravity.CENTER);
        resetBtn.setPadding(dp(act, 12), dp(act, 11), dp(act, 12), dp(act, 11));
        resetBtn.setBackground(VeloTheme.rounded(act, dark ? 0x22FF6B81 : 0x14FF4D6A, 12f, 1, 0x44FF6B81));
        LinearLayout.LayoutParams rblp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rblp.topMargin = dp(act, 12);
        rblp.bottomMargin = dp(act, 4);
        pageSpace.addView(resetBtn, rblp);

        // -------------------- State Sync & Interactive Bindings --------------------
        final int[] activeTab = {0};
        final boolean[] syncingUi = {false};

        final Runnable refreshUi = new Runnable() {
            @Override
            public void run() {
                syncingUi[0] = true;
                VeloAudioDsp.State st = stateRef[0];
                String resolvedProf = VeloAudioDsp.resolveProfile(st, detectedProfile);
                float[] base = VeloAudioDsp.baseCurve(st, detectedProfile);
                float[] finalG = VeloAudioDsp.calcFinalGains(st, detectedProfile, 0f);
                float bassAvg = VeloAudioDsp.averageBassDb(finalG);

                hdrIcon.setImageDrawable(VeloIcons.stroke(act, VeloIcons.EQ, 20,
                        st.enabled ? 0xFFFFFFFF : VeloTheme.textSecondary(act, incognito)));
                hdrIcon.setBackground(VeloTheme.rounded(act,
                        st.enabled ? COL_VIOLET : VeloTheme.surface(act, incognito),
                        12f, st.enabled ? 0 : 1, VeloTheme.divider(act, incognito)));

                if (st.enabled) {
                    hdrSub.setText(String.format(Locale.ROOT,
                            "Đang chạy \u2022 %s \u2022 Trầm %+.1f dB \u2022 %s",
                            VeloAudioDsp.presetName(st.preset), bassAvg,
                            resolvedProf.toUpperCase(Locale.ROOT)));
                    hdrSub.setTextColor(COL_TEAL);
                } else {
                    hdrSub.setText("Đang tắt \u2022 Bật để áp dụng khi xem video & nghe nhạc");
                    hdrSub.setTextColor(VeloTheme.textSecondary(act, incognito));
                }

                masterSwitchSlot.removeAllViews();
                masterSwitchSlot.addView(VeloTheme.toggle(act, st.enabled, COL_TEAL,
                        dark ? 0xFF3A3D45 : 0xFFD5D8E0));

                styleTabBtn(act, incognito, dark, tabEq, activeTab[0] == 0);
                styleTabBtn(act, incognito, dark, tabSpace, activeTab[0] == 1);
                pageEq.setVisibility(activeTab[0] == 0 ? View.VISIBLE : View.GONE);
                pageSpace.setVisibility(activeTab[0] == 1 ? View.VISIBLE : View.GONE);

                for (int i = 0; i < presetChips.length; i++) {
                    boolean sel = VeloAudioDsp.PRESET_IDS[i].equals(st.preset);
                    styleChip(act, incognito, dark, presetChips[i], sel);
                }

                eqView.setCurves(base, finalG, st.enabled);

                swBassEnh.setChecked(act, incognito, dark, st.bassEnh);
                swDynBass.setChecked(act, incognito, dark, st.dynBass);
                swAdapt.setChecked(act, incognito, dark, st.adaptBass);
                swSub.setChecked(act, incognito, dark, st.subImpact);
                swWoofer.setChecked(act, incognito, dark, st.woofer);

                swSurround.setChecked(act, incognito, dark, st.surroundOn);
                for (int i = 0; i < 3; i++) {
                    styleChip(act, incognito, dark, surModeChips[i],
                            VeloAudioDsp.SURROUND_MODES[i].equals(st.surroundMode));
                }
                slSurround.seek.setProgress(Math.max(0, Math.min(20, st.surroundAmt / 5)));
                slSurround.valTv.setText(st.surroundAmt + "%");

                swAir.setChecked(act, incognito, dark, st.air);
                swVocalCla.setChecked(act, incognito, dark, st.vocalClarity);
                swWide.setChecked(act, incognito, dark, st.wideStage);
                swLoud.setChecked(act, incognito, dark, st.loudnessComp);

                for (int i = 0; i < 3; i++) {
                    styleChip(act, incognito, dark, profChips[i], profIds[i].equals(st.profile));
                }
                int preProg = Math.max(0, Math.min(24, Math.round((st.preamp + 6f) * 2f)));
                slPreamp.seek.setProgress(preProg);
                slPreamp.valTv.setText(String.format(Locale.ROOT, "%+.1f dB", st.preamp));

                int punchProg = Math.max(0, Math.min(20, st.punch / 5));
                slPunch.seek.setProgress(punchProg);
                slPunch.valTv.setText(st.punch + "%");
                syncingUi[0] = false;
            }
        };

        final Runnable commitAndRefresh = new Runnable() {
            @Override
            public void run() {
                VeloAudioDsp.updateState(act, stateRef[0]);
                refreshUi.run();
                if (onChanged != null) {
                    onChanged.run();
                }
            }
        };

        View.OnClickListener toggleMaster = new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                stateRef[0].enabled = !stateRef[0].enabled;
                commitAndRefresh.run();
            }
        };
        hdr.setOnClickListener(toggleMaster);
        masterSwitchSlot.setOnClickListener(toggleMaster);

        tabEq.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                activeTab[0] = 0;
                refreshUi.run();
            }
        });
        tabSpace.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                activeTab[0] = 1;
                refreshUi.run();
            }
        });

        for (int i = 0; i < presetChips.length; i++) {
            final String pid = VeloAudioDsp.PRESET_IDS[i];
            presetChips[i].setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    stateRef[0].enabled = true;
                    stateRef[0].preset = pid;
                    if (!"custom".equals(pid)) {
                        String prof = VeloAudioDsp.resolveProfile(stateRef[0], detectedProfile);
                        stateRef[0].customGains = VeloAudioDsp.presetCurve(prof, pid);
                    }
                    commitAndRefresh.run();
                }
            });
        }

        flatBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                stateRef[0].preset = "custom";
                Arrays.fill(stateRef[0].customGains, 0f);
                commitAndRefresh.run();
            }
        });

        eqView.listener = new EqStudioView.Listener() {
            @Override
            public void onBandChanged(int band, float gainDb, boolean finished) {
                VeloAudioDsp.State st = stateRef[0];
                if (!"custom".equals(st.preset)) {
                    st.customGains = VeloAudioDsp.baseCurve(st, detectedProfile);
                    st.preset = "custom";
                }
                st.enabled = true;
                st.customGains[band] = VeloAudioDsp.clampGain(gainDb);
                commitAndRefresh.run();
            }
        };

        swBassEnh.bind(new Runnable() {
            @Override
            public void run() {
                stateRef[0].enabled = true;
                stateRef[0].bassEnh = !stateRef[0].bassEnh;
                commitAndRefresh.run();
            }
        });
        swDynBass.bind(new Runnable() {
            @Override
            public void run() {
                stateRef[0].enabled = true;
                stateRef[0].dynBass = !stateRef[0].dynBass;
                commitAndRefresh.run();
            }
        });
        swAdapt.bind(new Runnable() {
            @Override
            public void run() {
                stateRef[0].enabled = true;
                stateRef[0].adaptBass = !stateRef[0].adaptBass;
                commitAndRefresh.run();
            }
        });
        swSub.bind(new Runnable() {
            @Override
            public void run() {
                stateRef[0].enabled = true;
                stateRef[0].subImpact = !stateRef[0].subImpact;
                commitAndRefresh.run();
            }
        });
        swWoofer.bind(new Runnable() {
            @Override
            public void run() {
                stateRef[0].enabled = true;
                stateRef[0].setWoofer(!stateRef[0].woofer);
                commitAndRefresh.run();
            }
        });

        swSurround.bind(new Runnable() {
            @Override
            public void run() {
                stateRef[0].enabled = true;
                stateRef[0].surroundOn = !stateRef[0].surroundOn;
                commitAndRefresh.run();
            }
        });
        for (int i = 0; i < 3; i++) {
            final String sm = VeloAudioDsp.SURROUND_MODES[i];
            surModeChips[i].setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    stateRef[0].enabled = true;
                    stateRef[0].surroundOn = true;
                    stateRef[0].surroundMode = sm;
                    commitAndRefresh.run();
                }
            });
        }
        slSurround.seek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                if (!fromUser || syncingUi[0]) return;
                stateRef[0].enabled = true;
                stateRef[0].surroundOn = progress > 0;
                stateRef[0].surroundAmt = progress * 5;
                commitAndRefresh.run();
            }

            @Override public void onStartTrackingTouch(SeekBar seekBar) { disallowParent(seekBar); }
            @Override public void onStopTrackingTouch(SeekBar seekBar) { }
        });

        swAir.bind(new Runnable() {
            @Override
            public void run() {
                stateRef[0].enabled = true;
                stateRef[0].air = !stateRef[0].air;
                commitAndRefresh.run();
            }
        });
        swVocalCla.bind(new Runnable() {
            @Override
            public void run() {
                stateRef[0].enabled = true;
                stateRef[0].vocalClarity = !stateRef[0].vocalClarity;
                commitAndRefresh.run();
            }
        });
        swWide.bind(new Runnable() {
            @Override
            public void run() {
                stateRef[0].enabled = true;
                stateRef[0].wideStage = !stateRef[0].wideStage;
                commitAndRefresh.run();
            }
        });
        swLoud.bind(new Runnable() {
            @Override
            public void run() {
                stateRef[0].enabled = true;
                stateRef[0].loudnessComp = !stateRef[0].loudnessComp;
                commitAndRefresh.run();
            }
        });

        for (int i = 0; i < 3; i++) {
            final String pf = profIds[i];
            profChips[i].setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    stateRef[0].profile = pf;
                    if (!"custom".equals(stateRef[0].preset)) {
                        String resolved = VeloAudioDsp.resolveProfile(stateRef[0], detectedProfile);
                        stateRef[0].customGains = VeloAudioDsp.presetCurve(resolved, stateRef[0].preset);
                    }
                    commitAndRefresh.run();
                }
            });
        }

        slPreamp.seek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                if (!fromUser || syncingUi[0]) return;
                stateRef[0].preamp = (progress * 0.5f) - 6.0f;
                commitAndRefresh.run();
            }

            @Override public void onStartTrackingTouch(SeekBar seekBar) { disallowParent(seekBar); }
            @Override public void onStopTrackingTouch(SeekBar seekBar) { }
        });

        slPunch.seek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                if (!fromUser || syncingUi[0]) return;
                stateRef[0].punch = progress * 5;
                commitAndRefresh.run();
            }

            @Override public void onStartTrackingTouch(SeekBar seekBar) { disallowParent(seekBar); }
            @Override public void onStopTrackingTouch(SeekBar seekBar) { }
        });

        resetBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                boolean wasOn = stateRef[0].enabled;
                stateRef[0] = VeloAudioDsp.State.defaults(detectedProfile);
                stateRef[0].enabled = wasOn;
                commitAndRefresh.run();
                Toast.makeText(act, "Đã khôi phục mặc định XDPER DSP", Toast.LENGTH_SHORT).show();
            }
        });

        refreshUi.run();
        sheet.show();
    }

    private static void disallowParent(View v) {
        ViewParent p = v.getParent();
        if (p != null) {
            p.requestDisallowInterceptTouchEvent(true);
        }
    }

    private static TextView makeTabBtn(Context ctx, String label) {
        TextView tv = VeloTheme.text(ctx, label, 12.5f, 0, true);
        tv.setGravity(Gravity.CENTER);
        return tv;
    }

    private static void styleTabBtn(Context ctx, boolean incognito, boolean dark, TextView tv, boolean active) {
        if (active) {
            tv.setTextColor(0xFFFFFFFF);
            tv.setBackground(VeloTheme.rounded(ctx, COL_VIOLET, 10f, 0, 0));
        } else {
            tv.setTextColor(VeloTheme.textSecondary(ctx, incognito));
            tv.setBackground(null);
        }
    }

    private static void styleChip(Context ctx, boolean incognito, boolean dark, TextView tv, boolean selected) {
        if (selected) {
            tv.setTextColor(dark ? 0xFFF3F4FF : 0xFFFFFFFF);
            tv.setBackground(VeloTheme.rounded(ctx, dark ? 0x557C5CFF : COL_VIOLET,
                    11f, 1, dark ? COL_TEAL : COL_VIOLET));
        } else {
            tv.setTextColor(VeloTheme.textPrimary(ctx, incognito));
            tv.setBackground(VeloTheme.rounded(ctx, VeloTheme.surface(ctx, incognito),
                    11f, 1, VeloTheme.divider(ctx, incognito)));
        }
    }

    private static TextView sectionHeading(Context ctx, boolean incognito, String title) {
        TextView t = VeloTheme.text(ctx, title, 13f, VeloTheme.textPrimary(ctx, incognito), true);
        t.setPadding(dp(ctx, 2), dp(ctx, 10), dp(ctx, 2), dp(ctx, 4));
        return t;
    }

    private static int dp(Context ctx, int v) {
        return VeloTheme.dp(ctx, v);
    }

    private static final class SwitchItem {
        final LinearLayout row;
        final LinearLayout toggleSlot;

        SwitchItem(Context ctx, boolean incognito, String title, String desc) {
            row = new LinearLayout(ctx);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(dp(ctx, 10), dp(ctx, 9), dp(ctx, 10), dp(ctx, 9));
            row.setBackground(VeloTheme.rounded(ctx, VeloTheme.surface(ctx, incognito),
                    12f, 1, VeloTheme.divider(ctx, incognito)));
            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            rlp.bottomMargin = dp(ctx, 6);
            row.setLayoutParams(rlp);

            LinearLayout col = new LinearLayout(ctx);
            col.setOrientation(LinearLayout.VERTICAL);
            col.addView(VeloTheme.text(ctx, title, 13.5f, VeloTheme.textPrimary(ctx, incognito), true));
            TextView sub = VeloTheme.text(ctx, desc, 11.5f, VeloTheme.textSecondary(ctx, incognito), false);
            sub.setPadding(0, dp(ctx, 2), 0, 0);
            col.addView(sub);
            row.addView(col, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            toggleSlot = new LinearLayout(ctx);
            toggleSlot.setPadding(dp(ctx, 8), 0, 0, 0);
            row.addView(toggleSlot);
        }

        void setChecked(Context ctx, boolean incognito, boolean dark, boolean on) {
            toggleSlot.removeAllViews();
            toggleSlot.addView(VeloTheme.toggle(ctx, on, COL_TEAL, dark ? 0xFF3A3D45 : 0xFFD5D8E0));
        }

        void bind(final Runnable onTap) {
            row.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    onTap.run();
                }
            });
        }
    }

    private static final class SliderItem {
        final LinearLayout row;
        final SeekBar seek;
        final TextView valTv;

        SliderItem(Context ctx, boolean incognito, String label, int maxSteps) {
            row = new LinearLayout(ctx);
            row.setOrientation(LinearLayout.VERTICAL);
            row.setPadding(dp(ctx, 10), dp(ctx, 8), dp(ctx, 10), dp(ctx, 8));
            row.setBackground(VeloTheme.rounded(ctx, VeloTheme.surface(ctx, incognito),
                    12f, 1, VeloTheme.divider(ctx, incognito)));
            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            rlp.bottomMargin = dp(ctx, 6);
            row.setLayoutParams(rlp);

            LinearLayout top = new LinearLayout(ctx);
            top.setOrientation(LinearLayout.HORIZONTAL);
            top.setGravity(Gravity.CENTER_VERTICAL);
            top.addView(VeloTheme.text(ctx, label, 13f, VeloTheme.textPrimary(ctx, incognito), true),
                    new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            valTv = VeloTheme.text(ctx, "", 12.5f, COL_TEAL, true);
            valTv.setFontFeatureSettings("tnum");
            top.addView(valTv);
            row.addView(top);

            seek = new SeekBar(ctx);
            seek.setMax(maxSteps);
            row.addView(seek, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }
    }

    /**
     * Hardware-accelerated combined Cubic-Bezier Frequency Response Curve + 10-Band Vertical Touch Faders.
     * Zero object allocations inside {@link #onDraw(Canvas)}.
     */
    static final class EqStudioView extends View {

        interface Listener {
            void onBandChanged(int band, float gainDb, boolean finished);
        }

        private final float density;
        private final float[] baseGains = new float[10];
        private final float[] finalGains = new float[10];
        private final float[] ptX = new float[10];
        private final float[] ptY = new float[10];
        private boolean dspEnabled = true;
        private int draggingBand = -1;
        Listener listener;

        private final RectF cardRect = new RectF();
        private final Path curvePath = new Path();
        private final Path areaPath = new Path();

        private final Paint bgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint borderPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint gridPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint zeroPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint curvePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint areaPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint trackPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint activeTrackPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint thumbPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint thumbRingPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint valPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint freqPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

        private float curveTop;
        private float curveBottom;
        private float sliderTop;
        private float sliderBottom;
        private float padX;
        private float cornerR;

        EqStudioView(Context ctx, boolean dark) {
            super(ctx);
            density = ctx.getResources().getDisplayMetrics().density;
            cornerR = 14f * density;

            bgPaint.setStyle(Paint.Style.FILL);
            bgPaint.setColor(dark ? 0xFF0C101C : 0xFFF3F5FA);

            borderPaint.setStyle(Paint.Style.STROKE);
            borderPaint.setStrokeWidth(1f * density);
            borderPaint.setColor(dark ? 0x26FFFFFF : 0x1F000000);

            gridPaint.setStyle(Paint.Style.STROKE);
            gridPaint.setStrokeWidth(1f * density);
            gridPaint.setColor(dark ? 0x14FFFFFF : 0x12000000);

            zeroPaint.setStyle(Paint.Style.STROKE);
            zeroPaint.setStrokeWidth(1f * density);
            zeroPaint.setColor(dark ? 0x38FFFFFF : 0x30000000);
            zeroPaint.setPathEffect(new DashPathEffect(new float[]{4f * density, 4f * density}, 0f));

            curvePaint.setStyle(Paint.Style.STROKE);
            curvePaint.setStrokeWidth(2.4f * density);
            curvePaint.setStrokeCap(Paint.Cap.ROUND);

            areaPaint.setStyle(Paint.Style.FILL);

            trackPaint.setStyle(Paint.Style.STROKE);
            trackPaint.setStrokeWidth(3.5f * density);
            trackPaint.setStrokeCap(Paint.Cap.ROUND);
            trackPaint.setColor(dark ? 0x28FFFFFF : 0x22000000);

            activeTrackPaint.setStyle(Paint.Style.STROKE);
            activeTrackPaint.setStrokeWidth(3.5f * density);
            activeTrackPaint.setStrokeCap(Paint.Cap.ROUND);
            activeTrackPaint.setColor(COL_VIOLET);

            thumbPaint.setStyle(Paint.Style.FILL);
            thumbPaint.setColor(0xFFFFFFFF);

            thumbRingPaint.setStyle(Paint.Style.STROKE);
            thumbRingPaint.setStrokeWidth(2.6f * density);
            thumbRingPaint.setColor(COL_VIOLET);

            valPaint.setTextAlign(Paint.Align.CENTER);
            valPaint.setTextSize(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 9.2f,
                    ctx.getResources().getDisplayMetrics()));
            valPaint.setTypeface(VeloTheme.medium());

            freqPaint.setTextAlign(Paint.Align.CENTER);
            freqPaint.setTextSize(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 9.2f,
                    ctx.getResources().getDisplayMetrics()));
            freqPaint.setColor(dark ? 0xFFA2ABC6 : 0xFF5F6880);
        }

        void setCurves(float[] base, float[] combined, boolean enabled) {
            if (base != null && base.length == 10) {
                System.arraycopy(base, 0, baseGains, 0, 10);
            }
            if (combined != null && combined.length == 10) {
                System.arraycopy(combined, 0, finalGains, 0, 10);
            }
            dspEnabled = enabled;
            rebuildGeometry(getWidth(), getHeight());
            invalidate();
        }

        @Override
        protected void onSizeChanged(int w, int h, int oldw, int oldh) {
            super.onSizeChanged(w, h, oldw, oldh);
            padX = 18f * density;
            curveTop = 10f * density;
            curveBottom = h * 0.37f;
            sliderTop = curveBottom + 20f * density;
            sliderBottom = h - 22f * density;
            cardRect.set(0.5f * density, 0.5f * density, w - 0.5f * density, h - 0.5f * density);

            if (w > 0 && h > 0) {
                curvePaint.setShader(new LinearGradient(padX, 0f, w - padX, 0f,
                        new int[]{COL_VIOLET, 0xFF3AA0FF, COL_TEAL},
                        new float[]{0f, 0.5f, 1f}, Shader.TileMode.CLAMP));
                areaPaint.setShader(new LinearGradient(0f, curveTop, 0f, curveBottom,
                        0x4D7C5CFF, 0x0500D4C8, Shader.TileMode.CLAMP));
            }
            rebuildGeometry(w, h);
        }

        private void rebuildGeometry(int w, int h) {
            if (w <= 0 || h <= 0) {
                return;
            }
            float usableW = Math.max(1f, w - 2f * padX);
            float zeroY = (curveTop + curveBottom) * 0.5f;
            float halfH = Math.max(4f, (curveBottom - curveTop) * 0.5f - 4f * density);
            for (int i = 0; i < 10; i++) {
                ptX[i] = padX + (usableW * i) / 9f;
                ptY[i] = zeroY - (finalGains[i] / 15f) * halfH;
            }
            curvePath.reset();
            areaPath.reset();
            curvePath.moveTo(ptX[0], ptY[0]);
            areaPath.moveTo(ptX[0], zeroY);
            areaPath.lineTo(ptX[0], ptY[0]);
            for (int i = 1; i < 10; i++) {
                float mx = (ptX[i - 1] + ptX[i]) * 0.5f;
                curvePath.cubicTo(mx, ptY[i - 1], mx, ptY[i], ptX[i], ptY[i]);
                areaPath.cubicTo(mx, ptY[i - 1], mx, ptY[i], ptX[i], ptY[i]);
            }
            areaPath.lineTo(ptX[9], zeroY);
            areaPath.close();
        }

        @Override
        protected void onDraw(Canvas c) {
            int w = getWidth();
            int h = getHeight();
            if (w <= 0 || h <= 0) {
                return;
            }
            c.drawRoundRect(cardRect, cornerR, cornerR, bgPaint);
            c.drawRoundRect(cardRect, cornerR, cornerR, borderPaint);

            int alpha = dspEnabled ? 255 : 95;
            curvePaint.setAlpha(alpha);
            areaPaint.setAlpha(alpha);

            float zeroCurveY = (curveTop + curveBottom) * 0.5f;
            c.drawLine(8f * density, zeroCurveY, w - 8f * density, zeroCurveY, zeroPaint);
            c.drawLine(8f * density, curveBottom + 4f * density, w - 8f * density, curveBottom + 4f * density, gridPaint);

            c.drawPath(areaPath, areaPaint);
            c.drawPath(curvePath, curvePaint);

            float slMidY = (sliderTop + sliderBottom) * 0.5f;
            float slHalf = Math.max(4f, (sliderBottom - sliderTop) * 0.5f);
            float thumbR = 6.2f * density;
            float valY = sliderTop - 5.5f * density;
            float freqY = h - 6.5f * density;

            activeTrackPaint.setColor(dspEnabled ? COL_VIOLET : 0xFF687191);
            thumbRingPaint.setColor(dspEnabled ? COL_VIOLET : 0xFF687191);

            for (int i = 0; i < 10; i++) {
                float cx = ptX[i];
                c.drawLine(cx, sliderTop, cx, sliderBottom, trackPaint);

                float baseG = baseGains[i];
                float ty = slMidY - (baseG / 15f) * slHalf;
                c.drawLine(cx, slMidY, cx, ty, activeTrackPaint);

                c.drawCircle(cx, ty, thumbR, thumbPaint);
                c.drawCircle(cx, ty, thumbR, thumbRingPaint);

                float fg = finalGains[i];
                int stepIdx = Math.max(0, Math.min(60, Math.round(fg * 2f) + 30));
                valPaint.setColor(Math.abs(fg) >= 13f ? COL_AMBER : COL_TEAL);
                if (!dspEnabled) {
                    valPaint.setAlpha(110);
                }
                c.drawText(DB_STEP_LABELS[stepIdx], cx, valY, valPaint);
                c.drawText(VeloAudioDsp.FREQ_LABELS[i], cx, freqY, freqPaint);
            }
        }

        @Override
        public boolean onTouchEvent(MotionEvent ev) {
            int w = getWidth();
            int h = getHeight();
            if (w <= 0 || h <= 0) {
                return false;
            }
            int act = ev.getActionMasked();
            if (act == MotionEvent.ACTION_DOWN) {
                ViewParent p = getParent();
                if (p != null) {
                    p.requestDisallowInterceptTouchEvent(true);
                }
                draggingBand = nearestBand(ev.getX());
                applyTouchGain(ev.getY(), false);
                return true;
            } else if (act == MotionEvent.ACTION_MOVE && draggingBand >= 0) {
                applyTouchGain(ev.getY(), false);
                return true;
            } else if ((act == MotionEvent.ACTION_UP || act == MotionEvent.ACTION_CANCEL) && draggingBand >= 0) {
                applyTouchGain(ev.getY(), true);
                draggingBand = -1;
                return true;
            }
            return super.onTouchEvent(ev);
        }

        private int nearestBand(float x) {
            int best = 0;
            float bestD = Float.MAX_VALUE;
            for (int i = 0; i < 10; i++) {
                float d = Math.abs(ptX[i] - x);
                if (d < bestD) {
                    bestD = d;
                    best = i;
                }
            }
            return best;
        }

        private void applyTouchGain(float y, boolean finished) {
            if (draggingBand < 0 || draggingBand >= 10) {
                return;
            }
            float slMidY = (sliderTop + sliderBottom) * 0.5f;
            float slHalf = Math.max(4f, (sliderBottom - sliderTop) * 0.5f);
            float norm = (slMidY - y) / slHalf;
            float db = VeloAudioDsp.clampGain(norm * 15f);
            if (Math.abs(baseGains[draggingBand] - db) > 0.01f || finished) {
                baseGains[draggingBand] = db;
                if (listener != null) {
                    listener.onBandChanged(draggingBand, db, finished);
                }
            }
        }
    }
}
