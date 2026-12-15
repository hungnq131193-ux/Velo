package com.velo.browser;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.net.Uri;
import android.os.Build;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * 1.2.1: web links that an installed app handles (Shopee, TikTok, Facebook, Lazada, Maps...) open in that app
 * when the user taps them, like a regular Android browser does.
 *
 * <p>Rules: only a tapped main-frame link (or the redirects that follow the tap for a few seconds) that leaves
 * the current site; never in incognito; never for Google sign-in/search or YouTube (Velo has its own YouTube
 * player, downloads and PiP). On Android 11+ the system decides with FLAG_ACTIVITY_REQUIRE_NON_BROWSER, so only
 * apps that really claim the link (verified App Links or links the user allowed) open; older Android compares the
 * link's handlers with the generic browser list. The page menu also offers "Mở trong ứng dụng" for the page.
 */
public final class VeloAppLinks {

    /** Redirects within this window after a tap count as part of the tap. */
    public static final long GESTURE_CHAIN_MS = 6000L;

    private static final String PROBE_URL = "https://velo-probe.invalid/";

    private VeloAppLinks() {
    }

    /** Hosts that stay in Velo even when an app claims them. */
    public static boolean isExcludedHost(String host) {
        if (host == null || host.isEmpty()) {
            return true;
        }
        String h = host.toLowerCase(Locale.ROOT);
        if (h.startsWith("www.")) {
            h = h.substring(4);
        }
        if (h.equals("youtube.com") || h.endsWith(".youtube.com") || h.equals("youtu.be")
                || h.equals("youtube-nocookie.com") || h.endsWith(".youtube-nocookie.com")) {
            return true;
        }
        if (h.equals("accounts.google.com") || h.equals("myaccount.google.com")
                || h.equals("google.com") || h.matches("google\\.[a-z.]{2,6}")
                || h.equals("consent.google.com") || h.equals("consent.youtube.com")) {
            return true;
        }
        return false;
    }

    /**
     * Whether a main-frame navigation should first try an installed app.
     *
     * @param originHost  host of the page the tap happened on (the current page, or the one recorded at the tap
     *                    for redirects)
     * @param userTap     the navigation itself carries a user gesture
     * @param inTapChain  a redirect / script hop within {@link #GESTURE_CHAIN_MS} after a tap
     */
    public static boolean shouldTryApp(boolean enabled, boolean incognito, boolean mainFrame, String target,
                                       String originHost, boolean userTap, boolean inTapChain) {
        if (!enabled || incognito || !mainFrame || target == null) {
            return false;
        }
        String lower = target.toLowerCase(Locale.ROOT);
        if (!lower.startsWith("https://") && !lower.startsWith("http://")) {
            return false;
        }
        if (!userTap && !inTapChain) {
            return false;
        }
        String dest = UrlClassifier.extractHost(target);
        if (isExcludedHost(dest)) {
            return false;
        }
        if (originHost == null || originHost.isEmpty()) {
            return true; // tapped from a Velo page (new tab page, bookmarks...)
        }
        return !ShieldsMatcher.isSameSite(originHost, dest);
    }

    /** Starts the app that owns {@code url}; false when only browsers handle it. */
    public static boolean launchIfAppHandles(Activity act, String url) {
        if (act == null || url == null) {
            return false;
        }
        Intent i = viewIntent(url);
        if (Build.VERSION.SDK_INT >= 30) {
            i.addFlags(Intent.FLAG_ACTIVITY_REQUIRE_NON_BROWSER);
            try {
                act.startActivity(i);
                return true;
            } catch (ActivityNotFoundException e) {
                return false;
            } catch (RuntimeException e) {
                VeloLog.w("VeloAppLinks", "launch failed", e);
                return false;
            }
        }
        List<ResolveInfo> apps = appHandlers(act, url, PackageManager.MATCH_DEFAULT_ONLY);
        if (apps.isEmpty()) {
            return false;
        }
        if (apps.size() == 1) {
            i.setPackage(apps.get(0).activityInfo.packageName);
        }
        try {
            act.startActivity(i);
            return true;
        } catch (RuntimeException e) {
            VeloLog.w("VeloAppLinks", "launch failed", e);
            return false;
        }
    }

    /** Name of an installed app that can open {@code url} (for the menu), or null. */
    public static String appLabelFor(Context ctx, String url) {
        List<ResolveInfo> apps = appHandlers(ctx, url, 0);
        if (apps.isEmpty()) {
            return null;
        }
        try {
            CharSequence l = apps.get(0).loadLabel(ctx.getPackageManager());
            return l == null ? null : l.toString();
        } catch (RuntimeException e) {
            return null;
        }
    }

    /** Menu action: opens the page in its app (explicit choice, so unverified handlers count too). */
    public static boolean openInApp(Activity act, String url) {
        List<ResolveInfo> apps = appHandlers(act, url, 0);
        if (apps.isEmpty()) {
            return false;
        }
        Intent i = viewIntent(url);
        if (apps.size() == 1) {
            i.setPackage(apps.get(0).activityInfo.packageName);
        } else {
            i = Intent.createChooser(i, "Mở bằng");
        }
        try {
            act.startActivity(i);
            return true;
        } catch (RuntimeException e) {
            VeloLog.w("VeloAppLinks", "open in app failed", e);
            return false;
        }
    }

    static Intent viewIntent(String url) {
        Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
        i.addCategory(Intent.CATEGORY_BROWSABLE);
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        return i;
    }

    /** Non-browser activities that handle {@code url}. */
    static List<ResolveInfo> appHandlers(Context ctx, String url, int flags) {
        List<ResolveInfo> out = new ArrayList<>();
        if (ctx == null || url == null) {
            return out;
        }
        String lower = url.toLowerCase(Locale.ROOT);
        if (!lower.startsWith("https://") && !lower.startsWith("http://")) {
            return out;
        }
        if (isExcludedHost(UrlClassifier.extractHost(url))) {
            return out;
        }
        try {
            PackageManager pm = ctx.getPackageManager();
            Set<String> browsers = new HashSet<>();
            for (ResolveInfo r : pm.queryIntentActivities(viewIntent(PROBE_URL), PackageManager.MATCH_ALL)) {
                if (r.activityInfo != null) {
                    browsers.add(r.activityInfo.packageName);
                }
            }
            String self = ctx.getPackageName();
            for (ResolveInfo r : pm.queryIntentActivities(viewIntent(url), flags)) {
                if (r.activityInfo == null) {
                    continue;
                }
                String p = r.activityInfo.packageName;
                if (p.equals(self) || browsers.contains(p)) {
                    continue;
                }
                out.add(r);
            }
        } catch (RuntimeException e) {
            VeloLog.w("VeloAppLinks", "query failed", e);
        }
        return out;
    }
}
