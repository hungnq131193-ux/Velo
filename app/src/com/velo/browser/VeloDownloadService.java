package com.velo.browser;

import android.app.Notification;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * (1.3.9) Keeps Velo running while something downloads. Without it Android froze or ended the app soon after the
 * user left it, so a file of several GB only arrived with Velo open on screen. It shows the download's own
 * progress notification, exists only while bytes move, and holds the CPU on a short lease that ends by itself
 * when the network stays silent.
 */
public class VeloDownloadService extends Service {

    private static final String TAG = "VeloDlService";
    static final String ACTION_CANCEL = "com.velo.browser.action.CANCEL_DOWNLOAD";
    static final String EXTRA_ID = "id";
    private static final long LEASE_MS = 3L * 60_000L;

    /** Running downloads of this process: notification id → its last progress notification. */
    private static final Map<Integer, Notification> LIVE = new LinkedHashMap<Integer, Notification>();
    private static VeloDownloadService running;
    private static boolean asked;
    private static long leasedAt;

    private int shownId;
    private PowerManager.WakeLock cpu;

    static Class<?> classFor(boolean incognito) {
        return incognito ? VeloIncognitoDownloadService.class : VeloDownloadService.class;
    }

    /** Every progress report comes through here; the first one starts the service. */
    static void onProgress(Context app, int id, Notification n, boolean incognito) {
        synchronized (LIVE) {
            if (!VeloHlsDownloader.isRunning(id)) {
                return; // a late report of a second connection must not keep the service for ever
            }
            LIVE.put(id, n);
            if (running != null) {
                running.renewLease();
                return;
            }
            if (asked) {
                return;
            }
            asked = true;
        }
        try {
            Intent i = new Intent(app, classFor(incognito));
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                app.startForegroundService(i);
            } else {
                app.startService(i);
            }
        } catch (RuntimeException e) {
            // started from the background (Android 12+): the download goes on as long as the app lives
            synchronized (LIVE) {
                asked = false;
            }
            VeloLog.w(TAG, "start refused", e);
        }
    }

    static void onEnded(int id) {
        synchronized (LIVE) {
            LIVE.remove(id);
            if (running != null) {
                running.showNext(id);
            }
        }
    }

    @Override
    public void onCreate() {
        super.onCreate();
        PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
        if (pm != null) {
            cpu = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Velo:download");
            cpu.setReferenceCounted(false);
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && ACTION_CANCEL.equals(intent.getAction())) {
            VeloHlsDownloader.cancelByNotification(intent.getIntExtra(EXTRA_ID, 0));
            synchronized (LIVE) {
                if (running == null) {
                    stopSelf(startId);
                }
            }
            return START_NOT_STICKY;
        }
        synchronized (LIVE) {
            // Android demands this call after every start, also when the download has just ended
            Map.Entry<Integer, Notification> first = LIVE.isEmpty() ? null : LIVE.entrySet().iterator().next();
            boolean ok = first != null ? show(first.getKey(), first.getValue())
                    : show(VeloDownloadNotifier.PLACEHOLDER_ID, VeloDownloadNotifier.placeholder(this));
            running = this;
            leasedAt = 0L;
            renewLease();
            if (first == null || !ok) {
                end();
            }
        }
        return START_NOT_STICKY;
    }

    private boolean show(int id, Notification n) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(id, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
            } else {
                startForeground(id, n);
            }
            shownId = id;
            return true;
        } catch (RuntimeException e) {
            VeloLog.w(TAG, "startForeground refused", e);
            return false;
        }
    }

    /** The shown download ended: the next one takes its place, or the service goes. */
    private void showNext(int endedId) {
        if (LIVE.isEmpty()) {
            end();
        } else if (endedId == shownId) {
            Map.Entry<Integer, Notification> e = LIVE.entrySet().iterator().next();
            show(e.getKey(), e.getValue());
        }
    }

    private void end() {
        running = null;
        asked = false;
        if (cpu != null && cpu.isHeld()) {
            cpu.release();
        }
        stopForeground(true);
        stopSelf();
    }

    private void renewLease() {
        long now = android.os.SystemClock.elapsedRealtime();
        if (cpu != null && (leasedAt == 0L || now - leasedAt > LEASE_MS / 3L)) {
            leasedAt = now;
            cpu.acquire(LEASE_MS);
        }
    }

    /** Android 15 gives this kind of service six hours a day: leave in time instead of being ended with an error. */
    @Override
    public void onTimeout(int startId, int fgsType) {
        VeloLog.i(TAG, "daily service time used up");
        synchronized (LIVE) {
            end();
            asked = true; // not again in this run; the downloads go on while Velo is open
        }
    }

    @Override
    public void onDestroy() {
        synchronized (LIVE) {
            if (running == this) {
                running = null;
                asked = false;
            }
            if (cpu != null && cpu.isHeld()) {
                cpu.release();
            }
        }
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
