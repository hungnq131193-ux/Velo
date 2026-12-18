package com.velo.browser;

import android.Manifest;
import android.app.PendingIntent;
import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.database.Cursor;
import android.media.AudioManager;
import android.net.Uri;
import android.os.Build;
import android.provider.AlarmClock;
import android.provider.ContactsContract;
import android.provider.MediaStore;
import android.provider.Settings;
import android.telephony.SmsManager;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 1.2.3: the assistant's hands on the phone: contacts, calls, text messages, apps, settings, volume, camera.
 * Everything here is a plain Android call; the conversation UI lives in {@link VeloAssistantActivity}.
 */
final class VeloAssistantPhone {

    private static final String TAG = "VeloAssistantPhone";

    /** A contact phone number that matched a spoken name. */
    static final class Contact {
        final long id;
        final String name;
        final String number;
        final int score;

        Contact(long id, String name, String number, int score) {
            this.id = id;
            this.name = name;
            this.number = number;
            this.score = score;
        }
    }

    private VeloAssistantPhone() {
    }

    static boolean has(Context ctx, String permission) {
        return Build.VERSION.SDK_INT < 23 || ctx.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED;
    }

    // ------------------------------------------------------------------ contacts

    /**
     * Contacts whose name matches {@code spoken} best (one number each: the default, else the first mobile),
     * strongest first; ties all returned so the user can choose. Needs READ_CONTACTS. Not on the main thread.
     */
    static List<Contact> findContacts(Context ctx, String spoken) {
        List<Contact> all = new ArrayList<Contact>();
        if (spoken == null || !has(ctx, Manifest.permission.READ_CONTACTS)) {
            return all;
        }
        ContentResolver cr = ctx.getContentResolver();
        String[] proj = {ContactsContract.CommonDataKinds.Phone.CONTACT_ID,
                ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                ContactsContract.CommonDataKinds.Phone.NUMBER,
                ContactsContract.CommonDataKinds.Phone.IS_SUPER_PRIMARY,
                ContactsContract.CommonDataKinds.Phone.TYPE};
        int best = 0;
        try (Cursor c = cr.query(ContactsContract.CommonDataKinds.Phone.CONTENT_URI, proj, null, null, null)) {
            if (c == null) {
                return all;
            }
            java.util.Map<Long, Contact> byId = new java.util.LinkedHashMap<Long, Contact>();
            java.util.Map<Long, Integer> rank = new java.util.HashMap<Long, Integer>();
            while (c.moveToNext()) {
                String name = c.getString(1);
                String num = c.getString(2);
                if (name == null || num == null) {
                    continue;
                }
                int sc = VeloAssistantCommands.nameScore(spoken, name);
                if (sc < 60) {
                    continue;
                }
                long id = c.getLong(0);
                int r = (c.getInt(3) != 0 ? 4 : 0)
                        + (c.getInt(4) == ContactsContract.CommonDataKinds.Phone.TYPE_MOBILE ? 2 : 0);
                Integer old = rank.get(id);
                if (old == null || r > old) {
                    byId.put(id, new Contact(id, name, num, sc));
                    rank.put(id, r);
                }
                best = Math.max(best, sc);
            }
            for (Contact k : byId.values()) {
                if (k.score >= best - 4) {
                    all.add(k);
                }
            }
        } catch (RuntimeException e) {
            VeloLog.w(TAG, "contacts", e);
        }
        // same person saved twice with the same number → once
        Set<String> seen = new HashSet<String>();
        List<Contact> out = new ArrayList<Contact>();
        for (Contact k : all) {
            if (seen.add(k.number.replaceAll("[^0-9+]", ""))) {
                out.add(k);
            }
        }
        java.util.Collections.sort(out, new java.util.Comparator<Contact>() {
            @Override
            public int compare(Contact a, Contact b) {
                return b.score - a.score;
            }
        });
        return out.size() > 6 ? out.subList(0, 6) : out;
    }

    static String prettyNumber(String n) {
        String d = n == null ? "" : n.replaceAll("[^0-9+]", "");
        if (d.length() == 10 && d.startsWith("0")) {
            return d.substring(0, 4) + " " + d.substring(4, 7) + " " + d.substring(7);
        }
        return n == null ? "" : n;
    }

    // ------------------------------------------------------------------ calls and messages

    /** Places the call when CALL_PHONE is granted, else opens the dialer with the number. */
    static boolean call(Context ctx, String number) {
        Uri u = Uri.parse("tel:" + Uri.encode(number));
        Intent i = new Intent(has(ctx, Manifest.permission.CALL_PHONE) ? Intent.ACTION_CALL : Intent.ACTION_DIAL, u);
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
            ctx.startActivity(i);
            return true;
        } catch (RuntimeException e) {
            VeloLog.w(TAG, "call", e);
            try {
                Intent d = new Intent(Intent.ACTION_DIAL, u).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                ctx.startActivity(d);
                return true;
            } catch (RuntimeException e2) {
                VeloLog.w(TAG, "dial", e2);
                return false;
            }
        }
    }

    /** Sends the text directly (SEND_SMS granted). False when it could not be handed to the radio. */
    // ---- 1.2.4: SMS with a delivery-to-network result

    static final String ACTION_SMS_SENT = "com.velo.browser.SMS_SENT";
    static final String EXTRA_SMS_TOKEN = "velo_sms_token";
    static final int SMS_OK = 1;
    static final int SMS_FAILED = 2;
    static final int SMS_UNKNOWN = 3;
    static final long SMS_RESULT_TIMEOUT_MS = 45_000L;
    /** Contacts scoring at least this are the name the user said (whole name, spaces aside). */
    static final int SURE_MATCH_SCORE = 95;

    static boolean isSureMatch(int score) {
        return score >= SURE_MATCH_SCORE;
    }

    /** Why the phone could not send (result code of the sent-intent). */
    static String smsErrorLabel(int resultCode) {
        switch (resultCode) {
            case SmsManager.RESULT_ERROR_NO_SERVICE:
                return "máy đang không có sóng";
            case SmsManager.RESULT_ERROR_RADIO_OFF:
                return "máy đang tắt sóng (chế độ máy bay)";
            case SmsManager.RESULT_ERROR_NULL_PDU:
                return "tin nhắn không hợp lệ";
            default:
                return "nhà mạng từ chối hoặc SIM không gửi được";
        }
    }

    static boolean sendSms(Context ctx, String number, String body) {
        return sendSms(ctx, number, body, 0) > 0;
    }

    /**
     * Hands the message to the phone. Returns the number of parts (0 = not sent); every part reports its
     * result as an {@link #ACTION_SMS_SENT} broadcast carrying {@code token} (only Velo can receive it).
     */
    static int sendSms(Context ctx, String number, String body, int token) {
        if (!has(ctx, Manifest.permission.SEND_SMS)) {
            return 0;
        }
        try {
            SmsManager sm = Build.VERSION.SDK_INT >= 31 ? ctx.getSystemService(SmsManager.class) : SmsManager.getDefault();
            if (sm == null) {
                return 0;
            }
            ArrayList<String> parts = sm.divideMessage(body);
            if (parts == null || parts.isEmpty()) {
                return 0;
            }
            int flags = PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0);
            ArrayList<PendingIntent> sent = new ArrayList<PendingIntent>(parts.size());
            for (int i = 0; i < parts.size(); i++) {
                Intent in = new Intent(ACTION_SMS_SENT).setPackage(ctx.getPackageName()).putExtra(EXTRA_SMS_TOKEN, token);
                sent.add(PendingIntent.getBroadcast(ctx, (token & 0xFFFF) * 64 + i, in, flags));
            }
            if (parts.size() > 1) {
                sm.sendMultipartTextMessage(number, null, parts, sent, null);
            } else {
                sm.sendTextMessage(number, null, body, sent.get(0), null);
            }
            return parts.size();
        } catch (RuntimeException e) {
            VeloLog.w(TAG, "sms", e);
            return 0;
        }
    }

    /** Opens the messaging app with the text filled in (the user taps Send). */
    static boolean composeSms(Context ctx, String number, String body) {
        Intent i = new Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:" + (number == null ? "" : Uri.encode(number))));
        if (body != null) {
            i.putExtra("sms_body", body);
        }
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
            ctx.startActivity(i);
            return true;
        } catch (RuntimeException e) {
            VeloLog.w(TAG, "compose sms", e);
            return false;
        }
    }

    /** First installed package of a chat app (VeloAssistantCommands.CHAT_APPS key), or null. */
    static String chatPackage(Context ctx, String key) {
        String[] a = VeloAssistantCommands.chatApp(key);
        if (a == null) {
            return null;
        }
        android.content.pm.PackageManager pm = ctx.getPackageManager();
        for (int i = 2; i < a.length; i++) {
            try {
                pm.getPackageInfo(a[i], 0);
                return a[i];
            } catch (android.content.pm.PackageManager.NameNotFoundException e) {
                VeloLog.i(TAG, "not installed " + a[i]);
            }
        }
        return null;
    }

    /** Opens a chat app's share screen with the text ready. */
    static boolean shareToApp(Context ctx, String pkg, String body) {
        Intent i = new Intent(Intent.ACTION_SEND);
        i.setType("text/plain");
        i.putExtra(Intent.EXTRA_TEXT, body == null ? "" : body);
        i.setPackage(pkg);
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
        try {
            ctx.startActivity(i);
            return true;
        } catch (RuntimeException e) {
            VeloLog.w(TAG, "share " + pkg, e);
            return false;
        }
    }

    /**
     * Exact accent-free recipient match (1.2.4 / 1.3.2): "Lan" matches "Lan" / "LAN", never "Lan Anh" or "Lan (sếp)";
     * "nhóm Honor Việt Nam" matches "Honor Việt Nam". Used to pick an unambiguous contact phone for direct chat links.
     */
    static boolean matchesRecipient(String who, String shown) {
        if (who == null || shown == null) {
            return false;
        }
        String head = shown.split("[,\\n\\u2022\\u00B7|]", 2)[0];
        String s = VeloAssistantCommands.fold(head).replaceAll("[^a-z0-9 ]", " ").replaceAll("\\s+", " ").trim();
        if (s.isEmpty()) {
            return false;
        }
        String[] tries = {who, VeloAssistantCommands.chatSearchName(who)};
        for (String w : tries) {
            String q = VeloAssistantCommands.fold(w).replaceAll("[^a-z0-9 ]", " ").replaceAll("\\s+", " ").trim();
            if (q.length() < 2) {
                continue;
            }
            if (s.equals(q)) {
                return true;
            }
        }
        return false;
    }

    /** Normalizes a phone number into E.164 digits without '+' (e.g. "0912 345 678" -> "84912345678"), or null. */
    static String toE164Digits(String rawPhone) {
        if (rawPhone == null) {
            return null;
        }
        String trimmed = rawPhone.trim();
        boolean hadPlus = trimmed.startsWith("+") || trimmed.startsWith("00");
        String digits = trimmed.replaceAll("[^0-9]", "");
        if (digits.startsWith("00") && digits.length() > 9) {
            digits = digits.substring(2);
        } else if (!hadPlus && digits.startsWith("0") && digits.length() >= 9 && digits.length() <= 11) {
            digits = "84" + digits.substring(1);
        }
        if (digits.length() < 8 || digits.length() > 15) {
            return null;
        }
        return digits;
    }

    /** Phone digits formatted for Zalo profile links (Vietnamese 0xxxxxxxxx when +84, else full international digits). */
    static String toZaloPhoneDigits(String rawPhone) {
        String e164 = toE164Digits(rawPhone);
        if (e164 == null) {
            return null;
        }
        if (e164.startsWith("84") && (e164.length() == 11 || e164.length() == 12)) {
            return "0" + e164.substring(2);
        }
        return e164;
    }

    private static String urlEncodeComponent(String s) {
        if (s == null || s.isEmpty()) {
            return "";
        }
        try {
            return java.net.URLEncoder.encode(s, "UTF-8").replace("+", "%20");
        } catch (java.io.UnsupportedEncodingException e) {
            return s;
        }
    }

    /**
     * Builds a direct conversation deep-link URI for WhatsApp, Telegram, Viber, or Zalo without AccessibilityService.
     * Returns null when no direct thread URI applies (e.g. Messenger, group names, or missing phone/username).
     */
    static String buildDirectChatUri(String appKey, String who, String rawPhone, String body) {
        if (appKey == null) {
            return null;
        }
        String textPart = (body != null && !body.isEmpty()) ? urlEncodeComponent(body) : "";
        if ("telegram".equals(appKey) && who != null) {
            String w = who.trim();
            if (w.startsWith("@") && w.length() >= 5 && w.substring(1).matches("[A-Za-z0-9_]{4,32}")) {
                return "tg://resolve?domain=" + w.substring(1) + (textPart.isEmpty() ? "" : "&text=" + textPart);
            }
        }
        String e164 = toE164Digits(rawPhone);
        if (e164 == null) {
            return null;
        }
        if ("whatsapp".equals(appKey)) {
            return "whatsapp://send?phone=" + e164 + (textPart.isEmpty() ? "" : "&text=" + textPart);
        }
        if ("telegram".equals(appKey)) {
            return "tg://resolve?phone=" + e164 + (textPart.isEmpty() ? "" : "&text=" + textPart);
        }
        if ("viber".equals(appKey)) {
            return "viber://chat?number=%2B" + e164;
        }
        if ("zalo".equals(appKey)) {
            String zl = toZaloPhoneDigits(rawPhone);
            return zl != null ? "https://zalo.me/" + zl : null;
        }
        return null;
    }

    /**
     * Resolves an unambiguous phone number for {@code who} if already a phone string or if READ_CONTACTS is granted
     * and exactly one contact matches {@code who} strictly. Never prompts for permissions; run off the main thread.
     */
    static String resolveExactChatPhone(Context ctx, String who) {
        if (who == null || who.trim().isEmpty()) {
            return null;
        }
        String direct = VeloAssistantCommands.phoneNumber(VeloAssistantCommands.fold(who));
        if (direct != null && toE164Digits(direct) != null) {
            return direct;
        }
        if (ctx == null || !has(ctx, Manifest.permission.READ_CONTACTS)) {
            return null;
        }
        String search = VeloAssistantCommands.chatSearchName(who);
        List<Contact> list = findContacts(ctx, search);
        Contact single = null;
        for (Contact c : list) {
            if (matchesRecipient(who, c.name)) {
                if (single != null) {
                    return null; // two different contacts share the exact name: let the user pick in the app
                }
                single = c;
            }
        }
        return single != null ? single.number : null;
    }

    /**
     * Opens a chat message without AccessibilityService:
     * 2 = opened direct chat with draft pre-filled (WhatsApp / Telegram),
     * 1 = opened direct chat + copied message to clipboard (Zalo / Viber),
     * 3 = opened app share sheet with message ready (Intent.ACTION_SEND),
     * 0 = could not open app.
     */
    static int openChatMessage(Context ctx, String appKey, String pkg, String who, String resolvedPhone, String body) {
        String msg = body == null ? "" : body;
        String uri = buildDirectChatUri(appKey, who, resolvedPhone, msg);
        if (uri != null) {
            boolean carriesText = "whatsapp".equals(appKey) || "telegram".equals(appKey);
            if (!carriesText && !msg.isEmpty()) {
                copyPlainText(ctx, msg);
            }
            Intent direct = new Intent(Intent.ACTION_VIEW, Uri.parse(uri));
            direct.setPackage(pkg);
            direct.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            try {
                ctx.startActivity(direct);
                return carriesText ? 2 : 1;
            } catch (RuntimeException e) {
                VeloLog.i(TAG, "direct chat uri fallback " + appKey + ": " + e.getMessage());
            }
        }
        return shareToApp(ctx, pkg, msg) ? 3 : 0;
    }

    private static void copyPlainText(Context ctx, String text) {
        try {
            android.content.ClipboardManager cm =
                    (android.content.ClipboardManager) ctx.getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null) {
                cm.setPrimaryClip(android.content.ClipData.newPlainText("Velo", text));
            }
        } catch (RuntimeException e) {
            VeloLog.w(TAG, "clipboard", e);
        }
    }

    // ------------------------------------------------------------------ apps

    /** Launch intent for an installed app: known packages first, then the launcher label. Not on the main thread. */
    static Intent findApp(Context ctx, String name, String[] packages) {
        PackageManager pm = ctx.getPackageManager();
        if (packages != null) {
            for (String p : packages) {
                try {
                    Intent i = pm.getLaunchIntentForPackage(p);
                    if (i != null) {
                        return i;
                    }
                } catch (RuntimeException e) {
                    VeloLog.w(TAG, "launch intent " + p, e);
                }
            }
        }
        if (name == null) {
            return null;
        }
        String want = VeloAssistantCommands.fold(name).trim().replaceAll("^(app|ung dung) ", "");
        if (want.length() < 2) {
            return null;
        }
        String wantTight = want.replace(" ", "");
        try {
            Intent q = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
            List<ResolveInfo> all = pm.queryIntentActivities(q, 0);
            ResolveInfo prefix = null;
            ResolveInfo word = null;
            ResolveInfo pkg = null;
            for (ResolveInfo ri : all) {
                CharSequence l = ri.loadLabel(pm);
                if (l == null) {
                    continue;
                }
                String lf = VeloAssistantCommands.fold(l.toString()).trim();
                if (lf.equals(want) || lf.replace(" ", "").equals(wantTight)) {
                    return launcher(ri);
                }
                if (prefix == null && want.length() >= 3 && lf.startsWith(want)) {
                    prefix = ri;
                }
                if (word == null && want.length() >= 3 && (" " + lf + " ").contains(" " + want + " ")) {
                    word = ri;
                }
                if (pkg == null && wantTight.length() >= 4 && ri.activityInfo.packageName.toLowerCase(java.util.Locale.ROOT)
                        .contains(wantTight)) {
                    pkg = ri;
                }
            }
            ResolveInfo r = prefix != null ? prefix : word != null ? word : pkg;
            return r != null ? launcher(r) : null;
        } catch (RuntimeException e) {
            VeloLog.w(TAG, "find app", e);
            return null;
        }
    }

    private static Intent launcher(ResolveInfo ri) {
        Intent i = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
        i.setClassName(ri.activityInfo.packageName, ri.activityInfo.name);
        return i;
    }

    static String labelOf(Context ctx, Intent launch) {
        try {
            PackageManager pm = ctx.getPackageManager();
            String pkg = launch.getComponent() != null ? launch.getComponent().getPackageName() : launch.getPackage();
            if (pkg == null) {
                return null;
            }
            return pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString();
        } catch (Exception e) {
            return null;
        }
    }

    /** The user's app for a system category ("dialer", "settings", "alarms", or an Intent category). */
    static Intent systemApp(String category) {
        if ("dialer".equals(category)) {
            return new Intent(Intent.ACTION_DIAL);
        }
        if ("settings".equals(category)) {
            return new Intent(Settings.ACTION_SETTINGS);
        }
        if ("alarms".equals(category)) {
            return new Intent(AlarmClock.ACTION_SHOW_ALARMS);
        }
        return Intent.makeMainSelectorActivity(Intent.ACTION_MAIN, category);
    }

    // ------------------------------------------------------------------ settings, volume, camera

    static Intent settings(String key) {
        if (key == null) {
            return new Intent(Settings.ACTION_SETTINGS);
        }
        switch (key) {
            case "wifi":
                return Build.VERSION.SDK_INT >= 29 ? new Intent(Settings.Panel.ACTION_WIFI) : new Intent(Settings.ACTION_WIFI_SETTINGS);
            case "bluetooth":
                return new Intent(Settings.ACTION_BLUETOOTH_SETTINGS);
            case "data":
                return Build.VERSION.SDK_INT >= 29 ? new Intent(Settings.Panel.ACTION_INTERNET_CONNECTIVITY)
                        : new Intent(Settings.ACTION_WIRELESS_SETTINGS);
            case "sound":
                return Build.VERSION.SDK_INT >= 29 ? new Intent(Settings.Panel.ACTION_VOLUME) : new Intent(Settings.ACTION_SOUND_SETTINGS);
            case "display":
                return new Intent(Settings.ACTION_DISPLAY_SETTINGS);
            case "battery":
                return new Intent(Intent.ACTION_POWER_USAGE_SUMMARY);
            case "location":
                return new Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS);
            case "nfc":
                return Build.VERSION.SDK_INT >= 29 ? new Intent(Settings.Panel.ACTION_NFC) : new Intent(Settings.ACTION_NFC_SETTINGS);
            case "apps":
                return new Intent(Settings.ACTION_APPLICATION_SETTINGS);
            case "airplane":
                return new Intent(Settings.ACTION_AIRPLANE_MODE_SETTINGS);
            case "hotspot":
                return new Intent(Settings.ACTION_WIRELESS_SETTINGS);
            case "dnd":
                return Build.VERSION.SDK_INT >= 23 ? new Intent("android.settings.ZEN_MODE_SETTINGS")
                        : new Intent(Settings.ACTION_SOUND_SETTINGS);
            case "language":
                return new Intent(Settings.ACTION_LOCALE_SETTINGS);
            case "storage":
                return new Intent(Settings.ACTION_INTERNAL_STORAGE_SETTINGS);
            case "assistant":
                return new Intent(Settings.ACTION_VOICE_INPUT_SETTINGS);
            default:
                return new Intent(Settings.ACTION_SETTINGS);
        }
    }

    /** +1 up, -1 down, 0 mute, 2 unmute, 3 max (media volume; shows the system volume bar). Null = done. */
    static String volume(Context ctx, int how) {
        AudioManager am = (AudioManager) ctx.getSystemService(Context.AUDIO_SERVICE);
        if (am == null) {
            return "Không điều khiển được âm lượng trên máy này.";
        }
        int s = AudioManager.STREAM_MUSIC;
        int flags = AudioManager.FLAG_SHOW_UI;
        try {
            switch (how) {
                case 1:
                    am.adjustStreamVolume(s, AudioManager.ADJUST_RAISE, flags);
                    am.adjustStreamVolume(s, AudioManager.ADJUST_RAISE, 0);
                    break;
                case -1:
                    am.adjustStreamVolume(s, AudioManager.ADJUST_LOWER, flags);
                    am.adjustStreamVolume(s, AudioManager.ADJUST_LOWER, 0);
                    break;
                case 0:
                    am.adjustStreamVolume(s, Build.VERSION.SDK_INT >= 23 ? AudioManager.ADJUST_MUTE : AudioManager.ADJUST_LOWER, flags);
                    break;
                case 2:
                    am.adjustStreamVolume(s, Build.VERSION.SDK_INT >= 23 ? AudioManager.ADJUST_UNMUTE : AudioManager.ADJUST_RAISE, flags);
                    break;
                default:
                    am.setStreamVolume(s, am.getStreamMaxVolume(s), flags);
                    break;
            }
            return null;
        } catch (SecurityException e) {
            VeloLog.w(TAG, "volume", e);
            return "Máy đang ở chế độ Không làm phiền nên không đổi được âm lượng.";
        }
    }

    static Intent camera(int mode) {
        if (mode == 1) {
            return new Intent(MediaStore.INTENT_ACTION_VIDEO_CAMERA);
        }
        Intent i = new Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA);
        if (mode == 2) {
            i.putExtra("android.intent.extras.CAMERA_FACING", 1);
            i.putExtra("android.intent.extras.LENS_FACING_FRONT", 1);
            i.putExtra("android.intent.extra.USE_FRONT_CAMERA", true);
        }
        return i;
    }

    /** Turn-by-turn directions in the maps app, else Google Maps on the web. */
    static Intent navigate(Context ctx, String place) {
        Intent nav = new Intent(Intent.ACTION_VIEW, Uri.parse("google.navigation:q=" + Uri.encode(place)));
        if (nav.resolveActivity(ctx.getPackageManager()) != null) {
            return nav;
        }
        Intent geo = new Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=" + Uri.encode(place)));
        if (geo.resolveActivity(ctx.getPackageManager()) != null) {
            return geo;
        }
        return null;
    }

    // ------------------------------------------------------------------ live device telemetry (no extra permissions)

    /**
     * Snapshot of real device state (battery, charging, temperature, storage, RAM, network, media volume,
     * brightness, airplane mode, Do Not Disturb, device model & Android version) so Velo answers phone status
     * questions accurately without guessing.
     */
    static String deviceStatus(Context ctx) {
        if (ctx == null) {
            return "";
        }
        StringBuilder b = new StringBuilder(360);
        try {
            Intent bat = ctx.registerReceiver(null, new android.content.IntentFilter(Intent.ACTION_BATTERY_CHANGED));
            int pct = -1;
            if (Build.VERSION.SDK_INT >= 21) {
                android.os.BatteryManager bm = (android.os.BatteryManager) ctx.getSystemService(Context.BATTERY_SERVICE);
                if (bm != null) {
                    int p = bm.getIntProperty(android.os.BatteryManager.BATTERY_PROPERTY_CAPACITY);
                    if (p >= 0 && p <= 100) {
                        pct = p;
                    }
                }
            }
            if (pct < 0 && bat != null) {
                int lv = bat.getIntExtra(android.os.BatteryManager.EXTRA_LEVEL, -1);
                int sc = bat.getIntExtra(android.os.BatteryManager.EXTRA_SCALE, 100);
                if (lv >= 0 && sc > 0) {
                    pct = (lv * 100) / sc;
                }
            }
            if (pct >= 0) {
                int st = bat != null ? bat.getIntExtra(android.os.BatteryManager.EXTRA_STATUS, 0) : 0;
                String state = st == android.os.BatteryManager.BATTERY_STATUS_CHARGING ? "đang sạc"
                        : st == android.os.BatteryManager.BATTERY_STATUS_FULL ? "đã sạc đầy" : "không cắm sạc";
                b.append("Pin: ").append(pct).append("%, ").append(state);
                if (bat != null) {
                    int temp10 = bat.getIntExtra(android.os.BatteryManager.EXTRA_TEMPERATURE, 0);
                    if (temp10 > 0) {
                        b.append(", nhiệt độ ").append(String.format(java.util.Locale.ROOT, "%.1f°C", temp10 / 10.0));
                    }
                }
                android.os.PowerManager pm = (android.os.PowerManager) ctx.getSystemService(Context.POWER_SERVICE);
                if (pm != null && pm.isPowerSaveMode()) {
                    b.append(", đang bật tiết kiệm pin");
                }
                b.append('\n');
            }
        } catch (RuntimeException e) {
            VeloLog.i(TAG, "battery status: " + e.getMessage());
        }
        try {
            android.os.StatFs sf = new android.os.StatFs(android.os.Environment.getDataDirectory().getPath());
            b.append("Bộ nhớ trong: trống ").append(gb(sf.getAvailableBytes()))
                    .append(" / tổng ").append(gb(sf.getTotalBytes())).append('\n');
        } catch (RuntimeException e) {
            VeloLog.i(TAG, "storage status: " + e.getMessage());
        }
        try {
            android.app.ActivityManager am = (android.app.ActivityManager) ctx.getSystemService(Context.ACTIVITY_SERVICE);
            if (am != null) {
                android.app.ActivityManager.MemoryInfo mi = new android.app.ActivityManager.MemoryInfo();
                am.getMemoryInfo(mi);
                b.append("RAM: trống ").append(gb(mi.availMem)).append(" / tổng ").append(gb(mi.totalMem)).append('\n');
            }
        } catch (RuntimeException e) {
            VeloLog.i(TAG, "ram status: " + e.getMessage());
        }
        try {
            android.net.ConnectivityManager cm =
                    (android.net.ConnectivityManager) ctx.getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm != null && Build.VERSION.SDK_INT >= 23) {
                android.net.NetworkCapabilities nc = cm.getNetworkCapabilities(cm.getActiveNetwork());
                String net = nc == null ? "không có kết nối Internet"
                        : nc.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI) ? "đang dùng Wi-Fi"
                        : nc.hasTransport(android.net.NetworkCapabilities.TRANSPORT_CELLULAR) ? "đang dùng dữ liệu di động"
                        : "đang kết nối mạng";
                b.append("Mạng: ").append(net).append('\n');
            }
        } catch (RuntimeException e) {
            VeloLog.i(TAG, "network status: " + e.getMessage());
        }
        try {
            AudioManager aum = (AudioManager) ctx.getSystemService(Context.AUDIO_SERVICE);
            if (aum != null) {
                int max = Math.max(1, aum.getStreamMaxVolume(AudioManager.STREAM_MUSIC));
                int cur = (aum.getStreamVolume(AudioManager.STREAM_MUSIC) * 100) / max;
                int rm = aum.getRingerMode();
                String ring = rm == AudioManager.RINGER_MODE_SILENT ? "im lặng"
                        : rm == AudioManager.RINGER_MODE_VIBRATE ? "rung" : "đổ chuông";
                b.append("Âm lượng nhạc: ").append(cur).append("%, chuông: ").append(ring).append('\n');
            }
        } catch (RuntimeException e) {
            VeloLog.i(TAG, "audio status: " + e.getMessage());
        }
        try {
            int br = Settings.System.getInt(ctx.getContentResolver(), Settings.System.SCREEN_BRIGHTNESS, -1);
            int mode = Settings.System.getInt(ctx.getContentResolver(), Settings.System.SCREEN_BRIGHTNESS_MODE, 0);
            if (br >= 0) {
                b.append("Độ sáng màn hình: ").append((br * 100) / 255).append("% (").append(br).append("/255")
                        .append(mode == Settings.System.SCREEN_BRIGHTNESS_MODE_AUTOMATIC ? ", tự động)" : ")").append('\n');
            }
        } catch (RuntimeException e) {
            VeloLog.i(TAG, "brightness status: " + e.getMessage());
        }
        try {
            boolean air = Settings.Global.getInt(ctx.getContentResolver(), Settings.Global.AIRPLANE_MODE_ON, 0) == 1;
            android.app.NotificationManager nm =
                    (android.app.NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
            boolean dnd = nm != null && nm.getCurrentInterruptionFilter()
                    > android.app.NotificationManager.INTERRUPTION_FILTER_ALL;
            b.append("Chế độ máy bay: ").append(air ? "bật" : "tắt")
                    .append("; Không làm phiền: ").append(dnd ? "bật" : "tắt").append('\n');
        } catch (RuntimeException e) {
            VeloLog.i(TAG, "mode status: " + e.getMessage());
        }
        b.append("Thiết bị: ").append(Build.MANUFACTURER).append(' ').append(Build.MODEL)
                .append(", Android ").append(Build.VERSION.RELEASE);
        return b.toString();
    }

    private static String gb(long bytes) {
        return String.format(java.util.Locale.ROOT, "%.1f GB", bytes / 1_000_000_000.0).replace('.', ',');
    }
}
