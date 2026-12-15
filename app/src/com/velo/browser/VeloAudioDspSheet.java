package com.velo.browser;

import android.animation.ValueAnimator;
import android.app.Activity;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.DashPathEffect;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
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
 * 1.2.3 "Âm thanh Velo" studio sheet (XDPER 10-band DSP), redesigned in Velo's aurora style:
 * <ul>
 *   <li>Hero: a sound orb that pulses while the engine runs, gradient title, live status chips and a glowing
 *   power switch.</li>
 *   <li>Sliding segmented tabs: Cân bằng (preset carousel with curve previews + the Aurora EQ: drag the light
 *   points on the curve), Âm trầm (bass meter, engine tiles, punch), Không gian (3D surround, mode cards,
 *   intensity, detail tiles), Tinh chỉnh (speaker profile, pre-gain, reset).</li>
 * </ul>
 * Every custom view draws without allocating in {@code onDraw}; dragging updates the picture at once and
 * applies the DSP at most every 70 ms (the final value on release).
 */
public final class VeloAudioDspSheet {

    private static final int COL_VIOLET = 0xFF7C5CFF;
    private static final int COL_TEAL = 0xFF00D4C8;
    private static final int COL_BLUE = 0xFF3D8BFF;
    private static final int COL_AMBER = 0xFFFFB86B;
    private static final int COL_RED = 0xFFFF6B81;
    private static final long APPLY_THROTTLE_MS = 70L;

    // Pre-built [-15.0 .. +15.0] labels in 0.5 dB steps (61 entries) for zero-allocation onDraw
    private static final String[] DB_STEP_LABELS = new String[61];
    private static final String[] DB_STEP_BUBBLES = new String[61];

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
            DB_STEP_BUBBLES[i] = (Math.abs(v) < 0.01f ? "0" : String.format(Locale.ROOT, "%+.1f", v)) + " dB";
        }
    }

    static int stepIndex(float db) {
        return Math.max(0, Math.min(60, Math.round(db * 2f) + 30));
    }

    private VeloAudioDspSheet() {
    }

    public static void show(final Activity act, final boolean incognito, final Runnable onChanged) {
        if (act == null || act.isFinishing()) {
            return;
        }
        new Studio(act, incognito, onChanged).show();
    }

    // ================================================================== the studio

    private static final class Studio {
        final Activity act;
        final boolean incognito;
        final boolean dark;
        final Runnable onChanged;
        final String detectedProfile;
        VeloAudioDsp.State st;
        final Handler main = new Handler(Looper.getMainLooper());
        boolean applyPending;
        boolean syncing;
        int activeTab;

        VeloSheet sheet;
        VeloAssistantFx.Orb heroOrb;
        TextView heroSub;
        TextView statPreset;
        TextView statBass;
        TextView statSpace;
        TextView statProfile;
        GlowSwitch master;
        SegmentBar tabs;
        LinearLayout[] pages = new LinearLayout[4];
        ScrollView scroll;
        PresetCard[] presetCards;
        AuroraEq eq;
        TextView bassBig;
        Tile tBassEnh;
        Tile tDynBass;
        Tile tAdapt;
        Tile tSub;
        Tile tWoofer;
        Slider punch;
        TextView punchVal;
        Tile tSurround;
        ModeCard[] modes = new ModeCard[3];
        Slider surroundAmt;
        TextView surroundVal;
        Tile tAir;
        Tile tVocal;
        Tile tWide;
        Tile tLoud;
        ModeCard[] profiles = new ModeCard[3];
        Slider preamp;
        TextView preampVal;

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
            this.detectedProfile = VeloAudioDsp.getDetectedProfile();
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

        /** Picture now; DSP now ({@code immediate}) or at most every {@link #APPLY_THROTTLE_MS}. */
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

            tabs = new SegmentBar(act, dark, new String[]{"Cân bằng", "Âm trầm", "Không gian", "Tinh chỉnh"});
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
            int screenH = act.getResources().getDisplayMetrics().heightPixels;
            int screenW = act.getResources().getDisplayMetrics().widthPixels;
            boolean landscape = screenW > screenH;
            // landscape (fullscreen video): the hero drops its stat row and the pages get 42 % of the height
            int maxScrollH = Math.round(screenH * (landscape ? 0.42f : 0.56f));
            root.addView(scroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, maxScrollH));

            buildEqPage(pages[0]);
            buildBassPage(pages[1]);
            buildSpacePage(pages[2]);
            buildTunePage(pages[3]);
            refresh();
            sheet.show();
        }

        // ---------------------------------------------------------------- hero

        View buildHero() {
            LinearLayout hero = new LinearLayout(act);
            hero.setOrientation(LinearLayout.VERTICAL);
            hero.setPadding(dp(12), dp(12), dp(14), dp(12));
            hero.setBackground(new VeloAssistantFx.Aurora(act, dark ? 0xFF12131E : 0xFFF7F6FF, dark, 22f,
                    VeloAssistantFx.PALETTE_SOUND));

            LinearLayout top = new LinearLayout(act);
            top.setOrientation(LinearLayout.HORIZONTAL);
            top.setGravity(Gravity.CENTER_VERTICAL);
            heroOrb = new VeloAssistantFx.Orb(act, VeloAssistantFx.PALETTE_SOUND, false);
            heroOrb.setContentDescription("Bật hoặc tắt chỉnh âm");
            heroOrb.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    toggleMaster();
                }
            });
            top.addView(heroOrb, new LinearLayout.LayoutParams(dp(56), dp(56)));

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
            heroSub.setEllipsize(android.text.TextUtils.TruncateAt.END);
            col.addView(heroSub);
            top.addView(col, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            master = new GlowSwitch(act, dark, true);
            master.setContentDescription("Công tắc chỉnh âm");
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
            statPreset = stat();
            statBass = stat();
            statSpace = stat();
            statProfile = stat();
            stats.addView(statPreset);
            stats.addView(statBass);
            stats.addView(statSpace);
            stats.addView(statProfile);
            hs.addView(stats);
            LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            slp.topMargin = dp(10);
            hero.addView(hs, slp);
            {
                android.util.DisplayMetrics dm = act.getResources().getDisplayMetrics();
                if (dm.widthPixels > dm.heightPixels) {
                    hs.setVisibility(View.GONE);
                }
            }
            return hero;
        }

        TextView stat() {
            TextView t = VeloTheme.text(act, "", 11.5f, fg(), true);
            t.setPadding(dp(10), dp(5), dp(10), dp(5));
            t.setBackground(VeloTheme.rounded(act, dark ? 0x26FFFFFF : 0xB3FFFFFF, 99f, 1,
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
            Toast.makeText(act, st.enabled ? "Đã bật Âm thanh Velo" : "Đã tắt chỉnh âm", Toast.LENGTH_SHORT).show();
        }

        // ---------------------------------------------------------------- pages

        TextView heading(LinearLayout page, String title, String hint) {
            LinearLayout row = new LinearLayout(act);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(dp(2), dp(8), dp(2), dp(8));
            row.addView(VeloTheme.text(act, title, 14f, fg(), true),
                    new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            TextView h = null;
            if (hint != null) {
                h = VeloTheme.text(act, hint, 11.5f, fg2(), false);
                row.addView(h);
            }
            page.addView(row);
            return h;
        }

        void buildEqPage(LinearLayout page) {
            LinearLayout row = new LinearLayout(act);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(dp(2), dp(2), dp(2), dp(8));
            row.addView(VeloTheme.text(act, "Chế độ âm thanh", 14f, fg(), true),
                    new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            TextView flat = VeloTheme.text(act, "Về 0 dB", 12f, dark ? 0xFF7FF0E6 : 0xFF00897F, true);
            flat.setPadding(dp(12), dp(5), dp(12), dp(5));
            flat.setBackground(VeloTheme.ripple(act, dark ? 0x2200D4C8 : 0x1600A89E, 99f, dark));
            flat.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    st.enabled = true;
                    st.preset = "custom";
                    Arrays.fill(st.customGains, 0f);
                    commit(true);
                }
            });
            row.addView(flat);
            page.addView(row);

            HorizontalScrollView hs = new HorizontalScrollView(act);
            hs.setHorizontalScrollBarEnabled(false);
            hs.setClipToPadding(false);
            LinearLayout strip = new LinearLayout(act);
            strip.setOrientation(LinearLayout.HORIZONTAL);
            strip.setPadding(0, dp(2), 0, dp(4));
            String prof = VeloAudioDsp.resolveProfile(st, detectedProfile);
            presetCards = new PresetCard[VeloAudioDsp.PRESET_IDS.length];
            for (int i = 0; i < presetCards.length; i++) {
                final String pid = VeloAudioDsp.PRESET_IDS[i];
                PresetCard pc = new PresetCard(act, dark, VeloAudioDsp.PRESET_NAMES[i], VeloAudioDsp.PRESET_TAGS[i],
                        "custom".equals(pid) ? st.customGains : VeloAudioDsp.presetCurve(prof, pid), i);
                pc.setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        st.enabled = true;
                        st.preset = pid;
                        if (!"custom".equals(pid)) {
                            st.customGains = VeloAudioDsp.presetCurve(VeloAudioDsp.resolveProfile(st, detectedProfile), pid);
                        }
                        commit(true);
                    }
                });
                VeloMotion.pressFeedback(pc);
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(92), dp(96));
                lp.rightMargin = dp(8);
                strip.addView(pc, lp);
                presetCards[i] = pc;
            }
            hs.addView(strip);
            page.addView(hs);

            heading(page, "Bộ cân bằng 10 dải", "Kéo các điểm sáng");
            eq = new AuroraEq(act, dark);
            eq.listener = new AuroraEq.Listener() {
                @Override
                public void onBandChanged(int band, float gainDb, boolean finished) {
                    if (!"custom".equals(st.preset)) {
                        st.customGains = VeloAudioDsp.baseCurve(st, detectedProfile);
                        st.preset = "custom";
                    }
                    st.enabled = true;
                    st.customGains[band] = VeloAudioDsp.clampGain(gainDb);
                    commit(finished);
                }
            };
            page.addView(eq, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(236)));
            TextView legend = VeloTheme.text(act, "Đường sáng: bộ cân bằng của bạn  •  Nét đứt: âm thanh thực tế sau Engine",
                    11f, fg2(), false);
            legend.setPadding(dp(4), dp(8), dp(4), dp(4));
            page.addView(legend);
        }

        void buildBassPage(LinearLayout page) {
            LinearLayout meter = new LinearLayout(act);
            meter.setOrientation(LinearLayout.HORIZONTAL);
            meter.setGravity(Gravity.CENTER_VERTICAL);
            meter.setPadding(dp(14), dp(12), dp(14), dp(12));
            meter.setBackground(cardBg(false));
            LinearLayout mc = new LinearLayout(act);
            mc.setOrientation(LinearLayout.VERTICAL);
            mc.addView(VeloTheme.text(act, "Độ đậm dải trầm", 12.5f, fg2(), true));
            mc.addView(VeloTheme.text(act, "Trung bình 20 – 250 Hz sau Engine", 11f, fg2(), false));
            meter.addView(mc, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            bassBig = VeloTheme.text(act, "", 26f, fg(), true);
            bassBig.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
            bassBig.setFontFeatureSettings("tnum");
            VeloAssistantFx.gradientText(bassBig, new int[]{COL_VIOLET, COL_BLUE, COL_TEAL});
            meter.addView(bassBig);
            page.addView(meter, marginBottom(10));

            heading(page, "Engine âm trầm", null);
            tBassEnh = new Tile(act, dark, VeloIcons.VOLUME, "Tăng âm trầm", "Đậm, dứt khoát (+4 dB)");
            tDynBass = new Tile(act, dark, VeloIcons.EQ, "Âm trầm ảo", "Nén động < 120 Hz, rõ cả khi mở nhỏ");
            tAdapt = new Tile(act, dark, VeloIcons.SPEED, "Thích ứng âm lượng", "Tự bù bass khi nhỏ, gọn khi lớn");
            tSub = new Tile(act, dark, VeloIcons.TARGET, "Xung kích siêu trầm", "Hạ sâu 20–45 Hz kiểu rạp phim");
            tWoofer = new Tile(act, dark, VeloIcons.POWER, "Chế độ loa sub (Max)",
                    "Đường cong V cực đại, liên động âm trầm ảo và siêu trầm");
            grid(page, tBassEnh, tDynBass);
            grid(page, tAdapt, tSub);
            page.addView(tWoofer, marginBottom(8));
            bindTile(tBassEnh, new Runnable() {
                @Override
                public void run() {
                    st.bassEnh = !st.bassEnh;
                }
            });
            bindTile(tDynBass, new Runnable() {
                @Override
                public void run() {
                    st.dynBass = !st.dynBass;
                }
            });
            bindTile(tAdapt, new Runnable() {
                @Override
                public void run() {
                    st.adaptBass = !st.adaptBass;
                }
            });
            bindTile(tSub, new Runnable() {
                @Override
                public void run() {
                    st.subImpact = !st.subImpact;
                }
            });
            bindTile(tWoofer, new Runnable() {
                @Override
                public void run() {
                    st.setWoofer(!st.woofer);
                }
            });

            LinearLayout pc = sliderCard(page, "Tốc độ xung kích trầm", "Mềm", "Dứt khoát");
            punchVal = (TextView) pc.getTag();
            punch = new Slider(act, dark, 20, false);
            punch.listener = new Slider.Listener() {
                @Override
                public void onValue(int v, boolean finished) {
                    st.punch = v * 5;
                    commit(finished);
                }
            };
            pc.addView(punch, 1, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(34)));
        }

        void buildSpacePage(LinearLayout page) {
            tSurround = new Tile(act, dark, VeloIcons.GLOBE, "Hiệu ứng vòm 3D",
                    "Mở rộng âm trường khi xem video, nghe nhạc");
            page.addView(tSurround, marginBottom(8));
            bindTile(tSurround, new Runnable() {
                @Override
                public void run() {
                    st.surroundOn = !st.surroundOn;
                }
            });
            LinearLayout row = new LinearLayout(act);
            row.setOrientation(LinearLayout.HORIZONTAL);
            String[][] m = {{VeloIcons.VOLUME, "Rộng", "Nhạc"}, {VeloIcons.VIDEO, "Phim", "Điện ảnh"},
                    {VeloIcons.MIC, "Gần", "Giọng hát"}};
            for (int i = 0; i < 3; i++) {
                final String mode = VeloAudioDsp.SURROUND_MODES[i];
                modes[i] = new ModeCard(act, dark, m[i][0], m[i][1], m[i][2]);
                modes[i].setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        st.enabled = true;
                        st.surroundOn = true;
                        st.surroundMode = mode;
                        commit(true);
                    }
                });
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                if (i < 2) {
                    lp.rightMargin = dp(8);
                }
                row.addView(modes[i], lp);
            }
            page.addView(row, marginBottom(8));

            LinearLayout sc = sliderCard(page, "Cường độ vòm", "Nhẹ", "Bao trùm");
            surroundVal = (TextView) sc.getTag();
            surroundAmt = new Slider(act, dark, 20, false);
            surroundAmt.listener = new Slider.Listener() {
                @Override
                public void onValue(int v, boolean finished) {
                    st.enabled = true;
                    st.surroundOn = v > 0;
                    st.surroundAmt = v * 5;
                    commit(finished);
                }
            };
            sc.addView(surroundAmt, 1, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(34)));

            heading(page, "Chi tiết không gian & giọng hát", null);
            tAir = new Tile(act, dark, VeloIcons.SUN, "Không khí tần cao", "Harmonic 8–16 kHz thoáng đãng");
            tVocal = new Tile(act, dark, VeloIcons.MIC, "Rõ giọng & lời thoại", "Sáng dải 500 Hz – 2 kHz");
            tWide = new Tile(act, dark, VeloIcons.ASPECT, "Âm trường rộng", "Tách bạch nhạc cụ hai bên");
            tLoud = new Tile(act, dark, VeloIcons.MOON, "Bù ban đêm", "Đủ chi tiết khi nghe nhỏ lúc khuya");
            grid(page, tAir, tVocal);
            grid(page, tWide, tLoud);
            bindTile(tAir, new Runnable() {
                @Override
                public void run() {
                    st.air = !st.air;
                }
            });
            bindTile(tVocal, new Runnable() {
                @Override
                public void run() {
                    st.vocalClarity = !st.vocalClarity;
                }
            });
            bindTile(tWide, new Runnable() {
                @Override
                public void run() {
                    st.wideStage = !st.wideStage;
                }
            });
            bindTile(tLoud, new Runnable() {
                @Override
                public void run() {
                    st.loudnessComp = !st.loudnessComp;
                }
            });
        }

        void buildTunePage(LinearLayout page) {
            heading(page, "Hồ sơ loa", "Máy: " + detectedProfile.toUpperCase(Locale.ROOT));
            LinearLayout row = new LinearLayout(act);
            row.setOrientation(LinearLayout.HORIZONTAL);
            final String[] ids = {VeloAudioDsp.PROFILE_AUTO, VeloAudioDsp.PROFILE_K90PM, VeloAudioDsp.PROFILE_K100PM};
            String[][] labels = {{VeloIcons.SPARK, "Tự động", "Theo máy"}, {VeloIcons.VOLUME, "K90 ProMax", "2 màng loa"},
                    {VeloIcons.EQ, "K100 ProMax", "3 màng loa"}};
            for (int i = 0; i < 3; i++) {
                final String pf = ids[i];
                profiles[i] = new ModeCard(act, dark, labels[i][0], labels[i][1], labels[i][2]);
                profiles[i].setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        st.profile = pf;
                        if (!"custom".equals(st.preset)) {
                            st.customGains = VeloAudioDsp.presetCurve(VeloAudioDsp.resolveProfile(st, detectedProfile),
                                    st.preset);
                        }
                        rebuildPresetCurves();
                        commit(true);
                    }
                });
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                if (i < 2) {
                    lp.rightMargin = dp(8);
                }
                row.addView(profiles[i], lp);
            }
            page.addView(row, marginBottom(10));

            LinearLayout pc = sliderCard(page, "Khuếch đại đầu vào (Pre-gain)", "-6 dB", "+6 dB");
            preampVal = (TextView) pc.getTag();
            preamp = new Slider(act, dark, 24, true);
            preamp.listener = new Slider.Listener() {
                @Override
                public void onValue(int v, boolean finished) {
                    st.preamp = (v * 0.5f) - 6.0f;
                    commit(finished);
                }
            };
            pc.addView(preamp, 1, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(34)));

            TextView reset = VeloTheme.text(act, "Khôi phục mặc định", 13.5f, COL_RED, true);
            reset.setGravity(Gravity.CENTER);
            reset.setPadding(dp(12), dp(12), dp(12), dp(12));
            reset.setBackground(VeloTheme.ripple(act, dark ? 0x1FFF6B81 : 0x12FF4D6A, 16f, dark));
            reset.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    boolean wasOn = st.enabled;
                    st = VeloAudioDsp.State.defaults(detectedProfile);
                    st.enabled = wasOn;
                    rebuildPresetCurves();
                    commit(true);
                    Toast.makeText(act, "Đã khôi phục mặc định", Toast.LENGTH_SHORT).show();
                }
            });
            LinearLayout.LayoutParams rlp = marginBottom(4);
            rlp.topMargin = dp(6);
            page.addView(reset, rlp);
        }

        void rebuildPresetCurves() {
            String prof = VeloAudioDsp.resolveProfile(st, detectedProfile);
            for (int i = 0; i < presetCards.length; i++) {
                String pid = VeloAudioDsp.PRESET_IDS[i];
                presetCards[i].setCurve("custom".equals(pid) ? st.customGains : VeloAudioDsp.presetCurve(prof, pid));
            }
        }

        android.graphics.drawable.Drawable cardBg(boolean on) {
            return VeloTheme.rounded(act, dark ? 0xFF181A24 : 0xFFF5F6FB, 16f, 1, dark ? 0x1AFFFFFF : 0x12000000);
        }

        LinearLayout.LayoutParams marginBottom(int dpv) {
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.bottomMargin = dp(dpv);
            return lp;
        }

        void grid(LinearLayout page, View a, View b) {
            LinearLayout row = new LinearLayout(act);
            row.setOrientation(LinearLayout.HORIZONTAL);
            LinearLayout.LayoutParams la = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
            la.rightMargin = dp(8);
            row.addView(a, la);
            row.addView(b, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
            page.addView(row, marginBottom(8));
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

        /** Card with a header (label + value) and a min/max caption row; the slider goes at index 1. */
        LinearLayout sliderCard(LinearLayout page, String label, String min, String max) {
            LinearLayout card = new LinearLayout(act);
            card.setOrientation(LinearLayout.VERTICAL);
            card.setPadding(dp(14), dp(10), dp(14), dp(8));
            card.setBackground(cardBg(false));
            LinearLayout top = new LinearLayout(act);
            top.setOrientation(LinearLayout.HORIZONTAL);
            top.setGravity(Gravity.CENTER_VERTICAL);
            top.addView(VeloTheme.text(act, label, 13.5f, fg(), true),
                    new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            TextView val = VeloTheme.text(act, "", 13f, dark ? 0xFF7FF0E6 : 0xFF00897F, true);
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

        // ---------------------------------------------------------------- state → views

        void refresh() {
            syncing = true;
            String prof = VeloAudioDsp.resolveProfile(st, detectedProfile);
            float[] base = VeloAudioDsp.baseCurve(st, detectedProfile);
            float[] fin = VeloAudioDsp.calcFinalGains(st, detectedProfile, 0f);
            float bass = VeloAudioDsp.averageBassDb(fin);

            heroOrb.setState(st.enabled ? VeloAssistantFx.Orb.SPEAK : VeloAssistantFx.Orb.OFF);
            master.setChecked(st.enabled);
            if (st.enabled) {
                heroSub.setText("Đang chạy cho video & nhạc trong Velo");
                heroSub.setTextColor(dark ? 0xFF7FF0E6 : 0xFF00897F);
            } else {
                heroSub.setText("Đang tắt • chạm quả cầu để bật");
                heroSub.setTextColor(fg2());
            }
            statPreset.setText(VeloAudioDsp.presetName(st.preset));
            statBass.setText(String.format(Locale.ROOT, "Trầm %+.1f dB", bass));
            statSpace.setText(st.surroundOn ? "Vòm " + st.surroundAmt + "%" : "Vòm tắt");
            statProfile.setText(prof.toUpperCase(Locale.ROOT));
            float a = st.enabled ? 1f : 0.55f;
            statPreset.setAlpha(a);
            statBass.setAlpha(a);
            statSpace.setAlpha(a);
            statProfile.setAlpha(a);

            for (int i = 0; i < presetCards.length; i++) {
                presetCards[i].setSelectedCard(VeloAudioDsp.PRESET_IDS[i].equals(st.preset), st.enabled);
            }
            if ("custom".equals(st.preset)) {
                presetCards[presetCards.length - 1].setCurve(st.customGains);
            }
            eq.setCurves(base, fin, st.enabled);

            bassBig.setText(String.format(Locale.ROOT, "%+.1f dB", bass));
            tBassEnh.setChecked(st.bassEnh, st.enabled);
            tDynBass.setChecked(st.dynBass, st.enabled);
            tAdapt.setChecked(st.adaptBass, st.enabled);
            tSub.setChecked(st.subImpact, st.enabled);
            tWoofer.setChecked(st.woofer, st.enabled);
            if (!punch.dragging) {
                punch.setValue(Math.max(0, Math.min(20, st.punch / 5)));
            }
            punchVal.setText(st.punch + "%");

            tSurround.setChecked(st.surroundOn, st.enabled);
            for (int i = 0; i < 3; i++) {
                modes[i].setSelectedCard(st.surroundOn && VeloAudioDsp.SURROUND_MODES[i].equals(st.surroundMode), st.enabled);
            }
            if (!surroundAmt.dragging) {
                surroundAmt.setValue(Math.max(0, Math.min(20, st.surroundAmt / 5)));
            }
            surroundVal.setText(st.surroundOn ? st.surroundAmt + "%" : "Tắt");
            tAir.setChecked(st.air, st.enabled);
            tVocal.setChecked(st.vocalClarity, st.enabled);
            tWide.setChecked(st.wideStage, st.enabled);
            tLoud.setChecked(st.loudnessComp, st.enabled);

            String[] ids = {VeloAudioDsp.PROFILE_AUTO, VeloAudioDsp.PROFILE_K90PM, VeloAudioDsp.PROFILE_K100PM};
            for (int i = 0; i < 3; i++) {
                profiles[i].setSelectedCard(ids[i].equals(st.profile), true);
            }
            if (!preamp.dragging) {
                preamp.setValue(Math.max(0, Math.min(24, Math.round((st.preamp + 6f) * 2f))));
            }
            preampVal.setText(String.format(Locale.ROOT, "%+.1f dB", st.preamp));
            syncing = false;
        }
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

    // ================================================================== feature tile

    /** Toggle tile: icon chip, title, one-line description and a small glowing switch. */
    static final class Tile extends LinearLayout {
        private final boolean dark;
        private final ImageView icon;
        private final String iconPath;
        private final GlowSwitch sw;
        private final TextView title;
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
            title = VeloTheme.text(ctx, titleText, 13.5f, (dark ? VeloTheme.DARK_TEXT : VeloTheme.LIGHT_TEXT), true);
            title.setPadding(0, dpx(ctx, 9), 0, 0);
            addView(title);
            TextView d = VeloTheme.text(ctx, desc, 11f, (dark ? VeloTheme.DARK_SECONDARY : VeloTheme.LIGHT_SECONDARY), false);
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
                GradientDrawable g = new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                        dark ? new int[]{0xFF231C45, 0xFF10303A} : new int[]{0xFFF0EBFF, 0xFFE3FAF7});
                g.setCornerRadius(dpx(ctx, 16));
                g.setStroke(Math.max(1, dpx(ctx, 1.2f)), dark ? 0x667C5CFF : 0x557C5CFF);
                setBackground(g);
                GradientDrawable chip = new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                        new int[]{COL_VIOLET, COL_TEAL});
                chip.setCornerRadius(dpx(ctx, 10));
                icon.setBackground(chip);
                icon.setImageDrawable(VeloIcons.stroke(ctx, iconPath, 17, 0xFFFFFFFF));
            } else {
                setBackground(VeloTheme.rounded(ctx, dark ? 0xFF181A24 : 0xFFF5F6FB, 16f, 1,
                        dark ? 0x1AFFFFFF : 0x12000000));
                icon.setBackground(VeloTheme.rounded(ctx, dark ? 0xFF242734 : 0xFFE9EBF3, 10f, 0, 0));
                icon.setImageDrawable(VeloIcons.stroke(ctx, iconPath, 17, (dark ? VeloTheme.DARK_SECONDARY : VeloTheme.LIGHT_SECONDARY)));
            }
            setAlpha(enabled || !on ? 1f : 0.7f);
        }
    }

    /** Selectable card: icon, label and caption (surround mode, speaker profile). */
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
            TextView c = VeloTheme.text(ctx, caption, 10.5f, (dark ? VeloTheme.DARK_SECONDARY : VeloTheme.LIGHT_SECONDARY), false);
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
                GradientDrawable g = new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                        dark ? new int[]{0xFF2A2152, 0xFF123842} : new int[]{0xFFEDE7FF, 0xFFDDF8F4});
                g.setCornerRadius(dpx(ctx, 16));
                g.setStroke(Math.max(1, dpx(ctx, 1.6f)), enabled ? COL_TEAL : 0x8800D4C8);
                setBackground(g);
                GradientDrawable chip = new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                        new int[]{COL_VIOLET, COL_TEAL});
                chip.setShape(GradientDrawable.OVAL);
                icon.setBackground(chip);
                icon.setImageDrawable(VeloIcons.stroke(ctx, iconPath, 16, 0xFFFFFFFF));
                label.setTextColor((dark ? VeloTheme.DARK_TEXT : VeloTheme.LIGHT_TEXT));
            } else {
                setBackground(VeloTheme.rounded(ctx, dark ? 0xFF181A24 : 0xFFF5F6FB, 16f, 1,
                        dark ? 0x1AFFFFFF : 0x12000000));
                GradientDrawable chip = new GradientDrawable();
                chip.setShape(GradientDrawable.OVAL);
                chip.setColor(dark ? 0xFF242734 : 0xFFE9EBF3);
                icon.setBackground(chip);
                icon.setImageDrawable(VeloIcons.stroke(ctx, iconPath, 16, (dark ? VeloTheme.DARK_SECONDARY : VeloTheme.LIGHT_SECONDARY)));
                label.setTextColor((dark ? VeloTheme.DARK_TEXT : VeloTheme.LIGHT_TEXT));
            }
            setAlpha(enabled ? 1f : 0.75f);
        }
    }

    // ================================================================== glow switch

    /** Pill switch: gradient track (violet → teal) fades in, white knob slides with a soft glow. */
    static final class GlowSwitch extends View {
        private final boolean dark;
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
            this.dark = dark;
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
                    progress = (Float) a.getAnimatedValue();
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

    // ================================================================== segmented tabs

    /** Segmented tabs with a gradient pill that slides to the chosen tab. */
    static final class SegmentBar extends View {
        interface Listener {
            void onSelect(int index);
        }

        private final String[] labels;
        private final boolean dark;
        private final Paint bg = new Paint(Paint.ANTI_ALIAS_FLAG);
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
            this.dark = dark;
            density = ctx.getResources().getDisplayMetrics().density;
            bg.setColor(dark ? 0xFF181A24 : 0xFFF0F2F8);
            float ts = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 12.5f, ctx.getResources().getDisplayMetrics());
            text.setTextSize(ts);
            text.setTypeface(VeloTheme.medium());
            text.setTextAlign(Paint.Align.CENTER);
            text.setColor(dark ? 0xFFA3A8B8 : 0xFF5F6578);
            textOn.set(text);
            textOn.setColor(0xFFFFFFFF);
            setContentDescription("Thẻ chỉnh âm");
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
            c.drawRoundRect(rect, h / 2f, h / 2f, bg);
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
                        pos = (Float) a.getAnimatedValue();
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

    // ================================================================== slider

    /** Gradient slider with a glowing thumb; {@code bipolar} fills from the centre (pre-gain). */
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
                c.drawRect(mid - 0.75f * density, tr.top - 3f * density, mid + 0.75f * density, tr.bottom + 3f * density, tick);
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

    // ================================================================== preset card

    /** Preset card: the curve as a small glowing sparkline, the name and the tag. */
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
        private final int index;

        PresetCard(Context ctx, boolean dark, String name, String tag, float[] gains, int index) {
            super(ctx);
            this.dark = dark;
            this.name = name;
            this.tag = tag;
            this.index = index;
            density = ctx.getResources().getDisplayMetrics().density;
            if (gains != null && gains.length == 10) {
                System.arraycopy(gains, 0, curve, 0, 10);
            }
            border.setStyle(Paint.Style.STROKE);
            line.setStyle(Paint.Style.STROKE);
            line.setStrokeWidth(2f * density);
            line.setStrokeCap(Paint.Cap.ROUND);
            float sp = ctx.getResources().getDisplayMetrics().scaledDensity;
            namePaint.setTextSize(12.5f * sp);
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
                bg.setColor(dark ? 0xFF181A24 : 0xFFF5F6FB);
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
            area.setShader(new LinearGradient(0, h * 0.12f, 0, h * 0.55f, 0x557C5CFF, 0x0000D4C8, Shader.TileMode.CLAMP));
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
            float py = mid - curve[0] / 15f * half;
            path.moveTo(px, py);
            fillPath.moveTo(px, bottom);
            fillPath.lineTo(px, py);
            for (int i = 1; i < 10; i++) {
                float x = left + (right - left) * i / 9f;
                float y = mid - curve[i] / 15f * half;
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
            float x = 10f * density;
            c.save();
            c.clipRect(rect.left, rect.top, rect.right - 6f * density, rect.bottom);
            c.drawText(name, x, getHeight() - 24f * density, namePaint);
            c.drawText(tag, x, getHeight() - 10f * density, tagPaint);
            c.restore();
        }
    }

    // ================================================================== Aurora EQ

    /**
     * The 10-band EQ as one glowing curve with a light point per band: drag a point up or down. While dragging,
     * a beam drops from the point and a bubble shows the exact value. A preset change morphs the curve.
     * The dashed line is the real response after the bass/space engines.
     */
    static final class AuroraEq extends View {
        interface Listener {
            void onBandChanged(int band, float gainDb, boolean finished);
        }

        private final boolean dark;
        private final float density;
        private final float[] base = new float[10];
        private final float[] fin = new float[10];
        private final float[] fromBase = new float[10];
        private final float[] toBase = new float[10];
        private final float[] shown = new float[10];
        private final float[] ptX = new float[10];
        private final float[] ptY = new float[10];
        private final float[] finY = new float[10];
        private float morph = 1f;
        private ValueAnimator morphAnim;
        private boolean enabledDsp = true;
        private int drag = -1;
        Listener listener;

        private final RectF card = new RectF();
        private final RectF bubble = new RectF();
        private final Path curve = new Path();
        private final Path areaPath = new Path();
        private final Path finPath = new Path();
        private final Paint bg = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint border = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint grid = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint zero = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint glowLine = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint mainLine = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint area = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint finLine = new Paint(Paint.ANTI_ALIAS_FLAG);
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
        private final android.graphics.Matrix beamMatrix = new android.graphics.Matrix();

        private float padX;
        private float top;
        private float bottom;
        private float zeroY;
        private float half;

        AuroraEq(Context ctx, boolean dark) {
            super(ctx);
            this.dark = dark;
            density = ctx.getResources().getDisplayMetrics().density;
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
            glowLine.setStrokeWidth(9f * density);
            glowLine.setStrokeCap(Paint.Cap.ROUND);
            mainLine.setStyle(Paint.Style.STROKE);
            mainLine.setStrokeWidth(2.8f * density);
            mainLine.setStrokeCap(Paint.Cap.ROUND);
            finLine.setStyle(Paint.Style.STROKE);
            finLine.setStrokeWidth(1.5f * density);
            finLine.setColor(dark ? 0xAA5FF0D8 : 0xAA00A89E);
            finLine.setPathEffect(new DashPathEffect(new float[]{5f * density, 4f * density}, 0f));
            nodeFill.setColor(0xFFFFFFFF);
            nodeRing.setStyle(Paint.Style.STROKE);
            nodeRing.setStrokeWidth(2.4f * density);
            nodeGlow.setColor(0x557C5CFF);
            float sp = ctx.getResources().getDisplayMetrics().scaledDensity;
            valPaint.setTextAlign(Paint.Align.CENTER);
            valPaint.setTextSize(9.5f * sp);
            valPaint.setTypeface(VeloTheme.medium());
            freqPaint.setTextAlign(Paint.Align.CENTER);
            freqPaint.setTextSize(9.5f * sp);
            freqPaint.setColor(dark ? 0xFF9AA2BC : 0xFF5F6880);
            scalePaint.setTextAlign(Paint.Align.LEFT);
            scalePaint.setTextSize(8.5f * sp);
            scalePaint.setColor(dark ? 0x66FFFFFF : 0x66000000);
            bubbleBg.setColor(dark ? 0xFFF4F2FF : 0xFF1C1B2E);
            bubbleText.setTextAlign(Paint.Align.CENTER);
            bubbleText.setTextSize(11.5f * sp);
            bubbleText.setTypeface(VeloTheme.medium());
            bubbleText.setColor(dark ? 0xFF1C1B2E : 0xFFFFFFFF);
            setContentDescription("Bộ cân bằng 10 dải: kéo các điểm lên xuống");
        }

        void setCurves(float[] b, float[] f, boolean enabled) {
            boolean changed = false;
            if (b != null && b.length == 10) {
                for (int i = 0; i < 10; i++) {
                    if (Math.abs(b[i] - toBase[i]) > 0.001f) {
                        changed = true;
                        break;
                    }
                }
                if (changed && drag < 0 && VeloMotion.enabled(getContext()) && isAttachedToWindow()) {
                    System.arraycopy(shown, 0, fromBase, 0, 10);
                    System.arraycopy(b, 0, toBase, 0, 10);
                    startMorph();
                } else {
                    System.arraycopy(b, 0, toBase, 0, 10);
                    System.arraycopy(b, 0, fromBase, 0, 10);
                    System.arraycopy(b, 0, shown, 0, 10);
                    morph = 1f;
                }
                System.arraycopy(b, 0, base, 0, 10);
            }
            if (f != null && f.length == 10) {
                System.arraycopy(f, 0, fin, 0, 10);
            }
            enabledDsp = enabled;
            invalidate();
        }

        private void startMorph() {
            if (morphAnim != null) {
                morphAnim.cancel();
            }
            morph = 0f;
            morphAnim = ValueAnimator.ofFloat(0f, 1f);
            morphAnim.setDuration(320L);
            morphAnim.setInterpolator(VeloMotion.EMPHASIZED);
            morphAnim.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
                @Override
                public void onAnimationUpdate(ValueAnimator a) {
                    morph = (Float) a.getAnimatedValue();
                    invalidate();
                }
            });
            morphAnim.start();
        }

        @Override
        protected void onDetachedFromWindow() {
            if (morphAnim != null) {
                morphAnim.cancel();
                morphAnim = null;
            }
            super.onDetachedFromWindow();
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
            bg.setShader(new LinearGradient(0, 0, 0, h, dark ? 0xFF121528 : 0xFFF7F7FE, dark ? 0xFF0B0D17 : 0xFFEEF1FA,
                    Shader.TileMode.CLAMP));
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
            if (w <= 0 || h <= 0) {
                return;
            }
            float r = 18f * density;
            c.drawRoundRect(card, r, r, bg);
            c.drawRoundRect(card, r, r, border);

            float usable = w - 2f * padX;
            for (int i = 0; i < 10; i++) {
                shown[i] = fromBase[i] + (toBase[i] - fromBase[i]) * morph;
                if (drag >= 0) {
                    shown[i] = base[i];
                }
                ptX[i] = padX + usable * i / 9f;
                ptY[i] = zeroY - shown[i] / 15f * half;
                finY[i] = zeroY - Math.max(-15f, Math.min(15f, fin[i])) / 15f * half;
            }
            // grid: ±12 / ±6 dB and band columns
            for (int k = -2; k <= 2; k++) {
                if (k == 0) {
                    continue;
                }
                float y = zeroY - (k * 6f) / 15f * half;
                c.drawLine(padX - 10f * density, y, w - padX + 10f * density, y, grid);
            }
            c.drawLine(padX - 10f * density, zeroY, w - padX + 10f * density, zeroY, zero);
            c.drawText("+12", 6f * density, zeroY - 12f / 15f * half - 3f * density, scalePaint);
            c.drawText("-12", 6f * density, zeroY + 12f / 15f * half - 3f * density, scalePaint);
            for (int i = 0; i < 10; i++) {
                c.drawLine(ptX[i], top - 6f * density, ptX[i], bottom + 6f * density, grid);
            }

            // curves
            curve.reset();
            areaPath.reset();
            finPath.reset();
            curve.moveTo(ptX[0], ptY[0]);
            areaPath.moveTo(ptX[0], zeroY);
            areaPath.lineTo(ptX[0], ptY[0]);
            finPath.moveTo(ptX[0], finY[0]);
            for (int i = 1; i < 10; i++) {
                float mx = (ptX[i - 1] + ptX[i]) * 0.5f;
                curve.cubicTo(mx, ptY[i - 1], mx, ptY[i], ptX[i], ptY[i]);
                areaPath.cubicTo(mx, ptY[i - 1], mx, ptY[i], ptX[i], ptY[i]);
                finPath.cubicTo(mx, finY[i - 1], mx, finY[i], ptX[i], finY[i]);
            }
            areaPath.lineTo(ptX[9], zeroY);
            areaPath.close();
            int alpha = enabledDsp ? 255 : 90;
            area.setAlpha(alpha);
            glowLine.setAlpha(alpha);
            mainLine.setAlpha(alpha);
            finLine.setAlpha(enabledDsp ? 170 : 50);
            c.drawPath(areaPath, area);
            c.drawPath(finPath, finLine);
            c.drawPath(curve, glowLine);
            c.drawPath(curve, mainLine);

            // beam under the dragged point
            if (drag >= 0 && beamShader != null) {
                beamMatrix.setTranslate(0f, ptY[drag]);
                beamShader.setLocalMatrix(beamMatrix);
                c.drawRect(ptX[drag] - 9f * density, ptY[drag], ptX[drag] + 9f * density, bottom + 6f * density, beam);
            }

            // nodes, values, frequencies
            float nodeR = 5.6f * density;
            valPaint.setColor(enabledDsp ? (dark ? 0xFF8FF0E6 : 0xFF00897F) : (dark ? 0x66FFFFFF : 0x66000000));
            for (int i = 0; i < 10; i++) {
                boolean active = i == drag;
                if (active) {
                    c.drawCircle(ptX[i], ptY[i], 15f * density, nodeGlow);
                }
                float nr = active ? nodeR * 1.35f : nodeR;
                nodeRing.setAlpha(alpha);
                c.drawCircle(ptX[i], ptY[i], nr, nodeFill);
                c.drawCircle(ptX[i], ptY[i], nr, nodeRing);
                int idx = stepIndex(shown[i]);
                if (!active) {
                    valPaint.setColor(Math.abs(shown[i]) >= 13f ? COL_AMBER
                            : enabledDsp ? (dark ? 0xFF8FF0E6 : 0xFF00897F) : (dark ? 0x66FFFFFF : 0x66000000));
                    c.drawText(DB_STEP_LABELS[idx], ptX[i], 16f * density, valPaint);
                }
                c.drawText(VeloAudioDsp.FREQ_LABELS[i], ptX[i], h - 10f * density, freqPaint);
            }

            // value bubble
            if (drag >= 0) {
                String label = DB_STEP_BUBBLES[stepIndex(base[drag])];
                float tw = bubbleText.measureText(label);
                float bw = tw + 16f * density;
                float bh = 22f * density;
                float bx = Math.max(4f * density, Math.min(w - bw - 4f * density, ptX[drag] - bw / 2f));
                float by = Math.max(4f * density, ptY[drag] - nodeR * 2f - bh - 6f * density);
                bubble.set(bx, by, bx + bw, by + bh);
                c.drawRoundRect(bubble, bh / 2f, bh / 2f, bubbleBg);
                c.drawText(label, bubble.centerX(), bubble.centerY() - (bubbleText.descent() + bubbleText.ascent()) / 2f,
                        bubbleText);
            }
        }

        @Override
        public boolean onTouchEvent(MotionEvent ev) {
            int w = getWidth();
            if (w <= 0) {
                return false;
            }
            switch (ev.getActionMasked()) {
                case MotionEvent.ACTION_DOWN: {
                    disallowParent(this);
                    if (morphAnim != null) {
                        morphAnim.cancel();
                    }
                    morph = 1f;
                    System.arraycopy(base, 0, fromBase, 0, 10);
                    System.arraycopy(base, 0, toBase, 0, 10);
                    drag = nearest(ev.getX());
                    apply(ev.getY(), false);
                    return true;
                }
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
            for (int i = 0; i < 10; i++) {
                float d = Math.abs(ptX[i] - x);
                if (d < bd) {
                    bd = d;
                    best = i;
                }
            }
            return best;
        }

        private void apply(float y, boolean finished) {
            if (drag < 0 || drag >= 10) {
                return;
            }
            float db = VeloAudioDsp.clampGain((zeroY - y) / half * 15f);
            db = Math.round(db * 2f) / 2f;
            if (Math.abs(base[drag] - db) > 0.01f || finished) {
                base[drag] = db;
                toBase[drag] = db;
                fromBase[drag] = db;
                invalidate();
                if (listener != null) {
                    listener.onBandChanged(drag, db, finished);
                }
            }
        }
    }
}
