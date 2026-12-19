package com.velo.browser;

import android.Manifest;
import android.app.ActivityManager;
import android.content.Context;
import android.content.pm.PackageManager;
import android.location.Address;
import android.location.Geocoder;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Looper;

import java.io.IOException;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

/**
 * 1.3.4: where the phone roughly is, for questions that need it ("gần đây", weather without a city). Off until
 * the user turns it on. One reading per question, coarse permission only, rounded to about 1 km before anything
 * leaves this class, never stored, never in incognito. Directions are opened in the map app, which finds its own
 * exact position, so Velo does not need precise location at all.
 */
final class VeloAssistantPlace {

    private static final String TAG = "VeloAssistantPlace";
    static final String PERMISSION = Manifest.permission.ACCESS_COARSE_LOCATION;
    private static final long FRESH_MS = 30L * 60_000L;
    private static final long WAIT_MS = 4_000L;

    final double lat;
    final double lon;
    /** "Dịch Vọng, Cầu Giấy, Hà Nội", or null when the phone cannot name the place. */
    final String name;

    VeloAssistantPlace(double lat, double lon, String name) {
        this.lat = round(lat);
        this.lon = round(lon);
        this.name = name;
    }

    /** Two decimals: about 1.1 km. */
    static double round(double v) {
        return Math.round(v * 100.0) / 100.0;
    }

    String label() {
        return name != null ? name : "vị trí gần đúng của bạn";
    }

    /** Line for the system instruction. */
    String promptLine() {
        return "VỊ TRÍ GẦN ĐÚNG CỦA NGƯỜI DÙNG LÚC NÀY (sai số khoảng 1 km, người dùng đã cho phép): "
                + (name != null ? name + " " : "") + String.format(Locale.ROOT, "(%.2f, %.2f)", lat, lon)
                + ". Chỉ dùng cho câu hỏi này. Không đoán khoảng cách chính xác tới từng địa điểm.\n";
    }

    private static final Pattern HERE = Pattern.compile(
            "\\b(gan day|gan toi|gan minh|gan em|gan anh|gan cho|quanh day|xung quanh day|o day|tai day|tu day|"
                    + "cho toi|cho minh|noi toi|noi minh|khu nay|khu vuc nay|quanh minh|quanh toi|gan nhat)\\b");
    private static final Pattern SPOT = Pattern.compile(
            "\\b(quan|nha hang|cafe|ca phe|cay xang|tram xang|atm|benh vien|nha thuoc|hieu thuoc|sieu thi|"
                    + "cua hang|khach san|nha nghi|rua xe|sua xe|tram sac|bai do xe|bai gui xe|cong vien|cho|"
                    + "rap phim|phong kham|ngan hang|buu dien|tiem|spa|gym)\\b");

    /** "ATM gần nhất", "ở đây bao xa tới Nội Bài": the place of the phone is part of the question. */
    static boolean isNearby(String prompt) {
        String f = VeloAssistantCommands.fold(prompt);
        if (!HERE.matcher(f).find()) {
            return false;
        }
        // "gần nhất" is also "latest" ("kỳ họp gần nhất"); "ở đây" may mean this text
        return SPOT.matcher(f).find() || f.matches(".*\\b(gan day co|quanh day co|o day co|tu day|bao xa|an gi|an o dau|choi gi|di dau)\\b.*");
    }

    static boolean isHereWord(String city) {
        String f = VeloAssistantCommands.fold(city).trim();
        return f.isEmpty() || f.matches("(khu |quanh |gan |xung quanh )?(day|cho (toi|minh|em|anh|nay)|noi (toi|minh|nay)|gan (toi|minh)|khu (vuc )?nay)( .*)?");
    }

    // ------------------------------------------------------------------ Android

    static boolean granted(Context ctx) {
        return Build.VERSION.SDK_INT < 23
                || ctx.checkSelfPermission(PERMISSION) == PackageManager.PERMISSION_GRANTED;
    }

    static boolean usable(Context ctx) {
        return VeloAssistant.isLocationOn(ctx) && granted(ctx) && !incognitoVisible(ctx);
    }

    /** The incognito window lives in its own process: visible behind the assistant means "asked from incognito". */
    static boolean incognitoVisible(Context ctx) {
        ActivityManager am = (ActivityManager) ctx.getSystemService(Context.ACTIVITY_SERVICE);
        List<ActivityManager.RunningAppProcessInfo> ps = am == null ? null : am.getRunningAppProcesses();
        if (ps == null) {
            return false;
        }
        for (ActivityManager.RunningAppProcessInfo p : ps) {
            if (p.processName != null && p.processName.endsWith(":incognito")
                    && p.importance <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_VISIBLE) {
                return true;
            }
        }
        return false;
    }

    /** Reads the place once; call on a background thread. Null when off, refused, or not found in time. */
    static VeloAssistantPlace read(Context ctx) {
        if (!usable(ctx)) {
            return null;
        }
        LocationManager lm = (LocationManager) ctx.getSystemService(Context.LOCATION_SERVICE);
        if (lm == null) {
            return null;
        }
        try {
            Location best = null;
            for (String p : lm.getProviders(true)) {
                Location l = lm.getLastKnownLocation(p);
                if (l != null && (best == null || l.getTime() > best.getTime())) {
                    best = l;
                }
            }
            if (best == null || System.currentTimeMillis() - best.getTime() > FRESH_MS) {
                Location now = readOnce(lm);
                if (now == null) {
                    return null; // an old position would answer for the wrong place
                }
                best = now;
            }
            double lat = round(best.getLatitude());
            double lon = round(best.getLongitude());
            return new VeloAssistantPlace(lat, lon, nameOf(ctx, lat, lon));
        } catch (SecurityException e) {
            VeloLog.w(TAG, "location refused", e);
            return null;
        } catch (RuntimeException e) {
            VeloLog.w(TAG, "location", e);
            return null;
        }
    }

    @SuppressWarnings("deprecation")
    private static Location readOnce(LocationManager lm) {
        String provider = lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER) ? LocationManager.NETWORK_PROVIDER : null;
        if (provider == null && Build.VERSION.SDK_INT >= 31 && lm.isProviderEnabled(LocationManager.FUSED_PROVIDER)) {
            provider = LocationManager.FUSED_PROVIDER;
        }
        if (provider == null) {
            return null;
        }
        final Location[] got = {null};
        final CountDownLatch done = new CountDownLatch(1);
        LocationListener l = new LocationListener() {
            @Override
            public void onLocationChanged(Location loc) {
                got[0] = loc;
                done.countDown();
            }

            // abstract before Android 11
            @Override
            public void onStatusChanged(String p, int status, Bundle extras) {
            }

            @Override
            public void onProviderEnabled(String p) {
            }

            @Override
            public void onProviderDisabled(String p) {
                done.countDown();
            }
        };
        lm.requestSingleUpdate(provider, l, Looper.getMainLooper());
        try {
            if (!done.await(WAIT_MS, TimeUnit.MILLISECONDS)) {
                VeloLog.i(TAG, "no position in time");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            lm.removeUpdates(l);
        }
        return got[0];
    }

    @SuppressWarnings("deprecation")
    private static String nameOf(Context ctx, double lat, double lon) {
        if (!Geocoder.isPresent()) {
            return null;
        }
        try {
            List<Address> a = new Geocoder(ctx, new Locale("vi", "VN")).getFromLocation(lat, lon, 1);
            return a == null || a.isEmpty() ? null
                    : joinName(a.get(0).getSubLocality(), a.get(0).getLocality(), a.get(0).getSubAdminArea(),
                    a.get(0).getAdminArea());
        } catch (IOException e) {
            VeloLog.i(TAG, "no place name: " + e.getMessage());
            return null;
        }
    }

    static String joinName(String... parts) {
        StringBuilder b = new StringBuilder();
        for (String p : parts) {
            if (p != null && !p.trim().isEmpty() && b.indexOf(p.trim()) < 0) {
                b.append(b.length() > 0 ? ", " : "").append(p.trim());
            }
        }
        return b.length() == 0 ? null : b.toString();
    }
}
