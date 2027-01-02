package com.velo.browser;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.DownloadManager;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.database.Cursor;
import android.graphics.Color;
import android.graphics.PorterDuff;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.webkit.MimeTypeMap;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import java.io.File;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * Fullscreen Material 3 Downloads Manager ("Tệp đã tải xuống"):
 * properly inset-aware layout, live DownloadManager & HLS merge progress, clean source/size formatting,
 * tap-to-open file, per-item delete, and session-only Incognito downloads support.
 */
public class VeloDownloadsActivity extends Activity {

    public static final String EXTRA_INCOGNITO = "incognito";

    private static final class ResolvedRowMeta {
        String statusText = "";
        long sizeBytes = -1L;
        int progressPercent = -1;
        boolean activelyRunning = false;
        Uri openableContentUri = null;
        String mimeType = "";
    }

    private LinearLayout appBarRef;
    private LinearLayout bodyRef;
    private LinearLayout listContainer;
    private TextView clearAllBtn;
    private BrowserStorage storage;
    private boolean incognito;
    private boolean resumed = false;

    private final Handler uiHandler = new Handler(Looper.getMainLooper());
    private final Runnable liveProgressPoll = new Runnable() {
        @Override
        public void run() {
            if (!resumed) {
                return;
            }
            boolean stillRunning = refreshRunningRows();
            if (stillRunning && resumed) {
                uiHandler.postDelayed(this, 1500L);
            }
        }
    };

    /** (1.3.5) Incognito downloads live in the memory of the incognito process: only a screen there can list them. */
    static Class<?> screenFor(boolean incognito) {
        return incognito ? VeloIncognitoDownloadsActivity.class : VeloDownloadsActivity.class;
    }

    public static void launch(Context ctx, boolean incognito) {
        if (ctx == null) {
            return;
        }
        Intent i = new Intent(ctx, screenFor(incognito));
        i.putExtra(EXTRA_INCOGNITO, incognito);
        if (!(ctx instanceof Activity)) {
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        }
        VeloMotion.startActivity(ctx, i);
    }

    public static String formatSourceLabel(String sourceUrl) {
        if (sourceUrl == null || sourceUrl.trim().isEmpty()) {
            return "Tệp tải về";
        }
        String trimmed = sourceUrl.trim();
        if (trimmed.regionMatches(true, 0, "data:", 0, 5)) {
            String rest = trimmed.substring(5);
            int semi = rest.indexOf(';');
            int comma = rest.indexOf(',');
            int end = rest.length();
            if (semi >= 0 && semi < end) end = semi;
            if (comma >= 0 && comma < end) end = comma;
            String mime = rest.substring(0, end).trim();
            int slash = mime.indexOf('/');
            if (slash >= 0 && slash + 1 < mime.length()) {
                String sub = mime.substring(slash + 1);
                int plus = sub.indexOf('+');
                if (plus > 0) {
                    sub = sub.substring(0, plus);
                }
                sub = sub.trim().toUpperCase(Locale.ROOT);
                if (!sub.isEmpty() && sub.length() <= 8) {
                    return "Tệp trực tiếp (" + sub + ")";
                }
            }
            return "Tệp trực tiếp";
        }
        if (trimmed.regionMatches(true, 0, "blob:", 0, 5)) {
            String inner = trimmed.substring(5);
            String host = UrlClassifier.formatDisplayHost(inner);
            if (!host.isEmpty() && host.indexOf(':') < 0 && host.indexOf('/') < 0) {
                return host;
            }
            return "Tệp trực tiếp";
        }
        String host = UrlClassifier.formatDisplayHost(trimmed);
        if (!host.isEmpty() && host.indexOf(' ') < 0 && !host.startsWith("data:")) {
            return host;
        }
        return "Tệp tải về";
    }

    public static String formatFileSize(long bytes) {
        if (bytes < 0L) {
            return "";
        }
        if (bytes < 1024L) {
            return bytes + " B";
        }
        double kb = bytes / 1024.0;
        if (kb < 1024.0) {
            return String.format(Locale.ROOT, "%.1f KB", Double.valueOf(kb));
        }
        double mb = kb / 1024.0;
        if (mb < 1024.0) {
            return String.format(Locale.ROOT, "%.1f MB", Double.valueOf(mb));
        }
        return String.format(Locale.ROOT, "%.2f GB", Double.valueOf(mb / 1024.0));
    }

    public static String buildItemSubtitle(long sizeBytes, String statusText,
                                           String sourceUrl, String formattedDate) {
        List<String> parts = new ArrayList<String>(4);
        String sz = formatFileSize(sizeBytes);
        if (!sz.isEmpty()) {
            parts.add(sz);
        }
        if (statusText != null && !statusText.trim().isEmpty()) {
            parts.add(statusText.trim());
        }
        String src = formatSourceLabel(sourceUrl);
        if (!src.isEmpty()) {
            parts.add(src);
        }
        if (formattedDate != null && !formattedDate.trim().isEmpty()) {
            parts.add(formattedDate.trim());
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < parts.size(); i++) {
            if (i > 0) {
                sb.append(" • ");
            }
            sb.append(parts.get(i));
        }
        return sb.toString();
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        VeloMotion.onScreenCreated(this);
        requestWindowFeature(Window.FEATURE_NO_TITLE);
        incognito = getIntent() != null && getIntent().getBooleanExtra(EXTRA_INCOGNITO, false);
        storage = new BrowserStorage(getFilesDir());

        Window w = getWindow();
        w.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS);
        int bg = VeloTheme.bg(this, incognito);
        w.setStatusBarColor(bg);
        w.setNavigationBarColor(bg);
        VeloTheme.applySystemBars(w, bg, bg, VeloTheme.isDark(this, incognito));

        View content = buildContent();
        setContentView(content);
        WindowInsetsApplier.applyHeaderAndBodyInsets(content, appBarRef, bodyRef);
    }

    @Override
    protected void onResume() {
        super.onResume();
        resumed = true;
        uiHandler.removeCallbacks(liveProgressPoll);
        if (renderDownloadsList()) {
            uiHandler.postDelayed(liveProgressPoll, 1500L);
        }
    }

    @Override
    protected void onPause() {
        resumed = false;
        uiHandler.removeCallbacks(liveProgressPoll);
        super.onPause();
    }

    private View buildContent() {
        boolean dark = VeloTheme.isDark(this, incognito);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        VeloGlass.room(root, incognito).meets(VeloTheme.bg(this, incognito));

        LinearLayout appBar = new LinearLayout(this);
        appBarRef = appBar;
        appBar.setOrientation(LinearLayout.HORIZONTAL);
        appBar.setGravity(Gravity.CENTER_VERTICAL);
        appBar.setPadding(dp(6), dp(8), dp(12), dp(8));
        appBar.setMinimumHeight(dp(56));

        ImageView backBtn = new ImageView(this);
        backBtn.setImageDrawable(VeloIcons.stroke(this, VeloIcons.BACK, 22, VeloTheme.textPrimary(this, incognito)));
        int bp = dp(10);
        backBtn.setPadding(bp, bp, bp, bp);
        backBtn.setContentDescription("Quay lại");
        backBtn.setBackground(VeloTheme.ripple(this, VeloTheme.lit(this, VeloTheme.omniboxBg(this, incognito)), 22f, dark));
        backBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                finish();
            }
        });
        appBar.addView(backBtn, new LinearLayout.LayoutParams(dp(44), dp(44)));

        TextView title = VeloTheme.text(this, "Tệp đã tải xuống", 18.5f,
                VeloTheme.textPrimary(this, incognito), true);
        title.setPadding(dp(6), 0, dp(6), 0);
        title.setSingleLine(true);
        title.setEllipsize(TextUtils.TruncateAt.END);
        appBar.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        clearAllBtn = VeloTheme.text(this, "Xóa hết", 13f, VeloTheme.textSecondary(this, incognito), true);
        clearAllBtn.setPadding(dp(10), dp(8), dp(10), dp(8));
        clearAllBtn.setBackground(VeloTheme.ripple(this, VeloTheme.lit(this, VeloTheme.omniboxBg(this, incognito)), 16f, dark));
        clearAllBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                confirmClearDownloadList();
            }
        });
        appBar.addView(clearAllBtn);

        TextView folderBtn = VeloTheme.text(this, "Thư mục", 13.5f, VeloTheme.accent(this, incognito), true);
        folderBtn.setPadding(dp(10), dp(8), dp(10), dp(8));
        folderBtn.setBackground(VeloTheme.ripple(this, VeloTheme.lit(this, VeloTheme.omniboxBg(this, incognito)), 16f, dark));
        folderBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openSystemDownloadsFolder();
            }
        });
        appBar.addView(folderBtn);
        root.addView(appBar);
        VeloTheme.hairline(root, incognito);

        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);

        LinearLayout body = new LinearLayout(this);
        bodyRef = body;
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(dp(16), dp(14), dp(16), dp(28));

        if (incognito) {
            TextView incNote = VeloTheme.text(this,
                    "Danh sách tải xuống trong phiên ẩn danh sẽ tự xóa khỏi lịch sử ứng dụng khi đóng ẩn danh.",
                    12f, VeloTheme.textSecondary(this, true), false);
            incNote.setPadding(dp(12), dp(10), dp(12), dp(10));
            incNote.setBackground(VeloTheme.panel(this, VeloTheme.surface(this, true),
                    12f, 1, VeloTheme.divider(this, true)));
            LinearLayout.LayoutParams nlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            nlp.bottomMargin = dp(10);
            body.addView(incNote, nlp);
        }

        listContainer = new LinearLayout(this);
        listContainer.setOrientation(LinearLayout.VERTICAL);
        body.addView(listContainer, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        scroll.addView(body);
        root.addView(scroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        return root;
    }

    /** Rows as shown: which item, and whether it was still downloading. */
    private final List<String> shownKeys = new java.util.ArrayList<String>();
    private final java.util.Set<Integer> runningRows = new java.util.HashSet<Integer>();

    private static String keyOf(BrowserStorage.DownloadItem it) {
        return it.timestampMs + "|" + it.fileName;
    }

    /** (1.3.9) Every 1.5 s only the rows that move are brought up to date, not a list of a hundred finished files. */
    private boolean refreshRunningRows() {
        List<BrowserStorage.DownloadItem> items = storage.loadDownloads(incognito);
        if (items.size() != shownKeys.size() || listContainer.getChildCount() != items.size()) {
            return renderDownloadsList();
        }
        DownloadManager dm = (DownloadManager) getSystemService(Context.DOWNLOAD_SERVICE);
        for (int i = 0; i < items.size(); i++) {
            BrowserStorage.DownloadItem it = items.get(i);
            if (!keyOf(it).equals(shownKeys.get(i))) {
                return renderDownloadsList();
            }
            if (!runningRows.contains(i)) {
                continue;
            }
            ResolvedRowMeta meta = resolveRowMetadata(dm, it);
            if (!meta.activelyRunning) {
                return renderDownloadsList();
            }
            updateRow(listContainer.getChildAt(i), it, meta);
        }
        return !runningRows.isEmpty();
    }

    private View rowFor(BrowserStorage.DownloadItem it, ResolvedRowMeta meta, int index) {
        return buildDownloadCard(it, meta, subtitle(it, meta), VeloTheme.isDark(this, incognito), index > 0);
    }

    private static String subtitle(BrowserStorage.DownloadItem it, ResolvedRowMeta meta) {
        String date = it.timestampMs > 0L
                ? new SimpleDateFormat("HH:mm dd/MM", Locale.ROOT).format(new Date(it.timestampMs)) : "";
        return buildItemSubtitle(meta.sizeBytes, meta.statusText, it.sourceUrl, date);
    }

    /** (1.4.2) In place: a row made anew each time blinked, and its bar started over. */
    private static void updateRow(View card, BrowserStorage.DownloadItem it, ResolvedRowMeta meta) {
        ((TextView) card.findViewWithTag("sub")).setText(subtitle(it, meta));
        showProgress((ProgressBar) card.findViewWithTag("bar"), meta);
    }

    private static void showProgress(ProgressBar bar, ResolvedRowMeta meta) {
        boolean unknown = meta.progressPercent < 0;
        if (bar.isIndeterminate() != unknown) {
            bar.setIndeterminate(unknown);
        }
        if (!unknown) {
            bar.setMax(100);
            bar.setProgress(Math.max(4, meta.progressPercent));
        }
    }

    private boolean renderDownloadsList() {
        listContainer.removeAllViews();
        shownKeys.clear();
        runningRows.clear();
        List<BrowserStorage.DownloadItem> items = storage.loadDownloads(incognito);
        clearAllBtn.setVisibility(items.isEmpty() ? View.GONE : View.VISIBLE);

        if (items.isEmpty()) {
            LinearLayout emptyBox = new LinearLayout(this);
            emptyBox.setOrientation(LinearLayout.VERTICAL);
            emptyBox.setGravity(Gravity.CENTER);
            emptyBox.setPadding(dp(24), dp(72), dp(24), dp(48));

            ImageView ic = new ImageView(this);
            ic.setImageDrawable(VeloIcons.chipLayer(this, VeloIcons.DOWNLOAD, 56, 14,
                    VeloTheme.accent(this, incognito), VeloTheme.accentSoft(this, incognito)));
            emptyBox.addView(ic, new LinearLayout.LayoutParams(dp(56), dp(56)));

            TextView t1 = VeloTheme.text(this, "Chưa có tệp tải xuống nào", 16f,
                    VeloTheme.textPrimary(this, incognito), true);
            t1.setGravity(Gravity.CENTER);
            t1.setPadding(0, dp(16), 0, dp(6));
            emptyBox.addView(t1);

            TextView t2 = VeloTheme.text(this,
                    "Các tệp, hình ảnh và video bạn tải về sẽ hiển thị đầy đủ tại đây.",
                    13f, VeloTheme.textSecondary(this, incognito), false);
            t2.setGravity(Gravity.CENTER);
            emptyBox.addView(t2);

            listContainer.addView(emptyBox, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            return false;
        }

        boolean anyRunning = false;
        DownloadManager dm = (DownloadManager) getSystemService(Context.DOWNLOAD_SERVICE);

        for (int i = 0; i < items.size(); i++) {
            final BrowserStorage.DownloadItem it = items.get(i);
            final ResolvedRowMeta meta = resolveRowMetadata(dm, it);
            if (meta.activelyRunning) {
                anyRunning = true;
                runningRows.add(i);
            }
            shownKeys.add(keyOf(it));
            listContainer.addView(rowFor(it, meta, i));
        }
        return anyRunning;
    }

    private View buildDownloadCard(final BrowserStorage.DownloadItem it, final ResolvedRowMeta meta,
                                   String subtitle, boolean dark, boolean addTopMargin) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(14), dp(12), dp(10), dp(12));
        card.setBackground(VeloTheme.ripple(this, VeloTheme.surface(this, incognito), 14f, dark));

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);

        ImageView badge = new ImageView(this);
        badge.setImageDrawable(VeloIcons.chipLayer(this, pickIconForFile(it.fileName), 40, 10,
                VeloTheme.accent(this, incognito), VeloTheme.accentSoft(this, incognito)));
        row.addView(badge, new LinearLayout.LayoutParams(dp(40), dp(40)));

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(dp(12), 0, dp(6), 0);

        TextView nameTv = VeloTheme.text(this, it.fileName, 14.5f,
                VeloTheme.textPrimary(this, incognito), true);
        nameTv.setMaxLines(2);
        nameTv.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        col.addView(nameTv);

        TextView subTv = VeloTheme.text(this, subtitle, 12f,
                VeloTheme.textSecondary(this, incognito), false);
        subTv.setTag("sub");
        subTv.setMaxLines(2);
        subTv.setEllipsize(TextUtils.TruncateAt.END);
        subTv.setPadding(0, dp(3), 0, 0);
        col.addView(subTv);

        row.addView(col, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        ImageView delBtn = new ImageView(this);
        delBtn.setImageDrawable(VeloIcons.stroke(this, VeloIcons.CLOSE, 18,
                VeloTheme.textSecondary(this, incognito)));
        int p = dp(9);
        delBtn.setPadding(p, p, p, p);
        delBtn.setContentDescription(meta.activelyRunning ? "Hủy tải" : "Xóa tệp");
        delBtn.setBackground(VeloTheme.ripple(this, VeloTheme.lit(this, VeloTheme.omniboxBg(this, incognito)), 18f, dark));
        delBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (meta.activelyRunning && VeloHlsDownloader.isHlsTaskId(it.systemDownloadId)) {
                    confirmCancel(it);
                    return;
                }
                confirmDelete(it, meta.activelyRunning);
            }
        });
        row.addView(delBtn, new LinearLayout.LayoutParams(dp(36), dp(36)));
        card.addView(row);

        if (meta.activelyRunning) {
            ProgressBar bar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
            bar.setTag("bar");
            showProgress(bar, meta);
            int acc = VeloTheme.accent(this, incognito);
            if (bar.getProgressDrawable() != null) {
                bar.getProgressDrawable().setColorFilter(acc, PorterDuff.Mode.SRC_IN);
            }
            if (bar.getIndeterminateDrawable() != null) {
                bar.getIndeterminateDrawable().setColorFilter(acc, PorterDuff.Mode.SRC_IN);
            }
            LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(3));
            blp.topMargin = dp(10);
            blp.rightMargin = dp(6);
            card.addView(bar, blp);
        }

        card.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openDownloadedItem(it, meta);
            }
        });

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        if (addTopMargin) {
            lp.topMargin = dp(10);
        }
        card.setLayoutParams(lp);
        return card;
    }

    /** (1.3.9) The cross used to remove only the row: the download went on unseen. */
    private void confirmCancel(final BrowserStorage.DownloadItem it) {
        new AlertDialog.Builder(this, VeloTheme.dialogTheme(this))
                .setTitle("Hủy tải tệp này?")
                .setMessage(it.fileName)
                .setPositiveButton("Hủy tải", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int w) {
                        VeloHlsDownloader.cancelByNotification(VeloDownloadNotifier.notifIdForTask(it.systemDownloadId));
                        uiHandler.removeCallbacks(liveProgressPoll);
                        uiHandler.postDelayed(liveProgressPoll, 600L);
                    }
                })
                .setNegativeButton("Tải tiếp", null)
                .show();
    }

    private void confirmDelete(final BrowserStorage.DownloadItem it, boolean running) {
        new AlertDialog.Builder(this, VeloTheme.dialogTheme(this))
                .setTitle(running ? "Hủy tải tệp này?" : "Xóa tệp này?")
                .setMessage(running ? it.fileName : it.fileName + "\n\nTệp sẽ bị xóa khỏi máy, không khôi phục được.")
                .setPositiveButton(running ? "Hủy tải" : "Xóa", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int w) {
                        deleteWithFiles(java.util.Collections.singletonList(it));
                    }
                })
                .setNegativeButton(running ? "Tải tiếp" : "Hủy", null)
                .show();
    }

    // ------------------------------------------------------------------ 1.4.2: the file goes with its row

    private static final int REQ_DELETE = 4102;
    /** Files Android wants the user to confirm (saved by an earlier installation of Velo). */
    private final List<BrowserStorage.DownloadItem> awaiting = new ArrayList<BrowserStorage.DownloadItem>();

    private void deleteWithFiles(final List<BrowserStorage.DownloadItem> items) {
        final Context app = getApplicationContext();
        VeloExecutors.io(new Runnable() {
            @Override
            public void run() {
                final List<BrowserStorage.DownloadItem> refused = new ArrayList<BrowserStorage.DownloadItem>();
                for (BrowserStorage.DownloadItem it : items) {
                    if (VeloHlsDownloader.isHlsTaskId(it.systemDownloadId) && VeloHlsDownloader.cancelByNotification(
                            VeloDownloadNotifier.notifIdForTask(it.systemDownloadId))) {
                        continue; // still downloading: the worker takes its pieces and its row away itself
                    }
                    if (deleteFile(app, it)) {
                        storage.deleteDownloadItem(it.timestampMs, it.fileName, incognito);
                    } else {
                        refused.add(it);
                    }
                }
                uiHandler.post(new Runnable() {
                    @Override
                    public void run() {
                        if (isFinishing() || isDestroyed()) {
                            return;
                        }
                        if (renderDownloadsList()) {
                            uiHandler.removeCallbacks(liveProgressPoll);
                            uiHandler.postDelayed(liveProgressPoll, 600L);
                        }
                        if (!refused.isEmpty()) {
                            askAndroidToDelete(refused);
                        }
                    }
                });
            }
        });
    }

    private static String savedAt(BrowserStorage.DownloadItem it) {
        if (it.localUri.isEmpty() && VeloHlsDownloader.isHlsTaskId(it.systemDownloadId)) {
            VeloHlsDownloader.TaskStatus st = VeloHlsDownloader.getTaskStatus(it.systemDownloadId);
            return st != null && st.localUri != null ? st.localUri : "";
        }
        return it.localUri;
    }

    /** True when the file is gone (or was already); false when it is still there. */
    private static boolean deleteFile(Context ctx, BrowserStorage.DownloadItem it) {
        String at = savedAt(it);
        try {
            if (it.systemDownloadId > 0L) {
                DownloadManager dm = (DownloadManager) ctx.getSystemService(DOWNLOAD_SERVICE);
                if (dm != null) {
                    dm.remove(it.systemDownloadId); // stops it when running, and deletes its file
                }
            }
            if (at.startsWith("content://")) {
                Uri uri = Uri.parse(at);
                return ctx.getContentResolver().delete(uri, null, null) > 0 || !exists(ctx, uri);
            }
            if (!at.isEmpty()) {
                File f = new File(at);
                return f.delete() || !f.exists();
            }
            return true; // never finished: there is no file
        } catch (RuntimeException e) { // SecurityException: not Velo's file any more
            VeloLog.w("VeloDownloads", "delete refused", e);
            return false;
        }
    }

    private static boolean exists(Context ctx, Uri uri) {
        try (Cursor c = ctx.getContentResolver().query(uri, new String[]{"_id"}, null, null, null)) {
            return c != null && c.moveToFirst();
        }
    }

    private void askAndroidToDelete(List<BrowserStorage.DownloadItem> items) {
        List<Uri> uris = new ArrayList<Uri>();
        awaiting.clear();
        for (BrowserStorage.DownloadItem it : items) {
            String at = savedAt(it);
            if (at.startsWith("content://")) {
                uris.add(Uri.parse(at));
                awaiting.add(it);
            }
        }
        if (!uris.isEmpty() && android.os.Build.VERSION.SDK_INT >= 30) {
            try {
                startIntentSenderForResult(android.provider.MediaStore.createDeleteRequest(getContentResolver(), uris)
                        .getIntentSender(), REQ_DELETE, null, 0, 0, 0);
                return;
            } catch (android.content.IntentSender.SendIntentException | RuntimeException e) {
                VeloLog.w("VeloDownloads", "delete request", e);
            }
        }
        awaiting.clear();
        Toast.makeText(this, "Không xóa được " + items.size() + " tệp. Hãy xóa trong ứng dụng Tệp của máy.",
                Toast.LENGTH_LONG).show();
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_DELETE) {
            if (resultCode == RESULT_OK) {
                for (BrowserStorage.DownloadItem it : awaiting) {
                    storage.deleteDownloadItem(it.timestampMs, it.fileName, incognito);
                }
            }
            awaiting.clear();
            renderDownloadsList();
        }
    }

    private ResolvedRowMeta resolveRowMetadata(DownloadManager dm, BrowserStorage.DownloadItem it) {
        ResolvedRowMeta m = new ResolvedRowMeta();
        m.sizeBytes = it.sizeBytes;
        m.mimeType = guessMimeFromFileName(it.fileName);

        if (!TextUtils.isEmpty(it.localUri)) {
            if (it.localUri.startsWith("content://")) {
                m.openableContentUri = Uri.parse(it.localUri);
                m.statusText = "Hoàn tất";
            } else {
                File f = new File(it.localUri);
                if (f.isFile()) {
                    if (m.sizeBytes < 0L) {
                        m.sizeBytes = f.length();
                    }
                    m.statusText = "Hoàn tất";
                }
            }
        }

        if (VeloHlsDownloader.isHlsTaskId(it.systemDownloadId)) {
            VeloHlsDownloader.TaskStatus hs = VeloHlsDownloader.getTaskStatus(it.systemDownloadId);
            if (hs != null) {
                m.sizeBytes = hs.downloadedBytes > 0L ? hs.downloadedBytes : m.sizeBytes;
                if (hs.running) {
                    m.activelyRunning = true;
                    if (!hs.stage.isEmpty()) {
                        m.statusText = hs.stage + "…";
                    } else if (hs.totalSegments > 0) {
                        m.progressPercent = Math.min(99, (hs.completedSegments * 100) / hs.totalSegments);
                        m.statusText = "Đang tải " + m.progressPercent + "%";
                    } else {
                        m.statusText = "Đang chuẩn bị tải...";
                    }
                } else if (hs.failed) {
                    m.statusText = "Tải thất bại";
                } else {
                    m.statusText = "Hoàn tất";
                    if (!TextUtils.isEmpty(hs.localUri) && hs.localUri.startsWith("content://")) {
                        m.openableContentUri = Uri.parse(hs.localUri);
                    }
                }
            } else if (TextUtils.isEmpty(it.localUri)) {
                m.statusText = "Bị gián đoạn, hãy tải lại"; // Android ended Velo during this download
            }
            return m;
        }

        if (dm != null && it.systemDownloadId > 0L) {
            Cursor c = null;
            try {
                c = dm.query(new DownloadManager.Query().setFilterById(it.systemDownloadId));
                if (c != null && c.moveToFirst()) {
                    int stCol = c.getColumnIndex(DownloadManager.COLUMN_STATUS);
                    int totCol = c.getColumnIndex(DownloadManager.COLUMN_TOTAL_SIZE_BYTES);
                    int curCol = c.getColumnIndex(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR);
                    int mimeCol = c.getColumnIndex(DownloadManager.COLUMN_MEDIA_TYPE);

                    int st = stCol >= 0 ? c.getInt(stCol) : 0;
                    long total = totCol >= 0 ? c.getLong(totCol) : -1L;
                    long soFar = curCol >= 0 ? c.getLong(curCol) : -1L;
                    if (mimeCol >= 0) {
                        String dmMime = c.getString(mimeCol);
                        if (!TextUtils.isEmpty(dmMime)) {
                            m.mimeType = dmMime;
                        }
                    }
                    if (total > 0L) {
                        m.sizeBytes = total;
                    } else if (soFar > 0L) {
                        m.sizeBytes = soFar;
                    }
                    if (st == DownloadManager.STATUS_RUNNING || st == DownloadManager.STATUS_PENDING) {
                        m.activelyRunning = true;
                        if (total > 0L && soFar >= 0L) {
                            m.progressPercent = (int) Math.min(99L, (soFar * 100L) / total);
                            m.statusText = "Đang tải " + m.progressPercent + "%";
                        } else {
                            m.statusText = st == DownloadManager.STATUS_PENDING ? "Đang chờ..." : "Đang tải...";
                        }
                    } else if (st == DownloadManager.STATUS_PAUSED) {
                        m.activelyRunning = true;
                        m.statusText = "Tạm dừng";
                    } else if (st == DownloadManager.STATUS_FAILED) {
                        m.statusText = "Tải thất bại";
                    } else if (st == DownloadManager.STATUS_SUCCESSFUL) {
                        m.statusText = "Hoàn tất";
                        m.openableContentUri = dm.getUriForDownloadedFile(it.systemDownloadId);
                        String resolvedMime = dm.getMimeTypeForDownloadedFile(it.systemDownloadId);
                        if (!TextUtils.isEmpty(resolvedMime)) {
                            m.mimeType = resolvedMime;
                        }
                    }
                }
            } catch (RuntimeException e) {
                VeloLog.w("VeloDownloads", "DownloadManager query warning", e);
            } finally {
                if (c != null) {
                    c.close();
                }
            }
        }
        return m;
    }

    private void openDownloadedItem(BrowserStorage.DownloadItem it, ResolvedRowMeta meta) {
        if (meta.activelyRunning) {
            Toast.makeText(this, "Tệp đang được tải xuống, vui lòng đợi hoàn tất", Toast.LENGTH_SHORT).show();
            return;
        }
        if (meta.openableContentUri != null) {
            try {
                String mime = !TextUtils.isEmpty(meta.mimeType) ? meta.mimeType : "*/*";
                Intent view = new Intent(Intent.ACTION_VIEW);
                view.setDataAndType(meta.openableContentUri, mime);
                view.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
                startActivity(view);
                return;
            } catch (ActivityNotFoundException | SecurityException e) {
                VeloLog.w("VeloDownloads", "Direct content URI open fallback", e);
            }
        }
        openSystemDownloadsFolder();
    }

    private void openSystemDownloadsFolder() {
        try {
            startActivity(new Intent(DownloadManager.ACTION_VIEW_DOWNLOADS));
        } catch (ActivityNotFoundException e) {
            VeloLog.w("VeloDownloads", "System Downloads UI unavailable", e);
            Toast.makeText(this, "Tệp được lưu trong thư mục Download của máy", Toast.LENGTH_SHORT).show();
        }
    }

    private void confirmClearDownloadList() {
        new AlertDialog.Builder(this, VeloTheme.dialogTheme(this))
                .setTitle("Xóa tất cả tệp đã tải?")
                .setMessage("Mọi tệp trong danh sách này sẽ bị xóa khỏi máy, không khôi phục được. Tệp đang tải sẽ bị hủy.")
                .setPositiveButton("Xóa tất cả", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int w) {
                        deleteWithFiles(storage.loadDownloads(incognito));
                    }
                })
                .setNegativeButton("Hủy", null)
                .show();
    }

    private static String pickIconForFile(String fileName) {
        String lower = fileName != null ? fileName.toLowerCase(Locale.ROOT) : "";
        if (lower.endsWith(".mp4") || lower.endsWith(".ts") || lower.endsWith(".mkv")
                || lower.endsWith(".webm") || lower.endsWith(".mov") || lower.endsWith(".m3u8")) {
            return VeloIcons.VIDEO;
        }
        if (lower.endsWith(".apk")) {
            return VeloIcons.SETTINGS;
        }
        return VeloIcons.DOWNLOAD;
    }

    private static String guessMimeFromFileName(String fileName) {
        if (fileName == null) {
            return "*/*";
        }
        String lower = fileName.toLowerCase(Locale.ROOT);
        if (lower.endsWith(".apk")) return "application/vnd.android.package-archive";
        if (lower.endsWith(".ts")) return "video/mp2t";
        if (lower.endsWith(".mp4")) return "video/mp4";
        if (lower.endsWith(".mkv")) return "video/x-matroska";
        if (lower.endsWith(".webm")) return "video/webm";
        int dot = lower.lastIndexOf('.');
        if (dot >= 0 && dot + 1 < lower.length()) {
            String ext = lower.substring(dot + 1);
            String m = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext);
            if (!TextUtils.isEmpty(m)) {
                return m;
            }
        }
        return "*/*";
    }

    private int dp(float v) {
        return VeloTheme.dp(this, v);
    }

    @Override
    public void finish() {
        super.finish();
        VeloMotion.onScreenFinished(this);
    }
}
