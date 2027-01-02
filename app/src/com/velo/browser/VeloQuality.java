package com.velo.browser;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.DialogInterface;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.widget.Toast;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/**
 * (1.3.9) One resolution of a stream, and the question which one to save. The choice travels in the address
 * ("…/master.m3u8#velo-bw=2400000"): the part after # never reaches a server.
 */
final class VeloQuality {

    private static final String MARK = "#velo-bw=";
    /** How long the question may be prepared before the best quality is simply taken. */
    private static final long BUDGET_MS = 8_000L;

    final int height;
    /** Peak rate: the name of the variant. */
    final long bandwidth;
    /** Usual rate, for the size. */
    final long average;
    /** H.264 / H.265: every phone saves and plays it. */
    final boolean common;
    private final boolean usable;

    VeloQuality(int height, long bandwidth, long average, String codecs) {
        this.height = height;
        this.bandwidth = bandwidth;
        this.average = average > 0L ? average : bandwidth;
        String c = codecs == null ? "" : codecs.toLowerCase(Locale.ROOT);
        this.common = !c.contains("av01") && !c.contains("vp09") && !c.contains("vp9");
        this.usable = common || canMerge(c, Build.VERSION.SDK_INT);
    }

    /** Which pictures Android can put into an MP4 together with sound: AV1 since Android 14, VP9 not. */
    static boolean canMerge(String codec, int sdk) {
        return codec.contains("av01") ? sdk >= 34 : !codec.contains("vp09") && !codec.contains("vp9");
    }

    static String mark(String url, long bandwidth) {
        return address(url) + MARK + bandwidth;
    }

    static String address(String url) {
        int at = url == null ? -1 : url.lastIndexOf(MARK);
        return at < 0 ? url : url.substring(0, at);
    }

    /** The chosen rate, 0 for the best. */
    static long wanted(String url) {
        int at = url == null ? -1 : url.lastIndexOf(MARK);
        try {
            return at < 0 ? 0L : Long.parseLong(url.substring(at + MARK.length()));
        } catch (NumberFormatException e) {
            return 0L;
        }
    }

    /** One line per resolution, best first: a codec every phone knows, then the higher rate. */
    static List<VeloQuality> tidy(List<VeloQuality> in) {
        List<VeloQuality> sorted = new ArrayList<VeloQuality>();
        for (VeloQuality q : in) {
            if (q.usable) {
                sorted.add(q);
            }
        }
        if (sorted.isEmpty()) {
            sorted.addAll(in);
        }
        Collections.sort(sorted, new Comparator<VeloQuality>() {
            @Override
            public int compare(VeloQuality a, VeloQuality b) {
                return a.height != b.height ? b.height - a.height
                        : a.common != b.common ? (a.common ? -1 : 1) : Long.compare(b.bandwidth, a.bandwidth);
            }
        });
        List<VeloQuality> out = new ArrayList<VeloQuality>();
        for (VeloQuality q : sorted) {
            VeloQuality last = out.isEmpty() ? null : out.get(out.size() - 1);
            if (q.bandwidth <= 0L || (q.height == 0 && last != null && last.height > 0)) {
                continue; // sound only, next to real pictures
            }
            if (last == null || last.height != q.height || (q.height == 0 && last.bandwidth != q.bandwidth)) {
                out.add(q);
            }
        }
        return out;
    }

    /** "1080p • ~1.85 GB"; the rate where a playlist does not tell the resolution. */
    String label(double seconds) {
        String s = height > 0 ? height + "p" : String.format(Locale.ROOT, "%.1f Mbit/s", bandwidth / 1e6);
        return seconds > 0 ? s + " • ~" + VeloDownloadsActivity.formatFileSize((long) (average / 8.0 * seconds)) : s;
    }

    /** Downloads an HLS or DASH stream; with several resolutions the user picks one first. */
    static void download(final Context ctx, final String url, final String referer, final String ua,
                         final String cookie, final String title, final boolean incognito) {
        if (!(ctx instanceof Activity)) {
            VeloHlsDownloader.startDownload(ctx, url, referer, ua, cookie, title, incognito);
            return;
        }
        Toast.makeText(ctx, "Đang xem các độ phân giải của video…", Toast.LENGTH_SHORT).show();
        final long until = System.nanoTime() + BUDGET_MS * 1_000_000L;
        VeloExecutors.startLong("VeloQuality", new Runnable() {
            @Override
            public void run() {
                final List<VeloQuality> found = new ArrayList<VeloQuality>();
                final double[] seconds = {0};
                try {
                    seconds[0] = VeloHlsDownloader.readQualities(url, referer, ua, cookie, new VeloNetRetry.Stop() {
                        @Override
                        public boolean stopped() {
                            return System.nanoTime() > until;
                        }
                    }, found);
                } catch (IOException | RuntimeException | OutOfMemoryError e) {
                    VeloLog.i("VeloQuality", "not known: " + e.getMessage()); // the download itself tells why
                }
                new Handler(Looper.getMainLooper()).post(new Runnable() {
                    @Override
                    public void run() {
                        Activity act = (Activity) ctx;
                        if (found.size() < 2 || act.isFinishing() || act.isDestroyed()) {
                            VeloHlsDownloader.startDownload(ctx, found.size() == 1 ? mark(url, found.get(0).bandwidth)
                                    : url, referer, ua, cookie, title, incognito);
                            return;
                        }
                        String[] labels = new String[found.size()];
                        for (int i = 0; i < labels.length; i++) {
                            labels[i] = found.get(i).label(seconds[0]);
                        }
                        ask(act, labels, new DialogInterface.OnClickListener() {
                            @Override
                            public void onClick(DialogInterface d, int which) {
                                VeloHlsDownloader.startDownload(ctx, mark(url, found.get(which).bandwidth), referer, ua,
                                        cookie, title, incognito);
                            }
                        });
                    }
                });
            }
        });
    }

    static void ask(Activity act, String[] labels, DialogInterface.OnClickListener chosen) {
        new AlertDialog.Builder(act, VeloTheme.dialogTheme(act))
                .setTitle("Chọn độ phân giải")
                .setItems(labels, chosen)
                .setNegativeButton("Hủy", null)
                .show();
    }
}
