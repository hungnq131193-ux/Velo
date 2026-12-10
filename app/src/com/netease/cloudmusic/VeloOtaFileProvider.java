package com.netease.cloudmusic;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;
import java.io.File;
import java.io.FileNotFoundException;

/**
 * Minimal pure-SDK {@link ContentProvider} serving ONLY Velo's verified OTA update package
 * ({@code cacheDir/ota/velo-update.apk}) read-only to Android's system PackageInstaller.
 */
public final class VeloOtaFileProvider extends ContentProvider {

    public static final String AUTHORITY = "com.netease.cloudmusic.otafileprovider";
    public static final String APK_MIME = "application/vnd.android.package-archive";
    private static final String OTA_DIR = "ota";
    private static final String OTA_FILE = "velo-update.apk";

    public static File getTargetApkFile(Context ctx) {
        File dir = new File(ctx.getCacheDir(), OTA_DIR);
        if (!dir.exists() && !dir.mkdirs()) {
            VeloLog.i("VeloOtaProvider", "OTA cache dir check: " + dir);
        }
        return new File(dir, OTA_FILE);
    }

    public static Uri getUriForOtaApk(Context ctx) {
        return new Uri.Builder()
                .scheme("content")
                .authority(AUTHORITY)
                .appendPath(OTA_DIR)
                .appendPath(OTA_FILE)
                .build();
    }

    @Override
    public boolean onCreate() {
        return true;
    }

    private File resolveValidatedFile(Uri uri) throws FileNotFoundException {
        Context ctx = getContext();
        if (ctx == null || uri == null || !AUTHORITY.equals(uri.getAuthority())) {
            throw new FileNotFoundException("Invalid OTA URI");
        }
        String path = uri.getPath();
        if (!("/" + OTA_DIR + "/" + OTA_FILE).equals(path)) {
            throw new FileNotFoundException("Disallowed OTA path: " + path);
        }
        File f = getTargetApkFile(ctx);
        if (!f.isFile()) {
            throw new FileNotFoundException("OTA APK not found");
        }
        return f;
    }

    @Override
    public Cursor query(Uri uri, String[] projection, String selection,
                        String[] selectionArgs, String sortOrder) {
        final File f;
        try {
            f = resolveValidatedFile(uri);
        } catch (FileNotFoundException e) {
            VeloLog.w("VeloOtaProvider", "Query missing OTA file", e);
            return null;
        }
        String[] cols = projection != null
                ? projection
                : new String[]{OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE};
        String[] finalCols = new String[cols.length];
        Object[] values = new Object[cols.length];
        int count = 0;
        for (String col : cols) {
            if (OpenableColumns.DISPLAY_NAME.equals(col)) {
                finalCols[count] = OpenableColumns.DISPLAY_NAME;
                values[count++] = f.getName();
            } else if (OpenableColumns.SIZE.equals(col)) {
                finalCols[count] = OpenableColumns.SIZE;
                values[count++] = Long.valueOf(f.length());
            }
        }
        String[] trimmedCols = new String[count];
        Object[] trimmedVals = new Object[count];
        System.arraycopy(finalCols, 0, trimmedCols, 0, count);
        System.arraycopy(values, 0, trimmedVals, 0, count);
        MatrixCursor cursor = new MatrixCursor(trimmedCols, 1);
        cursor.addRow(trimmedVals);
        return cursor;
    }

    @Override
    public String getType(Uri uri) {
        return APK_MIME;
    }

    @Override
    public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        if (mode != null && !("r".equals(mode))) {
            throw new SecurityException("Read-only OTA provider");
        }
        File f = resolveValidatedFile(uri);
        return ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY);
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
        throw new UnsupportedOperationException("Read-only OTA provider");
    }

    @Override
    public int delete(Uri uri, String selection, String[] selectionArgs) {
        throw new UnsupportedOperationException("Read-only OTA provider");
    }

    @Override
    public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) {
        throw new UnsupportedOperationException("Read-only OTA provider");
    }
}
