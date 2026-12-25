package com.velo.browser;

import android.animation.ValueAnimator;
import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.DashPathEffect;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.util.DisplayMetrics;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.Arrays;
import java.util.Locale;

/**
 * Velo 1.3.3 "Âm thanh Velo" XEQ Studio Sheet:
 * <ul>
 *   <li>Hero: pulsing sound orb, gradient title, live XEQ pipeline status chips, and glowing master switch.</li>
 *   <li>Tab 1 (EQ): GEQ / PEQ switcher, 5/10/13/21-band GEQ selector, all 28 official XEQ preset cards with
 *       curve sparklines, interactive multi-band XEQ curve editor, and 2D logarithmic 4-band RBJ Biquad PEQ editor.</li>
 *   <li>Tab 2 (Bộ nén MBC): XEQ 3-band Multiband Compressor (Low / Mid / High) with quick profiles, crossovers,
 *       and per-band Threshold, Ratio, Attack, Release, In Gain, Out Gain.</li>
 *   <li>Tab 3 (Giới hạn): XEQ Master Limiter (Threshold, Post-Gain, Ratio, Attack, Release).</li>
 *   <li>Tab 4 (Chuỗi &amp; Kênh): XEQ Dual-Stage Pipeline modes (Tối đa 2x / Kiểm soát / Trong trẻo),
 *       Extended Dynamic Range (+/-10 dB vs +/-5 dB), Input Gain, Dry Mix, L/R Stereo Balance, DSP Frame Buffer,
 *       and direct clipboard import of {@code .xeq.json} / {@code .xeq.cjson} presets.</li>
 * </ul>
 * Every custom view draws with zero allocations in {@code onDraw}; dragging updates visuals at 60/120fps and
 * throttles hardware DSP commits to at most once every 70 ms.
 */
public final class VeloAudioDspSheet {

    private static final int COL_VIOLET = 0xFF7C5CFF;
    private static final int COL_TEAL = 0xFF00D4C8;
    private static final int COL_BLUE = 0xFF3D8BFF;
    private static final int COL_AMBER = 0xFFFFB86B;
    private static final int COL_RED = 0xFFFF6B81;
    private static final long APPLY_THROTTLE_MS = 70L;

    // Pre-built [-15.0 .. +15.0] labels in 0.1 dB steps (301 entries) for zero-allocation onDraw
    private static final String[] DB_TENTH_LABELS = new String[301];
    private static final String[] DB_TENTH_BUBBLES = new String[301];

    private static final float[] PEQ_AXIS_FREQS = {
            20f, 50f, 100f, 200f, 500f, 1000f, 2000f, 5000f, 10000f, 20000f
    };
    private static final String[] PEQ_AXIS_LABELS = {
            "20", "50", "100", "200", "500", "1K", "2K", "5K", "10K", "20K"
    };
    private static final String[] PEQ_NODE_TAGS = {"LF", "LMF", "HMF", "HF"};
    private static final int[] PEQ_NODE_COLORS = {COL_RED, COL_AMBER, COL_TEAL, COL_VIOLET};

    static {
        for (int i = 0; i <= 300; i++) {
            int tenths = i - 150;
            if (tenths == 0) {
                DB_TENTH_LABELS[i] = "0";
                DB_TENTH_BUBBLES[i] = "0.0 dB";
            } else if (tenths % 10 == 0) {
                int iv = tenths / 10;
                DB_TENTH_LABELS[i] = (iv > 0 ? "+" : "") + iv;
                DB_TENTH_BUBBLES[i] = String.format(Locale.ROOT, "%+.1f dB", tenths / 10f);
            } else {
                String s = String.format(Locale.ROOT, "%+.1f", tenths / 10f);
                DB_TENTH_LABELS[i] = s;
                DB_TENTH_BUBBLES[i] = s + " dB";
            }
        }
    }

    static int dbIndex(float db) {
        return Math.max(0, Math.min(300, Math.round(db * 10f) + 150));
    }

    private VeloAudioDspSheet() {
    }

    public static void show(final Activity act, final boolean incognito, final Runnable onChanged) {
        if (act == null || act.isFinishing()) {
            return;
        }
        new Studio(act, incognito, onChanged).show();
    }

    // ================================================================== XEQ Studio Controller

    private static final class Studio {
        final Activity act;
        final boolean incognito;
        final boolean dark;
        final Runnable onChanged;
        VeloAudioDsp.State st;
        final Handler main = new Handler(Looper.getMainLooper());
        boolean applyPending;
        boolean syncing;
        int activeTab;
        int selectedPeqBand = 0;
        int selectedMbcBand = 0;

        VeloSheet sheet;
        VeloAssistantFx.Orb heroOrb;
        TextView heroSub;
        TextView statPreset;
        TextView statMode;
        TextView statPipeline;
        TextView statDynamics;
        GlowSwitch master;
        SegmentBar tabs;
        LinearLayout[] pages = new LinearLayout[4];
        ScrollView scroll;

        // Tab 0: EQ (GEQ + PEQ)
        TextView chipEqActive;
        TextView chipModeGeq;
        TextView chipModePeq;
        LinearLayout geqWrap;
        LinearLayout peqWrap;
        TextView[] bandModeChips = new TextView[4];
        static final int[] BAND_MODES = {5, 10, 13, 21};
        PresetCard[] presetCards;
        XeqGraphView geqGraph;
        XeqPeqCurveView peqCurve;
        TextView[] peqBandChips = new TextView[4];
        Slider peqFreqSlider;
        TextView peqFreqVal;
        TextView peqFreqMin;
        TextView peqFreqMax;
        Slider peqGainSlider;
        TextView peqGainVal;
        TextView peqGainMin;
        TextView peqGainMax;
        LinearLayout peqQCard;
        Slider peqQSlider;
        TextView peqQVal;
        TextView peqQMax;

        // Tab 1: 3-Band MBC
        Tile tMbcMaster;
        TextView[] mbcProfileChips = new TextView[4];
        Slider mbcXover0;
        TextView mbcXover0Val;
        Slider mbcXover1;
        TextView mbcXover1Val;
        TextView[] mbcBandTabs = new TextView[3];
        TextView mbcBandActiveChip;
        Slider mbcThresh;
        TextView mbcThreshVal;
        Slider mbcRatio;
        TextView mbcRatioVal;
        Slider mbcAttack;
        TextView mbcAttackVal;
        Slider mbcRelease;
        TextView mbcReleaseVal;
        Slider mbcPreGain;
        TextView mbcPreGainVal;
        Slider mbcPostGain;
        TextView mbcPostGainVal;

        // Tab 2: Master Limiter
        Tile tLimiterMaster;
        Slider limThresh;
        TextView limThreshVal;
        Slider limPostGain;
        TextView limPostGainVal;
        Slider limRatio;
        TextView limRatioVal;
        Slider limAttack;
        TextView limAttackVal;
        Slider limRelease;
        TextView limReleaseVal;

        // Tab 3: Pipeline & Channels
        ModeCard[] pipelineCards = new ModeCard[3];
        Tile tExtendedDyn;
        Slider inGainSlider;
        TextView inGainVal;
        Slider dryMixSlider;
        TextView dryMixVal;
        Slider balanceSlider;
        TextView balanceVal;
        TextView[] bufferChips = new TextView[4];
        static final int[] BUFFER_VALUES = {0, 2048, 4096, 8192};

        final Runnable applyNow = new Runnable() {
            @Override
            public void run() {
                applyPending = false;
                VeloAudioDsp.updateState(act, st);
                if (onChanged != null) {
                    onChanged.run();
                }
            }
        };

        Studio(Activity act, boolean incognito, Runnable onChanged) {
            this.act = act;
            this.incognito = incognito;
            this.dark = VeloTheme.isDark(act, incognito);
            this.onChanged = onChanged;
            this.st = VeloAudioDsp.getState(act);
        }

        int dp(float v) {
            return VeloTheme.dp(act, v);
        }

        int fg() {
            return VeloTheme.textPrimary(act, incognito);
        }

        int fg2() {
            return VeloTheme.textSecondary(act, incognito);
        }

        void commit(boolean immediate) {
            refresh();
            if (immediate) {
                main.removeCallbacks(applyNow);
                applyNow.run();
            } else if (!applyPending) {
                applyPending = true;
                main.postDelayed(applyNow, APPLY_THROTTLE_MS);
            }
        }

        void show() {
            sheet = new VeloSheet(act, incognito);
            sheet.setOnDismiss(new VeloSheet.OnDismiss() {
                @Override
                public void onDismissed() {
                    if (applyPending) {
                        main.removeCallbacks(applyNow);
                        applyNow.run();
                    }
                    if (onChanged != null) {
                        onChanged.run();
                    }
                }
            });
            LinearLayout root = sheet.body();
            root.addView(buildHero());

            tabs = new SegmentBar(act, dark, new String[]{"EQ", "Bộ nén MBC", "Giới hạn", "Chuỗi & Kênh"});
            tabs.listener = new SegmentBar.Listener() {
                @Override
                public void onSelect(int index) {
                    activeTab = index;
                    for (int i = 0; i < pages.length; i++) {
                        pages[i].setVisibility(i == index ? View.VISIBLE : View.GONE);
                    }
                    scroll.scrollTo(0, 0);
                    if (VeloMotion.spatial(act)) {
                        pages[index].animate().cancel();
                        pages[index].setAlpha(0f);
                        pages[index].setTranslationX(dp(14));
                        pages[index].animate().withEndAction(null).setStartDelay(0L).alpha(1f).translationX(0f)
                                .setDuration(VeloMotion.duration(act, 200L, false))
                                .setInterpolator(VeloMotion.DECELERATE).start();
                    }
                }
            };
            LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(40));
            tlp.topMargin = dp(12);
            tlp.bottomMargin = dp(10);
            root.addView(tabs, tlp);

            scroll = new ScrollView(act);
            scroll.setVerticalScrollBarEnabled(false);
            scroll.setOverScrollMode(View.OVER_SCROLL_IF_CONTENT_SCROLLS);
            LinearLayout wrap = new LinearLayout(act);
            wrap.setOrientation(LinearLayout.VERTICAL);
            for (int i = 0; i < pages.length; i++) {
                pages[i] = new LinearLayout(act);
                pages[i].setOrientation(LinearLayout.VERTICAL);
                pages[i].setVisibility(i == 0 ? View.VISIBLE : View.GONE);
                wrap.addView(pages[i]);
            }
            scroll.addView(wrap);
            DisplayMetrics dm = act.getResources().getDisplayMetrics();
            boolean landscape = dm.widthPixels > dm.heightPixels;
            int maxScrollH = Math.round(dm.heightPixels * (landscape ? 0.44f : 0.58f));
            root.addView(scroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, maxScrollH));

            buildEqPage(pages[0]);
            buildMbcPage(pages[1]);
            buildLimiterPage(pages[2]);
            buildPipelinePage(pages[3]);
            refresh();
            sheet.show();
        }

        // ---------------------------------------------------------------- Hero

        View buildHero() {
            LinearLayout hero = new LinearLayout(act);
            hero.setOrientation(LinearLayout.VERTICAL);
            hero.setPadding(dp(12), dp(12), dp(14), dp(12));
            hero.setBackground(VeloGlass.on(act) ? VeloTheme.panel(act, VeloTheme.surface(act, false), 24f, 0, 0)
                    : new VeloAssistantFx.Aurora(act, dark ? 0xFF12131E : 0xFFF7F6FF, dark, 22f,
                            VeloAssistantFx.PALETTE_SOUND));

            LinearLayout top = new LinearLayout(act);
            top.setOrientation(LinearLayout.HORIZONTAL);
            top.setGravity(Gravity.CENTER_VERTICAL);
            heroOrb = new VeloAssistantFx.Orb(act, VeloAssistantFx.PALETTE_SOUND, false);
            heroOrb.setContentDescription("Bật hoặc tắt Âm thanh Velo XEQ");
            heroOrb.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    toggleMaster();
                }
            });
            top.addView(heroOrb, new LinearLayout.LayoutParams(dp(54), dp(54)));

            LinearLayout col = new LinearLayout(act);
            col.setOrientation(LinearLayout.VERTICAL);
            col.setPadding(dp(10), 0, dp(8), 0);
            TextView title = VeloTheme.text(act, "Âm thanh Velo", 18f, fg(), true);
            title.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
            VeloAssistantFx.gradientText(title, dark ? new int[]{0xFFB9A6FF, 0xFF7FE8F0, 0xFF5FF0D8}
                    : new int[]{0xFF6A45F0, 0xFF3D7BFF, 0xFF00A89E});
            col.addView(title);
            heroSub = VeloTheme.text(act, "", 12f, fg2(), false);
            heroSub.setSingleLine(true);
            heroSub.setEllipsize(TextUtils.TruncateAt.END);
            col.addView(heroSub);
            top.addView(col, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            master = new GlowSwitch(act, dark, true);
            master.setContentDescription("Công tắc Âm thanh Velo XEQ");
            master.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    toggleMaster();
                }
            });
            top.addView(master, new LinearLayout.LayoutParams(dp(54), dp(32)));
            hero.addView(top);

            HorizontalScrollView hs = new HorizontalScrollView(act);
            hs.setHorizontalScrollBarEnabled(false);
            LinearLayout stats = new LinearLayout(act);
            stats.setOrientation(LinearLayout.HORIZONTAL);
            statPreset = statChip();
            statMode = statChip();
            statPipeline = statChip();
            statDynamics = statChip();
            stats.addView(statPreset);
            stats.addView(statMode);
            stats.addView(statPipeline);
            stats.addView(statDynamics);
            hs.addView(stats);
            LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            slp.topMargin = dp(10);
            hero.addView(hs, slp);
            DisplayMetrics dm = act.getResources().getDisplayMetrics();
            if (dm.widthPixels > dm.heightPixels) {
                hs.setVisibility(View.GONE);
            }
            return hero;
        }

        TextView statChip() {
            TextView t = VeloTheme.text(act, "", 11.5f, fg(), true);
            t.setPadding(dp(10), dp(5), dp(10), dp(5));
            t.setBackground(VeloTheme.panel(act, VeloGlass.pick(act, VeloTheme.omniboxBg(act, false), dark ? 0x26FFFFFF : 0xB3FFFFFF), 99f, 1,
                    dark ? 0x1FFFFFFF : 0x14000000));
            t.setFontFeatureSettings("tnum");
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.rightMargin = dp(6);
            t.setLayoutParams(lp);
            return t;
        }

        void toggleMaster() {
            st.enabled = !st.enabled;
            commit(true);
            Toast.makeText(act, st.enabled ? "Đã bật Âm thanh Velo (XEQ)" : "Đã tắt chỉnh âm XEQ",
                    Toast.LENGTH_SHORT).show();
        }

        // ---------------------------------------------------------------- Tab 0: EQ (GEQ + PEQ)

        void buildEqPage(LinearLayout page) {
            LinearLayout topBar = new LinearLayout(act);
            topBar.setOrientation(LinearLayout.HORIZONTAL);
            topBar.setGravity(Gravity.CENTER_VERTICAL);
            topBar.setPadding(0, dp(2), 0, dp(8));

            chipEqActive = pillChip("EQ Bật", new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    st.enabled = true;
                    st.eqActive = !st.eqActive;
                    commit(true);
                }
            });
            topBar.addView(chipEqActive, rightMarginWrap(6));

            chipModeGeq = pillChip("GEQ Đồ họa", new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    st.enabled = true;
                    st.eqType = VeloAudioDsp.EQ_TYPE_GEQ;
                    commit(true);
                }
            });
            topBar.addView(chipModeGeq, rightMarginWrap(6));

            chipModePeq = pillChip("PEQ Tham số", new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    st.enabled = true;
                    st.eqType = VeloAudioDsp.EQ_TYPE_PEQ;
                    commit(true);
                }
            });
            topBar.addView(chipModePeq, rightMarginWrap(6));

            View spacer = new View(act);
            topBar.addView(spacer, new LinearLayout.LayoutParams(0, 1, 1f));

            TextView flat = VeloTheme.text(act, "Về 0 dB", 12f, dark ? 0xFF7FF0E6 : 0xFF00897F, true);
            flat.setPadding(dp(11), dp(6), dp(11), dp(6));
            flat.setBackground(VeloTheme.ripple(act, dark ? 0x2200D4C8 : 0x1600A89E, 99f, dark));
            flat.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    st.enabled = true;
                    if (VeloAudioDsp.EQ_TYPE_PEQ.equals(st.eqType)) {
                        st.peq.lfGainDb = 0f;
                        st.peq.lmfGainDb = 0f;
                        st.peq.hmfGainDb = 0f;
                        st.peq.hfGainDb = 0f;
                    } else {
                        st.preset = "flat";
                        st.importedName = "";
                        Arrays.fill(st.gains, 0f);
                    }
                    commit(true);
                }
            });
            topBar.addView(flat);
            page.addView(topBar);

            // --- GEQ sub-container ---
            geqWrap = new LinearLayout(act);
            geqWrap.setOrientation(LinearLayout.VERTICAL);

            // 28 Official XEQ Presets carousel
            heading(geqWrap, "27 Preset chuẩn XEQ", "Vuốt ngang để chọn");
            HorizontalScrollView hs = new HorizontalScrollView(act);
            hs.setHorizontalScrollBarEnabled(false);
            hs.setClipToPadding(false);
            LinearLayout strip = new LinearLayout(act);
            strip.setOrientation(LinearLayout.HORIZONTAL);
            strip.setPadding(0, dp(2), 0, dp(6));
            presetCards = new PresetCard[VeloAudioDsp.PRESET_IDS.length];
            for (int i = 0; i < presetCards.length; i++) {
                final String pid = VeloAudioDsp.PRESET_IDS[i];
                float[] curve10 = "custom".equals(pid)
                        ? VeloAudioDsp.resampleBands(st.gains, VeloAudioDsp.freqsForBandMode(st.bandMode), VeloAudioDsp.BANDS_10)
                        : VeloAudioDsp.presetCurve10(pid);
                PresetCard pc = new PresetCard(act, dark, VeloAudioDsp.PRESET_NAMES[i], VeloAudioDsp.PRESET_TAGS[i], curve10);
                pc.setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        st.enabled = true;
                        st.eqActive = true;
                        st.eqType = VeloAudioDsp.EQ_TYPE_GEQ;
                        st.preset = pid;
                        if (!"custom".equals(pid)) {
                            st.importedName = "";
                            st.gains = VeloAudioDsp.resampleBands(
                                    VeloAudioDsp.presetCurve10(pid),
                                    VeloAudioDsp.BANDS_10,
                                    VeloAudioDsp.freqsForBandMode(st.bandMode));
                        }
                        commit(true);
                    }
                });
                VeloMotion.pressFeedback(pc);
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(94), dp(92));
                lp.rightMargin = dp(8);
                strip.addView(pc, lp);
                presetCards[i] = pc;
            }
            hs.addView(strip);
            geqWrap.addView(hs);

            // Band resolution selector (5 / 10 / 13 / 21 bands)
            LinearLayout bandRow = new LinearLayout(act);
            bandRow.setOrientation(LinearLayout.HORIZONTAL);
            bandRow.setGravity(Gravity.CENTER_VERTICAL);
            bandRow.setPadding(0, dp(4), 0, dp(8));
            bandRow.addView(VeloTheme.text(act, "Số dải tần", 13.5f, fg(), true),
                    new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            for (int i = 0; i < 4; i++) {
                final int bm = BAND_MODES[i];
                TextView ch = pillChip(bm + " dải", new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        st.enabled = true;
                        st.setBandMode(bm);
                        commit(true);
                    }
                });
                LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                if (i < 3) clp.rightMargin = dp(6);
                bandRow.addView(ch, clp);
                bandModeChips[i] = ch;
            }
            geqWrap.addView(bandRow);

            geqGraph = new XeqGraphView(act, dark);
            geqGraph.listener = new XeqGraphView.Listener() {
                @Override
                public void onBandChanged(int band, float gainDb, boolean finished) {
                    if (band < 0 || band >= st.gains.length) {
                        return;
                    }
                    st.enabled = true;
                    st.eqActive = true;
                    st.preset = "custom";
                    st.gains[band] = VeloAudioDsp.clampGain(gainDb, st.gainRangeDb());
                    commit(finished);
                }
            };
            geqWrap.addView(geqGraph, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(238)));
            TextView legend = VeloTheme.text(act,
                    "Đường sáng: mức dải EQ của bạn  \u2022  Nét đứt: đáp tuyến thực tế sau Dry Mix",
                    11f, fg2(), false);
            legend.setPadding(dp(4), dp(8), dp(4), dp(4));
            geqWrap.addView(legend);
            page.addView(geqWrap);

            // --- PEQ sub-container (4-band RBJ Biquad -> 35-band PEQ_35) ---
            peqWrap = new LinearLayout(act);
            peqWrap.setOrientation(LinearLayout.VERTICAL);
            heading(peqWrap, "Đáp tuyến PEQ 4 tầng \u2192 35 dải", "Kéo điểm theo Tần số & dB");
            peqCurve = new XeqPeqCurveView(act, dark);
            peqCurve.listener = new XeqPeqCurveView.Listener() {
                @Override
                public void onNodeDragged(int bandIdx, float freqHz, float gainDb, boolean finished) {
                    selectedPeqBand = bandIdx;
                    st.enabled = true;
                    st.eqActive = true;
                    st.peq.setBandFreqGain(bandIdx, freqHz, gainDb, st.gainRangeDb());
                    commit(finished);
                }

                @Override
                public void onNodeSelected(int bandIdx) {
                    selectedPeqBand = bandIdx;
                    refresh();
                }
            };
            peqWrap.addView(peqCurve, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(216)));

            LinearLayout peqTabs = new LinearLayout(act);
            peqTabs.setOrientation(LinearLayout.HORIZONTAL);
            peqTabs.setPadding(0, dp(10), 0, dp(8));
            String[] pNames = {"LF Trầm", "LMF Trung trầm", "HMF Trung cao", "HF Cao"};
            for (int i = 0; i < 4; i++) {
                final int idx = i;
                TextView ch = pillChip(pNames[i], new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        selectedPeqBand = idx;
                        refresh();
                    }
                });
                ch.setGravity(Gravity.CENTER);
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                if (i < 3) lp.rightMargin = dp(6);
                peqTabs.addView(ch, lp);
                peqBandChips[i] = ch;
            }
            peqWrap.addView(peqTabs);

            // PEQ Frequency slider (log-mapped 0..200)
            LinearLayout fc = sliderCard(peqWrap, "Tần số cắt / tâm (Hz)", "31 Hz", "141 Hz");
            peqFreqVal = (TextView) fc.getTag();
            LinearLayout fcCap = (LinearLayout) fc.getChildAt(1);
            peqFreqMin = (TextView) fcCap.getChildAt(0);
            peqFreqMax = (TextView) fcCap.getChildAt(1);
            peqFreqSlider = new Slider(act, dark, 200, false);
            peqFreqSlider.listener = new Slider.Listener() {
                @Override
                public void onValue(int v, boolean finished) {
                    if (syncing) return;
                    st.enabled = true;
                    float lo = VeloAudioDsp.PEQ_FREQ_BOUNDS[selectedPeqBand][0];
                    float hi = VeloAudioDsp.PEQ_FREQ_BOUNDS[selectedPeqBand][1];
                    float hz = (float) (lo * Math.pow(hi / lo, v / 200.0d));
                    st.peq.setBandFreqGain(selectedPeqBand, hz, st.peq.bandGain(selectedPeqBand), st.gainRangeDb());
                    commit(finished);
                }
            };
            fc.addView(peqFreqSlider, 1, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(34)));

            // PEQ Gain slider (0..200 bipolar -> -range..+range in 0.1 dB)
            LinearLayout gc = sliderCard(peqWrap, "Độ lợi tầng (Gain)", "-10 dB", "+10 dB");
            peqGainVal = (TextView) gc.getTag();
            LinearLayout gcCap = (LinearLayout) gc.getChildAt(1);
            peqGainMin = (TextView) gcCap.getChildAt(0);
            peqGainMax = (TextView) gcCap.getChildAt(1);
            peqGainSlider = new Slider(act, dark, 200, true);
            peqGainSlider.listener = new Slider.Listener() {
                @Override
                public void onValue(int v, boolean finished) {
                    if (syncing) return;
                    st.enabled = true;
                    float range = st.gainRangeDb();
                    float db = ((v / 200.0f) * 2.0f - 1.0f) * range;
                    st.peq.setBandFreqGain(selectedPeqBand, st.peq.bandFreq(selectedPeqBand), db, range);
                    commit(finished);
                }
            };
            gc.addView(peqGainSlider, 1, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(34)));

            // PEQ Q slider (only for LMF 0.4..2.0 & HMF 0.4..4.0)
            peqQCard = sliderCard(peqWrap, "Độ rộng băng tần (Q)", "0.40 (Rộng)", "2.00 (Hẹp)");
            peqQVal = (TextView) peqQCard.getTag();
            LinearLayout qcCap = (LinearLayout) peqQCard.getChildAt(1);
            peqQMax = (TextView) qcCap.getChildAt(1);
            peqQSlider = new Slider(act, dark, 180, false);
            peqQSlider.listener = new Slider.Listener() {
                @Override
                public void onValue(int v, boolean finished) {
                    if (syncing) return;
                    st.enabled = true;
                    float qMax = selectedPeqBand == 2 ? 4.0f : 2.0f;
                    float q = 0.4f + (qMax - 0.4f) * (v / 180.0f);
                    q = Math.round(q * 20f) / 20f;
                    if (selectedPeqBand == 1) {
                        st.peq.lmfQ = q;
                    } else if (selectedPeqBand == 2) {
                        st.peq.hmfQ = q;
                    }
                    commit(finished);
                }
            };
            peqQCard.addView(peqQSlider, 1, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(34)));
            page.addView(peqWrap);
        }

        // ---------------------------------------------------------------- Tab 1: 3-Band MBC

        void buildMbcPage(LinearLayout page) {
            tMbcMaster = new Tile(act, dark, VeloIcons.EQ,
                    "Bộ nén đa dải MBC (3 tầng)",
                    "Nén động độc lập Trầm / Trung / Cao chuẩn XEQ (-14 dB \u2022 8:1)");
            page.addView(tMbcMaster, marginBottom(8));
            bindTile(tMbcMaster, new Runnable() {
                @Override
                public void run() {
                    st.mbcEnabled = !st.mbcEnabled;
                }
            });

            heading(page, "Cấu hình MBC nhanh", null);
            HorizontalScrollView hs = new HorizontalScrollView(act);
            hs.setHorizontalScrollBarEnabled(false);
            LinearLayout profRow = new LinearLayout(act);
            profRow.setOrientation(LinearLayout.HORIZONTAL);
            final String[] pIds = {"default", "fast_loud", "bass", "vocal"};
            String[] pLabels = {"Mặc định XEQ", "Nhanh & To", "Đầm Bass", "Rõ Vocal"};
            for (int i = 0; i < 4; i++) {
                final String pid = pIds[i];
                final String plb = pLabels[i];
                TextView ch = pillChip(plb, new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        st.enabled = true;
                        VeloAudioDsp.applyMbcProfile(st, pid);
                        commit(true);
                        Toast.makeText(act, "Đã nạp MBC: " + plb, Toast.LENGTH_SHORT).show();
                    }
                });
                profRow.addView(ch, rightMarginWrap(6));
                mbcProfileChips[i] = ch;
            }
            hs.addView(profRow);
            page.addView(hs, marginBottom(8));

            // Crossovers: Xover 0 (60..1200 Hz, step 10 -> 114 steps) & Xover 1 (1200..6000 Hz, step 50 -> 96 steps)
            LinearLayout x0c = sliderCard(page, "Phân tần Trầm / Trung (Xover 1)", "60 Hz", "1200 Hz");
            mbcXover0Val = (TextView) x0c.getTag();
            mbcXover0 = new Slider(act, dark, 114, false);
            mbcXover0.listener = new Slider.Listener() {
                @Override
                public void onValue(int v, boolean finished) {
                    if (syncing) return;
                    st.enabled = true;
                    st.mbcBands[0].cutoffHz = 60f + v * 10f;
                    if (st.mbcBands[1].cutoffHz <= st.mbcBands[0].cutoffHz) {
                        st.mbcBands[1].cutoffHz = Math.min(6000f, st.mbcBands[0].cutoffHz + 50f);
                    }
                    commit(finished);
                }
            };
            x0c.addView(mbcXover0, 1, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(34)));

            LinearLayout x1c = sliderCard(page, "Phân tần Trung / Cao (Xover 2)", "1.20 kHz", "6.00 kHz");
            mbcXover1Val = (TextView) x1c.getTag();
            mbcXover1 = new Slider(act, dark, 96, false);
            mbcXover1.listener = new Slider.Listener() {
                @Override
                public void onValue(int v, boolean finished) {
                    if (syncing) return;
                    st.enabled = true;
                    st.mbcBands[1].cutoffHz = Math.max(st.mbcBands[0].cutoffHz + 10f, 1200f + v * 50f);
                    commit(finished);
                }
            };
            x1c.addView(mbcXover1, 1, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(34)));

            heading(page, "Thông số từng tầng MBC", null);
            LinearLayout bRow = new LinearLayout(act);
            bRow.setOrientation(LinearLayout.HORIZONTAL);
            bRow.setGravity(Gravity.CENTER_VERTICAL);
            String[] bLabels = {"Trầm (Low)", "Trung (Mid)", "Cao (High)"};
            for (int i = 0; i < 3; i++) {
                final int bi = i;
                TextView ch = pillChip(bLabels[i], new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        selectedMbcBand = bi;
                        refresh();
                    }
                });
                ch.setGravity(Gravity.CENTER);
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                lp.rightMargin = dp(6);
                bRow.addView(ch, lp);
                mbcBandTabs[i] = ch;
            }
            mbcBandActiveChip = pillChip("Đang bật", new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    st.enabled = true;
                    VeloAudioDsp.MbcBand b = st.mbcBands[selectedMbcBand];
                    b.active = !b.active;
                    commit(true);
                }
            });
            bRow.addView(mbcBandActiveChip);
            page.addView(bRow, marginBottom(8));

            LinearLayout tc = sliderCard(page, "Ngưỡng nén (Threshold)", "-20 dB", "0 dB");
            mbcThreshVal = (TextView) tc.getTag();
            mbcThresh = new Slider(act, dark, 20, false);
            mbcThresh.listener = new Slider.Listener() {
                @Override
                public void onValue(int v, boolean finished) {
                    if (syncing) return;
                    st.enabled = true;
                    st.mbcBands[selectedMbcBand].thresholdDb = -20f + v;
                    commit(finished);
                }
            };
            tc.addView(mbcThresh, 1, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(34)));

            LinearLayout rc = sliderCard(page, "Tỷ lệ nén (Ratio)", "1:1", "20:1");
            mbcRatioVal = (TextView) rc.getTag();
            mbcRatio = new Slider(act, dark, 19, false);
            mbcRatio.listener = new Slider.Listener() {
                @Override
                public void onValue(int v, boolean finished) {
                    if (syncing) return;
                    st.enabled = true;
                    st.mbcBands[selectedMbcBand].ratio = 1f + v;
                    commit(finished);
                }
            };
            rc.addView(mbcRatio, 1, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(34)));

            LinearLayout ac = sliderCard(page, "Tốc độ bắt (Attack)", "1 ms", "200 ms");
            mbcAttackVal = (TextView) ac.getTag();
            mbcAttack = new Slider(act, dark, 199, false);
            mbcAttack.listener = new Slider.Listener() {
                @Override
                public void onValue(int v, boolean finished) {
                    if (syncing) return;
                    st.enabled = true;
                    st.mbcBands[selectedMbcBand].attackMs = 1f + v;
                    commit(finished);
                }
            };
            ac.addView(mbcAttack, 1, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(34)));

            LinearLayout rlc = sliderCard(page, "Tốc độ nhả (Release)", "10 ms", "1000 ms");
            mbcReleaseVal = (TextView) rlc.getTag();
            mbcRelease = new Slider(act, dark, 99, false);
            mbcRelease.listener = new Slider.Listener() {
                @Override
                public void onValue(int v, boolean finished) {
                    if (syncing) return;
                    st.enabled = true;
                    st.mbcBands[selectedMbcBand].releaseMs = 10f + v * 10f;
                    commit(finished);
                }
            };
            rlc.addView(mbcRelease, 1, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(34)));

            LinearLayout igc = sliderCard(page, "Tiền khuếch đại tầng (In Gain)", "-10 dB", "+10 dB");
            mbcPreGainVal = (TextView) igc.getTag();
            mbcPreGain = new Slider(act, dark, 40, true);
            mbcPreGain.listener = new Slider.Listener() {
                @Override
                public void onValue(int v, boolean finished) {
                    if (syncing) return;
                    st.enabled = true;
                    st.mbcBands[selectedMbcBand].preGainDb = (v - 20) * 0.5f;
                    commit(finished);
                }
            };
            igc.addView(mbcPreGain, 1, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(34)));

            LinearLayout ogc = sliderCard(page, "Bù đầu ra tầng (Out Gain)", "-10 dB", "+10 dB");
            mbcPostGainVal = (TextView) ogc.getTag();
            mbcPostGain = new Slider(act, dark, 40, true);
            mbcPostGain.listener = new Slider.Listener() {
                @Override
                public void onValue(int v, boolean finished) {
                    if (syncing) return;
                    st.enabled = true;
                    st.mbcBands[selectedMbcBand].postGainDb = (v - 20) * 0.5f;
                    commit(finished);
                }
            };
            ogc.addView(mbcPostGain, 1, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(34)));
        }

        // ---------------------------------------------------------------- Tab 2: Master Limiter

        void buildLimiterPage(LinearLayout page) {
            tLimiterMaster = new Tile(act, dark, VeloIcons.SHIELD,
                    "Bộ giới hạn đỉnh (Master Limiter)",
                    "Giữ âm lượng sạch, không méo vỡ tiếng khi cộng hưởng EQ + MBC");
            page.addView(tLimiterMaster, marginBottom(8));
            bindTile(tLimiterMaster, new Runnable() {
                @Override
                public void run() {
                    st.limiterEnabled = !st.limiterEnabled;
                }
            });

            LinearLayout tc = sliderCard(page, "Ngưỡng giới hạn (Threshold)", "-30 dB", "0 dB");
            limThreshVal = (TextView) tc.getTag();
            limThresh = new Slider(act, dark, 30, false);
            limThresh.listener = new Slider.Listener() {
                @Override
                public void onValue(int v, boolean finished) {
                    if (syncing) return;
                    st.enabled = true;
                    st.limThresholdDb = -30f + v;
                    commit(finished);
                }
            };
            tc.addView(limThresh, 1, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(34)));

            LinearLayout pgc = sliderCard(page, "Hậu khuếch đại (Post-Gain)", "0.0 dB", "+10.0 dB");
            limPostGainVal = (TextView) pgc.getTag();
            limPostGain = new Slider(act, dark, 20, false);
            limPostGain.listener = new Slider.Listener() {
                @Override
                public void onValue(int v, boolean finished) {
                    if (syncing) return;
                    st.enabled = true;
                    st.limPostGainDb = v * 0.5f;
                    commit(finished);
                }
            };
            pgc.addView(limPostGain, 1, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(34)));

            LinearLayout rc = sliderCard(page, "Tỷ lệ giới hạn (Ratio)", "1:1", "10:1");
            limRatioVal = (TextView) rc.getTag();
            limRatio = new Slider(act, dark, 9, false);
            limRatio.listener = new Slider.Listener() {
                @Override
                public void onValue(int v, boolean finished) {
                    if (syncing) return;
                    st.enabled = true;
                    st.limRatio = 1f + v;
                    commit(finished);
                }
            };
            rc.addView(limRatio, 1, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(34)));

            LinearLayout ac = sliderCard(page, "Tốc độ bắt đỉnh (Attack)", "1 ms", "100 ms");
            limAttackVal = (TextView) ac.getTag();
            limAttack = new Slider(act, dark, 99, false);
            limAttack.listener = new Slider.Listener() {
                @Override
                public void onValue(int v, boolean finished) {
                    if (syncing) return;
                    st.enabled = true;
                    st.limAttackMs = 1f + v;
                    commit(finished);
                }
            };
            ac.addView(limAttack, 1, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(34)));

            LinearLayout rlc = sliderCard(page, "Tốc độ nhả đỉnh (Release)", "10 ms", "1000 ms");
            limReleaseVal = (TextView) rlc.getTag();
            limRelease = new Slider(act, dark, 99, false);
            limRelease.listener = new Slider.Listener() {
                @Override
                public void onValue(int v, boolean finished) {
                    if (syncing) return;
                    st.enabled = true;
                    st.limReleaseMs = 10f + v * 10f;
                    commit(finished);
                }
            };
            rlc.addView(limRelease, 1, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(34)));

            TextView resetLim = actionBtn("Về mặc định Limiter XEQ (-4 dB \u2022 3:1 \u2022 30/300 ms)", false,
                    new View.OnClickListener() {
                        @Override
                        public void onClick(View v) {
                            st.enabled = true;
                            st.limiterEnabled = true;
                            st.limThresholdDb = -4f;
                            st.limPostGainDb = 0f;
                            st.limRatio = 3f;
                            st.limAttackMs = 30f;
                            st.limReleaseMs = 300f;
                            commit(true);
                        }
                    });
            page.addView(resetLim, marginBottom(4));
        }

        // ---------------------------------------------------------------- Tab 3: Pipeline & Channels

        void buildPipelinePage(LinearLayout page) {
            heading(page, "Chuỗi xử lý âm thanh XEQ", null);
            LinearLayout row = new LinearLayout(act);
            row.setOrientation(LinearLayout.HORIZONTAL);
            final String[] modes = {
                    VeloAudioDsp.PIPELINE_STANDARD,
                    VeloAudioDsp.PIPELINE_PRE_ONLY,
                    VeloAudioDsp.PIPELINE_POST_ONLY
            };
            String[][] cards = {
                    {VeloIcons.SPARK, "Tối đa", "2x Pre+Post"},
                    {VeloIcons.SPEED, "Kiểm soát", "Pre \u2192 MBC"},
                    {VeloIcons.VOLUME, "Trong trẻo", "MBC \u2192 Post"}
            };
            for (int i = 0; i < 3; i++) {
                final String pm = modes[i];
                pipelineCards[i] = new ModeCard(act, dark, cards[i][0], cards[i][1], cards[i][2]);
                pipelineCards[i].setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        st.enabled = true;
                        st.pipelineMode = pm;
                        commit(true);
                    }
                });
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                if (i < 2) lp.rightMargin = dp(8);
                row.addView(pipelineCards[i], lp);
            }
            page.addView(row, marginBottom(8));

            tExtendedDyn = new Tile(act, dark, VeloIcons.ASPECT,
                    "Biên độ mở rộng (\u00B110 dB)",
                    "Bật để mở hết biên độ 26 preset XEQ; tắt để chỉnh mịn \u00B15 dB");
            page.addView(tExtendedDyn, marginBottom(8));
            bindTile(tExtendedDyn, new Runnable() {
                @Override
                public void run() {
                    st.extendedDynamic = !st.extendedDynamic;
                }
            });

            LinearLayout igc = sliderCard(page, "Khuếch đại đầu vào (In Gain)", "-10 dB", "+10 dB");
            inGainVal = (TextView) igc.getTag();
            inGainSlider = new Slider(act, dark, 40, true);
            inGainSlider.listener = new Slider.Listener() {
                @Override
                public void onValue(int v, boolean finished) {
                    if (syncing) return;
                    st.enabled = true;
                    st.inputGainDb = (v - 20) * 0.5f;
                    commit(finished);
                }
            };
            igc.addView(inGainSlider, 1, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(34)));

            LinearLayout dmc = sliderCard(page, "Pha trộn âm gốc (Dry Mix)", "0% (Đầy EQ)", "100% (Phẳng)");
            dryMixVal = (TextView) dmc.getTag();
            dryMixSlider = new Slider(act, dark, 20, false);
            dryMixSlider.listener = new Slider.Listener() {
                @Override
                public void onValue(int v, boolean finished) {
                    if (syncing) return;
                    st.enabled = true;
                    st.dryMixPct = v * 5f;
                    commit(finished);
                }
            };
            dmc.addView(dryMixSlider, 1, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(34)));

            LinearLayout bc = sliderCard(page, "Cân bằng kênh Trái / Phải (Balance)", "L 100", "R 100");
            balanceVal = (TextView) bc.getTag();
            balanceSlider = new Slider(act, dark, 40, true);
            balanceSlider.listener = new Slider.Listener() {
                @Override
                public void onValue(int v, boolean finished) {
                    if (syncing) return;
                    st.enabled = true;
                    st.balancePct = (v - 20) * 5f;
                    commit(finished);
                }
            };
            bc.addView(balanceSlider, 1, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(34)));

            heading(page, "Kích thước bộ đệm khung DSP", null);
            LinearLayout bufRow = new LinearLayout(act);
            bufRow.setOrientation(LinearLayout.HORIZONTAL);
            String[] bufLabels = {"Tự động", "2048 mẫu", "4096 mẫu", "8192 mẫu"};
            for (int i = 0; i < 4; i++) {
                final int bf = BUFFER_VALUES[i];
                TextView ch = pillChip(bufLabels[i], new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        st.enabled = true;
                        st.bufferFrames = bf;
                        commit(true);
                    }
                });
                ch.setGravity(Gravity.CENTER);
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                if (i < 3) lp.rightMargin = dp(6);
                bufRow.addView(ch, lp);
                bufferChips[i] = ch;
            }
            page.addView(bufRow, marginBottom(10));

            TextView importBtn = actionBtn("Dán Preset XEQ từ bộ nhớ tạm (.xeq.json / .cjson)", false,
                    new View.OnClickListener() {
                        @Override
                        public void onClick(View v) {
                            importFromClipboard();
                        }
                    });
            page.addView(importBtn, marginBottom(8));

            TextView resetAll = actionBtn("Khôi phục mặc định XEQ", true, new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    boolean wasOn = st.enabled;
                    st = VeloAudioDsp.State.defaults();
                    st.enabled = wasOn;
                    commit(true);
                    Toast.makeText(act, "Đã khôi phục mặc định XEQ (Vpower)", Toast.LENGTH_SHORT).show();
                }
            });
            page.addView(resetAll, marginBottom(4));
        }

        void importFromClipboard() {
            ClipboardManager cm = (ClipboardManager) act.getSystemService(Context.CLIPBOARD_SERVICE);
            ClipData clip = cm != null ? cm.getPrimaryClip() : null;
            CharSequence text = (clip != null && clip.getItemCount() > 0)
                    ? clip.getItemAt(0).coerceToText(act) : null;
            VeloAudioDsp.State imported = text != null
                    ? VeloAudioDsp.importXeqPresetPayload(text.toString(), st) : null;
            if (imported == null) {
                Toast.makeText(act, "Không tìm thấy preset XEQ hợp lệ trong bộ nhớ tạm", Toast.LENGTH_SHORT).show();
                return;
            }
            st = imported;
            commit(true);
            String label = !st.importedName.isEmpty() ? st.importedName : "Tùy chỉnh";
            Toast.makeText(act, "Đã nhập preset XEQ: " + label, Toast.LENGTH_SHORT).show();
        }

        // ---------------------------------------------------------------- UI Building Helpers

        TextView pillChip(String text, View.OnClickListener click) {
            TextView t = VeloTheme.text(act, text, 12f, fg(), true);
            t.setSingleLine(true);
            t.setPadding(dp(11), dp(6), dp(11), dp(6));
            t.setOnClickListener(click);
            VeloMotion.pressFeedback(t);
            styleChip(t, false);
            return t;
        }

        void styleChip(TextView chip, boolean selected) {
            if (selected) {
                GradientDrawable g = new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                        new int[]{COL_VIOLET, COL_TEAL});
                g.setCornerRadius(dp(99));
                chip.setBackground(g);
                chip.setTextColor(0xFFFFFFFF);
            } else {
                chip.setBackground(VeloTheme.panel(act, VeloGlass.pick(act, dark ? VeloTheme.DARK_OMNIBOX : VeloTheme.LIGHT_OMNIBOX,
                        dark ? 0xFF1D2030 : 0xFFECEFF7), 99f, 1,
                        dark ? 0x1FFFFFFF : 0x14000000));
                chip.setTextColor(fg());
            }
        }

        TextView actionBtn(String label, boolean danger, View.OnClickListener click) {
            int col = danger ? COL_RED : (dark ? 0xFF7FF0E6 : 0xFF00897F);
            int bg = danger ? (dark ? 0x1FFF6B81 : 0x12FF4D6A) : (dark ? 0x2200D4C8 : 0x1400A89E);
            TextView btn = VeloTheme.text(act, label, 13f, col, true);
            btn.setGravity(Gravity.CENTER);
            btn.setPadding(dp(12), dp(11), dp(12), dp(11));
            btn.setBackground(VeloTheme.ripple(act, bg, 16f, dark));
            btn.setOnClickListener(click);
            return btn;
        }

        LinearLayout.LayoutParams rightMarginWrap(int dpv) {
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.rightMargin = dp(dpv);
            return lp;
        }

        TextView heading(LinearLayout page, String title, String hint) {
            LinearLayout row = new LinearLayout(act);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(dp(2), dp(6), dp(2), dp(6));
            row.addView(VeloTheme.text(act, title, 13.5f, fg(), true),
                    new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            TextView h = null;
            if (hint != null) {
                h = VeloTheme.text(act, hint, 11.5f, fg2(), false);
                row.addView(h);
            }
            page.addView(row);
            return h;
        }

        android.graphics.drawable.Drawable cardBg() {
            return VeloTheme.panel(act, VeloGlass.pick(act, dark ? VeloTheme.DARK_SURFACE : VeloTheme.LIGHT_SURFACE,
                    dark ? 0xFF181A24 : 0xFFF5F6FB), VeloGlass.pick(act, 20f, 16f), 1, dark ? 0x1AFFFFFF : 0x12000000);
        }

        LinearLayout.LayoutParams marginBottom(int dpv) {
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.bottomMargin = dp(dpv);
            return lp;
        }

        void bindTile(Tile t, final Runnable flip) {
            t.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    st.enabled = true;
                    flip.run();
                    commit(true);
                }
            });
            VeloMotion.pressFeedback(t);
        }

        LinearLayout sliderCard(LinearLayout page, String label, String min, String max) {
            LinearLayout card = new LinearLayout(act);
            card.setOrientation(LinearLayout.VERTICAL);
            card.setPadding(dp(14), dp(10), dp(14), dp(8));
            card.setBackground(cardBg());
            LinearLayout top = new LinearLayout(act);
            top.setOrientation(LinearLayout.HORIZONTAL);
            top.setGravity(Gravity.CENTER_VERTICAL);
            top.addView(VeloTheme.text(act, label, 13f, fg(), true),
                    new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            TextView val = VeloTheme.text(act, "", 12.5f, dark ? 0xFF7FF0E6 : 0xFF00897F, true);
            val.setFontFeatureSettings("tnum");
            top.addView(val);
            card.addView(top);
            LinearLayout cap = new LinearLayout(act);
            cap.setOrientation(LinearLayout.HORIZONTAL);
            cap.addView(VeloTheme.text(act, min, 10.5f, fg2(), false),
                    new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            cap.addView(VeloTheme.text(act, max, 10.5f, fg2(), false));
            card.addView(cap);
            card.setTag(val);
            page.addView(card, marginBottom(8));
            return card;
        }

        // ---------------------------------------------------------------- State -> Views

        void refresh() {
            syncing = true;
            boolean isPeq = VeloAudioDsp.EQ_TYPE_PEQ.equals(st.eqType);
            float rangeDb = st.gainRangeDb();

            heroOrb.setState(st.enabled ? VeloAssistantFx.Orb.SPEAK : VeloAssistantFx.Orb.OFF);
            master.setChecked(st.enabled);
            if (st.enabled) {
                heroSub.setText("XEQ Engine đang chạy cho video & nhạc trong Velo");
                heroSub.setTextColor(dark ? 0xFF7FF0E6 : 0xFF00897F);
            } else {
                heroSub.setText("Đang tắt \u2022 chạm quả cầu để bật XEQ");
                heroSub.setTextColor(fg2());
            }

            String pLabel = ("custom".equals(st.preset) && !st.importedName.isEmpty())
                    ? st.importedName : VeloAudioDsp.presetName(st.preset);
            statPreset.setText(isPeq ? "PEQ Tham số" : pLabel);
            statMode.setText(isPeq ? "4 tầng \u2192 35 dải" : ("GEQ " + st.bandMode + " dải"));
            statPipeline.setText(VeloAudioDsp.pipelineLabel(st.pipelineMode));
            String dynText = (st.mbcEnabled && st.limiterEnabled) ? "MBC + Limiter"
                    : st.mbcEnabled ? "MBC bật"
                    : st.limiterEnabled ? "Limiter bật" : "Dynamics tắt";
            statDynamics.setText(dynText);
            float a = st.enabled ? 1f : 0.55f;
            statPreset.setAlpha(a);
            statMode.setAlpha(a);
            statPipeline.setAlpha(a);
            statDynamics.setAlpha(a);

            // Tab 0: EQ
            chipEqActive.setText(st.eqActive ? "EQ Bật" : "EQ Tắt");
            styleChip(chipEqActive, st.eqActive);
            styleChip(chipModeGeq, !isPeq);
            styleChip(chipModePeq, isPeq);
            geqWrap.setVisibility(isPeq ? View.GONE : View.VISIBLE);
            peqWrap.setVisibility(isPeq ? View.VISIBLE : View.GONE);

            for (int i = 0; i < 4; i++) {
                styleChip(bandModeChips[i], BAND_MODES[i] == st.bandMode);
            }
            for (int i = 0; i < presetCards.length; i++) {
                presetCards[i].setSelectedCard(!isPeq && VeloAudioDsp.PRESET_IDS[i].equals(st.preset), st.enabled);
            }
            float[] custom10 = VeloAudioDsp.resampleBands(
                    st.gains, VeloAudioDsp.freqsForBandMode(st.bandMode), VeloAudioDsp.BANDS_10);
            presetCards[presetCards.length - 1].setCurve(custom10);

            String[] bandLabels = VeloAudioDsp.labelsForBandMode(st.bandMode);
            float[] effGains = new float[st.gains.length];
            for (int i = 0; i < st.gains.length; i++) {
                effGains[i] = VeloAudioDsp.effectiveBandGain(st.gains[i], st.dryMixPct, st.eqActive, rangeDb);
            }
            geqGraph.setCurves(st.gains, effGains, bandLabels, rangeDb, st.enabled && st.eqActive);

            // PEQ views
            peqCurve.setState(st.peq, rangeDb, selectedPeqBand, st.enabled && st.eqActive, st.dryMixPct);
            for (int i = 0; i < 4; i++) {
                styleChip(peqBandChips[i], i == selectedPeqBand);
            }
            float fLo = VeloAudioDsp.PEQ_FREQ_BOUNDS[selectedPeqBand][0];
            float fHi = VeloAudioDsp.PEQ_FREQ_BOUNDS[selectedPeqBand][1];
            float curF = st.peq.bandFreq(selectedPeqBand);
            float curG = st.peq.bandGain(selectedPeqBand);
            peqFreqMin.setText(formatHz(fLo));
            peqFreqMax.setText(formatHz(fHi));
            peqFreqVal.setText(formatHz(curF));
            if (!peqFreqSlider.dragging) {
                int fv = (int) Math.round(200.0d * Math.log(curF / fLo) / Math.log(fHi / fLo));
                peqFreqSlider.setValue(fv);
            }
            int rangeInt = Math.round(rangeDb);
            peqGainMin.setText("-" + rangeInt + " dB");
            peqGainMax.setText("+" + rangeInt + " dB");
            peqGainVal.setText(String.format(Locale.ROOT, "%+.1f dB", curG));
            if (!peqGainSlider.dragging) {
                int gv = Math.round(((curG / rangeDb) + 1.0f) * 100.0f);
                peqGainSlider.setValue(gv);
            }
            boolean hasQ = selectedPeqBand == 1 || selectedPeqBand == 2;
            peqQCard.setVisibility(hasQ ? View.VISIBLE : View.GONE);
            if (hasQ) {
                float qMax = selectedPeqBand == 2 ? 4.0f : 2.0f;
                float curQ = selectedPeqBand == 2 ? st.peq.hmfQ : st.peq.lmfQ;
                peqQMax.setText(String.format(Locale.ROOT, "%.2f (Hẹp)", qMax));
                peqQVal.setText(String.format(Locale.ROOT, "Q %.2f", curQ));
                if (!peqQSlider.dragging) {
                    peqQSlider.setValue(Math.round(((curQ - 0.4f) / (qMax - 0.4f)) * 180f));
                }
            }

            // Tab 1: MBC
            tMbcMaster.setChecked(st.mbcEnabled, st.enabled);
            if (!mbcXover0.dragging) {
                mbcXover0.setValue(Math.round((st.mbcBands[0].cutoffHz - 60f) / 10f));
            }
            mbcXover0Val.setText(Math.round(st.mbcBands[0].cutoffHz) + " Hz");
            if (!mbcXover1.dragging) {
                mbcXover1.setValue(Math.round((st.mbcBands[1].cutoffHz - 1200f) / 50f));
            }
            mbcXover1Val.setText(formatHz(st.mbcBands[1].cutoffHz));
            for (int i = 0; i < 3; i++) {
                styleChip(mbcBandTabs[i], i == selectedMbcBand);
            }
            VeloAudioDsp.MbcBand mb = st.mbcBands[selectedMbcBand];
            mbcBandActiveChip.setText(mb.active ? "Tầng Bật" : "Tầng Tắt");
            styleChip(mbcBandActiveChip, mb.active);
            if (!mbcThresh.dragging) {
                mbcThresh.setValue(Math.round(mb.thresholdDb + 20f));
            }
            mbcThreshVal.setText(Math.round(mb.thresholdDb) + " dB");
            if (!mbcRatio.dragging) {
                mbcRatio.setValue(Math.round(mb.ratio - 1f));
            }
            mbcRatioVal.setText(Math.round(mb.ratio) + ":1");
            if (!mbcAttack.dragging) {
                mbcAttack.setValue(Math.round(mb.attackMs - 1f));
            }
            mbcAttackVal.setText(Math.round(mb.attackMs) + " ms");
            if (!mbcRelease.dragging) {
                mbcRelease.setValue(Math.round((mb.releaseMs - 10f) / 10f));
            }
            mbcReleaseVal.setText(Math.round(mb.releaseMs) + " ms");
            if (!mbcPreGain.dragging) {
                mbcPreGain.setValue(Math.round(mb.preGainDb * 2f) + 20);
            }
            mbcPreGainVal.setText(String.format(Locale.ROOT, "%+.1f dB", mb.preGainDb));
            if (!mbcPostGain.dragging) {
                mbcPostGain.setValue(Math.round(mb.postGainDb * 2f) + 20);
            }
            mbcPostGainVal.setText(String.format(Locale.ROOT, "%+.1f dB", mb.postGainDb));

            // Tab 2: Limiter
            tLimiterMaster.setChecked(st.limiterEnabled, st.enabled);
            if (!limThresh.dragging) {
                limThresh.setValue(Math.round(st.limThresholdDb + 30f));
            }
            limThreshVal.setText(Math.round(st.limThresholdDb) + " dB");
            if (!limPostGain.dragging) {
                limPostGain.setValue(Math.round(st.limPostGainDb * 2f));
            }
            limPostGainVal.setText(String.format(Locale.ROOT, "%+.1f dB", st.limPostGainDb));
            if (!limRatio.dragging) {
                limRatio.setValue(Math.round(st.limRatio - 1f));
            }
            limRatioVal.setText(Math.round(st.limRatio) + ":1");
            if (!limAttack.dragging) {
                limAttack.setValue(Math.round(st.limAttackMs - 1f));
            }
            limAttackVal.setText(Math.round(st.limAttackMs) + " ms");
            if (!limRelease.dragging) {
                limRelease.setValue(Math.round((st.limReleaseMs - 10f) / 10f));
            }
            limReleaseVal.setText(Math.round(st.limReleaseMs) + " ms");

            // Tab 3: Pipeline & Channels
            String[] pModes = {
                    VeloAudioDsp.PIPELINE_STANDARD,
                    VeloAudioDsp.PIPELINE_PRE_ONLY,
                    VeloAudioDsp.PIPELINE_POST_ONLY
            };
            for (int i = 0; i < 3; i++) {
                pipelineCards[i].setSelectedCard(pModes[i].equals(st.pipelineMode), st.enabled);
            }
            tExtendedDyn.setChecked(st.extendedDynamic, st.enabled);
            if (!inGainSlider.dragging) {
                inGainSlider.setValue(Math.round(st.inputGainDb * 2f) + 20);
            }
            inGainVal.setText(String.format(Locale.ROOT, "%+.1f dB", st.inputGainDb));
            if (!dryMixSlider.dragging) {
                dryMixSlider.setValue(Math.round(st.dryMixPct / 5f));
            }
            dryMixVal.setText(Math.round(st.dryMixPct) + "%");
            if (!balanceSlider.dragging) {
                balanceSlider.setValue(Math.round(st.balancePct / 5f) + 20);
            }
            int bal = Math.round(st.balancePct);
            balanceVal.setText(bal == 0 ? "Giữa (0)" : (bal < 0 ? ("L " + (-bal)) : ("R " + bal)));
            for (int i = 0; i < 4; i++) {
                styleChip(bufferChips[i], BUFFER_VALUES[i] == st.bufferFrames);
            }

            syncing = false;
        }
    }

    static String formatHz(float hz) {
        if (hz >= 1000f) {
            return String.format(Locale.ROOT, "%.2f kHz", hz / 1000f);
        }
        return Math.round(hz) + " Hz";
    }

    private static void disallowParent(View v) {
        ViewParent p = v.getParent();
        if (p != null) {
            p.requestDisallowInterceptTouchEvent(true);
        }
    }

    private static int dpx(Context ctx, float v) {
        return VeloTheme.dp(ctx, v);
    }

    // ================================================================== Feature Tile

    static final class Tile extends LinearLayout {
        private final boolean dark;
        private final ImageView icon;
        private final String iconPath;
        private final GlowSwitch sw;
        private Boolean lastOn;
        private Boolean lastEnabled;

        Tile(Context ctx, boolean dark, String iconPath, String titleText, String desc) {
            super(ctx);
            this.dark = dark;
            this.iconPath = iconPath;
            setOrientation(VERTICAL);
            setPadding(dpx(ctx, 12), dpx(ctx, 11), dpx(ctx, 12), dpx(ctx, 12));
            LinearLayout top = new LinearLayout(ctx);
            top.setOrientation(HORIZONTAL);
            top.setGravity(Gravity.CENTER_VERTICAL);
            icon = new ImageView(ctx);
            icon.setScaleType(ImageView.ScaleType.CENTER);
            top.addView(icon, new LayoutParams(dpx(ctx, 30), dpx(ctx, 30)));
            View sp = new View(ctx);
            top.addView(sp, new LayoutParams(0, 1, 1f));
            sw = new GlowSwitch(ctx, dark, false);
            sw.setClickable(false);
            sw.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
            top.addView(sw, new LayoutParams(dpx(ctx, 34), dpx(ctx, 20)));
            addView(top);
            TextView title = VeloTheme.text(ctx, titleText, 13.5f, (dark ? VeloTheme.DARK_TEXT : VeloTheme.LIGHT_TEXT), true);
            title.setPadding(0, dpx(ctx, 9), 0, 0);
            addView(title);
            TextView d = VeloTheme.text(ctx, desc, 11f, VeloTheme.textSecondary(ctx, false), false);
            d.setPadding(0, dpx(ctx, 2), 0, 0);
            d.setLineSpacing(0f, 1.1f);
            addView(d);
            setContentDescription(titleText);
        }

        void setChecked(boolean on, boolean enabled) {
            if (lastOn != null && lastOn == on && lastEnabled != null && lastEnabled == enabled) {
                return;
            }
            lastOn = on;
            lastEnabled = enabled;
            Context ctx = getContext();
            sw.setChecked(on);
            boolean lit = on && enabled;
            if (lit) {
                setBackground(VeloGlass.on(ctx) ? VeloTheme.panel(ctx, dark ? VeloTheme.DARK_ACCENT_SOFT : VeloTheme.LIGHT_ACCENT_SOFT, 20f, 0, 0)
                        : litCard(ctx, dark ? 0xFF231C45 : 0xFFF0EBFF, dark ? 0xFF10303A : 0xFFE3FAF7, 1.2f,
                                dark ? 0x667C5CFF : 0x557C5CFF));
                GradientDrawable chip = new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                        new int[]{COL_VIOLET, COL_TEAL});
                chip.setCornerRadius(dpx(ctx, 10));
                icon.setBackground(chip);
                icon.setImageDrawable(VeloIcons.stroke(ctx, iconPath, 17, 0xFFFFFFFF));
            } else {
                setBackground(VeloTheme.panel(ctx, VeloGlass.pick(ctx, dark ? VeloTheme.DARK_SURFACE : VeloTheme.LIGHT_SURFACE,
                        dark ? 0xFF181A24 : 0xFFF5F6FB), VeloGlass.pick(ctx, 20f, 16f), 1,
                        dark ? 0x1AFFFFFF : 0x12000000));
                icon.setBackground(VeloTheme.panel(ctx, dark ? 0xFF242734 : 0xFFE9EBF3, 10f, 0, 0));
                icon.setImageDrawable(VeloIcons.stroke(ctx, iconPath, 17,
                        VeloTheme.textSecondary(ctx, false)));
            }
            setAlpha(enabled || !on ? 1f : 0.7f);
        }
    }

    /** Default look: the switched-on card, violet to teal. */
    private static GradientDrawable litCard(Context ctx, int from, int to, float strokeDp, int stroke) {
        GradientDrawable g = new GradientDrawable(GradientDrawable.Orientation.TL_BR, new int[]{from, to});
        g.setCornerRadius(dpx(ctx, 16));
        g.setStroke(Math.max(1, dpx(ctx, strokeDp)), stroke);
        return g;
    }

    // ================================================================== Mode Card

    static final class ModeCard extends LinearLayout {
        private final boolean dark;
        private final ImageView icon;
        private final String iconPath;
        private final TextView label;
        private int lastKey = -1;

        ModeCard(Context ctx, boolean dark, String iconPath, String labelText, String caption) {
            super(ctx);
            this.dark = dark;
            this.iconPath = iconPath;
            setOrientation(VERTICAL);
            setGravity(Gravity.CENTER_HORIZONTAL);
            setPadding(dpx(ctx, 6), dpx(ctx, 11), dpx(ctx, 6), dpx(ctx, 10));
            icon = new ImageView(ctx);
            icon.setScaleType(ImageView.ScaleType.CENTER);
            addView(icon, new LayoutParams(dpx(ctx, 30), dpx(ctx, 30)));
            label = VeloTheme.text(ctx, labelText, 13f, (dark ? VeloTheme.DARK_TEXT : VeloTheme.LIGHT_TEXT), true);
            label.setPadding(0, dpx(ctx, 6), 0, 0);
            label.setSingleLine(true);
            label.setGravity(Gravity.CENTER);
            addView(label);
            TextView c = VeloTheme.text(ctx, caption, 10.5f,
                    VeloTheme.textSecondary(ctx, false), false);
            c.setSingleLine(true);
            c.setGravity(Gravity.CENTER);
            addView(c);
            setContentDescription(labelText + ", " + caption);
            VeloMotion.pressFeedback(this);
        }

        void setSelectedCard(boolean sel, boolean enabled) {
            int key = (sel ? 2 : 0) + (enabled ? 1 : 0);
            if (key == lastKey) {
                return;
            }
            lastKey = key;
            Context ctx = getContext();
            if (sel) {
                setBackground(VeloGlass.on(ctx) ? VeloTheme.panel(ctx, dark ? VeloTheme.DARK_ACCENT_SOFT : VeloTheme.LIGHT_ACCENT_SOFT, 20f,
                        enabled ? Math.max(1, dpx(ctx, 1.6f)) : 0, COL_TEAL)
                        : litCard(ctx, dark ? 0xFF2A2152 : 0xFFEDE7FF, dark ? 0xFF123842 : 0xFFDDF8F4, 1.6f,
                                enabled ? COL_TEAL : 0x8800D4C8));
                GradientDrawable chip = new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                        new int[]{COL_VIOLET, COL_TEAL});
                chip.setShape(GradientDrawable.OVAL);
                icon.setBackground(chip);
                icon.setImageDrawable(VeloIcons.stroke(ctx, iconPath, 16, 0xFFFFFFFF));
                label.setTextColor((dark ? VeloTheme.DARK_TEXT : VeloTheme.LIGHT_TEXT));
            } else {
                setBackground(VeloTheme.panel(ctx, VeloGlass.pick(ctx, dark ? VeloTheme.DARK_SURFACE : VeloTheme.LIGHT_SURFACE,
                        dark ? 0xFF181A24 : 0xFFF5F6FB), VeloGlass.pick(ctx, 20f, 16f), 1,
                        dark ? 0x1AFFFFFF : 0x12000000));
                GradientDrawable chip = new GradientDrawable();
                chip.setShape(GradientDrawable.OVAL);
                chip.setColor(dark ? 0xFF242734 : 0xFFE9EBF3);
                icon.setBackground(chip);
                icon.setImageDrawable(VeloIcons.stroke(ctx, iconPath, 16,
                        VeloTheme.textSecondary(ctx, false)));
                label.setTextColor((dark ? VeloTheme.DARK_TEXT : VeloTheme.LIGHT_TEXT));
            }
            setAlpha(enabled ? 1f : 0.75f);
        }
    }

    // ================================================================== Glow Switch

    static final class GlowSwitch extends View {
        private final boolean big;
        private final Paint off = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint on = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint knob = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint glow = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF track = new RectF();
        private float progress;
        private boolean checked;
        private boolean first = true;
        private ValueAnimator anim;

        GlowSwitch(Context ctx, boolean dark, boolean big) {
            super(ctx);
            this.big = big;
            off.setColor(dark ? 0xFF343747 : 0xFFD7DAE4);
            knob.setColor(0xFFFFFFFF);
            glow.setColor(0x5500D4C8);
        }

        void setChecked(boolean c) {
            if (c == checked && !first) {
                return;
            }
            checked = c;
            float to = c ? 1f : 0f;
            if (first || !VeloMotion.enabled(getContext()) || !isAttachedToWindow()) {
                first = false;
                progress = to;
                invalidate();
                return;
            }
            if (anim != null) {
                anim.cancel();
            }
            anim = ValueAnimator.ofFloat(progress, to);
            anim.setDuration(200L);
            anim.setInterpolator(VeloMotion.EMPHASIZED);
            anim.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
                @Override
                public void onAnimationUpdate(ValueAnimator a) {
                    progress = ((Float) a.getAnimatedValue()).floatValue();
                    invalidate();
                }
            });
            anim.start();
        }

        @Override
        protected void onDetachedFromWindow() {
            if (anim != null) {
                anim.cancel();
                anim = null;
            }
            super.onDetachedFromWindow();
        }

        @Override
        protected void onSizeChanged(int w, int h, int ow, int oh) {
            super.onSizeChanged(w, h, ow, oh);
            float th = big ? h * 0.82f : h;
            track.set(0f, (h - th) / 2f, w, (h + th) / 2f);
            on.setShader(new LinearGradient(0, 0, w, 0, COL_VIOLET, COL_TEAL, Shader.TileMode.CLAMP));
        }

        @Override
        protected void onDraw(Canvas c) {
            float r = track.height() / 2f;
            c.drawRoundRect(track, r, r, off);
            on.setAlpha((int) (255 * progress));
            c.drawRoundRect(track, r, r, on);
            float pad = track.height() * 0.14f;
            float kr = r - pad;
            float x0 = track.left + r;
            float x1 = track.right - r;
            float kx = x0 + (x1 - x0) * progress;
            float ky = track.centerY();
            if (progress > 0.01f) {
                glow.setAlpha((int) (110 * progress));
                c.drawCircle(kx, ky, kr + pad * 1.6f, glow);
            }
            c.drawCircle(kx, ky, kr, knob);
        }
    }

    // ================================================================== Segmented Tabs

    static final class SegmentBar extends View {
        interface Listener {
            void onSelect(int index);
        }

        private final String[] labels;
        private final Paint pill = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint textOn = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF rect = new RectF();
        private final RectF pillRect = new RectF();
        private final float density;
        private int selected;
        private float pos;
        private ValueAnimator anim;
        Listener listener;

        SegmentBar(Context ctx, boolean dark, String[] labels) {
            super(ctx);
            this.labels = labels;
            density = ctx.getResources().getDisplayMetrics().density;
            setBackground(VeloTheme.panel(ctx, VeloGlass.pick(ctx, dark ? VeloTheme.DARK_OMNIBOX : VeloTheme.LIGHT_OMNIBOX,
                    dark ? 0xFF181A24 : 0xFFF0F2F8), 99f, 0, 0));
            float ts = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 12f, ctx.getResources().getDisplayMetrics());
            text.setTextSize(ts);
            text.setTypeface(VeloTheme.medium());
            text.setTextAlign(Paint.Align.CENTER);
            text.setColor(dark ? 0xFFA3A8B8 : 0xFF5F6578);
            textOn.set(text);
            textOn.setColor(0xFFFFFFFF);
            setContentDescription("Thẻ chỉnh âm XEQ");
        }

        @Override
        protected void onDetachedFromWindow() {
            if (anim != null) {
                anim.cancel();
                anim = null;
            }
            super.onDetachedFromWindow();
        }

        @Override
        protected void onSizeChanged(int w, int h, int ow, int oh) {
            super.onSizeChanged(w, h, ow, oh);
            rect.set(0, 0, w, h);
            pill.setShader(new LinearGradient(0, 0, w, 0, new int[]{COL_VIOLET, COL_BLUE, COL_TEAL}, null,
                    Shader.TileMode.CLAMP));
        }

        @Override
        protected void onDraw(Canvas c) {
            int n = labels.length;
            float w = getWidth();
            float h = getHeight();
            if (w <= 0f || n == 0) {
                return;
            }
            float seg = w / n;
            float in = 3f * density;
            pillRect.set(pos * seg + in, in, (pos + 1f) * seg - in, h - in);
            c.drawRoundRect(pillRect, (h - 2 * in) / 2f, (h - 2 * in) / 2f, pill);
            float ty = h / 2f - (text.descent() + text.ascent()) / 2f;
            for (int i = 0; i < n; i++) {
                float d = Math.abs(pos - i);
                c.drawText(labels[i], seg * i + seg / 2f, ty, d < 0.5f ? textOn : text);
            }
        }

        @Override
        public boolean onTouchEvent(MotionEvent e) {
            if (e.getActionMasked() == MotionEvent.ACTION_DOWN) {
                return true;
            }
            if (e.getActionMasked() == MotionEvent.ACTION_UP && getWidth() > 0) {
                int i = Math.max(0, Math.min(labels.length - 1, (int) (e.getX() / (getWidth() / (float) labels.length))));
                select(i);
                performClick();
                return true;
            }
            return super.onTouchEvent(e);
        }

        @Override
        public boolean performClick() {
            return super.performClick();
        }

        void select(int i) {
            if (i == selected) {
                return;
            }
            selected = i;
            if (anim != null) {
                anim.cancel();
            }
            if (!VeloMotion.enabled(getContext())) {
                pos = i;
                invalidate();
            } else {
                anim = ValueAnimator.ofFloat(pos, i);
                anim.setDuration(260L);
                anim.setInterpolator(VeloMotion.EMPHASIZED);
                anim.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
                    @Override
                    public void onAnimationUpdate(ValueAnimator a) {
                        pos = ((Float) a.getAnimatedValue()).floatValue();
                        invalidate();
                    }
                });
                anim.start();
            }
            if (listener != null) {
                listener.onSelect(i);
            }
        }
    }

    // ================================================================== Slider

    static final class Slider extends View {
        interface Listener {
            void onValue(int value, boolean finished);
        }

        private final int max;
        private final boolean bipolar;
        private final float density;
        private final Paint track = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint thumb = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint ring = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint glow = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint tick = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF tr = new RectF();
        private final RectF fr = new RectF();
        private int value;
        boolean dragging;
        Listener listener;

        Slider(Context ctx, boolean dark, int max, boolean bipolar) {
            super(ctx);
            this.max = Math.max(1, max);
            this.bipolar = bipolar;
            density = ctx.getResources().getDisplayMetrics().density;
            track.setColor(dark ? 0xFF2A2D3B : 0xFFDDE0EA);
            thumb.setColor(0xFFFFFFFF);
            ring.setStyle(Paint.Style.STROKE);
            ring.setStrokeWidth(2.6f * density);
            glow.setColor(dark ? 0x447C5CFF : 0x337C5CFF);
            tick.setColor(dark ? 0x66FFFFFF : 0x55000000);
        }

        void setValue(int v) {
            int nv = Math.max(0, Math.min(max, v));
            if (nv != value) {
                value = nv;
                invalidate();
            }
        }

        private float pad() {
            return 13f * density;
        }

        @Override
        protected void onSizeChanged(int w, int h, int ow, int oh) {
            super.onSizeChanged(w, h, ow, oh);
            float th = 6f * density;
            tr.set(pad(), h / 2f - th / 2f, w - pad(), h / 2f + th / 2f);
            fill.setShader(new LinearGradient(pad(), 0, w - pad(), 0, new int[]{COL_VIOLET, COL_BLUE, COL_TEAL}, null,
                    Shader.TileMode.CLAMP));
            ring.setShader(new LinearGradient(pad(), 0, w - pad(), 0, COL_VIOLET, COL_TEAL, Shader.TileMode.CLAMP));
        }

        @Override
        protected void onDraw(Canvas c) {
            if (tr.width() <= 0f) {
                return;
            }
            float r = tr.height() / 2f;
            c.drawRoundRect(tr, r, r, track);
            float x = tr.left + tr.width() * value / max;
            if (bipolar) {
                float mid = tr.centerX();
                fr.set(Math.min(mid, x), tr.top, Math.max(mid, x), tr.bottom);
                c.drawRect(mid - 0.75f * density, tr.top - 3f * density, mid + 0.75f * density,
                        tr.bottom + 3f * density, tick);
            } else {
                fr.set(tr.left, tr.top, x, tr.bottom);
            }
            if (fr.width() > 0.5f) {
                c.drawRoundRect(fr, r, r, fill);
            }
            float cy = tr.centerY();
            if (dragging) {
                c.drawCircle(x, cy, 17f * density, glow);
            }
            c.drawCircle(x, cy, 9.5f * density, thumb);
            c.drawCircle(x, cy, 9.5f * density, ring);
        }

        @Override
        public boolean onTouchEvent(MotionEvent e) {
            if (tr.width() <= 0f) {
                return false;
            }
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    disallowParent(this);
                    dragging = true;
                    track(e.getX(), false);
                    return true;
                case MotionEvent.ACTION_MOVE:
                    track(e.getX(), false);
                    return true;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    dragging = false;
                    track(e.getX(), true);
                    invalidate();
                    return true;
                default:
                    return super.onTouchEvent(e);
            }
        }

        private void track(float x, boolean finished) {
            int v = Math.round((x - tr.left) / tr.width() * max);
            v = Math.max(0, Math.min(max, v));
            boolean changed = v != value;
            value = v;
            invalidate();
            if ((changed || finished) && listener != null) {
                listener.onValue(v, finished);
            }
        }
    }

    // ================================================================== XEQ Preset Card

    static final class PresetCard extends View {
        private final boolean dark;
        private final String name;
        private final String tag;
        private final float density;
        private final float[] curve = new float[10];
        private final Paint bg = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint border = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint line = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint area = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint namePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint tagPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF rect = new RectF();
        private final Path path = new Path();
        private final Path fillPath = new Path();
        private boolean sel;
        private boolean enabled = true;

        PresetCard(Context ctx, boolean dark, String name, String tag, float[] gains) {
            super(ctx);
            this.dark = dark;
            this.name = name;
            this.tag = tag;
            density = ctx.getResources().getDisplayMetrics().density;
            if (gains != null && gains.length == 10) {
                System.arraycopy(gains, 0, curve, 0, 10);
            }
            border.setStyle(Paint.Style.STROKE);
            line.setStyle(Paint.Style.STROKE);
            line.setStrokeWidth(2f * density);
            line.setStrokeCap(Paint.Cap.ROUND);
            float sp = ctx.getResources().getDisplayMetrics().scaledDensity;
            namePaint.setTextSize(12f * sp);
            namePaint.setTypeface(VeloTheme.medium());
            tagPaint.setTextSize(9f * sp);
            tagPaint.setTypeface(VeloTheme.medium());
            tagPaint.setLetterSpacing(0.08f);
            setContentDescription(name);
        }

        void setCurve(float[] gains) {
            if (gains != null && gains.length == 10) {
                System.arraycopy(gains, 0, curve, 0, 10);
                rebuild(getWidth(), getHeight());
                invalidate();
            }
        }

        void setSelectedCard(boolean s, boolean en) {
            if (s != sel || en != enabled) {
                sel = s;
                enabled = en;
                style();
                invalidate();
            }
        }

        private void style() {
            int w = Math.max(1, getWidth());
            if (sel) {
                bg.setShader(new LinearGradient(0, 0, w, getHeight(),
                        dark ? 0xFF2A2152 : 0xFFEDE7FF, dark ? 0xFF123842 : 0xFFDDF8F4, Shader.TileMode.CLAMP));
                border.setShader(new LinearGradient(0, 0, w, 0, COL_VIOLET, COL_TEAL, Shader.TileMode.CLAMP));
                border.setStrokeWidth(1.8f * density);
                border.setAlpha(enabled ? 255 : 140);
            } else {
                bg.setShader(null);
                bg.setColor(VeloGlass.pick(getContext(), dark ? 0x8C0A0E22 : 0x99FFFFFF,
                        dark ? 0xFF181A24 : 0xFFF5F6FB));
                border.setShader(null);
                border.setColor(dark ? 0x1AFFFFFF : 0x14000000);
                border.setStrokeWidth(1f * density);
            }
            namePaint.setColor(dark ? 0xFFECEDF4 : 0xFF17191F);
            tagPaint.setColor(sel ? (dark ? 0xFF7FF0E6 : 0xFF00897F) : (dark ? 0xFF8C92A6 : 0xFF7A8094));
        }

        @Override
        protected void onSizeChanged(int w, int h, int ow, int oh) {
            super.onSizeChanged(w, h, ow, oh);
            float in = density;
            rect.set(in, in, w - in, h - in);
            line.setShader(new LinearGradient(0, 0, w, 0, new int[]{COL_VIOLET, COL_BLUE, COL_TEAL}, null,
                    Shader.TileMode.CLAMP));
            area.setShader(new LinearGradient(0, h * 0.12f, 0, h * 0.54f, 0x557C5CFF, 0x0000D4C8, Shader.TileMode.CLAMP));
            style();
            rebuild(w, h);
        }

        private void rebuild(int w, int h) {
            if (w <= 0 || h <= 0) {
                return;
            }
            float left = 10f * density;
            float right = w - 10f * density;
            float top = 12f * density;
            float bottom = h * 0.52f;
            float mid = (top + bottom) / 2f;
            float half = (bottom - top) / 2f;
            path.reset();
            fillPath.reset();
            float px = left;
            float py = mid - Math.max(-10f, Math.min(10f, curve[0])) / 10f * half;
            path.moveTo(px, py);
            fillPath.moveTo(px, bottom);
            fillPath.lineTo(px, py);
            for (int i = 1; i < 10; i++) {
                float x = left + (right - left) * i / 9f;
                float y = mid - Math.max(-10f, Math.min(10f, curve[i])) / 10f * half;
                float mx = (px + x) / 2f;
                path.cubicTo(mx, py, mx, y, x, y);
                fillPath.cubicTo(mx, py, mx, y, x, y);
                px = x;
                py = y;
            }
            fillPath.lineTo(right, bottom);
            fillPath.close();
        }

        @Override
        protected void onDraw(Canvas c) {
            float r = 16f * density;
            c.drawRoundRect(rect, r, r, bg);
            c.drawRoundRect(rect, r, r, border);
            int a = enabled || !sel ? 255 : 150;
            area.setAlpha(sel ? a : 120);
            line.setAlpha(sel ? a : 170);
            c.drawPath(fillPath, area);
            c.drawPath(path, line);
            float x = 9f * density;
            c.save();
            c.clipRect(rect.left, rect.top, rect.right - 6f * density, rect.bottom);
            c.drawText(name, x, getHeight() - 23f * density, namePaint);
            c.drawText(tag, x, getHeight() - 9f * density, tagPaint);
            c.restore();
        }
    }

    // ================================================================== Multi-Band XEQ Graphic EQ View (5/10/13/21)

    static final class XeqGraphView extends View {
        interface Listener {
            void onBandChanged(int band, float gainDb, boolean finished);
        }

        private static final int MAX_BANDS = 21;

        private final boolean dark;
        private final float density;
        private final float sp;
        private int bandCount = 10;
        private float maxDb = 10f;
        private String maxScaleTop = "+10";
        private String maxScaleBot = "-10";
        private String activeBubble = "0.0 dB";
        private final float[] base = new float[MAX_BANDS];
        private final float[] eff = new float[MAX_BANDS];
        private final String[] labels = new String[MAX_BANDS];
        private final float[] ptX = new float[MAX_BANDS];
        private final float[] ptY = new float[MAX_BANDS];
        private final float[] effY = new float[MAX_BANDS];
        private boolean enabledDsp = true;
        private int drag = -1;
        Listener listener;

        private final RectF card = new RectF();
        private final RectF bubble = new RectF();
        private final Path curve = new Path();
        private final Path areaPath = new Path();
        private final Path effPath = new Path();
        private final Paint bg = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint border = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint grid = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint zero = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint glowLine = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint mainLine = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint area = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint effLine = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint beam = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint nodeGlow = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint nodeFill = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint nodeRing = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint valPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint freqPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint bubbleBg = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint bubbleText = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint scalePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private LinearGradient beamShader;
        private final Matrix beamMatrix = new Matrix();

        private float padX;
        private float top;
        private float bottom;
        private float zeroY;
        private float half;

        XeqGraphView(Context ctx, boolean dark) {
            super(ctx);
            this.dark = dark;
            density = ctx.getResources().getDisplayMetrics().density;
            sp = ctx.getResources().getDisplayMetrics().scaledDensity;
            for (int i = 0; i < MAX_BANDS; i++) {
                labels[i] = "";
            }
            border.setStyle(Paint.Style.STROKE);
            border.setStrokeWidth(density);
            border.setColor(dark ? 0x1FFFFFFF : 0x14000000);
            grid.setStyle(Paint.Style.STROKE);
            grid.setStrokeWidth(density);
            grid.setColor(dark ? 0x10FFFFFF : 0x0F000000);
            zero.setStyle(Paint.Style.STROKE);
            zero.setStrokeWidth(density);
            zero.setColor(dark ? 0x33FFFFFF : 0x2A000000);
            zero.setPathEffect(new DashPathEffect(new float[]{4f * density, 4f * density}, 0f));
            glowLine.setStyle(Paint.Style.STROKE);
            glowLine.setStrokeWidth(8.5f * density);
            glowLine.setStrokeCap(Paint.Cap.ROUND);
            mainLine.setStyle(Paint.Style.STROKE);
            mainLine.setStrokeWidth(2.6f * density);
            mainLine.setStrokeCap(Paint.Cap.ROUND);
            effLine.setStyle(Paint.Style.STROKE);
            effLine.setStrokeWidth(1.5f * density);
            effLine.setColor(dark ? 0xAA5FF0D8 : 0xAA00A89E);
            effLine.setPathEffect(new DashPathEffect(new float[]{5f * density, 4f * density}, 0f));
            nodeFill.setColor(0xFFFFFFFF);
            nodeRing.setStyle(Paint.Style.STROKE);
            nodeRing.setStrokeWidth(2.2f * density);
            nodeGlow.setColor(0x557C5CFF);
            valPaint.setTextAlign(Paint.Align.CENTER);
            valPaint.setTypeface(VeloTheme.medium());
            freqPaint.setTextAlign(Paint.Align.CENTER);
            freqPaint.setColor(dark ? 0xFF9AA2BC : 0xFF5F6880);
            scalePaint.setTextAlign(Paint.Align.LEFT);
            scalePaint.setTextSize(8.5f * sp);
            scalePaint.setColor(dark ? 0x66FFFFFF : 0x66000000);
            bubbleBg.setColor(dark ? 0xFFF4F2FF : 0xFF1C1B2E);
            bubbleText.setTextAlign(Paint.Align.CENTER);
            bubbleText.setTextSize(11f * sp);
            bubbleText.setTypeface(VeloTheme.medium());
            bubbleText.setColor(dark ? 0xFF1C1B2E : 0xFFFFFFFF);
            setContentDescription("Biểu đồ XEQ đa dải: kéo các điểm lên xuống");
        }

        void setCurves(float[] b, float[] e, String[] lbs, float rangeDb, boolean enabled) {
            if (b == null || b.length < 2) {
                return;
            }
            bandCount = Math.min(MAX_BANDS, b.length);
            maxDb = Math.max(5f, rangeDb);
            int rInt = Math.round(maxDb);
            maxScaleTop = "+" + rInt;
            maxScaleBot = "-" + rInt;
            for (int i = 0; i < bandCount; i++) {
                base[i] = b[i];
                eff[i] = (e != null && i < e.length) ? e[i] : b[i];
                labels[i] = (lbs != null && i < lbs.length && lbs[i] != null) ? lbs[i] : "";
            }
            valPaint.setTextSize((bandCount > 10 ? 8.2f : 9.2f) * sp);
            freqPaint.setTextSize((bandCount > 13 ? 8.0f : (bandCount > 10 ? 8.5f : 9.5f)) * sp);
            enabledDsp = enabled;
            if (drag >= 0 && drag < bandCount) {
                updateBubbleString(drag);
            }
            invalidate();
        }

        private void updateBubbleString(int idx) {
            activeBubble = labels[idx] + " Hz \u2022 " + DB_TENTH_BUBBLES[dbIndex(base[idx])];
        }

        @Override
        protected void onSizeChanged(int w, int h, int ow, int oh) {
            super.onSizeChanged(w, h, ow, oh);
            padX = 22f * density;
            top = 34f * density;
            bottom = h - 30f * density;
            zeroY = (top + bottom) / 2f;
            half = Math.max(4f, (bottom - top) / 2f);
            card.set(0.5f * density, 0.5f * density, w - 0.5f * density, h - 0.5f * density);
            int seen = VeloGlass.pick(getContext(), 0xA6000000, 0xFF000000); // on glass the picture shows through
            bg.setShader(new LinearGradient(0, 0, 0, h, seen | (dark ? 0x121528 : 0xF7F7FE),
                    seen | (dark ? 0x0B0D17 : 0xEEF1FA), Shader.TileMode.CLAMP));
            int[] grad = {COL_VIOLET, COL_BLUE, COL_TEAL};
            mainLine.setShader(new LinearGradient(padX, 0, w - padX, 0, grad, null, Shader.TileMode.CLAMP));
            glowLine.setShader(new LinearGradient(padX, 0, w - padX, 0,
                    new int[]{0x447C5CFF, 0x443D8BFF, 0x4400D4C8}, null, Shader.TileMode.CLAMP));
            nodeRing.setShader(new LinearGradient(padX, 0, w - padX, 0, grad, null, Shader.TileMode.CLAMP));
            area.setShader(new LinearGradient(0, top, 0, bottom, dark ? 0x667C5CFF : 0x447C5CFF, 0x0000D4C8,
                    Shader.TileMode.CLAMP));
            beamShader = new LinearGradient(0, 0, 0, h, 0x997C5CFF, 0x0000D4C8, Shader.TileMode.CLAMP);
            beam.setShader(beamShader);
        }

        @Override
        protected void onDraw(Canvas c) {
            int w = getWidth();
            int h = getHeight();
            if (w <= 0 || h <= 0 || bandCount < 2) {
                return;
            }
            float r = 18f * density;
            c.drawRoundRect(card, r, r, bg);
            c.drawRoundRect(card, r, r, border);

            float usable = w - 2f * padX;
            int denom = bandCount - 1;
            for (int i = 0; i < bandCount; i++) {
                ptX[i] = padX + usable * i / denom;
                float clampedBase = Math.max(-maxDb, Math.min(maxDb, base[i]));
                float clampedEff = Math.max(-maxDb, Math.min(maxDb, eff[i]));
                ptY[i] = zeroY - (clampedBase / maxDb) * half;
                effY[i] = zeroY - (clampedEff / maxDb) * half;
            }

            for (int k = -2; k <= 2; k++) {
                if (k == 0) continue;
                float y = zeroY - (k * 0.5f) * half;
                c.drawLine(padX - 10f * density, y, w - padX + 10f * density, y, grid);
            }
            c.drawLine(padX - 10f * density, zeroY, w - padX + 10f * density, zeroY, zero);
            c.drawText(maxScaleTop, 5f * density, top + 3f * density, scalePaint);
            c.drawText(maxScaleBot, 5f * density, bottom - 1f * density, scalePaint);

            int gridStride = bandCount > 13 ? 2 : 1;
            for (int i = 0; i < bandCount; i += gridStride) {
                c.drawLine(ptX[i], top - 6f * density, ptX[i], bottom + 6f * density, grid);
            }

            curve.reset();
            areaPath.reset();
            effPath.reset();
            curve.moveTo(ptX[0], ptY[0]);
            areaPath.moveTo(ptX[0], zeroY);
            areaPath.lineTo(ptX[0], ptY[0]);
            effPath.moveTo(ptX[0], effY[0]);
            for (int i = 1; i < bandCount; i++) {
                float mx = (ptX[i - 1] + ptX[i]) * 0.5f;
                curve.cubicTo(mx, ptY[i - 1], mx, ptY[i], ptX[i], ptY[i]);
                areaPath.cubicTo(mx, ptY[i - 1], mx, ptY[i], ptX[i], ptY[i]);
                effPath.cubicTo(mx, effY[i - 1], mx, effY[i], ptX[i], effY[i]);
            }
            areaPath.lineTo(ptX[bandCount - 1], zeroY);
            areaPath.close();

            int alpha = enabledDsp ? 255 : 90;
            area.setAlpha(alpha);
            glowLine.setAlpha(alpha);
            mainLine.setAlpha(alpha);
            effLine.setAlpha(enabledDsp ? 175 : 50);
            c.drawPath(areaPath, area);
            c.drawPath(effPath, effLine);
            c.drawPath(curve, glowLine);
            c.drawPath(curve, mainLine);

            if (drag >= 0 && drag < bandCount && beamShader != null) {
                beamMatrix.setTranslate(0f, ptY[drag]);
                beamShader.setLocalMatrix(beamMatrix);
                c.drawRect(ptX[drag] - 8f * density, ptY[drag], ptX[drag] + 8f * density,
                        bottom + 6f * density, beam);
            }

            float nodeR = (bandCount > 13 ? 4.2f : 5.4f) * density;
            int labelStride = bandCount > 13 ? 2 : 1;
            int valStride = bandCount > 13 ? 3 : (bandCount > 10 ? 2 : 1);
            for (int i = 0; i < bandCount; i++) {
                boolean active = i == drag;
                if (active) {
                    c.drawCircle(ptX[i], ptY[i], 14f * density, nodeGlow);
                }
                float nr = active ? nodeR * 1.38f : nodeR;
                nodeRing.setAlpha(alpha);
                c.drawCircle(ptX[i], ptY[i], nr, nodeFill);
                c.drawCircle(ptX[i], ptY[i], nr, nodeRing);
                if (!active && (i % valStride == 0 || i == bandCount - 1)) {
                    valPaint.setColor(Math.abs(base[i]) >= maxDb * 0.88f ? COL_AMBER
                            : enabledDsp ? (dark ? 0xFF8FF0E6 : 0xFF00897F) : (dark ? 0x66FFFFFF : 0x66000000));
                    c.drawText(DB_TENTH_LABELS[dbIndex(base[i])], ptX[i], 16f * density, valPaint);
                }
                if (i % labelStride == 0 || i == bandCount - 1) {
                    c.drawText(labels[i], ptX[i], h - 10f * density, freqPaint);
                }
            }

            if (drag >= 0 && drag < bandCount) {
                float tw = bubbleText.measureText(activeBubble);
                float bw = tw + 16f * density;
                float bh = 22f * density;
                float bx = Math.max(4f * density, Math.min(w - bw - 4f * density, ptX[drag] - bw / 2f));
                float by = Math.max(4f * density, ptY[drag] - nodeR * 2f - bh - 6f * density);
                bubble.set(bx, by, bx + bw, by + bh);
                c.drawRoundRect(bubble, bh / 2f, bh / 2f, bubbleBg);
                c.drawText(activeBubble, bubble.centerX(),
                        bubble.centerY() - (bubbleText.descent() + bubbleText.ascent()) / 2f, bubbleText);
            }
        }

        @Override
        public boolean onTouchEvent(MotionEvent ev) {
            if (getWidth() <= 0 || bandCount < 2) {
                return false;
            }
            switch (ev.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    disallowParent(this);
                    drag = nearest(ev.getX());
                    apply(ev.getY(), false);
                    return true;
                case MotionEvent.ACTION_MOVE:
                    if (drag >= 0) {
                        apply(ev.getY(), false);
                    }
                    return true;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    if (drag >= 0) {
                        apply(ev.getY(), true);
                        drag = -1;
                        invalidate();
                    }
                    return true;
                default:
                    return super.onTouchEvent(ev);
            }
        }

        private int nearest(float x) {
            int best = 0;
            float bd = Float.MAX_VALUE;
            for (int i = 0; i < bandCount; i++) {
                float d = Math.abs(ptX[i] - x);
                if (d < bd) {
                    bd = d;
                    best = i;
                }
            }
            return best;
        }

        private void apply(float y, boolean finished) {
            if (drag < 0 || drag >= bandCount) {
                return;
            }
            float db = VeloAudioDsp.clampGain((zeroY - y) / half * maxDb, maxDb);
            if (Math.abs(base[drag] - db) > 0.01f || finished) {
                base[drag] = db;
                updateBubbleString(drag);
                invalidate();
                if (listener != null) {
                    listener.onBandChanged(drag, db, finished);
                }
            }
        }
    }

    // ================================================================== XEQ 4-Band Biquad PEQ Curve View

    static final class XeqPeqCurveView extends View {
        interface Listener {
            void onNodeDragged(int bandIdx, float freqHz, float gainDb, boolean finished);

            void onNodeSelected(int bandIdx);
        }

        private static final int SAMPLES = 96;
        private static final double LOG_SPAN = Math.log(1000.0d); // log(20000 / 20)

        private final boolean dark;
        private final float density;
        private final float[] sampleFreqs = new float[SAMPLES];
        private final float[] sampleDb = new float[SAMPLES];
        private final float[] nodeFreq = {62.5f, 400f, 2520f, 12699f};
        private final float[] nodeGain = new float[4];
        private final float[] nodeX = new float[4];
        private final float[] nodeY = new float[4];
        private float maxDb = 10f;
        private String scaleTop = "+10";
        private String scaleBot = "-10";
        private String activeBubble = "";
        private int selectedBand = 0;
        private int drag = -1;
        private boolean enabledDsp = true;
        Listener listener;

        private final RectF card = new RectF();
        private final RectF bubble = new RectF();
        private final Path curve = new Path();
        private final Path fill = new Path();
        private final Paint bg = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint border = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint grid = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint zero = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint line = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint glow = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint area = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint nodePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint nodeRing = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint tagPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint axisPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint bubbleBg = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint bubbleText = new Paint(Paint.ANTI_ALIAS_FLAG);

        private float left;
        private float right;
        private float top;
        private float bottom;
        private float zeroY;
        private float half;

        XeqPeqCurveView(Context ctx, boolean dark) {
            super(ctx);
            this.dark = dark;
            density = ctx.getResources().getDisplayMetrics().density;
            float sp = ctx.getResources().getDisplayMetrics().scaledDensity;
            for (int i = 0; i < SAMPLES; i++) {
                sampleFreqs[i] = (float) (20.0d * Math.pow(1000.0d, i / (double) (SAMPLES - 1)));
            }
            border.setStyle(Paint.Style.STROKE);
            border.setStrokeWidth(density);
            border.setColor(dark ? 0x1FFFFFFF : 0x14000000);
            grid.setStyle(Paint.Style.STROKE);
            grid.setStrokeWidth(0.8f * density);
            grid.setColor(dark ? 0x14FFFFFF : 0x10000000);
            zero.setStyle(Paint.Style.STROKE);
            zero.setStrokeWidth(density);
            zero.setColor(dark ? 0x36FFFFFF : 0x2A000000);
            line.setStyle(Paint.Style.STROKE);
            line.setStrokeWidth(2.6f * density);
            line.setStrokeCap(Paint.Cap.ROUND);
            glow.setStyle(Paint.Style.STROKE);
            glow.setStrokeWidth(8f * density);
            glow.setStrokeCap(Paint.Cap.ROUND);
            nodeRing.setStyle(Paint.Style.STROKE);
            nodeRing.setStrokeWidth(2.2f * density);
            nodeRing.setColor(0xFFFFFFFF);
            tagPaint.setTextAlign(Paint.Align.CENTER);
            tagPaint.setTextSize(8.5f * sp);
            tagPaint.setTypeface(VeloTheme.medium());
            tagPaint.setColor(0xFFFFFFFF);
            axisPaint.setTextAlign(Paint.Align.CENTER);
            axisPaint.setTextSize(8.2f * sp);
            axisPaint.setColor(dark ? 0xFF9AA2BC : 0xFF5F6880);
            bubbleBg.setColor(dark ? 0xFFF4F2FF : 0xFF1C1B2E);
            bubbleText.setTextAlign(Paint.Align.CENTER);
            bubbleText.setTextSize(10.8f * sp);
            bubbleText.setTypeface(VeloTheme.medium());
            bubbleText.setColor(dark ? 0xFF1C1B2E : 0xFFFFFFFF);
            setContentDescription("Đồ thị PEQ 4 tầng XEQ");
        }

        void setState(VeloAudioDsp.PeqParams peq, float rangeDb, int selected, boolean enabled, float dryMixPct) {
            maxDb = Math.max(5f, rangeDb);
            int rInt = Math.round(maxDb);
            scaleTop = "+" + rInt;
            scaleBot = "-" + rInt;
            selectedBand = Math.max(0, Math.min(3, selected));
            enabledDsp = enabled;
            for (int i = 0; i < 4; i++) {
                nodeFreq[i] = peq.bandFreq(i);
                nodeGain[i] = Math.max(-maxDb, Math.min(maxDb, peq.bandGain(i)));
            }
            VeloAudioDsp.Biquad[] bq = VeloAudioDsp.buildPeqBiquads(peq, 48000f, maxDb);
            float wet = 1.0f - (Math.max(0f, Math.min(100f, dryMixPct)) / 100f);
            for (int i = 0; i < SAMPLES; i++) {
                sampleDb[i] = VeloAudioDsp.evalPeqDbAt(bq, sampleFreqs[i], maxDb) * wet;
            }
            if (drag >= 0) {
                activeBubble = PEQ_NODE_TAGS[drag] + " \u2022 " + formatHz(nodeFreq[drag])
                        + " \u2022 " + DB_TENTH_BUBBLES[dbIndex(nodeGain[drag])];
            }
            invalidate();
        }

        private float freqToX(float hz) {
            float f = Math.max(20f, Math.min(20000f, hz));
            return left + (float) (Math.log(f / 20.0d) / LOG_SPAN) * (right - left);
        }

        private float xToFreq(float x) {
            float t = Math.max(0f, Math.min(1f, (x - left) / Math.max(1f, right - left)));
            return (float) (20.0d * Math.pow(1000.0d, t));
        }

        private float dbToY(float db) {
            float c = Math.max(-maxDb, Math.min(maxDb, db));
            return zeroY - (c / maxDb) * half;
        }

        @Override
        protected void onSizeChanged(int w, int h, int ow, int oh) {
            super.onSizeChanged(w, h, ow, oh);
            left = 24f * density;
            right = w - 16f * density;
            top = 24f * density;
            bottom = h - 24f * density;
            zeroY = (top + bottom) / 2f;
            half = Math.max(4f, (bottom - top) / 2f);
            card.set(0.5f * density, 0.5f * density, w - 0.5f * density, h - 0.5f * density);
            int seen = VeloGlass.pick(getContext(), 0xA6000000, 0xFF000000); // on glass the picture shows through
            bg.setShader(new LinearGradient(0, 0, 0, h, seen | (dark ? 0x121528 : 0xF7F7FE),
                    seen | (dark ? 0x0B0D17 : 0xEEF1FA), Shader.TileMode.CLAMP));
            int[] grad = {COL_RED, COL_AMBER, COL_TEAL, COL_VIOLET};
            line.setShader(new LinearGradient(left, 0, right, 0, grad, null, Shader.TileMode.CLAMP));
            glow.setShader(new LinearGradient(left, 0, right, 0,
                    new int[]{0x44FF6B81, 0x44FFB86B, 0x4400D4C8, 0x447C5CFF}, null, Shader.TileMode.CLAMP));
            area.setShader(new LinearGradient(0, top, 0, bottom, dark ? 0x557C5CFF : 0x387C5CFF, 0x0000D4C8,
                    Shader.TileMode.CLAMP));
        }

        @Override
        protected void onDraw(Canvas c) {
            int w = getWidth();
            int h = getHeight();
            if (w <= 0 || h <= 0) {
                return;
            }
            float r = 18f * density;
            c.drawRoundRect(card, r, r, bg);
            c.drawRoundRect(card, r, r, border);

            c.drawLine(left, top, right, top, grid);
            c.drawLine(left, zeroY - half * 0.5f, right, zeroY - half * 0.5f, grid);
            c.drawLine(left, zeroY + half * 0.5f, right, zeroY + half * 0.5f, grid);
            c.drawLine(left, bottom, right, bottom, grid);
            c.drawLine(left, zeroY, right, zeroY, zero);
            c.drawText(scaleTop, 12f * density, top + 4f * density, axisPaint);
            c.drawText(scaleBot, 12f * density, bottom, axisPaint);

            for (int i = 0; i < PEQ_AXIS_FREQS.length; i++) {
                float gx = freqToX(PEQ_AXIS_FREQS[i]);
                c.drawLine(gx, top, gx, bottom, grid);
                c.drawText(PEQ_AXIS_LABELS[i], gx, h - 8f * density, axisPaint);
            }

            curve.reset();
            fill.reset();
            float x0 = freqToX(sampleFreqs[0]);
            float y0 = dbToY(sampleDb[0]);
            curve.moveTo(x0, y0);
            fill.moveTo(x0, zeroY);
            fill.lineTo(x0, y0);
            for (int i = 1; i < SAMPLES; i++) {
                float x = freqToX(sampleFreqs[i]);
                float y = dbToY(sampleDb[i]);
                curve.lineTo(x, y);
                fill.lineTo(x, y);
            }
            fill.lineTo(freqToX(sampleFreqs[SAMPLES - 1]), zeroY);
            fill.close();

            int alpha = enabledDsp ? 255 : 95;
            area.setAlpha(alpha);
            glow.setAlpha(alpha);
            line.setAlpha(alpha);
            c.drawPath(fill, area);
            c.drawPath(curve, glow);
            c.drawPath(curve, line);

            for (int i = 0; i < 4; i++) {
                nodeX[i] = freqToX(nodeFreq[i]);
                nodeY[i] = dbToY(nodeGain[i]);
                boolean sel = i == selectedBand;
                float nr = (sel ? 10.5f : 8.2f) * density;
                nodePaint.setColor(PEQ_NODE_COLORS[i]);
                nodePaint.setAlpha(alpha);
                c.drawCircle(nodeX[i], nodeY[i], nr, nodePaint);
                if (sel) {
                    c.drawCircle(nodeX[i], nodeY[i], nr, nodeRing);
                }
                c.drawText(PEQ_NODE_TAGS[i], nodeX[i],
                        nodeY[i] - (tagPaint.descent() + tagPaint.ascent()) / 2f, tagPaint);
            }

            if (drag >= 0 && !activeBubble.isEmpty()) {
                float tw = bubbleText.measureText(activeBubble);
                float bw = tw + 16f * density;
                float bh = 21f * density;
                float bx = Math.max(4f * density, Math.min(w - bw - 4f * density, nodeX[drag] - bw / 2f));
                float by = Math.max(4f * density, nodeY[drag] - 16f * density - bh);
                bubble.set(bx, by, bx + bw, by + bh);
                c.drawRoundRect(bubble, bh / 2f, bh / 2f, bubbleBg);
                c.drawText(activeBubble, bubble.centerX(),
                        bubble.centerY() - (bubbleText.descent() + bubbleText.ascent()) / 2f, bubbleText);
            }
        }

        @Override
        public boolean onTouchEvent(MotionEvent ev) {
            if (right <= left) {
                return false;
            }
            switch (ev.getActionMasked()) {
                case MotionEvent.ACTION_DOWN: {
                    disallowParent(this);
                    int best = 0;
                    float bd = Float.MAX_VALUE;
                    for (int i = 0; i < 4; i++) {
                        float dx = ev.getX() - nodeX[i];
                        float dy = ev.getY() - nodeY[i];
                        float d = dx * dx + dy * dy;
                        if (d < bd) {
                            bd = d;
                            best = i;
                        }
                    }
                    drag = best;
                    selectedBand = best;
                    if (listener != null) {
                        listener.onNodeSelected(best);
                    }
                    applyDrag(ev.getX(), ev.getY(), false);
                    return true;
                }
                case MotionEvent.ACTION_MOVE:
                    if (drag >= 0) {
                        applyDrag(ev.getX(), ev.getY(), false);
                    }
                    return true;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    if (drag >= 0) {
                        applyDrag(ev.getX(), ev.getY(), true);
                        drag = -1;
                        invalidate();
                    }
                    return true;
                default:
                    return super.onTouchEvent(ev);
            }
        }

        private void applyDrag(float x, float y, boolean finished) {
            if (drag < 0 || drag > 3) {
                return;
            }
            float lo = VeloAudioDsp.PEQ_FREQ_BOUNDS[drag][0];
            float hi = VeloAudioDsp.PEQ_FREQ_BOUNDS[drag][1];
            float freq = Math.max(lo, Math.min(hi, xToFreq(x)));
            float db = VeloAudioDsp.clampGain((zeroY - y) / half * maxDb, maxDb);
            nodeFreq[drag] = freq;
            nodeGain[drag] = db;
            activeBubble = PEQ_NODE_TAGS[drag] + " \u2022 " + formatHz(freq) + " \u2022 " + DB_TENTH_BUBBLES[dbIndex(db)];
            if (listener != null) {
                listener.onNodeDragged(drag, freq, db, finished);
            }
        }
    }
}
