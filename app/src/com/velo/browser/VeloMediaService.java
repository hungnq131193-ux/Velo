package com.velo.browser;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.drawable.Icon;
import android.media.AudioManager;
import android.media.MediaMetadata;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.text.TextUtils;
import android.webkit.WebView;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.lang.ref.WeakReference;
import java.net.HttpURLConnection;
import java.net.URL;

/**
 * Foreground media-playback service for web audio/video:
 * <ul>
 * <li>keeps the process (and the WebView renderer) at foreground priority while a page plays, so
 * background playback is not frozen/killed by the system after a while;</li>
 * <li>publishes a {@link MediaSession} + media-style notification (play/pause, previous/next or
 * -10 s/+10 s, seek bar, lock-screen &amp; headset buttons) driven by the page's own media state.</li>
 * </ul>
 * Everything runs on the main thread; the page is controlled through {@code window.__veloMediaCmd}.
 */
public final class VeloMediaService extends Service {

    private static final String TAG = "VeloMedia";
    private static final String CHANNEL_ID = "velo_media_playback";
    private static final int NOTIF_ID = 9301;

    static final String ACTION_PLAY = "com.velo.browser.media.PLAY";
    static final String ACTION_PAUSE = "com.velo.browser.media.PAUSE";
    static final String ACTION_NEXT = "com.velo.browser.media.NEXT";
    static final String ACTION_PREV = "com.velo.browser.media.PREV";
    static final String ACTION_DISMISS = "com.velo.browser.media.DISMISS";
    private static final String ACTION_REFRESH = "com.velo.browser.media.REFRESH";

    private static final String NEXT_PATH = "M17.6 5.6v12.8M6.4 5.6l8.6 6.4-8.6 6.4z";
    private static final String PREV_PATH = "M6.4 5.6v12.8M17.6 5.6L9 12l8.6 6.4z";

    /** Snapshot of what the page reports about its media element. */
    public static final class Info {
        public boolean playing;
        public String title = "";
        public String artist = "";
        public String album = "";
        public String artworkUrl = "";
        public String pageUrl = "";
        public double durationSec;
        public double positionSec;
        public float rate = 1f;
        public boolean hasNext;
        public boolean hasPrev;
        public boolean muted;
    }

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static WeakReference<WebView> sessionWebView = new WeakReference<WebView>(null);
    private static Info current;
    private static long currentAtElapsed;
    /** Last time the session reported playing (elapsedRealtime), 0 = never. */
    private static long lastPlayingAtElapsed;
    /** See {@link MediaKeepAlive}: short pauses keep the service in the foreground. */
    static final long PAUSE_GRACE_MS = MediaKeepAlive.PAUSE_GRACE_MS;
    /** The paused session belongs to a page that was left; drop the controls once the grace ends. */
    private static boolean navigatedAway;
    private static final Runnable GRACE_END = new Runnable() {
        @Override
        public void run() {
            if (instance != null) {
                instance.refresh();
            }
        }
    };
    private static VeloMediaService instance;
    private static boolean startRequested;
    private static volatile Runnable uiObserver;

    /** 1.2.1 F2: registers a main-thread listener notified when media session state changes. */
    public static void setUiObserver(Runnable observer) {
        uiObserver = observer;
    }

    private static void notifyUiObserver() {
        final Runnable obs = uiObserver;
        if (obs != null) {
            MAIN.post(obs);
        }
    }

    /** 1.2.1 F2: WebView currently owning the active media session (or null). */
    public static WebView sessionOwner() {
        return sessionWebView.get();
    }

    /** 1.2.1 F2: latest media snapshot (or null). */
    public static Info currentInfo() {
        return current;
    }

    /** 1.2.1 F2: extrapolated playback position in whole seconds. */
    public static int estimatedPositionSeconds() {
        Info i = current;
        if (i == null) {
            return 0;
        }
        return (int) Math.round(estimatePosition(i, currentAtElapsed, SystemClock.elapsedRealtime()));
    }

    /** 1.2.1 F2: extrapolated 0..1 progress, or -1 when duration is unknown/live. */
    public static float estimatedProgress() {
        Info i = current;
        if (i == null || i.durationSec <= 0) {
            return -1f;
        }
        double p = estimatePosition(i, currentAtElapsed, SystemClock.elapsedRealtime()) / i.durationSec;
        return (float) Math.max(0.0, Math.min(1.0, p));
    }

    /** 1.2.1 F2: drives the active background media session from the Dynamic Island controls. */
    public static void islandCommand(String cmd, float arg) {
        WebView wv = sessionWebView.get();
        if (wv == null || cmd == null) {
            return;
        }
        if ("rate".equals(cmd)) {
            evalInSession(VeloMediaFx.rateJs(arg));
            if (current != null) {
                current.rate = arg;
                currentAtElapsed = SystemClock.elapsedRealtime();
            }
            notifyUiObserver();
            return;
        }
        if ("dismiss".equals(cmd)) {
            evalInSession("if(window.__veloUserPaused)window.__veloUserPaused();if(window.__veloMediaCmd)window.__veloMediaCmd('pause',0);");
            clearFor(wv);
            return;
        }
        sendCommand(cmd, arg);
        if (current != null) {
            if ("play".equals(cmd)) {
                current.playing = true;
                currentAtElapsed = SystemClock.elapsedRealtime();
                lastPlayingAtElapsed = currentAtElapsed;
            } else if ("pause".equals(cmd)) {
                current.positionSec = estimatePosition(current, currentAtElapsed, SystemClock.elapsedRealtime());
                current.playing = false;
                currentAtElapsed = SystemClock.elapsedRealtime();
            } else if ("ff".equals(cmd) || "rw".equals(cmd)) {
                double d = "ff".equals(cmd) ? 10.0 : -10.0;
                double next = estimatePosition(current, currentAtElapsed, SystemClock.elapsedRealtime()) + d;
                if (current.durationSec > 0) {
                    next = Math.min(current.durationSec, next);
                }
                current.positionSec = Math.max(0.0, next);
                currentAtElapsed = SystemClock.elapsedRealtime();
            }
            if (instance != null) {
                instance.refresh();
            }
        }
        notifyUiObserver();
    }

    private static String artworkUrlLoaded = "";
    private static Bitmap artworkBitmap;
    private static String artworkUrlLoading = "";

    private MediaSession session;
    private PowerManager.WakeLock wakeLock;
    private WifiManager.WifiLock wifiLock;
    private boolean inForeground;
    /** The CPU lock was taken for the running playback (it may have run out since). */
    private boolean wakeLeased;
    private boolean renewScheduled;
    private final Runnable renewWakeLease = new Runnable() {
        @Override
        public void run() {
            renewScheduled = false;
            Info info = current;
            if (!wakeLeased || info == null || !info.playing) {
                return; // paused: the pause grace or releaseLocks() ends the lock
            }
            if (wakeLock != null && isSoundActive()) {
                wakeLock.acquire(MediaKeepAlive.WAKE_LEASE_MS);
            }
            scheduleLeaseRenewal();
        }
    };

    // ---------------------------------------------------------------- static API (main thread)

    /** Called with every media state report of a page. */
    public static void update(Context ctx, WebView webView, Info info) {
        if (ctx == null || webView == null || info == null) {
            return;
        }
        WebView owner = sessionWebView.get();
        if (owner != null && owner != webView && current != null && current.playing && !info.playing) {
            return; // another tab is the one playing; a paused page must not steal the controls
        }
        sessionWebView = new WeakReference<WebView>(webView);
        current = info;
        VeloMediaFx.onMediaInfo(info);
        VeloAudioDsp.onBackgroundMediaChanged(ctx, info.playing);
        currentAtElapsed = SystemClock.elapsedRealtime();
        if (info.playing) {
            lastPlayingAtElapsed = currentAtElapsed;
        }
        navigatedAway = false;
        maybeLoadArtwork(ctx.getApplicationContext(), info.artworkUrl);
        notifyUiObserver();
        if (instance != null) {
            instance.refresh();
            return;
        }
        if (info.playing && !startRequested) {
            Context app = ctx.getApplicationContext();
            Intent i = new Intent(app, VeloMediaService.class).setAction(ACTION_REFRESH);
            try {
                startRequested = true;
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    app.startForegroundService(i);
                } else {
                    app.startService(i);
                }
            } catch (RuntimeException e) {
                // Android 12+ refuses to start a foreground service from the background.
                startRequested = false;
                VeloLog.w(TAG, "Media service start refused", e);
            }
        }
    }

    /** The session page started a new document: keep the service through the grace (next track may follow). */
    public static void onSessionNavigated(WebView webView) {
        WebView owner = sessionWebView.get();
        Info cur = current;
        if (owner == null || owner != webView || cur == null
                || !inPauseGrace(lastPlayingAtElapsed, SystemClock.elapsedRealtime())) {
            clearFor(webView);
            return;
        }
        Info paused = new Info();
        paused.title = cur.title;
        paused.artist = cur.artist;
        paused.pageUrl = cur.pageUrl;
        paused.playing = false;
        current = paused;
        navigatedAway = true;
        currentAtElapsed = SystemClock.elapsedRealtime();
        if (instance != null) {
            instance.refresh();
        }
    }

    /** The tab navigated away / was closed: drop its controls. */
    public static void clearFor(WebView webView) {
        WebView owner = sessionWebView.get();
        if (owner == null || owner == webView) {
            current = null;
            lastPlayingAtElapsed = 0L;
            navigatedAway = false;
            MAIN.removeCallbacks(GRACE_END);
            sessionWebView = new WeakReference<WebView>(null);
            if (instance != null) {
                instance.shutdown();
            }
            if (webView != null) {
                VeloAudioDsp.onBackgroundMediaChanged(webView.getContext(), false);
            }
            notifyUiObserver();
        }
    }

    /** Runs a script in the tab that owns the media controls (no-op without one). */
    static void evalInSession(String js) {
        WebView wv = sessionWebView.get();
        if (wv == null || js == null) {
            return;
        }
        try {
            wv.evaluateJavascript(js, null);
        } catch (RuntimeException e) {
            VeloLog.w(TAG, "Session script failed", e);
        }
    }

    /** Re-renders the media notification (e.g. after the sleep timer changed). */
    static void refreshNotification() {
        if (instance != null && current != null) {
            instance.refresh();
        }
    }

    /** (1.1.6) Any page plays (or just paused) media through the system controls. */
    public static boolean isAnyActive() {
        Info i = current;
        return i != null && (i.playing || inPauseGrace(lastPlayingAtElapsed, SystemClock.elapsedRealtime()));
    }

    /** 1.2.1: some page is playing right now (no pause grace). */
    public static boolean isAnyPlaying() {
        Info i = current;
        return i != null && i.playing;
    }

    /** True while this WebView's page is playing audible media (video or audio-only). */
    public static boolean isPlayingIn(WebView webView) {
        Info i = current;
        return webView != null && i != null && i.playing && sessionWebView.get() == webView;
    }

    /** Playing now, or paused for less than {@link #PAUSE_GRACE_MS} (keep the page awake meanwhile). */
    public static boolean isActiveIn(WebView webView) {
        Info i = current;
        if (webView == null || i == null || sessionWebView.get() != webView) {
            return false;
        }
        return i.playing || inPauseGrace(lastPlayingAtElapsed, SystemClock.elapsedRealtime());
    }

    static boolean inPauseGrace(long lastPlayingAt, long now) {
        return MediaKeepAlive.inPauseGrace(lastPlayingAt, now);
    }

    public static boolean isSessionWebView(WebView webView) {
        return webView != null && sessionWebView.get() == webView;
    }

    /** Position (s) extrapolated from the last report while playing. */
    static double estimatePosition(Info info, long reportedAtElapsed, long nowElapsed) {
        if (info == null) {
            return 0;
        }
        double pos = info.positionSec;
        if (info.playing) {
            pos += Math.max(0L, nowElapsed - reportedAtElapsed) / 1000.0 * Math.max(0f, info.rate);
        }
        if (info.durationSec > 0 && pos > info.durationSec) {
            pos = info.durationSec;
        }
        return Math.max(0, pos);
    }

    private static void sendCommand(String cmd, double arg) {
        WebView wv = sessionWebView.get();
        if (wv == null) {
            return;
        }
        String js = "if(window.__veloMediaCmd)window.__veloMediaCmd('" + cmd + "'," + arg + ");";
        try {
            wv.evaluateJavascript(js, null);
        } catch (RuntimeException e) {
            VeloLog.w(TAG, "Media command failed", e);
        }
        if (current != null && ("play".equals(cmd) || "pause".equals(cmd))) {
            // Optimistic UI: the page confirms with its own play/pause event right after.
            current.positionSec = estimatePosition(current, currentAtElapsed, SystemClock.elapsedRealtime());
            currentAtElapsed = SystemClock.elapsedRealtime();
            current.playing = "play".equals(cmd);
            if (instance != null) {
                instance.refresh();
            }
        }
    }

    private static void maybeLoadArtwork(final Context app, final String url) {
        if (TextUtils.isEmpty(url) || url.equals(artworkUrlLoaded) || url.equals(artworkUrlLoading)
                || !(url.startsWith("https://") || url.startsWith("http://"))) {
            return;
        }
        artworkUrlLoading = url;
        VeloExecutors.net(new Runnable() {
            @Override
            public void run() {
                final Bitmap bmp = fetchBitmap(url);
                MAIN.post(new Runnable() {
                    @Override
                    public void run() {
                        artworkUrlLoading = "";
                        if (bmp != null) {
                            artworkUrlLoaded = url;
                            artworkBitmap = bmp;
                            if (instance != null) {
                                instance.refresh();
                            }
                        }
                    }
                });
            }
        });
    }

    private static Bitmap fetchBitmap(String url) {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(url).openConnection();
            c.setConnectTimeout(6000);
            c.setReadTimeout(8000);
            c.setInstanceFollowRedirects(true);
            if (c.getResponseCode() != 200) {
                return null;
            }
            InputStream in = c.getInputStream();
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[16384];
            int n;
            while ((n = in.read(buf)) > 0) {
                bos.write(buf, 0, n);
                if (bos.size() > 3 * 1024 * 1024) {
                    return null;
                }
            }
            byte[] data = bos.toByteArray();
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(data, 0, data.length, o);
            int sample = 1;
            while (o.outWidth / sample > 512 || o.outHeight / sample > 512) {
                sample *= 2;
            }
            BitmapFactory.Options o2 = new BitmapFactory.Options();
            o2.inSampleSize = sample;
            return BitmapFactory.decodeByteArray(data, 0, data.length, o2);
        } catch (Exception e) {
            VeloLog.w(TAG, "Artwork download failed", e);
            return null;
        } finally {
            if (c != null) {
                c.disconnect();
            }
        }
    }

    // ---------------------------------------------------------------- service

    @Override
    public void onCreate() {
        super.onCreate();
        instance = this;
        VeloAudioDsp.onBackgroundMediaChanged(this, true);
        session = new MediaSession(this, "VeloMedia");
        session.setCallback(new MediaSession.Callback() {
            @Override
            public void onPlay() {
                sendCommand("play", 0);
            }

            @Override
            public void onPause() {
                sendCommand("pause", 0);
            }

            @Override
            public void onStop() {
                sendCommand("pause", 0);
            }

            @Override
            public void onSkipToNext() {
                sendCommand(current != null && current.hasNext ? "next" : "ff", 0);
            }

            @Override
            public void onSkipToPrevious() {
                sendCommand(current != null && current.hasPrev ? "prev" : "rw", 0);
            }

            @Override
            public void onFastForward() {
                sendCommand("ff", 0);
            }

            @Override
            public void onRewind() {
                sendCommand("rw", 0);
            }

            @Override
            public void onSeekTo(long pos) {
                sendCommand("seek", pos / 1000.0);
            }
        });
        Intent open = new Intent(this, VeloBrowserActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        session.setSessionActivity(PendingIntent.getActivity(this, 9310, open,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE));
        session.setActive(true);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            if (nm != null && nm.getNotificationChannel(CHANNEL_ID) == null) {
                NotificationChannel ch = new NotificationChannel(CHANNEL_ID, "Đang phát nội dung",
                        NotificationManager.IMPORTANCE_LOW);
                ch.setDescription("Điều khiển nhạc/video đang phát trên trang web");
                ch.setShowBadge(false);
                nm.createNotificationChannel(ch);
            }
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        startRequested = false;
        String a = intent != null ? intent.getAction() : null;
        if (ACTION_PLAY.equals(a)) {
            sendCommand("play", 0);
        } else if (ACTION_PAUSE.equals(a)) {
            sendCommand("pause", 0);
        } else if (ACTION_NEXT.equals(a)) {
            sendCommand(current != null && current.hasNext ? "next" : "ff", 0);
        } else if (ACTION_PREV.equals(a)) {
            sendCommand(current != null && current.hasPrev ? "prev" : "rw", 0);
        } else if (ACTION_DISMISS.equals(a)) {
            if (current == null || !current.playing) {
                current = null;
                shutdown();
                return START_NOT_STICKY;
            }
        }
        refresh();
        return START_NOT_STICKY;
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public void onTaskRemoved(Intent rootIntent) {
        super.onTaskRemoved(rootIntent);
        shutdown();
    }

    @Override
    public void onDestroy() {
        MAIN.removeCallbacks(GRACE_END);
        releaseLocks();
        if (session != null) {
            session.setActive(false);
            session.release();
            session = null;
        }
        if (instance == this) {
            instance = null;
        }
        VeloAudioDsp.onBackgroundMediaChanged(this, false);
        super.onDestroy();
    }

    private void shutdown() {
        MAIN.removeCallbacks(GRACE_END);
        releaseLocks();
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            stopForeground(STOP_FOREGROUND_REMOVE);
        } else {
            stopForeground(true);
        }
        inForeground = false;
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (nm != null) {
            nm.cancel(NOTIF_ID);
        }
        stopSelf();
    }

    private void refresh() {
        Info info = current;
        if (info == null) {
            // Started but nothing to show: satisfy the foreground contract, then leave.
            if (!inForeground) {
                goForeground(buildNotification(new Info()));
            }
            shutdown();
            return;
        }
        long now = SystemClock.elapsedRealtime();
        double pos = estimatePosition(info, currentAtElapsed, now);
        String title = !TextUtils.isEmpty(info.title) ? info.title : UrlClassifier.extractHost(info.pageUrl);
        String artist = !TextUtils.isEmpty(info.artist) ? info.artist : UrlClassifier.extractHost(info.pageUrl);

        MediaMetadata.Builder mb = new MediaMetadata.Builder()
                .putString(MediaMetadata.METADATA_KEY_TITLE, title)
                .putString(MediaMetadata.METADATA_KEY_ARTIST, artist)
                .putString(MediaMetadata.METADATA_KEY_ALBUM, info.album);
        if (info.durationSec > 0 && !Double.isInfinite(info.durationSec)) {
            mb.putLong(MediaMetadata.METADATA_KEY_DURATION, Math.round(info.durationSec * 1000));
        }
        Bitmap art = info.artworkUrl != null && info.artworkUrl.equals(artworkUrlLoaded) ? artworkBitmap : null;
        if (art != null) {
            mb.putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, art);
        }
        session.setMetadata(mb.build());

        long actions = PlaybackState.ACTION_PLAY | PlaybackState.ACTION_PAUSE | PlaybackState.ACTION_PLAY_PAUSE
                | PlaybackState.ACTION_SKIP_TO_NEXT | PlaybackState.ACTION_SKIP_TO_PREVIOUS
                | PlaybackState.ACTION_FAST_FORWARD | PlaybackState.ACTION_REWIND | PlaybackState.ACTION_STOP;
        if (info.durationSec > 0) {
            actions |= PlaybackState.ACTION_SEEK_TO;
        }
        session.setPlaybackState(new PlaybackState.Builder()
                .setActions(actions)
                .setState(info.playing ? PlaybackState.STATE_PLAYING : PlaybackState.STATE_PAUSED,
                        Math.round(pos * 1000), info.playing ? info.rate : 0f, now)
                .build());

        Notification n = buildNotification(info);
        MAIN.removeCallbacks(GRACE_END);
        if (info.playing) {
            VeloAudioDsp.onBackgroundMediaChanged(this, true);
            goForeground(n);
            acquireLocks();
        } else if (navigatedAway && !inPauseGrace(lastPlayingAtElapsed, now)) {
            current = null;
            navigatedAway = false;
            shutdown();
            return;
        } else if (inForeground && inPauseGrace(lastPlayingAtElapsed, now)) {
            // brief pause: stay in the foreground (screen-off playback survives the next track / ad)
            VeloAudioDsp.onBackgroundMediaChanged(this, true);
            goForeground(n);
            MAIN.postDelayed(GRACE_END, Math.max(1000L, PAUSE_GRACE_MS - (now - lastPlayingAtElapsed) + 500L));
        } else {
            VeloAudioDsp.onBackgroundMediaChanged(this, false);
            releaseLocks();
            if (inForeground) {
                // Paused: keep the controls but let the user swipe them away.
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                    stopForeground(STOP_FOREGROUND_DETACH);
                } else {
                    stopForeground(false);
                }
                inForeground = false;
            }
            NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            if (nm != null) {
                nm.notify(NOTIF_ID, n);
            }
        }
    }

    private void goForeground(Notification n) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK);
            } else {
                startForeground(NOTIF_ID, n);
            }
            inForeground = true;
        } catch (RuntimeException e) {
            VeloLog.w(TAG, "startForeground refused", e);
            NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            if (nm != null) {
                nm.notify(NOTIF_ID, n);
            }
        }
    }

    private Notification buildNotification(Info info) {
        Notification.Builder b = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                ? new Notification.Builder(this, CHANNEL_ID) : new Notification.Builder(this);
        String title = !TextUtils.isEmpty(info.title) ? info.title : "Velo";
        String host = UrlClassifier.extractHost(info.pageUrl);
        b.setSmallIcon(info.playing ? android.R.drawable.ic_media_play : android.R.drawable.ic_media_pause)
                .setContentTitle(title)
                .setContentText(!TextUtils.isEmpty(info.artist) ? info.artist : (host != null ? host : ""))
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .setOnlyAlertOnce(true)
                .setShowWhen(false)
                .setOngoing(info.playing)
                .setContentIntent(session.getController().getSessionActivity())
                .setDeleteIntent(servicePi(ACTION_DISMISS, 9315));
        Bitmap art = info.artworkUrl != null && info.artworkUrl.equals(artworkUrlLoaded) ? artworkBitmap : null;
        if (art != null) {
            b.setLargeIcon(art);
        }
        String sleep = VeloMediaFx.notificationLabel();
        if (sleep != null) {
            b.setSubText(sleep);
        }
        b.addAction(action(info.hasPrev ? PREV_PATH : VeloIcons.REWIND,
                info.hasPrev ? "Bài trước" : "Lùi 10 giây", ACTION_PREV, 9311));
        b.addAction(info.playing ? action(VeloIcons.PAUSE, "Tạm dừng", ACTION_PAUSE, 9312)
                : action(VeloIcons.PLAY, "Phát", ACTION_PLAY, 9313));
        b.addAction(action(info.hasNext ? NEXT_PATH : VeloIcons.FORWARD_10,
                info.hasNext ? "Bài tiếp" : "Tới 10 giây", ACTION_NEXT, 9314));
        b.setStyle(new Notification.MediaStyle()
                .setMediaSession(session.getSessionToken())
                .setShowActionsInCompactView(0, 1, 2));
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            b.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE);
        }
        return b.build();
    }

    private Notification.Action action(String path, String label, String act, int req) {
        Icon ic = Icon.createWithBitmap(VeloIcons.renderBitmap(this, path, 24, Color.WHITE));
        return new Notification.Action.Builder(ic, label, servicePi(act, req)).build();
    }

    private PendingIntent servicePi(String act, int req) {
        Intent i = new Intent(this, VeloMediaService.class).setAction(act);
        return PendingIntent.getService(this, req, i,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    private void acquireLocks() {
        try {
            if (wakeLock == null) {
                PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
                if (pm != null) {
                    wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "velo:media");
                    wakeLock.setReferenceCounted(false);
                }
            }
            if (wakeLock != null
                    && MediaKeepAlive.shouldTakeLock(wakeLock.isHeld(), wakeLeased, wakeLeased && isSoundActive())) {
                wakeLock.acquire(MediaKeepAlive.WAKE_LEASE_MS);
            }
            wakeLeased = true;
            scheduleLeaseRenewal();
            if (wifiLock == null) {
                WifiManager wm = (WifiManager) getApplicationContext().getSystemService(WIFI_SERVICE);
                if (wm != null) {
                    // 1.3.4: buffered playback needs no low latency; those modes turn Wi-Fi power saving off.
                    // Android 10+ ignores this plain mode; older phones keep Wi-Fi on with the screen off.
                    wifiLock = wm.createWifiLock(WifiManager.WIFI_MODE_FULL, "velo:media");
                    wifiLock.setReferenceCounted(false);
                }
            }
            if (wifiLock != null && !wifiLock.isHeld()) {
                wifiLock.acquire();
            }
        } catch (RuntimeException e) {
            VeloLog.w(TAG, "Media locks unavailable", e);
        }
    }

    private void scheduleLeaseRenewal() {
        if (!renewScheduled) {
            renewScheduled = true;
            MAIN.postDelayed(renewWakeLease, MediaKeepAlive.WAKE_RENEW_MS);
        }
    }

    /** Sound is really playing on this phone; covers embedded players, which the page script cannot read. */
    private boolean isSoundActive() {
        AudioManager am = (AudioManager) getSystemService(AUDIO_SERVICE);
        return am != null && am.isMusicActive();
    }

    private void releaseLocks() {
        wakeLeased = false;
        renewScheduled = false;
        MAIN.removeCallbacks(renewWakeLease);
        if (wakeLock != null && wakeLock.isHeld()) {
            wakeLock.release();
        }
        if (wifiLock != null && wifiLock.isHeld()) {
            wifiLock.release();
        }
    }
}
