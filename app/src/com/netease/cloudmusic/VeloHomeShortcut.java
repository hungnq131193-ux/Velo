package com.netease.cloudmusic;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ComponentName;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ShortcutInfo;
import android.content.pm.ShortcutManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.drawable.Icon;
import android.os.Build;
import android.widget.Toast;

import java.io.InputStream;

/**
 * Home-screen shortcut carrying Velo's own icon.
 *
 * <p>This build uses the package name {@code com.netease.cloudmusic}, so system themes that map icons by
 * package name (Honor/Huawei) draw another app's icon on the launcher entry. A pinned shortcut carries its
 * own bitmap, read from assets (not from resources, which a theme engine may replace), so it keeps the
 * Velo icon.
 */
public final class VeloHomeShortcut {

    private static final String TAG = "VeloHomeShortcut";
    private static final String SHORTCUT_ID = "velo_home_icon";
    private static final String ICON_ASSET = "velo_icon.png";
    private static final String PREFS = "velo_home_shortcut";
    private static final String KEY_OFFERED = "offered_v1";

    private VeloHomeShortcut() {
    }

    public static boolean isSupported(Context ctx) {
        if (Build.VERSION.SDK_INT < 26) {
            return false;
        }
        ShortcutManager sm = ctx.getSystemService(ShortcutManager.class);
        return sm != null && sm.isRequestPinShortcutSupported();
    }

    /** Asks the launcher to pin a "Velo" shortcut with the Velo icon. */
    public static void requestPin(Context ctx) {
        if (!isSupported(ctx)) {
            Toast.makeText(ctx, "Màn hình chính của máy không hỗ trợ thêm lối tắt", Toast.LENGTH_LONG).show();
            return;
        }
        Bitmap icon = loadIcon(ctx);
        if (icon == null) {
            Toast.makeText(ctx, "Không tải được biểu tượng Velo", Toast.LENGTH_LONG).show();
            return;
        }
        Intent launch = new Intent(Intent.ACTION_MAIN);
        launch.addCategory(Intent.CATEGORY_LAUNCHER);
        launch.setComponent(new ComponentName(ctx, VeloBrowserActivity.class));
        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
            ShortcutInfo info = new ShortcutInfo.Builder(ctx, SHORTCUT_ID)
                    .setShortLabel("Velo")
                    .setLongLabel("Velo")
                    .setIcon(Icon.createWithBitmap(icon))
                    .setIntent(launch)
                    .build();
            ShortcutManager sm = ctx.getSystemService(ShortcutManager.class);
            sm.requestPinShortcut(info, null);
        } catch (RuntimeException e) {
            VeloLog.w(TAG, "requestPinShortcut failed", e);
            Toast.makeText(ctx, "Không thêm được lối tắt", Toast.LENGTH_LONG).show();
        }
    }

    /** One-time offer on first launch (only where the launcher supports pinning). */
    public static void offerOnce(final Activity activity) {
        if (!isSupported(activity)) {
            return;
        }
        SharedPreferences p = activity.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        if (p.getBoolean(KEY_OFFERED, false)) {
            return;
        }
        p.edit().putBoolean(KEY_OFFERED, true).apply();
        new AlertDialog.Builder(activity)
                .setTitle("Biểu tượng Velo")
                .setMessage("Nếu chủ đề của máy hiển thị biểu tượng của ứng dụng khác cho Velo, hãy thêm lối tắt "
                        + "Velo (giữ đúng biểu tượng Velo) ra màn hình chính. Có thể làm lại trong Cài đặt.")
                .setPositiveButton("Thêm lối tắt", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dlg, int which) {
                        requestPin(activity);
                    }
                })
                .setNegativeButton("Để sau", null)
                .show();
    }

    private static Bitmap loadIcon(Context ctx) {
        InputStream in = null;
        try {
            in = ctx.getAssets().open(ICON_ASSET);
            return BitmapFactory.decodeStream(in);
        } catch (Exception e) {
            VeloLog.w(TAG, "load icon asset failed", e);
            return null;
        } finally {
            if (in != null) {
                try {
                    in.close();
                } catch (Exception e) {
                    VeloLog.w(TAG, "close icon asset failed", e);
                }
            }
        }
    }
}
