package com.netease.cloudmusic;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Build;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.Collection;
import java.util.HashSet;
import java.util.Set;

/**
 * (1.1.5) Tab previews and site icons kept on disk (files/tab_thumbs), so the tab grid still shows
 * every page after Android dropped the bitmaps from memory, killed the app in the background, or
 * the tab was restored without loading. Normal tabs only: incognito never touches the disk.
 * All file work runs on {@link VeloExecutors#io()}; results come back on the main thread.
 */
final class TabThumbStore {

    interface Loaded {
        /** Main thread. Either bitmap may be null. */
        void onLoaded(String tabId, Bitmap thumb, Bitmap favicon);
    }

    static final String DIR = "tab_thumbs";
    private static final int QUALITY = 72;

    private TabThumbStore() {
    }

    /** File name stem for a tab id: only safe characters, so an id can never leave the folder. */
    static String safeName(String id) {
        if (id == null || id.isEmpty()) {
            return null;
        }
        StringBuilder b = new StringBuilder(id.length());
        for (int i = 0; i < id.length() && b.length() < 64; i++) {
            char c = id.charAt(i);
            if ((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9') || c == '-' || c == '_') {
                b.append(c);
            }
        }
        return b.length() == 0 ? null : b.toString();
    }

    /** Stem of a stored file ("abc.t.jpg" / "abc.f.png" → "abc"), or null for anything else. */
    static String stemOf(String fileName) {
        if (fileName == null) {
            return null;
        }
        int dot = fileName.indexOf('.');
        return dot > 0 ? fileName.substring(0, dot) : null;
    }

    private static File dir(Context ctx) {
        File d = new File(ctx.getFilesDir(), DIR);
        if (!d.isDirectory() && !d.mkdirs()) {
            return null;
        }
        return d;
    }

    /**
     * Saves a copy of the preview (the live bitmap is reused for the next capture, so it is copied
     * here on the calling thread: 270×338, well under a millisecond).
     */
    static void saveThumb(Context ctx, String tabId, Bitmap bmp) {
        save(ctx, tabId, bmp, ".t.jpg", true);
    }

    static void saveFavicon(Context ctx, String tabId, Bitmap bmp) {
        save(ctx, tabId, bmp, ".f.png", false);
    }

    private static void save(Context ctx, String tabId, Bitmap bmp, final String suffix, final boolean lossy) {
        final String stem = safeName(tabId);
        if (ctx == null || stem == null || bmp == null || bmp.isRecycled()) {
            return;
        }
        final Bitmap copy;
        try {
            copy = bmp.copy(Bitmap.Config.ARGB_8888, false);
        } catch (RuntimeException | OutOfMemoryError e) {
            VeloLog.w("TabThumbStore", "copy skipped", e);
            return;
        }
        if (copy == null) {
            return;
        }
        final Context app = ctx.getApplicationContext();
        VeloExecutors.io(new Runnable() {
            @Override
            public void run() {
                File d = dir(app);
                if (d == null) {
                    return;
                }
                File tmp = new File(d, stem + suffix + ".tmp");
                File out = new File(d, stem + suffix);
                try (FileOutputStream fo = new FileOutputStream(tmp)) {
                    copy.compress(lossy ? Bitmap.CompressFormat.JPEG : Bitmap.CompressFormat.PNG, QUALITY, fo);
                } catch (IOException e) {
                    VeloLog.w("TabThumbStore", "write failed", e);
                    if (!tmp.delete()) {
                        VeloLog.w("TabThumbStore", "tmp left behind", null);
                    }
                    return;
                }
                if (!tmp.renameTo(out)) {
                    VeloLog.w("TabThumbStore", "rename failed", null);
                }
            }
        });
    }

    /** Reads the stored preview + icon of each tab id; {@code cb} runs once per id that has something. */
    static void load(Context ctx, final Collection<String> tabIds, final Loaded cb) {
        if (ctx == null || tabIds == null || tabIds.isEmpty() || cb == null) {
            return;
        }
        final Context app = ctx.getApplicationContext();
        final String[] ids = tabIds.toArray(new String[0]);
        VeloExecutors.io(new Runnable() {
            @Override
            public void run() {
                File d = new File(app.getFilesDir(), DIR);
                if (!d.isDirectory()) {
                    return;
                }
                for (final String id : ids) {
                    String stem = safeName(id);
                    if (stem == null) {
                        continue;
                    }
                    final Bitmap thumb = decode(new File(d, stem + ".t.jpg"), true);
                    final Bitmap fav = decode(new File(d, stem + ".f.png"), false);
                    if (thumb == null && fav == null) {
                        continue;
                    }
                    VeloExecutors.main(new Runnable() {
                        @Override
                        public void run() {
                            cb.onLoaded(id, thumb, fav);
                        }
                    });
                }
            }
        });
    }

    private static Bitmap decode(File f, boolean rgb565) {
        if (!f.isFile()) {
            return null;
        }
        try {
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inPreferredConfig = rgb565 && Build.VERSION.SDK_INT >= 26 ? Bitmap.Config.RGB_565 : Bitmap.Config.ARGB_8888;
            return BitmapFactory.decodeFile(f.getAbsolutePath(), o);
        } catch (RuntimeException | OutOfMemoryError e) {
            VeloLog.w("TabThumbStore", "decode failed", e);
            return null;
        }
    }

    /** Deletes files of tabs that no longer exist (run at start, after the tab list is known). */
    static void prune(Context ctx, Collection<String> liveIds) {
        if (ctx == null) {
            return;
        }
        final Set<String> keep = new HashSet<>();
        if (liveIds != null) {
            for (String id : liveIds) {
                String s = safeName(id);
                if (s != null) {
                    keep.add(s);
                }
            }
        }
        final Context app = ctx.getApplicationContext();
        VeloExecutors.idle(new Runnable() {
            @Override
            public void run() {
                File d = new File(app.getFilesDir(), DIR);
                File[] files = d.listFiles();
                if (files == null) {
                    return;
                }
                for (File f : files) {
                    if (!keep.contains(stemOf(f.getName())) && !f.delete()) {
                        VeloLog.w("TabThumbStore", "could not delete " + f.getName(), null);
                    }
                }
            }
        });
    }
}
