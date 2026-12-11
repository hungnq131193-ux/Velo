package com.netease.cloudmusic;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.net.Uri;
import android.os.Build;
import android.os.SystemClock;
import android.provider.Settings;
import android.widget.Toast;

/**
 * Makes Velo selectable as the system browser: asks for the browser role (Android 10+), or opens the
 * system "Default apps" screen where the role dialog is unavailable / auto-denied by the ROM.
 */
public final class VeloDefaultBrowser {

    public static final int REQUEST_CODE = 0x7e10;
    private static long requestedAt;

    private VeloDefaultBrowser() {
    }

    /** True when an http link opens in Velo without asking. */
    public static boolean isDefault(Context ctx) {
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                android.app.role.RoleManager rm = ctx.getSystemService(android.app.role.RoleManager.class);
                if (rm != null && rm.isRoleAvailable(android.app.role.RoleManager.ROLE_BROWSER)) {
                    return rm.isRoleHeld(android.app.role.RoleManager.ROLE_BROWSER);
                }
            }
            Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse("http://example.com/"));
            i.addCategory(Intent.CATEGORY_BROWSABLE);
            ResolveInfo ri = ctx.getPackageManager().resolveActivity(i, PackageManager.MATCH_DEFAULT_ONLY);
            return ri != null && ri.activityInfo != null && ctx.getPackageName().equals(ri.activityInfo.packageName);
        } catch (RuntimeException e) {
            return false;
        }
    }

    public static String subtitle(Context ctx) {
        return isDefault(ctx) ? "Đang dùng Velo làm trình duyệt mặc định"
                : "Mở mọi liên kết web bằng Velo • Chạm để chọn";
    }

    public static void request(Activity a) {
        if (isDefault(a)) {
            Toast.makeText(a, "Velo đã là trình duyệt mặc định", Toast.LENGTH_SHORT).show();
            return;
        }
        if (Build.VERSION.SDK_INT >= 29) {
            try {
                android.app.role.RoleManager rm = a.getSystemService(android.app.role.RoleManager.class);
                if (rm != null && rm.isRoleAvailable(android.app.role.RoleManager.ROLE_BROWSER)) {
                    requestedAt = SystemClock.elapsedRealtime();
                    a.startActivityForResult(rm.createRequestRoleIntent(android.app.role.RoleManager.ROLE_BROWSER),
                            REQUEST_CODE);
                    return;
                }
            } catch (RuntimeException e) {
                VeloLog.w("VeloDefaultBrowser", "role request failed", e);
            }
        }
        openSystemSettings(a);
    }

    /** Call from onActivityResult: if the ROM refused without showing anything, open its settings screen. */
    public static boolean onActivityResult(Activity a, int requestCode) {
        if (requestCode != REQUEST_CODE) {
            return false;
        }
        if (!isDefault(a) && SystemClock.elapsedRealtime() - requestedAt < 700) {
            openSystemSettings(a);
        }
        return true;
    }

    private static void openSystemSettings(Activity a) {
        Intent[] tries = {
                new Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS),
                new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + a.getPackageName())),
        };
        for (Intent i : tries) {
            try {
                a.startActivity(i);
                Toast.makeText(a, "Chọn Ứng dụng trình duyệt → Velo", Toast.LENGTH_LONG).show();
                return;
            } catch (ActivityNotFoundException | SecurityException e) {
                // try the next screen
            }
        }
        Toast.makeText(a, "Không mở được cài đặt ứng dụng mặc định", Toast.LENGTH_SHORT).show();
    }
}
