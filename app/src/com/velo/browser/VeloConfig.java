package com.velo.browser;

import android.content.Context;
import android.content.SharedPreferences;

/**
 * Unified browser & privacy configuration backed by private {@link SharedPreferences}.
 */
public final class VeloConfig {

    private static final String PREFS_NAME = "velo_browser_prefs";

    private static final String KEY_SEARCH_ENGINE = "search_engine_idx";
    private static final String KEY_THEME_MODE = "theme_mode"; // 0=System, 1=Light, 2=Dark
    private static final String KEY_DESKTOP_DEFAULT = "desktop_default";
    private static final String KEY_TOOLBAR_BOTTOM = "toolbar_bottom";

    private static final String KEY_DNS_ENABLED = "dns_enabled";
    private static final String KEY_DNS_DECLINED = "dns_consent_declined";
    private static final String KEY_DNS_MODE = "dns_mode"; // 0=Automatic, 1=CustomProvider
    private static final String KEY_DNS_PROVIDER = "dns_provider"; // 3=Cloudflare default
    private static final String KEY_DNS_CUSTOM_URL = "dns_custom_url";

    private static final String KEY_VIDEO_BAR_ENABLED = "video_bar_enabled";
    private static final String KEY_BG_PLAY_ENABLED = "bg_play_enabled";

    private static final String KEY_SHIELDS_ENABLED = "shields_enabled";
    private static final String KEY_SHIELDS_AGGRESSIVE = "shields_aggressive";
    private static final String KEY_SHIELDS_COOKIE_BLOCK = "cookie_notices_block";
    private static final String KEY_SHIELDS_CLEAN_URLS = "clean_urls_enabled";
    private static final String KEY_BLOCK_POPUPS = "velo_block_popups";
    private static final String KEY_BLOCK_AUTO_REDIRECTS = "velo_block_auto_redirects";
    private static final String KEY_OPEN_APP_LINKS = "velo_open_app_links";

    public static final String[] SEARCH_LABELS = {
            "Google",
            "DuckDuckGo",
            "Bing",
            "Startpage"
    };

    public static final String[] SEARCH_TEMPLATES = {
            "https://www.google.com/search?q=%s",
            "https://duckduckgo.com/?q=%s",
            "https://www.bing.com/search?q=%s",
            "https://www.startpage.com/do/dsearch?query=%s"
    };

    public static final int LAYOUT_TOP_MERGED = 0;
    public static final int LAYOUT_BOTTOM_MERGED = 1;
    public static final int LAYOUT_SPLIT = 2;

    public static final String[] TOOLBAR_POSITION_LABELS = {
            "Một thanh gộp ở trên",
            "Một thanh gộp ở dưới (dễ bấm một tay)",
            "Địa chỉ ở trên, nút công cụ ở dưới"
    };

    private VeloConfig() {
    }

    private static volatile boolean legacyKeysMigrated;

    private static SharedPreferences prefs(Context ctx) {
        SharedPreferences p = ctx.getApplicationContext().getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        if (!legacyKeysMigrated) {
            migrateLegacyShieldsKeys(p);
            legacyKeysMigrated = true;
        }
        return p;
    }

    private static final String[] SHIELDS_KEYS = {
            KEY_SHIELDS_ENABLED, KEY_SHIELDS_AGGRESSIVE, KEY_SHIELDS_COOKIE_BLOCK, KEY_SHIELDS_CLEAN_URLS
    };

    /**
     * Builds up to 1.0.7 stored the Shields switches under prefixed keys ("<prefix>_shields_enabled", ...).
     * Copy them to the current keys once so the user's choices survive the update.
     */
    private static void migrateLegacyShieldsKeys(SharedPreferences p) {
        java.util.Map<String, ?> all = p.getAll();
        SharedPreferences.Editor ed = null;
        for (java.util.Map.Entry<String, ?> e : all.entrySet()) {
            String target = legacyShieldsKeyTarget(e.getKey());
            if (target == null || !(e.getValue() instanceof Boolean)) {
                continue;
            }
            if (ed == null) {
                ed = p.edit();
            }
            if (!all.containsKey(target)) {
                ed.putBoolean(target, (Boolean) e.getValue());
            }
            ed.remove(e.getKey());
        }
        if (ed != null) {
            ed.apply();
        }
    }

    /** Current key for a legacy prefixed Shields key, or null when the key is current or unrelated. */
    static String legacyShieldsKeyTarget(String key) {
        if (key == null) {
            return null;
        }
        int us = key.indexOf('_');
        if (us <= 0 || key.startsWith("velo_")) {
            return null;
        }
        String rest = key.substring(us + 1);
        for (String k : SHIELDS_KEYS) {
            if (k.equals(rest)) {
                return k;
            }
        }
        return null;
    }

    public static int getSearchEngineIndex(Context ctx) {
        int idx = prefs(ctx).getInt(KEY_SEARCH_ENGINE, 0);
        return (idx >= 0 && idx < SEARCH_TEMPLATES.length) ? idx : 0;
    }

    public static void setSearchEngineIndex(Context ctx, int idx) {
        int clean = (idx >= 0 && idx < SEARCH_TEMPLATES.length) ? idx : 0;
        prefs(ctx).edit().putInt(KEY_SEARCH_ENGINE, clean).apply();
    }

    public static String getSearchTemplate(Context ctx) {
        return SEARCH_TEMPLATES[getSearchEngineIndex(ctx)];
    }

    public static int getThemeMode(Context ctx) {
        return prefs(ctx).getInt(KEY_THEME_MODE, 0);
    }

    public static void setThemeMode(Context ctx, int mode) {
        prefs(ctx).edit().putInt(KEY_THEME_MODE, mode).apply();
        VeloTheme.setThemeMode(mode);
        syncNightMode(ctx);
    }

    /** (1.4.2) Tells Android 12+ the theme chosen in Velo, so the start window has its colour too. */
    static void syncNightMode(Context ctx) {
        if (android.os.Build.VERSION.SDK_INT < 31) {
            return;
        }
        int mode = getThemeMode(ctx);
        if (mode == 2 && isLiquidLook(ctx)) {
            mode = 1; // Liquid is always bright; the browser window keeps "Tối" for the web pages in it
        }
        try {
            ((android.app.UiModeManager) ctx.getSystemService(Context.UI_MODE_SERVICE)).setApplicationNightMode(
                    mode == 2 ? android.app.UiModeManager.MODE_NIGHT_YES
                            : mode == 1 ? android.app.UiModeManager.MODE_NIGHT_NO
                            : android.app.UiModeManager.MODE_NIGHT_AUTO); // auto = as the phone
        } catch (RuntimeException e) {
            VeloLog.w("VeloConfig", "night mode", e);
        }
    }

    /** 1.3.7: "Kiểu giao diện". Off = Velo's own flat look (the default), on = liquid glass. */
    public static boolean isLiquidLook(Context ctx) {
        return prefs(ctx).getBoolean("velo_liquid_look", false);
    }

    public static void setLiquidLook(Context ctx, boolean liquid) {
        prefs(ctx).edit().putBoolean("velo_liquid_look", liquid).apply();
        VeloGlass.setOn(liquid);
        syncNightMode(ctx);
    }

    public static final String[] MOTION_LABELS = {"Đầy đủ", "Giảm", "Tắt"};

    /** 0 = full, 1 = reduced (fades only, shorter), 2 = off. */
    public static int getMotionMode(Context ctx) {
        int m = prefs(ctx).getInt("velo_motion_mode", 0);
        return m >= 0 && m <= 2 ? m : 0;
    }

    public static void setMotionMode(Context ctx, int mode) {
        prefs(ctx).edit().putInt("velo_motion_mode", mode >= 0 && mode <= 2 ? mode : 0).apply();
    }

    /** Origins (scheme://host[:port]) where the user chose "never save passwords". */
    public static boolean isPasswordSaveBlocked(Context ctx, String origin) {
        return origin != null && prefs(ctx).getStringSet("velo_pw_never", java.util.Collections.<String>emptySet())
                .contains(origin);
    }

    public static void blockPasswordSave(Context ctx, String origin) {
        java.util.Set<String> cur = new java.util.HashSet<String>(
                prefs(ctx).getStringSet("velo_pw_never", java.util.Collections.<String>emptySet()));
        cur.add(origin);
        prefs(ctx).edit().putStringSet("velo_pw_never", cur).apply();
    }

    public static boolean isDesktopDefault(Context ctx) {
        return prefs(ctx).getBoolean(KEY_DESKTOP_DEFAULT, false);
    }

    public static void setDesktopDefault(Context ctx, boolean desktop) {
        prefs(ctx).edit().putBoolean(KEY_DESKTOP_DEFAULT, desktop).apply();
    }

    private static final String KEY_TOOLBAR_LAYOUT = "toolbar_layout_v107";

    /**
     * 0 = address bar + buttons in one bar at the top, 1 = the same single bar at the bottom,
     * 2 = address bar on top and a separate button bar at the bottom. Before 1.0.7 there was only
     * top / split; split users move to the single bottom bar (what they asked for).
     */
    public static int getToolbarLayout(Context ctx) {
        SharedPreferences p = prefs(ctx);
        int v = p.getInt(KEY_TOOLBAR_LAYOUT, -1);
        if (v < 0 || v > 2) {
            v = p.getBoolean(KEY_TOOLBAR_BOTTOM, false) ? LAYOUT_BOTTOM_MERGED : LAYOUT_TOP_MERGED;
        }
        return v;
    }

    public static void setToolbarLayout(Context ctx, int layout) {
        int v = layout >= 0 && layout <= 2 ? layout : LAYOUT_TOP_MERGED;
        prefs(ctx).edit().putInt(KEY_TOOLBAR_LAYOUT, v).putBoolean(KEY_TOOLBAR_BOTTOM, v != LAYOUT_TOP_MERGED).apply();
    }

    private static final String KEY_OFFER_BOTTOM_BAR = "offer_bottom_bar_v130";

    /**
     * 1.3.0: a fresh install starts with the single bar at the bottom (thumb reach). People updating keep
     * the bar where it was (written down now, so it never moves under them) and are offered the bottom
     * bar once. Runs before the first layout.
     */
    public static void initToolbarDefaults(Context ctx, boolean freshInstall) {
        SharedPreferences p = prefs(ctx);
        if (p.contains(KEY_TOOLBAR_LAYOUT) || p.contains(KEY_TOOLBAR_BOTTOM)) {
            return;
        }
        if (freshInstall) {
            setToolbarLayout(ctx, LAYOUT_BOTTOM_MERGED);
        } else {
            setToolbarLayout(ctx, LAYOUT_TOP_MERGED);
            p.edit().putBoolean(KEY_OFFER_BOTTOM_BAR, true).apply();
        }
    }

    /** Whether the one-time "bar at the bottom?" offer is still due (true once; reading clears it). */
    public static boolean takeBottomBarOffer(Context ctx) {
        SharedPreferences p = prefs(ctx);
        if (!p.getBoolean(KEY_OFFER_BOTTOM_BAR, false)) {
            return false;
        }
        p.edit().putBoolean(KEY_OFFER_BOTTOM_BAR, false).apply();
        return getToolbarLayout(ctx) == LAYOUT_TOP_MERGED;
    }

    private static final String KEY_LEFT_HAND = "left_hand_bar_v130";

    /** 1.3.0: left-handed: the single bar's buttons in mirrored order (menu in the bottom-left corner). */
    public static boolean isLeftHanded(Context ctx) {
        return prefs(ctx).getBoolean(KEY_LEFT_HAND, false);
    }

    public static void setLeftHanded(Context ctx, boolean on) {
        prefs(ctx).edit().putBoolean(KEY_LEFT_HAND, on).apply();
    }

    /** True when a bar sits at the bottom of the screen (single bottom bar or the split layout). */
    public static boolean isBottomToolbar(Context ctx) {
        return getToolbarLayout(ctx) != LAYOUT_TOP_MERGED;
    }

    /** True for the single combined bar at the bottom. */
    public static boolean isMergedBottomToolbar(Context ctx) {
        return getToolbarLayout(ctx) == LAYOUT_BOTTOM_MERGED;
    }

    private static final String KEY_WEB_DARK_FORCE = "web_dark_force_v109";
    private static final String KEY_YT_APP_MODE = "youtube_app_mode";
    private static final String KEY_TRANSLATE_TARGET = "translate_target_lang";

    /** Force-darken pages that have no dark theme of their own (off: pages keep their own colours). */
    public static boolean isWebDarkForced(Context ctx) {
        return prefs(ctx).getBoolean(KEY_WEB_DARK_FORCE, false);
    }

    public static void setWebDarkForced(Context ctx, boolean on) {
        prefs(ctx).edit().putBoolean(KEY_WEB_DARK_FORCE, on).apply();
    }

    /** YouTube opens full-screen like an app (browser bars hidden, floating Velo button). */
    public static boolean isYoutubeAppMode(Context ctx) {
        return prefs(ctx).getBoolean(KEY_YT_APP_MODE, true);
    }

    public static void setYoutubeAppMode(Context ctx, boolean on) {
        prefs(ctx).edit().putBoolean(KEY_YT_APP_MODE, on).apply();
    }

    public static String getTranslateTarget(Context ctx) {
        String v = prefs(ctx).getString(KEY_TRANSLATE_TARGET, "vi");
        return VeloTranslator.isSupportedTarget(v) ? v : "vi";
    }

    public static void setTranslateTarget(Context ctx, String lang) {
        if (VeloTranslator.isSupportedTarget(lang)) {
            prefs(ctx).edit().putString(KEY_TRANSLATE_TARGET, lang).apply();
        }
    }

    private static final String KEY_SHOW_BACK = "show_back_btn_v114";

    /**
     * 1.1.4: a button before the address capsule; Back until 1.3.4, Home since 1.3.5 (the saved choice is kept).
     * 1.3.0: on by default in the single bottom bar (thumb reach), off by default at the top.
     */
    public static boolean isShowBackButton(Context ctx) {
        SharedPreferences p = prefs(ctx);
        if (p.contains(KEY_SHOW_BACK)) {
            return p.getBoolean(KEY_SHOW_BACK, false);
        }
        return getToolbarLayout(ctx) == LAYOUT_BOTTOM_MERGED;
    }

    public static void setShowBackButton(Context ctx, boolean on) {
        prefs(ctx).edit().putBoolean(KEY_SHOW_BACK, on).apply();
    }

    private static final String KEY_AUTO_HIDE_BARS = "auto_hide_bars_v107";

    /** Address bar / toolbar slide away while reading a page and come back on a swipe up. */
    public static boolean isAutoHideBars(Context ctx) {
        return prefs(ctx).getBoolean(KEY_AUTO_HIDE_BARS, true);
    }

    private static final String KEY_HIDE_BARS_FULLY = "hide_bars_fully_v138";
    static final String[] BARS_HIDING_LABELS = {"Luôn hiện", "Tự ẩn", "Ẩn hẳn"};

    /** 1.3.8: 0 = bars always shown, 1 = they go on a swipe down (small island), 2 = no bars on web pages. */
    static int getBarsHiding(Context ctx) {
        return !isAutoHideBars(ctx) ? 0 : isHideBarsFully(ctx) ? 2 : 1;
    }

    static void setBarsHiding(Context ctx, int how) {
        prefs(ctx).edit().putBoolean(KEY_AUTO_HIDE_BARS, how != 0).putBoolean(KEY_HIDE_BARS_FULLY, how == 2).apply();
    }

    /** Web pages have the whole screen; a small handle at the edge ({@link BarsHandle}) brings the bars back. */
    static boolean isHideBarsFully(Context ctx) {
        return isAutoHideBars(ctx) && prefs(ctx).getBoolean(KEY_HIDE_BARS_FULLY, false);
    }

    /** Where the handle sits, 0 (top) .. 1 (bottom). */
    static float getBarsHandleY(Context ctx) {
        return prefs(ctx).getFloat("bars_handle_y_v138", 0.72f);
    }

    static void setBarsHandleY(Context ctx, float y) {
        prefs(ctx).edit().putFloat("bars_handle_y_v138", y).apply();
    }

    private static final String KEY_YT_QUALITY = "yt_quality_v111";

    /** Index into {@link VeloYoutubeHd#LABELS}. */
    public static int getYoutubeQuality(Context ctx) {
        return prefs(ctx).getInt(KEY_YT_QUALITY, VeloYoutubeHd.DEFAULT_INDEX);
    }

    public static void setYoutubeQuality(Context ctx, int index) {
        prefs(ctx).edit().putInt(KEY_YT_QUALITY, index).apply();
    }

    private static final String KEY_PAGE_TINT = "page_tint_v111";

    /** Address bar, bottom bar and status bar take the colour of the page being shown. */
    public static boolean isPageTint(Context ctx) {
        return prefs(ctx).getBoolean(KEY_PAGE_TINT, true);
    }

    public static void setPageTint(Context ctx, boolean on) {
        prefs(ctx).edit().putBoolean(KEY_PAGE_TINT, on).apply();
    }

    private static final String KEY_TAB_SLEEP = "tab_sleep_v116";

    /** (1.1.6) Tabs left alone for 30 minutes fall asleep (their page is released, history kept). */
    public static boolean isTabSleep(Context ctx) {
        return prefs(ctx).getBoolean(KEY_TAB_SLEEP, true);
    }

    public static void setTabSleep(Context ctx, boolean on) {
        prefs(ctx).edit().putBoolean(KEY_TAB_SLEEP, on).apply();
    }

    private static final String KEY_PHOTON_FX = "photon_fx_v113";

    /** "Hiệu ứng ánh sáng động": light that answers touches, swipes, typing and page loads (1.1.3). */
    public static boolean isPhotonFx(Context ctx) {
        return prefs(ctx).getBoolean(KEY_PHOTON_FX, true);
    }

    public static void setPhotonFx(Context ctx, boolean on) {
        prefs(ctx).edit().putBoolean(KEY_PHOTON_FX, on).apply();
    }

    private static final String KEY_PLAY_FX = "play_fx_v117";

    /** (1.1.7) "Hiệu ứng sáng tạo": card deck, shatter, shield satellites, tilt, ink dye, eclipse, confetti. */
    public static boolean isPlayFx(Context ctx) {
        return prefs(ctx).getBoolean(KEY_PLAY_FX, true);
    }

    public static void setPlayFx(Context ctx, boolean on) {
        prefs(ctx).edit().putBoolean(KEY_PLAY_FX, on).apply();
    }

    public static int getToolbarPositionIndex(Context ctx) {
        return getToolbarLayout(ctx);
    }

    /** Secure DNS is opt-in: off until the user turns it on in "DNS bảo mật". */
    public static boolean isDnsEnabled(Context ctx) {
        return prefs(ctx).getBoolean(KEY_DNS_ENABLED, false);
    }

    private static final String KEY_DNS_OPT_IN_MIGRATED = "dns_opt_in_migrated_v108";

    /**
     * 1.0.3–1.0.7 enabled Secure DNS by default. From 1.0.8 it is opt-in, so switch it off once on
     * upgrade; anything the user turns on afterwards is kept.
     */
    public static boolean migrateDnsToOptIn(Context ctx) {
        if (ctx == null) {
            return false;
        }
        android.content.SharedPreferences p = prefs(ctx);
        if (p.getBoolean(KEY_DNS_OPT_IN_MIGRATED, false)) {
            return false;
        }
        p.edit().putBoolean(KEY_DNS_ENABLED, false).putBoolean(KEY_DNS_OPT_IN_MIGRATED, true).apply();
        return true;
    }

    public static void setDnsEnabled(Context ctx, boolean enabled) {
        prefs(ctx).edit()
                .putBoolean(KEY_DNS_ENABLED, enabled)
                .putBoolean(KEY_DNS_DECLINED, !enabled && isDnsConsentDeclined(ctx))
                .apply();
    }

    public static int getDnsMode(Context ctx) {
        return prefs(ctx).getInt(KEY_DNS_MODE, 1);
    }

    public static void setDnsMode(Context ctx, int mode) {
        prefs(ctx).edit().putInt(KEY_DNS_MODE, mode).apply();
    }

    public static int getDnsProviderIndex(Context ctx) {
        int idx = prefs(ctx).getInt(KEY_DNS_PROVIDER, 3);
        return (idx >= 0 && idx < SecureDnsConfig.DROPDOWN_LABELS.length) ? idx : 3;
    }

    public static void setDnsProviderIndex(Context ctx, int idx) {
        prefs(ctx).edit().putInt(KEY_DNS_PROVIDER, idx).apply();
    }

    public static String getDnsCustomUrl(Context ctx) {
        return prefs(ctx).getString(KEY_DNS_CUSTOM_URL, "");
    }

    public static void setDnsCustomUrl(Context ctx, String url) {
        prefs(ctx).edit().putString(KEY_DNS_CUSTOM_URL, url != null ? url.trim() : "").apply();
    }

    public static boolean isDnsConsentDeclined(Context ctx) {
        return prefs(ctx).getBoolean(KEY_DNS_DECLINED, false);
    }

    public static void setDnsConsentDeclined(Context ctx, boolean declined) {
        prefs(ctx).edit().putBoolean(KEY_DNS_DECLINED, declined).apply();
    }

    /** Web media volume boost in percent (100 = off). Only 100/125/150 are offered. */
    public static int getMediaBoostPercent(Context ctx) {
        return VeloMediaFx.sanitizeBoost(prefs(ctx).getInt("velo_media_boost_pct", 100));
    }

    public static void setMediaBoostPercent(Context ctx, int pct) {
        prefs(ctx).edit().putInt("velo_media_boost_pct", VeloMediaFx.sanitizeBoost(pct)).apply();
    }

    /** Reader view: 0 = warm paper, 1 = OLED black, 2 = light. */
    public static int getReaderTheme(Context ctx) {
        int t = prefs(ctx).getInt("velo_reader_theme", 0);
        return t >= 0 && t <= 2 ? t : 0;
    }

    public static void setReaderTheme(Context ctx, int theme) {
        prefs(ctx).edit().putInt("velo_reader_theme", theme >= 0 && theme <= 2 ? theme : 0).apply();
    }

    /** 1.1.8 read-aloud voice: natural online female / male, or the phone's own TextToSpeech voice. */
    public static final int SPEECH_VOICE_FEMALE = 0;
    public static final int SPEECH_VOICE_MALE = 1;
    public static final int SPEECH_VOICE_SYSTEM = 2;
    public static final String[] SPEECH_VOICE_LABELS = {
            "Giọng nữ", "Giọng nam", "Giọng Google"
    };

    public static int getSpeechVoice(Context ctx) {
        int v = prefs(ctx).getInt("velo_speech_voice", SPEECH_VOICE_FEMALE);
        return v >= SPEECH_VOICE_FEMALE && v <= SPEECH_VOICE_SYSTEM ? v : SPEECH_VOICE_FEMALE;
    }

    public static void setSpeechVoice(Context ctx, int voice) {
        int v = voice >= SPEECH_VOICE_FEMALE && voice <= SPEECH_VOICE_SYSTEM ? voice : SPEECH_VOICE_FEMALE;
        prefs(ctx).edit().putInt("velo_speech_voice", v).apply();
    }

    /** Reader body text size in sp (15..26). */
    public static int getReaderTextSize(Context ctx) {
        int s = prefs(ctx).getInt("velo_reader_text_sp", 19);
        return Math.max(15, Math.min(26, s));
    }

    public static void setReaderTextSize(Context ctx, int sp) {
        prefs(ctx).edit().putInt("velo_reader_text_sp", Math.max(15, Math.min(26, sp))).apply();
    }

    public static boolean isVideoBarEnabled(Context ctx) {
        return prefs(ctx).getBoolean(KEY_VIDEO_BAR_ENABLED, true);
    }

    public static void setVideoBarEnabled(Context ctx, boolean enabled) {
        prefs(ctx).edit().putBoolean(KEY_VIDEO_BAR_ENABLED, enabled).apply();
    }

    public static boolean isBgPlayEnabled(Context ctx) {
        return prefs(ctx).getBoolean(KEY_BG_PLAY_ENABLED, true);
    }

    public static void setBgPlayEnabled(Context ctx, boolean enabled) {
        prefs(ctx).edit().putBoolean(KEY_BG_PLAY_ENABLED, enabled).apply();
    }

    public static boolean isShieldsEnabled(Context ctx) {
        return prefs(ctx).getBoolean(KEY_SHIELDS_ENABLED, true);
    }

    public static void setShieldsEnabled(Context ctx, boolean enabled) {
        prefs(ctx).edit().putBoolean(KEY_SHIELDS_ENABLED, enabled).apply();
    }

    public static boolean isShieldsAggressive(Context ctx) {
        return prefs(ctx).getBoolean(KEY_SHIELDS_AGGRESSIVE, true);
    }

    public static void setShieldsAggressive(Context ctx, boolean aggressive) {
        prefs(ctx).edit().putBoolean(KEY_SHIELDS_AGGRESSIVE, aggressive).apply();
    }

    public static boolean isCookieBlockEnabled(Context ctx) {
        return prefs(ctx).getBoolean(KEY_SHIELDS_COOKIE_BLOCK, true);
    }

    public static void setCookieBlockEnabled(Context ctx, boolean enabled) {
        prefs(ctx).edit().putBoolean(KEY_SHIELDS_COOKIE_BLOCK, enabled).apply();
    }

    public static boolean isCleanUrlsEnabled(Context ctx) {
        return prefs(ctx).getBoolean(KEY_SHIELDS_CLEAN_URLS, true);
    }

    public static void setCleanUrlsEnabled(Context ctx, boolean enabled) {
        prefs(ctx).edit().putBoolean(KEY_SHIELDS_CLEAN_URLS, enabled).apply();
    }

    public static boolean isBlockPopupsEnabled(Context ctx) {
        return prefs(ctx).getBoolean(KEY_BLOCK_POPUPS, true);
    }

    public static void setBlockPopupsEnabled(Context ctx, boolean enabled) {
        prefs(ctx).edit().putBoolean(KEY_BLOCK_POPUPS, enabled).apply();
    }

    public static boolean isBlockAutoRedirectsEnabled(Context ctx) {
        return prefs(ctx).getBoolean(KEY_BLOCK_AUTO_REDIRECTS, true);
    }

    public static void setBlockAutoRedirectsEnabled(Context ctx, boolean enabled) {
        prefs(ctx).edit().putBoolean(KEY_BLOCK_AUTO_REDIRECTS, enabled).apply();
    }

    /** 1.2.1: tapped links that an installed app owns open in that app. */
    public static boolean isOpenAppLinksEnabled(Context ctx) {
        return prefs(ctx).getBoolean(KEY_OPEN_APP_LINKS, true);
    }

    public static void setOpenAppLinksEnabled(Context ctx, boolean enabled) {
        prefs(ctx).edit().putBoolean(KEY_OPEN_APP_LINKS, enabled).apply();
    }
}
