package com.velo.browser;

import android.app.Activity;
import android.app.DownloadManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.os.Build;
import android.text.TextUtils;
import java.util.Iterator;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Unified Android System Status-Bar Download Progress & Completion Notification Controller.
 * Covers standard {@link DownloadManager} tasks, YouTube HD video/audio mux tasks, HLS segment merges,
 * and direct {@code data:}/{@code blob:} downloads. Automatically stops polling when 0 tasks are active.
 */
public final class VeloDownloadNotifier {

    private static final String TAG = "VeloDlNotify";
    public static final String CHANNEL_PROGRESS = "velo_downloads_progress";
    public static final String CHANNEL_COMPLETE = "velo_downloads_complete";
    private static final int REQ_POST_NOTIFICATIONS = 4199;

    private static final class MonitoredDmTask {
        final String fileName;
        final boolean incognito;
        final int notifId;
        int lastPct = -2;

        MonitoredDmTask(String fileName, boolean incognito, int notifId) {
            this.fileName = fileName;
            this.incognito = incognito;
            this.notifId = notifId;
        }
    }

    private static final AtomicBoolean CHANNELS_CREATED = new AtomicBoolean(false);
    private static final AtomicBoolean POLLER_RUNNING = new AtomicBoolean(false);
    private static final ConcurrentHashMap<Long, MonitoredDmTask> ACTIVE_DM_TASKS =
            new ConcurrentHashMap<Long, MonitoredDmTask>();

    private VeloDownloadNotifier() {
    }

    public static void ensureNotificationPermissionIfNeeded(Context ctx) {
        if (Build.VERSION.SDK_INT >= 33 && ctx instanceof Activity) {
            Activity act = (Activity) ctx;
            if (act.checkSelfPermission("android.permission.POST_NOTIFICATIONS")
                    != PackageManager.PERMISSION_GRANTED) {
                try {
                    act.requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"},
                            REQ_POST_NOTIFICATIONS);
                } catch (RuntimeException e) {
                    VeloLog.w(TAG, "Notification permission prompt skipped", e);
                }
            }
        }
    }

    private static NotificationManager ensureManagerAndChannels(Context ctx) {
        if (ctx == null) {
            return null;
        }
        NotificationManager nm = (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) {
            return null;
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && CHANNELS_CREATED.compareAndSet(false, true)) {
            NotificationChannel prog = new NotificationChannel(
                    CHANNEL_PROGRESS,
                    "Tiến trình tải tệp",
                    NotificationManager.IMPORTANCE_LOW);
            prog.setDescription("Hiển thị phần trăm tiến trình tải tệp và video trên thanh thông báo");
            prog.enableVibration(false);
            prog.setSound(null, null);
            nm.createNotificationChannel(prog);

            NotificationChannel done = new NotificationChannel(
                    CHANNEL_COMPLETE,
                    "Hoàn tất tải xuống",
                    NotificationManager.IMPORTANCE_DEFAULT);
            done.setDescription("Thông báo khi tệp hoặc video đã tải xuống hoàn tất");
            nm.createNotificationChannel(done);
        }
        return nm;
    }

    public static int notifIdForTask(long taskId) {
        int raw = (int) (Math.abs(taskId) % 800_000L);
        return 200_000 + raw;
    }

    /**
     * Throttles Binder IPC notification updates to >= 400ms intervals so ultra-fast multi-thread
     * video downloads never cause SystemUI / main-thread frame jank, while immediately emitting
     * the 0% start and the last step (99%). (1.3.5) The forced step used to be 97%: 98 and 99 then fell into the
     * 400 ms pause, so 97% was the last number people saw.
     */
    public static boolean shouldEmitProgressUpdate(long lastEmitElapsedMs, long nowElapsedMs,
                                                   int prevPct, int newPct) {
        if (newPct == 0 && prevPct != 0) {
            return true;
        }
        if (newPct >= 99 && prevPct < 99) {
            return true;
        }
        long dt = nowElapsedMs - lastEmitElapsedMs;
        if (dt < 400L) {
            return false;
        }
        // (1.3.9) a file of several GB stays on one number for a long time: every 2 s is enough for its speed
        return newPct != prevPct || dt >= 2000L;
    }

    public static String formatSpeedBytesPerSec(long bytesDelta, long elapsedMs) {
        if (bytesDelta <= 0L || elapsedMs <= 0L) {
            return "";
        }
        double bps = (bytesDelta * 1000.0) / (double) elapsedMs;
        if (bps >= 1024.0 * 1024.0) {
            return String.format(java.util.Locale.ROOT, "%.1f MB/s",
                    Double.valueOf(bps / (1024.0 * 1024.0)));
        }
        if (bps >= 1024.0) {
            return String.format(java.util.Locale.ROOT, "%.0f KB/s",
                    Double.valueOf(bps / 1024.0));
        }
        return Math.round(bps) + " B/s";
    }

    public static String formatProgressText(int percent, long downloadedBytes, long totalBytes, String phaseLabel) {
        StringBuilder sb = new StringBuilder();
        if (phaseLabel != null && !phaseLabel.isEmpty()) {
            sb.append(phaseLabel);
        }
        if (percent >= 0) {
            if (sb.length() > 0) sb.append(" • ");
            sb.append(percent).append('%');
        }
        if (downloadedBytes >= 0L) {
            if (sb.length() > 0) sb.append(" • ");
            sb.append(VeloDownloadsActivity.formatFileSize(downloadedBytes));
            if (totalBytes > 0L) {
                sb.append(" / ").append(VeloDownloadsActivity.formatFileSize(totalBytes));
            }
        }
        return sb.length() > 0 ? sb.toString() : "Đang chuẩn bị tải xuống...";
    }

    private static PendingIntent buildDownloadsIntent(Context ctx, int notifId, boolean incognito) {
        // incognito: through the incognito window, so its lock is asked before any file name shows
        Intent i = new Intent(ctx, incognito ? VeloIncognitoActivity.class : VeloDownloadsActivity.class);
        i.putExtra(VeloDownloadsActivity.EXTRA_INCOGNITO, incognito);
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE;
        return PendingIntent.getActivity(ctx, notifId, i, flags);
    }

    /** (1.1.7) Last energy-ring icon per notification, redrawn only every 2 %. */
    private static final java.util.concurrent.ConcurrentHashMap<Integer, Integer> RING_PCT =
            new java.util.concurrent.ConcurrentHashMap<Integer, Integer>();
    private static final java.util.concurrent.ConcurrentHashMap<Integer, android.graphics.Bitmap> RING_ICON =
            new java.util.concurrent.ConcurrentHashMap<Integer, android.graphics.Bitmap>();

    private static android.graphics.Bitmap ringIcon(Context ctx, int notifId, int percent) {
        if (percent < 0) {
            return null;
        }
        Integer last = RING_PCT.get(notifId);
        android.graphics.Bitmap icon = RING_ICON.get(notifId);
        if (icon == null || PlayFxSpec.ringChanged(last != null ? last : -1, percent)) {
            android.graphics.Bitmap next = VeloPlayFx.energyIcon(ctx, percent, false);
            if (next == null) {
                forgetRing(notifId);
                return null;
            }
            RING_PCT.put(notifId, percent);
            RING_ICON.put(notifId, next);
            icon = next;
        }
        return icon;
    }

    private static void forgetRing(int notifId) {
        RING_PCT.remove(notifId);
        RING_ICON.remove(notifId);
    }

    public static void notifyProgress(Context ctx, int notifId, String fileName,
                                      int percent, long downloadedBytes, long totalBytes,
                                      String phaseLabel, boolean incognito) {
        NotificationManager nm = ensureManagerAndChannels(ctx);
        if (nm == null) {
            return;
        }
        try {
            Notification.Builder b = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                    ? new Notification.Builder(ctx.getApplicationContext(), CHANNEL_PROGRESS)
                    : new Notification.Builder(ctx.getApplicationContext());
            boolean indeterminate = percent < 0;
            String title = !TextUtils.isEmpty(fileName) ? fileName : "Đang tải tệp xuống";
            String sub = formatProgressText(percent, downloadedBytes, totalBytes, phaseLabel);
            b.setSmallIcon(android.R.drawable.stat_sys_download)
                    .setContentTitle(title)
                    .setContentText(sub)
                    .setProgress(100, indeterminate ? 0 : Math.max(0, Math.min(100, percent)), indeterminate)
                    .setLargeIcon(ringIcon(ctx.getApplicationContext(), notifId, percent))
                    .setOngoing(true)
                    .setOnlyAlertOnce(true)
                    .setContentIntent(buildDownloadsIntent(ctx.getApplicationContext(), notifId, incognito));
            Context app = ctx.getApplicationContext();
            boolean own = !isSystemTask(notifId);
            if (own) {
                Intent stop = new Intent(app, VeloDownloadService.classFor(incognito));
                stop.setAction(VeloDownloadService.ACTION_CANCEL);
                stop.putExtra(VeloDownloadService.EXTRA_ID, notifId);
                b.addAction(new Notification.Action.Builder(null, "Hủy", PendingIntent.getService(app, notifId, stop,
                        PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE)).build());
            }
            Notification n = b.build();
            nm.notify(notifId, n);
            if (own) {
                VeloDownloadService.onProgress(app, notifId, n, incognito);
            }
        } catch (RuntimeException e) {
            VeloLog.w(TAG, "Progress notification skipped", e);
        }
    }

    static final int PLACEHOLDER_ID = 199_999;

    /** For a service that Android started after its download had already ended; removed at once. */
    static Notification placeholder(Context ctx) {
        ensureManagerAndChannels(ctx);
        Notification.Builder b = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                ? new Notification.Builder(ctx, CHANNEL_PROGRESS) : new Notification.Builder(ctx);
        return b.setSmallIcon(android.R.drawable.stat_sys_download).setContentTitle("Velo").build();
    }

    /** Android's own DownloadManager keeps those running by itself. */
    private static boolean isSystemTask(int notifId) {
        for (MonitoredDmTask t : ACTIVE_DM_TASKS.values()) {
            if (t.notifId == notifId) {
                return true;
            }
        }
        return false;
    }

    /** (1.3.5) Work after the last byte (merging, saving): a named stage with a moving bar, never a frozen number. */
    static void notifyStage(Context ctx, int notifId, String fileName, VeloHlsDownloader.TaskStatus status,
                            String stage, boolean incognito) {
        status.stage = stage;
        notifyProgress(ctx, notifId, fileName, -1, status.downloadedBytes, -1L, stage, incognito);
    }

    private static final String TAG_RESULT = "velo_result";

    /**
     * (1.3.5) The result is a notification of its own. Android drops an update of a shown notification while the
     * app posts more than 5 a second, so "Đã tải xong" could get lost and the progress bar stayed for good.
     */
    private static void postResult(NotificationManager nm, int notifId, Notification n) {
        VeloDownloadService.onEnded(notifId);
        nm.cancel(notifId);
        nm.notify(TAG_RESULT, notifId, n);
    }

    static void cancelProgress(Context ctx, int notifId) {
        VeloDownloadService.onEnded(notifId);
        NotificationManager nm = ensureManagerAndChannels(ctx);
        if (nm != null) {
            forgetRing(notifId);
            nm.cancel(notifId);
        }
    }

    /** (1.3.5) Progress bars of a run that Android ended: nothing updates them any more. */
    static void clearInterrupted(Context ctx) {
        NotificationManager nm = (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
            return;
        }
        try {
            for (android.service.notification.StatusBarNotification sb : nm.getActiveNotifications()) {
                if (CHANNEL_PROGRESS.equals(sb.getNotification().getChannelId())) {
                    nm.cancel(sb.getTag(), sb.getId());
                }
            }
        } catch (RuntimeException e) {
            VeloLog.w(TAG, "stale progress cleanup skipped", e);
        }
    }

    public static void notifyCompleted(Context ctx, int notifId, String fileName,
                                       long totalBytes, boolean incognito) {
        NotificationManager nm = ensureManagerAndChannels(ctx);
        if (nm == null) {
            return;
        }
        try {
            Notification.Builder b = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                    ? new Notification.Builder(ctx.getApplicationContext(), CHANNEL_COMPLETE)
                    : new Notification.Builder(ctx.getApplicationContext());
            String sz = totalBytes > 0L ? (VeloDownloadsActivity.formatFileSize(totalBytes) + " • ") : "";
            forgetRing(notifId);
            b.setSmallIcon(android.R.drawable.stat_sys_download_done)
                    .setLargeIcon(VeloPlayFx.energyIcon(ctx.getApplicationContext(), 100, true))
                    .setContentTitle(!TextUtils.isEmpty(fileName) ? fileName : "Đã tải xuống")
                    .setContentText(sz + "Đã tải xong • Chạm để mở")
                    .setProgress(0, 0, false)
                    .setOngoing(false)
                    .setAutoCancel(true)
                    .setContentIntent(buildDownloadsIntent(ctx.getApplicationContext(), notifId, incognito));
            postResult(nm, notifId, b.build());
            VeloPlayFx.downloadFinished(fileName); // 1.1.7: confetti if Velo is in front
        } catch (RuntimeException e) {
            VeloLog.w(TAG, "Completion notification skipped", e);
        }
    }

    public static void notifyFailed(Context ctx, int notifId, String fileName,
                                    String reason, boolean incognito) {
        NotificationManager nm = ensureManagerAndChannels(ctx);
        if (nm == null) {
            return;
        }
        try {
            Notification.Builder b = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                    ? new Notification.Builder(ctx.getApplicationContext(), CHANNEL_COMPLETE)
                    : new Notification.Builder(ctx.getApplicationContext());
            forgetRing(notifId);
            b.setSmallIcon(android.R.drawable.stat_notify_error)
                    .setContentTitle(!TextUtils.isEmpty(fileName) ? fileName : "Tải xuống thất bại")
                    .setContentText(!TextUtils.isEmpty(reason) ? reason : "Không thể hoàn tất tải tệp")
                    .setProgress(0, 0, false)
                    .setOngoing(false)
                    .setAutoCancel(true)
                    .setContentIntent(buildDownloadsIntent(ctx.getApplicationContext(), notifId, incognito));
            postResult(nm, notifId, b.build());
        } catch (RuntimeException e) {
            VeloLog.w(TAG, "Failure notification skipped", e);
        }
    }

    /**
     * Tracks a {@link DownloadManager} download ID so Velo displays an explicit status-bar progress bar
     * notification across all Android OEMs and flips to Completed/Failed automatically.
     */
    public static void monitorSystemDownload(Context ctx, long dmId, String fileName, boolean incognito) {
        if (ctx == null || dmId <= 0L) {
            return;
        }
        ensureNotificationPermissionIfNeeded(ctx);
        final Context appCtx = ctx.getApplicationContext();
        int notifId = notifIdForTask(dmId);
        ACTIVE_DM_TASKS.put(Long.valueOf(dmId), new MonitoredDmTask(fileName, incognito, notifId));
        notifyProgress(appCtx, notifId, fileName, -1, -1L, -1L, "Đang bắt đầu tải", incognito);

        if (POLLER_RUNNING.compareAndSet(false, true)) {
            Thread poller = VeloExecutors.newThread("VeloDmNotifyPoller", new Runnable() {
                @Override
                public void run() {
                    try {
                        android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND);
                    } catch (RuntimeException e) {
                        VeloLog.w(TAG, "Poller priority skipped", e);
                    }
                    pollSystemDownloadsLoop(appCtx);
                }
            });
            poller.setDaemon(true);
            poller.start();
        }
    }

    private static void pollSystemDownloadsLoop(Context appCtx) {
        try {
            DownloadManager dm = (DownloadManager) appCtx.getSystemService(Context.DOWNLOAD_SERVICE);
            if (dm == null) {
                ACTIVE_DM_TASKS.clear();
                return;
            }
            while (!ACTIVE_DM_TASKS.isEmpty()) {
                Iterator<Map.Entry<Long, MonitoredDmTask>> it = ACTIVE_DM_TASKS.entrySet().iterator();
                while (it.hasNext()) {
                    Map.Entry<Long, MonitoredDmTask> entry = it.next();
                    long dmId = entry.getKey().longValue();
                    MonitoredDmTask task = entry.getValue();
                    Cursor c = null;
                    try {
                        c = dm.query(new DownloadManager.Query().setFilterById(dmId));
                        if (c == null || !c.moveToFirst()) {
                            cancelProgress(appCtx, task.notifId);
                            it.remove();
                            continue;
                        }
                        int stCol = c.getColumnIndex(DownloadManager.COLUMN_STATUS);
                        int totCol = c.getColumnIndex(DownloadManager.COLUMN_TOTAL_SIZE_BYTES);
                        int curCol = c.getColumnIndex(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR);
                        int st = stCol >= 0 ? c.getInt(stCol) : 0;
                        long tot = totCol >= 0 ? c.getLong(totCol) : -1L;
                        long cur = curCol >= 0 ? c.getLong(curCol) : -1L;

                        if (st == DownloadManager.STATUS_SUCCESSFUL) {
                            notifyCompleted(appCtx, task.notifId, task.fileName, tot > 0L ? tot : cur, task.incognito);
                            it.remove();
                        } else if (st == DownloadManager.STATUS_FAILED) {
                            notifyFailed(appCtx, task.notifId, task.fileName, "Tải xuống thất bại", task.incognito);
                            it.remove();
                        } else {
                            int pct = (tot > 0L && cur >= 0L) ? (int) Math.min(99L, (cur * 100L) / tot) : -1;
                            if (pct != task.lastPct || pct < 0) {
                                task.lastPct = pct;
                                String phase = st == DownloadManager.STATUS_PAUSED ? "Tạm dừng" : "Đang tải";
                                notifyProgress(appCtx, task.notifId, task.fileName, pct, cur, tot, phase, task.incognito);
                            }
                        }
                    } catch (RuntimeException e) {
                        VeloLog.w(TAG, "DownloadManager poll item warning", e);
                        it.remove();
                    } finally {
                        if (c != null) {
                            c.close();
                        }
                    }
                }
                if (!ACTIVE_DM_TASKS.isEmpty()) {
                    try {
                        Thread.sleep(1100L);
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                        break;
                    }
                }
            }
        } finally {
            POLLER_RUNNING.set(false);
        }
    }
}
