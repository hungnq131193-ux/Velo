package com.netease.cloudmusic;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

/**
 * Per-site choices made on the menu's site card (1.1.2): "Bản máy tính" and "Tự dịch" are remembered for
 * the site's registrable domain (m.example.vn and www.example.vn share one choice). Incognito never
 * writes here: the in-memory copy changes for the session only.
 */
public final class VeloSiteRules {

    private static final String PREFS = "velo_site_rules";
    private static final String KEY_DESKTOP = "desktop_sites_v112";
    private static final String KEY_TRANSLATE = "translate_sites_v112";
    /** Keeps the stored sets small; the oldest-by-name entries are not special, so just refuse past it. */
    static final int MAX_SITES = 500;

    private static Set<String> desktop;
    private static Set<String> translate;

    private VeloSiteRules() {
    }

    /** The key a choice is stored under: registrable domain of the URL's host, "" for non-web URLs. */
    public static String siteKey(String url) {
        if (url == null || !(url.startsWith("http://") || url.startsWith("https://"))) {
            return "";
        }
        String host = ShieldsMatcher.extractHost(url);
        if (host == null || host.isEmpty()) {
            return "";
        }
        String base = ShieldsMatcher.registrableDomain(host);
        return base == null ? "" : base;
    }

    public static boolean isDesktopSite(Context ctx, String url) {
        String k = siteKey(url);
        return !k.isEmpty() && load(ctx).contains(k);
    }

    public static boolean isAutoTranslateSite(Context ctx, String url) {
        String k = siteKey(url);
        loadAll(ctx);
        return !k.isEmpty() && translate.contains(k);
    }

    public static void setDesktopSite(Context ctx, String url, boolean on, boolean incognito) {
        loadAll(ctx);
        if (update(desktop, siteKey(url), on) && !incognito) {
            save(ctx, KEY_DESKTOP, desktop);
        }
    }

    public static void setAutoTranslateSite(Context ctx, String url, boolean on, boolean incognito) {
        loadAll(ctx);
        if (update(translate, siteKey(url), on) && !incognito) {
            save(ctx, KEY_TRANSLATE, translate);
        }
    }

    /** Adds/removes {@code key}; returns whether the set changed. */
    static boolean update(Set<String> set, String key, boolean on) {
        if (set == null || key == null || key.isEmpty()) {
            return false;
        }
        if (on) {
            return set.size() < MAX_SITES && set.add(key);
        }
        return set.remove(key);
    }

    /** Test hook: forget the cached sets so the next call reads the preferences again. */
    static synchronized void resetForTest(Set<String> desktopSites, Set<String> translateSites) {
        desktop = desktopSites;
        translate = translateSites;
    }

    static Set<String> desktopSnapshot() {
        return desktop == null ? Collections.<String>emptySet() : new HashSet<String>(desktop);
    }

    private static Set<String> load(Context ctx) {
        loadAll(ctx);
        return desktop;
    }

    private static synchronized void loadAll(Context ctx) {
        if (desktop != null && translate != null) {
            return;
        }
        if (ctx == null) {
            if (desktop == null) desktop = new HashSet<String>();
            if (translate == null) translate = new HashSet<String>();
            return;
        }
        SharedPreferences p = prefs(ctx);
        if (desktop == null) {
            desktop = new HashSet<String>(p.getStringSet(KEY_DESKTOP, Collections.<String>emptySet()));
        }
        if (translate == null) {
            translate = new HashSet<String>(p.getStringSet(KEY_TRANSLATE, Collections.<String>emptySet()));
        }
    }

    private static void save(Context ctx, String key, Set<String> set) {
        if (ctx == null) {
            return;
        }
        prefs(ctx).edit().putStringSet(key, new HashSet<String>(set)).apply();
    }

    private static SharedPreferences prefs(Context ctx) {
        return ctx.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }
}
