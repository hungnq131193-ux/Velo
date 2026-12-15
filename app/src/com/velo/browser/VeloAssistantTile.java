package com.velo.browser;

import android.annotation.TargetApi;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ShortcutInfo;
import android.content.pm.ShortcutManager;
import android.graphics.drawable.Icon;
import android.os.Build;
import android.service.quicksettings.Tile;
import android.service.quicksettings.TileService;
import android.widget.Toast;

/**
 * 1.2.3: "Trợ lý Velo" quick-settings tile (pull down the shade, tap, talk) and the home-screen shortcut.
 */
@TargetApi(24)
public final class VeloAssistantTile extends TileService {

    private static final String TAG = "VeloAssistantTile";
    private static final String SHORTCUT_ID = "velo_assistant_pin";

    @Override
    public void onStartListening() {
        super.onStartListening();
        Tile t = getQsTile();
        if (t != null) {
            t.setState(Tile.STATE_INACTIVE);
            t.setLabel("Trợ lý Velo");
            if (Build.VERSION.SDK_INT >= 29) {
                t.setSubtitle("Chạm để nói");
            }
            t.updateTile();
        }
    }

    @Override
    public void onClick() {
        super.onClick();
        Intent i = voiceIntent(this);
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
            if (Build.VERSION.SDK_INT >= 34) {
                PendingIntent pi = PendingIntent.getActivity(this, 7303, i,
                        PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
                startActivityAndCollapse(pi);
            } else {
                startActivityAndCollapseLegacy(i);
            }
        } catch (RuntimeException e) {
            VeloLog.w(TAG, "tile launch", e);
        }
    }

    @SuppressWarnings("deprecation")
    private void startActivityAndCollapseLegacy(Intent i) {
        startActivityAndCollapse(i);
    }

    static Intent voiceIntent(Context ctx) {
        Intent i = new Intent(ctx, VeloAssistantActivity.class);
        i.setAction(VeloAssistantActivity.ACTION_VOICE);
        i.putExtra(VeloAssistantActivity.EXTRA_VOICE, true);
        return i;
    }

    /** Pins a "Trợ lý Velo" icon on the home screen (one tap → talk). */
    public static void requestPinShortcut(Context ctx) {
        if (Build.VERSION.SDK_INT < 26) {
            Toast.makeText(ctx, "Giữ biểu tượng Velo › Trợ lý Velo, rồi kéo ra màn hình chính", Toast.LENGTH_LONG).show();
            return;
        }
        try {
            ShortcutManager sm = ctx.getSystemService(ShortcutManager.class);
            if (sm == null || !sm.isRequestPinShortcutSupported()) {
                Toast.makeText(ctx, "Màn hình chính của máy không hỗ trợ thêm lối tắt", Toast.LENGTH_LONG).show();
                return;
            }
            Intent i = voiceIntent(ctx);
            ShortcutInfo info = new ShortcutInfo.Builder(ctx, SHORTCUT_ID)
                    .setShortLabel("Velo AI")
                    .setLongLabel("Trợ lý Velo")
                    .setIcon(Icon.createWithResource(ctx, ctx.getResources().getIdentifier("velo_assistant_shortcut", "drawable", ctx.getPackageName())))
                    .setIntent(i)
                    .build();
            sm.requestPinShortcut(info, null);
        } catch (RuntimeException e) {
            VeloLog.w(TAG, "pin", e);
            Toast.makeText(ctx, "Không thêm được lối tắt", Toast.LENGTH_SHORT).show();
        }
    }
}
