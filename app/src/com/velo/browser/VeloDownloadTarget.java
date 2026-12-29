package com.velo.browser;

import android.content.ContentValues;
import android.content.Context;
import android.media.MediaMuxer;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.ParcelFileDescriptor;
import android.provider.MediaStore;
import java.io.File;
import java.io.IOException;

/** (1.3.9) A finished video on its way into the Download folder: invisible to other apps until {@link #finish()}. */
final class VeloDownloadTarget {

    private final Context ctx;
    private final Uri uri;
    private final ParcelFileDescriptor fd;
    private final File file;

    private VeloDownloadTarget(Context ctx, Uri uri, ParcelFileDescriptor fd, File file) {
        this.ctx = ctx;
        this.uri = uri;
        this.fd = fd;
        this.file = file;
    }

    static VeloDownloadTarget create(Context ctx, String name) throws IOException {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ContentValues cv = new ContentValues();
            cv.put(MediaStore.Downloads.DISPLAY_NAME, name);
            cv.put(MediaStore.Downloads.MIME_TYPE, VeloFileDownloader.storeMime(name));
            cv.put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS);
            cv.put(MediaStore.Downloads.IS_PENDING, Integer.valueOf(1));
            Uri u = ctx.getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv);
            if (u != null) {
                ParcelFileDescriptor fd = null;
                try {
                    fd = ctx.getContentResolver().openFileDescriptor(u, "rw");
                } finally {
                    if (fd == null) {
                        ctx.getContentResolver().delete(u, null, null);
                    }
                }
                if (fd == null) {
                    throw new IOException("Không mở được thư mục Download");
                }
                return new VeloDownloadTarget(ctx, u, fd, null);
            }
        }
        File dir = ctx.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS);
        if (dir == null) {
            dir = ctx.getFilesDir();
        }
        if (!dir.exists() && !dir.mkdirs()) {
            VeloLog.i("VeloTarget", "dir check " + dir);
        }
        return new VeloDownloadTarget(ctx, null, null, VeloFileDownloader.uniqueFile(dir, name));
    }

    MediaMuxer muxer() throws IOException {
        return fd != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                ? new MediaMuxer(fd.getFileDescriptor(), MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
                : new MediaMuxer(file.getAbsolutePath(), MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
    }

    long length() {
        return fd != null ? fd.getStatSize() : file.length();
    }

    /** Address of the saved file as the downloads list keeps it. */
    String finish() throws IOException {
        if (fd == null) {
            return file.getAbsolutePath();
        }
        fd.close();
        ContentValues done = new ContentValues();
        done.put(MediaStore.Downloads.IS_PENDING, Integer.valueOf(0));
        ctx.getContentResolver().update(uri, done, null, null);
        return uri.toString();
    }

    void discard() {
        if (fd == null) {
            if (file.exists() && !file.delete()) {
                VeloLog.i("VeloTarget", "partial file left " + file);
            }
            return;
        }
        try {
            fd.close();
        } catch (IOException e) {
            VeloLog.w("VeloTarget", "close", e);
        }
        ctx.getContentResolver().delete(uri, null, null);
    }
}
