package com.velo.browser;

import android.app.Activity;
import android.app.ActivityManager;
import android.app.Application;
import android.content.Context;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;
import java.util.List;

/**
 * Process-level lifecycle coordinator ensuring Secure DNS (DoH VPN) runs ONLY while Velo is open
 * in the foreground (including PiP and isolated {@code :incognito} windows) and tears down cleanly
 * when Velo goes to the background, eliminating idle battery & network wakeups.
 */
public final class VeloApp extends Application implements Application.ActivityLifecycleCallbacks {

    private static final long DNS_BACKGROUND_STOP_DELAY_MS = 750L;

    /**
     * Pure-Java foreground reference counter across main & isolated {@code :incognito} processes.
     */
    public static final class DnsForegroundTracker {
        private int mainStartedCount = 0;
        private boolean pipWindowActive = false;
        private boolean externalProcessForeground = false;

        public synchronized boolean onMainActivityStarted() {
            boolean wasAllowed = isDnsAllowedInForeground();
            mainStartedCount++;
            return !wasAllowed && isDnsAllowedInForeground();
        }

        public synchronized boolean onMainActivityStopped() {
            if (mainStartedCount > 0) {
                mainStartedCount--;
            }
            return !isDnsAllowedInForeground();
        }

        /** A visible PiP window keeps the app effectively foreground for DNS purposes. */
        public synchronized boolean onPipModeChanged(boolean inPip) {
            pipWindowActive = inPip;
            return isDnsAllowedInForeground();
        }

        public synchronized boolean setExternalProcessForeground(boolean foreground) {
            externalProcessForeground = foreground;
            return isDnsAllowedInForeground();
        }

        public synchronized boolean isDnsAllowedInForeground() {
            return mainStartedCount > 0 || pipWindowActive || externalProcessForeground;
        }
    }

    private static final DnsForegroundTracker TRACKER = new DnsForegroundTracker();
    private static volatile Handler mainHandler;
    private static volatile Context mainAppContext;

    private boolean incognitoProcess = false;
    private int localProcessStartedCount = 0;

    private static final Runnable STOP_DNS_IF_BACKGROUND = new Runnable() {
        @Override
        public void run() {
            Context ctx = mainAppContext;
            if (ctx != null && !TRACKER.isDnsAllowedInForeground()) {
                VeloDnsVpnService.stopService(ctx);
                VeloAudioDsp.onForegroundChanged(ctx, false);
            }
        }
    };

    public static boolean isAppInForeground() {
        return TRACKER.isDnsAllowedInForeground();
    }

    public static void onPipModeChanged(Context ctx, boolean inPip) {
        if (ctx != null && mainAppContext == null) {
            mainAppContext = ctx.getApplicationContext();
        }
        Handler h = ensureHandler();
        boolean allowed = TRACKER.onPipModeChanged(inPip);
        if (allowed) {
            h.removeCallbacks(STOP_DNS_IF_BACKGROUND);
            if (ctx != null) {
                VeloDnsVpnService.ensureStartedOnLaunch(ctx.getApplicationContext());
                VeloAudioDsp.onForegroundChanged(ctx.getApplicationContext(), true);
            }
        } else {
            h.removeCallbacks(STOP_DNS_IF_BACKGROUND);
            h.postDelayed(STOP_DNS_IF_BACKGROUND, DNS_BACKGROUND_STOP_DELAY_MS);
        }
    }

    public static void onExternalProcessForegroundChanged(Context ctx, boolean foreground) {
        if (ctx != null && mainAppContext == null) {
            mainAppContext = ctx.getApplicationContext();
        }
        Handler h = ensureHandler();
        boolean allowed = TRACKER.setExternalProcessForeground(foreground);
        if (allowed) {
            h.removeCallbacks(STOP_DNS_IF_BACKGROUND);
            if (ctx != null) {
                VeloDnsVpnService.ensureStartedOnLaunch(ctx.getApplicationContext());
                VeloAudioDsp.onForegroundChanged(ctx.getApplicationContext(), true);
            }
        } else {
            h.removeCallbacks(STOP_DNS_IF_BACKGROUND);
            h.postDelayed(STOP_DNS_IF_BACKGROUND, DNS_BACKGROUND_STOP_DELAY_MS);
        }
    }

    private static Handler ensureHandler() {
        Handler h = mainHandler;
        if (h == null) {
            h = new Handler(Looper.getMainLooper());
            mainHandler = h;
        }
        return h;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        VeloCrashLog.install(this);
        incognitoProcess = detectIncognitoProcess(this);
        if (!incognitoProcess) {
            mainAppContext = getApplicationContext();
            VeloExecutors.io(new Runnable() {
                @Override
                public void run() {
                    VeloDownloadNotifier.clearInterrupted(mainAppContext);
                    VeloConfig.syncNightMode(mainAppContext);
                }
            });
            if (VeloConfig.migrateDnsToOptIn(this)) {
                VeloDnsVpnService.stopService(this);
            }
        }
        ensureHandler();
        registerActivityLifecycleCallbacks(this);
        // Start parsing the ad-block lists immediately (in the background) instead of waiting for the
        // browser activity, so they are ready by the time the first page starts loading.
        ShieldsEngine.setIncognitoProcess(incognitoProcess);
        // 1.2.3: not when the process starts for the assistant (power button): parsing 3 MB of rules would
        // compete with its entrance animation. The browser activity starts them itself in onCreate.
        new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(new Runnable() {
            @Override
            public void run() {
                if (!assistantFirst && !backgroundStart) {
                    ShieldsEngine.init(VeloApp.this);
                }
            }
        }, 250L);
    }

    private static boolean detectIncognitoProcess(Context ctx) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            String pn = Application.getProcessName();
            return pn != null && pn.endsWith(":incognito");
        }
        try {
            int myPid = Process.myPid();
            ActivityManager am = (ActivityManager) ctx.getSystemService(Context.ACTIVITY_SERVICE);
            if (am != null) {
                List<ActivityManager.RunningAppProcessInfo> procs = am.getRunningAppProcesses();
                if (procs != null) {
                    for (ActivityManager.RunningAppProcessInfo info : procs) {
                        if (info.pid == myPid && info.processName != null) {
                            return info.processName.endsWith(":incognito");
                        }
                    }
                }
            }
        } catch (RuntimeException e) {
            VeloLog.w("VeloApp", "Process name check fallback", e);
        }
        return false;
    }

    @Override
    public void onActivityStarted(Activity activity) {
        if (incognitoProcess) {
            localProcessStartedCount++;
            if (localProcessStartedCount == 1) {
                VeloDnsVpnService.notifyExternalProcessForeground(this, true);
                VeloAudioDsp.onForegroundChanged(this, true);
            }
            return;
        }
        Handler h = ensureHandler();
        h.removeCallbacks(STOP_DNS_IF_BACKGROUND);
        boolean transitionedToOpen = TRACKER.onMainActivityStarted();
        VeloAudioDsp.onForegroundChanged(this, true);
        if (transitionedToOpen || !VeloDnsVpnService.isRunning()) {
            VeloDnsVpnService.ensureStartedOnLaunch(this);
        }
    }

    @Override
    public void onActivityStopped(Activity activity) {
        if (incognitoProcess) {
            if (localProcessStartedCount > 0) {
                localProcessStartedCount--;
            }
            if (localProcessStartedCount == 0 && (activity == null || !activity.isChangingConfigurations())) {
                VeloDnsVpnService.notifyExternalProcessForeground(this, false);
                VeloAudioDsp.onForegroundChanged(this, false);
            }
            return;
        }
        if (activity != null && activity.isChangingConfigurations()) {
            // Avoid tearing down DNS across fast screen rotations; still decrement count symmetrically
            TRACKER.onMainActivityStopped();
            Handler h = ensureHandler();
            h.removeCallbacks(STOP_DNS_IF_BACKGROUND);
            h.postDelayed(STOP_DNS_IF_BACKGROUND, DNS_BACKGROUND_STOP_DELAY_MS * 2L);
            return;
        }
        boolean shouldStop = TRACKER.onMainActivityStopped();
        if (shouldStop) {
            Handler h = ensureHandler();
            h.removeCallbacks(STOP_DNS_IF_BACKGROUND);
            h.postDelayed(STOP_DNS_IF_BACKGROUND, DNS_BACKGROUND_STOP_DELAY_MS);
        }
    }

    @Override
    public void onActivityCreated(Activity activity, Bundle savedInstanceState) {
        if (!anyActivity) {
            anyActivity = true;
            assistantFirst = activity instanceof VeloAssistantActivity;
        } else if (!(activity instanceof VeloAssistantActivity)) {
            assistantFirst = false;
        }
        if (!(activity instanceof VeloAssistantActivity)) {
            ShieldsEngine.init(this); // no-op once started
        }
    }

    private boolean anyActivity;
    private static volatile boolean backgroundStart;

    /** The process was started for a background job; the browser activity loads what it needs itself. */
    static void startedInBackground() {
        backgroundStart = true;
    }

    private boolean assistantFirst;

    @Override
    public void onActivityResumed(Activity activity) {
    }

    @Override
    public void onActivityPaused(Activity activity) {
    }

    @Override
    public void onActivitySaveInstanceState(Activity activity, Bundle outState) {
    }

    @Override
    public void onActivityDestroyed(Activity activity) {
    }
}
