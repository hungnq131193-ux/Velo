package com.netease.cloudmusic;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.ConnectivityManager;
import android.net.LinkProperties;
import android.net.Network;
import android.net.VpnService;
import android.os.ParcelFileDescriptor;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.Socket;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Per-app local DNS-over-HTTPS tunnel routing ONLY Velo's DNS queries (10.215.173.2:53)
 * through {@link DoHClient} without intercepting other apps on the device.
 */
public class VeloDnsVpnService extends VpnService {

    private static final String TAG = "VeloSecureDns";
    public static final String ACTION_START = "com.netease.cloudmusic.action.START_DNS_VPN";
    public static final String ACTION_RELOAD = "com.netease.cloudmusic.action.RELOAD_DNS_VPN";
    public static final String ACTION_STOP = "com.netease.cloudmusic.action.STOP_DNS_VPN";
    public static final String ACTION_EXT_FOREGROUND = "com.netease.cloudmusic.action.EXT_FG_DNS_VPN";
    public static final String ACTION_EXT_BACKGROUND = "com.netease.cloudmusic.action.EXT_BG_DNS_VPN";
    public static final String ACTION_PIP_ENTER = "com.netease.cloudmusic.action.PIP_ENTER_DNS_VPN";
    public static final String ACTION_PIP_EXIT = "com.netease.cloudmusic.action.PIP_EXIT_DNS_VPN";

    private static final String TUN_ADDR = "10.215.173.1";
    private static final String VIRTUAL_DNS = "10.215.173.2";

    private static final AtomicBoolean RUNNING = new AtomicBoolean(false);
    private static final AtomicInteger QUERY_COUNT = new AtomicInteger(0);
    private static volatile String ACTIVE_PROVIDER_LABEL = "";

    private ParcelFileDescriptor tunInterface;
    private Thread readerThread;
    private ExecutorService resolverPool;
    private DoHClient dohClient;
    private final Object writeLock = new Object();

    public static boolean isRunning() {
        return RUNNING.get();
    }

    public static int getQueryCount() {
        return QUERY_COUNT.get();
    }

    public static String getActiveProviderLabel() {
        return ACTIVE_PROVIDER_LABEL;
    }

    public static SecureDnsConfig.Endpoint resolveConfiguredEndpoint(Context ctx) {
        if (ctx == null || !VeloConfig.isDnsEnabled(ctx)) {
            return null;
        }
        if (VeloConfig.getDnsMode(ctx) == SecureDnsConfig.MODE_AUTOMATIC) {
            return detectOpportunisticEndpoint(ctx);
        }
        int idx = VeloConfig.getDnsProviderIndex(ctx);
        if (idx == SecureDnsConfig.PROVIDER_CUSTOM) {
            return SecureDnsConfig.parseCustomUrl(VeloConfig.getDnsCustomUrl(ctx));
        }
        return SecureDnsConfig.presetEndpoint(idx);
    }

    public static boolean isVpnPermissionGranted(Context ctx) {
        if (ctx == null) {
            return false;
        }
        try {
            return VpnService.prepare(ctx) == null;
        } catch (RuntimeException e) {
            VeloLog.w(TAG, "VPN permission check failed", e);
            return false;
        }
    }

    public static String getSecureDnsSubtitle(Context ctx) {
        if (ctx == null || !VeloConfig.isDnsEnabled(ctx)) {
            return "Đang tắt";
        }
        if (!RUNNING.get()) {
            // Enabled in settings but the tunnel is not up: pages use the network's normal DNS.
            return isVpnPermissionGranted(ctx) ? "Chưa chạy • chạm để bật" : "Chạm để kích hoạt";
        }
        if (VeloConfig.getDnsMode(ctx) == SecureDnsConfig.MODE_AUTOMATIC) {
            SecureDnsConfig.Endpoint ep = detectOpportunisticEndpoint(ctx);
            return ep != null ? ("Tự động • " + ep.label) : "Tự động";
        }
        int idx = VeloConfig.getDnsProviderIndex(ctx);
        if (idx == SecureDnsConfig.PROVIDER_CUSTOM) {
            SecureDnsConfig.Endpoint ep = SecureDnsConfig.parseCustomUrl(VeloConfig.getDnsCustomUrl(ctx));
            return ep != null ? ("Tùy chỉnh • " + ep.host) : "Tùy chỉnh";
        }
        return SecureDnsConfig.DROPDOWN_LABELS[idx];
    }

    public static void ensureStartedOnLaunch(Context ctx) {
        if (ctx == null || !VeloConfig.isDnsEnabled(ctx)) {
            return;
        }
        SecureDnsConfig.Endpoint ep = resolveEffectiveEndpoint(ctx);
        if (ep == null) {
            stopService(ctx);
            return;
        }
        try {
            if (VpnService.prepare(ctx) == null) {
                Intent svc = new Intent(ctx, VeloDnsVpnService.class).setAction(ACTION_START);
                ctx.startService(svc);
            }
        } catch (RuntimeException e) {
            VeloLog.w(TAG, "Silent Secure DNS start skipped", e);
        }
    }

    public static void syncFromSettings(Context ctx, boolean requestConsentIfNeeded) {
        if (ctx == null) {
            return;
        }
        if (!VeloConfig.isDnsEnabled(ctx)) {
            stopService(ctx);
            return;
        }
        SecureDnsConfig.Endpoint ep = resolveEffectiveEndpoint(ctx);
        if (ep == null) {
            stopService(ctx);
            return;
        }
        try {
            Intent prep = VpnService.prepare(ctx);
            if (prep == null) {
                VeloConfig.setDnsConsentDeclined(ctx, false);
                Intent svc = new Intent(ctx, VeloDnsVpnService.class).setAction(ACTION_RELOAD);
                ctx.startService(svc);
            } else if (requestConsentIfNeeded) {
                Intent consent = new Intent(ctx, VeloDnsConsentActivity.class);
                consent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                ctx.startActivity(consent);
            }
        } catch (RuntimeException e) {
            VeloLog.w(TAG, "Unable to sync Secure DNS service", e);
        }
    }

    public static SecureDnsConfig.Endpoint resolveEffectiveEndpoint(Context ctx) {
        if (ctx == null || !VeloConfig.isDnsEnabled(ctx)) {
            return null;
        }
        if (VeloConfig.getDnsMode(ctx) == SecureDnsConfig.MODE_AUTOMATIC) {
            return detectOpportunisticEndpoint(ctx);
        }
        return resolveConfiguredEndpoint(ctx);
    }

    private static SecureDnsConfig.Endpoint detectOpportunisticEndpoint(Context ctx) {
        try {
            ConnectivityManager cm = (ConnectivityManager) ctx.getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm != null) {
                Network net = cm.getActiveNetwork();
                if (net != null) {
                    LinkProperties lp = cm.getLinkProperties(net);
                    if (lp != null) {
                        List<InetAddress> servers = lp.getDnsServers();
                        if (servers != null) {
                            for (InetAddress addr : servers) {
                                SecureDnsConfig.Endpoint ep = SecureDnsConfig.opportunisticForDnsIp(addr.getHostAddress());
                                if (ep != null) {
                                    return ep;
                                }
                            }
                        }
                    }
                }
            }
        } catch (RuntimeException e) {
            VeloLog.w(TAG, "Opportunistic DNS detection skipped", e);
        }
        return SecureDnsConfig.opportunisticOrDefaultForDnsIp(null);
    }

    public static void notifyExternalProcessForeground(Context ctx, boolean foreground) {
        if (ctx == null) {
            return;
        }
        if (foreground && (!VeloConfig.isDnsEnabled(ctx) || !isVpnPermissionGranted(ctx))) {
            return;
        }
        if (!foreground && !VeloConfig.isDnsEnabled(ctx)) {
            return;
        }
        try {
            Intent svc = new Intent(ctx, VeloDnsVpnService.class)
                    .setAction(foreground ? ACTION_EXT_FOREGROUND : ACTION_EXT_BACKGROUND);
            ctx.startService(svc);
        } catch (RuntimeException e) {
            VeloLog.w(TAG, "Cross-process DNS foreground signal skipped", e);
        }
    }

    /** A visible PiP window counts as foreground so Secure DNS (and page loads) survive in PiP. */
    public static void notifyPipModeChanged(Context ctx, boolean inPip) {
        if (ctx == null) {
            return;
        }
        try {
            Intent svc = new Intent(ctx, VeloDnsVpnService.class)
                    .setAction(inPip ? ACTION_PIP_ENTER : ACTION_PIP_EXIT);
            ctx.startService(svc);
        } catch (RuntimeException e) {
            VeloLog.w(TAG, "PiP DNS foreground signal skipped", e);
        }
    }

    public static void onBrowserDestroy(Activity activity) {
        if (activity != null && activity.isFinishing() && !VeloApp.isAppInForeground()) {
            stopService(activity);
        }
    }

    public static void stopService(Context ctx) {
        if (ctx == null) {
            return;
        }
        try {
            if (RUNNING.get()) {
                Intent svc = new Intent(ctx, VeloDnsVpnService.class).setAction(ACTION_STOP);
                ctx.startService(svc);
            }
        } catch (RuntimeException e) {
            VeloLog.w(TAG, "Unable to stop Secure DNS VPN", e);
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent != null ? intent.getAction() : ACTION_START;
        if (ACTION_EXT_FOREGROUND.equals(action)) {
            VeloApp.onExternalProcessForegroundChanged(this, true);
        } else if (ACTION_EXT_BACKGROUND.equals(action)) {
            VeloApp.onExternalProcessForegroundChanged(this, false);
            if (!VeloApp.isAppInForeground()) {
                teardown();
                stopSelf();
            }
            return START_NOT_STICKY;
        } else if (ACTION_PIP_ENTER.equals(action) || ACTION_PIP_EXIT.equals(action)) {
            VeloApp.onPipModeChanged(this, ACTION_PIP_ENTER.equals(action));
            if (!VeloApp.isAppInForeground()) {
                teardown();
                stopSelf();
            }
            return START_NOT_STICKY;
        }
        if (ACTION_STOP.equals(action) || !VeloConfig.isDnsEnabled(this) || !VeloApp.isAppInForeground()) {
            teardown();
            stopSelf();
            return START_NOT_STICKY;
        }
        SecureDnsConfig.Endpoint ep = resolveEffectiveEndpoint(this);
        if (ep == null) {
            teardown();
            stopSelf();
            return START_NOT_STICKY;
        }
        if (ACTION_RELOAD.equals(action) && RUNNING.get()) {
            reloadClient(ep);
            return START_NOT_STICKY;
        }
        startTunnelIfNeeded(ep);
        return START_NOT_STICKY;
    }

    private synchronized void reloadClient(SecureDnsConfig.Endpoint ep) {
        if (!RUNNING.get() || tunInterface == null) {
            startTunnelIfNeeded(ep);
            return;
        }
        DoHClient old = this.dohClient;
        if (old != null && old.sameEndpoint(ep)) {
            ACTIVE_PROVIDER_LABEL = ep.label;
            return; // keep the warm connections
        }
        this.dohClient = createProtectedClient(ep);
        ACTIVE_PROVIDER_LABEL = ep.label;
        if (old != null) {
            old.closeAll();
        }
    }

    private DoHClient createProtectedClient(SecureDnsConfig.Endpoint ep) {
        return new DoHClient(new DoHClient.SocketProtector() {
            @Override
            public boolean protectSocket(Socket socket) {
                return VeloDnsVpnService.this.protect(socket);
            }

            @Override
            public boolean protectDatagram(DatagramSocket socket) {
                return VeloDnsVpnService.this.protect(socket);
            }
        }, ep);
    }

    private synchronized void startTunnelIfNeeded(SecureDnsConfig.Endpoint ep) {
        if (RUNNING.get() && tunInterface != null) {
            reloadClient(ep);
            return;
        }
        teardown();
        try {
            Builder builder = new Builder()
                    .setSession("Velo DNS (" + ep.label + ")")
                    .setMtu(4096)
                    .addAddress(TUN_ADDR, 30)
                    .addDnsServer(VIRTUAL_DNS)
                    .addRoute(VIRTUAL_DNS, 32)
                    .setBlocking(true);
            builder.addAllowedApplication(getPackageName());

            ParcelFileDescriptor pfd = builder.establish();
            if (pfd == null) {
                VeloLog.i(TAG, "VpnService establish returned null");
                return;
            }
            this.tunInterface = pfd;
            this.dohClient = createProtectedClient(ep);
            ThreadPoolExecutor pool = new ThreadPoolExecutor(
                    2, 4, 20L, TimeUnit.SECONDS,
                    new LinkedBlockingQueue<Runnable>(64),
                    new ThreadPoolExecutor.DiscardOldestPolicy());
            pool.allowCoreThreadTimeOut(true);
            this.resolverPool = pool;
            ACTIVE_PROVIDER_LABEL = ep.label;
            RUNNING.set(true);

            final ParcelFileDescriptor activePfd = pfd;
            this.readerThread = VeloExecutors.newThread("VeloSecureDns-TunReader", new Runnable() {
                @Override
                public void run() {
                    runTunLoop(activePfd);
                }
            });
            this.readerThread.setDaemon(true);
            this.readerThread.start();
        } catch (PackageManager.NameNotFoundException | RuntimeException e) {
            VeloLog.e(TAG, "Failed establishing Secure DNS tunnel", e);
            teardown();
        }
    }

    private void runTunLoop(ParcelFileDescriptor pfd) {
        final FileInputStream in = new FileInputStream(pfd.getFileDescriptor());
        final FileOutputStream out = new FileOutputStream(pfd.getFileDescriptor());
        byte[] buf = new byte[4096];
        try {
            while (RUNNING.get() && !Thread.currentThread().isInterrupted()) {
                int len = in.read(buf);
                if (len <= 0) {
                    continue;
                }
                final DnsPacketCodec.ParsedDnsPacket parsed = DnsPacketCodec.parseQuery(buf, len);
                if (parsed == null) {
                    continue;
                }
                ExecutorService pool = this.resolverPool;
                final DoHClient client = this.dohClient;
                if (pool == null || pool.isShutdown() || client == null) {
                    break;
                }
                pool.execute(new Runnable() {
                    @Override
                    public void run() {
                        byte[] dnsResp = client.resolve(parsed.dnsPayload);
                        if (dnsResp == null || dnsResp.length < 12) {
                            return;
                        }
                        QUERY_COUNT.incrementAndGet();
                        byte[] replyPkt = DnsPacketCodec.buildReply(parsed, dnsResp);
                        synchronized (writeLock) {
                            if (!RUNNING.get()) {
                                return;
                            }
                            try {
                                out.write(replyPkt);
                                out.flush();
                            } catch (IOException e) {
                                VeloLog.w(TAG, "TUN reply write closed", e);
                            }
                        }
                    }
                });
            }
        } catch (IOException e) {
            if (RUNNING.get()) {
                VeloLog.w(TAG, "TUN reader ended", e);
            }
        } finally {
            teardown();
        }
    }

    private synchronized void teardown() {
        RUNNING.set(false);
        ACTIVE_PROVIDER_LABEL = "";
        if (readerThread != null) {
            readerThread.interrupt();
            readerThread = null;
        }
        if (resolverPool != null) {
            resolverPool.shutdownNow();
            resolverPool = null;
        }
        if (dohClient != null) {
            dohClient.closeAll();
            dohClient = null;
        }
        if (tunInterface != null) {
            try {
                tunInterface.close();
            } catch (IOException e) {
                VeloLog.w(TAG, "Closing TUN descriptor", e);
            }
            tunInterface = null;
        }
    }

    @Override
    public void onTaskRemoved(Intent rootIntent) {
        if (!VeloApp.isAppInForeground()) {
            teardown();
            stopSelf();
        }
        super.onTaskRemoved(rootIntent);
    }

    @Override
    public void onRevoke() {
        VeloConfig.setDnsEnabled(this, false);
        teardown();
        super.onRevoke();
    }

    @Override
    public void onDestroy() {
        teardown();
        super.onDestroy();
    }
}
