package com.netease.cloudmusic;

import android.app.Activity;
import android.content.Context;
import android.print.PrintAttributes;
import android.print.PrintDocumentAdapter;
import android.print.PrintManager;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.ValueCallback;
import android.webkit.WebView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * "Lưu trang": PDF through the system print dialog, and offline copies saved as web archives (.mht) in the
 * app's private storage. Offline copies open in a normal tab from file:// — only files inside this folder
 * are ever opened that way (see {@link #isOfflineUrl}).
 */
public final class VeloOfflinePages {

    private static final String TAG = "VeloOffline";
    static final String DIR = "offline_pages";
    private static final String INDEX = "index.tsv";

    public static final class Entry {
        public final String file;
        public final String title;
        public final String url;
        public final long timeMs;

        Entry(String file, String title, String url, long timeMs) {
            this.file = file;
            this.title = title;
            this.url = url;
            this.timeMs = timeMs;
        }
    }

    public interface Opener {
        void openOfflineFile(File file);
    }

    private VeloOfflinePages() {
    }

    // ---------------------------------------------------------------- pure helpers (unit-tested)

    /** File-system safe ASCII base name from a page title (max 60 chars). */
    public static String safeName(String title) {
        String t = title != null ? title.trim() : "";
        // ASCII only, so file:// URLs never need percent-encoding (Vietnamese marks are dropped: "Đà Nẵng" -> "Da_Nang")
        t = java.text.Normalizer.normalize(t.replace('đ', 'd').replace('Đ', 'D'), java.text.Normalizer.Form.NFD);
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < t.length() && sb.length() < 60; i++) {
            char c = t.charAt(i);
            if ((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9')) {
                sb.append(c);
            } else if (Character.getType(c) == Character.NON_SPACING_MARK) {
                continue;
            } else if (sb.length() > 0 && sb.charAt(sb.length() - 1) != '_') {
                sb.append('_');
            }
        }
        while (sb.length() > 0 && sb.charAt(sb.length() - 1) == '_') {
            sb.setLength(sb.length() - 1);
        }
        return sb.length() > 0 ? sb.toString() : "trang";
    }

    static String clean(String s) {
        return s == null ? "" : s.replace('\t', ' ').replace('\n', ' ').replace('\r', ' ');
    }

    static String indexLine(Entry e) {
        return clean(e.file) + "\t" + clean(e.title) + "\t" + clean(e.url) + "\t" + e.timeMs;
    }

    static List<Entry> parseIndex(String text) {
        List<Entry> out = new ArrayList<Entry>();
        if (text == null) {
            return out;
        }
        for (String line : text.split("\n")) {
            String[] p = line.split("\t", -1);
            if (p.length < 4 || p[0].isEmpty() || p[0].contains("/") || p[0].contains("..")) {
                continue;
            }
            long t;
            try {
                t = Long.parseLong(p[3].trim());
            } catch (NumberFormatException ex) {
                continue;
            }
            out.add(new Entry(p[0], p[1], p[2], t));
        }
        return out;
    }

    /** True only for file:// URLs that point inside the offline folder (no "..", no other files). */
    public static boolean isOfflineUrl(String dirPath, String url) {
        if (url == null || dirPath == null || dirPath.isEmpty() || !url.startsWith("file://")) {
            return false;
        }
        String path = url.substring("file://".length());
        int q = path.indexOf('?');
        if (q >= 0) {
            path = path.substring(0, q);
        }
        int h = path.indexOf('#');
        if (h >= 0) {
            path = path.substring(0, h);
        }
        String prefix = dirPath.endsWith("/") ? dirPath : dirPath + "/";
        return path.startsWith(prefix) && !path.contains("..") && path.endsWith(".mht")
                && path.indexOf('/', prefix.length()) < 0;
    }

    // ---------------------------------------------------------------- storage

    public static File dir(Context ctx) {
        File d = new File(ctx.getFilesDir(), DIR);
        if (!d.isDirectory()) {
            // noinspection ResultOfMethodCallIgnored
            d.mkdirs();
        }
        return d;
    }

    public static boolean isOfflineUrl(Context ctx, String url) {
        return url != null && url.startsWith("file://") && isOfflineUrl(dir(ctx).getAbsolutePath(), url);
    }

    public static synchronized List<Entry> list(Context ctx) {
        File d = dir(ctx);
        List<Entry> all = parseIndex(readFile(new File(d, INDEX)));
        List<Entry> out = new ArrayList<Entry>();
        for (Entry e : all) {
            if (new File(d, e.file).isFile()) {
                out.add(e);
            }
        }
        Collections.sort(out, new Comparator<Entry>() {
            @Override
            public int compare(Entry a, Entry b) {
                return Long.compare(b.timeMs, a.timeMs);
            }
        });
        return out;
    }

    private static synchronized void writeIndex(Context ctx, List<Entry> entries) {
        StringBuilder sb = new StringBuilder();
        for (Entry e : entries) {
            sb.append(indexLine(e)).append('\n');
        }
        File f = new File(dir(ctx), INDEX);
        try (OutputStream out = new FileOutputStream(f)) {
            out.write(sb.toString().getBytes(StandardCharsets.UTF_8));
        } catch (IOException e) {
            VeloLog.w(TAG, "index write failed", e);
        }
    }

    private static String readFile(File f) {
        if (!f.isFile()) {
            return "";
        }
        try (InputStream in = new FileInputStream(f)) {
            java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) > 0) {
                bos.write(buf, 0, n);
            }
            return new String(bos.toByteArray(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            return "";
        }
    }

    public static synchronized void delete(Context ctx, Entry e) {
        File d = dir(ctx);
        // noinspection ResultOfMethodCallIgnored
        new File(d, e.file).delete();
        List<Entry> keep = new ArrayList<Entry>();
        for (Entry x : parseIndex(readFile(new File(d, INDEX)))) {
            if (!x.file.equals(e.file)) {
                keep.add(x);
            }
        }
        writeIndex(ctx, keep);
    }

    /** Saves the page as an offline web archive. */
    public static void saveOffline(final Activity act, WebView wv, final String title, final String url) {
        if (act == null || wv == null) {
            return;
        }
        final Context app = act.getApplicationContext();
        final long now = System.currentTimeMillis();
        final String name = safeName(title) + "_" + now + ".mht";
        final File target = new File(dir(app), name);
        try {
            wv.saveWebArchive(target.getAbsolutePath(), false, new ValueCallback<String>() {
                @Override
                public void onReceiveValue(String saved) {
                    if (saved == null || !target.isFile() || target.length() == 0) {
                        // noinspection ResultOfMethodCallIgnored
                        target.delete();
                        Toast.makeText(app, "Không lưu được trang này", Toast.LENGTH_SHORT).show();
                        return;
                    }
                    synchronized (VeloOfflinePages.class) {
                        List<Entry> all = parseIndex(readFile(new File(dir(app), INDEX)));
                        all.add(new Entry(name, TextUtils.isEmpty(title) ? url : title, url, now));
                        writeIndex(app, all);
                    }
                    Toast.makeText(app, "Đã lưu để đọc ngoại tuyến", Toast.LENGTH_SHORT).show();
                }
            });
        } catch (RuntimeException e) {
            VeloLog.w(TAG, "saveWebArchive failed", e);
            Toast.makeText(app, "Không lưu được trang này", Toast.LENGTH_SHORT).show();
        }
    }

    /** Opens the system print dialog ("Lưu dưới dạng PDF"). */
    public static void printToPdf(Activity act, WebView wv, String title) {
        if (act == null || wv == null) {
            return;
        }
        try {
            PrintManager pm = (PrintManager) act.getSystemService(Context.PRINT_SERVICE);
            if (pm == null) {
                Toast.makeText(act, "Máy không hỗ trợ in/PDF", Toast.LENGTH_SHORT).show();
                return;
            }
            String job = safeName(title);
            PrintDocumentAdapter adapter = wv.createPrintDocumentAdapter(job);
            pm.print(job, adapter, new PrintAttributes.Builder()
                    .setMediaSize(PrintAttributes.MediaSize.ISO_A4).build());
        } catch (RuntimeException e) {
            VeloLog.w(TAG, "print failed", e);
            Toast.makeText(act, "Không mở được trình lưu PDF", Toast.LENGTH_SHORT).show();
        }
    }

    // ---------------------------------------------------------------- sheets

    /** Sheet with "save as PDF", "save offline" (on a web page) and the saved pages list. */
    public static void showSaveSheet(final Activity act, final boolean incognito, final WebView pageView,
                                     final String title, final String url, final Opener opener) {
        final boolean onPage = pageView != null && url != null
                && (url.startsWith("https://") || url.startsWith("http://"));
        if (incognito && !onPage) {
            Toast.makeText(act, "Mở một trang web để lưu PDF", Toast.LENGTH_SHORT).show();
            return;
        }
        VeloSheet sheet = new VeloSheet(act, incognito);
        sheet.title("Lưu trang & ngoại tuyến", incognito ? "Tab ẩn danh chỉ lưu được PDF" : null);
        if (onPage) {
            sheet.row(VeloIcons.PAGE, "Lưu dưới dạng PDF", new Runnable() {
                @Override
                public void run() {
                    printToPdf(act, pageView, title);
                }
            });
            if (!incognito) {
                sheet.row(VeloIcons.DOWNLOAD, "Lưu để đọc ngoại tuyến", new Runnable() {
                    @Override
                    public void run() {
                        saveOffline(act, pageView, title, url);
                    }
                });
            }
        }
        if (!incognito) {
            sheet.row(VeloIcons.BOOKMARK, "Trang đã lưu ngoại tuyến", new Runnable() {
                @Override
                public void run() {
                    showSavedList(act, opener);
                }
            });
        }
        sheet.show();
    }

    public static void showSavedList(final Activity act, final Opener opener) {
        final VeloSheet sheet = new VeloSheet(act, false);
        final List<Entry> entries = list(act);
        sheet.title("Trang đã lưu ngoại tuyến", entries.isEmpty()
                ? "Chưa có trang nào. Mở một trang web rồi chọn ⋮ › Lưu trang & ngoại tuyến." : null);
        if (!entries.isEmpty()) {
            final LinearLayout col = new LinearLayout(act);
            col.setOrientation(LinearLayout.VERTICAL);
            final SimpleDateFormat fmt = new SimpleDateFormat("dd/MM/yyyy HH:mm", Locale.ROOT);
            for (final Entry e : entries) {
                final LinearLayout row = new LinearLayout(act);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setPadding(VeloTheme.dp(act, 8), VeloTheme.dp(act, 8), 0, VeloTheme.dp(act, 8));
                row.setBackground(VeloTheme.ripple(act, VeloTheme.surfaceElevated(act, false), 12f,
                        VeloTheme.isDark(act, false)));
                LinearLayout text = new LinearLayout(act);
                text.setOrientation(LinearLayout.VERTICAL);
                TextView t1 = VeloTheme.text(act, e.title, 14.5f, VeloTheme.textPrimary(act, false), true);
                t1.setSingleLine(true);
                t1.setEllipsize(TextUtils.TruncateAt.END);
                text.addView(t1);
                TextView t2 = VeloTheme.text(act, fmt.format(new Date(e.timeMs)) + " · "
                        + UrlClassifier.extractHost(e.url), 12f, VeloTheme.textSecondary(act, false), false);
                t2.setSingleLine(true);
                t2.setEllipsize(TextUtils.TruncateAt.END);
                text.addView(t2);
                row.addView(text, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                ImageView del = new ImageView(act);
                del.setImageDrawable(VeloIcons.stroke(act, VeloIcons.DELETE, 18, VeloTheme.textSecondary(act, false)));
                int p = VeloTheme.dp(act, 10);
                del.setPadding(p, p, p, p);
                del.setContentDescription("Xóa trang đã lưu");
                del.setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        delete(act, e);
                        col.removeView(row);
                    }
                });
                row.addView(del, new LinearLayout.LayoutParams(VeloTheme.dp(act, 40), VeloTheme.dp(act, 40)));
                row.setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        sheet.dismiss();
                        if (opener != null) {
                            opener.openOfflineFile(new File(dir(act), e.file));
                        }
                    }
                });
                col.addView(row);
            }
            ScrollView sv = new ScrollView(act);
            sv.addView(col);
            int maxH = Math.round(act.getResources().getDisplayMetrics().heightPixels * 0.55f);
            sheet.body().addView(sv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                    entries.size() > 6 ? maxH : ViewGroup.LayoutParams.WRAP_CONTENT));
        }
        sheet.show();
    }
}
