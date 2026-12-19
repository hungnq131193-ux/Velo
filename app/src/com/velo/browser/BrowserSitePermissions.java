package com.velo.browser;

import android.content.pm.PackageManager;
import android.os.Build;

/** Camera / microphone / location requests of pages and the Android permissions behind them. */
final class BrowserSitePermissions {

    private static final String TAG = "VeloBrowser";

    private final VeloBrowserActivity ui;

    BrowserSitePermissions(VeloBrowserActivity ui) {
        this.ui = ui;
    }

    private Runnable sitePermGranted;
    private Runnable sitePermDenied;

    static String sitePermissionKey(String origin, boolean mic, boolean cam) {
        String o = origin == null ? "" : origin.trim().toLowerCase(java.util.Locale.ROOT);
        while (o.endsWith("/")) {
            o = o.substring(0, o.length() - 1);
        }
        return o + "|" + (mic ? "m" : "") + (cam ? "c" : "");
    }

    static String sitePermissionLabel(boolean mic, boolean cam) {
        return mic && cam ? "camera và micro" : cam ? "camera" : "micro";
    }

    /** True when the Android permissions suffice: all of them, or any one of them with {@code anyOf}. */
    static boolean permissionsSatisfied(boolean[] granted, boolean anyOf) {
        if (granted == null || granted.length == 0) {
            return true;
        }
        boolean any = false;
        boolean all = true;
        for (boolean g : granted) {
            any |= g;
            all &= g;
        }
        return anyOf ? any : all;
    }

    boolean androidPermissionsHeld(String[] perms, boolean anyOf) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) {
            return true;
        }
        boolean[] g = new boolean[perms.length];
        for (int i = 0; i < perms.length; i++) {
            g[i] = ui.checkSelfPermission(perms[i]) == PackageManager.PERMISSION_GRANTED;
        }
        return permissionsSatisfied(g, anyOf);
    }

    /** Runs {@code granted} once Android granted {@code perms} (asking the user when needed), else {@code denied}. */
    void withAndroidPermissions(String[] perms, boolean anyOf, Runnable granted, Runnable denied) {
        if (androidPermissionsHeld(perms, anyOf)) {
            granted.run();
            return;
        }
        if (ui.sitePermNeeded != null || ui.isFinishing()) {
            denied.run(); // one system question at a time
            return;
        }
        ui.sitePermNeeded = perms;
        ui.sitePermAnyOf = anyOf;
        sitePermGranted = granted;
        sitePermDenied = denied;
        try {
            ui.requestPermissions(perms, VeloBrowserActivity.REQ_SITE_PERMISSION);
        } catch (RuntimeException e) {
            VeloLog.w(TAG, "permission request", e);
            finishSitePermission(false);
        }
    }

    void finishSitePermission(boolean ok) {
        Runnable g = sitePermGranted;
        Runnable d = sitePermDenied;
        ui.sitePermNeeded = null;
        sitePermGranted = null;
        sitePermDenied = null;
        Runnable r = ok ? g : d;
        if (r != null) {
            r.run();
        }
    }
}
