package com.netease.cloudmusic;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;
import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;

/**
 * "Ủng hộ tác giả": compact sheet with the MBBank VietQR code, account number (copy) and save-QR.
 */
public final class VeloDonate {

    public static final String BANK = "MBBank";
    public static final String HOLDER = "NGUYEN QUOC HUNG";
    public static final String ACCOUNT = "89988889993";
    public static final String VIETQR_PAYLOAD =
            "00020101021138570010A000000727012700069704220113VQRQADDIL20100208QRIBFTTA53037045802VN62150107NPS68690800630441FB";
    public static final String HEART_ICON =
            "M12 20.2l-1.2-1.1C6.4 15.2 3.6 12.6 3.6 9.4 3.6 6.8 5.6 4.8 8.2 4.8c1.5 0 2.9.7 3.8 1.8.9-1.1 2.3-1.8 3.8-1.8 2.6 0 4.6 2 4.6 4.6 0 3.2-2.8 5.8-7.2 9.7z";

    public static final int QR_SIZE = 41;
    private static final int QUIET = 3;

    /** 41x41 (version 6) VietQR bit matrix of {@link #VIETQR_PAYLOAD}; bit 40 = leftmost column. */
    private static final long[] QR_ROWS = new long[]{
        0x1FD5129917FL, 0x10450ADDB41L, 0x174D1CE865DL, 0x174C00C0D5DL,
        0x174D6D5385DL, 0x104C0179C41L, 0x1FD5555557FL, 0x001EC75F000L,
        0x1B412340F41L, 0x13013333397L, 0x127E6C3E124L, 0x01894835CB0L,
        0x0767DF676C1L, 0x090C92792D7L, 0x15FF94166EBL, 0x088622127DDL,
        0x1C44CA2F88EL, 0x04AEC217EB1L, 0x1AE222F36F9L, 0x020D4F1C41DL,
        0x0F40C242FE7L, 0x0791553339EL, 0x00CE75B6DB6L, 0x02831E718F9L,
        0x154E7A466CFL, 0x0E9091721DCL, 0x1C6DB69B779L, 0x04B50155057L,
        0x01D16D2F48BL, 0x14064917AB2L, 0x1CF1DFBEFC7L, 0x1E32F0187DEL,
        0x1E6E1342DF7L, 0x001F8F33315L, 0x1FCBA1EAB5CL, 0x10438641910L,
        0x1752AB667F3L, 0x1759C67A327L, 0x17482743711L, 0x105D51556D5L,
        0x1FDAE80F538L
    };

    private VeloDonate() {}

    public static boolean isDark(int row, int col) {
        if (row < 0 || row >= QR_SIZE || col < 0 || col >= QR_SIZE) return false;
        return ((QR_ROWS[row] >>> (40 - col)) & 1L) != 0L;
    }

    /** "8998 8889 993" */
    public static String groupedAccount() {
        String d = ACCOUNT;
        return d.length() == 11 ? d.substring(0, 4) + " " + d.substring(4, 8) + " " + d.substring(8) : d;
    }

    /** Plain square modules, black on white, quiet zone included: always scannable. */
    static void drawQr(Canvas canvas, float left, float top, float size, Paint paint, RectF rect) {
        int grid = QR_SIZE + QUIET * 2;
        float cell = size / grid;
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(Color.WHITE);
        rect.set(left, top, left + size, top + size);
        canvas.drawRoundRect(rect, cell * 2f, cell * 2f, paint);
        paint.setColor(0xFF111318);
        for (int r = 0; r < QR_SIZE; r++) {
            for (int c = 0; c < QR_SIZE; c++) {
                if (!isDark(r, c)) continue;
                float x = left + (QUIET + c) * cell;
                float y = top + (QUIET + r) * cell;
                // +0.5px overlap avoids hairline gaps between neighbouring modules.
                canvas.drawRect(x, y, x + cell + 0.5f, y + cell + 0.5f, paint);
            }
        }
    }

    static final class QrView extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF rect = new RectF();

        QrView(Context ctx) {
            super(ctx);
            setContentDescription("Mã VietQR " + BANK + " " + ACCOUNT);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float side = Math.min(getWidth(), getHeight());
            drawQr(canvas, (getWidth() - side) / 2f, (getHeight() - side) / 2f, side, paint, rect);
        }
    }

    public static void show(Context ctx, final boolean incognito) {
        Context c = ctx;
        while (c instanceof android.content.ContextWrapper && !(c instanceof Activity)) {
            c = ((android.content.ContextWrapper) c).getBaseContext();
        }
        if (!(c instanceof Activity)) return;
        final Activity act = (Activity) c;
        if (act.isFinishing()) return;
        final VeloSheet sheet = new VeloSheet(act, incognito);
        sheet.title("Ủng hộ tác giả", "Nếu Velo hữu ích, mời mình một ly cà phê nhé");

        LinearLayout body = sheet.body();
        QrView qr = new QrView(act);
        LinearLayout.LayoutParams qlp = new LinearLayout.LayoutParams(VeloTheme.dp(act, 200), VeloTheme.dp(act, 200));
        qlp.gravity = Gravity.CENTER_HORIZONTAL;
        body.addView(qr, qlp);

        TextView acc = VeloTheme.text(act, groupedAccount(), 18f, VeloTheme.textPrimary(act, incognito), true);
        acc.setGravity(Gravity.CENTER);
        acc.setPadding(0, VeloTheme.dp(act, 12), 0, 0);
        body.addView(acc, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView who = VeloTheme.text(act, BANK + " · " + HOLDER, 13f, VeloTheme.textSecondary(act, incognito), false);
        who.setGravity(Gravity.CENTER);
        who.setPadding(0, VeloTheme.dp(act, 2), 0, VeloTheme.dp(act, 4));
        body.addView(who, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));

        sheet.buttons(new String[]{"Sao chép số tài khoản", "Lưu mã QR vào ảnh"}, new Runnable[]{
                new Runnable() {
                    @Override
                    public void run() {
                        toast(act, copyAccount(act) ? "Đã sao chép số tài khoản" : "Không sao chép được");
                    }
                },
                new Runnable() {
                    @Override
                    public void run() {
                        toast(act, saveQr(act) ? "Đã lưu mã QR vào Ảnh" : "Không lưu được mã QR");
                    }
                }
        });
        sheet.show();
    }

    static boolean copyAccount(Context ctx) {
        try {
            ClipboardManager cm = (ClipboardManager) ctx.getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm == null) return false;
            cm.setPrimaryClip(ClipData.newPlainText("STK " + BANK, ACCOUNT));
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    /** 900x1080 PNG: QR + account lines, saved to Pictures/Velo. */
    static Bitmap renderCard() {
        int w = 900, h = 1080;
        Bitmap bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(bmp);
        c.drawColor(Color.WHITE);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        RectF rect = new RectF();
        drawQr(c, 90, 60, 720, p, rect);
        p.setTextAlign(Paint.Align.CENTER);
        p.setColor(0xFF111318);
        p.setTextSize(64f);
        p.setFakeBoldText(true);
        c.drawText(groupedAccount(), w / 2f, 880, p);
        p.setFakeBoldText(false);
        p.setTextSize(40f);
        p.setColor(0xFF5A606C);
        c.drawText(BANK + " · " + HOLDER, w / 2f, 950, p);
        p.setTextSize(32f);
        c.drawText("Ủng hộ tác giả Velo", w / 2f, 1010, p);
        return bmp;
    }

    @SuppressWarnings("deprecation")
    static boolean saveQr(Context ctx) {
        Bitmap bmp = null;
        OutputStream os = null;
        Uri uri = null;
        try {
            bmp = renderCard();
            String name = "Velo-ung-ho-" + System.currentTimeMillis() + ".png";
            ContentResolver cr = ctx.getContentResolver();
            if (Build.VERSION.SDK_INT >= 29) {
                ContentValues v = new ContentValues();
                v.put(MediaStore.Images.Media.DISPLAY_NAME, name);
                v.put(MediaStore.Images.Media.MIME_TYPE, "image/png");
                v.put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/Velo");
                v.put(MediaStore.Images.Media.IS_PENDING, 1);
                uri = cr.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, v);
                if (uri == null) return false;
                os = cr.openOutputStream(uri);
                if (os == null || !bmp.compress(Bitmap.CompressFormat.PNG, 100, os)) {
                    cr.delete(uri, null, null);
                    return false;
                }
                os.close();
                os = null;
                ContentValues done = new ContentValues();
                done.put(MediaStore.Images.Media.IS_PENDING, 0);
                cr.update(uri, done, null, null);
                return true;
            }
            // API 24-28: app-specific Pictures folder (no storage permission), then index it.
            File dir = ctx.getExternalFilesDir(Environment.DIRECTORY_PICTURES);
            if (dir == null) return false;
            if (!dir.exists() && !dir.mkdirs()) return false;
            File f = new File(dir, name);
            os = new FileOutputStream(f);
            boolean ok = bmp.compress(Bitmap.CompressFormat.PNG, 100, os);
            os.close();
            os = null;
            if (ok) {
                android.media.MediaScannerConnection.scanFile(ctx, new String[]{f.getAbsolutePath()},
                        new String[]{"image/png"}, null);
            }
            return ok;
        } catch (Throwable t) {
            if (uri != null) {
                try {
                    ctx.getContentResolver().delete(uri, null, null);
                } catch (Throwable e) {
                    VeloLog.w("VeloDonate", "Cleanup failed", e);
                }
            }
            return false;
        } finally {
            if (os != null) {
                try {
                    os.close();
                } catch (Throwable e) {
                    VeloLog.w("VeloDonate", "Cleanup failed", e);
                }
            }
            if (bmp != null) bmp.recycle();
        }
    }

    private static void toast(Context ctx, String msg) {
        Toast.makeText(ctx, msg, Toast.LENGTH_SHORT).show();
    }
}
